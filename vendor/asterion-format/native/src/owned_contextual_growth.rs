//! Resource-admitted contextual specialist growth. Only new unsigned plans
//! choose a compact independently learned attention projection. Historical
//! signed plans retain their original exact pointwise topology.
use crate::Result;
use serde_json::{json,Value};

pub(crate) fn spec(component:&Value)->Value{
    let mut row=json!({"id":component["id"],"width":component["width"],"depth":component["depth"]});
    if component.get("attentionRank").is_some(){
        row["attentionRank"]=component["attentionRank"].clone();
        row["attentionHeads"]=component["attentionHeads"].clone();
    }
    row
}
pub(crate) fn rank(row:&Value,width:u64)->Result<Option<u64>>{
    if row.get("attentionRank").is_none()&&row.get("attentionHeads").is_none(){return Ok(None);}
    let heads=row["attentionHeads"].as_u64().filter(|n|*n>0).ok_or("E_SHAPE: contextual specialist head extent")?;
    let rank=row["attentionRank"].as_u64().filter(|n|*n>0&&*n<=width&&*n%heads==0).ok_or("E_SHAPE: compact learned attention rank")?;
    if width%heads!=0{return Err("E_SHAPE: specialist head partition".into());}
    Ok(Some(rank))
}
pub(crate) fn fields(row:&Value,width:u64,component:&mut Value)->Result<()>{
    let contextual=row.get("attentionRank").is_some()||row.get("attentionHeads").is_some();
    let expected=if contextual{5}else{3};
    if row.as_object().is_none_or(|m|m.len()!=expected||m.keys().any(|k|!matches!(k.as_str(),"id"|"width"|"depth"|"attentionRank"|"attentionHeads"))){
        return Err("E_MODEL: exact ordinary contextual specialist specification".into());
    }
    if let Some(rank)=rank(row,width)?{
        component["attentionHeads"]=row["attentionHeads"].clone();
        component["attentionRank"]=json!(rank);
    }else if contextual{return Err("E_MODEL: incomplete contextual specialist plan".into());}
    Ok(())
}
pub(crate) fn layer_elements(width:u64,rank:u64)->Result<u64>{
    width.checked_mul(width).and_then(|n|n.checked_add(width))
        .and_then(|n|width.checked_mul(rank).and_then(|v|v.checked_mul(4)).and_then(|v|n.checked_add(v)))
        .ok_or_else(||"E_LIMIT: actual contextual specialist matrix dimensions".into())
}
pub(crate) struct Choice{pub width:u64,pub depth:u64,pub heads:u64,pub rank:u64,pub parameters:u64,pub activation:u64,pub work:u64}
fn gcd(mut a:u64,mut z:u64)->u64{while z>0{let r=a%z;a=z;z=r;}a}
/// Include real compact Q/K/V/output weights, attention interactions and
/// activation workspace in the grant. Reduce candidate width if needed;
/// never silently remove the existing model or count its inactive weights.
pub(crate) fn choose(width:u64,depth_goal:u64,channels:u64,positions:u64,cap:u64,memory:u64,work:u64)->Option<Choice>{
    let mut width=width;
    while width>0{
        let proposal=(||{
            let heads=gcd(width,(width/128).max(1));
            let rank=(width/4/heads*heads).max(heads);
            let base=channels.checked_mul(width)?.checked_mul(2)?.checked_add(channels)?;
            let layer=layer_elements(width,rank).ok()?;
            let per=positions.checked_mul(8)?;
            let attention=positions.checked_mul(positions)?.checked_mul(rank)?.checked_mul(8)?;
            let layer_work=layer.checked_mul(per)?.checked_add(attention)?;
            let base_work=base.checked_mul(per)?;
            let depth=depth_goal.min(1+cap.checked_sub(base)?/layer).min(1+work.checked_sub(base_work)?/layer_work);
            let activation=positions.checked_mul(width.checked_add(rank)?)?.checked_mul(32)?;
            if depth<2||activation>memory{return None;}
            let parameters=base.checked_add((depth-1).checked_mul(layer)?)?;
            let work=base_work.checked_add((depth-1).checked_mul(layer_work)?)?;
            Some(Choice{width,depth,heads,rank,parameters,activation,work})
        })();
        if proposal.is_some(){return proposal}
        width/=2;
    }
    None
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn resource_fit_is_exact_and_old_plan_is_unchanged(){
        let x=choose(4096,10,384,1024,180_000_000,256<<20,2_000_000_000_000).unwrap();
        assert_eq!(x.rank%x.heads,0);assert!(x.rank<=x.width&&x.depth>=2);
        assert_eq!(x.parameters,384+2*384*x.width+(x.depth-1)*(x.width*x.width+x.width+4*x.width*x.rank));
        assert!(x.work<=2_000_000_000_000&&x.activation<=256<<20&&x.parameters<=180_000_000);
        let old=json!({"id":"prior","width":32,"depth":3,"attentionHeads":0});
        assert_eq!(spec(&old),json!({"id":"prior","width":32,"depth":3}));
        let mut new=json!({"attentionHeads":0});
        fields(&json!({"id":"new","width":64,"depth":3,"attentionHeads":4,"attentionRank":16}),64,&mut new).unwrap();
        assert_eq!(new,json!({"attentionHeads":4,"attentionRank":16}));
    }
}
