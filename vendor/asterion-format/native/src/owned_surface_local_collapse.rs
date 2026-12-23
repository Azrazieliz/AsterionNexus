//! E03 bounded simplification inside the actual signed semantic and atlas cut.
//! A link-condition collapse maps each old face onto a surviving triangle or
//! edge with a conservative two-sided displacement bound. Publication still
//! requires the independent reopened manifold, skin and intersection checks.
use super::{id,rows,vertex,Budget,Result};
use crate::owned_mechanics::interval::Range;
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

fn label(v:&Value)->Result<&str>{v.as_str().filter(|v|!v.is_empty()).ok_or_else(||"E_TYPE: actual simplification face role".into())}
fn count(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: actual simplification extent")?)?)}
fn finite(v:&Value)->Result<f64>{v.as_f64().filter(|v|v.is_finite()).ok_or_else(||"E_TYPE: finite simplification coordinate domain".into())}
fn vector(v:&Value)->Result<[f64;3]>{
    let row=v.as_array().filter(|x|x.len()==3).ok_or("E_TYPE: actual 3D simplification vector")?;
    Ok([finite(&row[0])?,finite(&row[1])?,finite(&row[2])?])
}
fn uv_point(v:&Value)->Result<[f64;2]>{
    let row=v.as_array().filter(|v|v.len()==2).ok_or("E_TYPE: exact native retained UV coordinate")?;
    Ok([finite(&row[0])?,finite(&row[1])?])
}
fn uv_orientation(uv:&[Value],before:[usize;3],after:[usize;3],b:&mut Budget,c:&AtomicBool)->Result<()>{
    let read=|ids:[usize;3]|->Result<[[f64;2];3]>{
        Ok([uv_point(&uv[ids[0]])?,uv_point(&uv[ids[1]])?,uv_point(&uv[ids[2]])?])
    };
    let from=crate::native_geometry::orientation_2d(read(before)?,b,c)?;
    let to=crate::native_geometry::orientation_2d(read(after)?,b,c)?;
    if from==std::cmp::Ordering::Equal||from!=to{return Err("E_UV: simplification changes oriented atlas coverage".into());}
    Ok(())
}
fn face(value:&Value,n:usize)->Result<[usize;3]>{
    let row=value.as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual simplification triangle")?;
    Ok([vertex(&row[0],n)?,vertex(&row[1],n)?,vertex(&row[2],n)?])
}
fn orientation_preserved(before:[[f64;3];3],after:[[f64;3];3])->bool{
    let normal=|p:[[f64;3];3]|{
        let a=std::array::from_fn::<_,3,_>(|k|Range::exact(p[1][k]).sub(Range::exact(p[0][k])));
        let z=std::array::from_fn::<_,3,_>(|k|Range::exact(p[2][k]).sub(Range::exact(p[0][k])));
        std::array::from_fn::<_,3,_>(|k|a[(k+1)%3].mul(z[(k+2)%3]).sub(a[(k+2)%3].mul(z[(k+1)%3])))
    };
    let a=normal(before);let z=normal(after);
    let dot=(0..3).fold(Range::exact(0.),|value,k|value.add(a[k].mul(z[k])));
    dot.defined&&dot.low>0.
}
fn origin_ids(v:&Value,b:&mut Budget,c:&AtomicBool)->Result<BTreeSet<u64>>{
    let mut ids=BTreeSet::new();
    for row in v.as_array().ok_or("E_TYPE: exact retained vertex ancestry")?{
        b.charge(4,c)?;b.reserve(64)?;
        let pair=row.as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual retained vertex ancestry weights")?;
        let amount=finite(&pair[1])?;
        if amount<0.{return Err("E_TYPE: nonnegative actual source vertex contribution".into());}
        if amount>0.{ids.insert(pair[0].as_u64().ok_or("E_TYPE: actual source vertex ID")?);}
    }
    if ids.is_empty(){return Err("E_INTEGRITY: source vertex ancestry is absent".into());}
    Ok(ids)
}
fn preserve_features(part:&Value,requirements:&Value,name:&str,removed_id:u64,removed:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let mut matching=rows(requirements,"components")?.iter().filter(|row|row["component"]==name);
    b.charge(u64::try_from(rows(requirements,"components")?.len())?,c)?;
    let rule=matching.next().ok_or("E_SCOPE: signed prior surface protection required")?;
    if matching.next().is_some(){return Err("E_INTEGRITY: ambiguous original surface protections".into());}
    let origins=origin_ids(&part["sourceVertexWeights"][removed],b,c)?;
    for v in rows(rule,"protectedVertices")?{
        b.charge(4,c)?;
        if origins.contains(&v.as_u64().ok_or("E_TYPE: exact original protected vertex ID")?){
            return Err("E_SCOPE: simplification removes an owned protected vertex or its supported ancestry".into());
        }
    }
    for feature in rows(rule,"featureEdges")?{
        for endpoint in rows(feature,"vertices")?{
            b.charge(4,c)?;
            if origins.contains(&endpoint.as_u64().ok_or("E_TYPE: exact protected source edge endpoint")?){
                return Err("E_SCOPE: simplification removes a vertex carrying a protected feature edge".into());
            }
        }
    }
    let retained=if part["surfaceFeatures"].is_null(){&[][..]}else{rows(part,"surfaceFeatures")?};
    for feature in retained{
        for endpoint in rows(feature,"vertices")?{
            b.charge(4,c)?;
            if endpoint.as_u64()==Some(removed_id){
                return Err("E_SCOPE: simplification would erase a retained topology feature".into());
            }
        }
    }
    Ok(())
}
fn lineage(value:&Value,out:&mut BTreeSet<u64>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    if let Some(rows)=value.as_array(){
        for row in rows{b.charge(1,c)?;b.reserve(64)?;out.insert(row.as_u64().ok_or("E_TYPE: exact native source-face lineage")?);}
    }else{
        b.charge(1,c)?;b.reserve(64)?;
        out.insert(value.as_u64().ok_or("E_TYPE: exact chart source-face lineage")?);
    }
    Ok(())
}
fn remove_rows(part:&mut Value,key:&str,count:usize,removed:usize,mandatory:bool)->Result<()>{
    if !mandatory&&part[key].is_null(){return Ok(());}
    let values=part[key].as_array_mut().ok_or("E_TYPE: actual aligned simplification data rows")?;
    if !mandatory&&values.is_empty(){return Ok(());}
    if values.len()!=count{return Err("E_INTEGRITY: actual simplified attribute incidence changed".into());}
    values.remove(removed);Ok(())
}
fn attempt(part:&mut Value,name:&str,command:&Value,selected:&BTreeSet<&str>,requirements:&Value,maximum:f64,normal_limit:f64,uv_limit:f64,b:&mut Budget,c:&AtomicBool)->Result<(Value,[f64;3])>{
    let kept_id=command["keepTopologyVertex"].as_u64().ok_or("E_TYPE: exact retained native topology identity")?;
    let removed_id=command["removeTopologyVertex"].as_u64().filter(|v|*v!=kept_id).ok_or("E_TYPE: distinct removed native topology identity")?;
    let vertices=rows(part,"vertices")?;let n=vertices.len();
    let topo=rows(part,"topologyVertices")?;let uv=rows(part,"uvVertices")?;
    if topo.len()!=n||uv.len()!=n{return Err("E_INTEGRITY: complete geometry and atlas native identities".into());}
    let resolve=|id:u64,b:&mut Budget|->Result<usize>{
        b.charge(u64::try_from(n)?,c)?;
        let mut matches=topo.iter().enumerate().filter(|(_,key)|key.as_u64()==Some(id));
        let (first,_)=matches.next().ok_or("E_SCOPE: exact source topology vertex not retained")?;
        if matches.next().is_some(){return Err("E_SCOPE: topology split across a normal or UV seam cannot be collapsed".into());}
        Ok(first)
    };
    let keep=resolve(kept_id,b)?;let remove=resolve(removed_id,b)?;
    if uv[keep]==uv[remove]||uv.iter().enumerate().any(|(i,value)|i!=remove&&*value==uv[remove]){
        return Err("E_SCOPE: collapsed endpoint crosses an authored atlas identity".into());
    }
    b.charge(u64::try_from(n)?,c)?;
    preserve_features(part,requirements,name,removed_id,remove,b,c)?;
    let position=vector(&vertices[keep])?;let prior=vector(&vertices[remove])?;
    let deviation=crate::native_geometry::distance_upper_add(0.,prior,position)?;
    if deviation==0.||deviation>maximum{return Err("E_SCOPE: bounded actual simplification displacement".into());}
    if part["morphTargets"].as_array().is_some_and(|v|!v.is_empty())||
       part["morph_targets"].as_array().is_some_and(|v|!v.is_empty()){
        return Err("E_CAPABILITY: geometric collapse must preserve independent morph fields".into());
    }
    for key in ["joint_indices","weights","tangents"]{
        if !part[key].is_null()&&!part[key].as_array().is_some_and(Vec::is_empty)&&part[key][keep]!=part[key][remove]{
            return Err("E_SCOPE: collapse requires exact endpoint agreement of skin and tangent authority".into());
        }
    }
    let mut uv_sets=vec![rows(part,"uv")?];
    for key in ["texcoords","uvSets","colors"]{
        if let Some(sets)=part[key].as_object(){
            for field in sets.values(){b.charge(8,c)?;
                if key=="colors"{
                    if field[keep]!=field[remove]{return Err("E_SCOPE: collapse changes actual retained vertex color authority".into());}
                }else{b.reserve(64)?;uv_sets.push(field.as_array().filter(|rows|rows.len()==n).ok_or("E_INTEGRITY: complete native UV set for simplification")?);}
            }
        }else if !part[key].is_null(){return Err("E_TYPE: named native simplification attribute set".into());}
    }
    let mut uv_error=0f64;
    for set in &uv_sets{
        let [a,z]=uv_point(&set[keep])?;let [f,g]=uv_point(&set[remove])?;
        uv_error=uv_error.max(crate::native_geometry::distance_upper_add(0.,[a,z,0.],[f,g,0.])?);
    }
    if uv_error>uv_limit{return Err("E_SCOPE: actual interpolation UV change exceeds authorized bound".into());}
    let normal_error=crate::native_geometry::distance_upper_add(0.,vector(&part["normals"][keep])?,vector(&part["normals"][remove])?)?;
    if normal_error>normal_limit{return Err("E_SCOPE: actual normal field change exceeds the authorized bound".into());}
    let triangles=rows(part,"triangles")?;let face_labels=rows(part,"faceLabels")?;
    let sources=rows(part,"sourceFaces")?;let face_count=triangles.len();
    if face_labels.len()!=face_count||sources.len()!=face_count||rows(part,"topologyFaces")?.len()!=face_count{
        return Err("E_INTEGRITY: complete original simplification face incidence".into());}
    let materials=if part["faceMaterials"].is_null(){None}else{
        Some(part["faceMaterials"].as_array().filter(|v|v.len()==face_count).ok_or("E_INTEGRITY: complete per-face simplification materials")?)
    };
    let mut keep_neighbors=BTreeSet::new();let mut remove_neighbors=BTreeSet::new();let mut removed_ring=BTreeMap::<usize,BTreeSet<usize>>::new();
    let mut incident=BTreeSet::new();let mut erased=BTreeSet::new();let mut opposites=BTreeSet::new();
    let mut role=None;let mut material=None;
    for (i,row) in triangles.iter().enumerate(){
        b.charge(32,c)?;
        let tri=face(row,n)?;let left=tri.contains(&keep);let right=tri.contains(&remove);
        if left{keep_neighbors.extend(tri.into_iter().filter(|v|*v!=keep));}
        if right{
            b.reserve(256)?;
            let mut other=tri.into_iter().filter(|v|*v!=remove);
            let u=other.next().ok_or("E_TOPOLOGY: actual first incident ring neighbor")?;
            let v=other.next().ok_or("E_TOPOLOGY: actual second incident ring neighbor")?;
            if u==v||other.next().is_some()||!removed_ring.entry(u).or_default().insert(v)||!removed_ring.entry(v).or_default().insert(u){
                return Err("E_TOPOLOGY: repeated or invalid source link edge".into());
            }
            remove_neighbors.extend([u,v]);
        }
        if !left&&!right{continue;}
        b.reserve(256)?;incident.insert(i);
        let current=label(&face_labels[i])?;
        if !selected.contains(current)||role.is_some_and(|v|v!=current){return Err("E_SCOPE: the removed/retained vertex rings are not entirely enclosed by one selected semantic patch".into());}
        role=Some(current);
        if let Some(materials)=materials{
            let value=materials[i].as_u64().ok_or("E_TYPE: exact face material")?;
            if material.is_some_and(|v|v!=value){return Err("E_SCOPE: simplification crosses actual material authority".into());}
            material=Some(value);
        }
        if left&&right{
            erased.insert(i);
            let opposite=tri.into_iter().find(|&v|v!=keep&&v!=remove).ok_or("E_TOPOLOGY: actual collapse edge triangle")?;
            opposites.insert(opposite);
        }
    }
    let common=keep_neighbors.intersection(&remove_neighbors).copied().collect::<BTreeSet<_>>();
    if erased.len()!=2||opposites.len()!=2||common!=opposites||removed_ring.values().any(|edges|edges.len()!=2){
        return Err("E_TOPOLOGY: local collapse fails the actual manifold link condition".into());
    }
    let seed=*removed_ring.keys().next().ok_or("E_TOPOLOGY: actual removed vertex link is empty")?;
    let mut visited=BTreeSet::new();let mut queue=vec![seed];
    while let Some(vertex)=queue.pop(){
        b.charge(8,c)?;
        if !visited.insert(vertex){continue;}
        for &peer in removed_ring.get(&vertex).ok_or("E_INVARIANT: actual connected vertex link incidence")?{
            if !visited.contains(&peer){queue.push(peer);}
        }
    }
    if visited.len()!=removed_ring.len(){return Err("E_TOPOLOGY: removed vertex link is not a single cycle".into());}
    let role=role.ok_or("E_SCOPE: no actual native semantic patch")?.to_owned();
    let chart_rows=rows(part,"uvCharts")?;
    let mut selected_chart=None;let mut expected_first=0usize;
    for (index,chart) in chart_rows.iter().enumerate(){
        b.charge(8,c)?;
        let first=count(&chart["firstFace"])?;let n=count(&chart["faceCount"])?;
        let end=first.checked_add(n).filter(|v|*v<=face_count&&n>0&&first==expected_first).ok_or("E_INTEGRITY: exact native chart coverage")?;
        if rows(chart,"sourceFaces")?.len()!=n{return Err("E_INTEGRITY: exact native chart source face coverage".into());}
        if incident.range(first..end).next().is_some(){
            if selected_chart.replace(index).is_some(){return Err("E_SCOPE: native collapse crosses a chart boundary".into());}
        }
        expected_first=end;
    }
    if expected_first!=face_count||selected_chart.is_none(){return Err("E_SCOPE: complete selected atlas partition".into());}
    let selected_chart=selected_chart.ok_or("E_SCOPE: actual selected atlas")?;
    let atlas=&chart_rows[selected_chart];let atlas_first=count(&atlas["firstFace"])?;
    let atlas_sources=rows(atlas,"sourceFaces")?;
    let mut erased_lineage=BTreeSet::new();let mut erased_atlas=BTreeSet::new();
    for &i in &erased{
        lineage(&sources[i],&mut erased_lineage,b,c)?;
        lineage(atlas_sources.get(i.checked_sub(atlas_first).ok_or("E_INVARIANT: local original atlas slot")?)
            .ok_or("E_INVARIANT: complete erased atlas source lineage")?,&mut erased_atlas,b,c)?;
    }
    b.reserve(u64::try_from(face_count)?.checked_mul(384).ok_or("E_LIMIT: rebuilt local face index and atlas tables")?)?;
    let mut new_triangles=Vec::new();let mut new_topo=Vec::new();let mut new_roles=Vec::new();let mut new_sources=Vec::new();
    let mut new_materials=Vec::new();let mut new_charts=Vec::new();let mut retained=Vec::new();let mut edited=Vec::new();
    let mut surviving_erased_edges=BTreeSet::new();
    for (ci,chart) in chart_rows.iter().enumerate(){
        let first=count(&chart["firstFace"])?;let chart_count=count(&chart["faceCount"])?;
        let begin=new_triangles.len();let mut chart_sources=Vec::new();
        for index in first..first+chart_count{
            b.charge(64,c)?;
            if erased.contains(&index){continue;}
            let tri=face(&triangles[index],n)?;
            let changed=tri.contains(&remove);let mapped=tri.map(|v|if v==remove{keep}else{v});
            if mapped.contains(&keep){for &other in &opposites{if mapped.contains(&other){surviving_erased_edges.insert(other);}}}
            if changed{
                for set in &uv_sets{uv_orientation(set,tri,mapped,b,c)?;}
                let [a,d,e]=tri;let [f,g,h]=mapped;
                if !orientation_preserved([vector(&vertices[a])?,vector(&vertices[d])?,vector(&vertices[e])?],
                    [vector(&vertices[f])?,vector(&vertices[g])?,vector(&vertices[h])?]){
                    return Err("E_GEOMETRY: simplified patch degenerates or reverses its actual source normal".into());
                }
            }
            let next=new_triangles.len();
            if changed{edited.push([index,next]);}else{retained.push([index,next]);}
            new_topo.push(mapped.map(|v|topo[v].clone()));
            new_triangles.push(mapped.map(|v|v-usize::from(v>remove)));
            new_roles.push(face_labels[index].clone());
            if let Some(values)=materials{new_materials.push(values[index].clone());}
            if changed{
                let mut related=erased_lineage.clone();lineage(&sources[index],&mut related,b,c)?;
                let mut chart_related=erased_atlas.clone();
                lineage(&chart["sourceFaces"][index-first],&mut chart_related,b,c)?;
                new_sources.push(json!(related));chart_sources.push(json!(chart_related));
            }else{
                new_sources.push(sources[index].clone());chart_sources.push(chart["sourceFaces"][index-first].clone());
            }
        }
        let count=new_triangles.len()-begin;
        if count==0||ci==selected_chart&&edited.is_empty(){return Err("E_SCOPE: simplification cannot erase the selected chart or its retained ancestry".into());}
        let mut resized=chart.clone();resized["firstFace"]=json!(begin);resized["faceCount"]=json!(count);resized["sourceFaces"]=json!(chart_sources);
        new_charts.push(resized);
    }
    if surviving_erased_edges!=opposites{
        return Err("E_GEOMETRY: simplified-away faces do not land on surviving native edges".into());
    }
    let original_ancestry=part["sourceVertexWeights"][remove].clone();
    let total_vertices=vertices.len();drop(uv_sets);
    for key in ["vertices","normals","uv","topologyVertices","uvVertices","sourceVertexWeights"]{remove_rows(part,key,total_vertices,remove,true)?;}
    for key in ["weights","joint_indices","tangents"]{remove_rows(part,key,total_vertices,remove,false)?;}
    for key in ["texcoords","uvSets","colors"]{
        if let Some(sets)=part[key].as_object_mut(){
            for rows in sets.values_mut(){
                rows.as_array_mut().filter(|v|v.len()==total_vertices).ok_or("E_INTEGRITY: complete named vertex attribute extent")?.remove(remove);
            }
        }
    }
    part["triangles"]=json!(new_triangles);part["topologyFaces"]=json!(new_topo);part["faceLabels"]=json!(new_roles);
    part["sourceFaces"]=json!(new_sources);part["uvCharts"]=json!(new_charts);
    if !part["faceMaterials"].is_null(){part["faceMaterials"]=json!(new_materials);}
    Ok((json!({"component":name,"operation":"bounded-scoped-link-condition-collapse","retainedTopologyVertex":kept_id,
        "removedTopologyVertex":removed_id,"removedVertexSourceWeights":original_ancestry,"removedFaceSlots":erased,
        "retainedFaceSlotsBeforeAfter":retained,"changedFaceSlotsBeforeAfter":edited,"erasedFaceProvenance":erased_lineage,
        "sourceToOutputDisplacementBoundMetres":deviation,"normalFieldDifferenceUpper":normal_error,"uvFieldDifferenceUpper":uv_error,"semanticRole":role,
        "boundaryAndUnselectedGeometry":"preserved","skinPoseErrorBound":"not-inferred"}),[deviation,normal_error,uv_error]))
}
pub(super) fn simplify(source:&Value,scope:&Value,requirements:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let maximum=finite(&scope["maximumSurfaceDeviationMetres"])?;
    let normal_limit=finite(&scope["maximumNormalFieldDifference"])?;
    let uv_limit=finite(&scope["maximumUVFieldDifference"])?;
    if maximum<=0.||uv_limit<=0.||!(0. ..=2.).contains(&normal_limit){return Err("E_TYPE: actual signed scoped simplification limits".into());}
    let mut selected=BTreeMap::new();
    for row in rows(scope,"regions")?{
        b.charge(1,c)?;
        let scoped=rows(row,"faceLabels")?;
        let labels=scoped.iter().map(label).collect::<Result<BTreeSet<_>>>()?;
        if labels.is_empty()||labels.len()!=scoped.len()||selected.insert(id(row,"component")?,labels).is_some(){
            return Err("E_SCOPE: exact unique semantic simplification regions".into());}
    }
    let commands=rows(scope,"edgeCollapses")?;
    if commands.is_empty()||selected.is_empty(){return Err("E_SCOPE: actual scoped topology simplification operation required".into());}
    let parts=rows(source,"components")?;let mut result=source.clone();let mut totals=[0.;3];let mut receipts=Vec::new();let mut used=BTreeSet::new();
    for command in commands{
        let name=id(command,"component")?;let labels=selected.get(name).ok_or("E_SCOPE: unauthorized native simplification component")?;
        b.charge(u64::try_from(parts.len())?,c)?;
        let mut matching=parts.iter().enumerate().filter(|(_,part)|part["id"]==name);
        let (i,_)=matching.next().ok_or("E_SCOPE: requested native simplification component not present")?;
        if matching.next().is_some(){return Err("E_INTEGRITY: ambiguous native simplification component".into());}
        let (receipt,errors)=attempt(&mut result["components"][i],name,command,labels,requirements,maximum,normal_limit,uv_limit,b,c)?;
        for (index,limit) in [maximum,normal_limit,uv_limit].into_iter().enumerate(){
            totals[index]=crate::native_geometry::distance_upper_add(totals[index],[errors[index],0.,0.],[0.;3])?;
            if totals[index]>limit{return Err("E_SCOPE: cumulative authorized geometric, normal or UV deviation exhausted".into());}
        }
        used.insert((name,label(&receipt["semanticRole"])?.to_owned()));receipts.push(receipt);
    }
    for (component,labels) in selected{
        for label in labels{
            b.charge(u64::try_from(used.len())?,c)?;
            if !used.iter().any(|(i,j)|*i==component&&j.as_str()==label){
                return Err("E_SCOPE: a declared semantic edit region was not actually simplified".into());
            }
        }
    }
    let metadata=rows(&result,"components")?.iter().map(|component|json!({"id":component["id"],
        "topologyVertices":component["topologyVertices"],"uvVertices":component["uvVertices"],
        "sourceVertexWeights":component["sourceVertexWeights"],"sourceFaces":component["sourceFaces"],"charts":component["uvCharts"]})).collect::<Vec<_>>();
    result["extras"]["asterionSurfaceCorrespondence"]=json!({"schema":"asterion.editable-surface-correspondence/1","components":metadata});
    Ok(json!({"asset":result,"changedVertices":commands.len(),"topologyChanges":receipts,"insertedVertices":0,
        "maximumCumulativeSurfaceDisplacementMetres":totals[0],"maximumCumulativeNormalFieldDifference":totals[1],
        "maximumCumulativeUVFieldDifference":totals[2],"untargetedState":"same-native-materials-and-geometry-in-retained-face-and-topology-identities",
        "authority":"pinned-prior-native-surface"}))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn native_nonplanar_link_collapse_preserves_unedited_face_and_checks_deviation(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let vertices=(0..16).map(|i|[f64::from(i%4)*0.1,f64::from(i/4)*0.1,if i==6{0.01}else{0.}]).collect::<Vec<_>>();
        let mut triangles=Vec::new();
        for y in 0..3{for x in 0..3{let i=y*4+x;triangles.extend([[i,i+1,i+5],[i,i+5,i+4]]);}}
        let mut face_labels=vec!["selected";triangles.len()];*face_labels.last_mut().unwrap()="protected";
        let face_count=triangles.len();
        let asset=json!({"components":[{
            "id":"surface","vertices":vertices,"normals":vec![[0.,0.,1.];16],
            "uv":(0..16).map(|i|[f64::from(i%4)/4.,f64::from(i/4)/4.]).collect::<Vec<_>>(),
            "weights":[],"joint_indices":[],"triangles":triangles,"faceLabels":face_labels,"faceMaterials":vec![1;face_count],
            "topologyVertices":(100..116).collect::<Vec<_>>(),
            "topologyFaces":triangles.iter().map(|t|t.map(|i|100+i)).collect::<Vec<_>>(),
            "uvVertices":(0..16).collect::<Vec<_>>(),"sourceVertexWeights":(0..16).map(|i|[[i,1]]).collect::<Vec<_>>(),
            "sourceFaces":(0..face_count).map(|i|[i]).collect::<Vec<_>>(),
            "uvCharts":[{"firstFace":0,"faceCount":face_count,"sourceFaces":(0..face_count).collect::<Vec<_>>()}]
        }],"extras":{}});
        let mut scope=json!({"schema":"asterion.surface-correction/1","mode":"simplify-patch","maximumSurfaceDeviationMetres":0.14,
            "maximumNormalFieldDifference":0.,"maximumUVFieldDifference":0.3,
            "regions":[{"component":"surface","faceLabels":["selected"]}],
            "edgeCollapses":[{"component":"surface","keepTopologyVertex":105,"removeTopologyVertex":106}]});
        let rule=json!({"components":[{"component":"surface","protectedVertices":[],"featureEdges":[]}]});
        let result=simplify(&asset,&scope,&rule,&mut b,&c).unwrap();
        let part=&result["asset"]["components"][0];
        assert_eq!(rows(part,"vertices").unwrap().len(),15);
        assert_eq!(rows(part,"triangles").unwrap().len(),face_count-2);
        assert_eq!(rows(part,"topologyFaces").unwrap().last(),rows(&asset["components"][0],"topologyFaces").unwrap().last());
        assert_eq!(rows(part,"faceLabels").unwrap().last().unwrap().as_str(),Some("protected"));
        assert!(result["topologyChanges"][0]["sourceToOutputDisplacementBoundMetres"].as_f64().unwrap()<=0.14);
        scope["maximumSurfaceDeviationMetres"]=json!(0.05);
        assert!(simplify(&asset,&scope,&rule,&mut b,&c).is_err());
        let protected=json!({"components":[{"component":"surface","protectedVertices":[6],"featureEdges":[]}]});
        scope["maximumSurfaceDeviationMetres"]=json!(0.14);
        assert!(simplify(&asset,&scope,&protected,&mut b,&c).is_err());
        let mut bow_tie=asset;
        let part=&mut bow_tie["components"][0];
        for (i,p) in [[0.21,0.11,0.22],[0.22,0.21,0.24],[0.12,0.12,0.26]].into_iter().enumerate(){
            let key=16+i;
            for (name,row) in [("vertices",json!(p)),("normals",json!([0.,0.,1.])),("uv",json!([p[0],p[1]])),
                ("topologyVertices",json!(100+key)),("uvVertices",json!(key)),("sourceVertexWeights",json!([[key,1]]))]{
                part[name].as_array_mut().unwrap().push(row);
            }
        }
        for (i,row) in [[6,16,17],[6,17,18],[6,18,16]].into_iter().enumerate(){
            for (name,value) in [("triangles",json!(row)),("topologyFaces",json!(row.map(|i|100+i))),
                ("sourceFaces",json!([face_count+i])),("faceLabels",json!("selected")),("faceMaterials",json!(1))]{
                part[name].as_array_mut().unwrap().push(value);
            }
        }
        let error=simplify(&bow_tie,&scope,&rule,&mut b,&c).unwrap_err();
        assert!(error.to_string().contains("not a single cycle"));
    }
}
