//! A genuine independently trainable lifted specialist. Capacity is in
//! actual hidden-width operators, not a count of inactive metadata slots.
//! The sole terminal base residual starts neutral and can be bypassed as a
//! unit, so older competence and optional inactive computation stay separate.
use super::*;

pub(super) struct Branch{
    pub nodes:Vec<Value>,pub parameters:serde_json::Map<String,Value>,pub output:String
}
pub(super) fn build(id:&str,attachment:&str,dimensions:&[usize],width:usize,depth:usize,heads:usize,
    causal:bool,attention_rank:Option<usize>,hidden_rank:Option<usize>,optional:&Value,b:&mut Budget<'_>)->Result<Branch>{
    if !matches!(dimensions.len(),2|3)||width==0||depth==0||dimensions.iter().any(|n|*n==0)||
        heads>0&&(dimensions.len()!=3||width%heads!=0)||
        attention_rank.is_some_and(|rank|heads==0||depth<2||rank==0||rank>width||rank%heads!=0)||
        hidden_rank.is_some_and(|rank|depth<2||rank==0||rank>width){
        return Err("E_SHAPE: independent deep sequence specialist extent".into());
    }
    let channels=*dimensions.last().ok_or("E_SHAPE: specialist attachment channels")?;
    let shape=json!(dimensions);let mut lifted_shape=dimensions.to_vec();*lifted_shape.last_mut().unwrap()=width;
    let hidden=json!(lifted_shape);
    let prefix=format!("evolution.{id}.deep");
    let mut parameters=serde_json::Map::new();let mut nodes=Vec::<Value>::new();
    let mut parameter=|suffix:&str,shape:Value,init:Value|->Result<String>{
        b.branch()?;let name=format!("parameter/{prefix}.{suffix}");
        if parameters.insert(name.clone(),json!({"shape":shape,"dtype":"f32le","trainable":true,"initializer":init})).is_some(){
            return Err("E_CONFLICT: deep specialist parameter".into());
        }
        Ok(name)
    };
    let base_norm=parameter("base.norm",json!([channels]),json!({"kind":"constant","value":1.0}))?;
    let lift=parameter("lift.weight",json!([width,channels]),json!({"kind":"normal","mean":0.0,"standard_deviation":1.0/libm::sqrt(channels as f64)}))?;
    let terminal=parameter("project.weight",json!([channels,width]),json!({"kind":"constant","value":0.0}))?;
    let base=format!("{prefix}.base");let input=format!("{prefix}.lifted");let mut last=format!("{prefix}.hidden");
    nodes.push(json!({"id":base,"op":"rms_norm","inputs":[attachment,base_norm],"shape":shape,"attrs":{"epsilon":1e-6}}));
    nodes.push(json!({"id":input,"op":"linear","inputs":[base,lift],"shape":hidden,"attrs":{}}));
    nodes.push(json!({"id":last,"op":"silu","inputs":[input],"shape":hidden,"attrs":{}}));
    for index in 0..depth-1{
        let stem=format!("block.{index}");
        let norm=parameter(&format!("{stem}.norm"),json!([width]),json!({"kind":"constant","value":1.0}))?;
        let at=format!("{prefix}.{stem}.normalized");let projected=format!("{prefix}.{stem}.projected");
        let activation=format!("{prefix}.{stem}.activated");let next=format!("{prefix}.{stem}.hidden");
        nodes.push(json!({"id":at,"op":"rms_norm","inputs":[last,norm],"shape":hidden,"attrs":{"epsilon":1e-6}}));
        if let Some(rank)=hidden_rank{
            // A learned nonlinear bottleneck, not a rank label or frozen
            // approximation of an unlearned dense matrix. Wide residual
            // state is preserved while most hidden arithmetic occurs at rank.
            let mut shape=lifted_shape.clone();*shape.last_mut().unwrap()=rank;
            let compact=json!(shape);
            let down=parameter(&format!("{stem}.factor.down.weight"),json!([rank,width]),json!({"kind":"normal","mean":0.0,
                "standard_deviation":1.0/libm::sqrt(width as f64)}))?;
            let up=parameter(&format!("{stem}.factor.up.weight"),json!([width,rank]),json!({"kind":"normal","mean":0.0,
                "standard_deviation":1.0/libm::sqrt(rank as f64*depth as f64)}))?;
            let reduced=format!("{prefix}.{stem}.factor.reduced");let mixed=format!("{prefix}.{stem}.factor.mixed");
            nodes.push(json!({"id":reduced,"op":"linear","inputs":[at,down],"shape":compact,"attrs":{}}));
            nodes.push(json!({"id":mixed,"op":"silu","inputs":[reduced],"shape":compact,"attrs":{}}));
            nodes.push(json!({"id":projected,"op":"linear","inputs":[mixed,up],"shape":hidden,"attrs":{}}));
        }else{
            let matrix=parameter(&format!("{stem}.weight"),json!([width,width]),json!({"kind":"normal","mean":0.0,
                "standard_deviation":1.0/libm::sqrt(width as f64*depth as f64)}))?;
            nodes.push(json!({"id":projected,"op":"linear","inputs":[at,matrix],"shape":hidden,"attrs":{}}));
        }
        nodes.push(json!({"id":activation,"op":"silu","inputs":[projected],"shape":hidden,"attrs":{}}));
        let value=if heads>0{
            let attended=format!("{prefix}.{stem}.attended");
            if let Some(rank)=attention_rank{
                // Independent learned relations with a reduced attention
                // embedding. Unlike self-similarity over one shared vector,
                // queries can seek a distinct key, and values can convey
                // different information. The actual attention work is
                // proportional to rank, not the widened specialist width.
                let mut shape=lifted_shape.clone();*shape.last_mut().unwrap()=rank;
                let compact=json!(shape);
                let mut inputs=Vec::new();
                for port in ["query","key","value"]{
                    let weight=parameter(&format!("{stem}.attention.{port}.weight"),json!([rank,width]),
                        json!({"kind":"normal","mean":0.0,"standard_deviation":1.0/libm::sqrt(width as f64)}))?;
                    let projected=format!("{prefix}.{stem}.attention.{port}");
                    nodes.push(json!({"id":projected,"op":"linear","inputs":[activation,weight],"shape":compact,"attrs":{}}));
                    inputs.push(projected);
                }
                let context=format!("{prefix}.{stem}.attention.context");
                nodes.push(json!({"id":context,"op":"attention","inputs":inputs,"shape":compact,
                    "attrs":{"heads":heads,"causal":causal}}));
                let weight=parameter(&format!("{stem}.attention.output.weight"),json!([width,rank]),
                    json!({"kind":"normal","mean":0.0,"standard_deviation":1.0/libm::sqrt(rank as f64)}))?;
                nodes.push(json!({"id":attended,"op":"linear","inputs":[context,weight],"shape":hidden,"attrs":{}}));
            }else{
                // Replay the historical signed topology byte-for-byte.
                nodes.push(json!({"id":attended,"op":"attention","inputs":[activation,activation,activation],"shape":hidden,
                    "attrs":{"heads":heads,"causal":causal}}));
            }
            attended
        }else{activation};
        nodes.push(json!({"id":next,"op":"add","inputs":[last,value],"shape":hidden,"attrs":{}}));
        last=next;
    }
    let projected=format!("{prefix}.terminal");let output=format!("{prefix}.residual");
    nodes.push(json!({"id":projected,"op":"linear","inputs":[last,terminal],"shape":shape,"attrs":{}}));
    nodes.push(json!({"id":output,"op":"add","inputs":[attachment,projected],"shape":shape,"attrs":optional}));
    Ok(Branch{nodes,parameters,output})
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]
    fn actual_hidden_width_capacity_and_neutral_terminal()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:1_000_000,read_bytes:1_000_000,memory_bytes:16<<20,depth:64,output_bytes:1_000_000,branches:10_000},&cancel);
        let branch=build("wider","base",&[1,3,4],16,3,0,false,None,None,&json!({"optionalSpecialist":"wider"}),&mut b)?;
        // Use the actual declared operator dimensions, not a capacity label.
        let count=branch.parameters.values().map(|p|p["shape"].as_array().unwrap().iter().map(|v|v.as_u64().unwrap()).product::<u64>()).sum::<u64>();
        assert_eq!(count,4+2*4*16+2*(16*16+16));
        assert_eq!(branch.parameters["parameter/evolution.wider.deep.project.weight"]["initializer"]["value"],0.0);
        assert_eq!(branch.nodes.last().unwrap()["attrs"],json!({"optionalSpecialist":"wider"}));
        assert!(branch.nodes[..branch.nodes.len()-1].iter().all(|n|n["attrs"].get("optionalSpecialist").is_none()));
        Ok(())
    }
    #[test]
    fn contextual_specialist_has_independent_low_rank_qkvo_and_exact_neutral_cut()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:1_000_000,read_bytes:1_000_000,memory_bytes:16<<20,depth:64,output_bytes:1_000_000,branches:10_000},&cancel);
        let tag=json!({"optionalSpecialist":"context"});
        let historic=build("context","base",&[1,6,12],64,3,4,true,None,None,&tag,&mut b)?;
        let contextual=build("context","base",&[1,6,12],64,3,4,true,Some(16),None,&tag,&mut b)?;
        assert!(historic.parameters.iter().all(|(k,v)|contextual.parameters.get(k)==Some(v)));
        let extra=contextual.parameters.iter().filter(|(k,_)|!historic.parameters.contains_key(*k))
            .map(|(_,v)|v["shape"].as_array().unwrap().iter().map(|n|n.as_u64().unwrap()).product::<u64>()).sum::<u64>();
        assert_eq!(extra,2*4*64*16);
        let attention=contextual.nodes.iter().filter(|n|n["op"]=="attention").collect::<Vec<_>>();
        assert_eq!(attention.len(),2);
        for n in attention{
            assert_eq!(n["shape"],json!([1,6,16]));assert_eq!(n["attrs"]["causal"],true);
            let args=n["inputs"].as_array().unwrap();assert_ne!(args[0],args[1]);assert_ne!(args[1],args[2]);
        }
        assert_eq!(contextual.nodes.last().unwrap()["attrs"],tag);
        assert_eq!(contextual.parameters["parameter/evolution.context.deep.project.weight"]["initializer"]["value"],0.0);
        assert!(build("bad","base",&[1,6,12],64,3,4,true,Some(15),None,&tag,&mut b).is_err());
        Ok(())
    }

    #[test]fn compact_hidden_layers_keep_wide_state_and_use_real_trainable_factors()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:1_000_000,read_bytes:1_000_000,memory_bytes:16<<20,depth:64,output_bytes:1_000_000,branches:10_000},&cancel);
        let tag=json!({"optionalSpecialist":"compact"});
        let normal=build("compact","base",&[1,6,12],64,4,4,false,Some(16),None,&tag,&mut b)?;
        let compact=build("compact","base",&[1,6,12],64,4,4,false,Some(16),Some(8),&tag,&mut b)?;
        let count=|branch:&Branch|branch.parameters.values().map(|p|p["shape"].as_array().unwrap().iter().map(|v|v.as_u64().unwrap()).product::<u64>()).sum::<u64>();
        assert_eq!(count(&normal)-count(&compact),3*(64*64-2*64*8));
        assert_eq!(compact.parameters["parameter/evolution.compact.deep.block.0.factor.down.weight"]["shape"],json!([8,64]));
        assert_eq!(compact.parameters["parameter/evolution.compact.deep.block.0.factor.up.weight"]["shape"],json!([64,8]));
        assert_eq!(compact.nodes.iter().find(|r|r["id"]=="evolution.compact.deep.block.0.factor.mixed").unwrap()["shape"],json!([1,6,8]));
        assert_eq!(compact.nodes.last().unwrap()["shape"],json!([1,6,12]));
        assert_eq!(compact.parameters["parameter/evolution.compact.deep.project.weight"]["initializer"]["value"],0.0);
        Ok(())
    }

}
