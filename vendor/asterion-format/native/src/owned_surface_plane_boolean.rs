//! E03 general finite planar boundary arrangements. This is the same
//! exact native mesh/Boolean authority as the rectilinear operation,
//! extended to independently oriented source planes. Construction and
//! independent reopened volume observations remain separate.
use super::{count,domain,edit_receipt,find,id,nonempty,rows,vec,vertex,Budget,Bvh,Domain,Ordering,Point,Result,Triangle,Value};
use super::rectilinear::{exact_digest,hierarchy,inside,role_labels,choices,scope_limit,sources,topology_checked,Op};
use crate::native_geometry::{orientation_2d,RationalPlane,RationalVertex};
use crate::owned_mechanics::interval::{Range,sqrt_range};
use serde_json::json;
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
pub(in crate::owned_surface_edit) const SCHEMA:&str="asterion.native-planar-solid-boolean/1";
#[path="owned_surface_boolean_appearance.rs"]mod appearance;
#[path="owned_surface_boolean_protection.rs"]mod protection;
type Vertex=usize;
type WorldKey=[u64;3];
fn metric_key(p:Point)->WorldKey{p.map(|v|if v==0.{0}else{v.to_bits()})}
fn cross(a:Point,z:Point)->Point{std::array::from_fn(|i|a[(i+1)%3]*z[(i+2)%3]-a[(i+2)%3]*z[(i+1)%3])}
fn sub(a:Point,z:Point)->Point{std::array::from_fn(|i|a[i]-z[i])}
struct Arena{positions:Vec<RationalVertex>,keys:BTreeMap<RationalVertex,Vertex>,maximum:usize}
impl Arena{
    fn with_limit(maximum:usize)->Self{Self{positions:Vec::new(),keys:BTreeMap::new(),maximum}}
    fn intern(&mut self,point:RationalVertex,b:&mut Budget,c:&AtomicBool)->Result<Vertex>{
        let extent=point.resident_bytes()?;
        b.charge(extent.checked_mul(8).ok_or("E_LIMIT: actual rational Boolean exact identity comparison")?,c)?;
        if let Some(&v)=self.keys.get(&point){return Ok(v);}
        if self.positions.len()>=self.maximum{return Err("E_BUDGET: actual retained rational Boolean vertex domain".into());}
        b.reserve(extent.checked_mul(3).and_then(|v|v.checked_add(192)).ok_or("E_LIMIT: actual retained rational vertices")?)?;
        let i=self.positions.len();self.positions.push(point.clone());self.keys.insert(point,i);Ok(i)
    }
    fn add(&mut self,p:Point,b:&mut Budget,c:&AtomicBool)->Result<Vertex>{self.intern(RationalVertex::from_binary64(p,b,c)?,b,c)}
    fn position(&self,v:Vertex,b:&mut Budget,c:&AtomicBool)->Result<Point>{Ok(self.positions[v].presentation(b,c)?.0)}
    fn metric(&self,v:Vertex,tolerance:f64,b:&mut Budget,c:&AtomicBool)->Result<(Point,f64)>{
        let (shown,bounds)=self.positions[v].presentation(b,c)?;
        let rounded=shown.map(|v|f64::from(v as f32));
        let mut squared=Range::exact(0.);
        for (i,p) in rounded.into_iter().enumerate(){
            if !p.is_finite(){return Err("E_RANGE: actual rational solid corner exceeds the portable world domain".into());}
            let [a,z]=bounds[i];
            if a==p&&z==p{continue;}
            if tolerance==0.{return Err("E_UNIDENTIFIED: actual rational intersection needs separately authorized bounded portable projection".into());}
            let difference=Range::interval(a,z).sub(Range::exact(p));
            let max=difference.low.abs().max(difference.high.abs());
            squared=squared.add(Range::exact(max).mul(Range::exact(max)));
        }
        let bound=sqrt_range(squared,b,c)?;
        if !bound.defined||bound.high>tolerance{return Err("E_UNIDENTIFIED: actual rounded solid corner exceeds the signed metric projection tolerance".into());}
        Ok((rounded,bound.high))
    }
}
#[derive(Clone)]
struct Plane{exact:RationalPlane,normal:Point,axis:usize,dominant_positive:bool}
impl Plane{
    fn with(exact:RationalPlane,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let extent=exact.resident_bytes()?;
        b.reserve(extent.checked_add(192).ok_or("E_LIMIT: actual retained rational face plane")?)?;
        let normal=exact.presentation_normal(b,c)?;let(axis,dominant_positive)=exact.dominant();
        Ok(Self{exact,normal,axis,dominant_positive})
    }
    fn side(&self,p:&RationalVertex,b:&mut Budget,c:&AtomicBool)->Result<Ordering>{self.exact.side(p,b,c)}
    fn projected(&self,p:Point,positive:bool)->[f64;2]{
        let i=self.axis;
        [p[(i+1)%3],p[(i+2)%3]*if positive==self.dominant_positive{1.}else{-1.}]
    }
    fn orient(&self,arena:&Arena,tri:[Vertex;3],positive:bool,b:&mut Budget,c:&AtomicBool)->Result<Ordering>{
        let [a,z,q]=tri.map(|v|&arena.positions[v]);
        let result=RationalVertex::orientation(a,z,q,self.axis,b,c)?;
        Ok(if positive==self.dominant_positive{result}else{result.reverse()})
    }
}
#[derive(Clone)]
struct Polygon{plane:usize,positive:bool,vertices:Vec<Vertex>}
struct Cell{faces:Vec<Polygon>}
struct Arrangement{planes:Vec<Plane>,plane_masks:Vec<u8>,cells:Vec<Cell>,probes:Vec<Point>,active_planes:usize,arena:Arena}
fn sources_and_bounds(a:&Domain,z:&Domain,maximum:usize,partition_appearance:bool,b:&mut Budget,c:&AtomicBool)->Result<(Vec<Plane>,Vec<u8>,[Point;2])>{
    let mut planes:Vec<Plane>=Vec::new();let mut masks=Vec::new();
    b.reserve(u64::try_from(maximum)?.checked_mul(96).ok_or("E_LIMIT: admitted actual arbitrary source-plane count")?)?;
    planes.try_reserve_exact(maximum)?;masks.try_reserve_exact(maximum)?;
    let mut min=[f64::INFINITY;3];let mut max=[f64::NEG_INFINITY;3];
    for (triangles,role) in [(&a.triangles,1u8),(&z.triangles,2u8)]{
        for &face in triangles{
            b.charge(96,c)?;
            for p in face{for i in 0..3{
                if f64::from(p[i]as f32)!=p[i]{return Err("E_UNIDENTIFIED: original planar world coordinates are not preserved by conventional GLB".into());}
                min[i]=min[i].min(p[i]);max[i]=max[i].max(p[i]);
            }}
            let source_plane=RationalPlane::from_triangle(face,b,c)?;
            let extent=source_plane.resident_bytes()?;
            b.reserve(extent)?;
            let mut matching=None;
            for (i,p) in planes.iter().enumerate(){
                b.charge(extent.checked_add(p.exact.resident_bytes()?).ok_or("E_LIMIT: exact original face comparison")?,c)?;
                if p.exact==source_plane{matching=Some(i);break;}
            }
            b.release(extent);
            if let Some(i)=matching{masks[i]|=role;}
            else{
                if planes.len()>=maximum{return Err("E_BUDGET: actual original planar Boolean face-plane grants exceeded".into());}
                planes.push(Plane::with(source_plane,b,c)?);masks.push(role);
            }
        }
    }
    if partition_appearance{
        for &face in a.triangles.iter().chain(&z.triangles){
            let face_plane=RationalPlane::from_triangle(face,b,c)?;
            for i in 0..3{
                b.charge(96,c)?;
                let pair=[face[i],face[(i+1)%3]];
                // A proper crease is already split by its adjacent plane.
                // Additional planes are needed only for a remaining planar seam.
                let a=RationalVertex::from_binary64(pair[0],b,c)?;
                let z=RationalVertex::from_binary64(pair[1],b,c)?;
                let mut split=false;
                for p in &planes{
                    if p.exact!=face_plane&&p.side(&a,b,c)?==Ordering::Equal&&p.side(&z,b,c)?==Ordering::Equal{
                        split=true;break;
                    }
                }
                if split{continue;}
                let edge=face_plane.edge_partition(pair,b,c)?;
                let extent=edge.resident_bytes()?;b.reserve(extent)?;
                let mut existing=false;
                for p in &planes{
                    b.charge(extent.checked_add(p.exact.resident_bytes()?).ok_or("E_LIMIT: actual texture seam plane comparison")?,c)?;
                    if p.exact==edge{existing=true;break;}
                }
                b.release(extent);
                if existing{continue;}
                if planes.len()>=maximum{return Err("E_BUDGET: actual original texture seams exceed the planar authority grant".into());}
                planes.push(Plane::with(edge,b,c)?);masks.push(0);
            }
        }
    }
    if (0..3).any(|i|min[i]>=max[i]){return Err("E_GEOMETRY: actual bounded original scene has an empty volume".into());}
    Ok((planes,masks,[min,max]))
}
fn enclosing_box(planes:&mut Vec<Plane>,mask:&mut Vec<u8>,bounds:[Point;2],arena:&mut Arena,
    b:&mut Budget,c:&AtomicBool)->Result<Cell>{
    let [minimum,maximum]=bounds;
    let mut faces=Vec::new();
    for axis in 0..3{for positive in [false,true]{
        let mut p=minimum;
        if positive{p[axis]=maximum[axis];}
        let x=(axis+1)%3;let y=(axis+2)%3;
        let mut a=p;let mut z=p;let mut q=p;
        a[x]=maximum[x];z[x]=maximum[x];z[y]=maximum[y];q[y]=maximum[y];
        let vertices=if positive{[p,a,z,q]}else{[p,q,z,a]};
        let plane=planes.len();planes.push(Plane::with(RationalPlane::axis(axis,p[axis],b,c)?,b,c)?);mask.push(0);
        let mut ids=Vec::new();
        for p in vertices{ids.push(arena.add(p,b,c)?);}
        faces.push(Polygon{plane,positive,vertices:ids});
    }}
    Ok(Cell{faces})
}
fn sides(cell:&Cell,plane:&Plane,arena:&Arena,b:&mut Budget,c:&AtomicBool)->Result<(bool,bool)>{
    let mut low=false;let mut high=false;
    'faces:for face in &cell.faces{for &v in &face.vertices{
        b.charge(12,c)?;
        match plane.side(&arena.positions[v],b,c)?{Ordering::Less=>low=true,Ordering::Greater=>high=true,_=>{}}
        if low&&high{break 'faces;}
    }}
    Ok((low,high))
}
fn clip(face:&Polygon,original:&Plane,plane:&Plane,positive:bool,arena:&mut Arena,b:&mut Budget,c:&AtomicBool)->Result<Option<Polygon>>{
    let retained=if positive{Ordering::Greater}else{Ordering::Less};
    let mut output=Vec::new();output.try_reserve_exact(face.vertices.len()+2)?;
    for (i,&a) in face.vertices.iter().enumerate(){
        b.charge(16,c)?;
        let z=face.vertices[(i+1)%face.vertices.len()];
        let (p,q)=(&arena.positions[a],&arena.positions[z]);
        let x=plane.side(p,b,c)?;let y=plane.side(q,b,c)?;
        if x==retained||x==Ordering::Equal{output.push(a);}
        if (x==Ordering::Less&&y==Ordering::Greater)||(x==Ordering::Greater&&y==Ordering::Less){
            let hit=RationalVertex::cut(p,q,&plane.exact,b,c)?;
            output.push(arena.intern(hit,b,c)?);
        }
    }
    output.dedup();if output.first()==output.last(){output.pop();}
    if output.len()<3{return Ok(None);}
    let mut area=false;
    for i in 1..output.len()-1{
        let tri=[output[0],output[i],output[i+1]];
        if original.orient(arena,tri,face.positive,b,c)?!=Ordering::Equal{area=true;break;}
    }
    Ok(area.then_some(Polygon{plane:face.plane,positive:face.positive,vertices:output}))
}
fn oriented_section(edges:&[(Vertex,Vertex)],plane:&Plane,positive:bool,arena:&Arena,b:&mut Budget,c:&AtomicBool)->Result<Vec<Vertex>>{
    let mut next=BTreeMap::<Vertex,Vertex>::new();let mut previous=BTreeSet::new();
    for &(a,z) in edges{
        b.charge(24,c)?;
        if a==z||next.insert(z,a).is_some()||!previous.insert(a){
            return Err("E_TOPOLOGY: actual convex arrangement section has branching or duplicated seam edges".into());
        }
    }
    let start=*next.keys().next().ok_or("E_GEOMETRY: actual split cell lost its planar seam")?;
    let mut vertices=Vec::new();vertices.try_reserve_exact(edges.len())?;
    let mut visited=BTreeSet::new();let mut cursor=start;
    loop{
        b.charge(8,c)?;
        if !visited.insert(cursor){return Err("E_TOPOLOGY: actual convex cell cut seam is not one ring".into());}
        vertices.push(cursor);
        cursor=*next.get(&cursor).ok_or("E_TOPOLOGY: actual planar split seam is open")?;
        if cursor==start{break;}
    }
    if vertices.len()<3||vertices.len()!=edges.len(){return Err("E_TOPOLOGY: actual planar split lost a source contour".into());}
    let mut signs=BTreeSet::new();
    for i in 0..vertices.len(){
        let trio=[i,(i+1)%vertices.len(),(i+2)%vertices.len()].map(|j|vertices[j]);
        signs.insert(plane.orient(arena,trio,positive,b,c)?);
    }
    if signs.contains(&Ordering::Less)||!signs.contains(&Ordering::Greater){
        return Err("E_TOPOLOGY: actual split closure has reversed or degenerate winding".into());
    }
    Ok(vertices)
}
fn split(cell:&Cell,index:usize,planes:&[Plane],maximum_vertices:usize,arena:&mut Arena,b:&mut Budget,c:&AtomicBool)->Result<(Cell,Cell)>{
    let plane=&planes[index];
    let one=|positive:bool,arena:&mut Arena,b:&mut Budget,c:&AtomicBool|->Result<Cell>{
        let mut faces=Vec::new();let mut edges=Vec::new();
        faces.try_reserve_exact(cell.faces.len()+1)?;
        for face in &cell.faces{
            if let Some(next)=clip(face,&planes[face.plane],plane,positive,arena,b,c)?{
                for i in 0..next.vertices.len(){
                    let a=next.vertices[i];let z=next.vertices[(i+1)%next.vertices.len()];
                    if plane.side(&arena.positions[a],b,c)?==Ordering::Equal&&plane.side(&arena.positions[z],b,c)?==Ordering::Equal{
                        edges.push((a,z));
                    }
                }
                faces.push(next);
            }
        }
        let section=oriented_section(&edges,plane,!positive,arena,b,c)?;
        faces.push(Polygon{plane:index,positive:!positive,vertices:section});
        if faces.iter().any(|f|f.vertices.len()>maximum_vertices){return Err("E_BUDGET: actual general Boolean polygon vertex grant".into());}
        Ok(Cell{faces})
    };
    Ok((one(false,arena,b,c)?,one(true,arena,b,c)?))
}

fn chamber_point(cell:&Cell,planes:&[Plane],arena:&Arena,b:&mut Budget,c:&AtomicBool)->Result<Point>{
    let mut points=BTreeSet::new();
    for face in &cell.faces{for &v in &face.vertices{b.charge(4,c)?;points.insert(v);}}
    if points.len()<4{return Err("E_TOPOLOGY: actual planar arrangement retained a zero-volume chamber".into());}
    let mut p=[0.;3];let factor=1./points.len()as f64;
    for v in points{for (k,value) in arena.position(v,b,c)?.into_iter().enumerate(){p[k]+=value*factor;}}
    let rational=RationalVertex::from_binary64(p,b,c)?;
    for face in &cell.faces{
        // The numeric centroid is only a probe proposal. Exact signs
        // independently prove it lies strictly inside every native plane.
        let expected=if face.positive{Ordering::Less}else{Ordering::Greater};
        if planes[face.plane].side(&rational,b,c)?!=expected{
            return Err("E_UNIDENTIFIED: actual enclosed source cell has no independently verified interior probe".into());
        }
    }
    Ok(p)
}
fn arrange(target:&Domain,cutter:&Domain,scope:&Value,b:&mut Budget,c:&AtomicBool)->Result<Arrangement>{
    let max_planes=scope_limit(scope,"maximumPlanes")?;
    let max_cells=scope_limit(scope,"maximumCells")?;
    let max_vertices=scope_limit(scope,"maximumFaceVertices")?;
    if max_vertices<4{return Err("E_SCOPE: actual finite arrangement must retain enclosing polygon vertices".into());}
    let (mut planes,mut plane_masks,bounds)=sources_and_bounds(target,cutter,max_planes,appearance::read(scope)?.is_some(),b,c)?;
    let active_planes=planes.len();
    let actual_planes=active_planes.checked_add(6).ok_or("E_LIMIT: actual planar splitting count")?;
    b.reserve(u64::try_from(max_cells)?.checked_mul(u64::try_from(actual_planes)?)
        .and_then(|v|v.checked_mul(u64::try_from(max_vertices).ok()?)).and_then(|v|v.checked_mul(128))
        .ok_or("E_LIMIT: simultaneous current next and independent planar arrangement workspace")?)?;
    let maximum=if scope["maximumRationalVertices"].is_null(){
        max_cells.checked_mul(actual_planes).and_then(|v|v.checked_mul(max_vertices)).ok_or("E_LIMIT: actual rational vertex admission")?
    }else{scope_limit(scope,"maximumRationalVertices")?};
    let mut arena=Arena::with_limit(maximum);
    let mut cells=vec![enclosing_box(&mut planes,&mut plane_masks,bounds,&mut arena,b,c)?];
    for index in 0..active_planes{
        let plane=&planes[index];let mut next=Vec::new();next.try_reserve_exact(cells.len().min(max_cells))?;
        for cell in cells{
            let (low,high)=sides(&cell,plane,&arena,b,c)?;
            if low&&high{
                if next.len().checked_add(2).is_none_or(|v|v>max_cells){return Err("E_BUDGET: actual original planar chamber additions exceed their authorization".into());}
                let (a,z)=split(&cell,index,&planes,max_vertices,&mut arena,b,c)?;
                next.push(a);next.push(z);
            }else{
                if (!low&&!high)||next.len()==max_cells{return Err("E_BUDGET: actual planar arrangement chamber admission".into());}
                next.push(cell);
            }
        }
        cells=next;
    }
    let mut probes=Vec::new();probes.try_reserve_exact(cells.len())?;
    for cell in &cells{probes.push(chamber_point(cell,&planes,&arena,b,c)?);}
    Ok(Arrangement{planes,plane_masks,cells,probes,active_planes,arena})
}
#[derive(Clone,Copy)]
struct FaceUse{cell:usize,face:usize}
type FaceUses=BTreeMap<Vec<Vertex>,Vec<FaceUse>>;
fn keyset(p:&Polygon)->Vec<Vertex>{
    let mut keys=p.vertices.clone();keys.sort_unstable();keys
}
fn incident(arrangement:&Arrangement,b:&mut Budget,c:&AtomicBool)->Result<FaceUses>{
    let mut result=FaceUses::new();
    for (cell,candidate) in arrangement.cells.iter().enumerate(){
        for (face,p) in candidate.faces.iter().enumerate(){
            b.charge(u64::try_from(p.vertices.len())?.checked_mul(96).ok_or("E_LIMIT: exact planar face attachment work")?,c)?;
            let incident=result.entry(keyset(p)).or_insert_with(||Vec::with_capacity(2));
            if incident.len()==2{return Err("E_TOPOLOGY: an arrangement face has more than two actual incident volumes".into());}
            incident.push(FaceUse{cell,face});
        }
    }
    Ok(result)
}
fn occupancy(model:&Arrangement,first:&Bvh,second:&Bvh,b:&mut Budget,c:&AtomicBool)->Result<Vec<u8>>{
    let mut out=Vec::new();out.try_reserve_exact(model.probes.len())?;
    for &p in &model.probes{
        b.charge(32,c)?;
        out.push(u8::from(inside(first,p,b,c)?)|u8::from(inside(second,p,b,c)?)<<1);
    }
    Ok(out)
}
fn cell_face(model:&Arrangement,location:FaceUse)->&Polygon{&model.cells[location.cell].faces[location.face]}
fn supports_source_face(model:&Arrangement,face:&Polygon,role:u8,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if face.plane<model.active_planes{return Ok(model.plane_masks[face.plane]&role==role);}
    // The global bounding box is an arrangement convenience, not a
    // permission to create new geometry unsupported by original planes.
    let mut observed=0;
    for i in 0..model.active_planes{
        let plane=&model.planes[i];
        let mut same=true;
        for &v in &face.vertices{if plane.side(&model.arena.positions[v],b,c)?!=Ordering::Equal{same=false;break;}}
        if same{observed|=model.plane_masks[i];}
    }
    Ok(observed&role==role)
}
#[derive(Clone)]
struct BoundaryFace{polygon:Polygon,class:usize,triangles:Vec<[usize;3]>}
fn convex_triangulation(model:&Arrangement,face:&Polygon,b:&mut Budget,c:&AtomicBool)->Result<Vec<[usize;3]>>{
    let plane=&model.planes[face.plane];let n=face.vertices.len();
    let mut ring=(0..n).collect::<Vec<_>>();let mut triangles=Vec::new();triangles.try_reserve_exact(n-2)?;
    let orient=|row:[usize;3],b:&mut Budget,c:&AtomicBool|plane.orient(&model.arena,row.map(|i|face.vertices[i]),face.positive,b,c);
    while ring.len()>3{
        let mut ear=None;
        for i in 0..ring.len(){
            let tri=[ring[(i+ring.len()-1)%ring.len()],ring[i],ring[(i+1)%ring.len()]];
            if orient(tri,b,c)?!=Ordering::Greater{continue;}
            let mut occupied=false;
            for x in ring.iter().copied().filter(|v|!tri.contains(v)){
                let mut inside=true;
                for k in 0..3{
                    if orient([tri[k],tri[(k+1)%3],x],b,c)?==Ordering::Less{inside=false;break;}
                }
                if inside{occupied=true;break;}
            }
            if !occupied{ear=Some((i,tri));break;}
        }
        let (i,triangle)=ear.ok_or("E_TOPOLOGY: actual rational Boolean polygon cannot triangulate without losing its retained seam")?;
        triangles.push(triangle);ring.remove(i);
    }
    let final_face=[ring[0],ring[1],ring[2]];
    if orient(final_face,b,c)?!=Ordering::Greater{
        return Err("E_TOPOLOGY: actual rational source-plane polygon is reversed or degenerate".into());
    }
    triangles.push(final_face);
    Ok(triangles)
}
fn projection_policy(scope:&Value)->Result<f64>{
    if scope["maximumPortableProjectionErrorMetres"].is_null(){return Ok(0.);}
    super::real(&scope["maximumPortableProjectionErrorMetres"]).and_then(|v|{
        if v<0.{Err("E_SCOPE: actual explicitly permitted metric rounding error must be nonnegative".into())}else{Ok(v)}
    })
}
fn boundary(model:&Arrangement,bits:&[u8],op:Op,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<BoundaryFace>>{
    let mut output=Vec::new();output.try_reserve_exact(maximum)?;
    let bound=u64::try_from(maximum)?.checked_mul(128).ok_or("E_LIMIT: actual bounded output polygon extent")?;
    b.reserve(bound)?;
    let incidence=incident(model,b,c)?;
    for (_,uses) in incidence{
        b.charge(32,c)?;
        if let [a,z]=uses.as_slice(){
            let (left,right)=(cell_face(model,*a),cell_face(model,*z));
            if left.plane!=right.plane||left.positive==right.positive{
                return Err("E_TOPOLOGY: exact adjacent arrangement chambers do not share an opposite oriented face".into());
            }
        }else if cell_face(model,uses[0]).plane<model.active_planes{
            return Err("E_TOPOLOGY: nonexterior arrangement boundary lacks its actual adjacent chamber".into());
        }
        let first=bits[uses[0].cell];
        let second=uses.get(1).map_or(0,|v|bits[v.cell]);
        if op.select(first)==op.select(second){continue;}
        let side=if op.select(first){uses[0]}else{uses[1]};
        let p=cell_face(model,side);
        let role=first^second;
        if role==0||!supports_source_face(model,p,role,b,c)?{
            return Err("E_BINDING: an actual new solid boundary did not come from its original native face planes".into());
        }
        if output.len()>=maximum{return Err("E_BUDGET: actual planar Boolean boundary polygon admission".into());}
        let triangles=convex_triangulation(model,p,b,c)?;
        output.push(BoundaryFace{polygon:p.clone(),class:usize::from(role)-1,triangles});
    }
    if output.is_empty(){return Err("E_SCOPE: signed regularized Boolean would remove the actual selected solid".into());}
    Ok(output)
}

fn material_routes(scope:&Value,original:&Value,target:&Value,cutter:&Value,b:&mut Budget,c:&AtomicBool)
    ->Result<([u64;3],Option<appearance::Source>)>{
    if let Some(policy)=appearance::read(scope)?{
        let material=if let Some(index)=policy.cavity_material{
            let record=super::material_row(original,index)?;
            for key in ["texture_rgba","baseTexture","baseColorTexture","emissiveTexture","normalTexture",
                "occlusionTexture","metallicRoughnessTexture","extensions"]{
                if nonempty(&record[key])||nonempty(&record["gltf"][key]){
                    return Err("E_CAPABILITY: an explicitly new Boolean cavity material needs an independent untextured scope".into());
                }
            }
            if nonempty(&record["gltf"]["pbrMetallicRoughness"]["baseColorTexture"])||
                nonempty(&record["gltf"]["pbrMetallicRoughness"]["metallicRoughnessTexture"]){
                return Err("E_CAPABILITY: new cavity material cannot silently replace original texture geometry".into());
            }
            index
        }else{0};
        let n=rows(original,"materials")?.len();
        Ok(([material;3],Some(appearance::Source::load(policy,target,cutter,n,b,c)?)))
    }else{Ok((choices(scope,original,target,cutter,b,c)?,None))}
}
fn render_geometry(target:&Value,model:&Arrangement,skin:&[BoundaryFace],scope:&Value,material:[u64;3],
    retained:Option<&appearance::Source>,max_vertices:usize,
    b:&mut Budget,c:&AtomicBool)->Result<(Value,[usize;3],f64,BTreeSet<WorldKey>)>{
    let names=role_labels(scope)?;let mut rounded=BTreeSet::new();let preserve=protection::granted(scope)?;
    let count=skin.iter().try_fold(0usize,|sum,face|sum.checked_add(face.polygon.vertices.len()).ok_or("E_LIMIT: actual planar render indices"))?;
    if count>max_vertices{return Err("E_BUDGET: actual retained general Boolean mesh extent".into());}
    b.reserve(u64::try_from(count)?.checked_mul(4096).ok_or("E_LIMIT: actual editable planar geometry and provenance allocations")?)?;
    let mut tile=1usize;
    while tile.checked_mul(tile).ok_or("E_LIMIT: actual planar chart dimension")?<skin.len(){
        b.charge(4,c)?;
        tile=tile.checked_mul(2).filter(|v|*v<=1<<18).ok_or("E_LIMIT: safely representable native Boolean atlas")?;
    }
    let(mut coordinates,mut normals,mut uv,mut native,mut tri,mut tri_native,mut weights,mut source_faces,mut labels,
        mut catalog,mut charts,mut address)=(Vec::new(),Vec::new(),Vec::new(),Vec::new(),Vec::new(),Vec::new(),Vec::new(),
        Vec::new(),Vec::new(),Vec::new(),Vec::new(),Vec::new());
    let mut geometry=BTreeMap::<Vertex,u64>::new();
    let mut portable=BTreeMap::<WorldKey,Vertex>::new();
    let mut uv_authority=BTreeMap::<(usize,u64,[u64;2]),u64>::new();let mut uv_ids=Vec::new();
    let max_round=projection_policy(scope)?;
    let mut round=0f64;
    for (i,shell) in skin.iter().enumerate(){
        let poly=&shell.polygon;let plane=&model.planes[poly.plane];
        let normal=plane.normal;
        let length=normal[0].hypot(normal[1]).hypot(normal[2]);
        if !length.is_finite()||length<=0.{return Err("E_NUMERIC: actual outward solid face normal".into());}
        let n=normal.map(|v|if poly.positive{v/length}else{-v/length});
        let authored=retained.map(|source|source.assess(model,shell,b,c)).transpose()?.flatten();
        let start=coordinates.len();let mut chart_points=Vec::new();chart_points.try_reserve_exact(poly.vertices.len())?;
        let mut min=[f64::INFINITY;2];let mut max=[f64::NEG_INFINITY;2];
        for (corner,&v) in poly.vertices.iter().enumerate(){
            b.charge(64,c)?;
            let (p,bound)=model.arena.metric(v,max_round,b,c)?;
            if portable.insert(metric_key(p),v).is_some_and(|earlier|earlier!=v){
                return Err("E_UNIDENTIFIED: distinct exact rational boundary vertices alias at portable precision".into());
            }
            round=round.max(bound);
            if preserve&&bound>0.{rounded.insert(metric_key(p));}
            let q=plane.projected(p,poly.positive);
            for k in 0..2{min[k]=min[k].min(q[k]);max[k]=max[k].max(q[k]);}
            chart_points.push(q);
            let fresh=u64::try_from(geometry.len())?;
            let origin=*geometry.entry(v).or_insert(fresh);
            coordinates.push(p);normals.push(authored.as_ref().map_or_else(
                ||if retained.is_some(){n.map(|v|f64::from(v as f32))}else{n},|frame|frame.normals[corner]));native.push(origin);weights.push(json!([[origin,1.]]));
        }
        let mut chart=Vec::new();chart.try_reserve_exact(chart_points.len())?;
        if let Some(attrs)=&authored{
            for (i,&sample) in attrs.uv.iter().enumerate(){
                chart.push(sample);uv.push(sample);
                let key=(attrs.source,native[start+i],sample.map(|v|if v==0.{0}else{v.to_bits()}));
                let next=u64::try_from(uv_authority.len())?;
                uv_ids.push(*uv_authority.entry(key).or_insert(next));
            }
        }else{
            if (0..2).any(|k|min[k]>=max[k]){return Err("E_UV: actual planar boundary projection has no finite interior atlas".into());}
            for p in chart_points{
                let projected=std::array::from_fn::<_,2,_>(|k|{
                    let cell=if k==0{i%tile}else{i/tile};
                    (cell as f64+0.125+0.75*(p[k]-min[k])/(max[k]-min[k]))/tile as f64
                });
                if projected.into_iter().any(|v|!v.is_finite()||!(0.0..=1.0).contains(&v)){return Err("E_UV: bounded portable planar atlas coordinate".into());}
                let projected=if retained.is_some(){projected.map(|v|f64::from(v as f32))}else{projected};
                chart.push(projected);uv.push(projected);
                let corner=u64::try_from(uv.len())?;
                uv_ids.push(if retained.is_some(){
                    u64::try_from(count)?.checked_add(corner).ok_or("E_LIMIT: generated cavity atlas corner")?
                }else{u64::MAX-corner});
            }
        }
        let first=tri.len();
        for row in &shell.triangles{
            b.charge(24,c)?;
            if orientation_2d(row.map(|j|plane.projected(coordinates[start+j],poly.positive)),b,c)?!=Ordering::Greater{
                return Err("E_UNIDENTIFIED: portable metric rounding reverses or collapses a real rational boundary face".into());
            }
            if orientation_2d(row.map(|j|chart[j].map(|v|f64::from(v as f32))),b,c)?!=authored.as_ref().map_or(Ordering::Greater,|a|a.uv_orientation){
                return Err("E_UV: independently representable output chart triangles must preserve their orientation".into());
            }
            tri.push(row.map(|j|j+start));tri_native.push(row.map(|j|native[j+start]));
            let f=tri.len()-1;source_faces.push([f]);
            labels.push(authored.as_ref().map_or_else(||names[shell.class].to_owned(),|a|a.label.clone()));
            catalog.push(authored.as_ref().map_or(material[shell.class],|a|a.material));
        }
        let last=tri.len();
        charts.push(json!({"firstFace":first,"faceCount":last-first,"sourceFaces":(first..last).collect::<Vec<_>>(),
            "constructedFromOwnedSolidDomains":true}));
        let mut domain=json!({"firstFace":first,"faceCount":last-first,"derivedPlane":poly.plane,
            "outward":poly.positive,"pinnedSourceRoleMask":shell.class+1});
        if retained.is_some(){domain["originalAppearance"]=json!(authored.as_ref().map(appearance::Attributes::witness));}
        address.push(domain);
    }
    let topology=topology_checked(&tri_native,&scope["expectedResultTopology"],b,c)?;
    let mut asset=target.clone();
    for (field,raw) in [("vertices",json!(coordinates)),("normals",json!(normals)),("triangles",json!(tri)),("uv",json!(uv)),
        ("topologyVertices",json!(native)),("topologyFaces",json!(tri_native)),("sourceVertexWeights",json!(weights)),
        ("uvVertices",json!(uv_ids)),("sourceFaces",json!(source_faces)),("faceLabels",json!(labels)),
        ("faceMaterials",json!(catalog)),("uvCharts",json!(charts)),("uvMode",json!("preserve")),("constructedFaceDomains",json!(address))]{
        asset[field]=raw;
    }
    if asset.get("faces").is_some(){asset["faces"]=asset["triangles"].clone();}
    Ok((asset,topology,round,rounded))
}

fn edited_roles<'a>(scope:&Value,requirements:&'a Value,source:&Value,retain_features:bool,b:&mut Budget,c:&AtomicBool)->Result<(usize,&'a Value)>{
    let id=id(source,"id")?;
    let index=find(rows(scope,"regions")?,"component",id,b,c)?;
    let rr=&scope["regions"][index];
    let requirements_rows=rows(requirements,"components")?;
    let key=find(requirements_rows,"component",id,b,c)?;
    let original=&requirements_rows[key];
    if original["connectedComponents"]!=1||original["boundaryLoops"]!=0
        ||!retain_features&&(nonempty(&source["surfaceFeatures"])||
            ["protectedVertices","featureEdges","protectedRegions","contactSurfaces"].iter().any(|k|nonempty(&original[*k]))){
        return Err("E_SCOPE: planar Boolean would rewrite protected or unsupported source boundary topology".into());
    }
    let acquire=|labels:&[Value],b:&mut Budget,c:&AtomicBool|->Result<BTreeSet<String>>{
        let mut result=BTreeSet::new();
        for v in labels{
            let name=v.as_str().filter(|v|!v.is_empty()).ok_or("E_SCOPE: actual native planar boundary label")?;
            b.charge(u64::try_from(name.len())?.checked_add(8).ok_or("E_LIMIT: planar role comparison")?,c)?;
            if !result.contains(name){
                b.reserve(u64::try_from(name.len())?.checked_add(96).ok_or("E_LIMIT: actual planar boundary role")?)?;
                result.insert(name.to_owned());
            }
        }
        Ok(result)
    };
    let grant=rows(rr,"faceLabels")?;
    let distinct=acquire(grant,b,c)?;
    if distinct.len()!=grant.len()||distinct.is_empty()||distinct!=acquire(rows(source,"faceLabels")?,b,c)?{
        return Err("E_SCOPE: actual planar edit needs exact authority for both complete selected source boundaries".into());
    }
    Ok((key,original))
}
pub(in crate::owned_surface_edit) fn apply(original:&Value,request:&Value,requirements:&Value,rig:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let scope=&request["boolean"];
    if scope["schema"]!=SCHEMA||scope["retainInputsInHistory"]!=true||scope["allowOwnedBoundaryRetessellation"]!=true
        ||original["lengthUnit"]!="m"||!rows(original,"joints")?.is_empty()||!rows(rig,"components")?.is_empty()||
        !rows(rig,"jointAnchors")?.is_empty()||!rows(rig,"poses")?.is_empty()||rows(request,"regions")?.len()!=2||!scope["coordinateFrame"].is_null(){
        return Err("E_SCOPE: planar Boolean requires exactly the enrolled independent rigid native solids in their retained metric frame".into());
    }
    for field in ["timeline","animations","motion","poseChannels","semanticBindings"]{if nonempty(&original[field]){
        return Err("E_CAPABILITY: rigid planar Boolean does not rewrite other retained dynamic or indexed semantic authority".into());
    }}
    let (a,z,target,cutter)=sources(original,scope,b,c)?;
    let parts=rows(original,"components")?;
    let protect=protection::granted(scope)?;
    let (ai,target_requirements)=edited_roles(request,requirements,&parts[a],protect,b,c)?;
    let (zi,_)=edited_roles(request,requirements,&parts[z],false,b,c)?;
    let (materials,retained)=material_routes(scope,original,&parts[a],&parts[z],b,c)?;
    let operation=Op::parse(&scope["operation"])?;
    let max_pairs=scope_limit(scope,"maximumPairs")?;
    let actual=arrange(&target,&cutter,scope,b,c)?;
    let original_a=hierarchy(&target,max_pairs,b,c)?;
    let original_z=hierarchy(&cutter,max_pairs,b,c)?;
    let bits=occupancy(&actual,&original_a,&original_z,b,c)?;
    b.release(original_a.resident_bytes());b.release(original_z.resident_bytes());drop((original_a,original_z));
    if bits.iter().all(|v|operation.select(*v)==(*v&1!=0)){
        return Err("E_SCOPE: actual planar Boolean operation does not change the authorized solid".into());
    }
    let skin=boundary(&actual,&bits,operation,scope_limit(scope,"maximumBoundaryPolygons")?,b,c)?;
    let (mut replacement,observed,projection_error,rounded)=render_geometry(&parts[a],&actual,&skin,scope,materials,retained.as_ref(),
        count(&request["maximumInsertedVertices"])?,b,c)?;
    let protected=if protect{
        let authority=protection::authority(target_requirements,&parts[a],b,c)?;
        protection::assign(&parts[a],&mut replacement,&rounded,b,c)?;
        let triangles=rows(&replacement,"triangles")?;
        b.reserve(u64::try_from(triangles.len())?.checked_mul(192).ok_or("E_LIMIT: protected Boolean raw incidence")?)?;
        let indices=triangles.iter().flat_map(|f|f.as_array().into_iter().flatten().cloned()).collect::<Vec<_>>();
        let observed=protection::verify(&parts[a],&replacement,rows(&replacement,"vertices")?,&indices,&authority,&rounded,b,c)?;
        Some((authority,observed))
    }else{None};
    let vertices=rows(&replacement,"vertices")?.len();
    let labels=replacement["faceLabels"].clone();
    let mut witness=json!({"schema":SCHEMA,"scope":scope,"component":scope["component"],"cutter":scope["cutter"],
        "sourceDigests":[exact_digest(&parts[a],b,c)?,exact_digest(&parts[z],b,c)?],
        "actualOriginalPlanes":actual.active_planes,"actualConvexChambers":actual.cells.len(),"actualBoundaryPolygons":skin.len(),
        "maximumPortableProjectionErrorMetres":projection_error,"exactRationalGeometryRetainedByOriginalPlaneWitness":true,
        "expectedTopology":observed});
    if retained.is_some(){witness["retainedOriginalTextureAndNormalPort"]=json!(true);}
    if let Some((enrollment,observed))=protected{
        witness["protectedTargetAuthority"]=enrollment;witness["protectedTargetObservation"]=observed;
    }
    let mut result=original.clone();
    let output=result["components"].as_array_mut().ok_or("E_BINDING: editable planar Boolean component universe")?;
    output[a]=replacement;output.remove(z);
    edit_receipt(&mut result)?;result["extras"]["asterionPlanarSolidBoolean"]=witness.clone();
    let mut changed=requirements.clone();
    let reqs=changed["components"].as_array_mut().ok_or("E_BINDING: exact planar Boolean topology requirements")?;
    if reqs[ai].get("faceLabels").is_some(){reqs[ai]["faceLabels"]=labels;}
    reqs[ai]["solidBoundary"]=json!("alternating-material-nesting");
    reqs[ai]["connectedComponents"]=json!(observed[0]);reqs[ai]["boundaryLoops"]=json!(observed[1]);reqs[ai]["genusSum"]=json!(observed[2]);
    reqs.remove(zi);
    Ok(json!({"asset":result,"changedVertices":0,"insertedVertices":vertices,"surfaceRequirements":changed,"rigRequirements":rig,
        "topologyChanges":[{"component":scope["component"],"operation":scope["operation"],"scope":"exact bounded arrangement of independently oriented original planes",
            "sourceCellCount":actual.cells.len(),"actualBoundaryPolygons":skin.len(),"inputEvidenceRetainedInHistory":true}],
        "solidBooleanWitness":witness,"authority":"pinned-prior-native-surface"}))
}

fn oriented(mut triangle:[WorldKey;3])->[WorldKey;3]{
    let start=(0..3).min_by_key(|i|triangle[*i]).unwrap_or(0);
    triangle.rotate_left(start);triangle
}
pub(in crate::owned_surface_edit) fn verify(witness:&Value,part:&Value,positions:&[Value],indices:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if witness["schema"]!=SCHEMA||part["id"]!=witness["component"]||indices.len()%3!=0{
        return Err("E_BINDING: actual separately decoded planar solid Boolean mesh".into());
    }
    let baseline=b.live_bytes;
    let result=(||->Result<_>{
        let scope=&witness["scope"];let original=&witness["original"];
        let operation=Op::parse(&scope["operation"])?;
        let (a,z,target,cutter)=sources(original,scope,b,c)?;let parts=rows(original,"components")?;
        if witness["sourceDigests"]!=json!([exact_digest(&parts[a],b,c)?,exact_digest(&parts[z],b,c)?]){
            return Err("E_BINDING: independently reopened planar Boolean sources differ from the actual admitted solids".into());
        }
        let max_pairs=scope_limit(scope,"maximumPairs")?;
        let actual=arrange(&target,&cutter,scope,b,c)?;
        let original_a=hierarchy(&target,max_pairs,b,c)?;
        let original_z=hierarchy(&cutter,max_pairs,b,c)?;
        let bits=occupancy(&actual,&original_a,&original_z,b,c)?;
        b.release(original_a.resident_bytes());b.release(original_z.resident_bytes());drop((original_a,original_z));
        let skin=boundary(&actual,&bits,operation,scope_limit(scope,"maximumBoundaryPolygons")?,b,c)?;
        if actual.active_planes!=count(&witness["actualOriginalPlanes"])?||actual.cells.len()!=count(&witness["actualConvexChambers"])?
            ||skin.len()!=count(&witness["actualBoundaryPolygons"])?{
            return Err("E_BINDING: actual independently derived planar arrangement differs from the retained canonical witness".into());
        }
        let (material,retained)=material_routes(scope,original,&parts[a],&parts[z],b,c)?;
        if (witness["retainedOriginalTextureAndNormalPort"]==true)!=retained.is_some(){
            return Err("E_BINDING: original texture/normal authority differs from the reopened witness".into());
        }
        let roles=role_labels(scope)?;let protect=protection::granted(scope)?;let mut rounded=BTreeSet::new();
        let mut wanted=BTreeMap::new();let mut distinct=BTreeMap::new();
        let domains=rows(part,"constructedFaceDomains")?;
        if domains.len()!=skin.len(){return Err("E_BINDING: reopened planar Boolean source patch coverage".into());}
        let uv=rows(part,"uv")?;let normals=rows(part,"normals")?;
        if uv.len()!=positions.len()||normals.len()!=positions.len(){return Err("E_BINDING: complete reopened surface appearance incidence".into());}
        let mut retained_faces=0usize;
        let mut texture_domains=BTreeSet::new();
        let mut n_faces=0usize;let mut error=0f64;
        let tolerance=projection_policy(scope)?;
        for (domain_index,face) in skin.iter().enumerate(){
            let plane=&actual.planes[face.polygon.plane];
            let attributes=retained.as_ref().map(|source|source.assess(&actual,face,b,c)).transpose()?.flatten();
            let first=n_faces;
            let source_witness=attributes.as_ref().map(appearance::Attributes::witness);
            let mut derived_domain=json!({"firstFace":first,"faceCount":face.triangles.len(),"derivedPlane":face.polygon.plane,
                "outward":face.polygon.positive,"pinnedSourceRoleMask":face.class+1});
            if retained.is_some(){derived_domain["originalAppearance"]=json!(source_witness);}
            if domains[domain_index]!=derived_domain{return Err("E_EXPORT: independently derived original face provenance disagrees with the output surface".into());}
            if let Some(attrs)=&attributes{texture_domains.insert(attrs.source);}
            for tri in &face.triangles{
                b.charge(96,c)?;b.reserve(704)?;
                let mut expected=[[0.;3];3];
                for k in 0..3{
                    let v=face.polygon.vertices[tri[k]];
                    let (p,bound)=actual.arena.metric(v,tolerance,b,c)?;
                    if distinct.insert(metric_key(p),v).is_some_and(|earlier|earlier!=v){
                        return Err("E_EXPORT: two exact rational boundary vertices alias in actual decoded output".into());
                    }
                    expected[k]=p;error=error.max(bound);
                    if protect&&bound>0.{rounded.insert(metric_key(p));}
                }
                if orientation_2d(expected.map(|p|plane.projected(p,face.polygon.positive)),b,c)?!=Ordering::Greater{
                    return Err("E_EXPORT: portable world projection changed the independently derived actual orientation".into());
                }
                let triangle=oriented(expected.map(metric_key));
                let retained_values=attributes.as_ref().map(|attrs|std::array::from_fn::<_,3,_>(|k|
                    (metric_key(expected[k]),attrs.uv[tri[k]],attrs.normals[tri[k]])));
                if retained_values.is_some(){retained_faces+=1;}
                let label=attributes.as_ref().map_or(&roles[face.class][..],|attrs|attrs.label.as_str()).to_owned();
                let material=attributes.as_ref().map_or(material[face.class],|attrs|attrs.material);
                if wanted.insert(triangle,(n_faces,label,material,retained_values)).is_some(){return Err("E_TOPOLOGY: independently derived planar Boolean triangles repeat".into());}
                n_faces=n_faces.checked_add(1).ok_or("E_LIMIT: actual planar boundary triangle extent")?;
            }
        }
        if witness["maximumPortableProjectionErrorMetres"].as_f64()!=Some(error){
            return Err("E_EXPORT: independently bounded portable solid projection differs from its retained metric envelope".into());
        }
        let got_labels=rows(part,"faceLabels")?;let got_materials=rows(part,"faceMaterials")?;
        if n_faces!=indices.len()/3||got_labels.len()!=n_faces||got_materials.len()!=n_faces{
            return Err("E_EXPORT: independently decoded planar Boolean triangle coverage is incomplete".into());
        }
        b.reserve(u64::try_from(n_faces)?.checked_mul(96).ok_or("E_LIMIT: decoded planar Boolean triangle domain")?)?;
        let mut raw_indices=Vec::new();raw_indices.try_reserve_exact(n_faces)?;
        for (i,row) in indices.chunks_exact(3).enumerate(){
            b.charge(128,c)?;
            let rendered=[vertex(&row[0],positions.len())?,vertex(&row[1],positions.len())?,vertex(&row[2],positions.len())?];
            let triangle=oriented([metric_key(vec::<3>(&positions[rendered[0]])?),metric_key(vec::<3>(&positions[rendered[1]])?),
                metric_key(vec::<3>(&positions[rendered[2]])?)]);
            let (ordinal,label,material,authored)=wanted.remove(&triangle).ok_or("E_EXPORT: actual decoded triangle is not an oriented original-plane boundary")?;
            if ordinal!=i||got_labels[i].as_str()!=Some(label.as_str())||got_materials[i].as_u64()!=Some(material){
                return Err("E_EXPORT: original-plane Boolean boundary lost its exact face lineage, role or assigned material".into());
            }
            if let Some(authored)=authored{
                for j in rendered{
                    let world=metric_key(vec::<3>(&positions[j])?);
                    let (_,expected_uv,expected_normal)=authored.iter().find(|row|row.0==world).ok_or("E_EXPORT: actual original texture corner lineage")?;
                    if vec::<2>(&uv[j])?!=*expected_uv||vec::<3>(&normals[j])?!=*expected_normal{
                        return Err("E_EXPORT: reopened Boolean boundary changed original interpolated UVs or smooth normals".into());
                    }
                }
            }
            raw_indices.push(rendered);
        }
        if !wanted.is_empty(){return Err("E_EXPORT: actual decoded Boolean misses an independently derived original-plane facet".into());}
        let protected=if protect{
            let before=rows(&witness["originalRequirements"],"components")?;
            let component=id(&parts[a],"id")?;
            let requirement=find(before,"component",component,b,c)?;
            let authority=protection::authority(&before[requirement],&parts[a],b,c)?;
            if authority!=witness["protectedTargetAuthority"]{
                return Err("E_BINDING: Boolean protected target requirement differs from the original native revision".into());
            }
            let proof=protection::verify(&parts[a],part,positions,indices,&authority,&rounded,b,c)?;
            if witness["protectedTargetObservation"]!=proof{
                return Err("E_EXPORT: independent protected target Boolean observation disagrees with source".into());
            }
            proof
        }else{Value::Null};
        let mesh=domain(positions,rows(part,"topologyVertices")?,&raw_indices,0,0,b,c)?;
        let topology=topology_checked(&mesh.topology,&scope["expectedResultTopology"],b,c)?;
        let tree=Bvh::build(n_faces,8,|i|Ok(mesh.triangles[i]),b,c)?;
        let (tested,hits)=tree.surface_intersections(&mesh.identities,max_pairs,1,b,c)?;
        if !hits.is_empty(){return Err("E_EXPORT: actual decoded arbitrary planar solid intersects itself".into());}
        let mut occupied=0usize;
        for (probe,expected) in actual.probes.iter().zip(&bits){
            b.charge(40,c)?;
            let observed=inside(&tree,*probe,b,c)?;
            if observed!=operation.select(*expected){return Err("E_EXPORT: actual decoded planar solid does not agree with an original source chamber".into());}
            occupied+=usize::from(observed);
        }
        Ok(json!({"state":"independently-reopened-planar-solid-boolean","checkedOriginalPlaneCells":actual.cells.len(),
            "checkedDecodedBoundaryPolygons":skin.len(),"actualOccupiedCells":occupied,"checkedOrientedTriangles":n_faces,"testedSurfacePairs":tested,
            "actualTopology":topology,"exactWorldCoordinatesAndOriginalCellParity":error==0.,
            "boundedRationalWorldProjectionAndOriginalCellParity":true,"maximumPortableProjectionErrorMetres":error,
            "independentlyCheckedOriginalAppearanceFaces":retained_faces,"originalAppearanceAtlasDomains":texture_domains.len(),
            "independentlyReopenedProtectedTarget":protected,"sourceDigests":witness["sourceDigests"]}))
    })();
    b.live_bytes=baseline;
    if let Ok(value)=&result{b.reserve(crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;}
    result
}

#[cfg(test)]
mod fixtures{
    use super::*;
    fn tetra(id:&str,role:&str,material:usize,shift:f64)->Value{
        let points=[[shift,0.,0.],[2.+shift,0.,0.],[shift,2.,0.],[shift,0.,2.]];
        let facets=[[0usize,2,1],[0,1,3],[0,3,2],[1,2,3]];
        let mut positions=Vec::new();let mut normals=Vec::new();let mut indexes=Vec::new();let mut native=Vec::new();
        let mut uv=Vec::new();let mut winding=Vec::new();
        for (i,p) in facets.iter().enumerate(){
            let tri=(*p).map(|k|points[k]);
            let normal=cross(sub(tri[1],tri[0]),sub(tri[2],tri[0]));
            let length=normal[0].hypot(normal[1]).hypot(normal[2]);
            normals.extend([normal.map(|v|v/length);3]);
            let x=(i as f64)/8.;
            uv.extend([[x,0.],[x+0.0625,0.],[x,0.4]]);
            native.extend(*p);positions.extend(tri);winding.extend(p.iter().map(|&v|json!([[v,1.]])));
            indexes.push([i*3,i*3+1,i*3+2]);
        }
        let charts=(0..4).map(|i|json!({"firstFace":i,"faceCount":1,"sourceFaces":[i]})).collect::<Vec<_>>();
        json!({"id":id,"vertices":positions,"normals":normals,"triangles":indexes,"topologyVertices":native,"topologyFaces":facets,
            "sourceVertexWeights":winding,"sourceFaces":[[0],[1],[2],[3]],"uvVertices":(0..12).collect::<Vec<_>>(),
            "uv":uv,"uvCharts":charts,"joint_indices":[],"weights":[],"faceLabels":[role,role,role,role],"material":material})
    }
    fn request()->Value{
        json!({"source":{"lengthUnit":"m","joints":[],"materials":[{"id":"a"},{"id":"b"},{"id":"shared"}],
            "components":[tetra("stock","outer",0,0.),tetra("cutter","insert",1,0.5)]},
            "scope":{"schema":"asterion.surface-correction/1","mode":"boolean-planar-solid","maximumInsertedVertices":512,
                "regions":[{"component":"stock","faceLabels":["outer"]},{"component":"cutter","faceLabels":["insert"]}],
                "boolean":{"schema":SCHEMA,"retainInputsInHistory":true,"allowOwnedBoundaryRetessellation":true,
                    "component":"stock","cutter":"cutter","operation":"difference","maximumPlanes":16,"maximumCells":64,
                    "maximumFaceVertices":16,"maximumPairs":12000,"maximumBoundaryPolygons":128,
                    "boundaryRoles":["retained","cut-surface","known-coincident"],"boundaryMaterials":[0,1,2],
                    "expectedResultTopology":{"connectedComponents":1,"boundaryLoops":0,"genusSum":0}}},
            "proposal":null,"rigRequirements":{"components":[],"jointAnchors":[],"poses":[]},
            "surfaceRequirements":{"components":[{"component":"stock","connectedComponents":1,"boundaryLoops":0,"genusSum":0},
            {"component":"cutter","connectedComponents":1,"boundaryLoops":0,"genusSum":0}]}})
    }
    #[test]
    fn actual_nondyadic_solid_intersection_needs_and_observes_an_explicit_portable_error_bound()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);let mut request=request();
        let cutter=&mut request["source"]["components"][1];
        for p in cutter["vertices"].as_array_mut().ok_or("fixture exact rational cutter vertices")?{
            let [x,y,z]=vec::<3>(p)?;
            *p=json!([(x-0.5)*0.5,y*2.,z*2.]);
        }
        request["scope"]["boolean"]["operation"]=json!("intersection");
        assert!(super::super::super::apply(&request,&mut b,&c).is_err());
        request["scope"]["boolean"]["maximumPortableProjectionErrorMetres"]=json!(0.00001);
        let result=super::super::super::apply(&request,&mut b,&c)?;
        let part=&result["asset"]["components"][0];
        let mut witness=result["solidBooleanWitness"].clone();witness["original"]=request["source"].clone();
        let coords=rows(part,"vertices")?;
        let indices=rows(part,"triangles")?.iter().flat_map(|f|f.as_array().unwrap().iter().cloned()).collect::<Vec<_>>();
        let observed=verify(&witness,part,coords,&indices,&mut b,&c)?;
        let error=super::super::real(&observed["maximumPortableProjectionErrorMetres"])?;
        assert!(error>0.&&error<0.00001);
        assert_eq!(observed["boundedRationalWorldProjectionAndOriginalCellParity"],true);
        assert_eq!(observed["exactWorldCoordinatesAndOriginalCellParity"],false);
        witness["maximumPortableProjectionErrorMetres"]=json!(0.0);
        assert!(verify(&witness,part,coords,&indices,&mut b,&c).is_err());
        Ok(())
    }

    #[test]
    fn reopened_boolean_uses_actual_texture_donors_and_rejects_replaced_uvs()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);let mut request=request();
        let texture=|values:[u8;8]|json!({"shape":[1,2,4],"values":values});
        request["source"]["materials"][0]["texture_rgba"]=texture([255,0,10,255,1,6,9,255]);
        request["source"]["materials"][1]["texture_rgba"]=texture([0,5,255,255,66,21,0,255]);
        request["scope"]["boolean"]["operation"]=json!("intersection");
        request["scope"]["boolean"]["preserveBoundaryAppearance"]=json!({
            "schema":"asterion.native-planar-boolean-retained-appearance/1","maximumOriginalFaces":8,
            "maximumPortableUvError":0.00001,"maximumUnitNormalError":0.00001,"coincidentDonor":"target"
        });
        let result=super::super::super::apply(&request,&mut b,&c)?;
        let mesh=&result["asset"]["components"][0];
        let mut witness=result["solidBooleanWitness"].clone();witness["original"]=request["source"].clone();
        let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"media"});
        let encoded=crate::owned_codec::encode(&codec,&json!({"media":result["asset"]}),&mut b,&c)?;
        let reopened=crate::owned_codec::decode(&codec,&json!({"bytes":encoded["bytes"]}),&mut b,&c)?;
        assert_eq!(rows(&reopened["document"],"textures")?.len(),2);
        let partitions=rows(&reopened,"parts")?;let mut part=mesh.clone();
        let positions=rows(&partitions[0],"vertices")?;
        for key in ["uv","normals"]{part[key]=partitions[0][key].clone();}
        let mut groups=BTreeMap::new();
        for row in partitions{
            groups.insert(row["material"].as_u64().ok_or("fixture native donor material")?,(0usize,rows(row,"indices")?));
        }
        let mut indices=Vec::new();
        for id in rows(mesh,"faceMaterials")?{
            let (i,values)=groups.get_mut(&id.as_u64().ok_or("fixture actual material authority")?).ok_or("fixture decoded donor material")?;
            indices.extend_from_slice(&values[*i..*i+3]);*i+=3;
        }
        let observed=verify(&witness,&part,positions,&indices,&mut b,&c)?;
        assert_eq!(observed["originalAppearanceAtlasDomains"],2);
        assert_eq!(count(&observed["independentlyCheckedOriginalAppearanceFaces"])?*3,indices.len());
        let first=vertex(&indices[0],positions.len())?;
        part["uv"][first]=json!([0.75,0.875]);
        assert!(verify(&witness,&part,positions,&indices,&mut b,&c).is_err());
        let mut difference=request;
        difference["scope"]["boolean"]["operation"]=json!("difference");
        assert!(super::super::super::apply(&difference,&mut b,&c).is_err());
        difference["scope"]["boolean"]["preserveBoundaryAppearance"]["cavityMaterial"]=json!(2);
        let result=super::super::super::apply(&difference,&mut b,&c)?;
        assert!(rows(&result["asset"]["components"][0],"faceMaterials")?.contains(&json!(2)));
        Ok(())
    }

    #[test]
    fn protected_surface_subdivision_requires_exact_complete_original_area_and_lineage()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);let mut request=request();
        let scope=&mut request["scope"]["boolean"];
        scope["operation"]=json!("union");
        scope["expectedResultTopology"]["connectedComponents"]=json!(2);
        scope["preserveTargetFeatures"]=json!("asterion.native-planar-boolean-protected-target/1");
        scope["preserveBoundaryAppearance"]=json!({
            "schema":"asterion.native-planar-boolean-retained-appearance/1","maximumOriginalFaces":8,
            "maximumPortableUvError":0.00001,"maximumUnitNormalError":0.00001,"coincidentDonor":"target"
        });
        let mut region=json!({"id":"protected-casing","schema":"asterion.native-planar-boolean-protected-surface/1",
            "faceLabels":["outer"],"allowSubdivision":true});
        request["surfaceRequirements"]["components"][0]["protectedRegions"]=json!([region]);
        let cutter=&mut request["source"]["components"][1];
        for p in cutter["vertices"].as_array_mut().ok_or("fixture distinct protected surface cutter vertices")?{
            let [x,y,z]=vec::<3>(p)?;*p=json!([x,y+3.,z]);
        }
        let result=super::super::super::apply(&request,&mut b,&c)?;
        let witness=&result["solidBooleanWitness"]["protectedTargetObservation"];
        assert_eq!(witness["exactProtectedSurfaceCoverage"],4);
        assert!(count(&witness["protectedOriginalFacetsSubdivided"])? >0);
        region["allowSubdivision"]=json!(false);
        request["surfaceRequirements"]["components"][0]["protectedRegions"]=json!([]);
        request["surfaceRequirements"]["components"][0]["contactSurfaces"]=json!([region]);
        assert!(super::super::super::apply(&request,&mut b,&c).is_err());
        Ok(())
    }

    #[test]
    fn protected_boolean_preserves_actual_native_edge_and_rejects_rewritten_adjacency()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);let mut request=request();
        let scope=&mut request["scope"]["boolean"];
        scope["operation"]=json!("union");
        scope["expectedResultTopology"]["connectedComponents"]=json!(2);
        scope["preserveTargetFeatures"]=json!("asterion.native-planar-boolean-protected-target/1");
        scope["preserveBoundaryAppearance"]=json!({
            "schema":"asterion.native-planar-boolean-retained-appearance/1","maximumOriginalFaces":8,
            "maximumPortableUvError":0.00001,"maximumUnitNormalError":0.00001,"coincidentDonor":"target"
        });
        request["surfaceRequirements"]["components"][0]["featureEdges"]=json!([{"vertices":[0,1],"kind":"hard-edge"}]);
        request["source"]["components"][0]["surfaceFeatures"]=json!([{"vertices":[0,1],"kinds":["hard-edge"]}]);
        request["source"]["components"][1]=tetra("cutter","insert",1,4.);
        let result=super::super::super::apply(&request,&mut b,&c)?;
        let part=&result["asset"]["components"][0];
        let mut witness=result["solidBooleanWitness"].clone();
        witness["original"]=request["source"].clone();witness["originalRequirements"]=request["surfaceRequirements"].clone();
        let positions=rows(part,"vertices")?;
        let raw=rows(part,"triangles")?.iter().flat_map(|f|f.as_array().unwrap().iter().cloned()).collect::<Vec<_>>();
        let inspected=verify(&witness,part,positions,&raw,&mut b,&c)?;
        assert_eq!(inspected["independentlyReopenedProtectedTarget"]["protectedOriginalEdges"],1);
        witness["originalRequirements"]["components"][0]["featureEdges"]=json!([]);
        assert!(verify(&witness,part,positions,&raw,&mut b,&c).is_err());
        request["source"]["components"][1]=tetra("cutter","insert",1,0.5);
        request["scope"]["boolean"]["expectedResultTopology"]["connectedComponents"]=json!(1);
        assert!(super::super::super::apply(&request,&mut b,&c).is_err());
        Ok(())
    }

    #[test]
    fn exact_oblique_original_planes_define_actual_boolean_solid_in_native_and_portable_world()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);let mut request=request();
        for operation in ["difference","intersection","union"]{
            request["scope"]["boolean"]["operation"]=json!(operation);
            let result=super::super::super::apply(&request,&mut b,&c)?;
            let mesh=&result["asset"]["components"][0];
            let mut witness=result["solidBooleanWitness"].clone();witness["original"]=request["source"].clone();
            let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"media"});
            let encoded=crate::owned_codec::encode(&codec,&json!({"media":result["asset"]}),&mut b,&c)?;
            let reopened=crate::owned_codec::decode(&codec,&json!({"bytes":encoded["bytes"]}),&mut b,&c)?;
            let partitions=rows(&reopened,"parts")?;let positions=rows(&partitions[0],"vertices")?;
            let mut group=BTreeMap::new();
            for part in partitions{group.insert(part["material"].as_u64().ok_or("fixture actual material authority")?,
                (0usize,rows(part,"indices")?));}
            let mut indices=Vec::new();
            for material in rows(mesh,"faceMaterials")?{
                let (index,values)=group.get_mut(&material.as_u64().ok_or("fixture retained face material")?).ok_or("fixture matching decoded material")?;
                indices.extend_from_slice(&values[*index..*index+3]);*index+=3;
            }
            let observed=verify(&witness,mesh,positions,&indices,&mut b,&c)?;
            assert_eq!(observed["exactWorldCoordinatesAndOriginalCellParity"],true);
            assert!(count(&observed["checkedDecodedBoundaryPolygons"])? >=4);
            indices.swap(1,2);
            assert!(verify(&witness,mesh,positions,&indices,&mut b,&c).is_err());
        }
        Ok(())
    }
}
