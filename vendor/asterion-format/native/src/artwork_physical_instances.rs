//! Actual selected K01 geometry in a separately authored K03 physical
//! reference. Original Theme bytes and selected Character model authorities
//! remain immutable; only a private task-state scene is materialized.
use crate::{Result,owned_inference::Budget};
use serde_json::{json,Value};
use std::{collections::BTreeSet,sync::atomic::AtomicBool};
use super::{sha,is_sha};
pub(super) const COMPOUND:&str="asterion.artwork-physical-character-instances/1";
fn real(v:&Value)->Result<f64>{v.as_f64().filter(|v|v.is_finite()).ok_or_else(||"E_NUMERIC: actual physical Character coordinate".into())}
fn vector<const N:usize>(v:&Value)->Result<[f64;N]>{
    let rows=v.as_array().filter(|r|r.len()==N).ok_or("E_SHAPE: actual physical Character coordinate extent")?;
    let mut out=[0.;N];for (i,v) in rows.iter().enumerate(){out[i]=real(v)?;}Ok(out)
}
fn number(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: actual Character instance index")?)?)}
fn string<'a>(v:&'a Value)->Result<&'a str>{v.as_str().filter(|s|!s.is_empty()).ok_or_else(||"E_TYPE: actual Character instance identity".into())}
fn transform(row:&Value)->Result<([f64;9],[f64;3],f64)>{
    let r=vector::<9>(&row["rotation"])?;let t=vector::<3>(&row["translationMeters"])?;let s=real(&row["scaleMetersPerUnit"])?;
    if s<=0.{return Err("E_RANGE: actual authored positive Character placement scale".into());}
    for i in 0..3{for j in 0..3{
        let value=(0..3).map(|k|r[3*i+k]*r[3*j+k]).sum::<f64>();
        if !value.is_finite()||(value-if i==j{1.}else{0.}).abs()>1e-9{return Err("E_GEOMETRY: authored Character placement rotation is not orthonormal".into());}
    }}
    let determinant=r[0]*(r[4]*r[8]-r[5]*r[7])-r[1]*(r[3]*r[8]-r[5]*r[6])+r[2]*(r[3]*r[7]-r[4]*r[6]);
    if (determinant-1.).abs()>1e-9{return Err("E_GEOMETRY: authored Character placement reflection or changed orientation".into());}
    Ok((r,t,s))
}
pub(super) fn original_wire<'a>(wire:&'a str,auth:&Value)->Result<Option<Value>>{
    if let Some(expected)=auth.get("physicalGeometryWireSha256"){
        if !is_sha(expected)||*expected!=sha(wire.as_bytes()){return Err("E_INTEGRITY: actual compound Character geometry source changed".into());}
        let wrapper:Value=serde_json::from_str(wire)?;
        if wrapper["schema"]!=COMPOUND||auth["physicalSourceSha256"]!=sha(string(&wrapper["authoredWire"])?.as_bytes()){return Err("E_INTEGRITY: exact authored Theme and Character source binding".into());}
        Ok(Some(wrapper))
    }else{
        if auth["physicalSourceSha256"]!=sha(wire.as_bytes()){return Err("E_INTEGRITY: exact authored physical construction changed".into());}
        Ok(None)
    }
}
/// Return actual additional representation bytes reserved for generated
/// world triangles, to be released with the source JSON at preparation end.
pub(super) fn materialize(physical:&mut Value,wrapper:&Value,auth:&Value,construction:&Value,b:&mut Budget,c:&AtomicBool)->Result<u64>{
    let authored=physical["characterInstances"].as_array().filter(|r|!r.is_empty()).ok_or("E_EVIDENCE: exact authored Character placement roster")?.clone();
    let rows=wrapper["instances"].as_array().filter(|r|r.len()==authored.len()).ok_or("E_EVIDENCE: complete actual Character geometry source roster")?;
    let roster=auth["geometrySources"].as_array().filter(|v|v.len()==rows.len()).ok_or("E_EVIDENCE: signed Character geometry authorities")?;
    let characters=construction["characters"].as_array().ok_or("E_EVIDENCE: selected Character identities")?;
    let material_count=physical["scene"]["materials"].as_array().ok_or("E_TYPE: actual authored physical materials")?.len();
    let maximum=number(&physical["transport"]["maximumTriangles"])?;
    let triangles=physical["scene"]["triangles"].as_array_mut().ok_or("E_TYPE: actual authored physical triangles")?;
    let base_triangles=triangles.len();let mut smooth_triangles=0usize;let mut unresolved_normals=0usize;let mut uv_corners=0usize;
    let mut objects=triangles.iter().map(|t|number(&t["object"])).collect::<Result<BTreeSet<_>>>()?;
    let mut seen=BTreeSet::new();let mut reserved=0u64;
    for (instance,(row,entry)) in authored.iter().zip(rows.iter().zip(roster)){
        b.charge(128,c)?;
        let id=string(&instance["id"])?;let identity=string(&instance["characterIdentity"])?;
        if !seen.insert(id)||characters.iter().filter(|v|v["id"]==identity).count()!=1||
            row["authority"]!=*entry||entry["id"]!=id||entry["characterIdentity"]!=identity{
            return Err("E_EVIDENCE: exact selected Character instance binding".into());
        }
        let pin=&entry["knowledge"];if pin["profile"]!="K01"||pin["namespace"].as_str().is_none_or(str::is_empty)||
            ["revision","sha256","manifestChunk"].iter().any(|k|!is_sha(&pin[*k]))||
            instance.get("knowledgeNamespace").is_some_and(|v|v!=&pin["namespace"])||instance.get("knowledgeRevision").is_some_and(|v|v!=&pin["revision"])||
            instance.get("representation").is_some_and(|v|v!=&entry["representation"]){
            return Err("E_EVIDENCE: actual selected K01 source authority".into());
        }
        let operation=string(&entry["operation"])?;
        if !matches!(operation,"character.geometry"|"character.deform"|"character.pose-glb"){return Err("E_EVIDENCE: actual owned Character geometry operation".into());}
        if instance.get("nativeTransforms").is_some()&&operation!="character.deform"||instance.get("pose").is_some()&&operation!="character.pose-glb"||
            !is_sha(&entry["geometrySha256"]){return Err("E_EVIDENCE: actual authored Character pose operation".into());}
        let geometry_wire=string(&row["geometryWire"])?;
        if entry["geometrySha256"]!=sha(geometry_wire.as_bytes()){return Err("E_INTEGRITY: exact acquired Character geometry changed".into());}
        let geometry:Value=serde_json::from_str(geometry_wire)?;
        if geometry["frame"]!=instance["sourceFrame"]||geometry["units"]!=instance["sourceUnits"]||string(&geometry["frame"]).is_err()||string(&geometry["units"]).is_err(){
            return Err("E_BINDING: actual Character placement coordinate frame and units".into());
        }
        let object=number(&instance["object"])?;if !objects.insert(object){return Err("E_CONFLICT: actual Character object identity already present in physical scene".into());}
        let(rotation,translation,scale)=transform(instance)?;
        let parts=geometry["parts"].as_array().filter(|r|!r.is_empty()).ok_or("E_EVIDENCE: actual retained Character geometry parts")?;
        let assignments=instance["partMaterials"].as_object();let mut part_ids=BTreeSet::new();
        for part in parts{
            let key=string(&part["id"])?;if !part_ids.insert(key){return Err("E_CONFLICT: repeated actual Character geometry part".into());}
            let material=number(if let Some(bindings)=assignments{bindings.get(key).ok_or("E_BINDING: missing authored Character part material")?}else{&instance["material"]})?;
            if material>=material_count{return Err("E_BINDING: actual Character authored material is absent".into());}
            let vertices=part["vertices"].as_array().filter(|r|!r.is_empty()).ok_or("E_SHAPE: actual Character vertices")?;
            let faces=part["faces"].as_array().filter(|r|!r.is_empty()).ok_or("E_SHAPE: actual Character faces")?;
            if triangles.len().checked_add(faces.len()).is_none_or(|n|n>maximum){return Err("E_BUDGET: authored physical scene triangle grant including Character geometry".into());}
            let temporary=(vertices.len()as u64).checked_mul(if part.get("normals").is_some(){48}else{24}).ok_or("E_LIMIT: Character world vertices")?;
            b.reserve(temporary)?;
            let pending=(||->Result<()>{
                let mut world=Vec::new();world.try_reserve_exact(vertices.len())?;
                for v in vertices{b.charge(48,c)?;let p=vector::<3>(v)?;
                    let world_point=std::array::from_fn::<_,3,_>(|i|translation[i]+scale*(0..3).map(|k|rotation[3*i+k]*p[k]).sum::<f64>());
                    if world_point.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual transformed Character geometry".into());}
                    world.push(world_point);
                }
                let normals=if let Some(rows)=part.get("normals"){
                    let rows=rows.as_array().filter(|r|r.len()==vertices.len()).ok_or("E_SHAPE: actual Character normal incidence")?;
                    b.charge((rows.len()as u64).checked_mul(32).ok_or("E_LIMIT: actual Character normals")?,c)?;
                    Some(rows.iter().map(|v|{let p=vector::<3>(v)?;let q=std::array::from_fn::<_,3,_>(|i|(0..3).map(|k|rotation[3*i+k]*p[k]).sum::<f64>());
                        let norm=q[0].hypot(q[1]).hypot(q[2]);if !norm.is_finite()||norm<=0.{return Err("E_GEOMETRY: actual Character surface normal".into());}Ok(q.map(|v|v/norm))
                    }).collect::<Result<Vec<_>>>()?)
                }else{None};
                let uv=part["uvSets"].as_object();
                if uv.is_some_and(|m|m.values().any(|v|v.as_array().is_none_or(|r|r.len()!=vertices.len()))){return Err("E_SHAPE: actual Character UV incidence".into());}
                for face in faces{b.charge(64,c)?;let f=face.as_array().filter(|v|v.len()==3).ok_or("E_SHAPE: actual Character triangle")?;
                    let [a,z,k]=[number(&f[0])?,number(&f[1])?,number(&f[2])?];
                    if a==z||a==k||z==k||[a,z,k].iter().any(|&i|i>=world.len()){return Err("E_GEOMETRY: actual Character triangle incidence".into());}
                    let mut triangle=json!({"vertices":[world[a],world[z],world[k]],"material":material,"object":object});
                    if let Some(normals)=&normals{
                        let u=std::array::from_fn::<_,3,_>(|i|world[z][i]-world[a][i]);
                        let v=std::array::from_fn::<_,3,_>(|i|world[k][i]-world[a][i]);
                        let cross=std::array::from_fn::<_,3,_>(|i|u[(i+1)%3]*v[(i+2)%3]-u[(i+2)%3]*v[(i+1)%3]);
                        let norm=cross[0].hypot(cross[1]).hypot(cross[2]);
                        if !norm.is_finite()||norm<=0.{return Err("E_GEOMETRY: actual Character face is degenerate".into());}
                        let normal=cross.map(|x|x/norm);
                        if [a,z,k].iter().all(|&j|(0..3).map(|i|normal[i]*normals[j][i]).sum::<f64>()>0.){
                            triangle["vertexNormals"]=json!([normals[a],normals[z],normals[k]]);smooth_triangles+=1;
                        }else{unresolved_normals+=1;}
                    }
                    if let Some(uv)=uv{let mut sets=serde_json::Map::new();
                        for (name,set) in uv{
                            let typed=name.parse::<usize>()?;if typed.to_string()!=name.as_str(){return Err("E_TYPE: actual Character UV-set name".into());}
                            sets.insert(name.clone(),json!([vector::<2>(&set[a])?,vector::<2>(&set[z])?,vector::<2>(&set[k])?]));
                        }
                        if !sets.is_empty(){uv_corners=uv_corners.checked_add(sets.len().checked_mul(3).ok_or("E_LIMIT: actual UV corners")?).ok_or("E_LIMIT: actual UV corner count")?;triangle["uvSets"]=Value::Object(sets);}
                    }
                    let bytes=crate::native_program::value_bytes(&triangle,b.max_bytes,0)?;
                    let next=reserved.checked_add(bytes).ok_or("E_LIMIT: actual materialized Character geometry")?;
                    b.reserve(bytes)?;reserved=next;triangles.push(triangle);
                }Ok(())
            })();b.release(temporary);pending?;
        }
        if assignments.is_some_and(|m|m.len()!=part_ids.len()){return Err("E_BINDING: extraneous authored Character part material".into());}
    }
    let added=triangles.len()-base_triangles;
    physical["characterInstanceEvidence"]=json!({"schema":COMPOUND,"geometryWireSha256":auth["physicalGeometryWireSha256"],
        "instances":rows.len(),"materializedTriangles":added,"authoredVertexNormalTriangles":smooth_triangles,"unresolvedAuthoredNormalTriangles":unresolved_normals,"actualUvCorners":uv_corners,
        "exactSourceGeometry":true,"canonicalMutation":false});
    Ok(reserved)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn actual_character_native_face_and_uv_enter_authored_world_without_overwriting_scene()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,100000);
        let pin=json!({"profile":"K01","namespace":"asterion:K01/a","revision":"a".repeat(64),"sha256":"b".repeat(64),"manifestChunk":"c".repeat(64)});
        let native=json!({"frame":"model","units":"cm","parts":[{"id":"native","vertices":[[0.,0.,0.],[100.,0.,0.],[0.,100.,0.]],
            "faces":[[0,1,2]],"normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],"uvSets":{"0":[[0.,0.],[1.,0.],[0.,1.]]}}]});
        let geometry=serde_json::to_string(&native)?;
        let entry=json!({"id":"scene-a","characterIdentity":"A","knowledge":pin,"representation":"actual-model","operation":"character.geometry","geometrySha256":sha(geometry.as_bytes())});
        let wrapper=json!({"schema":COMPOUND,"instances":[{"authority":entry,"geometryWire":geometry}]});
        let auth=json!({"physicalGeometryWireSha256":"d".repeat(64),"geometrySources":[entry]});
        let construction=json!({"characters":[{"id":"A"}]});
        let mut physical=json!({"characterInstances":[{"id":"scene-a","characterIdentity":"A","object":7,"material":0,"sourceFrame":"model","sourceUnits":"cm",
            "rotation":[0.,-1.,0.,1.,0.,0.,0.,0.,1.],"translationMeters":[2.,3.,4.],"scaleMetersPerUnit":0.01}],
            "scene":{"materials":[{}],"triangles":[{"object":1,"material":0,"vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]]}]},"transport":{"maximumTriangles":2}});
        let old=physical["scene"]["triangles"][0].clone();let bytes=materialize(&mut physical,&wrapper,&auth,&construction,&mut b,&c)?;
        assert!(bytes>0);assert_eq!(physical["scene"]["triangles"][0],old);
        let actual=&physical["scene"]["triangles"][1];assert_eq!(actual["vertices"],json!([[2.,3.,4.],[2.,4.,4.],[1.,3.,4.]]));
        assert_eq!(actual["vertexNormals"],json!([[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]]));
        assert_eq!(actual["uvSets"]["0"],native["parts"][0]["uvSets"]["0"]);
        assert_eq!(physical["characterInstanceEvidence"]["materializedTriangles"],1);assert_eq!(physical["characterInstanceEvidence"]["canonicalMutation"],false);
        Ok(())
    }
}
