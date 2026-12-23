//! Independent verification of authored assembly seats on actual active
//! conventional world triangles, not a purported native success receipt.
use super::*;

struct Seat{point:Point,normal:Point,tangent:Point}
fn direction(v:Point)->Result<Point>{
    let l=length(v);if !l.is_finite()||l<=0.{return Err("E_EXPORT: valid conventional port surface direction".into());}
    Ok(scale(v,l.recip()))
}
fn probe(components:&[Value],scene:&[SceneTriangle],domains:&[DecodedDomain],component:&Value,row:&Value,
         b:&mut Budget,c:&AtomicBool)->Result<Seat>{
    b.charge(u64::try_from(components.len())?.saturating_mul(16)+192,c)?;
    let id=components.iter().position(|v|v["id"]==*component).ok_or("E_EXPORT: actual port component was lost")?;
    let domain=domains.get(id).ok_or("E_EXPORT: actual conventional scene lacks an active port domain")?;
    let face=count(&row["face"])?;
    let index=domain.first.checked_add(face).filter(|i|*i<domain.end).ok_or("E_EXPORT: original port points outside actual reopened geometry")?;
    let (verts,_,owner,ordinal)=scene.get(index).ok_or("E_EXPORT: original port has no observed active triangle")?;
    if *owner!=id||*ordinal!=face{return Err("E_EXPORT: original port selected an unrelated decoded triangle".into());}
    let weights=vector::<3>(&row["barycentric"])?;
    let total:f64=weights.iter().sum();
    if (total-1.).abs()>1.0e-12||weights.iter().any(|q|*q<0.||*q>1.){
        return Err("E_EXPORT: conventional seat must be supported by actual mesh incidence".into());
    }
    let [a,z,q]=*verts;
    let edge=match count(&row["tangentEdge"])?{0=>sub(z,a),1=>sub(q,z),2=>sub(a,q),_=>return Err("E_EXPORT: actual port tangent edge ordinal".into())};
    Ok(Seat{point:scale(add(add(scale(a,weights[0]),scale(z,weights[1])),scale(q,weights[2])),total.recip()),
        normal:direction(cross(sub(z,a),sub(q,a)))?,tangent:direction(edge)?})
}
fn bind_requests(recipe:&Value,observed:&[Value],b:&mut Budget,c:&AtomicBool)->Result<()>{
    let source=array(&recipe["components"])?;
    b.reserve(bytes(source.len(),192)?)?;
    let mut parts=BTreeMap::new();let mut expected_count=0usize;
    for part in source{
        b.charge(32,c)?;
        let name=part["id"].as_str().ok_or("E_BINDING: exact signed attachment component")?;
        if parts.insert(name,part).is_some(){return Err("E_BINDING: distinct signed native assembly component IDs".into());}
        if !part["attach"].is_null(){expected_count+=1;}
    }
    if expected_count!=observed.len(){return Err("E_EXPORT: native port result omits a signed attachment".into());}
    for actual in observed{
        let child=actual["component"].as_str().and_then(|name|parts.get(name)).ok_or("E_EXPORT: no such authored child part")?;
        let source=&child["attach"];
        let parent=source["component"].as_str().and_then(|name|parts.get(name)).ok_or("E_EXPORT: no such authored parent part")?;
        if source["component"]!=actual["parent"]||["separationMetres","twistRadians","maximumResidualMetres"].into_iter()
            .any(|k|source[k].as_f64().zip(actual[k].as_f64()).is_none_or(|(a,z)|a!=z)){
            return Err("E_EXPORT: native port claim changes the originally signed placement".into());
        }
        for (part,key) in [(child,"ownPort"),(parent,"parentPort")]{
            let proof=&actual[key];
            let rows=array(&part["surfacePorts"])?;
            b.charge(u64::try_from(rows.len())?.saturating_mul(16)+96,c)?;
            if proof["id"]!=source[key]{return Err("E_EXPORT: signed assembly port identity changed".into());}
            let mut candidates=rows.iter().filter(|v|v["id"]==source[key]);
            let port=candidates.next().ok_or("E_EXPORT: exact signed assembly port does not exist")?;
            if candidates.next().is_some()||port["face"]!=proof["face"]||port["tangentEdge"]!=proof["tangentEdge"]||
                vector::<3>(&port["barycentric"])?!=vector::<3>(&proof["barycentric"])?{
                return Err("E_EXPORT: retained port does not bind to its actual signed original face coordinate".into());
            }
        }
    }
    Ok(())
}
pub(super) fn observe(expected:&Value,decoded:&Value,requirements:&Value,components:&[Value],scene:&[SceneTriangle],domains:&[DecodedDomain],
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let path="/extras/asterionAxisAssembly/portPlacement";
    let original=expected.pointer(path);
    let observed=decoded["document"].pointer(path);
    if original!=observed{return Err("E_EXPORT: exact native part seat and editable source graph lost in conventional output".into());}
    let Some(rows)=original else{return Ok(Value::Null);};
    let rows=array(rows)?;
    if !requirements["verifyAuthoredRationalAssembly"].is_null(){
        b.with_live_scope(|b|bind_requests(&requirements["verifyAuthoredRationalAssembly"],rows,b,c))?;
    }
    if rows.len()>components.len(){return Err("E_BINDING: bounded distinct conventional attachment roster".into());}
    b.reserve(bytes(rows.len(),4096)?)?;
    let mut report=Vec::new();let mut seen=BTreeSet::new();
    for row in rows{
        b.charge(96,c)?;
        let name=row["component"].as_str().ok_or("E_EXPORT: exact retained attachment part")?;
        if !seen.insert(name)||row["component"]==row["parent"]||row["solvedFromActualPartFaces"]!=true{
            return Err("E_EXPORT: distinct actual independently observed assembly seat relation".into());
        }
        let parent=probe(components,scene,domains,&row["parent"],&row["parentPort"],b,c)?;
        let child=probe(components,scene,domains,&row["component"],&row["ownPort"],b,c)?;
        let gap=number(&row["separationMetres"])?;
        let tol=positive(&row["maximumResidualMetres"])?;
        let twist=number(&row["twistRadians"])?;
        let v=direction(cross(parent.normal,parent.tangent))?;
        let tangent=add(scale(parent.tangent,libm::cos(twist)),scale(v,libm::sin(twist)));
        let predicted=add(parent.point,scale(parent.normal,gap));
        let residual=length(sub(child.point,predicted));
        let orthogonal_error=length(add(parent.normal,child.normal));
        let rotated_error=length(sub(child.tangent,tangent));
        if !residual.is_finite()||residual>tol||orthogonal_error>1.0e-4||rotated_error>1.0e-4{
            return Err("E_EXPORT: actual world reopened port poses fail the authorized seat separation or orientation".into());
        }
        report.push(json!({"component":name,"parent":row["parent"],"actualChildPointMetres":child.point,
            "actualParentPointMetres":parent.point,"actualMetricResidualMetres":residual,
            "actualOpposedNormalsResidual":orthogonal_error,"actualTangentTwistResidual":rotated_error,
            "supportsReadFromActualActiveWorldTriangles":true}));
    }
    Ok(json!({"schema":"asterion.independent-conventional-assembly-ports/1","attachments":report,
        "movingContactClaimed":false,"actualWorldMeshGrounding":true}))
}


// Use actual independent decoded world triangles and a separate two-tree
// certificate; a native constructor's expected placement is not evidence.
pub(super) fn observe_clearance(expected:&Value,decoded:&Value,requirements:&Value,components:&[Value],
    scene:&[SceneTriangle],domains:&[DecodedDomain],p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let path="/extras/asterionAxisAssembly/boundaryClearances";
    let declared=expected.pointer(path);
    if declared!=decoded["document"].pointer(path){
        return Err("E_EXPORT: actual conventional file lost the owned design boundary-clearance scope".into());
    }
    let wanted=&requirements["boundaryClearances"];
    let authority=declared.unwrap_or(wanted);
    if !wanted.is_null()&&wanted!=authority{
        return Err("E_BINDING: exact requested conventional boundary clearance authority".into());
    }
    if authority.is_null(){return Ok(Value::Null);}
    let requested=array(authority)?;
    if requested.is_empty(){return Ok(Value::Null);}
    let result=b.with_live_scope(|b|{
        b.reserve(bytes(components.len(),256)?.checked_add(bytes(requested.len(),4096)?)
            .ok_or("E_LIMIT: actual scope-indexed component clearance trees")?)?;
        let mut trees:Vec<Option<crate::native_geometry::Bvh>>=(0..components.len()).map(|_|None).collect();
        let mut remaining=p.pairs;let mut answers=Vec::new();let mut consumed=BTreeSet::new();
        for row in requested{
            b.charge(128,c)?;
            let names=[&row["firstComponent"],&row["secondComponent"]];
            let mut ids=[0usize;2];
            for (position,name) in names.iter().enumerate(){
                b.charge(u64::try_from(components.len())?.saturating_mul(32),c)?;
                let index=components.iter().position(|v|&v["id"]==*name)
                    .ok_or("E_EXPORT: required actual clearance component missing")?;
                ids[position]=index;
                if trees[index].is_none(){
                    let domain=domains.get(index).ok_or("E_EXPORT: required clearance part has no active world surface")?;
                    let vertices=scene.get(domain.first..domain.end).ok_or("E_EXPORT: actual clearance part triangle bank")?;
                    let tree=crate::native_geometry::Bvh::build(vertices.len(),8,|i|{
                        let source=vertices[i];
                        if source.2!=index||source.3!=i{return Err("E_EXPORT: complete actual clearance mesh incidence".into());}
                        Ok(source.0)
                    },b,c)?;
                    trees[index]=Some(tree);
                }
            }
            if ids[0]==ids[1]||!consumed.insert(super::edge(ids[0],ids[1])){
                return Err("E_SCOPE: independently observed clearance needs unique distinct world parts".into());
            }
            let mut proof=trees[ids[0]].as_ref().ok_or("E_EXPORT: first actual clearance boundary")?
                .prove_boundary_clearance(trees[ids[1]].as_ref().ok_or("E_EXPORT: second actual clearance boundary")?,
                    positive(&row["minimumDistanceMetres"])?,&mut remaining,b,c)?;
            proof["firstComponent"]=(*names[0]).clone();proof["secondComponent"]=(*names[1]).clone();
            answers.push(proof);
        }
        Ok(json!({"schema":"asterion.independently-reopened-metric-boundary-clearance/1","actualDecodedWorldTriangles":true,
            "checked":answers,"wholeShapeMotionClaimed":false}))
    })?;
    b.reserve(crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
    Ok(result)
}
