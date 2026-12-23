//! Rest-pose authority for ordinary unskinned objects. Track lanes address
//! the actual editable object node, not an invented skeleton joint.
use crate::Result;
use serde_json::Value;

#[derive(Clone,Copy,Debug,PartialEq)]
pub(crate) struct Trs{
    pub translation:[f32;3],pub rotation:[f32;4],pub scale:[f32;3],
}
impl Default for Trs{
    fn default()->Self{Self{translation:[0.;3],rotation:[0.,0.,0.,1.],scale:[1.;3]}}
}
fn vector<const N:usize>(value:&Value)->Result<[f32;N]>{
    let rows=value.as_array().filter(|v|v.len()==N).ok_or("E_SHAPE: typed object transform component width")?;
    let mut result=[0.;N];
    for (out,v) in result.iter_mut().zip(rows){
        *out=v.as_f64().filter(|n|n.is_finite()&&n.abs()<=f64::from(f32::MAX)).ok_or("E_TYPE: finite object transform component")? as f32;
    }
    Ok(result)
}
impl Trs{
    pub(crate) fn rest(part:&Value)->Result<Option<Self>>{
        let Some(value)=part.get("nodeTransform").filter(|v|!v.is_null())else{return Ok(None);};
        if value["schema"]!="asterion.native-component-trs/1"||value.as_object().is_none_or(|fields|
            fields.len()<2||fields.keys().any(|key|!matches!(key.as_str(),"schema"|"translation"|"rotation"|"scale"))){
            return Err("E_TYPE: explicit authored component-local TRS authority".into());
        }
        if !part["transform"].is_null()||!part["flatNodeMatrix"].is_null(){
            return Err("E_CONFLICT: explicit matrix and component-local TRS cannot both own the object transform".into());
        }
        let default=Self::default();
        let result=Self{translation:value.get("translation").map(vector::<3>).transpose()?.unwrap_or(default.translation),
            rotation:value.get("rotation").map(vector::<4>).transpose()?.unwrap_or(default.rotation),
            scale:value.get("scale").map(vector::<3>).transpose()?.unwrap_or(default.scale)};
        let length=result.rotation.iter().map(|&v|f64::from(v).powi(2)).sum::<f64>();
        if (length-1.).abs()>1e-5||result.scale.contains(&0.){
            return Err("E_RANGE: authored object transform needs a unit quaternion and nonsingular rest scales".into());
        }
        Ok(Some(result))
    }
}
pub(crate) fn direct_channel(row:&Value)->bool{
    row["target"]["kind"]=="component"&&matches!(row["path"].as_str(),Some("translation"|"rotation"|"scale"))
}

/// Check an ordinary object's signed scale over every authored segment.
/// Negative constant-handedness scales remain supported, but a singular
/// interpolation is not delegated to a later renderer failure.
pub(crate) fn admit_scale(times:&[f64],values:&[f32],mode:&str,admit:&dyn Fn(u64)->Result<()>)->Result<()>{
    use crate::owned_mechanics::interval::Range;
    let cubic=mode=="CUBICSPLINE";let step=mode=="STEP";
    let lanes=if cubic{9}else{3};let centre=if cubic{3}else{0};
    if values.len()!=times.len().checked_mul(lanes).ok_or("E_LIMIT: actual object scale sample extent")?{
        return Err("E_SHAPE: actual object scale chart and clock extent".into());
    }
    let middle=|a:Range,z:Range|a.add(z).mul(Range::exact(0.5));
    let positive=|control:[Range;4]|->Result<bool>{
        let mut stack=[([Range::exact(0.);4],0u8);14];
        stack[0]=(control,0);let mut next=1;
        while next>0{
            next-=1;let (v,level)=stack[next];admit(80)?;
            if v.iter().any(|r|!r.defined){return Ok(false);}
            if v.iter().all(|r|r.low>0.){continue;}
            if level==12||v[0].high<=0.||v[3].high<=0.{return Ok(false);}
            let [a,z,q,r]=v;let p=middle(a,z);let s=middle(z,q);let t=middle(q,r);
            let u=middle(p,s);let v=middle(s,t);let x=middle(u,v);
            stack[next]=([x,v,t,r],level+1);stack[next+1]=([a,p,u,x],level+1);next+=2;
        }
        Ok(true)
    };
    let mut previous:Option<(&[f32],f64)>=None;
    for (time,entry) in times.iter().copied().zip(values.chunks_exact(lanes)){
        admit(96)?;
        for k in 0..3{
            let value=f64::from(entry[centre+k]);
            if value==0.||!value.is_finite(){return Err("E_RANGE: actual direct object scale key cannot be singular".into());}
            if let Some((old,from))=previous.filter(|_|!step){
                let a=f64::from(old[centre+k]);
                if a.signum()!=value.signum(){return Err("E_SCOPE: continuous object scale may not change handedness through a singularity".into());}
                if cubic{
                    let dt=Range::exact(time).sub(Range::exact(from)).div(Range::exact(3.));
                    let p=Range::exact(a);let q=Range::exact(value);
                    let chart=[p,p.add(dt.mul(Range::exact(f64::from(old[6+k])))),
                        q.sub(dt.mul(Range::exact(f64::from(entry[k])))),q];
                    if !positive(chart.map(|v|if a<0.{v.neg()}else{v}))?{
                        return Err("E_SCOPE: actual cubic component scale cannot be certified nonsingular between keys".into());
                    }
                }
            }
        }
        previous=Some((entry,time));
    }
    Ok(())
}

pub(crate) struct Hierarchy{
    pub parents:Vec<Option<usize>>,
    pub order:Vec<usize>,
}
impl Hierarchy{
    pub(crate) fn requested(parts:&[&Value])->bool{parts.iter().any(|part|!part["parentComponent"].is_null())}
    pub(crate) fn read(parts:&[&Value],mut admit:impl FnMut(u64)->Result<()>)->Result<Option<Self>>{
        use std::collections::{BTreeMap,VecDeque};
        if !Self::requested(parts){return Ok(None);}
        let mut ids=BTreeMap::new();
        for (i,p) in parts.iter().enumerate(){
            let id=p["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: ordinary hierarchy needs exact component IDs")?;
            admit(u64::try_from(id.len())?.checked_add(128).ok_or("E_LIMIT: parent component ID work")?)?;
            if ids.insert(id,i).is_some(){return Err("E_CONFLICT: repeated component identity in an ordinary object hierarchy".into());}
        }
        let mut parents=Vec::new();parents.try_reserve_exact(parts.len())?;
        let mut order=Vec::new();order.try_reserve_exact(parts.len())?;
        let mut children=Vec::new();children.try_reserve_exact(parts.len())?;
        children.resize_with(parts.len(),Vec::new);
        let mut ready=VecDeque::new();ready.try_reserve_exact(parts.len())?;
        for (i,part) in parts.iter().enumerate(){
            admit(128)?;
            let source=&part["parentComponent"];
            let parent=if source.is_null(){None}else{
                let name=source.as_str().ok_or("E_BINDING: exact source ordinary parent component ID")?;
                admit(u64::try_from(name.len())?)?;
                Some(*ids.get(name).filter(|&&id|id!=i).ok_or("E_BINDING: actual declared ordinary parent must be an existing different component")?)
            };
            if let Some(parent)=parent{children[parent].push(i);}else{ready.push_back(i);}
            parents.push(parent);
        }
        let mut depth=vec![0usize;parts.len()];
        while let Some(node)=ready.pop_front(){
            admit(96)?;
            order.push(node);
            for &child in &children[node]{
                admit(48)?;
                // Match independent GLB scene-reader depth qualification.
                depth[child]=depth[node].checked_add(1).filter(|n|*n<=256).ok_or("E_LIMIT: ordinary component hierarchy depth")?;
                ready.push_back(child);
            }
        }
        if order.len()!=parts.len(){return Err("E_CONFLICT: actual authored object component hierarchy is cyclic".into());}
        Ok(Some(Self{parents,order}))
    }
}
