//! E03 same-component exact weld of two explicitly paired coincident closed
//! boundary rings. No vertex moves, UV merge, material change, or Boolean cut.
use super::{id,rows,topology_edit,vertex};
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
type Edge=[u64;2];
type Triangle=[u64;3];
pub(super) type Incidence=BTreeMap<Edge,Vec<(usize,bool)>>;
fn identity(v:&Value)->Result<u64>{v.as_u64().ok_or_else(||"E_TYPE: actual stable topology identity".into())}
fn edge(a:u64,z:u64)->Edge{[a.min(z),a.max(z)]}
fn nonempty(v:&Value)->bool{!v.is_null()&&v.as_array().is_none_or(|v|!v.is_empty())}
pub(super) fn incidence(faces:&[Triangle],b:&mut Budget,c:&AtomicBool)->Result<Incidence>{
    let mut result=Incidence::new();let mut unique=BTreeSet::new();
    for (index,face) in faces.iter().enumerate(){
        b.charge(96,c)?;
        let mut canonical=*face;canonical.sort_unstable();
        if canonical[0]==canonical[1]||canonical[1]==canonical[2]||!unique.insert(canonical){
            return Err("E_TOPOLOGY: coincident boundary weld would degenerate or duplicate a native face".into());
        }
        for i in 0..3{
            let a=face[i];let z=face[(i+1)%3];let forward=a<z;
            let evidence=result.entry(edge(a,z)).or_default();
            if evidence.len()>1||evidence.first().is_some_and(|(_,d)|*d==forward){
                return Err("E_TOPOLOGY: an actual welded edge needs opposite winding and no more than two incidences".into());
            }
            evidence.push((index,forward));
        }
    }
    Ok(result)
}
pub(super) fn topology_numbers(edges:&Incidence,faces:usize,b:&mut Budget,c:&AtomicBool)->Result<([usize;3],i128)>{
    fn connect(graph:&mut BTreeMap<u64,Vec<u64>>,[a,z]:Edge){
        graph.entry(a).or_default().push(z);graph.entry(z).or_default().push(a);
    }
    fn count_components(graph:&BTreeMap<u64,Vec<u64>>,b:&mut Budget,c:&AtomicBool)->Result<usize>{
        let mut visited=BTreeSet::new();let mut count=0usize;
        for &root in graph.keys(){
            b.charge(4,c)?;
            if !visited.insert(root){continue;}
            count+=1;let mut pending=vec![root];
            while let Some(node)=pending.pop(){
                b.charge(16,c)?;
                for &neighbor in &graph[&node]{if visited.insert(neighbor){pending.push(neighbor);}}
            }
        }
        Ok(count)
    }
    let(mut surface,mut boundary)=(BTreeMap::new(),BTreeMap::new());
    for (edge,inc) in edges{
        b.charge(24,c)?;connect(&mut surface,*edge);
        if inc.len()==1{connect(&mut boundary,*edge);}
    }
    if boundary.values().any(|e|e.len()!=2){return Err("E_TOPOLOGY: actual boundary graph does not consist of complete closed loops".into());}
    let components=count_components(&surface,b,c)?;
    let loops=count_components(&boundary,b,c)?;
    let chi=surface.len()as i128-edges.len()as i128+faces as i128;
    let double_genus=components as i128*2-loops as i128-chi;
    if double_genus<0||double_genus%2!=0{return Err("E_TOPOLOGY: actual orientable Euler topology does not identify a genus".into());}
    Ok(([components,loops,usize::try_from(double_genus/2)?],chi))
}
fn authored_map(part:&Value,v:usize,joints:usize,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<u64,f64>>{
    let weights=part["weights"][v].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: actual retained weld skin weights")?;
    let ids=part["joint_indices"][v].as_array().filter(|v|v.len()==weights.len()).ok_or("E_EVIDENCE: actual retained weld joint palette")?;
    let mut actual=BTreeMap::new();let mut sum=0.;
    for (i,w) in ids.iter().zip(weights){
        b.charge(16,c)?;b.reserve(64)?;
        let joint=identity(i)?;let w=w.as_f64().filter(|v|v.is_finite()&&(0. ..=1.).contains(v)).ok_or("E_TYPE: actual finite skin weight")?;
        if usize::try_from(joint)?>=joints||w>0.&&actual.insert(joint,w).is_some(){
            return Err("E_EVIDENCE: incompatible actual weld palette".into());
        }
        sum+=w;
    }
    if (sum-1.).abs()>1e-8{return Err("E_EVIDENCE: exact retained edge skin partition".into());}
    Ok(actual)
}
fn position(v:&Value)->Result<[f64;3]>{
    let p=v.as_array().filter(|v|v.len()==3).ok_or("E_TYPE: complete actual weld position")?;
    let xyz=[p[0].as_f64(),p[1].as_f64(),p[2].as_f64()];
    if xyz.iter().any(|v|v.is_none_or(|x|!x.is_finite()||x.abs()>f32::MAX as f64)){
        return Err("E_GEOMETRY: retained weld position must be finite and conventionally representable".into());
    }
    Ok(xyz.map(|v|v.unwrap_or_default()))
}
fn prove_links(faces:&[Triangle],welded:&BTreeSet<u64>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let mut links=BTreeMap::<u64,BTreeMap<u64,Vec<u64>>>::new();
    for tri in faces{
        for i in 0..3{
            b.charge(16,c)?;let focus=tri[i];
            if !welded.contains(&focus){continue;}
            let [a,z]=[tri[(i+1)%3],tri[(i+2)%3]];
            let cone=links.entry(focus).or_default();
            cone.entry(a).or_default().push(z);cone.entry(z).or_default().push(a);
        }
    }
    for &v in welded{
        let neighbors=links.get(&v).ok_or("E_TOPOLOGY: welded vertex has no actual incident faces")?;
        let root=*neighbors.keys().next().ok_or("E_TOPOLOGY: welded vertex link is empty")?;
        if neighbors.len()<3||neighbors.values().any(|n|n.len()!=2||n[0]==n[1]){
            return Err("E_TOPOLOGY: independently observed welded vertex link is not a closed simple cycle".into());
        }
        let mut stack=vec![root];let mut visited=BTreeSet::new();
        while let Some(at)=stack.pop(){
            b.charge(32,c)?;
            if visited.insert(at){stack.extend(&neighbors[&at]);}
        }
        if visited.len()!=neighbors.len(){return Err("E_TOPOLOGY: disconnected welded vertex fans form a nonmanifold touch".into());}
    }
    Ok(())
}
pub(super) fn apply(source:&Value,scope:&Value,requirements:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(1,c)?;
    let regions=rows(scope,"regions")?;
    if regions.len()!=1{return Err("E_SCOPE: exact boundary welding selects one native component and every touched role".into());}
    let weld=&scope["boundaryWeld"];let name=id(weld,"component")?;
    if regions[0]["component"]!=name{return Err("E_SCOPE: actual boundary component not authorized".into());}
    let max=usize::try_from(identity(&scope["maximumWeldedVertices"])?)?;
    let first=rows(weld,"firstTopologyLoop")?;let second=rows(weld,"secondTopologyLoop")?;
    if first.len()<3||first.len()!=second.len()||first.len()>max{
        return Err("E_SCOPE: equally sized complete topology boundary rings within owned extent".into());
    }
    let mut selected=BTreeSet::new();
    for row in rows(&regions[0],"faceLabels")?{
        b.charge(8,c)?;
        let label=row.as_str().filter(|v|!v.is_empty()).ok_or("E_SCOPE: exact touched face role")?;
        if !selected.insert(label){return Err("E_SCOPE: duplicated authorized weld face role".into());}
    }
    if selected.is_empty(){return Err("E_SCOPE: every actual face role at the weld must be authorized".into());}
    let mut first_ids=Vec::new();let mut second_ids=Vec::new();let mut retained=BTreeSet::new();let mut remap=BTreeMap::<u64,u64>::new();
    for (a,z) in first.iter().zip(second){
        b.charge(48,c)?;b.reserve(256)?;
        let a=identity(a)?;let z=identity(z)?;
        if !retained.insert(a)||remap.insert(z,a).is_some(){
            return Err("E_TOPOLOGY: rings cannot repeat a topology vertex".into());
        }
        first_ids.push(a);second_ids.push(z);
    }
    if remap.keys().any(|k|retained.contains(k)){return Err("E_SCOPE: a weld joins two distinct topology boundaries, not one repeated ring".into());}
    let mut selected_part=None;
    for (index,part) in rows(source,"components")?.iter().enumerate(){
        b.charge(4,c)?;
        if part["id"]==name&&selected_part.replace((index,part)).is_some(){return Err("E_INTEGRITY: repeated native component ID".into());}
    }
    let (index,part)=selected_part.ok_or("E_SCOPE: actual boundary component is absent")?;
    for (value,keys) in [(source,&["timeline","animations","motion","poseChannels","semanticBindings"][..]),
        (part,&["morphTargets","morph_targets","morphWeights","morph_weights","poses","poseChannels","poseSamples",
            "finalWorldDeformation","mechanicalTrajectory","vertexDeltas","semanticBindings"][..])]{
        for key in keys{
            if nonempty(&value[*key]){return Err("E_CAPABILITY: exact weld does not remap attached dynamic/semantic locator fields".into());}
        }
    }
    let is_selected=|u|retained.contains(&u)||remap.contains_key(&u);
    if let Some(features)=part.get("surfaceFeatures"){
        for known in features.as_array().ok_or("E_INTEGRITY: exact native feature edges")?{
            b.charge(16,c)?;let e=rows(known,"vertices")?;
            if e.len()!=2||is_selected(identity(&e[0])?)||is_selected(identity(&e[1])?){
                return Err("E_SCOPE: an actual protected feature touches the signed boundary weld".into());
            }
        }
    }
    let positions=rows(part,"vertices")?;let topology=rows(part,"topologyVertices")?;let uv_ids=rows(part,"uvVertices")?;
    let vertex_count=positions.len();let source_faces=rows(part,"triangles")?;
    let exact_faces=rows(part,"topologyFaces")?;let labels=rows(part,"faceLabels")?;
    if topology.len()!=vertex_count||uv_ids.len()!=vertex_count||exact_faces.len()!=source_faces.len()||labels.len()!=source_faces.len()
        ||rows(part,"sourceVertexWeights")?.len()!=vertex_count||rows(part,"sourceFaces")?.len()!=source_faces.len(){
        return Err("E_INTEGRITY: exact retained topology, UV, and original provenance incidence".into());
    }
    let workspace=u64::try_from(vertex_count)?.checked_mul(96).and_then(|n|n.checked_add(u64::try_from(source_faces.len()).ok()?.checked_mul(2048)?))
        .ok_or("E_LIMIT: actual boundary weld incidence graphs")?;
    b.reserve(workspace)?;
    let mut ids=Vec::new();
    let mut points=BTreeMap::<u64,[f64;3]>::new();
    let mut weights=BTreeMap::<u64,BTreeMap<u64,f64>>::new();
    let skinned=nonempty(&part["weights"])||nonempty(&part["joint_indices"]);
    if skinned&&(rows(part,"weights")?.len()!=vertex_count||rows(part,"joint_indices")?.len()!=vertex_count){
        return Err("E_EVIDENCE: complete original skin known before welding".into());
    }
    let joint_count=source["joints"].as_array().map_or(0,Vec::len);
    for (i,row) in topology.iter().enumerate(){
        b.charge(32,c)?;
        let u=identity(row)?;let _=identity(&uv_ids[i])?;
        ids.push(u);
        if !is_selected(u){continue;}
        let p=position(&positions[i])?;
        if points.get(&u).is_some_and(|z|*z!=p){return Err("E_INTEGRITY: a retained topology alias changed actual position".into());}
        points.insert(u,p);
        if skinned{
            let w=authored_map(part,i,joint_count,b,c)?;
            if weights.get(&u).is_some_and(|z|*z!=w){return Err("E_INTEGRITY: skin changed across an actual retained topology alias".into());}
            weights.insert(u,w);
        }
    }
    for (&z,&a) in &remap{
        b.charge(32,c)?;
        if points.get(&a).is_none()||points.get(&a)!=points.get(&z)||skinned&&weights.get(&a)!=weights.get(&z){
            return Err("E_SCOPE: paired boundary vertices must coincide exactly with the same retained skin field".into());
        }
    }
    let mut original=Vec::new();let mut updated=Vec::new();let mut touched=Vec::new();
    let mut originals_as_render=Vec::new();let mut actual_roles=BTreeSet::new();
    let replacement=|v:u64|remap.get(&v).copied().unwrap_or(v);
    for (fi,face) in source_faces.iter().enumerate(){
        b.charge(48,c)?;
        let row=face.as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual retained triangular surface")?;
        let render=[vertex(&row[0],vertex_count)?,vertex(&row[1],vertex_count)?,vertex(&row[2],vertex_count)?];
        let tri=render.map(|i|ids[i]);
        if exact_faces[fi]!=json!(tri){return Err("E_INTEGRITY: derived source topology does not match actual retained triangles".into());}
        if tri.iter().any(|&v|is_selected(v)){
            let role=labels[fi].as_str().ok_or("E_TYPE: actual face role at weld")?;
            if !selected.contains(role){return Err("E_SCOPE: exact weld requires authority over every touched incident face".into());}
            actual_roles.insert(role);
        }
        let next=tri.map(replacement);
        if next!=tri{touched.push(fi);}
        original.push(tri);updated.push(next);originals_as_render.push(render);
    }
    if actual_roles!=selected{return Err("E_SCOPE: every specified boundary weld face role must actually be touched".into());}
    let before=incidence(&original,b,c)?;
    let after=incidence(&updated,b,c)?;
    let mut expected=BTreeMap::<Edge,BTreeSet<Edge>>::new();
    let mut seam_before=BTreeSet::new();
    let mut joined=Vec::new();
    for i in 0..first_ids.len(){
        b.charge(96,c)?;
        let next=(i+1)%first_ids.len();
        let a=edge(first_ids[i],first_ids[next]);let z=edge(second_ids[i],second_ids[next]);
        let left=before.get(&a).filter(|v|v.len()==1).ok_or("E_TOPOLOGY: first selection is not an open native boundary edge")?;
        let right=before.get(&z).filter(|v|v.len()==1).ok_or("E_TOPOLOGY: second selection is not an open native boundary edge")?;
        for (old,edge_) in [(left,a),(right,z)]{
            let render=originals_as_render[old[0].0];
            let endpoints=render.into_iter().filter(|&j|edge_.contains(&ids[j])).collect::<Vec<_>>();
            if endpoints.len()!=2{return Err("E_INVARIANT: actual selected boundary endpoints".into());}
            topology_edit::protect_feature_edge(part,name,endpoints[0],endpoints[1],requirements,b,c)?;
        }
        let seam=after.get(&a).filter(|v|v.len()==2&&v[0].1!=v[1].1).ok_or("E_TOPOLOGY: welded seam needs coherent opposite-winding incidences")?;
        let observed=seam.iter().map(|(i,_)|*i).collect::<BTreeSet<_>>();
        let desired=BTreeSet::from([left[0].0,right[0].0]);
        if observed!=desired{return Err("E_INVARIANT: welded incidence differs from the intended two original sides".into());}
        expected.insert(a,BTreeSet::from([a,z]));
        seam_before.extend([a,z]);
        joined.push(json!({"retainedEdge":a,"retiredEdge":z,"incidentOriginalFaces":observed}));
    }
    let mut contributors=BTreeMap::<Edge,BTreeSet<Edge>>::new();
    for (prior,inc) in &before{
        b.charge(32,c)?;
        if inc.len()==1&&prior.iter().any(|&v|is_selected(v))&&!seam_before.contains(prior){
            return Err("E_TOPOLOGY: selected rings do not account for the complete actual boundary at each endpoint".into());
        }
        contributors.entry(edge(replacement(prior[0]),replacement(prior[1]))).or_default().insert(*prior);
    }
    for (target,actual) in &contributors{
        b.charge(16,c)?;
        if actual.len()!=1&&expected.get(target)!=Some(actual){
            return Err("E_SCOPE: selected weld would implicitly also merge a nonboundary native edge".into());
        }
    }
    prove_links(&updated,&retained,b,c)?;
    let (prior_topology,prior_euler)=topology_numbers(&before,original.len(),b,c)?;
    let (revised_topology,revised_euler)=topology_numbers(&after,updated.len(),b,c)?;
    if revised_euler!=prior_euler||revised_topology[1].checked_add(2)!=Some(prior_topology[1]){
        return Err("E_TOPOLOGY: actual weld must close exactly the selected two boundary rings and preserve Euler characteristic".into());
    }
    let fields=["connectedComponents","boundaryLoops","genusSum"];
    let result_topology=&weld["expectedResultTopology"];
    for (key,value) in fields.into_iter().zip(revised_topology){
        if result_topology[key].as_u64()!=Some(u64::try_from(value)?){
            return Err("E_SCOPE: weld output topology differs from the explicitly authorized result".into());
        }
    }
    let mut retained_requirements=requirements.clone();
    let mut record=None;
    for row in retained_requirements["components"].as_array_mut().ok_or("E_SCOPE: exact prior surface topology obligations")?{
        b.charge(16,c)?;
        if row["component"]==name&&record.replace(row).is_some(){
            return Err("E_INTEGRITY: duplicate prior topology authority for selected component".into());
        }
    }
    let record=record.ok_or("E_SCOPE: retained topology requirements for the actual welded component")?;
    for (i,key) in fields.into_iter().enumerate(){
        if (!record[key].is_null()||i==0)&&record[key].as_u64()!=Some(u64::try_from(prior_topology[i])?){
            return Err("E_INTEGRITY: actual prior boundary topology violates the immutable source requirement".into());
        }
        record[key]=json!(revised_topology[i]);
    }
    let mut output=source.clone();
    output["components"][index]["topologyVertices"]=json!(ids.into_iter().map(replacement).collect::<Vec<_>>());
    output["components"][index]["topologyFaces"]=json!(updated);
    if !output["extras"].is_null()&&!output["extras"].is_object(){return Err("E_TYPE: retained conventional correspondence extras".into());}
    output["extras"]["asterionSurfaceCorrespondence"]=json!({"schema":"asterion.editable-surface-correspondence/1","components":
        rows(&output,"components")?.iter().map(|p|json!({"id":p["id"],"topologyVertices":p["topologyVertices"],"uvVertices":p["uvVertices"],
            "sourceVertexWeights":p["sourceVertexWeights"],"sourceFaces":p["sourceFaces"],"charts":p["uvCharts"]})).collect::<Vec<_>>()});
    Ok(json!({"asset":output,"surfaceRequirements":retained_requirements,"changedVertices":0,"insertedVertices":0,"topologyChanges":[
        {"component":name,"operation":"exact-coincident-closed-boundary-weld","retiredToRetainedTopology":remap,
         "seamIncidence":joined,"changedTopologyFaces":touched,"originalTopology":prior_topology,"revisedTopology":revised_topology,
         "unchangedEulerCharacteristic":i64::try_from(revised_euler)?,"weldedVertexLinks":"independently checked closed simple cycles"}],
        "untargetedState":"exact render and UV vertices, every source face, unchanged charts, materials, rig and original provenance",
        "authority":"pinned-prior-native-surface"}))
}

#[cfg(test)]
mod tests{
    use super::*;
    fn request()->Value{
        // Two independent coincident boundary rings. In native topology the
        // four upper and four lower faces initially form disjoint open cones.
        json!({"source":{"components":[{"id":"shell","vertices":[[1,0,0],[0,1,0],[-1,0,0],[0,-1,0],[0,0,1],
                [1,0,0],[0,1,0],[-1,0,0],[0,-1,0],[0,0,-1]],
            "triangles":[[0,1,4],[1,2,4],[2,3,4],[3,0,4],[6,5,9],[7,6,9],[8,7,9],[5,8,9]],
            "topologyVertices":[10,11,12,13,14,20,21,22,23,24],
            "topologyFaces":[[10,11,14],[11,12,14],[12,13,14],[13,10,14],[21,20,24],[22,21,24],[23,22,24],[20,23,24]],
            "uvVertices":[0,1,2,3,4,5,6,7,8,9],"uv":[[1,0],[0,1],[-1,0],[0,-1],[0,0],[4,0],[3,1],[2,0],[3,-1],[3,0]],
            "faceLabels":["upper","upper","upper","upper","lower","lower","lower","lower"],
            "faceMaterials":[0,0,0,0,1,1,1,1],"weights":[],"joint_indices":[],
            "sourceVertexWeights":[[[100,1]],[[101,1]],[[102,1]],[[103,1]],[[104,1]],[[200,1]],[[201,1]],[[202,1]],[[203,1]],[[204,1]]],
            "sourceFaces":[[40],[41],[42],[43],[50],[51],[52],[53]],
            "uvCharts":[{"firstFace":0,"faceCount":4,"sourceFaces":[40,41,42,43]},{"firstFace":4,"faceCount":4,"sourceFaces":[50,51,52,53]}]}],
            "joints":[],"materials":[{"id":"outer"},{"id":"lining"}],"extras":{}},
            "scope":{"schema":"asterion.surface-correction/1","mode":"weld-boundaries","maximumWeldedVertices":4,
                "regions":[{"component":"shell","faceLabels":["upper","lower"]}],"boundaryWeld":{"component":"shell",
                    "firstTopologyLoop":[10,11,12,13],"secondTopologyLoop":[20,21,22,23],
                    "expectedResultTopology":{"connectedComponents":1,"boundaryLoops":0,"genusSum":0}}},
            "proposal":null,"surfaceRequirements":{"components":[{"component":"shell","featureEdges":[],
                "connectedComponents":2,"boundaryLoops":2,"genusSum":0,"targetEdgeLength":0.5,"unrelatedGate":"retained"}]}})
    }
    #[test]
    fn exact_boundary_pair_creates_two_wound_edges_and_closed_cones_without_welding_render_uv_domains(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<26);
        let source=request();
        let reply=super::super::apply(&source,&mut b,&c).unwrap();
        let before=&source["source"]["components"][0];
        let after=&reply["asset"]["components"][0];
        for field in ["vertices","triangles","uv","uvVertices","uvCharts","faceLabels","faceMaterials","sourceFaces","sourceVertexWeights","weights","joint_indices"]{
            assert_eq!(before[field],after[field],"{field}");
        }
        assert_eq!(after["topologyVertices"],json!([10,11,12,13,14,10,11,12,13,24]));
        assert_eq!(after["topologyFaces"][4],json!([11,10,24]));
        assert_eq!(reply["topologyChanges"][0]["seamIncidence"].as_array().unwrap().len(),4);
        assert_eq!(reply["topologyChanges"][0]["changedTopologyFaces"],json!([4,5,6,7]));
        assert_eq!(reply["surfaceRequirements"]["components"][0]["connectedComponents"],1);
        assert_eq!(reply["surfaceRequirements"]["components"][0]["boundaryLoops"],0);
        assert_eq!(reply["surfaceRequirements"]["components"][0]["unrelatedGate"],"retained");
        let output=after["topologyFaces"].as_array().unwrap().iter().map(|t|
            [t[0].as_u64().unwrap(),t[1].as_u64().unwrap(),t[2].as_u64().unwrap()]).collect::<Vec<_>>();
        let mut independent=BTreeMap::new();
        for t in output{for (a,z) in [(t[0],t[1]),(t[1],t[2]),(t[2],t[0])]{
            let (lo,hi)=(a.min(z),a.max(z));*independent.entry((lo,hi)).or_insert(0i32)+=if a==lo{1}else{-1};
        }}
        assert_eq!(independent.len(),12);assert!(independent.values().all(|v|*v==0));
    }
    #[test]
    fn unsupported_partial_mismatched_multiply_owned_and_open_or_nonmanifold_welds_fail(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<26);
        let mut unresolved=request();
        unresolved["source"]["components"][0]["vertices"][8][2]=json!(0.01);
        assert!(super::super::apply(&unresolved,&mut b,&c).is_err());
        let mut partial=request();
        partial["scope"]["regions"][0]["faceLabels"]=json!(["upper"]);
        assert!(super::super::apply(&partial,&mut b,&c).is_err());
        let mut wrong_destination=request();
        wrong_destination["scope"]["boundaryWeld"]["expectedResultTopology"]["boundaryLoops"]=json!(2);
        assert!(super::super::apply(&wrong_destination,&mut b,&c).is_err());
        let mut protected=request();
        protected["surfaceRequirements"]["components"][0]["featureEdges"]=json!([{"vertices":[100,101]}]);
        assert!(super::super::apply(&protected,&mut b,&c).is_err());
        let mut posed=request();
        posed["source"]["components"][0]["morphTargets"]=json!([{"positions":[]}]);
        assert!(super::super::apply(&posed,&mut b,&c).is_err());
        let mut duplicate=request();
        duplicate["scope"]["boundaryWeld"]["firstTopologyLoop"]=json!([10,11,12]);
        duplicate["scope"]["boundaryWeld"]["secondTopologyLoop"]=json!([20,21,22]);
        let part=&mut duplicate["source"]["components"][0];
        part["triangles"]=json!([[0,1,2],[6,5,7]]);part["topologyFaces"]=json!([[10,11,12],[21,20,22]]);
        part["faceLabels"]=json!(["upper","lower"]);part["sourceFaces"]=json!([[40],[50]]);
        assert!(super::super::apply(&duplicate,&mut b,&c).unwrap_err().to_string().contains("duplicate"));
    }
}
