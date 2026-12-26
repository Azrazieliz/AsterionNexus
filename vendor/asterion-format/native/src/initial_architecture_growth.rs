//! Construct and independently reconstruct native graph successors.
//! This is an algebraic topology proof, never a claim of learned improvement.
//! Surviving tensors retain their port contracts and optimizer identities.
use super::*;

pub(super) const PLAN: &str = "asterion.native-component-expansion-plan/1";
pub(super) const RECORD: &str = "asterion.native-component-expansion/1";

/// Production profile records carry feature meanings as well as dimensions
/// (for example class order, phoneme symbols, physical frames and codec
/// integration). Fresh examples may change; those meanings cannot silently
/// change underneath an exact inherited computational representation.
pub(super) fn same_profile_contracts(before:&Value,after:&Value)->bool{
    let (Some(before),Some(after))=(before.as_object(),after.as_object())else{return false;};
    before.keys().chain(after.keys()).filter(|key|key.ends_with("Profile")||key.as_str()=="recognitionSupervision")
        .all(|key|before.get(key)==after.get(key))
}

fn name(value:&Value,key:&str)->Result<String>{
    let value=operative::field(value,key)?;
    if value.is_empty()||value.len()>128||!value.bytes().all(|c|c.is_ascii_alphanumeric()||matches!(c,b'.'|b'_'|b'-')){
        return Err("E_TYPE: bounded native component identity".into())
    }
    Ok(value.to_owned())
}
fn positive(value:&Value,key:&str)->Result<usize>{
    usize::try_from(value[key].as_u64().filter(|n|*n>0).ok_or("E_SHAPE: positive component extent")?).map_err(Into::into)
}
fn digest(value:&Value,b:&mut Budget<'_>)->Result<String>{
    let length=host::count_json(value,b.limits.memory_bytes,b.cancellation())?;
    b.charge(length as u64*3,0)?;
    Ok(format!("{:x}",Sha256::digest(host::encode_json(value,length,b.cancellation())?)))
}
fn elements(shape:&Value)->Result<u64>{
    shape.as_array().ok_or("E_SHAPE: component shape")?.iter().try_fold(1u64,|n,v|
        n.checked_mul(v.as_u64().filter(|n|*n>0).ok_or("E_SHAPE: component axis")?).ok_or_else(||"E_LIMIT: component extent".into()))
}

/// Rank alone does not distinguish an image feature from an attention mask.
/// A spatial insertion must follow a real NCHW convolution, possibly through
/// operations which preserve that layout. Reshaped token/mask grids are not
/// inferred to be images merely because they happen to have four axes.
fn spatial_feature(graph:&Value,edge:&str,b:&mut Budget<'_>)->Result<bool>{
    let mut spatial=std::collections::BTreeMap::<String,Value>::new();
    for node in graph["nodes"].as_array().ok_or("E_MODEL: spatial graph nodes")?{
        b.branch()?;let id=operative::field(node,"id")?;
        let shape=&node["shape"];
        let spatial_rank=shape.as_array().is_some_and(|axes|(3..=5).contains(&axes.len()));
        let inputs=node["inputs"].as_array().ok_or("E_MODEL: spatial graph operands")?;
        let first=inputs.first().and_then(Value::as_str).and_then(|key|spatial.get(key));
        let same=first.is_some_and(|before|before==shape);
        let feature=spatial_rank&&match operative::field(node,"op")?{
            "conv"|"conv_transpose"=>true,
            "group_norm"|"silu"|"sigmoid"|"tanh"|"relu"|"softplus"|"clamp"=>same,
            "add"|"sub"|"mul"|"div"=>inputs.iter().any(|key|key.as_str().and_then(|key|spatial.get(key)).is_some_and(|before|before==shape)),
            "slice"|"pad"|"bilinear"=>first.is_some_and(|before|before[0]==shape[0]&&before[1]==shape[1]),
            _=>false,
        };
        if id==edge{return Ok(feature)}
        if feature{spatial.insert(id.to_owned(),shape.clone());}
    }
    Ok(false)
}

/// Resource ceilings derive from the already admitted host memory and private
/// storage capability. These are admission ceilings, not architecture defaults.
pub(super) fn limits(request:&Value,b:&Budget<'_>)->Value{
    let metadata=(b.limits.memory_bytes/4096).max(1);
    let storage=request["authority"]["maximumStorageBytes"].as_u64().unwrap_or(b.limits.memory_bytes);
    // Graph extent also includes ephemeral activations. The span store accounts
    // actual masters, moments and transactional writes independently; a graph
    // declaration is not a reservation of all these arrays simultaneously.
    let numerical=(storage.max(b.limits.memory_bytes)/4).max(1);
    json!({"maximum_nodes":metadata,"maximum_parameters":metadata,
        "maximum_tensor_elements":numerical,"maximum_total_elements":numerical})
}

/// The returned architecture can be admitted, acquired, lowered and reopened
/// by the existing paths. Branch parameters are normal owned parameters, not
/// external models, executable source text or privileged operators.
#[path="initial_deep_specialist.rs"] mod deep_specialist;
pub(crate) fn construct(proposal:&Value,plan:&Value,b:&mut Budget<'_>)->Result<Value>{
    exact(plan,&["schema","components"])?;
    if plan["schema"]!=PLAN{return Err("E_TYPE: native component expansion plan".into())}
    let components=plan["components"].as_array().filter(|v|!v.is_empty()).ok_or("E_MODEL: actual component expansions")?;
    let cost=value_bytes(proposal,b.limits.memory_bytes,0)?.checked_mul(3)
        .and_then(|n|n.checked_add(components.len()as u64*2048)).ok_or("E_LIMIT: architecture construction metadata")?;
    if cost>b.limits.memory_bytes/2{return Err("E_RESOURCE_EXHAUSTED: architecture construction metadata".into())}
    b.charge(cost.div_ceil(32),0)?;
    let parent=digest(&proposal["architecture"],b)?;
    let mut replaced=false;let mut result=proposal.clone();let mut identities=BTreeSet::new();let mut added=BTreeSet::new();let mut count=0u64;let mut spatial=false;let mut deep=false;
    for spec in components{
        b.branch()?;let mut fields=vec!["id","graph","edge","width","depth","attentionHeads","causal"];
        let factor=spec["representation"]=="factor-linear/1";
        let adapter=spec.get("adapter").is_some();
        if adapter{
            fields.push("adapter");
            if spec["adapter"]!=true||spec.get("representation").is_some()||spec.get("gate").is_some()||
                spec.get("matchResponse").is_some()||spec["depth"]!=1||spec["attentionHeads"]!=0{
                return Err("E_INCOMPATIBLE: neutral low-rank adapter is one independently trainable projection pair".into());
            }
        }
        let gated=if let Some(gate)=spec.get("gate"){
            fields.push("gate");
            if gate!="sigmoid-projection/1"||factor{return Err("E_TYPE: hidden projection gate".into())}
            true
        }else{false};
        if factor{
            fields.push("retire");
            if components.len()!=1||spec.get("mirrors").is_some()||spec.get("matchResponse").is_some()||
                spec["depth"]!=1||spec["attentionHeads"]!=0{
                return Err("E_INCOMPATIBLE: one private projection per rank reduction".into())
            }
        }
        let replace=if let Some(mode)=spec.get("representation"){
            if !factor&&mode!="replace-activation/1"{return Err("E_TYPE: unsupported representation correspondence".into())}
            fields.push("representation");replaced=true;true
        }else{false};
        if let Some(op)=spec.get("matchResponse"){
            fields.push("matchResponse");
            if !replace||components.len()!=1||!matches!(op.as_str(),Some("silu"|"tanh"|"relu"|"softplus"|"sigmoid"))||
                !proposal["acquisition"]["stages"].as_array().is_some_and(|stages|stages.iter().any(|s|s["entry"]==spec["graph"])){
                return Err("E_INCOMPATIBLE: response matching needs one replacement on a teaching graph".into())
            }
        }
        let optional=if let Some(value)=spec.get("optionalSpecialist"){
            fields.push("optionalSpecialist");
            if value!=true||replace{return Err("E_INCOMPATIBLE: only neutral additive specialists can be bypassed".into());}true
        }else{false};
        let deep_residual=if let Some(mode)=spec.get("deepResidual"){
            fields.push("deepResidual");
            if mode!=true||replace||adapter||gated||factor{return Err("E_INCOMPATIBLE: deep specialist is an independent neutral additive component".into());}
            deep=true;true
        }else{false};
        let attention_rank=if spec.get("attentionRank").is_some(){
            fields.push("attentionRank");
            if !deep_residual{return Err("E_INCOMPATIBLE: independently learned attention requires a lifted specialist".into());}
            Some(positive(spec,"attentionRank")?)
        }else{None};
        let hidden_rank=if spec.get("hiddenRank").is_some(){
            fields.push("hiddenRank");
            if !deep_residual{return Err("E_INCOMPATIBLE: independently learned nonlinear bottleneck requires a lifted specialist".into());}
            Some(positive(spec,"hiddenRank")?)
        }else{None};
        if spec.get("mirrors").is_some(){fields.push("mirrors");}
        if spec.get("spatialKernel").is_some(){fields.push("spatialKernel");}exact(spec,&fields)?;
        let id=name(spec,"id")?;
        if !identities.insert(id.clone()){return Err("E_CONFLICT: repeated expansion identity".into())}
        let residual_attributes=if optional{json!({"optionalSpecialist":id})}else{json!({})};
        let mut targets=vec![(operative::field(spec,"graph")?.to_owned(),operative::field(spec,"edge")?.to_owned())];
        if let Some(mirrors)=spec.get("mirrors"){
            for mirror in mirrors.as_array().ok_or("E_TYPE: shared component mirrors")?{
                exact(mirror,&["graph","edge"])?;
                let graph=operative::field(mirror,"graph")?.to_owned();
                if targets.iter().any(|(old,_)|old==&graph){return Err("E_CONFLICT: one component insertion per graph".into())}
                targets.push((graph,operative::field(mirror,"edge")?.to_owned()));
            }
        }
        let width=positive(spec,"width")?;let depth=positive(spec,"depth")?;
        let heads=usize::try_from(spec["attentionHeads"].as_u64().ok_or("E_SHAPE: attention heads")?)?;
        let causal=spec["causal"].as_bool().ok_or("E_TYPE: attention causality")?;
        for (target_index,(graph,edge)) in targets.into_iter().enumerate(){
        b.branch()?;
        let original=result["architecture"]["programs"].get(&graph).ok_or("E_MODEL: existing expansion graph required")?.clone();
        let nodes=original["nodes"].as_array().ok_or("E_MODEL: ordered expansion graph")?;
        let position=nodes.iter().position(|v|v["id"].as_str()==Some(edge.as_str()));
        let shape=if let Some(i)=position{nodes[i]["shape"].clone()}else{
            let input=original["inputs"].get(&edge).ok_or("E_MODEL: expansion edge must already exist")?;
            if input["dtype"]=="int32"||input["conversion"].is_object(){return Err("E_TYPE: numerical feature edge required".into())}
            input["shape"].clone()
        };
        let dimensions:Vec<usize>=serde_json::from_value(shape.clone())?;
        if !(2..=5).contains(&dimensions.len())||dimensions.contains(&0)||heads>0&&(dimensions.len()!=3||width%heads!=0){
            return Err("E_SHAPE: feature branch rank or attention head partition".into())
        }
        // A rank-three sequence is not automatically a 1D convolution.
        // The explicit kernel and recovered spatial provenance distinguish
        // it from historical linear feature plans. Native convolution
        // primitives already support one, two and three spatial dimensions.
        let is_spatial=dimensions.len()>=4||spec.get("spatialKernel").is_some();
        let spatial_axes=if is_spatial{dimensions.len().checked_sub(2).ok_or("E_SHAPE: convolution feature rank")?}else{0};
        let kernel=if is_spatial{
            if causal||heads!=0||!(1..=3).contains(&spatial_axes)||!spatial_feature(&original,&edge,b)?{
                return Err("E_INCOMPATIBLE: spatial growth requires a recovered native convolution feature and no spatial attention".into())
            }
            // Every selected offset must have a possible path to the
            // acquired grid, including a real volume or temporal signal.
            let kernel=if spec.get("spatialKernel").is_some(){positive(spec,"spatialKernel")?}else{3};
            let maximum=dimensions[2..].iter().copied().min().ok_or("E_SHAPE: spatial extent")?.checked_mul(2).and_then(|n|n.checked_sub(1)).ok_or("E_LIMIT: spatial receptive extent")?;
            if kernel%2==0||kernel>maximum{return Err("E_SHAPE: odd spatial kernel must have observable support on this feature grid".into())}
            spatial=true;kernel
        }else{1};
        if adapter&&is_spatial&&kernel!=1{return Err("E_SHAPE: spatial low-rank adapter is a pointwise projection".into());}
        let channel_axis=if is_spatial{1}else{dimensions.len()-1};let channels=dimensions[channel_axis];
        let fan=(0..spatial_axes).try_fold(channels,|n,_|n.checked_mul(kernel).ok_or("E_LIMIT: spatial parameter fan-in"))?;
        let up_shape=if is_spatial{let mut shape=vec![width,channels];shape.resize(2+spatial_axes,kernel);shape}else{vec![]};
        let down_shape=if is_spatial{let mut shape=vec![channels,width];shape.resize(2+spatial_axes,1);shape}else{vec![]};
        let spatial_stride=vec![1usize;spatial_axes];let spatial_padding=vec![kernel/2;spatial_axes];let point_padding=vec![0usize;spatial_axes];
        let node_bound=depth.checked_mul((if is_spatial{4}else if heads==0{5}else{6})+if gated{3}else{0}).ok_or("E_LIMIT: expansion depth")?;
        let predicted=value_bytes(&result,b.limits.memory_bytes,0)?.checked_add((node_bound as u64).checked_mul(2048).ok_or("E_LIMIT: topology bytes")?)
            .ok_or("E_LIMIT: expanded topology metadata")?;
        if predicted>b.limits.memory_bytes/2{return Err("E_RESOURCE_EXHAUSTED: expanded topology metadata".into())}
        let mut hidden=dimensions.clone();hidden[channel_axis]=width;
        // A replacement consumes the PRE-activation feature and
        // rewires every user of the old unary output. Preserve its typed
        // external port, never the numerical identity of the old function.
        // Factor a private dense projection into two trainable matrices.
        // The authenticated predecessor keeps its own original matrix. Its
        // bias, if present, still belongs to the final projection.
        let mut input_channels=channels;
        let mut bias=None;
        let mut last=if factor{
            let old=&nodes[position.ok_or("E_MODEL: dense reduction edge")?];
            let matrix=operative::field(spec,"retire")?;
            let args=old["inputs"].as_array().ok_or("E_MODEL: dense projection")?;
            let descriptor=&result["architecture"]["parameters"][matrix];
            if is_spatial||old["op"]!="linear"||!(2..=3).contains(&args.len())||args[1]!=matrix||
                descriptor["dtype"]!="f32le"||descriptor["trainable"]!=true||
                original["parameters"][matrix]["shape"]!=descriptor["shape"]||
                !proposal["acquisition"]["stages"].as_array().is_some_and(|rows|rows.iter().any(|r|r["entry"]==graph)){
                return Err("E_INCOMPATIBLE: factor a trained matrix on an acquisition graph".into())
            }
            let [rows,cols]:[usize;2]=serde_json::from_value(descriptor["shape"].clone())?;
            if rows!=channels||cols==0||width as u128*(rows as u128+cols as u128)>=rows as u128*cols as u128{
                return Err("E_SHAPE: factor rank must strictly reduce learned storage".into())
            }
            let mut uses=0usize;
            for (name,g) in result["architecture"]["programs"].as_object().ok_or("E_MODEL: program catalog")?{
                if name!=&graph&&g["parameters"].get(matrix).is_some()||
                    g["outputs"].as_object().is_none_or(|o|o.values().any(|v|v==matrix)){
                    return Err("E_INCOMPATIBLE: shared or public matrices cannot be retired".into())
                }
                for n in g["nodes"].as_array().ok_or("E_MODEL: reduction nodes")?{
                    b.charge(1,0)?;
                    uses+=n["inputs"].as_array().ok_or("E_MODEL: reduction inputs")?.iter().filter(|v|v.as_str()==Some(matrix)).count();
                }
            }
            if uses!=1{return Err("E_INCOMPATIBLE: factorization requires a private linear map".into())}
            for map in ["parameters","source"]{
                let catalog=if map=="source"{&mut result["architecture"]["source"]["parameterNames"]}else{&mut result["architecture"]["parameters"]};
                catalog.as_object_mut().and_then(|o|o.remove(matrix)).ok_or("E_MODEL: retired parameter registration")?;
            }
            result["architecture"]["programs"][&graph]["parameters"].as_object_mut().and_then(|o|o.remove(matrix)).ok_or("E_MODEL: retired graph matrix")?;
            bias=args.get(2).cloned();
            input_channels=cols;
            args[0].as_str().ok_or("E_MODEL: dense input")?.to_owned()
        }else if replace{
            let i=position.ok_or("E_INCOMPATIBLE: replacement needs an existing nonlinear edge")?;
            let old=&nodes[i];
            if target_index==0&&spec.get("matchResponse").is_some_and(|op|op!=&old["op"]){
                return Err("E_INTEGRITY: requested teacher differs from the authenticated predecessor activation".into())
            }
            if is_spatial||!matches!(old["op"].as_str(),Some("gelu"|"silu"|"tanh"|"relu"|"softplus"|"sigmoid"))||
                old["inputs"].as_array().is_none_or(|a|a.len()!=1)||
                (dimensions.len()==3&&heads>0&&!causal){
                return Err("E_INCOMPATIBLE: replacement requires a pointwise feature or causal sequence".into())
            }
            let source=old["inputs"][0].as_str().ok_or("E_TYPE: activation input")?;
            let predecessor=nodes[..i].iter().find(|row|row["id"]==source).or_else(||original["inputs"].get(source))
                .ok_or("E_INCOMPATIBLE: missing predecessor feature")?;
            if predecessor["shape"]!=shape||predecessor["dtype"]=="int32"||predecessor.get("conversion").is_some(){
                return Err("E_INCOMPATIBLE: feature type or shape changed".into())
            }
            source.to_owned()
        }else{edge.clone()};
        let mut new_nodes=Vec::new();let mut declarations=serde_json::Map::new();
        if deep_residual{
            if is_spatial{return Err("E_INCOMPATIBLE: deep lifted specialist currently uses exact sequence features".into());}
            let branch=deep_specialist::build(&id,&last,&dimensions,width,depth,heads,causal,attention_rank,hidden_rank,&residual_attributes,b)?;
            for (key,descriptor) in &branch.parameters{
                if target_index==0{
                    if proposal["architecture"]["parameters"].get(key).is_some()||result["architecture"]["parameters"].get(key).is_some()||!added.insert(key.clone()){
                        return Err("E_CONFLICT: retained parameter identity cannot be replaced by deep specialty".into());
                    }
                    count=count.checked_add(elements(&descriptor["shape"])?).ok_or("E_LIMIT: deep specialty parameter count")?;
                }else if !added.contains(key)||result["architecture"]["parameters"][key]!=*descriptor{
                    return Err("E_INCOMPATIBLE: deep specialty mirrors require identical parameter dimensions".into());
                }
            }
            new_nodes=branch.nodes;declarations=branch.parameters;last=branch.output;
        }else{
        for layer in 0..depth{
            b.branch()?;let prefix=format!("evolution.{id}.{layer}");
            let norm=format!("parameter/{prefix}.norm");let up=format!("parameter/{prefix}.up");let down=format!("parameter/{prefix}.down");
            let mut parameters=vec![
                (up.clone(),if is_spatial{json!(up_shape)}else{json!([width,input_channels])},json!({"kind":"normal","mean":0.0,"standard_deviation":1.0/libm::sqrt(if factor{input_channels as f64}else{fan as f64})})),
                (down.clone(),if is_spatial{json!(down_shape)}else{json!([channels,width])},
                    if replace{json!({"kind":"normal","mean":0.0,"standard_deviation":1.0/libm::sqrt(width as f64)})}
                    else{json!({"kind":"constant","value":0.0})}),
            ];
            let gate=format!("parameter/{prefix}.gate");
            if gated{
                let (_,gate_shape,gate_init)=parameters[0].clone();
                parameters.push((gate.clone(),gate_shape,gate_init));
            }
            if !is_spatial&&!factor&&!adapter{parameters.push((norm.clone(),json!([channels]),json!({"kind":"constant","value":1.0})));}
            for (key,s,init) in parameters{
                let descriptor=json!({"shape":s,"dtype":"f32le","trainable":true,"initializer":init});
                if target_index==0{
                    if proposal["architecture"]["parameters"].get(&key).is_some()||result["architecture"]["parameters"].get(&key).is_some()||!added.insert(key.clone()){
                        return Err("E_CONFLICT: existing parameter identity cannot be replaced by expansion".into())
                    }
                    count=count.checked_add(elements(&s)?).ok_or("E_LIMIT: expanded parameter count")?;
                }else if !added.contains(&key)||result["architecture"]["parameters"][&key]!=descriptor{
                    return Err("E_INCOMPATIBLE: shared component mirrors require identical feature and parameter dimensions".into())
                }
                declarations.insert(key,descriptor);
            }
            let normalized=format!("{prefix}.normalized");let lifted=format!("{prefix}.lifted");let nonlinear=format!("{prefix}.nonlinear");
            let projected=format!("{prefix}.projected");let residual=format!("{prefix}.residual");
            if adapter{
                // Exact zero down projection gives a neutral residual at
                // initialization. The acquired feature path and its existing
                // optimizer slots are retained in the authenticated parent.
                if is_spatial{
                    new_nodes.push(json!({"id":lifted,"op":"conv","inputs":[last,up],"shape":hidden,"attrs":{"stride":spatial_stride,"padding":point_padding}}));
                    new_nodes.push(json!({"id":projected,"op":"conv","inputs":[lifted,down],"shape":shape,"attrs":{"stride":spatial_stride,"padding":point_padding}}));
                }else{
                    new_nodes.push(json!({"id":lifted,"op":"linear","inputs":[last,up],"shape":hidden,"attrs":{}}));
                    new_nodes.push(json!({"id":projected,"op":"linear","inputs":[lifted,down],"shape":shape,"attrs":{}}));
                }
                new_nodes.push(json!({"id":residual,"op":"add","inputs":[last,projected],"shape":shape,"attrs":residual_attributes}));
                last=residual;
                continue;
            }
            if factor{
                new_nodes.push(json!({"id":lifted,"op":"linear","inputs":[last,up],"shape":hidden,"attrs":{}}));
                let mut args=vec![json!(lifted),json!(down)];
                if let Some(b)=&bias{args.push(b.clone())}
                new_nodes.push(json!({"id":projected,"op":"linear","inputs":args,"shape":shape,"attrs":{}}));
                last=projected;
                continue;
            }
            if is_spatial{
                new_nodes.push(json!({"id":lifted,"op":"conv","inputs":[last,up],"shape":hidden,"attrs":{"stride":spatial_stride,"padding":spatial_padding}}));
            }else{
                new_nodes.push(json!({"id":normalized,"op":"rms_norm","inputs":[last,norm],"shape":shape,"attrs":{"epsilon":1e-6}}));
                new_nodes.push(json!({"id":lifted,"op":"linear","inputs":[normalized,up],"shape":hidden,"attrs":{}}));
            }
            new_nodes.push(json!({"id":nonlinear,"op":"silu","inputs":[lifted],"shape":hidden,"attrs":{}}));
            let nonlinear=if gated{
                let logits=format!("{prefix}.gate-logits");let mask=format!("{prefix}.gate-mask");
                let product=format!("{prefix}.gated");
                if is_spatial{
                    new_nodes.push(json!({"id":logits,"op":"conv","inputs":[last,gate],"shape":hidden,"attrs":{"stride":spatial_stride,"padding":spatial_padding}}));
                }else{
                    new_nodes.push(json!({"id":logits,"op":"linear","inputs":[normalized,gate],"shape":hidden,"attrs":{}}));
                }
                new_nodes.push(json!({"id":mask,"op":"sigmoid","inputs":[logits],"shape":hidden,"attrs":{}}));
                new_nodes.push(json!({"id":product,"op":"mul","inputs":[nonlinear,mask],"shape":hidden,"attrs":{}}));
                product
            }else{nonlinear};
            let transformed=if heads>0{
                let attended=format!("{prefix}.attended");
                new_nodes.push(json!({"id":attended,"op":"attention","inputs":[nonlinear,nonlinear,nonlinear],"shape":hidden,"attrs":{"heads":heads,"causal":causal}}));
                attended
            }else{nonlinear};
            if is_spatial{
                new_nodes.push(json!({"id":projected,"op":"conv","inputs":[transformed,down],"shape":shape,"attrs":{"stride":spatial_stride,"padding":point_padding}}));
            }else{
                new_nodes.push(json!({"id":projected,"op":"linear","inputs":[transformed,down],"shape":shape,"attrs":{}}));
            }
            if replace{
                last=projected;
                continue;
            }
            new_nodes.push(json!({"id":residual,"op":"add","inputs":[last,projected],"shape":shape,"attrs":residual_attributes}));
            last=residual;
        }
        }
        // Every old consumer is rebound, including public outputs. Input ports,
        // tokenization, objective names and canonical parameter keys stay exact.
        let mut rewritten=Vec::new();let insertion=position.map(|i|i+1).unwrap_or(0);
        for (i,node) in nodes.iter().enumerate(){
            if replace&&Some(i)==position{continue}
            if i==insertion{rewritten.extend(new_nodes.iter().cloned());}
            let mut node=node.clone();
            if i>=insertion{for input in node["inputs"].as_array_mut().ok_or("E_MODEL: operator edges")?{
                if input.as_str()==Some(edge.as_str()){*input=json!(last);}
            }}
            rewritten.push(node);
        }
        if insertion==nodes.len(){rewritten.extend(new_nodes);}
        let target=&mut result["architecture"]["programs"][&graph];target["nodes"]=json!(rewritten);
        for output in target["outputs"].as_object_mut().ok_or("E_MODEL: graph outputs")?.values_mut(){
            if output.as_str()==Some(edge.as_str()){*output=json!(last);}
        }
        for (key,descriptor) in &declarations{
            target["parameters"][key]=json!({"shape":descriptor["shape"],"dtype":"f32le","owned_name":key.strip_prefix("parameter/").unwrap_or(key)});
        }
        for (key,descriptor) in declarations{
            result["architecture"]["parameters"][&key]=descriptor;
            result["architecture"]["source"]["parameterNames"][&key]=json!(key.strip_prefix("parameter/").unwrap_or(&key));
        }
        }
    }
    // Production graph cuts use stable topological ordinals. Alpha-rename
    // only after every requested insertion so plan edges still name the
    // authenticated predecessor, then rewrite every consumer consistently.
    for graph in result["architecture"]["programs"].as_object_mut().ok_or("E_MODEL: native programs")?.values_mut(){
        let nodes=graph["nodes"].as_array_mut().ok_or("E_MODEL: native nodes")?;
        let mut aliases=std::collections::BTreeMap::new();
        for (i,node) in nodes.iter().enumerate(){
            let old=operative::field(node,"id")?;
            if aliases.insert(old.to_owned(),format!("value/{i:08}")).is_some(){return Err("E_CONFLICT: expansion node identity collision".into())}
        }
        for node in nodes{
            b.branch()?;node["id"]=json!(aliases[operative::field(node,"id")?]);
            for input in node["inputs"].as_array_mut().ok_or("E_MODEL: node inputs")?{
                if let Some(alias)=input.as_str().and_then(|id|aliases.get(id)){*input=json!(alias);}
            }
        }
        for output in graph["outputs"].as_object_mut().ok_or("E_MODEL: graph outputs")?.values_mut(){
            if let Some(alias)=output.as_str().and_then(|id|aliases.get(id)){*output=json!(alias);}
        }
    }
    // Grow declaration limits to the actual proposal. Native admission still
    // compares them with independent resource grants before any computation.
    let arch=&mut result["architecture"];let mut max_nodes=0u64;let mut max_local=0u64;let mut max_tensor=0u64;let mut max_total=0u64;
    for graph in arch["programs"].as_object().ok_or("E_MODEL: native programs")?.values(){
        let mut total=0u64;
        max_nodes=max_nodes.max(graph["nodes"].as_array().ok_or("E_MODEL: native nodes")?.len()as u64);
        max_local=max_local.max(graph["parameters"].as_object().ok_or("E_MODEL: native parameters")?.len()as u64);
        for value in graph["inputs"].as_object().ok_or("E_MODEL: inputs")?.values()
            .chain(graph["parameters"].as_object().ok_or("E_MODEL: parameters")?.values())
            .chain(graph["nodes"].as_array().ok_or("E_MODEL: nodes")?.iter()){
            b.branch()?;let n=elements(&value["shape"])?;max_tensor=max_tensor.max(n);total=total.checked_add(n).ok_or("E_LIMIT: graph storage")?;
        }max_total=max_total.max(total);
    }
    max_local=max_local.max(arch["parameters"].as_object().ok_or("E_MODEL: parameter catalog")?.len()as u64);
    for (field,n) in [("maximum_nodes",max_nodes),("maximum_parameters",max_local),("maximum_tensor_elements",max_tensor),("maximum_total_elements",max_total)]{
        arch["limits"][field]=json!(arch["limits"][field].as_u64().unwrap_or(0).max(n));
    }
    arch["source"]["nativeEvolution"]=json!({"schema":RECORD,"parentArchitectureSha256":parent,"plan":plan,
        "newParameters":added,"newLearnedParameters":count,"behaviorAtInitialization":if replaced{"changed-requires-independent-preservation"}else{"residual-identity-over-finite-operands"},"empiricallyQualified":false});
    // This is the actual production extractor, including E02's view-batched
    // shared encoder and the protected endpoint's exact decoder. It rejects
    // unsupported cut crossings and missing mirrors before any acquisition.
    if spatial||deep||arch["profile"]=="E09"{super::bootstrap_lower::validate_spatial_expansion(arch,b)?;}
    else if replaced&&matches!(arch["profile"].as_str(),Some("E01"|"E02")){super::bootstrap_lower::validate_visual_architecture(arch,b)?;}
    Ok(result)
}

pub(super) fn transition(source:&Value,request:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let before=&source["proposal"]["architecture"];let after=&request["proposal"]["architecture"];
    let record=&after["source"]["nativeEvolution"];
    if record==&before["source"]["nativeEvolution"]{return Ok(None)}
    if record["schema"]!=RECORD{return Err("E_INCOMPATIBLE: unproved architecture transition".into())}
    let rebuilt=construct(&source["proposal"],&record["plan"],b)?;
    // A new acquisition has its own independently approved evidence and asset
    // preparation. Do not copy the predecessor's approval or supervised data
    // into it. Computational shape/name authority and acquired token meaning
    // remain exact; normal per-profile admission validates the fresh sources.
    for key in ["ownedArchitecture","parameterNames","nativeEvolution"]{
        if rebuilt["architecture"]["source"][key]!=after["source"][key]{
            return Err("E_INCOMPATIBLE: successor changed retained computational identity".into())
        }
    }
    if before["source"]["ownedAssets"]["tokenizer"]!=after["source"]["ownedAssets"]["tokenizer"]{
        return Err("E_INCOMPATIBLE: acquired token identities cannot change during exact expansion".into())
    }
    if !same_profile_contracts(&before["source"],&after["source"]){
        return Err("E_INCOMPATIBLE: neutral component expansion must preserve the acquired production profile contracts".into())
    }
    let mut rebuilt=rebuilt["architecture"].clone();rebuilt["source"]=after["source"].clone();
    if rebuilt!=*after{return Err("E_INCOMPATIBLE: successor differs from independently reconstructed neutral expansion".into())}
    let mut migration=record.clone();migration["qualityEvaluated"]=json!(false);
    Ok(Some(migration))
}

/// A new optional specialist may be taught with the actual base and its
/// selected branch only. Other retained specialists stay in the immutable
/// parameter/checkpoint roster, but do not execute or acquire gradients.
pub(crate) fn apply_optional_training_routes(checked:&mut crate::owned_graph::Checked,plan:&Value,b:&mut Budget<'_>)->Result<()>{
    let selected=plan["components"].as_array().ok_or("E_MODEL: actual specialist growth roster")?.iter()
        .filter(|row|row["optionalSpecialist"]==true)
        .map(|row|operative::field(row,"id").map(str::to_owned)).collect::<Result<BTreeSet<_>>>()?;
    if selected.is_empty(){return Ok(());}
    if checked.recipe.get("exclusiveParameters").is_none(){return Err("E_PERMISSION: specialist training needs exact independently selected parameter slots".into());}
    let mut routes=serde_json::Map::new();let mut reached=BTreeSet::new();
    for stage in checked.recipe["stages"].as_array().ok_or("E_MODEL: specialist teaching stages")?{
        let name=operative::field(stage,"graph")?;let g=checked.graphs.get(name).ok_or("E_MODEL: actual specialist teaching graph")?;
        let mut declared=BTreeSet::new();
        for row in g["nodes"].as_array().ok_or("E_MODEL: specialist teaching graph nodes")?{
            b.branch()?;
            if let Some(value)=row["attrs"].get("optionalSpecialist"){declared.insert(value.as_str().ok_or("E_TYPE: optional specialist name")?.to_owned());}
        }
        if !declared.is_empty(){
            let route=selected.intersection(&declared).cloned().collect::<BTreeSet<_>>();
            reached.extend(route.iter().cloned());routes.insert(name.to_owned(),json!(route));
        }
    }
    if reached!=selected{return Err("E_MODEL: selected optional specialty has no actual teaching graph".into());}
    checked.recipe["specialistTrainingRoutes"]=Value::Object(routes);Ok(())
}

pub(super) fn adapter_roster(request:&Value)->Result<BTreeSet<String>>{
    let mode=request["authority"]["adapterFocus"].as_str().ok_or("E_PERMISSION: isolated growth learning selection")?;
    if !matches!(mode,"adapter-only/1"|"new-components-only/1")||request["authority"].get("refinementFocus").is_some(){
        return Err("E_PERMISSION: exact dedicated growth acquisition selection".into());
    }
    let record=&request["proposal"]["architecture"]["source"]["nativeEvolution"];
    if record["schema"]!=RECORD||record["plan"]["components"].as_array().is_none_or(|rows|rows.is_empty()||
        rows.iter().any(|row|row.get("representation").is_some()||mode=="adapter-only/1"&&row["adapter"]!=true))||
        record["behaviorAtInitialization"]!="residual-identity-over-finite-operands"{
        return Err("E_INCOMPATIBLE: isolated component learning requires neutral additive growth, not a replaced parent path".into());
    }
    let mut migration=record.clone();migration["qualityEvaluated"]=json!(false);
    check_record(&migration,request)
}
pub(super) fn check_record(growth:&Value,request:&Value)->Result<BTreeSet<String>>{
    exact(growth,&["schema","parentArchitectureSha256","plan","newParameters","newLearnedParameters","behaviorAtInitialization","empiricallyQualified","qualityEvaluated"])?;
    let mut record=growth.clone();record.as_object_mut().ok_or("E_TYPE: growth record")?.remove("qualityEvaluated");
    let replacement=growth["plan"]["components"].as_array().is_some_and(|rows|rows.iter().any(|r|matches!(r["representation"].as_str(),Some("replace-activation/1"|"factor-linear/1"))));
    let expected=if replacement{"changed-requires-independent-preservation"}else{"residual-identity-over-finite-operands"};
    if growth["schema"]!=RECORD||growth["qualityEvaluated"]!=false||growth["empiricallyQualified"]!=false||
        growth["behaviorAtInitialization"]!=expected||
        record!=request["proposal"]["architecture"]["source"]["nativeEvolution"]||
        operative::field(growth,"parentArchitectureSha256")?.parse::<Digest>()?==Digest::default(){
        return Err("E_INTEGRITY: exact authenticated architecture growth record".into())
    }
    let mut names=BTreeSet::new();let mut total=0u64;
    for value in growth["newParameters"].as_array().filter(|v|!v.is_empty()).ok_or("E_MODEL: expanded parameter set")?{
        let name=value.as_str().ok_or("E_TYPE: new parameter identity")?;
        if !names.insert(name.to_owned()){return Err("E_INTEGRITY: duplicate expansion parameter".into())}
        total=total.checked_add(elements(&request["proposal"]["architecture"]["parameters"][name]["shape"])?).ok_or("E_LIMIT: expanded elements")?;
    }
    if growth["newLearnedParameters"]!=total{return Err("E_INTEGRITY: expanded parameter count".into())}
    Ok(names)
}

#[cfg(test)]
mod spatial_specialist_growth {
    use super::*;
    #[test]
    fn neutral_acquisition_roster_covers_real_spatial_ranks_independently(){
        let cancelled=AtomicBool::new(false);
        for rank in 1..=3{
            let mut shape=vec![1,4];shape.resize(rank+2,5);
            let mut original_weights=vec![4,4];original_weights.resize(rank+2,1);
            let mut up=vec![8,4];up.resize(rank+2,3);
            let mut down=vec![4,8];down.resize(rank+2,1);
            let predecessor=json!({"architecture":{"profile":"E07",
                "source":{"parameterNames":{"parameter/old":"old"}},"limits":{},
                "parameters":{"parameter/old":{"shape":original_weights,"dtype":"f32le","trainable":true}},
                "programs":{"teaching":{"inputs":{"x":{"shape":shape,"dtype":"f32le"}},
                    "parameters":{"parameter/old":{"shape":original_weights,"dtype":"f32le","owned_name":"old"}},
                    "nodes":[{"id":"feature","op":"conv","inputs":["x","parameter/old"],"shape":shape,
                        "attrs":{"stride":vec![1;rank],"padding":vec![0;rank]}}],"outputs":{"value":"feature"}}}}});
            let plan=json!({"schema":PLAN,"components":[{"id":"specialist","graph":"teaching","edge":"feature",
                "width":8,"depth":2,"attentionHeads":0,"causal":false,"spatialKernel":3}]});
            let mut budget=Budget::new(Limits::default(),&cancelled);
            let expanded=construct(&predecessor,&plan,&mut budget).unwrap();
            let parameters=&expanded["architecture"]["parameters"];
            assert_eq!(parameters["parameter/evolution.specialist.0.up"]["shape"],json!(up));
            assert_eq!(parameters["parameter/evolution.specialist.1.down"]["shape"],json!(down));
            assert_eq!(parameters["parameter/old"],predecessor["architecture"]["parameters"]["parameter/old"]);
            let req=json!({"authority":{"adapterFocus":"new-components-only/1"},"proposal":expanded});
            let names=adapter_roster(&req).unwrap();assert_eq!(names.len(),4);assert!(!names.contains("parameter/old"));
            let graph=&req["proposal"]["architecture"]["programs"]["teaching"];
            let mut shapes=std::collections::BTreeMap::<String,Vec<usize>>::new();
            for field in ["inputs","parameters"]{for(name,row)in graph[field].as_object().unwrap(){shapes.insert(name.clone(),serde_json::from_value(row["shape"].clone()).unwrap());}}
            for node in graph["nodes"].as_array().unwrap(){
                let operands=node["inputs"].as_array().unwrap().iter().map(|name|shapes[name.as_str().unwrap()].as_slice()).collect::<Vec<_>>();
                let actual=crate::owned_inference::primitive_shape_only(node["op"].as_str().unwrap(),&operands,&node["attrs"]).unwrap();
                assert_eq!(json!(actual),node["shape"]);shapes.insert(node["id"].as_str().unwrap().into(),actual);
            }
        }
    }
}
