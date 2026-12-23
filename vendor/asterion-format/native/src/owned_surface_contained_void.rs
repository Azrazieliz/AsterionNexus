//! Strict E03 solid difference with an actual, separately enrolled cutter
//! shell wholly inside a rigid target. Neither boundary is remeshed or
//! flattened. The conventional result independently rechecks real cavity
//! parity and winding, instead of trusting an operation receipt.
use super::{boundary_weld,id,rows,vertex};
use crate::{native_geometry::{shell_orientation,Bvh,ShellLocation},owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{cmp::Ordering,collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
type Point=[f64;3];
type Triangle=[Point;3];
const DIRECTIONS:[Point;6]=[[1.,0.4375,0.3125],[0.25,1.,-0.1875],[-0.625,0.375,1.],
    [-1.,0.125,-0.75],[0.375,-1.,0.5625],[0.25,0.625,-1.]];
const SCHEMA:&str="asterion.native-contained-solid-difference/1";
fn integer(raw:&Value)->Result<u64>{raw.as_u64().ok_or_else(||"E_TYPE: actual metric solid unsigned index".into())}
fn count(raw:&Value)->Result<usize>{Ok(usize::try_from(integer(raw)?)?)}
fn real(raw:&Value)->Result<f64>{raw.as_f64().filter(|v|v.is_finite()).ok_or_else(||"E_TYPE: finite actual solid coordinate".into())}
fn vec<const N:usize>(raw:&Value)->Result<[f64;N]>{
    let values=raw.as_array().filter(|v|v.len()==N).ok_or("E_SHAPE: actual solid vector")?;
    let mut result=[0.;N];for (dst,src) in result.iter_mut().zip(values){*dst=real(src)?;}Ok(result)
}
fn triple(raw:&Value,extent:usize)->Result<[usize;3]>{
    let row=raw.as_array().filter(|v|v.len()==3).ok_or("E_SHAPE: actual solid triangle")?;
    Ok([vertex(&row[0],extent)?,vertex(&row[1],extent)?,vertex(&row[2],extent)?])
}
fn nonempty(v:&Value)->bool{!v.is_null()&&v.as_array().is_none_or(|a|!a.is_empty())&&v.as_object().is_none_or(|o|!o.is_empty())}
fn find(values:&[Value],key:&str,target:&str,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    let mut answer=None;
    for (i,row) in values.iter().enumerate(){b.charge(16,c)?;if row[key]==target&&answer.replace(i).is_some(){
        return Err("E_SCOPE: ambiguous actual retained solid identity".into());
    }}
    answer.ok_or_else(||"E_SCOPE: actual retained solid identity is missing".into())
}
fn fresh(table:impl IntoIterator<Item=u64>)->Result<u64>{
    table.into_iter().max().unwrap_or(0).checked_add(1).ok_or_else(||"E_LIMIT: exact disjoint native index domain".into())
}
fn add(a:u64,z:u64)->Result<u64>{a.checked_add(z).ok_or_else(||"E_LIMIT: exact disjoint native index overflow".into())}
fn next_flat(values:&[Value])->Result<u64>{
    let maximum=values.iter().try_fold(0u64,|acc,value|->Result<u64>{Ok(acc.max(integer(value)?))})?;
    fresh([maximum])
}
fn next_nested(values:&[Value],field:Option<usize>)->Result<u64>{
    let mut maximum=0;
    for row in values{
        for token in row.as_array().ok_or("E_SHAPE: exact retained original provenance rows")?{
            maximum=maximum.max(integer(if let Some(k)=field{&token[k]}else{token})?);
        }
    }
    add(maximum,1)
}
fn append(target:&mut Value,key:&str,values:Vec<Value>)->Result<()>{
    target[key].as_array_mut().ok_or("E_INTEGRITY: editable cavity array is missing")?.extend(values);
    Ok(())
}
fn mapped<const N:usize>(value:&Value,indices:[usize;N],offset:u64)->Result<Value>{
    let mut out=Vec::new();out.try_reserve_exact(N)?;
    for i in indices{out.push(add(integer(&value[i])?,offset)?);}
    Ok(json!(out))
}
fn atlas(scope:&Value)->Result<([f64;2],[f64;2])>{
    let rect=scope["cavityAtlas"].as_array().filter(|v|v.len()==2).ok_or("E_SCOPE: explicit cavity atlas rectangle")?;
    let lo=vec::<2>(&rect[0])?;let hi=vec::<2>(&rect[1])?;
    if (0..2).any(|i|lo[i]<0.||hi[i]>1.||lo[i]>=hi[i]){
        return Err("E_RANGE: cavity atlas must be a positive normalized rectangle".into());
    }
    Ok((lo,hi))
}
pub(super) fn prove_closed_count(faces:&[[u64;3]],required_components:Option<usize>,b:&mut Budget,c:&AtomicBool)->Result<[usize;3]>{
    b.reserve(u64::try_from(faces.len())?.checked_mul(1536).ok_or("E_LIMIT: exact closed shell links")?)?;
    let edges=boundary_weld::incidence(faces,b,c)?;
    let (observed,_)=boundary_weld::topology_numbers(&edges,faces.len(),b,c)?;
    if observed[0]==0||required_components.is_some_and(|count|observed[0]!=count)||observed[1]!=0||edges.values().any(|uses|uses.len()!=2){
        return Err("E_TOPOLOGY: contained difference needs a simple connected closed oriented shell".into());
    }
    let mut links=BTreeMap::<u64,BTreeMap<u64,Vec<u64>>>::new();
    for &[a,z,q] in faces{
        b.charge(96,c)?;
        for (root,left,right) in [(a,z,q),(z,q,a),(q,a,z)]{
            let graph=links.entry(root).or_default();
            graph.entry(left).or_default().push(right);
            graph.entry(right).or_default().push(left);
        }
    }
    for graph in links.values(){
        let start=graph.keys().next().copied().ok_or("E_TOPOLOGY: actual empty solid vertex link")?;
        let mut visited=BTreeSet::new();let mut stack=vec![start];
        while let Some(v)=stack.pop(){
            b.charge(12,c)?;
            if !visited.insert(v){continue;}
            if graph[&v].len()!=2{return Err("E_TOPOLOGY: a solid vertex link does not form a ring".into());}
            stack.extend(graph[&v].iter().copied());
        }
        if visited.len()!=graph.len(){return Err("E_TOPOLOGY: a solid surface pinches at an actual native vertex".into());}
    }
    Ok(observed)
}
struct Domain{triangles:Vec<Triangle>,identities:Vec<[usize;3]>,topology:Vec<[u64;3]>,point:Point}
fn domain(positions:&[Value],native_ids:&[Value],indices:&[[usize;3]],shell:usize,base:u64,b:&mut Budget,c:&AtomicBool)->Result<Domain>{
    if native_ids.len()!=positions.len()||indices.is_empty(){return Err("E_BINDING: exact closed-shell render and topology incidence".into());}
    let mut triangles=Vec::new();let mut topology=Vec::new();let mut identities=Vec::new();
    let mut aliases=BTreeMap::new();
    b.reserve(u64::try_from(indices.len())?.checked_mul(672).ok_or("E_LIMIT: actual boolean shell workspace")?)?;
    triangles.try_reserve_exact(indices.len())?;identities.try_reserve_exact(indices.len())?;topology.try_reserve_exact(indices.len())?;
    for row in indices{
        b.charge(84,c)?;
        let mut p=[[0.;3];3];let mut actual=[0;3];let mut id=[0;3];
        for i in 0..3{
            p[i]=vec(positions.get(row[i]).ok_or("E_BINDING: actual cavity triangle vertex")?)?;
            let original=integer(&native_ids[row[i]])?;
            if aliases.insert(original,p[i]).is_some_and(|point|point!=p[i]){
                return Err("E_BINDING: same solid topology identity has different actual render positions".into());
            }
            actual[i]=original;
            id[i]=usize::try_from(add(original,base)?.checked_mul(2).and_then(|v|v.checked_add(shell as u64))
                .ok_or("E_LIMIT: exact independent shell identity")?)?;
        }
        triangles.push(p);topology.push(actual);identities.push(id);
    }
    Ok(Domain{point:triangles[0][0],triangles,identities,topology})
}
fn proof(outer:&Domain,inner:&Domain,cavity:bool,max_pairs:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let baseline=b.live_bytes;
    let result=observe_domains(outer,inner,cavity,max_pairs,b,c);
    b.live_bytes=baseline;
    if let Ok(value)=&result{b.reserve(crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;}
    result
}
fn observe_domains(outer:&Domain,inner:&Domain,cavity:bool,max_pairs:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let a=prove_closed_count(&outer.topology,Some(1),b,c)?;let z=prove_closed_count(&inner.topology,Some(1),b,c)?;
    let n=outer.triangles.len();
    let m=inner.triangles.len();
    let total=n.checked_add(m).ok_or("E_LIMIT: combined actual solid triangle count")?;
    b.reserve(u64::try_from(total)?.checked_mul(32).ok_or("E_LIMIT: actual boolean incidence analysis")?)?;
    let ids=outer.identities.iter().chain(&inner.identities).copied().collect::<Vec<_>>();
    let combined=Bvh::build(total,8,|i|Ok(if i<n{outer.triangles[i]}else{inner.triangles[i-n]}),b,c)?;
    let (tested,findings)=combined.surface_intersections(&ids,max_pairs,1,b,c)?;
    b.release(combined.resident_bytes());drop(combined);
    if !findings.is_empty(){return Err("E_GEOMETRY: actual solid boundaries touch or self-intersect".into());}
    let outer_orientation=shell_orientation(&outer.triangles,b,c)?;
    let inner_orientation=shell_orientation(&inner.triangles,b,c)?;
    let wanted_inner=if cavity{Ordering::Less}else{Ordering::Greater};
    if outer_orientation!=Ordering::Greater||inner_orientation!=wanted_inner{
        return Err("E_GEOMETRY: signed actual solid boundaries have incorrect orientation".into());
    }
    let surrounding=Bvh::build(n,8,|i|Ok(outer.triangles[i]),b,c)?;
    let (within,rays)=surrounding.strict_shell_location(inner.point,&DIRECTIONS,b,c)?;
    if within!=ShellLocation::Inside{return Err("E_GEOMETRY: the actual cutter is not strictly contained in the selected solid".into());}
    if cavity{
        let full=Bvh::build(total,8,|i|Ok(if i<n{outer.triangles[i]}else{inner.triangles[i-n]}),b,c)?;
        // A point on the negative boundary is not a valid emptiness probe.
        // Offset each face-centroid candidate along its inward direction;
        // use only points independently proved inside both actual shells.
        let cutter=Bvh::build(m,8,|i|Ok(inner.triangles[i]),b,c)?;
        let mut observed=false;
        for triangle in inner.triangles.iter().take(32){
            b.charge(64,c)?;
            let centroid:Point=std::array::from_fn(|i|triangle[0][i]/3.+triangle[1][i]/3.+triangle[2][i]/3.);
            let e:Point=std::array::from_fn(|i|triangle[1][i]-triangle[0][i]);
            let f:Point=std::array::from_fn(|i|triangle[2][i]-triangle[0][i]);
            let dir:[f64;3]=std::array::from_fn(|i|e[(i+1)%3]*f[(i+2)%3]-e[(i+2)%3]*f[(i+1)%3]);
            let mag=dir.iter().map(|d|d.abs()).fold(0.,f64::max);
            let scale=e.iter().chain(&f).map(|d|d.abs()).fold(0.,f64::max);
            if !mag.is_finite()||mag<=0.||!scale.is_finite()||scale<=0.{continue;}
            for fraction in [0.0625,0.015625,0.00390625,0.0009765625,0.000244140625]{
                let p=std::array::from_fn(|i|centroid[i]+dir[i]/mag*scale*fraction);
                if p.iter().any(|v|!v.is_finite()){continue;}
                if cutter.strict_shell_location(p,&DIRECTIONS,b,c)?.0==ShellLocation::Inside
                    &&surrounding.strict_shell_location(p,&DIRECTIONS,b,c)?.0==ShellLocation::Inside
                    &&full.strict_oriented_shell_location(p,&DIRECTIONS,true,b,c)?.0==ShellLocation::Outside{
                    observed=true;break;
                }
            }
            if observed{break;}
        }
        b.release(cutter.resident_bytes());drop(cutter);
        b.release(full.resident_bytes());drop(full);
        if !observed{return Err("E_EXPORT: independent reopened solid did not exhibit an actual empty cavity".into());}
    }
    b.release(surrounding.resident_bytes());drop(surrounding);
    Ok(json!({"outerFaces":n,"cavityFaces":m,"pairsChecked":tested,"containmentRaysTried":rays,
        "outerGenus":a[2],"cavityGenus":z[2],"exactSourceClosedBoundaries":true,"decodedEmptyCavity":cavity}))
}

fn validated_component(part:&Value,vertices:usize,faces:usize)->Result<()>{
    for key in ["weights","joint_indices","poses","morphTargets","morph_targets","morphWeights","morph_weights","transform","colors",
        "tangents","texcoords","uvSets","semanticBindings","vertexFaces","faceOwnership","finalWorldDeformation","mechanicalTrajectory"]{
        if nonempty(&part[key]){return Err("E_CAPABILITY: contained solid difference needs an independent rigid, single-atlas shell".into());}
    }
    for key in ["normals","uv","topologyVertices","uvVertices","sourceVertexWeights"]{
        if rows(part,key)?.len()!=vertices{return Err("E_BINDING: exact solid vertex attribute incidence".into());}
    }
    for key in ["topologyFaces","faceLabels","sourceFaces"]{
        if rows(part,key)?.len()!=faces{return Err("E_BINDING: exact solid face incidence".into());}
    }
    if part.get("faces").is_some_and(|v|v!=&part["triangles"]){return Err("E_BINDING: competing retained shell triangle aliases".into());}
    Ok(())
}
fn material_row(source:&Value,idx:u64)->Result<&Value>{
    rows(source,"materials")?.get(usize::try_from(idx)?).ok_or_else(||"E_BINDING: actual cavity material missing".into())
}
fn material_assignments(part:&Value,n:usize,source:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    if let Some(assign)=part["faceMaterials"].as_array(){
        if assign.len()!=n{return Err("E_BINDING: incomplete actual solid material assignments".into());}
        for row in assign{b.charge(8,c)?;material_row(source,integer(row)?)?;}
        Ok(assign.clone())
    }else{
        material_row(source,integer(&part["material"])?)?;
        Ok(vec![part["material"].clone();n])
    }
}
fn edit_receipt(asset:&mut Value)->Result<()>{
    if !asset["extras"].is_null()&&!asset["extras"].is_object(){return Err("E_TYPE: actual editable surface extras".into());}
    let components=rows(asset,"components")?.iter().map(|p|json!({"id":p["id"],"topologyVertices":p["topologyVertices"],
        "uvVertices":p["uvVertices"],"sourceVertexWeights":p["sourceVertexWeights"],"sourceFaces":p["sourceFaces"],"charts":p["uvCharts"]})).collect::<Vec<_>>();
    asset["extras"]["asterionSurfaceCorrespondence"]=json!({"schema":"asterion.editable-surface-correspondence/1","components":components});
    Ok(())
}
fn validate_charts(part:&Value,n:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let mut start=0;
    for chart in rows(part,"uvCharts")?{
        b.charge(16,c)?;
        let count_faces=count(&chart["faceCount"])?;
        if count(&chart["firstFace"])?!=start||count_faces==0||rows(chart,"sourceFaces")?.len()!=count_faces{
            return Err("E_UV: actual retained atlas charts must cover ordered original faces".into());
        }
        start=start.checked_add(count_faces).ok_or("E_LIMIT: actual solid chart extent")?;
    }
    if start!=n{return Err("E_UV: actual solid UV atlas incidence is incomplete".into());}
    Ok(())
}

pub(super) fn apply(source:&Value,request:&Value,requirements:&Value,rig:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    use crate::native_geometry::orientation_2d;
    let scope=&request["void"];
    let name=id(scope,"component")?;let cut_name=id(scope,"cutter")?;
    let label=id(scope,"cavityFaceLabel")?;
    let (lo,hi)=atlas(scope)?;
    let cap_mat=integer(&scope["cavityMaterial"])?;
    let material=material_row(source,cap_mat)?;
    if scope["schema"]!=SCHEMA||scope["retainCutterOnlyInHistory"]!=true||source["lengthUnit"]!="m"||name==cut_name
        ||!rows(source,"joints")?.is_empty()||!rows(rig,"components")?.is_empty()||!rows(rig,"jointAnchors")?.is_empty()
        ||!rows(rig,"poses")?.is_empty(){
        return Err("E_SCOPE: actual signed rigid-body cavity and retained cutter history required".into());
    }
    for field in ["texture_rgba","baseTexture","metallicRoughnessTexture","normalTexture","occlusionTexture","emissiveTexture"]{
        if nonempty(&material[field])||nonempty(&material["gltf"][field]){return Err("E_CAPABILITY: declared cavity atlas remap needs an untextured material".into());}
    }
    if nonempty(&material["gltf"]["pbrMetallicRoughness"]["baseColorTexture"])
        ||nonempty(&material["gltf"]["pbrMetallicRoughness"]["metallicRoughnessTexture"])
        ||nonempty(&material["gltf"]["extensions"]){
        return Err("E_CAPABILITY: cavity material extension may change the scoped atlas response".into());
    }
    for field in ["timeline","animations","motion","poseChannels","semanticBindings"]{if nonempty(&source[field]){
        return Err("E_CAPABILITY: a rigid cavity does not rewrite existing dynamic or indexed semantic authority".into());
    }}
    let max_pairs=count(&scope["maximumPairs"])?;
    if max_pairs==0||count(&request["maximumInsertedVertices"])?==0{return Err("E_SCOPE: bounded actual cavity allocation and proof ".into());}
    let original=rows(source,"components")?;
    let t=find(original,"id",name,b,c)?;let k=find(original,"id",cut_name,b,c)?;
    let (target,cutter)=(&original[t],&original[k]);
    let regions=rows(request,"regions")?;
    if regions.len()!=2{return Err("E_SCOPE: actual signed authority must identify both consumed shells".into());}
    for (part,identity) in [(target,name),(cutter,cut_name)]{
        let r=find(regions,"component",identity,b,c)?;
        let selected=rows(&regions[r],"faceLabels")?;
        b.reserve(u64::try_from(selected.len())?.checked_mul(96).ok_or("E_LIMIT: exact authorized solid face roles")?)?;
        let mut roles=BTreeSet::new();
        for row in selected{
            b.charge(8,c)?;
            if !roles.insert(row.as_str().filter(|v|!v.is_empty()).ok_or("E_SCOPE: actual solid face role")?){
                return Err("E_SCOPE: repeated solid face role".into());
            }
        }
        if roles.is_empty(){return Err("E_SCOPE: no actual solid face roles authorized".into());}
        let mut actual=BTreeSet::new();
        for row in rows(part,"faceLabels")?{
            b.charge(8,c)?;
            actual.insert(row.as_str().filter(|v|!v.is_empty()).ok_or("E_SCOPE: actual solid face role")?);
        }
        if actual!=roles||actual.contains(label){return Err("E_SCOPE: exact cavity must not consume unselected roles or replace a retained label".into());}
    }
    let previous=rows(requirements,"components")?;
    let ti=find(previous,"component",name,b,c)?;let ci=find(previous,"component",cut_name,b,c)?;
    for i in [ti,ci]{
        let req=&previous[i];
        if req["connectedComponents"]!=1||req["boundaryLoops"]!=0{return Err("E_SCOPE: actual source requirements must pin closed single-shell components".into());}
        if i==ci&&["protectedVertices","featureEdges","protectedRegions","contactSurfaces"].iter().any(|key|nonempty(&req[*key])){
            return Err("E_SCOPE: cannot consume a protected original cutter boundary".into());
        }
    }
    let av=rows(target,"vertices")?;let zv=rows(cutter,"vertices")?;
    let af=rows(target,"triangles")?;let zf=rows(cutter,"triangles")?;
    if zv.len()>count(&request["maximumInsertedVertices"])?{return Err("E_BUDGET: actual retained cavity surface vertex count".into());}
    for (p,n,m) in [(target,av.len(),af.len()),(cutter,zv.len(),zf.len())]{validated_component(p,n,m)?;validate_charts(p,m,b,c)?;}
    let extent=u64::try_from(af.len().checked_add(zf.len()).ok_or("E_LIMIT: actual cavity boundary extent")?)?.checked_mul(4096)
        .and_then(|v|v.checked_add(u64::try_from(av.len().checked_add(zv.len())?).ok()?.checked_mul(512)?))
        .ok_or("E_LIMIT: actual bounded cavity construction arrays")?;
    b.reserve(extent)?;
    let a_indices=af.iter().map(|f|triple(f,av.len())).collect::<Result<Vec<_>>>()?;
    let z_indices=zf.iter().map(|f|triple(f,zv.len())).collect::<Result<Vec<_>>>()?;
    let outer=domain(av,rows(target,"topologyVertices")?,&a_indices,0,0,b,c)?;
    let inner=domain(zv,rows(cutter,"topologyVertices")?,&z_indices,1,0,b,c)?;
    for (part,observed) in [(target,&outer),(cutter,&inner)]{
        for (row,triangle) in rows(part,"topologyFaces")?.iter().zip(&observed.topology){
            b.charge(16,c)?;
            if row.as_array().is_none_or(|v|v.len()!=3)||triangle.iter().enumerate().any(|(i,id)|row[i].as_u64()!=Some(*id)){
                return Err("E_BINDING: original solid oriented topology differs from actual rendered triangle incidence".into());
            }
        }
    }
    let observed=proof(&outer,&inner,false,max_pairs,b,c)?;
    let genus=add(integer(&observed["outerGenus"])?,integer(&observed["cavityGenus"])?)?;
    for (r,key) in [(ti,"outerGenus"),(ci,"cavityGenus")]{
        if !previous[r]["genusSum"].is_null()&&previous[r]["genusSum"]!=observed[key]{
            return Err("E_TOPOLOGY: actual original shell genus differs from pinned source".into());
        }
    }
    let expected=&scope["expectedResultTopology"];
    if expected["connectedComponents"]!=2||expected["boundaryLoops"]!=0||integer(&expected["genusSum"])?!=genus{
        return Err("E_SCOPE: actual composed cavity topology differs from signed outcome".into());
    }
    for original in rows(target,"uv")?{
        b.charge(16,c)?;
        let u=vec::<2>(original)?;
        let p=u.map(|v|f64::from(v as f32));
        // A separate reserved slab is sufficient for independence even
        // without relying on packed rectangular chart declarations.
        if !(p[0]<lo[0]&&u[0]<lo[0]){
            return Err("E_UV: the reserved cavity atlas slab overlaps the retained target atlas".into());
        }
    }
    let mut inner_atlas=Vec::new();inner_atlas.try_reserve_exact(zv.len())?;
    for vertex in rows(cutter,"uv")?{
        b.charge(32,c)?;
        let u=vec::<2>(vertex)?;
        if u.into_iter().any(|v|!(0.0..=1.0).contains(&v)){return Err("E_UV: exact normalized source cutter atlas".into());}
        let result=[lo[0]+(1.-u[0])*(hi[0]-lo[0]),lo[1]+u[1]*(hi[1]-lo[1])];
        let f=result.map(|v|f64::from(v as f32));
        if f[0]<lo[0]||f[0]>hi[0]||f[1]<lo[1]||f[1]>hi[1]{return Err("E_UV: actual cavity chart escaped its reserved conventional rectangle".into());}
        inner_atlas.push(result);
    }
    for [x,y,z] in &z_indices{
        let uv=[inner_atlas[*x],inner_atlas[*z],inner_atlas[*y]];
        if orientation_2d(uv,b,c)?!=Ordering::Greater||
            orientation_2d(uv.map(|row|row.map(|v|f64::from(v as f32))),b,c)?!=Ordering::Greater{
            return Err("E_UV: reflected cutter atlas loses its actual native or portable orientation".into());
        }
    }
    let topology_offset=next_flat(rows(target,"topologyVertices")?)?;
    let uv_offset=next_flat(rows(target,"uvVertices")?)?;
    let vertex_lineage_offset=next_nested(rows(target,"sourceVertexWeights")?,Some(0))?;
    let face_lineage_offset=next_nested(rows(target,"sourceFaces")?,None)?;
    let render_offset=u64::try_from(av.len())?;
    let mut replacement=target.clone();
    append(&mut replacement,"vertices",zv.to_vec())?;
    append(&mut replacement,"normals",rows(cutter,"normals")?.iter().map(|v|Ok(json!(vec::<3>(v)?.map(|x|-x)))).collect::<Result<Vec<_>>>()?)?;
    append(&mut replacement,"uv",inner_atlas.iter().map(|v|json!(v)).collect())?;
    for (field,offset) in [("topologyVertices",topology_offset),("uvVertices",uv_offset)]{
        append(&mut replacement,field,rows(cutter,field)?.iter().map(|v|Ok(json!(add(integer(v)?,offset)?))).collect::<Result<Vec<_>>>()?)?;
    }
    append(&mut replacement,"triangles",zf.iter().map(|v|mapped(v,[0,2,1],render_offset)).collect::<Result<Vec<_>>>()?)?;
    if replacement.get("faces").is_some(){replacement["faces"]=replacement["triangles"].clone();}
    let mut topology_faces=Vec::new();topology_faces.try_reserve_exact(zf.len())?;
    for (row,[x,y,z]) in rows(cutter,"topologyFaces")?.iter().zip(&z_indices){
        let vertex=rows(cutter,"topologyVertices")?;
        if [&vertex[*x],&vertex[*y],&vertex[*z]]!=[&row[0],&row[1],&row[2]]{return Err("E_BINDING: actual cutter oriented topology lineage".into());}
        topology_faces.push(mapped(row,[0,2,1],topology_offset)?);
    }
    append(&mut replacement,"topologyFaces",topology_faces)?;
    append(&mut replacement,"faceLabels",vec![json!(label);zf.len()])?;
    let mut assignments=material_assignments(target,af.len(),source,b,c)?;
    assignments.extend(std::iter::repeat_n(json!(cap_mat),zf.len()));replacement["faceMaterials"]=Value::Array(assignments);
    let mut vertex_ancestry=Vec::new();
    for row in rows(cutter,"sourceVertexWeights")?{
        let raw=row.as_array().ok_or("E_BINDING: actual cutter vertex provenance")?;let mut terms=Vec::new();
        let mut active=false;
        for term in raw{
            b.charge(12,c)?;
            if term.as_array().is_none_or(|v|v.len()!=2){return Err("E_BINDING: exact cutter source contribution".into());}
            let weight=real(&term[1])?;
            if !(0.0..=1.0).contains(&weight){return Err("E_BINDING: exact normalized cutter source contribution".into());}
            active|=weight>0.;
            terms.push(json!([add(integer(&term[0])?,vertex_lineage_offset)?,term[1]]));
        }
        if !active{return Err("E_BINDING: the actual cutter vertex has no active source provenance".into());}
        vertex_ancestry.push(json!(terms));
    }
    append(&mut replacement,"sourceVertexWeights",vertex_ancestry)?;
    let shift_hints=|row:&Value|->Result<Value>{
        Ok(json!(row.as_array().ok_or("E_BINDING: actual retained cutter face provenance")?.iter()
            .map(|v|add(integer(v)?,face_lineage_offset)).collect::<Result<Vec<_>>>()?))
    };
    append(&mut replacement,"sourceFaces",rows(cutter,"sourceFaces")?.iter().map(shift_hints).collect::<Result<Vec<_>>>()?)?;
    let mut charts=Vec::new();
    for old in rows(cutter,"uvCharts")?{
        let mut chart=old.clone();
        chart["firstFace"]=json!(add(u64::try_from(af.len())?,integer(&chart["firstFace"])?)?);
        chart["sourceFaces"]=shift_hints(&chart["sourceFaces"])?;
        charts.push(chart);
    }
    append(&mut replacement,"uvCharts",charts)?;
    for part in [target,cutter]{
        let extent=crate::native_program::value_bytes(part,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.charge(extent,c)?;
    }
    let witness=json!({"schema":SCHEMA,"component":name,"cutter":cut_name,"cavityFaceLabel":label,"cavityMaterial":cap_mat,
        "outerFaces":af.len(),"cavityFaces":zf.len(),"outerRenderVertices":av.len(),"maximumPairs":max_pairs,
        "sourceCutterDigest":crate::operative::digest("E03-retained-constructive-cutter/v1",cutter)?,
        "outerSourceDigest":crate::operative::digest("E03-retained-constructive-target/v1",target)?});
    let mut asset=source.clone();
    let parts=asset["components"].as_array_mut().ok_or("E_BINDING: actual editable solid components")?;
    parts[t]=replacement;parts.remove(k);
    edit_receipt(&mut asset)?;
    asset["extras"]["asterionSolidDifference"]=witness.clone();
    let mut updated=requirements.clone();
    let reqs=updated["components"].as_array_mut().ok_or("E_BINDING: actual revised solid requirements")?;
    reqs[ti]["solidBoundary"]=json!("alternating-material-nesting");
    reqs[ti]["connectedComponents"]=json!(2);reqs[ti]["boundaryLoops"]=json!(0);reqs[ti]["genusSum"]=json!(genus);
    reqs.remove(ci);
    Ok(json!({"asset":asset,"changedVertices":0,"insertedVertices":zv.len(),"surfaceRequirements":updated,"rigRequirements":rig,
        "topologyChanges":[{"component":name,"operation":"exact-contained-solid-difference","actualSourceSolidObservation":observed,
            "originalCutterPinnedInHistory":true,"cutterSourceVertexOffset":vertex_lineage_offset,"cutterSourceFaceOffset":face_lineage_offset}],
        "solidDifferenceWitness":witness,"authority":"pinned-prior-native-surface"}))
}

pub(crate) fn verify_reopened(witness:&Value,component:&Value,positions:&[Value],indices:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if witness["schema"]!=SCHEMA||component["id"]!=witness["component"]||indices.len()%3!=0{
        return Err("E_BINDING: actual separately reopened bounded solid difference".into());
    }
    let outside=count(&witness["outerFaces"])?;let inside=count(&witness["cavityFaces"])?;
    let split=count(&witness["outerRenderVertices"])?;
    if outside.checked_add(inside)!=Some(indices.len()/3)||split==0||split>=positions.len()
        ||positions.len()!=rows(component,"vertices")?.len(){
        return Err("E_BINDING: actual conventional outer/cavity extents differ from their pinned editable surfaces".into());
    }
    let mut a=Vec::new();let mut z=Vec::new();
    b.reserve(u64::try_from(indices.len())?.checked_mul(20).ok_or("E_LIMIT: reopened cavity incidence")?)?;
    a.try_reserve_exact(outside)?;z.try_reserve_exact(inside)?;
    let materials=rows(component,"faceMaterials")?;let labels=rows(component,"faceLabels")?;
    if materials.len()!=outside+inside||labels.len()!=outside+inside{return Err("E_BINDING: actual solid cavity material and role incidence".into());}
    for (i,row) in indices.chunks_exact(3).enumerate(){
        b.charge(32,c)?;
        let tri=[vertex(&row[0],positions.len())?,vertex(&row[1],positions.len())?,vertex(&row[2],positions.len())?];
        if i<outside{
            if tri.iter().any(|x|*x>=split)||labels[i]==witness["cavityFaceLabel"]{return Err("E_EXPORT: cavity changed the preserved outer boundary".into());}
            a.push(tri);
        }else{
            if tri.iter().any(|x|*x<split)||labels[i]!=witness["cavityFaceLabel"]||materials[i]!=witness["cavityMaterial"]{
                return Err("E_EXPORT: actual negative shell escaped its retained cavity material or geometry".into());
            }
            z.push(tri);
        }
    }
    let topology=rows(component,"topologyVertices")?;
    let outer=domain(positions,topology,&a,0,0,b,c)?;
    let inner=domain(positions,topology,&z,1,0,b,c)?;
    let actual=proof(&outer,&inner,true,count(&witness["maximumPairs"])?,b,c)?;
    Ok(json!({"state":"independently-reopened-closed-solid-difference","actualDecodedBoundaryParityAndWinding":actual,
        "originalSourceDigests":[witness["outerSourceDigest"],witness["sourceCutterDigest"]]}))
}

#[path="owned_surface_rectilinear_boolean.rs"]pub(super) mod rectilinear;
#[path="owned_surface_plane_boolean.rs"]pub(super) mod plane_boolean;

#[cfg(test)]
mod fixtures{
    use super::*;
    fn shell(id:&str,role:&str,size:f64,offset:f64)->Value{
        let storage=[[offset,offset,offset],[offset+size,offset,offset],[offset,offset+size,offset],[offset,offset,offset+size]];
        let faces=[[0usize,2,1],[0,1,3],[0,3,2],[1,2,3]];
        let normals=[[0.,0.,-1.],[0.,-1.,0.],[-1.,0.,0.],[0.5773502691896258;3]];
        let mut points=Vec::new();let mut uv=Vec::new();let mut out=Vec::new();let mut n=Vec::new();let mut topo=Vec::new();
        let mut lineage=Vec::new();let mut charts=Vec::new();
        for (i,&tri) in faces.iter().enumerate(){
            let x=(i%2)as f64*0.1875+0.03125;let y=(i/2)as f64*0.375+0.0625;
            uv.extend([[x,y],[x+0.125,y],[x,y+0.25]]);
            let start=points.len();
            for atom in tri{points.push(storage[atom]);n.push(normals[i]);topo.push(atom);lineage.push(json!([[atom,1.]]));}
            out.push([start,start+1,start+2]);
            charts.push(json!({"firstFace":i,"faceCount":1,"sourceFaces":[i]}));
        }
        json!({"id":id,"vertices":points,"normals":n,"triangles":out,"topologyVertices":topo,"topologyFaces":faces,
            "sourceVertexWeights":lineage,"uvVertices":(0..12usize).collect::<Vec<_>>(),"uv":uv,"uvCharts":charts,
            "sourceFaces":[[0],[1],[2],[3]],"faceLabels":[role,role,role,role],"joint_indices":[],"weights":[],"material":0})
    }
    fn request()->Value{
        json!({"source":{"lengthUnit":"m","joints":[],"materials":[{"id":"shell","base_color":[1.,1.,1.,1.]},
                    {"id":"cavity","base_color":[0.25,0.5,0.5,1.]}],
                "components":[shell("solid","boundary",4.,0.),shell("cutter","tool-boundary",0.5,0.5)]},
            "scope":{"schema":"asterion.surface-correction/1","mode":"subtract-contained-solid","maximumInsertedVertices":24,
                "regions":[{"component":"solid","faceLabels":["boundary"]},{"component":"cutter","faceLabels":["tool-boundary"]}],
                "void":{"schema":SCHEMA,"component":"solid","cutter":"cutter","retainCutterOnlyInHistory":true,
                    "cavityFaceLabel":"cut-inner","cavityMaterial":1,"cavityAtlas":[[0.5,0.],[1.,1.]],"maximumPairs":256,
                    "expectedResultTopology":{"connectedComponents":2,"boundaryLoops":0,"genusSum":0}}},
            "proposal":null,"rigRequirements":{"components":[],"jointAnchors":[],"poses":[]},
            "surfaceRequirements":{"components":[{"component":"solid","protectedVertices":[],"featureEdges":[],"connectedComponents":1,"boundaryLoops":0,"genusSum":0},
                {"component":"cutter","protectedVertices":[],"featureEdges":[],"connectedComponents":1,"boundaryLoops":0,"genusSum":0}]}})
    }
    #[test]
    fn actual_contained_stock_difference_exports_negative_cutter_winding_and_empty_cavity()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<27);let mut source=request();
        let result=super::super::apply(&source,&mut b,&c)?;
        let component=&result["asset"]["components"][0];
        let witness=&result["solidDifferenceWitness"];
        assert_eq!(rows(&result["asset"],"components")?.len(),1);
        assert_eq!(result["surfaceRequirements"]["components"][0]["connectedComponents"],2);
        assert_eq!(component["vertices"][0],source["source"]["components"][0]["vertices"][0]);
        let program=json!({"schema":"asterion.codec/1","format":"glb","input":"media"});
        let encoded=crate::owned_codec::encode(&program,&json!({"media":result["asset"]}),&mut b,&c)?;
        let decoded=crate::owned_codec::decode(&program,&json!({"bytes":encoded["bytes"]}),&mut b,&c)?;
        assert_eq!(decoded["sourceSha256"],encoded["sha256"]);
        assert_eq!(decoded["document"]["extras"]["asterionSolidDifference"],*witness);
        let partitions=rows(&decoded,"parts")?;
        assert_eq!(partitions.len(),2);
        let mut indices=Vec::new();
        let mut vertices=None;
        for mat in [0u64,1]{
            let part=partitions.iter().find(|r|r["material"].as_u64()==Some(mat)).ok_or("fixture decoded material partitions")?;
            if vertices.is_none(){vertices=Some(rows(part,"vertices")?);}
            indices.extend_from_slice(rows(part,"indices")?);
        }
        let vertices=vertices.ok_or("fixture reopened actual positions")?;
        let verified=verify_reopened(witness,component,vertices,&indices,&mut b,&c)?;
        assert_eq!(verified["actualDecodedBoundaryParityAndWinding"]["decodedEmptyCavity"],true);
        let split=3*count(&witness["outerFaces"])?;
        for row in indices[split..].chunks_exact_mut(3){row.swap(1,2);}
        assert!(verify_reopened(witness,component,vertices,&indices,&mut b,&c).is_err());
        source["source"]["components"][1]=shell("cutter","tool-boundary",1.,1.);
        assert!(super::super::apply(&source,&mut b,&c).is_err());
        source=request();source["surfaceRequirements"]["components"][1]["protectedVertices"]=json!([0]);
        assert!(super::super::apply(&source,&mut b,&c).is_err());
        Ok(())
    }
}
