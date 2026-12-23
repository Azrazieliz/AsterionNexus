//! Cumulative reuse of previously emitted native mechanisms as measured
//! search primitives. Reuse grants no acceptance: the new law still traverses
//! the existing fit, selection, controlled-contrast and independent gates.
use super::*;

pub(super) fn lineage(source:&Value,b:&mut Budget<'_>)->Result<(BTreeSet<String>,BTreeSet<String>)>{
    let program=&source["native"]["payload"];let prior=&program["induction"];
    let mut groups=prior["sourceWorkPartitions"].as_object().ok_or("E_EVIDENCE: reusable mechanism retained acquisition lineage")?
        .keys().cloned().collect::<BTreeSet<_>>();
    let mut originals=BTreeSet::new();
    for key in ["sourceRoots","measurementSourceRoots"]{
        for root in prior[key].as_array().into_iter().flatten(){originals.insert(root.as_str().ok_or("E_EVIDENCE: retained mechanism original digest")?.to_owned());}
    }
    if let Some(rows)=source["groups"].as_array(){for group in rows{groups.insert(group.as_str().ok_or("E_EVIDENCE: reused source work group")?.to_owned());}}
    if let Some(ancestors)=prior["cumulativeBasis"]["sources"].as_array(){for ancestor in ancestors{
        for(group,key)in [(false,"originalSourceClosure"),(true,"sourceGroupClosure")]{
            for value in ancestor[key].as_array().ok_or("E_EVIDENCE: transitive cumulative source closure")?{
                b.charge(1,0)?;let value=value.as_str().filter(|s|!s.is_empty()).ok_or("E_EVIDENCE: cumulative original lineage")?;
                if group{groups.insert(value.to_owned());}else{originals.insert(value.to_owned());}
            }
        }
    }}
    originals.insert(operative::field(source,"root")?.to_owned());
    value_bytes(&json!({"groups":groups,"originals":originals}),b.limits.memory_bytes/32,0)?;
    Ok((originals,groups))
}

fn remap(value:&Value,bindings:&BTreeMap<&str,&str>,b:&mut Budget<'_>,depth:u32)->Result<Value>{
    b.charge(1,0)?;
    if depth>b.limits.depth{return Err("E_RESOURCE_EXHAUSTED: cumulative mechanism expansion depth".into());}
    if value["op"]=="const"{return Ok(value.clone());}
    if value["op"]=="input"{
        let path=operative::field(value,"path")?;
        let path=bindings.get(path).ok_or("E_SCOPE: reusable term reads an unbound measured input")?;
        return Ok(input(path));
    }
    match value{
        Value::Array(rows)=>Ok(Value::Array(rows.iter().map(|row|remap(row,bindings,b,depth+1)).collect::<Result<Vec<_>>>()?)),
        Value::Object(rows)=>{
            let mut out=Map::new();
            for(key,row)in rows{out.insert(key.clone(),remap(row,bindings,b,depth+1)?);}
            Ok(Value::Object(out))
        },
        _=>Ok(value.clone()),
    }
}

pub(super) fn acquire(evidence:&[Value],ins:&[Field<'_>],samples:&[Sample<'_>],
    partitions:&BTreeMap<&str,bool>,b:&mut Budget<'_>)->Result<(Vec<MeasuredNumeric>,Vec<MeasuredStructural>,Value)>{
    let mut features=Vec::new();let mut structural=Vec::new();let mut receipts=Vec::new();let mut rejected=Vec::new();
    let mut seen=BTreeSet::new();let mut extent=0u64;let cap=b.limits.memory_bytes/12;
    for source in evidence{
        b.branch()?;
        let program=&source["native"]["payload"];
        if source["epistemic"]!="retained-signed-native-source"||program["schema"]!="asterion.program/1"||
            program["induction"]["schema"]!="asterion.induced-mechanism/1"{continue;}
        let root=operative::field(source,"root")?;
        if source["rightsReceipt"].as_str().is_none_or(str::is_empty)||
            operative::digest("native-creator-evidence-record",&source["native"])?!=root{
            return Err("E_EVIDENCE: cumulative mechanism needs its actual authenticated source record and grant".into());
        }
        let prior=&program["induction"];
        let(originals,groups)=lineage(source,b)?;
        let overlap=groups.iter().any(|key|partitions.get(key.as_str()).copied()==Some(true))||
            originals.iter().any(|key|samples.iter().any(|s|s.selection&&key==s.root)||
                partitions.get(format!("native-measurement-root:{key}").as_str()).copied()==Some(true));
        if overlap{rejected.push(json!({"root":root,"reason":"prior-discovery-exposed-current-selection-lineage"}));continue;}
        // The entire retained program is checked and expanded. An alleged
        // body or provenance field supplied independently is insufficient.
        let body=expanded_induced_body(program,b)?;
        let prior_inputs=fields(&prior["measurementScope"]["inputs"],false)?;
        let prior_outputs=fields(&prior["measurementScope"]["outputs"],true)?;
        let mut bindings=BTreeMap::new();let mut ambiguous=false;
        for field in &prior_inputs{
            let matching=ins.iter().filter(|other|same_type(field,other)&&field.row_ports.len()==other.row_ports.len()&&
                field.row_ports.iter().zip(&other.row_ports).all(|(a,z)|a.path==z.path&&compatible_ports(a,z))).collect::<Vec<_>>();
            let exact=matching.iter().copied().find(|other|other.path==field.path);
            let selected=exact.or_else(||(matching.len()==1).then(||matching[0]));
            if let Some(selected)=selected{bindings.insert(field.path,selected.path);}else{ambiguous=true;break;}
        }
        if ambiguous{rejected.push(json!({"root":root,"reason":"unbound-or-ambiguous-typed-input-correspondence"}));continue;}
        let mapped=remap(&body,&bindings,b,0)?;
        check_discovered_term(&mapped,b,0)?;
        let candidate=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},"body":mapped});
        let candidate_bytes=value_bytes(&candidate,cap,0)?;
        let vectors=(samples.len()as u64).checked_mul(prior_outputs.len()as u64).and_then(|n|n.checked_mul(8))
            .ok_or("E_LIMIT: cumulative observation matrix")?;
        if extent.checked_add(candidate_bytes).and_then(|n|n.checked_add(vectors)).is_none_or(|n|n>cap){
            return Err("E_RESOURCE_EXHAUSTED: cumulative mechanism search basis; resume with a smaller granted source page".into());
        }
        let mut columns=vec![Vec::<f64>::new();prior_outputs.len()];
        let mut native_columns=vec![Vec::<Value>::new();prior_outputs.len()];
        let mut native_bytes=vec![0u64;prior_outputs.len()];let mut observed_bytes=0u64;let mut applicable=true;
        for sample in samples{
            b.check()?;
            let outcome=b.with_memory_cap(cap,|b|super::super::execute(&candidate,sample.input,b,
                &mut |_,_,_,_|Err("E_EFFECT: reused discovered primitives cannot invoke host operations".into())));
            let value=match outcome{
                Ok(value)=>value,
                Err(error)if ["E_NUMERIC","E_RANGE","E_PATH","E_TYPE"].iter().any(|prefix|error.to_string().starts_with(*prefix))=>{
                    // Out-of-domain behavior is not fabricated as a zero.
                    applicable=false;break;
                },
                Err(error)=>return Err(error),
            };
            for(index,field)in prior_outputs.iter().enumerate(){
                let observed=match typed(&value,field){
                    Ok(value)=>value,
                    Err(error)if ["E_NUMERIC","E_RANGE","E_PATH","E_TYPE","E_EVIDENCE"].iter().any(|prefix|error.to_string().starts_with(*prefix))=>{applicable=false;break;},
                    Err(error)=>return Err(error),
                };
                if field.kind=="number"{columns[index].push(numeric(observed)?);}else{
                    let bytes=value_bytes(observed,cap,0)?.checked_mul(2).and_then(|n|n.checked_add(128)).ok_or("E_LIMIT: cumulative native observation")?;
                    observed_bytes=observed_bytes.checked_add(bytes).ok_or("E_LIMIT: cumulative native observation matrix")?;
                    if extent.checked_add(candidate_bytes).and_then(|n|n.checked_add(vectors)).and_then(|n|n.checked_add(observed_bytes)).is_none_or(|n|n>cap){
                        return Err("E_RESOURCE_EXHAUSTED: exact cumulative structural observations exceed the granted basis page".into());
                    }
                    b.charge(bytes.div_ceil(16)+1,0)?;native_bytes[index]=native_bytes[index].checked_add(bytes).ok_or("E_LIMIT: cumulative native column")?;
                    native_columns[index].push(observed.clone());
                }
            }
            if !applicable{break;}
        }
        if !applicable{rejected.push(json!({"root":root,"reason":"reusable-law-outside-current-observed-domain"}));continue;}
        let mut used=Vec::new();
        for(index,((field,values),native_values))in prior_outputs.iter().zip(columns).zip(native_columns).enumerate(){
            let expr=json!({"op":"get","value":candidate["body"],"path":field.path});
            let digest=operative::digest("native-reused-mechanism-term/1",&expr)?;
            if !seen.insert(digest.clone()){continue;}
            let mut declaration=prior["measurementScope"]["outputs"][index].clone();
            // A measured output becomes a typed input to the next search.
            // Output tolerances and search policies are not input evidence.
            let declaration_fields=declaration.as_object_mut().ok_or("E_TYPE: retained structural output declaration")?;
            declaration_fields.retain(|key,_|matches!(key.as_str(),"path"|"kind"|"semanticType"|"unit"|"rowPorts"));
            if let Some(ports)=declaration["rowPorts"].as_array_mut(){for port in ports{
                port.as_object_mut().ok_or("E_TYPE: retained structural row port")?.remove("tolerance");
            }}
            let size=value_bytes(&expr,cap,0)?.checked_add(if field.kind=="number"{(values.len()as u64)*8+256}else{
                native_bytes[index].checked_add(value_bytes(&declaration,cap,0)?).and_then(|n|n.checked_add(256)).ok_or("E_LIMIT: cumulative native field extent")?
            }).ok_or("E_LIMIT: retained cumulative basis")?;
            extent=extent.checked_add(size).filter(|n|*n<=cap).ok_or("E_RESOURCE_EXHAUSTED: cumulative mechanism feature residency")?;
            if field.kind=="number"{
                used.push(json!({"output":field.path,"semanticType":field.semantic,"unit":field.unit,"termDigest":digest}));
                features.push(MeasuredNumeric{expr,values,unit:field.unit.clone()});
            }else{
                used.push(json!({"output":field.path,"kind":field.kind,"semanticType":field.semantic,"unit":field.unit,
                    "rowPorts":declaration["rowPorts"],"termDigest":digest,"composition":"derived-native-input-port"}));
                structural.push(MeasuredStructural{expr,values:native_values,declaration});
            }
        }
        if !used.is_empty(){receipts.push(json!({"root":root,"priorSearchScope":prior["searchScope"],
            "expandedBodyDigest":prior["expandedBodyDigest"],"inputCorrespondence":bindings,"features":used,
            "originalSourceClosure":originals,"sourceGroupClosure":groups,
            "authority":"search-primitive-only","newIndependentAcceptanceRequired":true}));}
    }
    Ok((features,structural,json!({"schema":"asterion.cumulative-mechanism-basis/1","sources":receipts,
        "unavailable":rejected,"selectionTargetsUsed":false,"independentlyAccepted":false})))
}

/// Expand a private derived input back to its actual previously emitted
/// native term. Constants are literal data; lexical variables and their
/// scopes are preserved. No derived value can survive as a runtime fixture.
pub(super) fn substitute(value:&Value,bindings:&BTreeMap<String,Value>,b:&mut Budget<'_>,depth:u32)->Result<Value>{
    b.charge(1,0)?;
    if depth>b.limits.depth{return Err("E_RESOURCE_EXHAUSTED: cumulative structural expansion depth".into());}
    if value["op"]=="const"{return Ok(value.clone());}
    if value["op"]=="input"{
        let path=operative::field(value,"path")?;
        return Ok(bindings.get(path).unwrap_or(value).clone());
    }
    match value{
        Value::Array(rows)=>Ok(Value::Array(rows.iter().map(|row|substitute(row,bindings,b,depth+1)).collect::<Result<Vec<_>>>()?)),
        Value::Object(rows)=>{
            let mut out=Map::new();
            for(key,row)in rows{out.insert(key.clone(),substitute(row,bindings,b,depth+1)?);}
            Ok(Value::Object(out))
        },
        _=>Ok(value.clone()),
    }
}

pub(super) fn compose_structural(out:&Field<'_>,ins:&[Field<'_>],samples:&[Sample<'_>],basis:&[MeasuredStructural],b:&mut Budget<'_>)->Result<(Value,Value,bool)>{
    if basis.is_empty(){return structural_law(out,ins,samples,b);}
    let cap=b.limits.memory_bytes/4;let mut bytes=0u64;
    let mut occupied=BTreeSet::new();
    for sample in samples{
        bytes=bytes.checked_add(value_bytes(sample.input,cap,0)?.checked_mul(2).ok_or("E_LIMIT: cumulative input copies")?).ok_or("E_LIMIT: cumulative input scope")?;
        for key in sample.input.as_object().ok_or("E_TYPE: actual mechanism input roles")?.keys(){occupied.insert(key.clone());}
    }
    let mut declarations=Vec::new();let mut bindings=BTreeMap::new();let mut names=Vec::new();let mut receipt=Vec::new();
    for feature in basis{
        b.branch()?;
        if feature.values.len()!=samples.len(){return Err("E_INTEGRITY: cumulative structural column changed sample order".into());}
        let digest=operative::digest("native-reused-mechanism-term/1",&feature.expr)?;
        let stem=format!("@induction-reuse-{digest}");let mut name=stem.clone();let mut collision=0u64;
        while occupied.contains(&name){b.charge(1,0)?;collision=collision.checked_add(1).ok_or("E_LIMIT: derived port identity")?;name=format!("{stem}-{collision}");}
        occupied.insert(name.clone());let path=format!("/{name}");
        let mut declaration=feature.declaration.clone();declaration["path"]=json!(path);
        let mut field_bytes=value_bytes(&declaration,cap,0)?.checked_add(value_bytes(&feature.expr,cap,0)?).ok_or("E_LIMIT: derived structural declaration")?;
        for value in &feature.values{field_bytes=field_bytes.checked_add(value_bytes(value,cap,0)?).ok_or("E_LIMIT: derived structural measurements")?;}
        bytes=bytes.checked_add(field_bytes.checked_mul(3).ok_or("E_LIMIT: cumulative structural working copies")?).filter(|n|*n<=cap)
            .ok_or("E_RESOURCE_EXHAUSTED: actual cumulative structural composition workspace")?;
        receipt.push(json!({"privatePort":path,"expandedTermDigest":digest,"declaration":feature.declaration,"observedValuesPersistedAsCode":false}));
        bindings.insert(path,feature.expr.clone());names.push(name);declarations.push(declaration);
    }
    b.charge(bytes.div_ceil(16)+1,0)?;
    let mut augmented_inputs=samples.iter().map(|s|s.input.clone()).collect::<Vec<_>>();
    for(feature,name)in basis.iter().zip(&names){for(input,value)in augmented_inputs.iter_mut().zip(&feature.values){input[name.as_str()]=value.clone();}}
    let augmented=samples.iter().zip(&augmented_inputs).map(|(sample,input)|Sample{input,output:sample.output,selection:sample.selection,id:sample.id,root:sample.root}).collect::<Vec<_>>();
    let mut fields=ins.to_vec();
    for declaration in &declarations{
        fields.push(Field{path:operative::field(declaration,"path")?,kind:operative::field(declaration,"kind")?,
            semantic:operative::field(declaration,"semanticType")?,unit:&declaration["unit"],tolerance:0.0,
            row_ports:row_ports(declaration,false)?,temporal:None,graph_search:None,row_laws:None});
    }
    let available=b.limits.memory_bytes.checked_sub(bytes).ok_or("E_RESOURCE_EXHAUSTED: native composition search frontier")?;
    let(body,mut witness,variable)=b.with_memory_cap(available,|b|structural_law_with_substitutions(out,&fields,&augmented,&bindings,b))?;
    check_discovered_term(&body,b,0)?;witness["cumulativeInputSubstitutions"]=json!(receipt);
    // The host's ordinary final construction replay still uses the original
    // input objects, so the private scaffolding cannot bypass qualification.
    Ok((body,witness,variable))
}

// Find actual distinctions that could explain aliased fit observations.
// The result identifies measurements to acquire; it cannot assign a new
// semantic meaning or establish causality from numeric coincidence.
pub(super) fn deficiency(ins:&[Field<'_>],outs:&[Field<'_>],samples:&[Sample<'_>],b:&mut Budget<'_>)->Result<Value>{
    fn leaves(value:&Value,path:&str,declared:&[Field<'_>],out:&mut BTreeSet<String>,held:&mut u64,b:&mut Budget<'_>,depth:u32)->Result<()>{
        b.charge(1,0)?;
        if depth>b.limits.depth{return Err("E_RESOURCE_EXHAUSTED: missing-variable measurement depth".into());}
        if declared.iter().any(|field|path==field.path||path.strip_prefix(field.path).is_some_and(|tail|tail.starts_with('/'))){return Ok(());}
        if let Some(fields)=value.as_object(){
            for(key,child)in fields{leaves(child,&format!("{}/{}",path,key.replace('~',"~0").replace('/',"~1")),declared,out,held,b,depth+1)?;}
        }else if !value.is_array()&&!out.contains(path){
            *held=held.checked_add(path.len()as u64+128).filter(|n|*n<=b.limits.memory_bytes/32)
                .ok_or("E_RESOURCE_EXHAUSTED: missing-variable measurement catalog")?;
            out.insert(path.to_owned());
        }
        Ok(())
    }
    let mut equivalences=BTreeMap::<String,Vec<usize>>::new();let mut candidates=BTreeSet::new();let mut path_bytes=0;
    for(index,sample)in samples.iter().enumerate().filter(|(_,s)|!s.selection){
        let features=ins.iter().map(|field|typed(sample.input,field)).collect::<Result<Vec<_>>>()?;
        equivalences.entry(operative::digest("mechanism-measured-features",&json!(features))?).or_default().push(index);
        leaves(sample.input,"",ins,&mut candidates,&mut path_bytes,b,0)?;
    }
    let mut conflicts=Vec::new();let cap=b.limits.memory_bytes/16;let mut held=0u64;
    for members in equivalences.values(){
        for(i,&left)in members.iter().enumerate(){for &right in &members[i+1..]{
            b.branch()?;let a=&samples[left];let z=&samples[right];let mut different=Vec::new();
            for output in outs{if !measured_match(output,typed(a.output,output)?,typed(z.output,output)?,2.0,b)?{different.push(output.path);}}
            if different.is_empty(){continue;}
            let mut distinguishes=Vec::new();
            for path in &candidates{
                b.charge(1,0)?;
                if let(Some(x),Some(y))=(a.input.pointer(path),z.input.pointer(path)){
                    if x!=y{distinguishes.push(json!({"path":path,"leftDigest":operative::digest("missing-variable-value",x)?,
                        "rightDigest":operative::digest("missing-variable-value",y)?}));}
                }
            }
            let row=json!({"left":{"root":a.root,"id":a.id},"right":{"root":z.root,"id":z.id},
                "unexplainedOutputs":different,"discriminatingObservedVariables":distinguishes});
            held=held.checked_add(value_bytes(&row,cap,0)?).filter(|n|*n<=cap).ok_or("E_RESOURCE_EXHAUSTED: missing-variable witnesses")?;
            conflicts.push(row);
        }}
    }
    // Greedy set cover over *witnessed* differences, without inspecting
    // selection labels or treating an undeclared measurement as a new port.
    // Recompute marginal coverage after every proposed measurement.
    let mut unresolved=(0..conflicts.len()).collect::<BTreeSet<_>>();
    let mut priorities=Vec::new();
    let mut remaining=b.limits.work.saturating_sub(b.work)/8;
    let mut truncated=false;
    while !unresolved.is_empty(){
        let mut counts=BTreeMap::<&str,usize>::new();
        for index in &unresolved{
            let differences=conflicts[*index]["discriminatingObservedVariables"].as_array().ok_or("E_TYPE: contrast roster")?;
            let cost=1+differences.len()as u64*32;
            if cost>remaining{truncated=true;break}
            remaining-=cost;b.charge(cost,0)?;
            for d in differences{*counts.entry(operative::field(d,"path")?).or_default()+=1;}
        }
        if truncated{break}
        let Some((path,count))=counts.into_iter().max_by_key(|(_,count)|*count)else{break};
        let cost=unresolved.len()as u64*32;
        if cost>remaining{truncated=true;break}
        remaining-=cost;b.charge(cost,0)?;
        let mut covered=Vec::new();
        unresolved.retain(|index|{
            let matched=conflicts[*index]["discriminatingObservedVariables"].as_array()
                .is_some_and(|rows|rows.iter().any(|d|d["path"]==path));
            if matched{covered.push(*index)}
            !matched
        });
        let priority=json!({"path":path,"additionalContrasts":count,"witnessIndices":covered,
            "requiresTypedMeasurement":true,"causalClaim":false});
        held=held.checked_add(value_bytes(&priority,cap,0)?).filter(|n|*n<=cap).ok_or("E_RESOURCE_EXHAUSTED: diagnostic measurement scope")?;
        priorities.push(priority);
    }
    Ok(json!({"schema":"asterion.representation-deficiency/1","conflicts":conflicts,
        "measurementPriority":priorities,"remainingContrastIndices":unresolved,"prioritySearchInterrupted":truncated,
        "diagnosis":if conflicts.is_empty(){"not-demonstrated"}else{"declared-inputs-do-not-identify-measured-output"},
        "nextEvidence":"independently measured typed distinctions and controlled alternatives",
        "selectionLabelsUsed":false,"causalConclusion":false,"canonicalWrite":false}))
}
