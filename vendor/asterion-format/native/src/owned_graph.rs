//! Complete native type admission for newly owned tensor topologies.
//! This is the same finite operator algebra as the forward/adjoint engines;
//! it supplies no domain architecture, acquired parameters or semantic facts.
use crate::{operative::{self,Budget},owned_inference::{self as tensor},Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};

fn count(value:&Value,name:&str)->Result<u64>{value[name].as_u64().filter(|n|*n>0).ok_or_else(||format!("E_MODEL: positive owned graph {name}").into())}
fn scalar(value:&Value)->Result<f64>{value.as_f64().filter(|n|n.is_finite()&&n.abs()<=f32::MAX as f64).ok_or_else(||"E_MODEL: finite native graph scalar".into())}
fn shape(value:&Value)->Result<Vec<usize>>{
    let shape=tensor::integers(value)?;
    if shape.len()>16||shape.contains(&0){return Err("E_MODEL: positive bounded native tensor rank".into());}
    tensor::extent(&shape)?;Ok(shape)
}
fn named(value:&Value)->Result<&str>{value.as_str().filter(|s|!s.is_empty()&&s.len()<=1024).ok_or_else(||"E_MODEL: bounded nonempty native graph identity".into())}
fn retain(used:&mut u64,additional:u64,b:&mut Budget<'_>)->Result<()> {
    let next=used.checked_add(additional).filter(|n|*n<=b.limits.memory_bytes/2).ok_or("E_RESOURCE_EXHAUSTED: complete native topology admission working set")?;
    b.charge(additional.div_ceil(32)+1,0)?;*used=next;Ok(())
}

/// Shape-only admission never allocates a tensor's declared numeric storage.
/// Attributes which the implementation does not interpret are rejected rather
/// than silently becoming descriptions of nonexistent computational behavior.
fn infer(operation:&str,args:&[&[usize]],attrs:&Value)->Result<Vec<usize>>{
    let allowed:&[&str]=match operation{
        "constant"=>&["shape","values"],"position_grid"=>&["shape","spatial"],"linear"|"batch_matmul"|"embedding"=>&[],
        "rms_norm"|"unit_norm"=>&["epsilon"],"group_norm"=>&["epsilon","groups"],"attention"=>&["heads","causal"],
        "conv"|"conv_transpose"=>&["stride","padding"],"reshape"|"expand"=>&["shape"],"transpose"=>&["permutation"],
        "concat"|"softmax"=>&["axis"],"slice"|"pad"=>&["shape","start"],"adaptive_avg_pool"=>&["length"],
        "time_embedding"=>&["width","scale"],"bilinear"=>&["height","width"],"threshold_mask"=>&["prefix"],
        "add"=>&["scalar","optionalSpecialist"],"sub"|"mul"|"div"|"not_equal"=>&["scalar"],"clamp"=>&["min","max"],
        "silu"|"sigmoid"|"tanh"|"sin"|"cos"|"exp"|"log"|"sqrt"|"relu"|"softplus"=>&[],
        _=>return Err("E_CAPABILITY: proposed tensor operator has no owned native implementation".into()),
    };
    if attrs.as_object().is_none_or(|fields|fields.keys().any(|key|!allowed.contains(&key.as_str()))){
        return Err("E_MODEL: proposed operator attributes have no exact native semantics".into());
    }
    if let Some(value)=attrs.get("optionalSpecialist"){
        let id=value.as_str().filter(|id|!id.is_empty()&&id.len()<=128&&id.bytes().all(|c|c.is_ascii_alphanumeric()||matches!(c,b'.'|b'_'|b'-')))
            .ok_or("E_TYPE: optional specialist identity")?;
        if operation!="add"||args.len()!=2||args[0]!=args[1]||attrs.get("scalar").is_some()||id.is_empty(){
            return Err("E_MODEL: optional specialist must be an exact equal-shape additive residual".into());
        }
    }
    let result=tensor::primitive_shape_descriptors(operation,args,attrs)?;
    let x=args.first().copied().unwrap_or(&[]);
    match operation{
        "constant"=>{let values=attrs["values"].as_array().ok_or("E_MODEL: actual constant values")?;
            if values.len()!=tensor::extent(&result)?{return Err("E_MODEL: actual constant extent".into());}for value in values{scalar(value)?;}},
        "position_grid"=>{let spatial=shape(&attrs["spatial"])?;
            if spatial.is_empty()||result.len()!=3||result[0]!=1||result[2]%2!=0||tensor::extent(&spatial)?!=result[1]{return Err("E_MODEL: positional native topology".into());}},
        "linear"|"conv"|"conv_transpose"=>{let channels=if operation=="linear"{*result.last().ok_or("E_MODEL: linear output rank")?}else{result[1]};
            if args.get(2).is_some_and(|bias|*bias!=[channels].as_slice()){return Err("E_MODEL: actual native bias dimensions".into());}},
        "rms_norm"=>{if x.is_empty()||args[1]!=[x[x.len()-1]].as_slice()||tensor::number(attrs,"epsilon",1e-6)?<=0.0{return Err("E_MODEL: RMS norm native domain".into());}},
        "group_norm"=>{let groups=tensor::integer(attrs,"groups")?;
            if x.len()<3||groups==0||x[1]%groups!=0||args[1]!=[x[1]].as_slice()||args[2]!=[x[1]].as_slice()||tensor::number(attrs,"epsilon",1e-5)?<=0.0{return Err("E_MODEL: grouped norm native domain".into());}},
        "attention"=>{let heads=tensor::integer(attrs,"heads")?;let k=args[1];let v=args[2];
            if heads==0||x.len()!=3||k.len()!=3||k!=v||x[0]!=k[0]||x[2]!=k[2]||x[2]%heads!=0||attrs.get("causal").is_some_and(|v|!v.is_boolean()){
                return Err("E_MODEL: actual native attention topology".into());}
            let mask=vec![x[0],heads,x[1],k[1]];
            if args.get(3).is_some_and(|value|tensor::broadcast(*value,&mask).ok()!=Some(mask.clone())){return Err("E_MODEL: actual attention mask topology".into());}},
        "time_embedding"=>{if tensor::integer(attrs,"width")?%2!=0{return Err("E_MODEL: paired native time features".into());}tensor::number(attrs,"scale",1000.0)?;},
        "unit_norm"=>{if x.is_empty()||tensor::number(attrs,"epsilon",1e-12)?<=0.0{return Err("E_MODEL: native unit norm domain".into());}},
        "softmax"=>{if tensor::integer(attrs,"axis")?>=x.len(){return Err("E_MODEL: native softmax axis".into());}},
        "add"|"sub"|"mul"|"div"|"not_equal"=>{if args.len()==1{scalar(&attrs["scalar"])?;}},
        "clamp"=>{if tensor::number(attrs,"min",-(f32::MAX as f64))?>tensor::number(attrs,"max",f32::MAX as f64)?{return Err("E_MODEL: ordered native clamp bounds".into());}},
        _=>{},
    }Ok(result)
}

fn inherited_key(initializer:&Value)->Result<String>{
    Ok(format!("{}/{}",operative::field(initializer,"model")?,operative::field(initializer,"parameter")?))
}

/// A new graph with only authored initializers does not consult the acquired
/// parent registry. Selecting one inherited initializer does not admit any
/// other parent's parameter or require unrelated learned competence.
pub(crate) fn inherited_parameter_keys(proposal:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    let declarations=proposal["architecture"]["parameters"].as_object().filter(|rows|!rows.is_empty())
        .ok_or("E_MODEL: actual constructed parameter declarations")?;
    let mut keys=BTreeSet::new();let mut residency=0;
    for declaration in declarations.values(){
        b.branch()?;
        let initial=&declaration["initializer"];
        if initial["kind"]=="owned-parent"{
            let key=inherited_key(initial)?;
            if !keys.contains(&key){
                retain(&mut residency,(key.len()as u64).checked_add(256).ok_or("E_LIMIT: native inherited parameter selection")?,b)?;
                keys.insert(key);
            }
        }
    }
    Ok(keys)
}

pub(crate) struct Checked {pub graphs:BTreeMap<String,Value>,pub parameters:Value,pub recipe:Value,pub program:Value}

/// Admit the actual E09 result under both its own structural policy and the
/// host's separately granted acquisition bounds. Parent bytes must already
/// belong to the invoking file's acquired parameter catalog.
pub(crate) fn admit(proposal:&Value,enrollment:&Value,authority:&Value,parents:&Value,b:&mut Budget<'_>)->Result<Checked>{
    let copied=crate::native_program::value_bytes(proposal,b.limits.memory_bytes,0)?.checked_mul(6)
        .and_then(|n|n.checked_add(crate::native_program::value_bytes(parents,b.limits.memory_bytes,0).ok()?.checked_mul(2)?))
        .ok_or("E_LIMIT: actual topology and inherited descriptor copies")?;
    let mut residency=0u64;retain(&mut residency,copied,b)?;
    let architecture=&proposal["architecture"];let plan=&proposal["acquisition"];
    if architecture["version"]!=1||architecture["kind"]!="native-graph"||architecture["source"].as_object().is_none_or(serde_json::Map::is_empty){
        return Err("E_MODEL: actual independently owned architecture and provenance required".into());
    }
    crate::neutral::identity::Profile::parse(operative::field(architecture,"profile")?)?;
    let allowed=enrollment["derivatives"].as_array().ok_or("E_PERMISSION: actual enrolled construction derivatives")?;
    if !allowed.contains(&architecture["profile"]){return Err("E_PERMISSION: acquisition derivative outside actual owned enrollment".into());}
    let fields=["seed","steps","learning_rate","weight_decay","gradient_clip","checkpoint_every","device","stages","maximum_sample_bytes"];
    if plan.as_object().is_none_or(|value|value.keys().filter(|key|key.as_str()!="acceleration").map(String::as_str).collect::<BTreeSet<_>>()!=fields.into_iter().collect())||
        !matches!(plan["device"].as_str(),Some("native"|"cpu"))||authority["devices"].as_array().is_none_or(|values|!values.contains(&plan["device"])){return Err("E_PERMISSION: exact implemented native acquisition plan and device grant required".into());}
    if let Some(acceleration)=plan.get("acceleration"){
        if authority.get("accelerationPolicy")!=Some(acceleration){return Err("E_PERMISSION: mechanism precision must match its independently granted phone policy".into());}
        let mut policy=crate::native_acceleration::State::default();policy.configure(&json!({"accelerationPolicy":acceleration}))?;
    }
    let limits=&architecture["limits"];let required=["maximum_nodes","maximum_parameters","maximum_tensor_elements","maximum_total_elements"];
    if limits.as_object().is_none_or(|value|value.len()!=required.len()){return Err("E_MODEL: exact native architecture resource policy".into());}
    for name in required{let value=count(limits,name)?;
        if value>count(&authority["architectureLimits"],name)?||value>count(&enrollment["architectureLimits"],name)?{return Err("E_RESOURCE_EXHAUSTED: proposed topology exceeds its independently admitted extent".into());}}
    let programs=architecture["programs"].as_object().filter(|rows|!rows.is_empty()).ok_or("E_MODEL: actual variable native topology")?;
    let declarations=architecture["parameters"].as_object().filter(|rows|!rows.is_empty()).ok_or("E_MODEL: actual constructed parameter declarations")?;
    let boundaries=architecture["boundaries"].as_object().ok_or("E_MODEL: exact native entry contracts")?;
    if programs.keys().collect::<BTreeSet<_>>()!=boundaries.keys().collect::<BTreeSet<_>>()||declarations.len()as u64>count(limits,"maximum_parameters")?{
        return Err("E_MODEL: complete independently callable graph boundaries required".into());
    }
    let mut parameters=serde_json::Map::new();let mut trainable=BTreeSet::new();
    for(name,declaration)in declarations{
        b.branch()?;named(&json!(name))?;let dimensions=shape(&declaration["shape"])?;
        if declaration["dtype"]!="f32le"||!declaration["trainable"].is_boolean(){return Err("E_MODEL: explicit native parameter storage and trainability".into());}
        if tensor::extent(&dimensions)?as u64>count(limits,"maximum_tensor_elements")?{return Err("E_RESOURCE_EXHAUSTED: proposed parameter extent".into());}
        let initial=&declaration["initializer"];let mut parameter=declaration.clone();
        match operative::field(initial,"kind")?{
            "constant"=>{scalar(&initial["value"])?;},
            "normal"=>{scalar(&initial["mean"])?;if scalar(&initial["standard_deviation"])?<=0.0{return Err("E_MODEL: positive actual initializer scale".into());}},
            "uniform"=>{if scalar(&initial["low"])? >=scalar(&initial["high"])?{return Err("E_MODEL: nonempty actual initializer domain".into());}},
            "owned-parent"=>{let key=inherited_key(initial)?;
                let parent=parents.get(&key).ok_or("E_PERMISSION: inherited bytes are not in the file's actual acquired parent catalog")?;
                if parent["sha256"]!=initial["sha256"]||parent["shape"]!=declaration["shape"]||!parent["chunks"].is_array()||
                    parent["acquisition"]["updates"].as_u64().is_none_or(|n|n==0)||parent["acquisition"]["evidence"].as_array().is_none_or(Vec::is_empty)||parent["acquisition"]["objectives"].as_array().is_none_or(Vec::is_empty){
                    return Err("E_EVIDENCE: exact actually acquired parent and lineage required".into());}
                for field in ["bytes","chunks","sha256","acquisition"]{parameter[field]=parent[field].clone();}
                parameter.as_object_mut().ok_or("E_TYPE: parameter")?.remove("initializer");
            },
            _=>return Err("E_CAPABILITY: proposed parameter initializer has no native implementation".into()),
        }
        if declaration["trainable"]==true{trainable.insert(name.clone());}
        else if initial["kind"]!="owned-parent"{return Err("E_EVIDENCE: initialized storage cannot be frozen as acquired intelligence".into());}
        parameters.insert(name.clone(),parameter);
    }
    if trainable.is_empty(){return Err("E_INCOMPLETE: actual acquisition requires a selected new or corrected parameter".into());}
    let mut graphs=BTreeMap::new();let mut used=BTreeSet::new();let mut dependencies=BTreeMap::<String,BTreeMap<String,BTreeSet<String>>>::new();
    for(name,graph)in programs{
        b.branch()?;named(&json!(name))?;
        let inputs=graph["inputs"].as_object().ok_or("E_MODEL: native graph input roles")?;
        let local=graph["parameters"].as_object().ok_or("E_MODEL: native graph parameter edges")?;
        let nodes=graph["nodes"].as_array().ok_or("E_MODEL: actual ordered native graph nodes")?;
        let outputs=graph["outputs"].as_object().filter(|rows|!rows.is_empty()).ok_or("E_MODEL: actual native graph outputs")?;
        let contract=&boundaries[name];
        if graph["version"]!=1||graph["origin"]!="asterion-developed"||nodes.len()as u64>count(limits,"maximum_nodes")?||local.len()as u64>count(limits,"maximum_parameters")?||
            contract["owner_revision"]!="self"||contract["numeric_policy"]!="strict-reference-v1"||contract["effects"]!=json!([]){return Err("E_MODEL: pure exact owned native graph contract".into());}
        for(role,ports)in [("inputs",inputs.keys().collect::<BTreeSet<_>>()),("outputs",outputs.keys().collect::<BTreeSet<_>>())]{
            let declared=contract[role].as_object().ok_or("E_MODEL: complete native graph boundary")?;
            if declared.keys().collect::<BTreeSet<_>>()!=ports{return Err("E_MODEL: actual graph ports differ from its declared semantic contract".into());}
            for value in declared.values(){for field in ["semantic_id","native_type","schema_revision"]{named(&value[field])?;}}
        }
        let mut edges=BTreeMap::<String,Vec<usize>>::new();let mut lineage=BTreeMap::<String,BTreeSet<String>>::new();let mut total=0u64;let mut referenced=BTreeSet::new();
        for(edge,descriptor)in inputs.iter().chain(local.iter()){
            b.charge(1,0)?;named(&json!(edge))?;let dimensions=shape(&descriptor["shape"])?;let n=tensor::extent(&dimensions)?as u64;
            total=total.checked_add(n).ok_or("E_LIMIT: graph storage extent")?;
            if n>count(limits,"maximum_tensor_elements")?||total>count(limits,"maximum_total_elements")?||edges.contains_key(edge){return Err("E_RESOURCE_EXHAUSTED: graph edge collision or complete declared storage extent".into());}
            if local.contains_key(edge)&&declarations.get(edge).is_none_or(|value|value["shape"]!=descriptor["shape"]){return Err("E_MODEL: shared owned parameter topology differs between graphs".into());}
            retain(&mut residency,(edge.len()as u64).checked_mul(4).and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: actual edge type and lineage storage")?,b)?;
            edges.insert(edge.clone(),dimensions);lineage.insert(edge.clone(),if local.contains_key(edge){BTreeSet::from([edge.clone()])}else{BTreeSet::new()});
        }
        for node in nodes{
            b.branch()?;let id=named(&node["id"])?;if edges.contains_key(id){return Err("E_MODEL: duplicate computed native edge".into());}
            let args=node["inputs"].as_array().ok_or("E_MODEL: actual native input edges")?.iter().map(named).collect::<Result<Vec<_>>>()?;
            let tensors=args.iter().map(|edge|edges.get(*edge).map(Vec::as_slice).ok_or("E_MODEL: unavailable or forward native edge")).collect::<std::result::Result<Vec<_>,_>>()?;
            let calculated=infer(operative::field(node,"op")?,&tensors,&node["attrs"])?;
            if calculated!=shape(&node["shape"])?{return Err("E_MODEL: computed native tensor shape differs from declaration".into());}
            let n=tensor::extent(&calculated)?as u64;total=total.checked_add(n).ok_or("E_LIMIT: native graph activation extent")?;
            if n>count(limits,"maximum_tensor_elements")?||total>count(limits,"maximum_total_elements")?{return Err("E_RESOURCE_EXHAUSTED: complete owned graph exceeds its admitted allocation extent".into());}
            let mut parents=BTreeSet::new();for edge in args{
                for parent in &lineage[edge]{
                    b.charge(1,0)?;
                    if !parents.contains(parent){retain(&mut residency,(parent.len()as u64).checked_add(256).ok_or("E_LIMIT: actual parameter reachability membership")?,b)?;parents.insert(parent.clone());}
                }
                if !referenced.contains(edge){retain(&mut residency,(edge.len()as u64).checked_add(256).ok_or("E_LIMIT: actual referenced edge")?,b)?;referenced.insert(edge.to_owned());}
            }
            retain(&mut residency,(id.len()as u64).checked_mul(3).and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: actual computed topology state")?,b)?;
            edges.insert(id.into(),calculated);lineage.insert(id.into(),parents);
        }
        let mut reached=BTreeSet::new();let mut output_dependencies=BTreeMap::new();
        for(port,edge)in outputs{named(&json!(port))?;let edge=named(edge)?;
            if !edges.contains_key(edge)||local.contains_key(edge){return Err("E_MODEL: graph output must be an actual computed or input edge".into());}
            let members=lineage[edge].iter().try_fold(0u64,|sum,name|sum.checked_add(name.len()as u64+256).ok_or("E_LIMIT: actual retained output reachability"))?;
            retain(&mut residency,members.checked_mul(3).and_then(|n|n.checked_add(port.len()as u64+1024)).ok_or("E_LIMIT: retained curriculum dependencies")?,b)?;
            referenced.insert(edge.to_owned());reached.extend(lineage[edge].iter().cloned());output_dependencies.insert(port.clone(),lineage[edge].clone());
        }
        if reached!=local.keys().cloned().collect()||nodes.iter().any(|node|node["id"].as_str().is_none_or(|id|!referenced.contains(id))){return Err("E_MODEL: dead nodes or unreachable parameters cannot count as owned intelligence".into());}
        used.extend(reached);dependencies.insert(name.clone(),output_dependencies);
        let mut lowered=graph.clone();for(key,value)in lowered["parameters"].as_object_mut().ok_or("E_TYPE: graph parameters")?{
            *value=parameters[key].clone();value["acquisitionKey"]=json!(key);
        }graphs.insert(name.clone(),lowered);
    }
    if used!=declarations.keys().cloned().collect(){return Err("E_MODEL: proposed architecture has unreferenced parameters".into());}
    let steps=count(plan,"steps")?;let checkpoint=count(plan,"checkpoint_every")?;
    if steps>count(authority,"maximumSteps")?||checkpoint>count(&enrollment["policy"],"maximumStepsPerCall")?||count(plan,"maximum_sample_bytes")?>count(authority,"maximumSampleBytes")?{
        return Err("E_RESOURCE_EXHAUSTED: actual corpus optimization exceeds its admitted grant".into());
    }
    let stages=plan["stages"].as_array().filter(|rows|!rows.is_empty()).ok_or("E_MODEL: actual owned acquisition curriculum")?;
    if stages.len()as u64>count(authority,"maximumStages")?{return Err("E_RESOURCE_EXHAUSTED: owned curriculum extent".into());}
    let mut converted=Vec::new();let mut learned=BTreeSet::new();let mut weight=0u64;
    for(index,stage)in stages.iter().enumerate(){
        b.branch()?;let entry=named(&stage["entry"])?;let graph=graphs.get(entry).ok_or("E_MODEL: actual curriculum entry")?;
        if stage.as_object().is_none_or(|value|value.keys().map(String::as_str).collect::<BTreeSet<_>>()!=["entry","inputs","objectives","corpus","weight"].into_iter().collect()){
            return Err("E_MODEL: exact executable curriculum stage fields required".into());
        }
        let inputs=stage["inputs"].as_object().ok_or("E_MODEL: actual corpus input bindings")?;
        if inputs.keys().collect::<BTreeSet<_>>()!=graph["inputs"].as_object().ok_or("E_TYPE")?.keys().collect::<BTreeSet<_>>(){return Err("E_MODEL: corpus inputs must cover every actual graph role".into());}
        let objectives=stage["objectives"].as_array().filter(|rows|!rows.is_empty()).ok_or("E_MODEL: actual curriculum objectives")?;let mut actual=Vec::new();
        for objective in objectives{
            let port=named(&objective["output"])?;let reached=dependencies[entry].get(port).ok_or("E_MODEL: objective has no actual computed graph output")?;
            if !matches!(objective["kind"].as_str(),Some("mse"|"l1"|"huber"|"cross_entropy"|"binary_cross_entropy"|"cosine"|"ctc"|"spatial_gradient"))||scalar(&objective["weight"])?<=0.0{return Err("E_MODEL: actual native objective and positive weight required".into());}
            if objective.as_object().is_none_or(|fields|fields.keys().any(|name|!matches!(name.as_str(),"kind"|"output"|"target"|"validity"|"weight"|"class_axis"|"ignore_index"|"axis"|"epsilon"|"delta"|"distance"))){
                return Err("E_MODEL: objective fields must have actual implemented numerical semantics".into());
            }
            if objective["kind"]=="ctc" && objective.as_object().is_some_and(|fields|
                fields.keys().any(|name|!matches!(name.as_str(),"kind"|"output"|"target"|"weight"))){
                return Err("E_MODEL: blank-zero CTC accepts only its exact BTC output and packed measured label rows".into());
            }
            if objective["kind"]=="spatial_gradient" {
                if objective["distance"].as_u64().is_none_or(|d|d==0)||objective.as_object().is_some_and(|f|f.keys().any(|n|!matches!(n.as_str(),"kind"|"output"|"target"|"validity"|"weight"|"distance"))){return Err("E_MODEL: exact spatial gradient objective fields and positive distance".into());}
            }else if objective.get("distance").is_some(){return Err("E_MODEL: distance is only a spatial gradient parameter".into());}
            named(&objective["target"])?;
            learned.extend(reached.iter().cloned());let mut objective=objective.clone();
            for field in ["target","validity"]{if let Some(value)=objective.get(field).filter(|v|!v.is_null()){let pointer=named(value)?;if !pointer.starts_with('/') {objective[field]=json!(format!("/{}",pointer.replace('~',"~0").replace('/',"~1")));}}}
            actual.push(objective);
        }
        weight=weight.checked_add(count(stage,"weight")?).ok_or("E_LIMIT: curriculum schedule")?;named(&stage["corpus"])?;
        let fields=inputs.iter().map(|(name,field)|{let field=named(field)?;Ok((name.clone(),json!(if field.starts_with('/') {field.to_owned()}else{format!("/{}",field.replace('~',"~0").replace('/',"~1"))})))}).collect::<Result<serde_json::Map<_,_>>>()?;
        converted.push(json!({"name":format!("stage-{index}"),"graph":entry,"corpus":stage["corpus"],"inputs":fields,"objectives":actual,"weight":stage["weight"]}));
    }
    if !trainable.is_subset(&learned)||weight>count(authority,"maximumScheduleWeight")?{return Err("E_MODEL: complete acquisition must reach every new trainable parameter within its granted schedule".into());}
    let mut optimizer=enrollment["policy"]["optimizer"].clone();
    for(source,target,range)in [("learning_rate","learningRate","learningRateRange"),("weight_decay","weightDecay","weightDecayRange"),("gradient_clip","gradientClip","gradientClipRange")]{
        let value=scalar(&plan[source])?;let bounds=authority[range].as_array().filter(|v|v.len()==2).ok_or("E_PERMISSION: actual optimizer range grant")?;
        if value<scalar(&bounds[0])?||value>scalar(&bounds[1])?{return Err("E_PERMISSION: owned optimizer selection exceeds its granted numerical policy".into());}optimizer[target]=json!(value);
    }
    if plan["seed"].as_u64().is_none(){return Err("E_MODEL: deterministic owned acquisition stream seed".into());}
    let recipe=json!({"steps":steps,"stepsPerCheckpoint":checkpoint,"seed":plan["seed"],"trainable":trainable,"stages":converted});
    let mut policy=enrollment["policy"].clone();policy["optimizer"]=optimizer;
    if let Some(acceleration)=plan.get("acceleration"){policy["acceleration"]=acceleration.clone();}
    crate::owned_artwork_corpus::admit(architecture,&recipe,&graphs,b)?;
    crate::owned_animation_corpus::admit(architecture,&recipe,&graphs,b)?;
    crate::owned_sound_corpus::admit(architecture,&recipe,&graphs,b)?;
    let program=json!({"schema":"asterion.native-acquisition/1","origin":"asterion-developed","source":"owned-architecture-corpus",
        "architecture":architecture,"parameters":parameters,"policy":policy,"releaseAuthority":"independent-product-admission"});
    Ok(Checked{graphs,parameters:Value::Object(parameters),recipe,program})
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn native_topology_admission_checks_attention_without_allocating_fake_values(){
        let q=[1,2,4];let k=[1,3,4];let v=[1,3,4];
        assert_eq!(infer("attention",&[&q,&k,&v],&json!({"heads":2})).unwrap(),vec![1,2,4]);
        assert!(infer("attention",&[&q,&k,&v],&json!({"heads":3})).is_err());
        assert!(infer("attention",&[&q,&k,&v],&json!({"heads":2,"unimplementedMask":true})).is_err());
        assert!(infer("attention",&[&q,&k],&json!({"heads":2})).is_err());
        // A shape-only proposal is never permission to invoke an empty
        // or undersized runtime tensor.
        let empty=tensor::Tensor{shape:q.to_vec(),values:vec![]};
        let full=tensor::Tensor{shape:q.to_vec(),values:vec![0.;8]};
        assert!(tensor::primitive_shape("relu",&[&empty],&json!({})).is_err());
        assert_eq!(tensor::primitive_shape("relu",&[&full],&json!({})).unwrap(),q.to_vec());
    }
    #[test]fn native_parameter_bias_and_declared_scalar_are_actual_constraints(){
        let x=[1,2];let w=[3,2];let bias=[2];
        assert!(infer("linear",&[&x,&w,&bias],&json!({})).is_err());
        assert!(infer("add",&[&x],&json!({})).is_err());
        assert!(infer("constant",&[],&json!({"shape":[1],"values":[1e100]})).is_err());
    }
}
