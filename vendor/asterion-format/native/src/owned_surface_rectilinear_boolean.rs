//! E03 exact regularized Boolean for enrolled rectilinear solids. The grid
//! is an arrangement of actual source face planes, never a voxel resolution
//! or a sampled approximation. Every output rectangle separates two whole
//! analytically uniform arrangement cells.
use super::{add,count,domain,edit_receipt,find,id,integer,material_assignments,material_row,nonempty,prove_closed_count,
    rows,shell_orientation,triple,validated_component,vec,Budget,Bvh,Domain,Ordering,Point,Result,ShellLocation,Value,DIRECTIONS};
use serde_json::json;
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
pub(in crate::owned_surface_edit) const SCHEMA:&str="asterion.native-rectilinear-solid-boolean/1";
type Vertex=[usize;3];
#[derive(Clone,Copy)]
pub(super) enum Op{Union,Difference,Intersection}
impl Op{
    pub(super) fn parse(value:&Value)->Result<Self>{match value.as_str(){
        Some("union")=>Ok(Self::Union),Some("difference")=>Ok(Self::Difference),Some("intersection")=>Ok(Self::Intersection),
        _=>Err("E_TYPE: actual rectilinear Boolean operation".into()),
    }}
    pub(super) fn select(self,bits:u8)->bool{match self{Self::Union=>bits!=0,Self::Difference=>bits==1,Self::Intersection=>bits==3}}
}
#[derive(Clone,Copy)]
struct Frame{origin:Point,source_to_grid:[Point;3],grid_to_source:[Point;3]}
impl Frame{
    fn read(value:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        use crate::native_geometry::{orientation_3d,exact_affine_enclosure};
        if value.is_null(){return Ok(None);}
        if value["schema"]!="asterion.native-exact-boolean-affine-frame/1"||value.as_object().is_none_or(|v|v.len()!=4){
            return Err("E_TYPE: actual authorized exact affine Boolean frame".into());
        }
        let matrix=|raw:&Value|->Result<[Point;3]>{
            let rows=raw.as_array().filter(|v|v.len()==3).ok_or("E_SHAPE: actual Boolean 3x3 row-major frame")?;
            Ok([vec::<3>(&rows[0])?,vec::<3>(&rows[1])?,vec::<3>(&rows[2])?])
        };
        let source_to_grid=matrix(&value["sourceToGrid"])?;
        let grid_to_source=matrix(&value["gridToSource"])?;
        for (one,other) in [(source_to_grid,grid_to_source),(grid_to_source,source_to_grid)]{
            for i in 0..3{for j in 0..3{
                let target=if i==j{1.}else{0.};
                if exact_affine_enclosure(&one[i],&other.map(|row|row[j]),-target,b,c)?!=[0.,0.]{
                    return Err("E_BINDING: exact Boolean frame and inverse do not conserve actual coordinates".into());
                }
            }}
        }
        let columns=std::array::from_fn::<_,3,_>(|i|grid_to_source.map(|row|row[i]));
        if orientation_3d([[0.;3],columns[0],columns[1],columns[2]],b,c)?!=Ordering::Greater{
            return Err("E_SCOPE: actual affine Boolean frame must preserve oriented solid winding".into());
        }
        Ok(Some(Self{origin:vec::<3>(&value["originMetres"])?,source_to_grid,grid_to_source}))
    }
    fn forward(self,point:Point,b:&mut Budget,c:&AtomicBool)->Result<Point>{
        let mut result=[0.;3];
        for i in 0..3{
            let [x,y,z]=self.source_to_grid[i];
            let [lo,hi]=crate::native_geometry::exact_affine_enclosure(&[x,y,z,-x,-y,-z],
                &[point[0],point[1],point[2],self.origin[0],self.origin[1],self.origin[2]],0.,b,c)?;
            if lo!=hi{return Err("E_UNIDENTIFIED: actual world point does not have exact retained Boolean frame coordinates".into());}
            result[i]=lo;
        }
        Ok(result.map(|v|if v==0.{0.}else{v}))
    }
    fn inverse(self,point:Point,b:&mut Budget,c:&AtomicBool)->Result<Point>{
        let mut result=[0.;3];
        for i in 0..3{
            let [lo,hi]=crate::native_geometry::exact_affine_enclosure(&self.grid_to_source[i],&point,self.origin[i],b,c)?;
            if lo!=hi{return Err("E_UNIDENTIFIED: an actual source-plane point has no exact metric representation in the original frame".into());}
            result[i]=lo;
        }
        Ok(result)
    }
    fn normal(self,axis:usize,positive:bool)->Result<Point>{
        let raw=self.source_to_grid[axis];
        let length=raw[0].hypot(raw[1]).hypot(raw[2]);
        if !length.is_finite()||length<=0.{return Err("E_NUMERIC: actual affine Boolean physical normal".into());}
        Ok(raw.map(|v|if positive{v/length}else{-v/length}))
    }
}
struct Grid{axis:[Vec<f64>;3],cells:Vertex,frame:Option<Frame>}
impl Grid{
    fn from(a:&Domain,z:&Domain,maximum:usize,frame:Option<Frame>,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let mut axis:[Vec<f64>;3]=std::array::from_fn(|_|Vec::new());
        let points=a.triangles.len().checked_add(z.triangles.len()).and_then(|n|n.checked_mul(3)).ok_or("E_LIMIT: source arrangement planes")?;
        b.reserve(u64::try_from(points)?.checked_mul(36).ok_or("E_LIMIT: exact plane arrangement storage")?)?;
        for coords in &mut axis{coords.try_reserve_exact(points)?;}
        for triangle in a.triangles.iter().chain(&z.triangles){
            b.charge(96,c)?;
            let mut projected=*triangle;
            for k in 0..3{
                if triangle[k].into_iter().any(|v|f64::from(v as f32)!=v){
                    return Err("E_UNIDENTIFIED: exact original source world planes cannot be reopened through GLB".into());
                }
                if let Some(frame)=frame{projected[k]=frame.forward(triangle[k],b,c)?;}
            }
            if (0..3).filter(|&i|projected[0][i]==projected[1][i]&&projected[1][i]==projected[2][i]).count()!=1{
                return Err("E_CAPABILITY: every actual solid face must lie in a coordinate plane of the authorized exact frame".into());
            }
            for p in projected{for k in 0..3{axis[k].push(if p[k]==0.{0.}else{p[k]});}}
        }
        let mut cells=[0usize;3];
        for k in 0..3{
            let n=axis[k].len();
            let work=u64::try_from(n)?.checked_mul(u64::from(usize::BITS-n.leading_zeros())+1).ok_or("E_LIMIT: exact source-plane ordering")?;
            b.charge(work,c)?;
            axis[k].sort_unstable_by(f64::total_cmp);axis[k].dedup();
            cells[k]=axis[k].len().checked_sub(1).filter(|n|*n>0).ok_or("E_GEOMETRY: rectilinear solid needs metric extent on every axis")?;
        }
        let grid=Self{axis,cells,frame};
        if grid.capacity()?>maximum{return Err("E_BUDGET: actual exact face plane arrangement exceeds the authorized cell count".into());}
        Ok(grid)
    }
    fn capacity(&self)->Result<usize>{self.cells.into_iter().try_fold(1usize,|x,y|x.checked_mul(y).ok_or_else(||"E_LIMIT: exact arrangement cell extent".into()))}
    fn cell(&self,point:Vertex)->usize{(point[0]*self.cells[1]+point[1])*self.cells[2]+point[2]}
    fn coords(&self,index:usize)->Vertex{let z=index%self.cells[2];let y=(index/self.cells[2])%self.cells[1];[index/self.cells[1]/self.cells[2],y,z]}
    fn point(&self,vertex:Vertex,b:&mut Budget,c:&AtomicBool)->Result<Point>{
        let raw=std::array::from_fn(|k|self.axis[k][vertex[k]]);
        let world=if let Some(frame)=self.frame{frame.inverse(raw,b,c)?}else{raw};
        if world.into_iter().any(|v|f64::from(v as f32)!=v){
            return Err("E_UNIDENTIFIED: actual new Boolean frame corner cannot preserve its exact native world coordinate through GLB".into());
        }
        Ok(world)
    }
    fn middle(&self,cell:Vertex,b:&mut Budget,c:&AtomicBool)->Result<Point>{
        let mut p=[0.;3];for k in 0..3{let(a,z)=(self.axis[k][cell[k]],self.axis[k][cell[k]+1]);
            p[k]=a*0.5+z*0.5;
            if p[k]<=a||p[k]>=z{return Err("E_UNIDENTIFIED: there is no representable actual probe strictly inside a source cell".into());}
        }
        if let Some(frame)=self.frame{frame.inverse(p,b,c)}else{Ok(p)}
    }
    fn neighbor(&self,cell:Vertex,k:usize,positive:bool)->Option<usize>{
        let mut next=cell;
        next[k]=if positive{cell[k].checked_add(1).filter(|v|*v<self.cells[k])?}else{cell[k].checked_sub(1)?};
        Some(self.cell(next))
    }
}
pub(super) fn hierarchy(domain:&Domain,maximum_pairs:usize,b:&mut Budget,c:&AtomicBool)->Result<Bvh>{
    prove_closed_count(&domain.topology,Some(1),b,c)?;
    if shell_orientation(&domain.triangles,b,c)?!=Ordering::Greater{
        return Err("E_GEOMETRY: actual original rectilinear shell is not outward oriented".into());
    }
    let tree=Bvh::build(domain.triangles.len(),8,|i|Ok(domain.triangles[i]),b,c)?;
    let (_,hits)=tree.surface_intersections(&domain.identities,maximum_pairs,1,b,c)?;
    if !hits.is_empty(){return Err("E_GEOMETRY: the source rectilinear solid self-intersects".into());}
    Ok(tree)
}
pub(super) fn inside(tree:&Bvh,p:Point,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    match tree.strict_oriented_shell_location(p,&DIRECTIONS,true,b,c)?.0{
        ShellLocation::Inside=>Ok(true),ShellLocation::Outside=>Ok(false),
        ShellLocation::Unresolved=>Err("E_UNIDENTIFIED: actual exact arrangement cell has no independently resolved shell parity".into()),
    }
}
pub(super) fn sources(original:&Value,scope:&Value,b:&mut Budget,c:&AtomicBool)->Result<(usize,usize,Domain,Domain)>{
    let components=rows(original,"components")?;
    let a=find(components,"id",id(scope,"component")?,b,c)?;
    let z=find(components,"id",id(scope,"cutter")?,b,c)?;
    if a==z{return Err("E_SCOPE: two separately retained actual rectilinear solids are required".into());}
    let read=|part:&Value,shell:usize,b:&mut Budget,c:&AtomicBool|->Result<Domain>{
        let points=rows(part,"vertices")?;let native=rows(part,"triangles")?;
        validated_component(part,points.len(),native.len())?;
        b.reserve(u64::try_from(native.len())?.checked_mul(48).ok_or("E_LIMIT: actual solid incidence scratch")?)?;
        let indices=native.iter().map(|f|triple(f,points.len())).collect::<Result<Vec<_>>>()?;
        let data=domain(points,rows(part,"topologyVertices")?,&indices,shell,0,b,c)?;
        for (f,witness) in data.topology.iter().zip(rows(part,"topologyFaces")?){
            b.charge(12,c)?;
            if witness.as_array().is_none_or(|v|v.len()!=3)||f.iter().enumerate().any(|(i,x)|witness[i].as_u64()!=Some(*x)){
                return Err("E_BINDING: the actual oriented source triangles differ from the pinned editable solid topology".into());
            }
        }
        Ok(data)
    };
    Ok((a,z,read(&components[a],0,b,c)?,read(&components[z],1,b,c)?))
}
#[derive(Clone,Copy)]
struct Quad{vertices:[Vertex;4],axis:usize,positive:bool,class:usize,cell:usize}
fn faces(grid:&Grid,bits:&[u8],op:Op,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<Quad>>{
    let mut out=Vec::new();
    b.reserve(u64::try_from(maximum)?.checked_mul(192).ok_or("E_LIMIT: admitted rectilinear output quadrilaterals")?)?;
    out.try_reserve_exact(maximum)?;
    for (i,&here) in bits.iter().enumerate(){
        b.charge(16,c)?;
        if !op.select(here){continue;}
        let cell=grid.coords(i);
        for k in 0..3{for positive in [false,true]{
            let neighbor=grid.neighbor(cell,k,positive).map_or(0,|t|bits[t]);
            if op.select(neighbor){continue;}
            let edge=here^neighbor;
            if edge==0||out.len()>=maximum{return Err("E_BUDGET: exact Boolean boundary extent or adjacency proof".into());}
            let mut first=cell;
            if positive{first[k]+=1;}
            let mut x=first;let mut y=first;let mut both=first;
            x[(k+1)%3]+=1;y[(k+2)%3]+=1;
            both[(k+1)%3]+=1;both[(k+2)%3]+=1;
            let order=if positive{[first,x,both,y]}else{[first,y,both,x]};
            out.push(Quad{vertices:order,axis:k,positive,class:usize::from(edge)-1,cell:i});
        }}
    }
    if out.is_empty(){return Err("E_SCOPE: actual regularized operation removes the complete selected visible solid".into());}
    Ok(out)
}
pub(super) fn role_labels(scope:&Value)->Result<[&str;3]>{
    let row=rows(scope,"boundaryRoles")?;
    if row.len()!=3{return Err("E_SCOPE: explicit target, cutter and coincident boundary roles".into());}
    let read=|i:usize|row[i].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual nonempty Boolean surface role");
    let result=[read(0)?,read(1)?,read(2)?];
    if result[0]==result[1]||result[0]==result[2]||result[1]==result[2]{return Err("E_SCOPE: distinct actual Boolean boundary roles".into());}
    Ok(result)
}
pub(super) fn choices(scope:&Value,original:&Value,target:&Value,cutter:&Value,b:&mut Budget,c:&AtomicBool)->Result<[u64;3]>{
    let declared=rows(scope,"boundaryMaterials")?;
    if declared.len()!=3{return Err("E_SCOPE: explicit materials for each actual Boolean face role".into());}
    let result=[integer(&declared[0])?,integer(&declared[1])?,integer(&declared[2])?];
    for material in [material_row(original,result[0])?,material_row(original,result[1])?,material_row(original,result[2])?]{
        if nonempty(&material["texture_rgba"])||nonempty(&material["baseTexture"])||nonempty(&material["gltf"]["extensions"])
            ||nonempty(&material["gltf"]["pbrMetallicRoughness"]["baseColorTexture"])
            ||nonempty(&material["gltf"]["pbrMetallicRoughness"]["metallicRoughnessTexture"])
            ||["baseColorTexture","emissiveTexture","normalTexture","occlusionTexture","metallicRoughnessTexture"].iter().any(|k|
                nonempty(&material[*k])||nonempty(&material["gltf"][*k])){
            return Err("E_CAPABILITY: rectilinear boundary construction currently needs explicitly untextured native material roles".into());
        }
    }
    for (part,needed) in [(target,result[0]),(cutter,result[1])]{
        let assignments=material_assignments(part,rows(part,"triangles")?.len(),original,b,c)?;
        if assignments.iter().any(|value|value.as_u64()!=Some(needed)){
            return Err("E_SCOPE: rectilinear Boolean preserves actual single material source boundaries, not reassigning authored surfaces".into());
        }
    }
    Ok(result)
}

pub(super) fn scope_limit(scope:&Value,key:&str)->Result<usize>{
    let maximum=count(&scope[key])?;
    if maximum==0{return Err("E_LIMIT: actual positive rectilinear Boolean grant".into());}
    Ok(maximum)
}
fn source_bits(grid:&Grid,a:&Bvh,z:&Bvh,b:&mut Budget,c:&AtomicBool)->Result<Vec<u8>>{
    let capacity=grid.capacity()?;
    b.reserve(u64::try_from(capacity)?.checked_mul(2).ok_or("E_LIMIT: actual regularized occupancy ledger")?)?;
    let mut bits=Vec::new();bits.try_reserve_exact(capacity)?;
    for i in 0..capacity{
        b.charge(96,c)?;
        let p=grid.middle(grid.coords(i),b,c)?;
        let actual=u8::from(inside(a,p,b,c)?)|u8::from(inside(z,p,b,c)?)<<1;
        bits.push(actual);
    }
    Ok(bits)
}
pub(super) fn topology_checked(indices:&[[u64;3]],expected:&Value,b:&mut Budget,c:&AtomicBool)->Result<[usize;3]>{
    let found=prove_closed_count(indices,None,b,c)?;
    if expected["connectedComponents"].as_u64()!=Some(found[0]as u64)
        ||expected["boundaryLoops"].as_u64()!=Some(found[1]as u64)||expected["genusSum"].as_u64()!=Some(found[2]as u64){
        return Err("E_SCOPE: actual regularized output topology differs from the specific signed outcome".into());
    }
    Ok(found)
}
fn boundary_signature(quad:Quad,grid:&Grid)->Value{
    json!({"indices":quad.vertices,"axis":quad.axis,"positive":quad.positive,"sourceIncidence":quad.class+1,
        "enclosedCell":grid.coords(quad.cell)})
}
fn weld(quad:&Quad,identities:&mut BTreeMap<Vertex,u64>)->Result<[u64;4]>{
    let mut ids=[0;4];for (i,&item) in quad.vertices.iter().enumerate(){
        let next=add(u64::try_from(identities.len())?,1)?;
        ids[i]=*identities.entry(item).or_insert(next);
    }
    Ok(ids)
}
fn prepare_part(target:&Value,grid:&Grid,quads:&[Quad],scope:&Value,material:[u64;3],limit:usize,b:&mut Budget,c:&AtomicBool)
    ->Result<(Value,[usize;3])>{
    let extent=quads.len().checked_mul(4).filter(|n|*n<=limit).ok_or("E_BUDGET: actual retained Boolean render-vertex extent")?;
    let names=role_labels(scope)?;
    b.reserve(u64::try_from(extent)?.checked_mul(4096).ok_or("E_LIMIT: actual Boolean native arrays and source provenance")?)?;
    let mut dimension=1usize;
    while dimension.checked_mul(dimension).ok_or("E_LIMIT: exact Boolean chart grid extent")?<quads.len(){
        b.charge(2,c)?;
        dimension=dimension.checked_mul(2).filter(|v|*v<=1<<18).ok_or("E_LIMIT: exact portable Boolean chart scale")?;
    }
    let mut geometry=target.clone();
    let mut positions=Vec::new();let mut normals=Vec::new();let mut texcoords=Vec::new();let mut topology=Vec::new();
    let mut new_origins=Vec::new();let mut faces=Vec::new();let mut chart_sources=Vec::new();let mut materials=Vec::new();
    let mut actual_labels=Vec::new();let mut topo_faces=Vec::new();let mut charts=Vec::new();let mut source_faces=Vec::new();
    let mut identities=BTreeMap::new();
    for (i,q) in quads.iter().enumerate(){
        b.charge(160,c)?;
        let ids=weld(q,&mut identities)?;
        let n=if let Some(frame)=grid.frame{frame.normal(q.axis,q.positive)?}else{
            std::array::from_fn::<_,3,_>(|k|if k==q.axis{if q.positive{1.}else{-1.}}else{0.})
        };
        let base=positions.len();let cell=[i%dimension,i/dimension];
        let f0=faces.len();
        let uv=[[0.25,0.25],[0.75,0.25],[0.75,0.75],[0.25,0.75]];
        for k in 0..4{
            let value=grid.point(q.vertices[k],b,c)?;
            positions.push(value);normals.push(n);topology.push(ids[k]);new_origins.push(json!([[ids[k],1.]]));
            texcoords.push([(cell[0]as f64+uv[k][0])/dimension as f64,(cell[1]as f64+uv[k][1])/dimension as f64]);
        }
        let triangles=[[0usize,1,2],[0,2,3]];
        for tri in triangles{
            faces.push(tri.map(|v|base+v));topo_faces.push(tri.map(|v|ids[v]));
            materials.push(material[q.class]);actual_labels.push(names[q.class]);
            // These are newly constructed surface atoms. Exact source
            // membership of the two neighboring cells is separately pinned.
            source_faces.push([faces.len()-1]);
        }
        charts.push(json!({"firstFace":f0,"faceCount":2,"sourceFaces":[f0,f0+1],"constructedFromOwnedSolidDomains":true}));
        chart_sources.push(boundary_signature(*q,grid));
    }
    let result=topology_checked(&topo_faces,&scope["expectedResultTopology"],b,c)?;
    for (key,value) in [("vertices",json!(positions)),("triangles",json!(faces)),("normals",json!(normals)),
        ("uv",json!(texcoords)),("topologyVertices",json!(topology)),("topologyFaces",json!(topo_faces)),
        ("sourceVertexWeights",json!(new_origins)),("uvVertices",json!((0..extent).collect::<Vec<_>>())),
        ("sourceFaces",json!(source_faces)),("faceLabels",json!(actual_labels)),("uvCharts",json!(charts)),
        ("faceMaterials",json!(materials)),("uvMode",json!("preserve")),("constructedFaceDomains",json!(chart_sources))]{
        geometry[key]=value;
    }
    if geometry.get("faces").is_some(){geometry["faces"]=geometry["triangles"].clone();}
    Ok((geometry,result))
}
pub(super) fn exact_digest(value:&Value,b:&mut Budget,c:&AtomicBool)->Result<String>{
    let extent=crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    let held=extent.checked_mul(4).and_then(|v|v.checked_add(1024)).ok_or("E_LIMIT: exact rectilinear provenance digest")?;
    b.reserve(held)?;let result=(||->Result<_>{b.charge(extent,c)?;crate::operative::digest("E03-retained-rectilinear-solid/v1",value)})();
    b.release(held);result
}
pub(in crate::owned_surface_edit) fn apply(original:&Value,request:&Value,requirements:&Value,rig:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let scope=&request["boolean"];
    if scope["schema"]!=SCHEMA||scope["retainInputsInHistory"]!=true||scope["allowOwnedBoundaryRetessellation"]!=true||original["lengthUnit"]!="m"
        ||!rows(original,"joints")?.is_empty()||!rows(rig,"components")?.is_empty()||!rows(rig,"jointAnchors")?.is_empty()
        ||!rows(rig,"poses")?.is_empty(){
        return Err("E_SCOPE: explicit native rigid solid Boolean and preservation of both original revisions are required".into());
    }
    for field in ["timeline","animations","motion","poseChannels","semanticBindings"]{if nonempty(&original[field]){
        return Err("E_CAPABILITY: rigid boundary Boolean does not rewrite other retained dynamic or indexed semantic authority".into());
    }}
    let op=Op::parse(&scope["operation"])?;
    let max_cells=scope_limit(scope,"maximumCells")?;
    let max_pairs=scope_limit(scope,"maximumPairs")?;
    let max_quads=scope_limit(scope,"maximumBoundaryQuads")?;
    let (a,z,outer,cut)=sources(original,scope,b,c)?;
    let components=rows(original,"components")?;
    let (target,cutter)=(&components[a],&components[z]);
    let roles=rows(request,"regions")?;
    if roles.len()!=2{return Err("E_SCOPE: actual Boolean must authorize both selected native solids".into());}
    let prior=rows(requirements,"components")?;
    let mut requirements_indices=Vec::new();
    for part in [target,cutter]{
        let id=id(part,"id")?;
        if nonempty(&part["surfaceFeatures"]){return Err("E_SCOPE: actual protected native feature would require an independent remap".into());}
        let row=find(roles,"component",id,b,c)?;
        let selected=rows(&roles[row],"faceLabels")?;
        let mut grant=BTreeSet::new();
        for r in selected{b.charge(16,c)?;b.reserve(96)?;if !grant.insert(r.as_str().ok_or("E_TYPE: actual Boolean face role")?){
            return Err("E_SCOPE: duplicate selected Boolean face role".into());
        }}
        let mut actual=BTreeSet::new();
        for r in rows(part,"faceLabels")?{b.charge(16,c)?;b.reserve(96)?;actual.insert(r.as_str().ok_or("E_TYPE: actual retained face role")?);}
        if grant!=actual||grant.is_empty(){return Err("E_SCOPE: Boolean rewrite must have full authorized scope over both selected boundaries".into());}
        let index=find(prior,"component",id,b,c)?;
        if prior[index]["connectedComponents"]!=1||prior[index]["boundaryLoops"]!=0
            ||["protectedVertices","featureEdges","protectedRegions","contactSurfaces"].iter().any(|key|nonempty(&prior[index][*key])){
            return Err("E_SCOPE: exact source shell topology and absence of protected surface constraints are required".into());
        }
        requirements_indices.push(index);
    }
    let material=choices(scope,original,target,cutter,b,c)?;
    let frame=Frame::read(&scope["coordinateFrame"],b,c)?;
    let grid=Grid::from(&outer,&cut,max_cells,frame,b,c)?;
    let target_tree=hierarchy(&outer,max_pairs,b,c)?;
    let cutter_tree=hierarchy(&cut,max_pairs,b,c)?;
    let bits=source_bits(&grid,&target_tree,&cutter_tree,b,c)?;
    b.release(target_tree.resident_bytes());b.release(cutter_tree.resident_bytes());drop((target_tree,cutter_tree));
    if bits.iter().all(|bits|op.select(*bits)==(*bits&1!=0)){
        return Err("E_SCOPE: actual Boolean arrangement does not change the authorized target domain".into());
    }
    let quads=faces(&grid,&bits,op,max_quads,b,c)?;
    let (out,counts)=prepare_part(target,&grid,&quads,scope,material,count(&request["maximumInsertedVertices"])?,b,c)?;
    let witness=json!({"schema":SCHEMA,"scope":scope,"component":scope["component"],"cutter":scope["cutter"],
        "sourceDigests":[exact_digest(target,b,c)?,exact_digest(cutter,b,c)?],
        "axisPlanes":grid.axis,"cellCount":bits.len(),"boundaryQuads":quads.len(),
        "nativeConstructedOrientation":counts});
    let revised_labels=out["faceLabels"].clone();
    let mut asset=original.clone();
    let parts=asset["components"].as_array_mut().ok_or("E_SCOPE: actual editable Boolean source components")?;
    parts[a]=out;parts.remove(z);
    edit_receipt(&mut asset)?;asset["extras"]["asterionRectilinearBoolean"]=witness.clone();
    let mut updated=requirements.clone();
    let reqs=updated["components"].as_array_mut().ok_or("E_BINDING: actual resulting Boolean requirements")?;
    let t=requirements_indices[0];let k=requirements_indices[1];
    if reqs[t].get("faceLabels").is_some(){reqs[t]["faceLabels"]=revised_labels;}
    reqs[t]["solidBoundary"]=json!("alternating-material-nesting");
    reqs[t]["connectedComponents"]=json!(counts[0]);reqs[t]["boundaryLoops"]=json!(counts[1]);reqs[t]["genusSum"]=json!(counts[2]);
    reqs.remove(k);
    Ok(json!({"asset":asset,"changedVertices":0,"insertedVertices":quads.len()*4,"surfaceRequirements":updated,"rigRequirements":rig,
        "topologyChanges":[{"component":scope["component"],"operation":scope["operation"],"scope":"exact regularized orthogonal source-plane arrangement",
            "sourceCellCount":bits.len(),"actualBoundaryQuads":quads.len(),"inputEvidenceRetainedInHistory":true}],
        "solidBooleanWitness":witness,"authority":"pinned-prior-native-surface"}))
}

pub(in crate::owned_surface_edit) fn verify(witness:&Value,part:&Value,positions:&[Value],indices:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    use crate::native_geometry::orientation_2d;
    if witness["schema"]!=SCHEMA||part["id"]!=witness["component"]||indices.len()%3!=0{
        return Err("E_BINDING: actual separately decoded rectilinear Boolean output".into());
    }
    let baseline=b.live_bytes;
    let result=(||->Result<Value>{
        let scope=&witness["scope"];let original=&witness["original"];
        let operation=Op::parse(&scope["operation"])?;
        let (a,z,target,cutter)=sources(original,scope,b,c)?;
        let components=rows(original,"components")?;
        if witness["sourceDigests"]!=json!([exact_digest(&components[a],b,c)?,exact_digest(&components[z],b,c)?]){
            return Err("E_BINDING: independent conventional observation did not reopen the pinned original solids".into());
        }
        let max_pairs=scope_limit(scope,"maximumPairs")?;
        let frame=Frame::read(&scope["coordinateFrame"],b,c)?;
        let grid=Grid::from(&target,&cutter,scope_limit(scope,"maximumCells")?,frame,b,c)?;
        if witness["axisPlanes"]!=json!(&grid.axis)||count(&witness["cellCount"])?!=grid.capacity()?{
            return Err("E_BINDING: actual source-derived plane arrangement changed".into());
        }
        let a_tree=hierarchy(&target,max_pairs,b,c)?;
        let z_tree=hierarchy(&cutter,max_pairs,b,c)?;
        let bits=source_bits(&grid,&a_tree,&z_tree,b,c)?;
        b.release(a_tree.resident_bytes());b.release(z_tree.resident_bytes());drop((a_tree,z_tree));
        let labels=rows(part,"faceLabels")?;
        let materials=rows(part,"faceMaterials")?;
        let names=role_labels(scope)?;
        let boundary_materials=choices(scope,original,&components[a],&components[z],b,c)?;
        if labels.len()!=indices.len()/3||materials.len()!=indices.len()/3{
            return Err("E_EXPORT: actual Boolean native role/material rows differ from conventional face extent".into());
        }
        b.reserve(u64::try_from(indices.len())?.checked_mul(240).ok_or("E_LIMIT: decoded exact Boolean oriented patches")?)?;
        let mut actual_faces=Vec::new();actual_faces.try_reserve_exact(indices.len()/3)?;
        let mut squares=BTreeMap::<(usize,usize,usize,usize),Vec<u8>>::new();
        let mut keys=Vec::new();keys.try_reserve_exact(positions.len())?;
        for p in positions{
            b.charge(96,c)?;
            let world=vec::<3>(p)?;
            let raw=if let Some(frame)=frame{frame.forward(world,b,c)?}else{world};
            let mut item=[0usize;3];
            for i in 0..3{
                let exact=if raw[i]==0.{0.}else{raw[i]};
                item[i]=grid.axis[i].binary_search_by(|v|v.total_cmp(&exact)).map_err(|_|"E_EXPORT: decoded Boolean coordinate lies outside all actual source planes")?;
            }
            keys.push(item);
        }
        for (face,row) in indices.chunks_exact(3).enumerate(){
            b.charge(160,c)?;
            let f=[super::vertex(&row[0],positions.len())?,super::vertex(&row[1],positions.len())?,super::vertex(&row[2],positions.len())?];
            actual_faces.push(f);
            let pts=f.map(|i|keys[i]);
            let axis=(0..3).find(|&k|pts[0][k]==pts[1][k]&&pts[1][k]==pts[2][k])
                .ok_or("E_EXPORT: actual decoded Boolean face is not rectilinear")?;
            let u=(axis+1)%3;let v=(axis+2)%3;let plane=pts[0][axis];
            let extent=|k:usize|[pts.iter().map(|p|p[k]).min().unwrap_or(0),pts.iter().map(|p|p[k]).max().unwrap_or(0)];
            let ([u0,u1],[v0,v1])=(extent(u),extent(v));
            if u0.checked_add(1)!=Some(u1)||v0.checked_add(1)!=Some(v1){return Err("E_EXPORT: actual decoded Boolean face spans multiple source arrangement cells".into());}
            let actual=orientation_2d(pts.map(|p|[grid.axis[u][p[u]],grid.axis[v][p[v]]]),b,c)?;
            let mut lo=[0usize;3];lo[u]=u0;lo[v]=v0;
            let mut from=lo;let mut into=lo;
            from[axis]=plane.saturating_sub(1);into[axis]=plane;
            let left=if plane==0{0}else{bits[grid.cell(from)]};
            let right=if plane>=grid.cells[axis]{0}else{bits[grid.cell(into)]};
            let from_inside=operation.select(left);let to_inside=operation.select(right);
            if from_inside==to_inside||(if from_inside{Ordering::Greater}else{Ordering::Less})!=actual{
                return Err("E_EXPORT: decoded rectangle does not point out of the actual regularized solid".into());
            }
            let class=usize::from(left^right)-1;
            if labels[face]!=names[class]||materials[face].as_u64()!=Some(boundary_materials[class]){
                return Err("E_EXPORT: actual decoded Boolean boundary lost its intended source incidence or material".into());
            }
            let mut present=0u8;
            for p in pts{present|=1u8<<((p[u]-u0)+2*(p[v]-v0));}
            if present.count_ones()!=3{return Err("E_EXPORT: actual decoded Boolean triangle is degenerate".into());}
            let missing=(present^15u8).trailing_zeros()as u8;
            let entries=squares.entry((axis,plane,u0,v0)).or_default();
            if entries.len()>=2||entries.contains(&missing){return Err("E_EXPORT: actual Boolean rectangle has overlapping or repeated triangles".into());}
            entries.push(missing);
        }
        if squares.len()!=count(&witness["boundaryQuads"])?||squares.values().any(|pair|pair.len()!=2||pair[0]^pair[1]!=3){
            return Err("E_EXPORT: actual decoded triangles do not make complete nonoverlapping exact rectangles".into());
        }
        let surface=domain(positions,rows(part,"topologyVertices")?,&actual_faces,0,0,b,c)?;
        let observed_topology=topology_checked(&surface.topology,&scope["expectedResultTopology"],b,c)?;
        let tree=Bvh::build(actual_faces.len(),8,|i|Ok(surface.triangles[i]),b,c)?;
        let(pairs,intersections)=tree.surface_intersections(&surface.identities,max_pairs,1,b,c)?;
        if !intersections.is_empty(){return Err("E_EXPORT: actual decoded result self-intersects".into());}
        let mut occupied=0usize;
        for (i,&raw) in bits.iter().enumerate(){
            b.charge(40,c)?;
            let inside_output=inside(&tree,grid.middle(grid.coords(i),b,c)?,b,c)?;
            if inside_output!=operation.select(raw){return Err("E_EXPORT: actual decoded Boolean volume failed independent full-cell truth comparison".into());}
            occupied+=usize::from(inside_output);
        }
        Ok(json!({"state":"independently-reopened-rectilinear-solid-boolean","checkedActualSourceCells":bits.len(),
            "checkedDecodedBoundaryQuads":squares.len(),"actualOccupiedCells":occupied,"candidateSurfacePairs":pairs,
            "actualTopology":observed_topology,"metricSourcePlaneAgreement":true,"decodedOrientedVolumeAgreement":true,"authorizedExactAffineFrameVerified":frame.is_some(),
            "sourceDigests":witness["sourceDigests"]}))
    })();
    b.live_bytes=baseline;
    if let Ok(value)=&result{b.reserve(crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;}
    result
}

#[cfg(test)]
mod fixtures{
    use super::*;
    fn prism(id:&str,role:&str,material:usize,low:[f64;3],high:[f64;3])->Value{
        let [a,b,c]=low;let [d,e,f]=high;
        let points=[[a,b,c],[d,b,c],[d,e,c],[a,e,c],[a,b,f],[d,b,f],[d,e,f],[a,e,f]];
        let faces=[[0usize,3,2],[0,2,1],[4,5,6],[4,6,7],[0,1,5],[0,5,4],
            [1,2,6],[1,6,5],[2,3,7],[2,7,6],[3,0,4],[3,4,7]];
        let normals=[[[0.,0.,-1.];3],[[0.,0.,1.];3],[[0.,-1.,0.];3],[[1.,0.,0.];3],[[0.,1.,0.];3],[[-1.,0.,0.];3]];
        let mut positions=Vec::new();let mut tex=Vec::new();let mut n=Vec::new();let mut topo=Vec::new();let mut triangles=Vec::new();
        let mut weights=Vec::new();let mut charts=Vec::new();let mut provenance=Vec::new();
        for (i,&tri) in faces.iter().enumerate(){
            let lo=i as f64/16.;let base=positions.len();
            tex.extend([[lo,0.],[lo+0.03125,0.],[lo,0.5]]);
            for index in tri{positions.push(points[index]);topo.push(index);weights.push(json!([[index,1.]]));}
            n.extend(normals[i/2]);triangles.push([base,base+1,base+2]);
            charts.push(json!({"firstFace":i,"faceCount":1,"sourceFaces":[i]}));provenance.push([i]);
        }
        json!({"id":id,"vertices":positions,"normals":n,"triangles":triangles,"topologyVertices":topo,"topologyFaces":faces,
            "sourceVertexWeights":weights,"sourceFaces":provenance,"uvVertices":(0..36).collect::<Vec<_>>(),
            "uv":tex,"uvCharts":charts,"joint_indices":[],"weights":[],"faceLabels":vec![role;12],"material":material})
    }
    fn request()->Value{
        json!({"source":{"lengthUnit":"m","joints":[],"materials":[{"id":"a"},{"id":"b"},{"id":"overlap"}],
            "components":[prism("target","shell",0,[0.,0.,0.],[2.,2.,2.]),prism("cutter","cut",1,[1.,0.5,-1.],[3.,1.5,1.5])]},
            "scope":{"schema":"asterion.surface-correction/1","mode":"boolean-rectilinear-solid","maximumInsertedVertices":1024,
                "regions":[{"component":"target","faceLabels":["shell"]},{"component":"cutter","faceLabels":["cut"]}],
                "boolean":{"schema":SCHEMA,"retainInputsInHistory":true,"allowOwnedBoundaryRetessellation":true,
                    "component":"target","cutter":"cutter","operation":"difference","maximumCells":64,
                    "maximumPairs":12000,"maximumBoundaryQuads":256,"boundaryRoles":["retained","cut-surface","known-coincident"],
                    "boundaryMaterials":[0,1,2],"expectedResultTopology":{"connectedComponents":1,"boundaryLoops":0,"genusSum":0}}},
            "proposal":null,"rigRequirements":{"components":[],"jointAnchors":[],"poses":[]},
            "surfaceRequirements":{"components":[{"component":"target","connectedComponents":1,"boundaryLoops":0,"genusSum":0},
            {"component":"cutter","connectedComponents":1,"boundaryLoops":0,"genusSum":0}]}})
    }
    #[test]
    fn actual_sheared_original_solids_reopen_under_a_certified_metric_frame_not_a_sampled_rotation()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<28);let mut request=request();
        let geometry=request["source"]["components"].as_array_mut().ok_or("fixture native source solids")?;
        for component in geometry{
            for p in component["vertices"].as_array_mut().ok_or("fixture native source positions")?{
                let [x,y,z]=vec::<3>(p)?;
                *p=json!([x+0.5*y+4.,y-2.,z+1.]);
            }
        }
        let source=json!({"schema":"asterion.native-exact-boolean-affine-frame/1","originMetres":[4.,-2.,1.],
            "sourceToGrid":[[1.,-0.5,0.],[0.,1.,0.],[0.,0.,1.]],
            "gridToSource":[[1.,0.5,0.],[0.,1.,0.],[0.,0.,1.]]});
        request["scope"]["boolean"]["coordinateFrame"]=source;
        let result=super::super::super::apply(&request,&mut b,&c)?;
        let part=&result["asset"]["components"][0];
        let mut witness=result["solidBooleanWitness"].clone();witness["original"]=request["source"].clone();
        let positions=rows(part,"vertices")?;
        let indices=rows(part,"triangles")?.iter().flat_map(|f|f.as_array().unwrap().iter().cloned()).collect::<Vec<_>>();
        let observed=verify(&witness,part,positions,&indices,&mut b,&c)?;
        assert_eq!(observed["authorizedExactAffineFrameVerified"],true);
        assert_eq!(observed["decodedOrientedVolumeAgreement"],true);
        request["scope"]["boolean"]["coordinateFrame"]["sourceToGrid"][0][1]=json!(-0.375);
        assert!(super::super::super::apply(&request,&mut b,&c).is_err());
        Ok(())
    }

    #[test]
    fn intersecting_rectilinear_boolean_never_fills_an_actual_source_cutout_or_drops_a_boundary_patch()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<28);let mut request=request();
        let mut occupied=Vec::new();
        for op in ["difference","intersection","union"]{
            request["scope"]["boolean"]["operation"]=json!(op);
            let result=super::super::super::apply(&request,&mut b,&c)?;
            let mesh=&result["asset"]["components"][0];
            let mut witness=result["solidBooleanWitness"].clone();witness["original"]=request["source"].clone();
            let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"media"});
            let encoded=crate::owned_codec::encode(&codec,&json!({"media":result["asset"]}),&mut b,&c)?;
            let decoded=crate::owned_codec::decode(&codec,&json!({"bytes":encoded["bytes"]}),&mut b,&c)?;
            assert_eq!(encoded["sha256"],decoded["sourceSha256"]);
            let parts=rows(&decoded,"parts")?;let positions=rows(&parts[0],"vertices")?;
            let mut partitions=BTreeMap::new();
            for part in parts{partitions.insert(integer(&part["material"])?,(0usize,rows(part,"indices")?));}
            let mut indices=Vec::new();
            for material in rows(mesh,"faceMaterials")?{
                let (cursor,source)=partitions.get_mut(&integer(material)?).ok_or("fixture actual material partition")?;
                indices.extend_from_slice(&source[*cursor..*cursor+3]);*cursor+=3;
            }
            let proof=verify(&witness,mesh,positions,&indices,&mut b,&c)?;
            assert_eq!(proof["decodedOrientedVolumeAgreement"],true);
            occupied.push(proof["actualOccupiedCells"].as_u64().unwrap());
            indices.swap(1,2);
            assert!(verify(&witness,mesh,positions,&indices,&mut b,&c).is_err());
        }
        assert!(occupied[0]>0&&occupied[1]>0&&occupied[2]>occupied[0]&&occupied[2]>occupied[1]);
        request["scope"]["boolean"]["maximumCells"]=json!(1);
        assert!(super::super::super::apply(&request,&mut b,&c).is_err());
        Ok(())
    }
}
