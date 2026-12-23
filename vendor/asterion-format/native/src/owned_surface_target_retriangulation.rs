//! Recover an explicit oriented target triangulation over retained render vertices.
//! Search the actual admissible edit graph rather than relying on a caller's
//! diagonal sequence or on an unverified heuristic replacement. Every arc
//! executes the existing exact, protected topology/field/semantic edit; the
//! original is untouched until an entire target has been reached. A budget
//! exhaustion is not a proof of geometric impossibility.
use super::{id,rows,vertex,Budget,Result,topology_edit};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

type Face=[usize;3];
type Edge=[usize;2];
fn oriented(v:Face)->Face{
    let i=if v[0]<=v[1]&&v[0]<=v[2]{0}else if v[1]<=v[2]{1}else{2};
    [v[i],v[(i+1)%3],v[(i+2)%3]]
}
fn edge(a:usize,z:usize)->Edge{[a.min(z),a.max(z)]}
fn face(value:&Value,n:usize)->Result<Face>{
    let row=value.as_array().filter(|v|v.len()==3).ok_or("E_TYPE: target triangle incidence")?;
    let f=[vertex(&row[0],n)?,vertex(&row[1],n)?,vertex(&row[2],n)?];
    if f[0]==f[1]||f[1]==f[2]||f[2]==f[0]{return Err("E_TOPOLOGY: degenerate target face".into());}
    Ok(oriented(f))
}
fn part<'a>(asset:&'a Value,name:&str)->Result<&'a Value>{
    let mut found=rows(asset,"components")?.iter().filter(|p|p["id"]==name);
    let p=found.next().ok_or("E_SCOPE: target component absent")?;
    if found.next().is_some(){return Err("E_INTEGRITY: duplicate target component".into());}Ok(p)
}
fn selected(asset:&Value,name:&str,role:&str,b:&mut Budget,c:&AtomicBool)->Result<Vec<Face>>{
    let p=part(asset,name)?;let n=rows(p,"vertices")?.len();
    let f=rows(p,"triangles")?;let labels=rows(p,"faceLabels")?;
    if f.len()!=labels.len(){return Err("E_INTEGRITY: incomplete target face role incidence".into());}
    b.reserve(u64::try_from(f.len())?.checked_mul(24).ok_or("E_LIMIT: target face workspace")?)?;
    let mut out=Vec::new();
    for (row,label) in f.iter().zip(labels){
        b.charge(16,c)?;
        if label==role{out.push(face(row,n)?);}
    }
    if out.is_empty(){return Err("E_SCOPE: target role has no retained faces".into());}Ok(out)
}
struct Domain{boundary:BTreeMap<Edge,bool>,interior:BTreeSet<Edge>,vertices:BTreeSet<usize>,faces:BTreeSet<Face>}
fn domain(faces:&[Face],b:&mut Budget,c:&AtomicBool)->Result<Domain>{
    let mut uses=BTreeMap::<Edge,(bool,u8)>::new();let mut vertices=BTreeSet::new();let mut seen=BTreeSet::new();
    b.reserve(u64::try_from(faces.len())?.checked_mul(768).ok_or("E_LIMIT: target domain incidence")?)?;
    for &f in faces{
        b.charge(48,c)?;
        if !seen.insert(f){return Err("E_TOPOLOGY: duplicate oriented target face".into());}
        vertices.extend(f);
        for i in 0..3{
            let a=f[i];let z=f[(i+1)%3];let e=edge(a,z);let forward=a<z;
            match uses.get_mut(&e){
                Some((first,n))=>{if *n!=1||*first==forward{return Err("E_TOPOLOGY: target edge has nonmanifold or inconsistent orientation".into());}*n=2;},
                None=>{uses.insert(e,(forward,1));},
            }
        }
    }
    let mut boundary=BTreeMap::new();let mut interior=BTreeSet::new();
    for (e,(direction,n)) in uses{if n==1{boundary.insert(e,direction);}else{interior.insert(e);}}
    Ok(Domain{boundary,interior,vertices,faces:seen})
}
fn missing(actual:&Domain,wanted:&Domain)->usize{wanted.interior.difference(&actual.interior).count()+wanted.faces.difference(&actual.faces).count()}
fn extent(v:&Value,b:&Budget)->Result<u64>{crate::native_program::value_bytes(v,b.max_bytes.saturating_sub(b.live_bytes),0)}
struct Node{asset:Value,changes:Vec<Value>,depth:usize,bytes:u64}
fn key(asset:&Value,name:&str,faces:&[Face],b:&mut Budget,c:&AtomicBool)->Result<Vec<u8>>{
    // Face slots and actual semantic locators are part of the state: two
    // equal triangle sets need not admit the same next protected edit.
    let p=part(asset,name)?;
    let fields=[&asset["semanticBindings"],&asset["extras"]["asterionDiagonalMaterialPoints"],&p["sourceFaces"],&p["uvCharts"]];
    let bytes=fields.iter().try_fold(0u64,|sum,v|->Result<u64>{Ok(sum.checked_add(extent(v,b)?).ok_or("E_LIMIT: target state authority key")?)})?;
    b.reserve(bytes.checked_mul(2).and_then(|n|n.checked_add(u64::try_from(faces.len()).ok()?.checked_mul(96)?)).ok_or("E_LIMIT: target search key")?)?;
    b.charge(bytes.checked_add(u64::try_from(faces.len())?.checked_mul(32).ok_or("E_LIMIT: target key work")?).ok_or("E_LIMIT: target key work")?,c)?;
    Ok(serde_json::to_vec(&(faces,fields))?)
}
fn node_bytes(asset:&Value,changes:&[Value],b:&Budget)->Result<u64>{
    let mut bytes=extent(asset,b)?.checked_add(512).ok_or("E_LIMIT: target state allocation")?;
    for change in changes{bytes=bytes.checked_add(extent(change,b)?).ok_or("E_LIMIT: target receipts allocation")?;}
    Ok(bytes)
}
fn blocked(e:&str)->bool{
    // Only rejection of an individual geometric/semantic arc may be
    // skipped. Budget, cancellation, corruption and missing authority are
    // not silently treated as a blocked diagonal.
    e.starts_with("E_GEOMETRY:")||e.starts_with("E_TOPOLOGY:")||
    e.starts_with("E_SCOPE:")||e.starts_with("E_UNIDENTIFIED:")
}
fn search(source:&Value,name:&str,role:&str,target:&[Face],requirements:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Value,Vec<Value>)>{
    b.with_live_scope(|b|{
        let wanted=domain(target,b,c)?;
        let original=selected(source,name,role,b,c)?;
        let start=domain(&original,b,c)?;
        if target.len()!=original.len()||start.boundary!=wanted.boundary||start.vertices!=wanted.vertices{
            return Err("E_SCOPE: target must retain the actual oriented patch boundary, face count and vertex roster".into());
        }
        let initial=node_bytes(source,&[],b)?;b.reserve(initial)?;
        let first_key=key(source,name,&original,b,c)?;
        let mut visited=BTreeSet::new();visited.insert(first_key);
        let mut frontier=BTreeMap::new();
        frontier.insert((missing(&start,&wanted),0usize,0u64),Node{asset:source.clone(),changes:Vec::new(),depth:0,bytes:initial});
        let mut serial=0u64;
        while let Some((_,node))=frontier.pop_first(){
            b.charge(1,c)?;
            let scan=b.with_live_scope(|b|{
                let faces=selected(&node.asset,name,role,b,c)?;
                let d=domain(&faces,b,c)?;
                Ok((d.faces==wanted.faces,d.interior.into_iter().collect::<Vec<_>>()))
            })?;
            let (done,edges)=scan;
            if done{return Ok((node.asset,node.changes));}
            let edge_bytes=u64::try_from(edges.len())?.checked_mul(16).ok_or("E_LIMIT: target edge roster")?;b.reserve(edge_bytes)?;
            for e in edges{
                let trial=b.with_live_scope(|b|{
                    b.charge(16,c)?;
                    let one=json!({"regions":[{"component":name,"faceLabels":[role]}],"edgeFlips":[{"component":name,"edge":e}]});
                    let clone_bytes=extent(&node.asset,b)?;
                    b.reserve(clone_bytes.checked_mul(2).ok_or("E_LIMIT: actual target flip workspace")?)?;
                    let output=match topology_edit::flip(&node.asset,&one,requirements,b,c){
                        Ok(v)=>v,
                        Err(err)=>{if blocked(&err.to_string()){return Ok(None);}return Err(err);}
                    };
                    let faces=selected(&output["asset"],name,role,b,c)?;
                    let d=domain(&faces,b,c)?;
                    if d.boundary!=wanted.boundary||d.vertices!=wanted.vertices||faces.len()!=target.len(){
                        return Err("E_INVARIANT: protected flip changed target patch boundary or roster".into());
                    }
                    let signature=key(&output["asset"],name,&faces,b,c)?;
                    if visited.contains(&signature){return Ok(None);}
                    let mut output=output;
                    let asset=output["asset"].take();
                    let delta=output["topologyChanges"].take();
                    let mut changes=Vec::new();
                    let history=node_bytes(&Value::Null,&node.changes,b)?;
                    b.reserve(history)?;
                    changes.extend(node.changes.iter().cloned());
                    changes.extend(delta.as_array().ok_or("E_INVARIANT: target flip receipts")?.iter().cloned());
                    let bytes=node_bytes(&asset,&changes,b)?;
                    Ok(Some((missing(&d,&wanted),signature,asset,changes,bytes)))
                })?;
                if let Some((score,signature,asset,changes,bytes))=trial{
                    let signature_bytes=u64::try_from(signature.capacity())?.checked_add(192).ok_or("E_LIMIT: target visited state")?;
                    b.reserve(signature_bytes.checked_add(bytes).ok_or("E_LIMIT: retained target search state")?)?;
                    visited.insert(signature);
                    serial=serial.checked_add(1).ok_or("E_LIMIT: target search serial")?;
                    let depth=node.depth.checked_add(1).ok_or("E_LIMIT: target search depth")?;
                    frontier.insert((score,depth,serial),Node{asset,changes,depth,bytes});
                }
            }
            b.release(edge_bytes);b.release(node.bytes);
        }
        Err("E_UNIDENTIFIED: no admissible exact flip path to this oriented target under the retained feature, semantic and field constraints".into())
    })
}

pub(super) fn apply(source:&Value,scope:&Value,requirements:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let mut requested=BTreeSet::new();
        for row in rows(scope,"regions")?{
            let name=id(row,"component")?;
            for role in rows(row,"faceLabels")?{
                let role=role.as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: target face role")?;
                b.charge(8,c)?;b.reserve(128)?;
                if !requested.insert((name,role)){return Err("E_SCOPE: duplicate target region".into());}
            }
        }
        if requested.is_empty(){return Err("E_SCOPE: target retessellation needs a selected region".into());}
        let targets=rows(scope,"retriangulationTargets")?;
        if targets.len()!=requested.len(){return Err("E_SCOPE: one target for every selected component role".into());}
        let mut retained=extent(source,b)?;b.reserve(retained)?;
        let mut current=source.clone();let mut changes=Vec::new();let mut reports=Vec::new();
        for row in targets{
            b.charge(16,c)?;
            let name=id(row,"component")?;let role=id(row,"faceLabel")?;
            if !requested.remove(&(name,role)){return Err("E_SCOPE: unselected or duplicate target role".into());}
            let n=rows(part(&current,name)?,"vertices")?.len();
            let input=rows(row,"triangles")?;
            let target_bytes=u64::try_from(input.len())?.checked_mul(24).ok_or("E_LIMIT: target triangles")?;
            b.reserve(target_bytes)?;
            let mut target=Vec::new();
            for f in input{b.charge(8,c)?;target.push(face(f,n)?);}
            let (asset,delta)=search(&current,name,role,&target,requirements,b,c)?;
            let next_bytes=extent(&asset,b)?;b.reserve(node_bytes(&asset,&delta,b)?)?;
            let count=delta.len();
            current=asset;changes.extend(delta);
            b.release(retained);b.release(target_bytes);
            retained=next_bytes;
            b.reserve(256)?;
            reports.push(json!({"component":name,"faceLabel":role,"orientedTargetFaces":input.len(),"verifiedFlipCount":count}));
        }
        if !requested.is_empty(){return Err("E_INVARIANT: incomplete target region transaction".into());}
        // Reobserve every target on the final transaction, not only the
        // intermediate search state for that component.
        for row in targets{
            b.with_live_scope(|b|{
                let name=id(row,"component")?;let role=id(row,"faceLabel")?;
                let n=rows(part(&current,name)?,"vertices")?.len();
                let target=rows(row,"triangles")?.iter().map(|v|face(v,n)).collect::<Result<Vec<_>>>()?;
                let actual=selected(&current,name,role,b,c)?;
                if domain(&actual,b,c)?.faces!=domain(&target,b,c)?.faces{
                    return Err("E_INVARIANT: final target triangulation differs from requested oriented incidence".into());
                }
                Ok(())
            })?;
        }
        Ok(json!({"asset":current,"changedVertices":0,"insertedVertices":0,"topologyChanges":changes,
            "targetRetriangulation":reports,"untargetedState":"exactly-retained","authority":"pinned-prior-native-surface"}))
    })
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn reaches_a_multi_flip_target_without_caller_edge_sequence(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<28);
        let p=json!({"components":[{
            "id":"p","vertices":[[0.,0.,0.],[2.,0.,0.],[3.,1.,0.],[2.,2.,0.],[0.,2.,0.]],
            "triangles":[[0,1,2],[0,2,3],[0,3,4]],"topologyFaces":[[0,1,2],[0,2,3],[0,3,4]],
            "topologyVertices":[0,1,2,3,4],"uvVertices":[0,1,2,3,4],
            "uv":[[0.,0.],[2.,0.],[3.,1.],[2.,2.],[0.,2.]],"normals":null,
            "weights":[],"joint_indices":[],"sourceVertexWeights":[[[0,1]],[[1,1]],[[2,1]],[[3,1]],[[4,1]]],
            "sourceFaces":[[0],[1],[2]],"faceLabels":["r","r","r"],"faceMaterials":[0,0,0],
            "uvCharts":[{"firstFace":0,"faceCount":3,"sourceFaces":[0,1,2]}]
        }],"extras":{}});
        let scope=json!({"regions":[{"component":"p","faceLabels":["r"]}],
            "retriangulationTargets":[{"component":"p","faceLabel":"r","triangles":[[1,2,3],[1,3,4],[1,4,0]]}]});
        let requirements=json!({"components":[{"component":"p","featureEdges":[]}]});
        let out=apply(&p,&scope,&requirements,&mut b,&c).unwrap();
        assert_eq!(out["targetRetriangulation"][0]["verifiedFlipCount"],2);
        assert_eq!(out["asset"]["components"][0]["vertices"],p["components"][0]["vertices"]);
        let protected=json!({"components":[{"component":"p","featureEdges":[{"vertices":[0,2],"kind":"hard-edge"}]}]});
        assert!(apply(&p,&scope,&protected,&mut b,&c).is_err());
        let mut wrong=scope.clone();wrong["retriangulationTargets"][0]["triangles"][0]=json!([1,3,2]);
        assert!(apply(&p,&wrong,&requirements,&mut b,&c).is_err());
        assert_eq!(p["components"][0]["triangles"],json!([[0,1,2],[0,2,3],[0,3,4]]));
    }
}
