//! Shared E03 learned assembly wire. Global placement and each local editable
//! component are independent decoded records, not a single enormous byte
//! sequence. Numerical assembly preserves per-page topology and attributes.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::BTreeSet,sync::atomic::AtomicBool};
pub(crate) const MARKER:&str="actual-original-local-surface-hierarchy/8";

pub(crate) fn object(properties:Value)->Value{
    let required=properties.as_object().unwrap().keys().cloned().collect::<Vec<_>>();
    json!({"type":"object","properties":properties,"required":required,"additionalProperties":false})
}
pub(crate) fn schemas(surface:&Value)->Result<(Value,Value)>{
    let props=&surface["properties"];
    let limit=props["components"]["maxItems"].as_u64().filter(|x|*x>=2).ok_or("E_MODEL: actual spatial assembly component capacity")?;
    let label=props["components"]["items"]["properties"]["id"].clone();
    if label["type"]!="string"{return Err("E_MODEL: actual geometry component label".into());}
    let number=json!({"type":"number","maxDigits":24});
    let material_limit=props["materials"]["maxItems"].as_u64().filter(|x|*x>0).ok_or("E_MODEL: actual hierarchy material capacity")?;
    let pose=object(json!({"name":label,"center":{"type":"array","items":number,"minItems":3,"maxItems":3},
        "scale":{"type":"number","exclusiveMinimum":0,"maxDigits":24},"material":{"type":"integer","minimum":0,"maximum":material_limit-1,"maxDigits":20}}));
    let mut part=props["components"]["items"].clone();
    // The first hierarchical route is for static rigid surfaces. Skin and
    // morph outputs retain their exact original complete-surface route.
    let p=part["properties"].as_object_mut().ok_or("E_MODEL: native page component properties")?;
    for key in ["weights","joint_indices"]{p.insert(key.into(),json!({"type":"array","minItems":0,"maxItems":0,"items":{"type":"null"}}));}
    p.insert("id".into(),json!({"const":"c"}));p.insert("material".into(),json!({"const":0}));
    for key in ["morphTargets","morphWeights","faceMaterials","tangents"]{p.remove(key);}
    let mut req=props["surfaceConstruction"]["properties"]["components"]["items"].clone();
    let r=req["properties"].as_object_mut().ok_or("E_MODEL: native page requirement properties")?;
    r.insert("component".into(),json!({"const":"c"}));r.remove("solidBoundary");
    let mut material=props["materials"]["items"].clone();
    let m=material["properties"].as_object_mut().ok_or("E_MODEL: native page material properties")?;
    // World-anchored optical fields cannot be relocated as rigid local
    // material values. Preserve only the actual source teacher's PBR fields.
    m.retain(|k,_|matches!(k.as_str(),"id"|"base_color"|"metallic"|"roughness"|"native_controls"|"doubleSided"|"emissive"));
    let layout=object(json!({"parts":{"type":"array","items":pose,"minItems":0,"maxItems":limit},
        "materials":{"type":"array","items":material,"minItems":0,"maxItems":material_limit}}));
    Ok((layout,object(json!({"component":part,"requirements":req}))))
}
pub(crate) fn xyz(v:&Value)->Result<[f64;3]>{
    let row=v.as_array().filter(|r|r.len()==3).ok_or("E_SHAPE: actual hierarchy coordinate")?;
    let mut p=[0.;3];for(i,v)in row.iter().enumerate(){p[i]=v.as_f64().filter(|v|v.is_finite()).ok_or("E_NUMERIC: actual hierarchy coordinate")?;}
    Ok(p)
}
pub(crate) fn placement(component:&Value,b:&mut Budget,c:&AtomicBool)->Result<([f64;3],f64)>{
    let vertices=component["vertices"].as_array().filter(|r|r.len()>=3).ok_or("E_SHAPE: actual hierarchy vertices")?;
    let (mut lo,mut hi)=([f64::INFINITY;3],[f64::NEG_INFINITY;3]);
    for v in vertices{b.charge(8,c)?;let p=xyz(v)?;for a in 0..3{lo[a]=lo[a].min(p[a]);hi[a]=hi[a].max(p[a]);}}
    let center=std::array::from_fn(|i|lo[i]*0.5+hi[i]*0.5);
    let scale=(0..3).map(|a|hi[a]-lo[a]).fold(0.,f64::max);
    if !scale.is_finite()||scale<=0.||center.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual hierarchy component extent".into());}
    Ok((center,scale))
}
pub(crate) fn transform(component:&mut Value,requirements:&mut Value,center:[f64;3],scale:f64,inverse:bool,b:&mut Budget,c:&AtomicBool)->Result<()>{
    if !scale.is_finite()||scale<=0.{return Err("E_NUMERIC: actual hierarchy scale".into());}
    let vertices=component["vertices"].as_array_mut().ok_or("E_SHAPE: actual hierarchy component")?;
    for v in vertices{b.charge(12,c)?;let p=xyz(v)?;let result=std::array::from_fn::<_,3,_>(|i|if inverse{(p[i]-center[i])/scale}else{center[i]+p[i]*scale});
        if result.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual hierarchy transformed coordinates".into());}*v=json!(result);}
    let edge=requirements["targetEdgeLength"].as_f64().filter(|x|*x>0.&&x.is_finite()).ok_or("E_NUMERIC: actual page edge target")?;
    let edge=if inverse{edge/scale}else{edge*scale};if !edge.is_finite()||edge<=0.{return Err("E_NUMERIC: actual hierarchy transformed edge target".into());}
    requirements["targetEdgeLength"]=json!(edge);Ok(())
}
pub(crate) fn page(asset:&Value,name:&str,b:&mut Budget,c:&AtomicBool)->Result<(Value,Value,Value)>{
    let mut component=asset["components"][0].clone();let material=asset["materials"][0].clone();let mut req=asset["surfaceConstruction"]["components"][0].clone();
    if asset["components"].as_array().map(Vec::len)!=Some(1)||asset["materials"].as_array().map(Vec::len)!=Some(1)||
        asset["joints"].as_array().is_none_or(|v|!v.is_empty())||component.get("morphTargets").is_some()||component.get("tangents").is_some(){
        return Err("E_EVIDENCE: actual single static source page required".into());
    }
    let (center,scale)=placement(&component,b,c)?;
    transform(&mut component,&mut req,center,scale,true,b,c)?;
    Ok((json!({"name":name,"center":center,"scale":scale}),json!({"component":component,"requirements":req}),material))
}
pub(crate) fn prompt(kind:&str,subject:&str,name:Option<&str>,capacity:usize)->Result<String>{
    let p=match (kind,name){("layout",None)=>format!("Plan editable assembly. {subject}"),("page",Some(name))=>format!("Build editable part {name}. {subject}"),
        _=>return Err("E_TYPE: actual hierarchy instruction role".into())};
    if p.len().checked_add(2).is_none_or(|n|n>capacity){return Err("E_EVIDENCE: complete hierarchy instruction exceeds signed text context".into());}
    Ok(p)
}
pub(crate) fn assemble(layout:&Value,pages:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let rows=layout["parts"].as_array().filter(|r|r.len()>=2).ok_or("E_SHAPE: actual decoded layout")?;
    let pages=pages.as_array().filter(|r|r.len()==rows.len()).ok_or("E_SHAPE: complete actual learned pages")?;
    let mut parts=Vec::new();let mut requirements=Vec::new();
    b.reserve(crate::native_program::value_bytes(&layout["materials"],b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
    let mut materials=layout["materials"].as_array().filter(|v|!v.is_empty()).ok_or("E_SHAPE: learned global material roster")?.clone();
    for (i,m) in materials.iter_mut().enumerate(){if !m.is_object(){return Err("E_TYPE: actual learned material".into());}m["id"]=json!(format!("material-{i}"));}
    let mut used=vec![false;materials.len()];let mut names=BTreeSet::new();
    for (i,(entry,page)) in rows.iter().zip(pages).enumerate(){
        b.charge(32,c)?;let name=entry["name"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual learned layout part name")?;
        if !names.insert(name){return Err("E_EVIDENCE: duplicate actual learned layout part identity".into());}
        let center=xyz(&entry["center"])?;let scale=entry["scale"].as_f64().filter(|v|v.is_finite()&&*v>0.).ok_or("E_NUMERIC: actual learned layout scale")?;
        let value=&page["value"];
        let bytes=crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(bytes.checked_mul(2).ok_or("E_LIMIT: actual retained page")?)?;
        let mut part=value["component"].clone();let mut req=value["requirements"].clone();
        if part["id"]!="c"||req["component"]!="c"||part["material"]!=0||
            part["weights"].as_array().is_none_or(|v|!v.is_empty())||part["joint_indices"].as_array().is_none_or(|v|!v.is_empty())||
            part.get("morphTargets").is_some()||part.get("faceMaterials").is_some(){return Err("E_EVIDENCE: actual independently decoded static page scope".into());}
        // Normalize the learned local candidate's *actual* bounds into
        // the layout's isotropic world placement. No anisotropic morph or
        // transform of a source author's existing mesh.
        let (local_center,local_scale)=placement(&part,b,c)?;
        transform(&mut part,&mut req,local_center,local_scale,true,b,c)?;
        transform(&mut part,&mut req,center,scale,false,b,c)?;
        let id=format!("part-{}",i+1);part["id"]=json!(id);req["component"]=json!(id);
        let slot=entry["material"].as_u64().and_then(|i|usize::try_from(i).ok()).filter(|&i|i<materials.len()).ok_or("E_EVIDENCE: actual layout part material binding")?;
        used[slot]=true;part["material"]=json!(slot);
        // names retained outside the native component shape grammar.
        let _=name;parts.push(part);requirements.push(req);
    }
    if used.iter().any(|v|!*v){return Err("E_EVIDENCE: unused learned layout material".into());}
    let asset=json!({"lengthUnit":"m","frame":"world","matrixConvention":"row-major","componentCoordinates":"bind-world",
        "skinConvention":"world-joint-times-inverse-bind","components":parts,"materials":materials,"joints":[],"inverse_bind_matrices":[],
        "surfaceConstruction":{"components":requirements},"solidReconstruction":null});
    Ok(json!({"value":asset,"tokens":{"layout":layout,"pages":pages.iter().map(|p|p["tokens"].clone()).collect::<Vec<_>>()},
        "hierarchy":{"schema":MARKER,"completeDecodedPages":rows.len(),"layout":layout,"independentQualityVerified":false}}))
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn exact_distinct_page_assets_reassemble_original_world_extent_and_materials()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<24);
        let source=|x:f64,s:f64,color:Value|json!({"components":[{"id":"c","vertices":[[x,-s,0.],[x+s,-s,0.],[x,s,0.]],"triangles":[[0,1,2]],
            "normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],"uv":[[0.,0.],[1.,0.],[0.,1.]],"material":0,"weights":[],"joint_indices":[]}],
            "materials":[{"id":"m","base_color":color}],"joints":[],"surfaceConstruction":{"components":[{"component":"c","targetEdgeLength":s,"faceLabels":["f0"]}]}});
        let a=source(-2.,1.,json!([1.,0.,0.,1.]));let z=source(4.,2.,json!([0.,0.,1.,1.]));
        let (mut pa,va,ma)=page(&a,"left",&mut b,&c)?;let (mut pz,vz,mz)=page(&z,"right",&mut b,&c)?;pa["material"]=json!(0);pz["material"]=json!(1);
        let layout=json!({"parts":[pa,pz],"materials":[ma,mz]});
        let result=assemble(&layout,&json!([{"value":va},{"value":vz}]),&mut b,&c)?;
        for (i,src)in [a,z].iter().enumerate(){
            let part=&result["value"]["components"][i];assert_eq!(part["vertices"],src["components"][0]["vertices"]);
            assert_eq!(part["triangles"],src["components"][0]["triangles"]);assert_eq!(part["uv"],src["components"][0]["uv"]);
            assert_eq!(result["value"]["surfaceConstruction"]["components"][i]["targetEdgeLength"],src["surfaceConstruction"]["components"][0]["targetEdgeLength"]);
        }
        assert_eq!(result["value"]["materials"].as_array().unwrap().len(),2);
        assert!(assemble(&layout,&json!([{"value":va}]),&mut b,&c).is_err());
        Ok(())
    }
}
