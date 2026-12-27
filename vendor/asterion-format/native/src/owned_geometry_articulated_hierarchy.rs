//! Editable articulated assembly: learned global joint/placement structure
//! and independently decoded local weighted surface pages. Unlike a static
//! assembly, every page explicitly binds its compact skin palette to the
//! shared actual joint identities, with independently reconstructed binds.
use crate::{Result,owned_inference::Budget,owned_geometry_hierarchy as static_wire,
    owned_spatial_corpus_surface::rig::{identity,inverse,mul,reconstruct,Matrix}};
use serde_json::{json,Value};
use std::{collections::BTreeSet,sync::atomic::AtomicBool};
pub(crate) const REFERENCE_MARKER:&str="actual-reference-conditioned-articulated-hierarchy/10";
pub(crate) const MARKER:&str="actual-original-articulated-surface-hierarchy/9";
pub(crate) fn schemas(surface:&Value)->Result<(Value,Value)>{
    let (mut layout,mut page)=static_wire::schemas(surface)?;
    let original=&surface["properties"];
    let joints=original["joints"].clone();let maximum=joints["maxItems"].as_u64().filter(|v|*v>0).ok_or("E_MODEL: actual articulated joint extent")?;
    let mut joints=joints;joints["minItems"]=json!(1);
    // Original skin accessors establish rest TRS, not invented articulation limits.
    let props=joints["items"]["properties"].as_object_mut().ok_or("E_MODEL: actual joint properties")?;
    props.remove("axis");props.remove("limits");
    joints["items"]["required"]=json!(["id","parent","translation","rotation","scale"]);
    layout["properties"]["joints"]=joints;
    layout["required"].as_array_mut().ok_or("E_MODEL: actual layout required fields")?.push(json!("joints"));
    let part=&mut layout["properties"]["parts"]["items"];
    part["properties"]["jointPalette"]=json!({"type":"array","minItems":1,"maxItems":maximum,
        "items":{"type":"integer","minimum":0,"maximum":maximum-1,"maxDigits":20}});
    part["required"].as_array_mut().ok_or("E_MODEL: actual layout part properties")?.push(json!("jointPalette"));
    layout["properties"]["parts"]["minItems"]=json!(2);
    for key in ["weights","joint_indices"]{
        page["properties"]["component"]["properties"][key]=original["components"]["items"]["properties"][key].clone();
    }
    Ok((layout,page))
}
pub(crate) fn prompt(kind:&str,subject:&str,name:Option<&str>,palette:Option<&[String]>,capacity:usize)->Result<String>{
    let p=match (kind,name,palette){
        ("layout",None,None)=>format!("Plan articulated assembly. {subject}"),
        ("page",Some(name),Some(palette)) if !palette.is_empty()=>{
            let list=palette.iter().map(|n|format!("{n};")).collect::<String>();format!("Build skinned part {name}. Palette {list} {subject}")
        },_=>return Err("E_TYPE: actual articulated hierarchy prompt".into())
    };
    if p.len().checked_add(2).is_none_or(|n|n>capacity){return Err("E_EVIDENCE: complete articulated identity context exceeds signed text extent".into());}Ok(p)
}
pub(crate) fn page(asset:&Value,name:&str,b:&mut Budget,c:&AtomicBool)->Result<(Value,Value,Value)>{
    let mut component=asset["components"][0].clone();let material=asset["materials"][0].clone();let mut req=asset["surfaceConstruction"]["components"][0].clone();
    if asset["components"].as_array().map(Vec::len)!=Some(1)||asset["materials"].as_array().map(Vec::len)!=Some(1)||
        asset["joints"].as_array().is_none_or(Vec::is_empty)||component.get("morphTargets").is_some()||component.get("tangents").is_some(){
        return Err("E_EVIDENCE: actual single articulated skin page".into());
    }
    let (center,scale)=static_wire::placement(&component,b,c)?;
    static_wire::transform(&mut component,&mut req,center,scale,true,b,c)?;
    Ok((json!({"name":name,"center":center,"scale":scale}),json!({"component":component,"requirements":req}),material))
}
fn vector<const N:usize>(v:&Value)->Result<[f64;N]>{
    let a=v.as_array().filter(|v|v.len()==N).ok_or("E_SHAPE: actual articulated joint coordinates")?;let mut out=[0.;N];
    for(i,x)in a.iter().enumerate(){out[i]=x.as_f64().filter(|n|n.is_finite()&&n.abs()<=f32::MAX as f64).ok_or("E_NUMERIC: finite portable articulated coordinates")?;}Ok(out)
}
/// Every learned parent and TRS is used. Inverse-bind matrices are exact
/// deductions from those actual rest transforms, not another guessed head.
pub(crate) fn binds(joints:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Value,Value)>{
    let rows=joints.as_array().filter(|v|!v.is_empty()).ok_or("E_SHAPE: actual shared articulated joint roster")?;
    let mut names=BTreeSet::new();let mut worlds:Vec<Matrix>=Vec::new();let mut catalog=Vec::new();let mut inverses=Vec::new();
    b.reserve((rows.len()as u64).checked_mul(1024).ok_or("E_LIMIT: actual articulated joint workspace")?)?;
    for (i,row)in rows.iter().enumerate(){
        b.charge(1024,c)?;
        let name=row["id"].as_str().filter(|s|!s.is_empty()).ok_or("E_TYPE: actual joint name")?;
        if !names.insert(name){return Err("E_EVIDENCE: repeated articulated joint identity".into());}
        let parent=if row["parent"].is_null(){None}else{Some(row["parent"].as_u64().and_then(|n|usize::try_from(n).ok()).filter(|&n|n<i).ok_or("E_EVIDENCE: articulated parent not root-first")?)};
        let t=vector::<3>(&row["translation"])?.map(|n|n as f32 as f64);
        let mut q=vector::<4>(&row["rotation"])?.map(|n|n as f32);
        let magnitude=q.iter().fold(0f32,|n,v|n.hypot(*v));
        if !magnitude.is_finite()||magnitude==0.|| (magnitude-1.).abs()>0.05{return Err("E_EVIDENCE: actual articulated unit quaternion".into());}
        for v in &mut q{*v/=magnitude;}
        let s=vector::<3>(&row["scale"])?.map(|n|n as f32 as f64);
        if s.iter().any(|v|*v<=0.){return Err("E_EVIDENCE: actual articulated invertible scale".into());}
        let local=reconstruct(t,q.map(f64::from),s);
        let world=parent.map_or(local,|p|mul(worlds[p],local));let inv=inverse(world)?;
        let portable=inv.map(|r|r.map(|v|v as f32 as f64));let check=mul(world,portable);
        if check.iter().flatten().any(|v|!v.is_finite())||(0..4).any(|r|(0..4).any(|z|(check[r][z]-identity()[r][z]).abs()>1e-5)){
            return Err("E_EVIDENCE: actual portable articulated bind does not close".into());
        }
        worlds.push(world);inverses.push(portable);
        catalog.push(json!({"id":name,"parent":parent,"translation":t,"rotation":q,"scale":s}));
    }
    Ok((json!(catalog),json!(inverses)))
}
pub(crate) fn assemble(layout:&Value,pages:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let rows=layout["parts"].as_array().filter(|r|r.len()>=2).ok_or("E_SHAPE: actual articulated placement roster")?;
    let pages=pages.as_array().filter(|r|r.len()==rows.len()).ok_or("E_SHAPE: complete articulated pages")?;
    let (joints,inverses)=binds(&layout["joints"],b,c)?;let count=joints.as_array().unwrap().len();
    b.reserve(crate::native_program::value_bytes(&layout["materials"],b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
    let mut materials=layout["materials"].as_array().filter(|v|!v.is_empty()).ok_or("E_SHAPE: actual articulated materials")?.clone();
    for (i,m) in materials.iter_mut().enumerate(){if !m.is_object(){return Err("E_TYPE: actual learned articulated material".into());}m["id"]=json!(format!("material-{i}"));}
    let mut used=vec![false;materials.len()];let mut parts=Vec::new();let mut requirements=Vec::new();let mut names=BTreeSet::new();
    for(i,(entry,page))in rows.iter().zip(pages).enumerate(){
        b.charge(64,c)?;let name=entry["name"].as_str().filter(|s|!s.is_empty()).ok_or("E_TYPE: actual articulated part identity")?;
        if !names.insert(name){return Err("E_EVIDENCE: duplicate articulated part identity".into());}
        let center=static_wire::xyz(&entry["center"])?;let scale=entry["scale"].as_f64().filter(|v|v.is_finite()&&*v>0.).ok_or("E_NUMERIC: actual articulated placement")?;
        let mat=entry["material"].as_u64().and_then(|i|usize::try_from(i).ok()).filter(|&i|i<materials.len()).ok_or("E_EVIDENCE: actual articulated material binding")?;
        let palette=entry["jointPalette"].as_array().filter(|v|!v.is_empty()).ok_or("E_SHAPE: actual articulated component palette")?;
        let palette=palette.iter().map(|n|n.as_u64().and_then(|v|usize::try_from(v).ok()).filter(|&v|v<count).ok_or("E_EVIDENCE: actual global joint mapping")).collect::<std::result::Result<Vec<_>,_>>()?;
        if palette.iter().copied().collect::<BTreeSet<_>>().len()!=palette.len(){return Err("E_EVIDENCE: actual duplicate global palette mapping".into());}
        let v=&page["value"];let bytes=crate::native_program::value_bytes(v,b.max_bytes.saturating_sub(b.live_bytes),0)?;b.reserve(bytes.checked_mul(2).ok_or("E_LIMIT: articulated weighted page")?)?;
        let mut part=v["component"].clone();let mut req=v["requirements"].clone();
        if part["id"]!="c"||req["component"]!="c"||part["material"]!=0||part.get("morphTargets").is_some()||part.get("faceMaterials").is_some(){return Err("E_EVIDENCE: actual local articulated surface scope".into());}
        let vertices=part["vertices"].as_array().ok_or("E_SHAPE: actual articulated vertices")?.len();
        let weights=part["weights"].as_array().filter(|r|r.len()==vertices).ok_or("E_SHAPE: actual skin weight incidence")?.clone();
        let ids=part["joint_indices"].as_array_mut().filter(|r|r.len()==vertices).ok_or("E_SHAPE: actual joint incidence")?;
        for (row,weights)in ids.iter_mut().zip(weights){let row=row.as_array_mut().filter(|v|!v.is_empty()).ok_or("E_SHAPE: actual local influence row")?;
            let weights=weights.as_array().filter(|v|v.len()==row.len()).ok_or("E_SHAPE: actual corresponding weight row")?;
            let mut seen=BTreeSet::new();let mut mass=0.;
            for (id,w)in row.iter_mut().zip(weights){
                b.charge(8,c)?;let local=id.as_u64().and_then(|n|usize::try_from(n).ok()).filter(|&n|n<palette.len()).ok_or("E_EVIDENCE: learned local palette index")?;
                if !seen.insert(local){return Err("E_EVIDENCE: duplicate local skin influence".into());}
                let weight=w.as_f64().filter(|w|w.is_finite()&&*w>=0.&&*w<=1.).ok_or("E_EVIDENCE: actual finite nonnegative skin influence")?;
                mass+=weight;*id=json!(palette[local]);
            }
            if (mass-1.).abs()>1e-5{return Err("E_EVIDENCE: actual articulated skin partition".into());}
        }
        let (local_center,local_scale)=static_wire::placement(&part,b,c)?;
        static_wire::transform(&mut part,&mut req,local_center,local_scale,true,b,c)?;
        static_wire::transform(&mut part,&mut req,center,scale,false,b,c)?;
        let id=format!("part-{}",i+1);part["id"]=json!(id);req["component"]=json!(id);part["material"]=json!(mat);used[mat]=true;
        parts.push(part);requirements.push(req);
    }
    if used.iter().any(|v|!*v){return Err("E_EVIDENCE: actual unused articulated material".into());}
    Ok(json!({"value":{"lengthUnit":"m","frame":"world","matrixConvention":"row-major","componentCoordinates":"bind-world",
        "skinConvention":"world-joint-times-inverse-bind","components":parts,"materials":materials,"joints":joints,"inverse_bind_matrices":inverses,
        "surfaceConstruction":{"components":requirements},"solidReconstruction":null},
        "tokens":{"layout":layout,"pages":pages.iter().map(|p|p["tokens"].clone()).collect::<Vec<_>>()},
        "hierarchy":{"schema":MARKER,"completeDecodedPages":rows.len(),"layout":layout,"actualSharedBindReconstructed":true,
        "exactLocalSkinPaletteRemapped":true,"independentQualityVerified":false}}))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn distinct_local_palettes_reconstruct_one_editable_shared_rig()->Result<()>{
        let mut b=Budget::new(1<<24,1<<24);let c=AtomicBool::new(false);
        let joint=|id:&str,parent:Value,t:[f64;3]|json!({"id":id,"parent":parent,"translation":t,
            "rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.]});
        let joints=json!([joint("root",Value::Null,[0.,0.,0.]),joint("left",json!(0),[-2.,0.,0.]),joint("right",json!(0),[3.,0.,0.])]);
        let page=|x:f64|json!({"value":{"component":{"id":"c","vertices":[[x,0.,0.],[x+1.,0.,0.],[x,1.,0.]],
            "triangles":[[0,1,2]],"normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],"uv":[[0.,0.],[1.,0.],[0.,1.]],
            "material":0,"weights":[[0.75,0.25],[0.75,0.25],[0.75,0.25]],"joint_indices":[[0,1],[0,1],[0,1]]},
            "requirements":{"component":"c","targetEdgeLength":1.}}});
        let layout=json!({"joints":joints,"materials":[{"id":"red","base_color":[1.,0.,0.,1.]},{"id":"blue","base_color":[0.,0.,1.,1.]}],
            "parts":[{"name":"left cloth","center":[-2.,0.,0.],"scale":1.,"material":0,"jointPalette":[1,0]},
            {"name":"right cloth","center":[3.,0.,0.],"scale":2.,"material":1,"jointPalette":[2,0]}]});
        let pages=json!([page(-2.),page(3.)]);let result=assemble(&layout,&pages,&mut b,&c)?;
        assert_eq!(result["value"]["components"][0]["joint_indices"][0],json!([1,0]));
        assert_eq!(result["value"]["components"][1]["joint_indices"][0],json!([2,0]));
        assert_eq!(result["value"]["inverse_bind_matrices"][1][0][3],2.);
        assert_eq!(result["value"]["inverse_bind_matrices"][2][0][3],-3.);
        assert_eq!(result["value"]["components"][1]["vertices"][0],json!([2.,-1.,0.]));
        let mut wrong=layout.clone();wrong["parts"][0]["jointPalette"]=json!([1,1]);
        assert!(assemble(&wrong,&pages,&mut b,&c).is_err());Ok(())
    }
}
