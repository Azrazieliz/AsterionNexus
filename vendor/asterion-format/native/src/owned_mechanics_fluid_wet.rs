//! Actual wet/dry subcomplex of a retained rectangular cell-centre mesh.
//! Each triangle belongs to all three incident cells. A dry corner cannot
//! be hidden by choosing a more favourable neighbouring material owner.
//! This is a sampled piecewise-linear free-surface model, not an inferred
//! subcell shoreline or a promise of continuously exact wet-front motion.
use super::{bytes,real,size,Budget,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
const SCHEMA:&str="asterion.native-wet-triangle-complex/1";
#[path="owned_mechanics_fluid_footprints.rs"]pub(crate) mod footprints;
fn arr(v:&Value)->Result<&[Value]>{v.as_array().map(Vec::as_slice).ok_or_else(||"E_BINDING: actual wet surface array".into())}
#[derive(Clone,Copy)]
struct Face{cells:[usize;3],material:usize}
struct Plan{rows:usize,columns:usize,faces:Vec<Face>,source_vertices:Vec<usize>,coordinates:Vec<usize>,maximum_boundary:usize}
fn decode_face(row:&Value)->Result<[usize;3]>{
    let values=arr(row)?;if values.len()!=3{return Err("E_TOPOLOGY: actual liquid triangle needs three corners".into());}
    Ok([size(&values[0])?,size(&values[1])?,size(&values[2])?])
}
fn check_grid(faces:&[Face],rows:usize,columns:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    if rows<2||columns<2{return Err("E_SCOPE: wet triangle complex needs a rectangular grid".into());}
    let squares=(rows-1).checked_mul(columns-1).ok_or("E_LIMIT: wet grid square count")?;
    if squares.checked_mul(2)!=Some(faces.len()){return Err("E_TOPOLOGY: incomplete actual cell-centre triangulation".into());}
    b.reserve(bytes(squares,32)?)?;
    let mut tile=vec![[0u8;2];squares];let mut winding=0i32;let n=rows.checked_mul(columns).ok_or("E_LIMIT: wet grid size")?;
    for f in faces{
        b.charge(96,c)?;
        let ids=f.cells;if ids.iter().any(|i|*i>=n){return Err("E_BINDING: actual liquid face outside source grid".into());}
        let row=ids.map(|i|i/columns);let col=ids.map(|i|i%columns);
        let y=*row.iter().min().ok_or("E_INVARIANT: wet triangle row")?;let x=*col.iter().min().ok_or("E_INVARIANT: wet triangle column")?;
        if *row.iter().max().unwrap_or(&0)!=y+1||*col.iter().max().unwrap_or(&0)!=x+1{return Err("E_TOPOLOGY: liquid triangle crosses an entire grid cell or skips an adjacent row".into());}
        let local=std::array::from_fn::<_,3,_>(|i|[(col[i]-x)as i32,(row[i]-y)as i32]);
        let mask=local.iter().fold(0u8,|mask,p|mask|(1u8<<(p[0]+2*p[1])));
        let [a,z,q]=local;let sign=(z[0]-a[0])*(q[1]-a[1])-(z[1]-a[1])*(q[0]-a[0]);
        if mask.count_ones()!=3||sign.abs()!=1||winding!=0&&winding!=sign{return Err("E_TOPOLOGY: repeated corner or inconsistent oriented wet lattice face".into());}
        winding=sign;
        let slot=&mut tile[y*(columns-1)+x];
        if slot[0]==0{slot[0]=mask;}else if slot[1]==0{slot[1]=mask;}else{return Err("E_TOPOLOGY: more than two triangles on one actual grid square".into());}
    }
    for [a,z] in tile{
        b.charge(24,c)?;
        if (a|z)!=15||!matches!(a&z,6|9){return Err("E_TOPOLOGY: wet lattice square lacks an exact nonoverlapping diagonal cover".into());}
    }
    Ok(())
}
impl Plan{
    fn read(input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let config=&input["channel"];let policy=&config["wetTopology"];let grid=&config["grid"];
        if policy["schema"]!=SCHEMA||policy.as_object().is_none_or(|v|v.len()!=2)||config["allowDryCells"]!=true||
            !config["wetnessMaterialTargets"].is_null()||config["boundary"]!="reflecting"||grid.is_null()||!grid["stationaryBaffles"].is_null(){
            return Err("E_SCOPE: wet triangle complex requires an unbaffled reflecting rectangular domain and exclusive derived visibility".into());
        }
        let rows=size(&grid["rows"])?;let columns=size(&grid["columns"])?;
        let n=rows.checked_mul(columns).filter(|n|rows>=2&&columns>=2&&*n==config["initialState"].as_array().map_or(0,Vec::len))
            .ok_or("E_BINDING: actual wet triangle grid extent")?;
        let expected=(rows-1).checked_mul(columns-1).and_then(|v|v.checked_mul(2)).ok_or("E_LIMIT: actual lattice faces")?;
        let maximum_boundary=size(&policy["maximumBoundaryEdgesPerKey"])?;
        if maximum_boundary==0||maximum_boundary>expected.checked_mul(3).ok_or("E_LIMIT: actual wet boundary extent")?{
            return Err("E_SCOPE: signed wet boundary edge grant".into());
        }
        let component=config["component"].as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual wet surface component")?;
        let axis=size(&config["verticalAxis"])?;if axis>=3{return Err("E_SCOPE: actual wet grid vertical axis".into());}
        let bindings=arr(&input["bindings"])?;let targets=arr(&config["coordinateTargets"])?;
        if targets.len()!=n{return Err("E_BINDING: wet triangle lattice needs exactly one actual height vertex per cell".into());}
        b.reserve(bytes(n,416)?.checked_add(bytes(expected,384)?).ok_or("E_LIMIT: retained wet lattice incidence")?)?;
        let mut source_vertices=vec![usize::MAX;n];let mut coordinates=vec![usize::MAX;n];
        let mut cell_by_vertex=BTreeMap::new();
        for row in targets{
            b.charge(64,c)?;
            let cell=size(&row["cell"])?;let coordinate=size(&row["coordinate"])?;
            let binding=bindings.get(coordinate).ok_or("E_BINDING: actual wet surface coordinate")?;
            if cell>=n||source_vertices[cell]!=usize::MAX||binding["kind"]!="component"||binding["id"]!=component||
                binding["axis"].as_u64()!=Some(axis as u64)||binding["frame"]!="world"||binding["unit"]!="m"{
                return Err("E_BINDING: unique original cell and world-metric vertical vertex".into());
            }
            let vertex=size(&binding["vertex"])?;
            if cell_by_vertex.insert(vertex,cell).is_some(){return Err("E_BINDING: one original vertex cannot own two liquid cells".into());}
            source_vertices[cell]=vertex;coordinates[cell]=coordinate;
        }
        let geometry=&input["collisionGeometry"];
        let vertices=arr(&geometry["vertices"])?;let mut geometry_cells=BTreeMap::new();let mut used=BTreeSet::new();
        for (i,v) in vertices.iter().enumerate(){
            b.charge(48,c)?;
            if v["source"]["component"]!=component{continue;}
            let vertex=size(&v["source"]["vertex"])?;
            let cell=*cell_by_vertex.get(&vertex).ok_or("E_BINDING: extra original wet surface vertex")?;
            let position=arr(&v["position"])?;
            if position.len()!=3||position[axis]["op"]!="coordinate"||size(&position[axis]["index"])?!=coordinates[cell]||
                !used.insert(cell){return Err("E_BINDING: actual liquid collision vertex lost its unique height coordinate".into());}
            geometry_cells.insert(i,cell);
        }
        if used.len()!=n{return Err("E_BINDING: wet lattice omits actual original cell vertices".into());}
        let mut faces=vec![None;expected];let mut materials=BTreeSet::new();
        for row in arr(&geometry["triangles"])?{
            b.charge(80,c)?;
            if row["source"]["component"]!=component{continue;}
            let id=size(&row["source"]["triangle"])?;
            let target=faces.get_mut(id).ok_or("E_BINDING: actual wet lattice face ordinal")?;
            let material=size(&row["sourceMaterial"])?;
            if target.is_some()||real(&row["thickness"])?!=0.||!materials.insert(material){
                return Err("E_BINDING: unique zero-thickness liquid face and exclusive derived material slot".into());
            }
            let corners=decode_face(&row["vertices"])?;
            let mut cells=[0usize;3];for k in 0..3{cells[k]=*geometry_cells.get(&corners[k]).ok_or("E_BINDING: liquid face crosses another component")?;}
            *target=Some(Face{cells,material});
        }
        let faces=faces.into_iter().collect::<Option<Vec<_>>>().ok_or("E_TOPOLOGY: incomplete original liquid triangle universe")?;
        b.with_live_scope(|b|check_grid(&faces,rows,columns,b,c))?;
        Ok(Self{rows,columns,faces,source_vertices,coordinates,maximum_boundary})
    }
}
fn wet_cells(state:&Value,n:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<bool>>{
    let rows=arr(state)?;if rows.len()!=n{return Err("E_BINDING: exact solved wet lattice state extent".into());}
    b.reserve(bytes(n,8)?)?;
    let mut result=Vec::new();result.try_reserve_exact(n)?;
    for row in rows{
        b.charge(16,c)?;let depth=real(&row[0])?;
        if depth<0.{return Err("E_EVIDENCE: actual solved liquid depth is negative".into());}
        result.push(depth>0.);
    }
    Ok(result)
}
// Recover the actual oriented boundary from the surviving indexed faces.
// No filling a dry hole, joining vertex-only components, or fabricating a
// manifold loop at a branch. Both directions of an internal edge cancel.
fn snapshot(faces:&[Face],visible:&[bool],wet:&[bool],maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if visible.len()!=faces.len(){return Err("E_BINDING: actual visible wet face extent".into());}
    b.reserve(bytes(faces.len(),512)?.checked_add(bytes(wet.len(),64)?).ok_or("E_LIMIT: actual wet subcomplex scratch")?)?;
    let mut active=Vec::new();let mut edges=BTreeMap::<(usize,usize),(usize,usize)>::new();let mut used=BTreeSet::new();
    for (i,(face,show)) in faces.iter().zip(visible).enumerate(){
        b.charge(96,c)?;
        if !*show{continue;}
        active.push(i);
        for k in 0..3{
            let a=face.cells[k];let z=face.cells[(k+1)%3];
            if !wet.get(a).copied().unwrap_or(false)||!wet.get(z).copied().unwrap_or(false){return Err("E_EVIDENCE: actual drawable liquid triangle includes dry support".into());}
            used.insert(a);
            let key=(a.min(z),a.max(z));let entry=edges.entry(key).or_default();
            if a<z{entry.0+=1;}else{entry.1+=1;}
            if entry.0>1||entry.1>1{return Err("E_TOPOLOGY: nonmanifold or equally oriented active wet edge".into());}
        }
    }
    let mut boundary=Vec::new();let mut degree=BTreeMap::<usize,(usize,usize)>::new();
    for ((a,z),(forward,reverse)) in &edges{
        b.charge(32,c)?;
        let oriented=match (*forward,*reverse){(1,1)=>continue,(1,0)=>[*a,*z],(0,1)=>[*z,*a],_=>return Err("E_INVARIANT: actual wet boundary incidence".into())};
        if boundary.len()==maximum{return Err("E_LIMIT: signed wet boundary extent exceeded".into());}
        degree.entry(oriented[0]).or_default().0+=1;degree.entry(oriented[1]).or_default().1+=1;
        boundary.push(oriented);
    }
    let branch=degree.iter().filter(|(_,d)|**d!=(1,1)).map(|(i,_)|*i).collect::<Vec<_>>();
    let wet_count=wet.iter().filter(|v|**v).count();let used_count=used.len();
    let isolated=(0..wet.len()).filter(|i|wet[*i]&&!used.contains(i)).collect::<Vec<_>>();
    b.charge(bytes(wet.len(),8)?,c)?;
    Ok(json!({"activeFaces":active,"orientedBoundaryCellEdges":boundary,"wetCellVertices":wet_count,"drawableVertices":used_count,
        "activeUndirectedEdges":edges.len(),"wetVerticesWithoutDrawableFaces":isolated,"nonManifoldBoundaryVertices":branch,
        "eulerCharacteristic":i64::try_from(used_count)?-i64::try_from(edges.len())?+i64::try_from(active.len())?}))
}
fn admitted_visible(faces:&[Face],wet:&[bool],b:&mut Budget,c:&AtomicBool)->Result<Vec<bool>>{
    b.reserve(bytes(faces.len(),8)?)?;
    let mut visible=Vec::new();visible.try_reserve_exact(faces.len())?;
    for face in faces{b.charge(16,c)?;visible.push(face.cells.iter().all(|i|wet.get(*i)==Some(&true)));}
    Ok(visible)
}
pub(super) fn produce(input:&Value,initial:&Value,frames:&[Value],clock:&[Value],b:&mut Budget,c:&AtomicBool)->Result<(Value,Value)>{
    produce_with_beds(input,initial,frames,clock,None,b,c)
}
pub(super) fn produce_with_beds(input:&Value,initial:&Value,frames:&[Value],clock:&[Value],initial_beds:Option<&[f64]>,b:&mut Budget,c:&AtomicBool)->Result<(Value,Value)>{
    if input["channel"]["wetTopology"]["schema"]==footprints::SCHEMA{return footprints::produce_with_beds(input,initial,frames,clock,initial_beds,b,c);}
    let plan=Plan::read(input,b,c)?;
    if clock.len()!=frames.len()+1{return Err("E_CLOCK: exact wet subcomplex state clock".into());}
    let component=&input["channel"]["component"];let n=plan.source_vertices.len();
    b.reserve(bytes(plan.faces.len(),1024)?.checked_add(bytes(n,256)?).and_then(|v|v.checked_add(bytes(clock.len(),512).ok()?))
        .ok_or("E_LIMIT: retained original wet face and cell correspondence")?)?;
    let mut channels=plan.faces.iter().map(|f|json!({"component":component,"material":f.material,"property":"surface-visibility","interpolation":"step","values":[]})).collect::<Vec<_>>();
    let mut snapshots=Vec::new();
    for (key,time) in clock.iter().enumerate(){
        let state=if key==0{initial}else{&frames[key-1]["state"]};
        let (visible,mut graph)=b.with_live_scope(|b|->Result<_>{
            let wet=wet_cells(state,n,b,c)?;
            let visible=admitted_visible(&plan.faces,&wet,b,c)?;
            let graph=snapshot(&plan.faces,&visible,&wet,plan.maximum_boundary,b,c)?;
            Ok((visible,graph))
        })?;
        let retained=super::held(&graph,b,c)?;
        b.reserve(bytes(visible.len(),128)?.checked_add(retained).ok_or("E_LIMIT: retained actual wet topology key")?)?;
        for (ch,show) in channels.iter_mut().zip(visible){b.charge(16,c)?;ch["values"].as_array_mut().ok_or("E_INVARIANT: retained wetness track")?.push(json!([if show{1.}else{0.}]));}
        graph["time"]=super::copy(time,b,c)?;snapshots.push(graph);
    }
    let receipt=json!({"schema":SCHEMA,"component":component,"rows":plan.rows,"columns":plan.columns,
        "verticalAxis":input["channel"]["verticalAxis"],"maximumBoundaryEdgesPerKey":plan.maximum_boundary,
        "sourceCellVertices":plan.source_vertices,"sourceHeightCoordinates":plan.coordinates,
        "sourceFaceCells":plan.faces.iter().map(|f|f.cells).collect::<Vec<_>>(),
        "sourceFaceMaterials":plan.faces.iter().map(|f|f.material).collect::<Vec<_>>(),
        "keys":snapshots,"interpolation":"step-left-exact-source-keys",
        "scope":"cell-centre wet-only triangle subcomplex; wet isolated points remain unresolved drawable area",
        "wholePhysicalCellCoverageProved":false,"continuousWetFrontProved":false});
    Ok((json!({"schema":"asterion.native-material-timeline/1","times":clock,"channels":channels}),receipt))
}
/// Independent consumer. Derive cells from actual original bindings and
/// actual indexed faces, then derive the active graph from actual sampled
/// material masks. Never accept the producer's active face list as input.
pub(crate) fn observe(native:&Value,component:&str,faces:&[[u32;3]],materials:&[usize],visible:&[bool],key:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let conservation=&native["timeline"]["closure"]["conservation"];let record=&conservation["wetTopology"];
    if record.is_null(){return Ok(Value::Null);}
    if record["schema"]==footprints::SCHEMA{return footprints::observe(native,component,faces,materials,visible,key,b,c);}
    if record["schema"]!=SCHEMA||record["component"]!=component{return Err("E_BINDING: actual renderer wet topology component".into());}
    let rows=size(&record["rows"])?;let columns=size(&record["columns"])?;let n=rows.checked_mul(columns).ok_or("E_LIMIT: independently observed wet grid extent")?;
    let axis=size(&record["verticalAxis"])?;if axis>=3{return Err("E_BINDING: actual wet vertical coordinate".into());}
    let vertices=arr(&record["sourceCellVertices"])?;let coordinates=arr(&record["sourceHeightCoordinates"])?;
    if vertices.len()!=n||coordinates.len()!=n||faces.len()!=materials.len()||faces.len()!=visible.len(){
        return Err("E_BINDING: actual renderer wet topology incidence".into());
    }
    b.reserve(bytes(n,192)?.checked_add(bytes(faces.len(),192)?).ok_or("E_LIMIT: independent wet renderer source incidence")?)?;
    let bindings=arr(&native["timeline"]["coordinatePath"]["bindings"])?;
    let pose=arr(&native["timeline"]["coordinatePath"]["states"])? .get(key).ok_or("E_BINDING: actual wet topology source state key")?;
    let heights=arr(&pose["coordinates"])?;let beds=arr(bed_key(conservation,key))?;
    let targets=if key==0{&conservation["initialTargets"]}else{&conservation["frames"][key-1]["targets"]};
    let targets=arr(targets)?;
    let state=if key==0{&conservation["initialState"]}else{&conservation["frames"][key-1]["state"]};
    let wet=wet_cells(state,n,b,c)?;
    let state=arr(state)?;
    if beds.len()!=n||targets.len()!=n{return Err("E_BINDING: actual wet renderer height and bed domain".into());}
    let mut target_heights=BTreeMap::new();
    for target in targets{
        b.charge(24,c)?;
        if target_heights.insert(size(&target["coordinate"])?,real(&target["heightMetres"])?).is_some(){return Err("E_BINDING: repeated solved liquid height coordinate".into());}
    }
    let mut source=BTreeMap::new();
    for i in 0..n{
        b.charge(64,c)?;
        let vertex=size(&vertices[i])?;let coordinate=size(&coordinates[i])?;
        let binding=bindings.get(coordinate).ok_or("E_BINDING: original wet height coordinate")?;
        let height=real(&beds[i])?+real(&state[i][0])?;
        if binding["kind"]!="component"||binding["id"]!=component||binding["vertex"].as_u64()!=Some(vertex as u64)||
            binding["axis"].as_u64()!=Some(axis as u64)||binding["frame"]!="world"||binding["unit"]!="m"||
            source.insert(vertex,i).is_some()||target_heights.get(&coordinate).copied()!=Some(height)||real(heights.get(coordinate).ok_or("E_BINDING: actual wet pose height")?)?!=height{
            return Err("E_BINDING: actual wet renderer support differs from solved storage height or source incidence".into());
        }
    }
    let mut actual=Vec::new();actual.try_reserve_exact(faces.len())?;
    let mut exclusive=BTreeSet::new();
    for (row,&material) in faces.iter().zip(materials){
        b.charge(48,c)?;
        if !exclusive.insert(material){return Err("E_BINDING: wet renderer face lacks exclusive material support".into());}
        let mut cells=[0;3];for k in 0..3{cells[k]=*source.get(&(row[k] as usize)).ok_or("E_BINDING: actual wet renderer triangle lacks source cell")?;}
        actual.push(Face{cells,material});
    }
    b.with_live_scope(|b|check_grid(&actual,rows,columns,b,c))?;
    let expected_cells=arr(&record["sourceFaceCells"])?;let expected_materials=arr(&record["sourceFaceMaterials"])?;
    if expected_cells.len()!=actual.len()||expected_materials.len()!=actual.len(){return Err("E_BINDING: actual wet topology omitted source triangles".into());}
    for (i,face) in actual.iter().enumerate(){
        b.charge(32,c)?;
        if decode_face(&expected_cells[i])?!=face.cells||size(&expected_materials[i])?!=face.material||
            visible[i]!=face.cells.iter().all(|j|wet[*j]){return Err("E_EVIDENCE: actual posed wet mask or original face incidence differs from solved cell support".into());}
    }
    let graph=snapshot(&actual,visible,&wet,size(&record["maximumBoundaryEdgesPerKey"])?,b,c)?;
    let expected=arr(&record["keys"])? .get(key).ok_or("E_BINDING: actual wet graph key")?;
    if expected["time"]!=native["timeline"]["times"][key]||graph.as_object().is_none_or(|m|m.iter().any(|(k,v)|expected.get(k)!=Some(v))){
        return Err("E_EVIDENCE: independently observed drawable shoreline differs from retained original graph".into());
    }
    Ok(json!({"state":"observed-agreement","sourceKey":expected["time"],"actualDrawableTopology":graph,
        "allActualFaceMasksIndependentlyCompared":true,"continuousWetFrontProved":false}))
}
pub(super) fn bed_key(conservation:&Value,key:usize)->&Value{
    let actual=if key==0{&conservation["initialActualBedLevelsMetres"]}else{&conservation["frames"][key-1]["actualBedLevelsMetres"]};
    if actual.is_null(){&conservation["actualCellBedLevelsMetres"]}else{actual}
}
pub(crate) fn observe_sampled_positions(native:&Value,name:&str,positions:&[[f32;3]],key:usize,end:usize,u:f64,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if native["timeline"]["closure"]["conservation"]["wetTopology"]["schema"]!=footprints::SCHEMA{return Ok(Value::Null);}
    footprints::observe_positions(native,name,positions,key,end,u,b,c)
}
#[cfg(test)]
mod fixtures{
    use super::*;
    #[test]
    fn actual_wet_subcomplex_does_not_draw_a_dry_corner_or_fill_a_missing_square(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let faces=[Face{cells:[0,1,3],material:0},Face{cells:[0,3,2],material:1}];
        check_grid(&faces,2,2,&mut b,&c).unwrap();
        let wet=[true,true,false,true];
        let visible=admitted_visible(&faces,&wet,&mut b,&c).unwrap();
        assert_eq!(visible,vec![true,false]);
        let graph=snapshot(&faces,&visible,&wet,6,&mut b,&c).unwrap();
        assert_eq!(graph["activeFaces"],json!([0]));
        assert_eq!(graph["orientedBoundaryCellEdges"].as_array().unwrap().len(),3);
        assert!(snapshot(&faces,&[true,true],&wet,6,&mut b,&c).is_err());
        assert!(check_grid(&[faces[0],faces[0]],2,2,&mut b,&c).is_err());
        assert!(snapshot(&faces,&visible,&wet,2,&mut b,&c).is_err());
    }

    #[test]
    fn actual_wet_producer_and_observer_share_only_original_incidence(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let bindings=(0..4).map(|i|json!({"kind":"component","id":"water","vertex":i,"axis":1,"frame":"world","unit":"m"})).collect::<Vec<_>>();
        let vertices=(0..4).map(|i|json!({"source":{"component":"water","vertex":i},"position":[0,{"op":"coordinate","index":i},0]})).collect::<Vec<_>>();
        let initial=json!([[1.],[1.],[0.],[1.]]);let next=json!([[1.],[1.],[1.],[1.]]);
        let targets=|state:&Value|(0..4).map(|i|json!({"coordinate":i,"heightMetres":state[i][0]})).collect::<Vec<_>>();
        let clock=vec![json!({"n":0,"d":1}),json!({"n":1,"d":1})];
        let input=json!({"channel":{"component":"water","verticalAxis":1,"allowDryCells":true,"boundary":"reflecting",
            "grid":{"rows":2,"columns":2},"wetTopology":{"schema":SCHEMA,"maximumBoundaryEdgesPerKey":6},"initialState":initial,
            "coordinateTargets":(0..4).map(|i|json!({"cell":i,"coordinate":i})).collect::<Vec<_>>()},
            "bindings":bindings,"collisionGeometry":{"vertices":vertices,"triangles":[
            {"source":{"component":"water","triangle":0},"vertices":[0,1,3],"sourceMaterial":0,"thickness":0.},
            {"source":{"component":"water","triangle":1},"vertices":[0,3,2],"sourceMaterial":1,"thickness":0.}]}});
        let frames=vec![json!({"state":next,"targets":targets(&next)})];
        let (tracks,record)=produce(&input,&initial,&frames,&clock,&mut b,&c).unwrap();
        assert_eq!(tracks["channels"][1]["values"],json!([[0.],[1.]]));
        let native=json!({"timeline":{"times":clock,"coordinatePath":{"bindings":bindings,
            "states":[{"coordinates":[1.,1.,0.,1.]},{"coordinates":[1.,1.,1.,1.]}]},
            "closure":{"conservation":{"wetTopology":record,"initialState":initial,"initialTargets":targets(&initial),
            "actualCellBedLevelsMetres":[0.,0.,0.,0.],"frames":frames}}}});
        assert!(observe(&native,"water",&[[0,1,3],[0,3,2]],&[0,1],&[true,false],0,&mut b,&c).is_ok());
        assert!(observe(&native,"water",&[[0,1,3],[0,3,2]],&[0,1],&[true,true],0,&mut b,&c).is_err());
        assert!(observe(&native,"water",&[[0,1,3],[0,2,3]],&[0,1],&[true,false],0,&mut b,&c).is_err());
        assert!(observe(&native,"water",&[[0,1,3],[0,3,2]],&[0,1],&[true,true],1,&mut b,&c).is_ok());
    }
}
