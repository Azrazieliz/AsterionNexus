//! A genuine independently trainable lifted specialist. Capacity is in
//! actual hidden-width operators, not a count of inactive metadata slots.
//! The sole terminal base residual starts neutral and can be bypassed as a
//! unit, so older competence and optional inactive computation stay separate.
use super::*;

pub(super) struct Branch{
    pub nodes:Vec<Value>,pub parameters:serde_json::Map<String,Value>,pub output:String
}
pub(super) fn build(id:&str,attachment:&str,dimensions:&[usize],width:usize,depth:usize,heads:usize,
    causal:bool,optional:&Value,b:&mut Budget<'_>)->Result<Branch>{
    if !matches!(dimensions.len(),2|3)||width==0||depth==0||dimensions.iter().any(|n|*n==0)||
        heads>0&&(dimensions.len()!=3||width%heads!=0){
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
        let matrix=parameter(&format!("{stem}.weight"),json!([width,width]),json!({"kind":"normal","mean":0.0,
            "standard_deviation":1.0/libm::sqrt(width as f64*depth as f64)}))?;
        let at=format!("{prefix}.{stem}.normalized");let projected=format!("{prefix}.{stem}.projected");
        let activation=format!("{prefix}.{stem}.activated");let next=format!("{prefix}.{stem}.hidden");
        nodes.push(json!({"id":at,"op":"rms_norm","inputs":[last,norm],"shape":hidden,"attrs":{"epsilon":1e-6}}));
        nodes.push(json!({"id":projected,"op":"linear","inputs":[at,matrix],"shape":hidden,"attrs":{}}));
        nodes.push(json!({"id":activation,"op":"silu","inputs":[projected],"shape":hidden,"attrs":{}}));
        let value=if heads>0{
            let attended=format!("{prefix}.{stem}.attended");
            nodes.push(json!({"id":attended,"op":"attention","inputs":[activation,activation,activation],"shape":hidden,
                "attrs":{"heads":heads,"causal":causal}}));attended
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
        let branch=build("wider","base",&[1,3,4],16,3,0,false,&json!({"optionalSpecialist":"wider"}),&mut b)?;
        // Use the actual declared operator dimensions, not a capacity label.
        let count=branch.parameters.values().map(|p|p["shape"].as_array().unwrap().iter().map(|v|v.as_u64().unwrap()).product::<u64>()).sum::<u64>();
        assert_eq!(count,4+2*4*16+2*(16*16+16));
        assert_eq!(branch.parameters["parameter/evolution.wider.deep.project.weight"]["initializer"]["value"],0.0);
        assert_eq!(branch.nodes.last().unwrap()["attrs"],json!({"optionalSpecialist":"wider"}));
        assert!(branch.nodes[..branch.nodes.len()-1].iter().all(|n|n["attrs"].get("optionalSpecialist").is_none()));
        Ok(())
    }
}
