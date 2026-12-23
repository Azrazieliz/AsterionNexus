//! Build an actual metric E03 cage for the compatible, scoped K04 operator.
//! The foreign result is a proposed displacement, not authority to rewrite
//! topology, sources, materials, rigs, UVs, or unrelated scene metadata.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

type Point=[f64;3];
fn array(v:&Value)->Result<&Vec<Value>>{v.as_array().ok_or_else(||"E_TYPE: actual style surface array".into())}
fn point(v:&Value)->Result<Point>{
    let xyz=array(v)?;if xyz.len()!=3{return Err("E_TYPE: metric style cage point".into());}
    let mut p=[0.;3];for (i,x) in xyz.iter().enumerate(){p[i]=x.as_f64().filter(|x|x.is_finite()).ok_or("E_TYPE: finite style cage point")?;}Ok(p)
}
fn id(v:&Value)->Result<&str>{v["id"].as_str().filter(|v|!v.is_empty()).ok_or_else(||"E_IDENTITY: retained style part".into())}
fn effective_rig(p:&Value)->bool{
    ["weights","joint_indices","morphTargets","morph_targets","displacementBasis"].iter().any(|key|
        p[*key].as_array().is_some_and(|v|!v.is_empty()))||!p["skin"].is_null()
}
fn bindings(p:Point,lower:Point,upper:Point,controls:&[String;8])->Vec<Value>{
    let s:[f64;3]=std::array::from_fn(|i|((p[i]-lower[i])/(upper[i]-lower[i])).clamp(0.,1.));
    controls.iter().enumerate().filter_map(|(j,control)|{
        let weight=(0..3).map(|i|if j&(1<<i)==0{1.-s[i]}else{s[i]}).product::<f64>();
        (weight>0.).then(||json!({"control":control,"weight":weight}))
    }).collect()
}

pub(super) fn prepare(asset:&Value,required:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let scene=array(&asset["components"])?;
    let frame=asset["frame"].as_str().filter(|s|!s.is_empty()).ok_or("E_BINDING: exact retained metric style frame")?;
    let controls_limit=policy["maximumStyleControls"].as_u64().filter(|n|*n>=8).ok_or("E_LIMIT: file-owned cage variable grant")?;
    let vertex_count=scene.iter().try_fold(0u64,|a,row|a.checked_add(row["vertices"].as_array()?.len()as u64)).ok_or("E_LIMIT: style input vertex count")?;
    b.reserve(crate::native_program::value_bytes(asset,b.max_bytes.saturating_sub(b.live_bytes),0)?
        .checked_add(vertex_count.checked_mul(8192).ok_or("E_LIMIT: style vertex cage input")?).ok_or("E_LIMIT: style projection")?)?;
    let wanted=array(&required["components"])?;
    let mut parts=vec![];let mut controls=vec![];let mut edges=vec![];let mut cells=vec![];let mut anchors=vec![];let mut protected=vec![];
    let mut ids=BTreeSet::new();
    for p in scene{
        b.charge(32,c)?;
        let name=id(p)?;
        if !ids.insert(name){return Err("E_IDENTITY: duplicate original style part".into());}
        if effective_rig(p){continue;}
        if controls.len()as u64+8>controls_limit{return Err("E_LIMIT: complete style cage exceeds the owned operation's admitted size".into());}
        let rows=array(&p["vertices"])?;
        if rows.len()<3{return Err("E_BINDING: actual style part requires triangles".into());}
        let mut lower=[f64::INFINITY;3];let mut upper=[f64::NEG_INFINITY;3];
        for v in rows{b.charge(8,c)?;let p=point(v)?;for i in 0..3{lower[i]=lower[i].min(p[i]);upper[i]=upper[i].max(p[i]);}}
        let span=(0..3).map(|i|upper[i]-lower[i]).fold(0f64,f64::max);
        if !span.is_finite()||span<=0.{return Err("E_GEOMETRY: zero or unbounded style cage".into());}
        // A planar part is an ordinary input. Give only the auxiliary cage
        // sufficient thickness; never thicken or replace the actual part.
        for i in 0..3{
            if upper[i]-lower[i]<span*0.125{let mid=lower[i]+(upper[i]-lower[i])*0.5;lower[i]=mid-span*0.0625;upper[i]=mid+span*0.0625;}
            if !lower[i].is_finite()||!upper[i].is_finite()||lower[i]>=upper[i]{return Err("E_GEOMETRY: nonreconstructible finite bounding cage".into());}
        }
        let controls_id=std::array::from_fn(|i|format!("{name}/style-control/{i}"));
        let role=p["role"].as_str().or_else(||p["semanticRole"].as_str()).unwrap_or(name);
        let feature=p["feature"].as_str().unwrap_or(name);
        for j in 0..8{
            let position:Point=std::array::from_fn(|i|if j&(1<<i)==0{lower[i]}else{upper[i]});
            controls.push(json!({"id":controls_id[j],"position":position,"role":role,"feature":feature}));
            for i in 0..3{let next=j^(1<<i);if j<next{edges.push(json!({"a":controls_id[j],"b":controls_id[next],"weight":1.}));}}
        }
        for perm in [[0,1],[0,2],[1,0],[1,2],[2,0],[2,1]]{
            let j=1<<perm[0];let k=j|(1<<perm[1]);
            cells.push(json!({"controls":[controls_id[0],controls_id[j],controls_id[k],controls_id[7]]}));
        }
        let mut mapped=vec![];
        for v in rows{b.charge(128,c)?;mapped.push(bindings(point(v)?,lower,upper,&controls_id));}
        let mut vertex_locks=BTreeSet::new();
        for scope in wanted.iter().filter(|w|w["component"]==name){
            for v in array(&scope["protectedVertices"])?{b.charge(2,c)?;vertex_locks.insert(v.as_u64().and_then(|v|usize::try_from(v).ok())
                .filter(|j|*j<rows.len()).ok_or("E_BINDING: actual original protected style vertex")?);}
        }
        for j in vertex_locks{
            b.charge(8,c)?;
            let lock=format!("{name}/style-protected-vertex/{j}");
            protected.push(lock.clone());
            anchors.push(json!({"feature":lock,"originalPart":name,"originalVertex":j,"binding":mapped[j],"position":rows[j]}));
        }
        parts.push(json!({"id":name,"role":role,"feature":feature,"vertices":rows,"vertexBindings":mapped,
            "faces":p["triangles"],"normals":p["normals"]}));
    }
    if parts.is_empty(){return Err("E_INAPPLICABLE: no editable static surface for the selected K04 cage contract".into());}
    Ok(json!({"native":{"schema":"asterion.native-metric-style-mesh/1","frame":frame,"units":"m",
        "controlPoints":controls,"controlEdges":edges,"orientationCells":cells,
        "semanticAnchors":anchors,"parts":parts,"paths":[],"regions":[]},"protected":protected}))
}

fn subtract(a:Point,b:Point)->Point{std::array::from_fn(|i|a[i]-b[i])}
fn cross(a:Point,b:Point)->Point{[a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0]]}

pub(super) fn apply(asset:&Value,original:&Value,styled:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let source=&original["native"];
    if source["schema"]!="asterion.native-metric-style-mesh/1"||styled["schema"]!=source["schema"]||
        styled["units"]!="m"||styled["frame"]!=asset["frame"]||styled["frame"]!=source["frame"]||
        styled["semanticAnchors"]!=source["semanticAnchors"]||styled["controlEdges"]!=source["controlEdges"]||
        styled["orientationCells"]!=source["orientationCells"]||styled["paths"]!=source["paths"]||styled["regions"]!=source["regions"]{
        return Err("E_BINDING: Style result leaves the exact native metric displacement contract".into());
    }
    let parts=array(&source["parts"])?;let result=array(&styled["parts"])?;
    if parts.len()!=result.len(){return Err("E_BINDING: protected native part roster changed".into());}
    let mut adapted=BTreeMap::new();
    let input=crate::native_program::value_bytes(asset,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(input.checked_mul(3).ok_or("E_LIMIT: simultaneous initial and styled E03 meshes")?)?;
    let mut candidate=asset.clone();
    let mut changes=vec![];
    for (base,selected) in parts.iter().zip(result){
        b.charge(64,c)?;
        let name=id(base)?;
        if id(selected)?!=name||selected["faces"]!=base["faces"]||selected["vertexBindings"]!=base["vertexBindings"]||
            selected["role"]!=base["role"]||selected["feature"]!=base["feature"]||adapted.insert(name,(base,selected)).is_some(){
            return Err("E_BINDING: native K04 displacement cannot replace E03 incidence, bindings or semantic identity".into());
        }
    }
    let mut locked:BTreeMap<&str,BTreeSet<usize>>=BTreeMap::new();
    for anchor in array(&source["semanticAnchors"])?{
        b.charge(32,c)?;
        let name=anchor["originalPart"].as_str().ok_or("E_IDENTITY: locked style component")?;
        let index=anchor["originalVertex"].as_u64().and_then(|v|usize::try_from(v).ok()).ok_or("E_RANGE: locked style vertex")?;
        if !locked.entry(name).or_default().insert(index){return Err("E_BINDING: duplicate locked style vertex".into());}
    }
    let components=candidate["components"].as_array_mut().ok_or("E_TYPE: owned editable mesh components")?;
    for p in components{
        b.charge(16,c)?;
        let name=id(p)?.to_owned();
        let Some((base,selected))=adapted.remove(name.as_str())else{continue;};
        if effective_rig(p)||p["vertices"]!=base["vertices"]||p["triangles"]!=base["faces"]{
            return Err("E_BINDING: Style projection does not name the exact original eligible component".into());
        }
        let original=array(&p["vertices"])?;let changed=array(&selected["vertices"])?;
        if original.len()!=changed.len(){return Err("E_BINDING: style changed native vertex extent".into());}
        if original==changed{continue;}
        let mut xyz=Vec::with_capacity(changed.len());
        let mut normal=vec![[0.;3];changed.len()];
        let mut moved=0usize;
        let component_locks=locked.get(name.as_str());
        for (index,(v,now)) in original.iter().zip(changed).enumerate(){
            b.charge(28,c)?;
            let old=point(v)?;let mut z=point(now)?;
            if component_locks.is_some_and(|ids|ids.contains(&index)){
                let delta=subtract(old,z);
                let scale=old.into_iter().fold(1f64,|m,v|m.max(v.abs()));
                if delta[0].hypot(delta[1]).hypot(delta[2])>scale*64.*f64::EPSILON{
                    return Err("E_AUTHORITY: actual visible locked native point moved by K04".into());
                }
                // Restore the exact original floating coordinates after
                // allowing only solver roundoff, before face/normal checks.
                z=old;
            }
            moved+=usize::from(old!=z);xyz.push(z);
        }
        if moved==0{continue;}
        for a in array(&p["triangles"])?{
            b.charge(64,c)?;let face=array(a)?;if face.len()!=3{return Err("E_TOPOLOGY: exact style face incidence".into());}
            let mut u=[0;3];for(i,j)in face.iter().enumerate(){u[i]=j.as_u64().and_then(|v|usize::try_from(v).ok()).filter(|v|*v<xyz.len()).ok_or("E_RANGE: styled face vertex")?;}
            let area=cross(subtract(xyz[u[1]],xyz[u[0]]),subtract(xyz[u[2]],xyz[u[0]]));
            if area.iter().any(|v|!v.is_finite())||area==[0.;3]{return Err("E_TOPOLOGY: K04 collapsed an actual native face".into());}
            for j in u{for i in 0..3{normal[j][i]+=area[i];}}
        }
        for v in &mut normal{b.charge(16,c)?;let len=v[0].hypot(v[1]).hypot(v[2]);
            if len<=0.||!len.is_finite(){return Err("E_TOPOLOGY: no independently reproducible styled vertex normal".into());}
            for x in v{*x/=len;}
        }
        p["vertices"]=json!(xyz);p["normals"]=json!(normal);
        // Prior tangent vectors belong to the pre-style surface. The native
        // renderer and conventional reader derive this UV frame from normals.
        if let Some(object)=p.as_object_mut(){object.remove("tangents");}
        changes.push(json!({"component":name,"movedVertices":moved}));
    }
    if !adapted.is_empty()||changes.is_empty(){return Err("E_INAPPLICABLE: selected K04 has no actual supported metric geometry effect".into());}
    for anchor in array(&source["semanticAnchors"])?{
        b.charge(32,c)?;
        let name=anchor["originalPart"].as_str().ok_or("E_IDENTITY: locked style component")?;
        let actual_parts=array(&candidate["components"])?;
        b.charge(actual_parts.len() as u64,c)?;
        let current=actual_parts.iter().find(|r|r["id"]==name).ok_or("E_IDENTITY: locked component missing")?;
        let index=anchor["originalVertex"].as_u64().and_then(|v|usize::try_from(v).ok()).ok_or("E_RANGE: locked style vertex")?;
        let moved=array(&current["vertices"])?.get(index).ok_or("E_RANGE: locked style vertex missing")?;
        // Recompute from the actual accepted coordinates, not the supplied
        // returned anchor row which could name a detached unchanged value.
        let old=point(&anchor["position"])?;let actual=point(moved)?;
        if old.map(f64::to_bits)!=actual.map(f64::to_bits){
            return Err("E_AUTHORITY: styled surface did not retain the exact original metric point".into());
        }
    }
    Ok(json!({"asset":candidate,"changes":changes,"derivedVertexNormals":true,
        "uvTopologySkinAndMaterialsPreserved":true,"originalAuthorityChanged":false}))
}

#[cfg(test)]
mod future_native_style{
    use super::*;
    #[test]
    fn compatible_morphology_changes_real_flat_source_and_cannot_modify_sealed_points()->Result<()>{
        let asset=json!({"frame":"m","joints":[],"materials":[{"id":"paper"}],"components":[{
            "id":"fin","role":"flared-fin","material":0,"vertices":[[0.,0.,0.],[2.,0.,0.],[0.,1.,0.]],
            "normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],"triangles":[[0,1,2]],"uv":[[0.,0.],[1.,0.],[0.,1.]]
        }]});
        let requirements=json!({"components":[{"component":"fin","protectedVertices":[0,1]}]});
        let mut budget=Budget::new(16<<20,2000000);let cancel=AtomicBool::new(false);
        let projected=prepare(&asset,&requirements,&json!({"maximumStyleControls":8}),&mut budget,&cancel)?;
        assert_eq!(projected["native"]["orientationCells"].as_array().unwrap().len(),6);
        for rows in array(&projected["native"]["parts"][0]["vertexBindings"])?{
            let exact:f64=array(rows)?.iter().map(|row|row["weight"].as_f64().unwrap()).sum();
            assert!((exact-1.).abs()<1.0e-12);
        }
        let mut styled=projected["native"].clone();
        styled["parts"][0]["vertices"][2]=json!([0.,1.5,0.5]);
        styled["parts"][0]["vertices"][0]=json!([0.,1.0e-16,0.]);
        let result=apply(&asset,&projected,&styled,&mut budget,&cancel)?;
        assert_eq!(result["changes"][0]["movedVertices"],1);
        assert_eq!(result["asset"]["components"][0]["vertices"][0],asset["components"][0]["vertices"][0]);
        assert_eq!(result["asset"]["components"][0]["triangles"],asset["components"][0]["triangles"]);
        assert_eq!(result["asset"]["components"][0]["uv"],asset["components"][0]["uv"]);
        assert_eq!(result["asset"]["materials"],asset["materials"]);
        assert!(result["asset"]["components"][0]["normals"][0][1].as_f64().unwrap()<0.);
        styled["parts"][0]["vertices"][1]=json!([2.,0.,0.1]);
        assert!(apply(&asset,&projected,&styled,&mut budget,&cancel).is_err());
        Ok(())
    }
}
