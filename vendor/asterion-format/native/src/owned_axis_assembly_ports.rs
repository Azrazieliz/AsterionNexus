//! Actual rigid assembly seat constraints derived on authored part triangles.
//! All intermediate frames are member-local; the retained geometry and decoded
//! conventional faces are world-metric after these dependencies are solved.
use super::{add,cross,dot,length,number,positive,scale,sub,unit,Frame,MetricPart,V3};
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::collections::BTreeMap;
use std::sync::atomic::AtomicBool;

#[derive(Clone,Copy)]
struct Port{face:usize,edge:usize,bary:[f64;3],point:V3,u:V3,axis:V3}
fn id(v:&Value)->Result<&str>{v.as_str().filter(|v|!v.is_empty()&&v.len()<=256).ok_or_else(||"E_BINDING: exact editable assembly port ID".into())}
fn ports<'a>(spec:&'a Value,part:&MetricPart,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<&'a str,Port>>{
    if spec.is_null(){return Ok(BTreeMap::new());}
    let rows=spec.as_array().filter(|rows|rows.len()<=part.faces.len()).ok_or("E_LIMIT: actual named assembly port roster")?;
    b.reserve(u64::try_from(rows.len())?.checked_mul(384).ok_or("E_LIMIT: live native port frame roster")?)?;
    let mut res=BTreeMap::new();
    for row in rows{
        b.charge(192,c)?;
        let name=id(&row["id"])?;
        let face=usize::try_from(row["face"].as_u64().ok_or("E_SCOPE: actual triangle ordinal for authored part seat")?)?;
        let ([a,z,q],_)=part.faces.get(face).ok_or("E_SCOPE: enrolled mount face is absent from the editable component")?;
        let [a,z,q]=[part.vertices[*a],part.vertices[*z],part.vertices[*q]];
        let weights=row["barycentric"].as_array().filter(|ar|ar.len()==3).ok_or("E_BINDING: exact face barycentric port")?;
        let bary=[number(&weights[0])?,number(&weights[1])?,number(&weights[2])?];
        let total:f64=bary.iter().sum();
        if (total-1.).abs()>1.0e-12||bary.iter().any(|q|*q<0.||*q>1.){
            return Err("E_EVIDENCE: authored assembly mount cannot extrapolate beyond actual triangle".into());
        }
        let edge=usize::try_from(row["tangentEdge"].as_u64().ok_or("E_BINDING: oriented native tangent edge")?)?;
        let u=unit(match edge{0=>sub(z,a),1=>sub(q,z),2=>sub(a,q),_=>return Err("E_BINDING: oriented native tangent edge".into())})?;
        let axis=unit(cross(sub(z,a),sub(q,a)))?;
        let point=scale(add(add(scale(a,bary[0]),scale(z,bary[1])),scale(q,bary[2])),total.recip());
        if res.insert(name,Port{face,edge,bary,point,u,axis}).is_some(){
            return Err("E_IDENTITY: duplicate actual part port".into());
        }
    }
    Ok(res)
}
fn basis(port:Port)->Result<Frame>{Ok(Frame{origin:port.point,u:port.u,v:unit(cross(port.axis,port.u))?,axis:port.axis})}
fn linear(frame:&Frame,v:V3)->V3{add(scale(frame.u,v[0]),add(scale(frame.v,v[1]),scale(frame.axis,v[2])))}
fn transpose(frame:&Frame,v:V3)->V3{[dot(frame.u,v),dot(frame.v,v),dot(frame.axis,v)]}

pub(super) fn resolve<'a>(definition:&[(&'a str,&'a Value,&MetricPart)],root:&Frame,b:&mut Budget,c:&AtomicBool)
    ->Result<(Vec<Frame>,Value)>{
    b.reserve(u64::try_from(definition.len())?.checked_mul(1024).ok_or("E_LIMIT: combined assembly graph frames and requirements")?)?;
    let mut ids=BTreeMap::new();let mut tables=Vec::with_capacity(definition.len());
    for (index,(name,row,part)) in definition.iter().enumerate(){
        b.charge(32,c)?;
        if ids.insert(*name,index).is_some(){return Err("E_IDENTITY: exact editable assembly graph member".into());}
        tables.push(ports(&row["surfacePorts"],part,b,c)?);
    }
    let mut result=vec![None::<Frame>;definition.len()];
    let mut witnesses=Vec::new();
    loop{
        let mut progress=false;let mut pending=false;
        for (index,(name,row,_)) in definition.iter().enumerate(){
            b.charge(16,c)?;
            if result[index].is_some(){continue;}
            let connection=&row["attach"];
            if connection.is_null(){
                result[index]=Some(*root);progress=true;continue;
            }
            pending=true;
            let fields=connection.as_object().ok_or("E_BINDING: typed metric component attachment")?;
            if !fields.keys().all(|k|matches!(k.as_str(),"component"|"parentPort"|"ownPort"|"separationMetres"|"twistRadians"|"maximumResidualMetres")){
                return Err("E_BINDING: unsupported authored assembly attachment field".into());
            }
            let parent_name=id(&connection["component"])?;
            let parent=*ids.get(parent_name).filter(|v|**v!=index).ok_or("E_SCOPE: existing distinct native attachment parent")?;
            let parent_port=id(&connection["parentPort"])?;let own_port=id(&connection["ownPort"])?;
            let own=*tables[index].get(own_port).ok_or("E_SCOPE: actual child seat of editable surface")?;
            let parent_own=*tables[parent].get(parent_port).ok_or("E_SCOPE: actual parent seat of editable surface")?;
            let Some(parent_frame)=result[parent] else{continue;};
            let separation=number(&connection["separationMetres"])?;
            let tolerance=positive(&connection["maximumResidualMetres"])?;
            let twist=number(&connection["twistRadians"])?;
            if separation<0.||twist.abs()>std::f64::consts::TAU{
                return Err("E_SCOPE: facing native port gap needs nonnegative separation in a single requested twist turn".into());
            }
            let p_point=parent_frame.apply(parent_own.point);
            let normal=unit(linear(&parent_frame,parent_own.axis))?;
            let tangent=unit(linear(&parent_frame,parent_own.u))?;
            let p_v=unit(cross(normal,tangent))?;
            let goal=add(p_point,scale(normal,separation));
            let (sin,cos)=(libm::sin(twist),libm::cos(twist));
            let u=unit(add(scale(tangent,cos),scale(p_v,sin)))?;
            let axis=scale(normal,-1.);
            let desired=Frame{origin:goal,u,v:unit(cross(axis,u))?,axis};
            let from=basis(own)?;
            let map=|v:V3|linear(&desired,transpose(&from,v));
            let frame=Frame{origin:sub(goal,map(own.point)),u:map([1.,0.,0.]),v:map([0.,1.,0.]),axis:map([0.,0.,1.])};
            let actual=frame.apply(own.point);
            let error=length(sub(actual,goal));
            if !error.is_finite()||error>tolerance||dot(unit(linear(&frame,own.axis))?,normal)> -1.+1.0e-10{
                return Err("E_EVIDENCE: actual solved native attachment failed requested position and opposing face orientation".into());
            }
            b.reserve(4096)?;
            witnesses.push(json!({"component":name,"parent":parent_name,
                "parentPort":{"id":parent_port,"face":parent_own.face,"tangentEdge":parent_own.edge,"barycentric":parent_own.bary,"worldPositionMetres":p_point,
                              "worldNormal":normal,"worldTangent":tangent},
                "ownPort":{"id":own_port,"face":own.face,"tangentEdge":own.edge,"barycentric":own.bary,"worldPositionMetres":actual,
                           "worldNormal":linear(&frame,own.axis),"worldTangent":linear(&frame,own.u)},
                "separationMetres":separation,"twistRadians":twist,"maximumResidualMetres":tolerance,
                "actualCoincidenceResidualMetres":error,"solvedFromActualPartFaces":true}));
            result[index]=Some(frame);progress=true;
        }
        if !pending{break;}
        if !progress{return Err("E_TOPOLOGY: actual constrained assembly attachment graph contains a cycle".into());}
    }
    let actual=result.into_iter().map(|f|f.ok_or_else(||"E_INVARIANT: all native component frames must resolve".into())).collect::<Result<Vec<_>>>()?;
    Ok((actual,json!(witnesses)))
}
