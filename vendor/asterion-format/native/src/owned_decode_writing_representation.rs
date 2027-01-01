//! Compact, real acquired Writer encoder representations. These are learned
//! contextual activations, not textual labels, factual propositions, owner
//! judgments or inferred canonical identities. Only the exact immutable
//! completed literal and the signed encoder may contribute.
use super::*;

/// A row crop is safe only when every encoder operation is row-local or
/// attention with the exact key mask derived from the input PAD token.
/// Positional coordinates in the verified one-dimensional grid retain their
/// absolute indices. Nothing changes the parameter bank or learned extent.
pub(super) fn masked_encoder(graph:&Value,input:&str,pad:usize,extent:usize)->bool{
    let Some(rows)=graph["nodes"].as_array()else{return false};
    if extent<2||graph["inputs"].as_object().is_none_or(|v|v.len()!=1)||
        graph["inputs"][input]["shape"]!=json!([1,extent]){return false;}
    let mut pad_masks=BTreeSet::<&str>::new();let mut masks=BTreeSet::<&str>::new();let mut row_masks=BTreeSet::<&str>::new();let mut attention=0usize;
    for row in rows{
        let Some(id)=row["id"].as_str()else{return false};
        let Some(op)=row["op"].as_str()else{return false};
        let Some(args)=row["inputs"].as_array()else{return false};
        let shape=&row["shape"];
        match op{
            "not_equal"=>{
                if args.len()!=1||args[0]!=input||row["attrs"]["scalar"].as_u64()!=Some(pad as u64)||shape!=&json!([1,extent]){
                    return false
                }
                pad_masks.insert(id);
            },
            "reshape"=>{
                if args.len()!=1||!args[0].as_str().is_some_and(|id|pad_masks.contains(id))||
                    row["attrs"]["shape"]!=*shape{return false}
                if shape==&json!([1,1,1,extent]){masks.insert(id);}
                else if shape==&json!([1,extent,1]){row_masks.insert(id);}
                else{return false}
            },
            "attention"=>{
                if args.len()!=4||!args[3].as_str().is_some_and(|id|masks.contains(id)){return false}
                attention+=1;
            },
            "position_grid"=>{
                if !args.is_empty()||row["attrs"]["spatial"]!=json!([extent])||shape[1]!=extent as u64{return false;}
            },
            "embedding"|"add"|"rms_norm"|"linear"|"silu"|"mul"=>{},
            _=>return false,
        }
        // The actual encoder's final per-token mask is a separate broadcast
        // [1, rows, 1], not an attention-key mask. Admit that row-local
        // multiplication only; a reduction or key-mask misuse is unsafe.
        if args.iter().any(|a|a.as_str().is_some_and(|v|row_masks.contains(v)))&&
            (op!="mul"||args.len()!=2||args.iter().filter(|a|a.as_str().is_some_and(|v|row_masks.contains(v))).count()!=1){
            return false;
        }
        if args.iter().any(|a|a.as_str().is_some_and(|v|masks.contains(v)))&&op!="attention"{return false}
        // Except the mask constructions, every transient must stay on the
        // same exact token axis. A hidden reduction across rows is refused.
        if !matches!(op,"not_equal"|"reshape")&&
            shape.as_array().is_none_or(|s|s.len()!=3||s[0]!=1||s[1]!=extent as u64){return false}
    }
    attention>0&&!masks.is_empty()
}

/// Check that each cross-attention in the actual decoder consumes the same
/// native context mask, and nothing else joins context rows into a token
/// reduction. Self-attention on the fixed causal output axis is unchanged.
pub(super) fn masked_decoder(graph:&Value,token:&str,context:usize)->bool{
    let Some(rows)=graph["nodes"].as_array()else{return false};
    let Some(tokens)=graph["inputs"][token]["shape"][1].as_u64()else{return false};
    if graph["inputs"]["native"]["shape"][1]!=context as u64||graph["inputs"]["native_mask"]["shape"]!=json!([1,1,1,context]){return false}
    let mut context_edges=BTreeSet::from(["native"]);let mut text_edges=BTreeSet::from([token]);let mut attended=0usize;
    let Some(parameters)=graph["parameters"].as_object()else{return false};
    for row in rows{
        let Some(id)=row["id"].as_str()else{return false};let Some(op)=row["op"].as_str()else{return false};
        let Some(args)=row["inputs"].as_array()else{return false};
        let args=args.iter().map(Value::as_str).collect::<Option<Vec<_>>>();
        let Some(args)=args else{return false};
        if op=="attention"{
            if args.len()<3||!text_edges.contains(args[0]){return false}
            let kc=context_edges.contains(args[1]);let vc=context_edges.contains(args[2]);
            if kc||vc{
                if !kc||!vc||args.len()!=4||args[3]!="native_mask"{return false}
                attended+=1;
            }else if !text_edges.contains(args[1])||!text_edges.contains(args[2])||args.len()!=3||
                row["attrs"]["causal"]!=true{return false}
            text_edges.insert(id);continue;
        }
        if !matches!(op,"embedding"|"position_grid"|"add"|"rms_norm"|"linear"|"silu"|"mul"){return false;}
        if args.iter().any(|a|!context_edges.contains(a)&&!text_edges.contains(a)&&!parameters.contains_key(*a)){return false}
        let from_context=args.iter().any(|a|context_edges.contains(a));
        let from_text=args.iter().any(|a|text_edges.contains(a));
        if from_context&&from_text{return false}
        let shape=&row["shape"];let Some(rows)=shape.as_array()else{return false};
        if rows.len()!=3||rows[0]!=1{return false}
        if from_context{if rows[1]!=context as u64{return false}context_edges.insert(id);}
        else{if rows[1]!=tokens{return false}text_edges.insert(id);}
    }
    attended>0
}

fn unit(values:&mut [f64]){
    let norm=values.iter().map(|x|x*x).sum::<f64>().sqrt();
    if norm.is_finite()&&norm>1e-12{for v in values{*v/=norm;}}
    else{values.fill(0.);}
}

/// Retain ordered first/second-half contrast and pooled content from every
/// admitted actual text token. Exclude only BOS, EOS and PAD; no source
/// token is truncated. Layer-normalized row directions reduce trivial
/// magnitude variation. No output activation tensor traverses JNI.
pub(super) fn pool(output:&Tensor,token_count:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if output.shape.len()!=3||output.shape[0]!=1||token_count<3||token_count>output.shape[1]||
        output.shape[1].checked_mul(output.shape[2])!=Some(output.values.len()){
        return Err("E_TYPE: actual Writer contextual representation extent".into())
    }
    let width=output.shape[2];if width<2{return Err("E_MODEL: acquired Writer representation channels".into())}
    let active=token_count-2;let first=active.div_ceil(2);let last=active-first;
    b.reserve((width as u64).checked_mul(96).ok_or("E_LIMIT: Writer compact representation")?)?;
    let mut left=vec![0f64;width];let mut right=vec![0f64;width];let mut row=vec![0f64;width];
    for (i,samples) in output.values[width..(token_count-1)*width].chunks_exact(width).enumerate(){
        b.charge((width as u64).checked_mul(4).and_then(|v|v.checked_add(1)).ok_or("E_LIMIT: Writer contextual representation work")?,c)?;
        let mean=samples.iter().map(|v|*v as f64).sum::<f64>()/width as f64;
        if !mean.is_finite(){return Err("E_MODEL: non-finite Writer latent".into())}
        for (out,&v) in row.iter_mut().zip(samples){*out=v as f64-mean;}
        unit(&mut row);
        let side=if i<first{&mut left}else{&mut right};
        for (sum,&v) in side.iter_mut().zip(&row){*sum+=v;}
    }
    let mut content=left.iter().zip(&right).map(|(a,z)|(a+z)/active as f64).collect::<Vec<_>>();
    let mut transition=if last==0{vec![0.;width]}else{left.iter().zip(&right).map(|(a,z)|z/last as f64-a/first as f64).collect::<Vec<_>>()};
    unit(&mut content);unit(&mut transition);
    let useful=content.iter().any(|x|x.abs()>1e-12);
    Ok(json!({"schema":"asterion.writing-context-representation/1","width":width,
        "tokenCount":token_count,"observedTokens":active,"content":content,"transition":transition,
        "usable":useful,"acquiredContextActivations":true,"semanticIdentityEstablished":false,
        "independentAcceptance":false,"canonicalWrite":false}))
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn padding_and_boundary_tokens_are_not_context_evidence()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let a=Tensor::new(vec![1,6,3],vec![8.,8.,8.,2.,0.,1.,1.,4.,0.,0.,1.,3.,100.,-100.,0.,9.,8.,7.])?;
        let p=pool(&a,5,&mut b,&c)?;
        let z=Tensor::new(vec![1,5,3],a.values[..15].to_vec())?;
        assert_eq!(p,pool(&z,5,&mut b,&c)?);
        assert_eq!(p["observedTokens"],3);
        assert_eq!(p["semanticIdentityEstablished"],false);
        Ok(())
    }
    #[test]fn actual_writer_graph_masks_admit_only_row_preserving_context_crop()->Result<()>{
        let root=std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../../../app/src/main/assets/asterion");
        for version in 1..=7{
            let v:Value=serde_json::from_slice(&std::fs::read(root.join(format!("writing-graphs-v{version}.json")))?)?;
            let graphs=&v["architecture"]["programs"];
            let encoder=&graphs["request-encoder"];let decoder=&graphs["request-decoder"];
            assert!(masked_encoder(encoder,"tokens",0,2944));assert!(masked_decoder(decoder,"tokens",2944));
            let mut changed=encoder.clone();
            let attention=changed["nodes"].as_array_mut().unwrap().iter_mut().find(|r|r["op"]=="attention").unwrap();
            attention["inputs"].as_array_mut().unwrap().pop();
            assert!(!masked_encoder(&changed,"tokens",0,2944));
            let mut changed=encoder.clone();
            let row_mask=changed["nodes"].as_array_mut().unwrap().iter_mut()
                .find(|r|r["op"]=="reshape"&&r["shape"]==json!([1,2944,1])).unwrap();
            row_mask["shape"]=json!([1,1,2944]);row_mask["attrs"]["shape"]=row_mask["shape"].clone();
            assert!(!masked_encoder(&changed,"tokens",0,2944));
        }
        Ok(())
    }
}
