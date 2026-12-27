//! Pure, bounded NCHW transformations shared by the fitted Knowledge export
//! and the visual producer. Coefficients belong to the signed Knowledge file.
use crate::{operative::Budget, Result};
use serde_json::{json,Value};
use std::collections::BTreeSet;
#[path="visual_style_rank.rs"] pub(crate) mod style_rank;

pub(crate) type Rgb = [f64;3];
#[derive(serde::Serialize,serde::Deserialize,Clone)]
#[serde(tag="kind",deny_unknown_fields)]
pub(crate) enum Transfer {
    Tone { quantiles: Vec<Rgb> },
    Layout { side: usize, residual: Vec<Rgb> },
    Affine { rows: [[f64;4];3] },
}
impl Transfer {
    pub(crate) fn profile(&self)->&'static str {
        match self { Self::Affine{..}=>"K02",Self::Layout{..}=>"K03",Self::Tone{..}=>"K04" }
    }
    pub(crate) fn validate(&self)->Result<()> {
        let bounded=|x:&f64|x.is_finite() && x.abs()<=1.;
        let valid=match self {
            Self::Affine{rows}=>rows.iter().flatten().all(|v|v.is_finite()&&v.abs()<=8.),
            Self::Layout{side,residual}=>matches!(*side,2|4|8)&&residual.len()==side*side&&residual.iter().flatten().all(bounded),
            Self::Tone{quantiles}=>matches!(quantiles.len(),5|17|33)&&quantiles.iter().flatten().all(|v|bounded(v)&&*v>=0.)
                &&quantiles.windows(2).all(|p|(0..3).all(|c|p[0][c]<=p[1][c])),
        };
        if !valid{return Err("E_INTEGRITY: unsupported or unstable visual operator".into());} Ok(())
    }
    pub(crate) fn predict(&self,rgb:Rgb,x:f64,y:f64,rank:Rgb)->Rgb {
        match self {
            Self::Affine{rows}=>std::array::from_fn(|c|{
                let r=rows[c];r[3]+r[0]*rgb[0]+r[1]*rgb[1]+r[2]*rgb[2]
            }),
            Self::Tone{quantiles:q}=>std::array::from_fn(|c|{
                let z=rank[c].clamp(0.,1.)*(q.len()-1) as f64;
                let i=(z as usize).min(q.len()-2);let t=z-i as f64;
                q[i][c]*(1.-t)+q[i+1][c]*t
            }),
            Self::Layout{side,residual:r}=>{
                let axis=|v:f64|{
                    let p=(v*(*side as f64)-0.5).clamp(0.,(*side-1) as f64);
                    let i=(p as usize).min(*side-2);(i,p-i as f64)
                };
                let (i,u)=axis(x);let(j,v)=axis(y);let a=j*side+i;let d=a+side;
                std::array::from_fn(|c|rgb[c]+(1.-v)*((1.-u)*r[a][c]+u*r[a+1][c])+v*((1.-u)*r[d][c]+u*r[d+1][c]))
            }
        }
    }
}

pub(crate) fn apply(tensor:Value,models:&Value,b:&mut Budget<'_>)->Result<Value>{
    apply_in_frame(tensor,models,true,b)
}
pub(crate) fn apply_in_frame(tensor:Value,models:&Value,whole:bool,b:&mut Budget<'_>)->Result<Value>{
    apply_in_artwork_frame(tensor,models,whole,None,b)
}
pub(crate) fn apply_in_artwork_frame(mut tensor:Value,models:&Value,whole:bool,global:Option<&style_rank::GlobalToneRanks>,b:&mut Budget<'_>)->Result<Value>{
    if models.is_null(){return Ok(tensor)}
    let ops=models.as_array().filter(|v|v.len()<=4).ok_or("E_LIMIT: visual operator roster")?;
    if ops.is_empty(){return Ok(tensor)}
    if ops[0]["model"]["kind"]=="CharacterRegions"{
        if ops[1..].iter().any(|r|r["model"]["kind"]=="CharacterRegions"){return Err("E_CONFLICT: one Character per appearance frame".into())}
        let extent=crate::native_program::value_bytes(&tensor,b.limits.memory_bytes,0)?;
        let roster=crate::native_program::value_bytes(models,1<<20,0)?;
        let free=b.limits.memory_bytes.checked_sub(extent+roster*3+65536).ok_or("E_RESOURCE_EXHAUSTED: appearance constraint")?;
        b.charge(extent.div_ceil(8)+roster,0)?;
        return b.with_memory_cap(free,|b|{
            let remainder=Value::Array(ops[1..].to_vec());
            // Character identity conditioning belongs before the actual
            // acquired K04 rendering transform. Applying unstyled RGB after
            // Tone would undo the selected artistic palette. Leave the old
            // non-style ordering intact for existing Methodology/Theme laws.
            if ops[1..].iter().any(|r|r["model"]["kind"]=="Tone"&&r["strength"].as_f64().is_some_and(|x|x>0.)){
                let mut conditioned=tensor.clone();
                crate::knowledge_appearance::constrain(&tensor,&mut conditioned,&ops[0],b)?;
                return apply_in_artwork_frame(conditioned,&remainder,whole,global,b);
            }
            let mut out=apply_in_artwork_frame(tensor.clone(),&remainder,whole,global,b)?;
            crate::knowledge_appearance::constrain(&tensor,&mut out,&ops[0],b)?;
            Ok(out)
        })
    }
    let shape=tensor["shape"].as_array().filter(|s|s.len()==4&&s[0]==1&&matches!(s[1].as_u64(),Some(3|4)))
        .ok_or("E_TYPE: NCHW RGB or RGBA required")?;
    let dim=|i:usize|shape[i].as_u64().filter(|n|(1..=65536).contains(n)).ok_or("E_SHAPE: visual operator");
    let (channels,h,w)=(dim(1)? as usize,dim(2)? as usize,dim(3)? as usize);
    let n=w.checked_mul(h).filter(|n|*n<=usize::MAX/4).ok_or("E_LIMIT: image plane")?;
    let values=tensor["values"].as_array_mut().filter(|v|v.len()==n*channels).ok_or("E_SHAPE: image values")?;
    let sample=|v:&Value|->Result<f64>{Ok((v.as_f64().filter(|v|v.is_finite()).ok_or("E_TYPE: finite decoder sample")?.clamp(-1.,1.)+1.)*0.5)};
    let mut seen=BTreeSet::new();
    let mut group=Vec::new();
    let mut source=Vec::new();
    let mut last=0;
    for (index,row) in ops.iter().enumerate() {
        let extent=crate::native_program::value_bytes(row,1<<20,0)?;
        if 3*extent+65536>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: visual transfer".into())}
        b.charge(extent+(n as u64)*144,0)?;
        let model:Transfer=serde_json::from_value(row["model"].clone())?;
        model.validate()?;
        if !seen.insert(model.profile()){return Err("E_CONFLICT: more than one visual rule for the same role".into())}
        let gain=row["strength"].as_f64().filter(|v|(0.0..=1.0).contains(v)).ok_or("E_RANGE: visual mix")?;
        let order=match model.profile(){"K03"=>1,"K04"=>2,_=>3};
        if order<=last{return Err("E_CONFLICT: expected theme, style, then residual procedure".into())}
        last=order;
        if let Some(raw)=row.get("structure"){
            let mut m:crate::visual_structure::Structure=serde_json::from_value(raw.clone())?;
            m.check(model.profile())?;
            // A cut-out has no observed full surround. Never let unobserved
            // colour behind transparent pixels steer a scene-level tint.
            if let Some(field)=&mut m.field{
                if !whole{
                    field.local_only();
                }else if channels==4{
                    for alpha in values[3*n..].chunks(2048){
                        b.check()?;
                        if alpha.iter().any(|v|v.as_f64().is_none_or(|a|a<= -1.)){
                            field.local_only();break
                        }
                    }
                }
            }
            if gain>0.{group.push((m,gain));}
        }
        let available=b.limits.memory_bytes;
        let read=|values:&[Value]|->Result<Vec<Rgb>>{
            if (n as u64)*64+extent*4+65536>available{return Err("E_RESOURCE_EXHAUSTED: visual structure".into())}
            (0..n).map(|i|Ok([sample(&values[i])?,sample(&values[n+i])?,sample(&values[2*n+i])?])).collect()
        };
        if source.is_empty() && (row.get("structure").is_some() ||
            ops.get(index+1).is_some_and(|r|r["model"]["kind"]=="Tone" && r.get("structure").is_some())){
            source=read(values)?;
        }
        let mut ranks=[[0.;256];3];
        let bin=|v:f64|(v*255.).round() as usize;
        if matches!(model,Transfer::Tone{..}){
            if let Some(global)=global{ranks=global.ranks;}
            else{
            let mut count=0usize;
            for i in 0..n {
                if i%2048==0{b.check()?}
                if channels==4&&sample(&values[3*n+i])?==0.{continue}
                for c in 0..3{ranks[c][bin(sample(&values[c*n+i])?)]+=1.;}
                count+=1;
            }
            if count==0{return Err("E_INCOMPLETE: no visible image samples".into())}
            for channel in &mut ranks{
                let mut start=0.;
                for r in channel{let old=*r;*r=(start+old*0.5)/(count as f64);start+=old;}
            }
            }
        }
        for i in 0..n {
            if i%2048==0{b.check()?}
            if channels==4&&sample(&values[3*n+i])?==0.{continue}
            let rgb=[sample(&values[i])?,sample(&values[n+i])?,sample(&values[2*n+i])?];
            let out=model.predict(rgb,((i%w) as f64+0.5)/w as f64,((i/w) as f64+0.5)/h as f64,
                std::array::from_fn(|c|ranks[c][bin(rgb[c])]));
            for c in 0..3 {values[c*n+i]=json!(2.*(rgb[c]+gain*(out[c]-rgb[c])).clamp(0.,1.)-1.);}
        }
        if !ops.get(index+1).is_some_and(|r|r["model"]["kind"]=="Tone"){
            if !group.is_empty(){
                let mut target=read(values)?;
                let visible=if channels==4&&values[3*n..].iter().any(|v|v.as_f64().is_none_or(|a|a<0.98)){
                    Some(values[3*n..].iter().map(|v|v.as_f64().is_some_and(|a|a>=0.98)).collect::<Vec<_>>())
                }else{None};
                crate::visual_structure::render_visible(&source,&mut target,w,h,&group,visible.as_deref(),b)?;
                for (i,p) in target.iter().enumerate(){
                    if channels==4&&sample(&values[3*n+i])?==0.{continue}
                    for c in 0..3{values[c*n+i]=json!(2.*p[c]-1.);}
                }
            }
            source=Vec::new();group.clear();
        }
    }
    Ok(tensor)
}
