//! Balanced octree placement and a conforming tetrahedral partition.
//! Shared face patches and all incident edge endpoints are interned before
//! tetrahedra are made. Coarse/fine interfaces therefore share actual nodes;
//! hanging coordinates are never treated as disconnected scalar unknowns.
use super::*;
#[derive(Clone,Copy)]pub(super) struct Cell{pub origin:[u32;3],pub width:u32,pub depth:u8,pub children:Option<[usize;8]>}
pub(super) struct Tree{pub cells:Vec<Cell>,pub leaves:Vec<usize>,pub extent:u32,passes:usize}
impl Tree{
    fn split(&mut self,id:usize,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<()> {
        b.charge(16,c)?;let cell=self.cells[id];if cell.children.is_some(){return Ok(());}if cell.depth>=p.depth||cell.width<2{return Err("E_RESOLUTION: octree cannot honor the requested actual cell scale".into());}
        if self.cells.len().checked_add(8).is_none_or(|n|n>p.cells){return Err("E_LIMIT: actual adaptive octree cell budget".into());}
        let half=cell.width/2;let begin=self.cells.len();for child in 0..8{self.cells.push(Cell{origin:std::array::from_fn(|axis|cell.origin[axis]+if child&(1<<axis)!=0{half}else{0}),width:half,depth:cell.depth+1,children:None});}
        self.cells[id].children=Some(std::array::from_fn(|i|begin+i));Ok(())
    }
    pub fn locate(&self,point:Point,b:&mut Budget,c:&AtomicBool)->Result<usize>{
        if point.iter().any(|x|!x.is_finite()||*x<0.||*x>1.){return Err("E_DOMAIN: actual field query outside its retained octree".into());}
        let mut at=0;loop{b.charge(1,c)?;let cell=self.cells[at];let Some(children)=cell.children else{return Ok(at)};let half=cell.width/2;
            let index=(0..3).fold(0usize,|i,axis|i|if point[axis]*self.extent as f64>=(cell.origin[axis]+half)as f64{1<<axis}else{0});at=children[index];}
    }
    fn locate_integer(&self,point:[u32;3],b:&mut Budget,c:&AtomicBool)->Result<usize>{let mut at=0;
        loop{b.charge(1,c)?;let cell=self.cells[at];let Some(children)=cell.children else{return Ok(at)};
            let index=(0..3).fold(0usize,|i,axis|i|if point[axis]>=2*cell.origin[axis]+cell.width{1<<axis}else{0});at=children[index];}
    }
    fn leaf_ids(&self)->Vec<usize>{self.cells.iter().enumerate().filter(|(_,v)|v.children.is_none()).map(|(i,_)|i).collect()}
    pub fn build(samples:&[Sample],target:f64,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if p.cells==0||p.nodes==0||p.tetrahedra==0{return Err("E_LIMIT: retained solids exhausted the remaining adaptive field workspace".into());}
        let extent=1u32.checked_shl(u32::from(p.depth)).ok_or("E_LIMIT: actual octree coordinate extent")?;
        let mut tree=Self{cells:vec![Cell{origin:[0;3],width:extent,depth:0,children:None}],leaves:Vec::new(),extent,passes:0};
        for _ in 0..p.minimum_depth{let ids=tree.leaf_ids();b.charge(tree.cells.len()as u64,c)?;for id in ids{tree.split(id,p,b,c)?;}}
        for sample in samples.iter().filter(|s|!s.heldout){let resolution=target.max(sample.sigma*p.resolution_sigma);
            loop{let id=tree.locate(sample.point,b,c)?;if tree.cells[id].width as f64/extent as f64<=resolution{break;}tree.split(id,p,b,c)?;}
        }
        let mut balanced=false;
        for pass in 0..p.balance{let mut split=BTreeSet::new();let leaves=tree.leaf_ids();b.charge(tree.cells.len()as u64,c)?;
            for id in leaves{let cell=tree.cells[id];for x in -1i64..=1{for y in -1i64..=1{for z in -1i64..=1{
                if x==0&&y==0&&z==0{continue;}b.charge(4,c)?;let direction=[x,y,z];let probe: [i64;3]=std::array::from_fn(|i|2*i64::from(cell.origin[i])+i64::from(cell.width)+direction[i]*(i64::from(cell.width)+1));
                if probe.iter().any(|v|*v<0||*v>=2*i64::from(extent)){continue;}
                let other=tree.locate_integer(probe.map(|v|v as u32),b,c)?;if tree.cells[other].depth+1<cell.depth{split.insert(other);}
            }}}}
            tree.passes=pass+1;if split.is_empty(){balanced=true;break;}for id in split{tree.split(id,p,b,c)?;}
        }
        if !balanced{return Err("E_INCOMPLETE: bounded face/edge/corner octree balance did not converge".into());}tree.leaves=tree.leaf_ids();Ok(tree)
    }
    fn bounds(&self,id:usize)->(Point,Point){let cell=self.cells[id];(cell.origin.map(|v|v as f64/self.extent as f64),std::array::from_fn(|i|(cell.origin[i]+cell.width)as f64/self.extent as f64))}
    pub fn support(&self,point:Point,radius:f64,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<usize>>{
        let mut stack=vec![0];let mut out=Vec::new();while let Some(id)=stack.pop(){b.charge(12,c)?;let(lo,hi)=self.bounds(id);
            if (0..3).any(|i|point[i]+radius<lo[i]||point[i]-radius>hi[i]){continue;}
            if let Some(children)=self.cells[id].children{stack.extend(children);}else{out.push(id);if out.len()>maximum{return Err("E_LIMIT: actual local vector-field splat support".into());}}
        }Ok(out)
    }
    pub fn segment_cells(&self,a:Point,z:Point,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<usize>>{
        let mut stack=vec![0];let mut out=Vec::new();while let Some(id)=stack.pop(){b.charge(32,c)?;let(lo,hi)=self.bounds(id);let(mut start,mut end)=(0f64,1f64);let mut outside=false;
            for axis in 0..3{let delta=z[axis]-a[axis];if delta==0.{if a[axis]<lo[axis]||a[axis]>hi[axis]{outside=true;break;}}
                else{let x=(lo[axis]-a[axis])/delta;let y=(hi[axis]-a[axis])/delta;start=start.max(x.min(y));end=end.min(x.max(y));}}
            if outside||start>end{continue;}if let Some(children)=self.cells[id].children{stack.extend(children);}else{out.push(id);if out.len()>maximum{return Err("E_LIMIT: complete observed free-space ray traversal".into());}}
        }Ok(out)
    }
    pub fn report(&self)->Value{json!({"cells":self.cells.len(),"leaves":self.leaves.len(),"maximumDepth":self.cells.iter().map(|v|v.depth).max(),
        "balancePasses":self.passes,"balance":"two-to-one on faces, edges and corners","placement":"fit observations only; heldout samples do not refine the tree"})}
}

#[derive(Clone,Copy,Eq,PartialEq,Ord,PartialOrd)]struct Patch{axis:usize,plane:u32,u:u32,v:u32,width:u32}
fn face_axes(axis:usize)->[usize;2]{[(axis+1)%3,(axis+2)%3]}
fn patch_point(p:Patch,u:u32,v:u32)->[u32;3]{let mut q=[0;3];q[p.axis]=2*p.plane;let axes=face_axes(p.axis);q[axes[0]]=2*u;q[axes[1]]=2*v;q}
fn line_key(a:[u32;3],z:[u32;3])->Result<(usize,u32,u32)>{let axes=(0..3).filter(|i|a[*i]!=z[*i]).collect::<Vec<_>>();if axes.len()!=1{return Err("E_INVARIANT: actual octree face edge".into());}let axis=axes[0];Ok((axis,a[(axis+1)%3],a[(axis+2)%3]))}
#[derive(Clone)]pub(super) struct Tet{pub nodes:[usize;4],pub gradients:[Point;4],pub volume:f64,pub cell:usize}
pub(super) struct Grid{pub keys:Vec<[u32;3]>,pub points:Vec<Point>,pub tetrahedra:Vec<Tet>,pub by_cell:BTreeMap<usize,Vec<usize>>,pub fixed:Vec<bool>,pub free_cells:Vec<Value>,pub extent:u32}
impl Grid{
    pub fn build(tree:&Tree,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let mut patches=BTreeMap::<Patch,Vec<usize>>::new();
        for &id in &tree.leaves{let cell=tree.cells[id];for axis in 0..3{let uv=face_axes(axis);for side in 0..2{b.charge(16,c)?;
            let plane=cell.origin[axis]+if side==0{0}else{cell.width};let mut finer=false;
            if plane!=0&&plane!=tree.extent{for u in 0..2{for v in 0..2{let mut probe=[0u32;3];probe[axis]=2*plane+if side==0{0}else{1};if side==0{probe[axis]-=1;}
                probe[uv[0]]=2*cell.origin[uv[0]]+if cell.width==1{1}else{(2*u+1)*cell.width/2};probe[uv[1]]=2*cell.origin[uv[1]]+if cell.width==1{1}else{(2*v+1)*cell.width/2};
                let neighbor=tree.locate_integer(probe,b,c)?;finer|=tree.cells[neighbor].depth>cell.depth;
            }}}
            let pieces=if finer{2}else{1};let width=cell.width/pieces;for u in 0..pieces{for v in 0..pieces{
                let patch=Patch{axis,plane,u:cell.origin[uv[0]]+u*width,v:cell.origin[uv[1]]+v*width,width};let owners=patches.entry(patch).or_default();owners.push(id);
                if owners.len()>2{return Err("E_INVARIANT: overlapping octree leaf faces".into());}
            }}
        }}}
        let mut lines=BTreeMap::<(usize,u32,u32),BTreeSet<u32>>::new();
        for patch in patches.keys(){let corners=[patch_point(*patch,patch.u,patch.v),patch_point(*patch,patch.u+patch.width,patch.v),patch_point(*patch,patch.u+patch.width,patch.v+patch.width),patch_point(*patch,patch.u,patch.v+patch.width)];
            for i in 0..4{b.charge(8,c)?;let a=corners[i];let z=corners[(i+1)%4];let key=line_key(a,z)?;let row=lines.entry(key).or_default();row.insert(a[key.0]);row.insert(z[key.0]);}
        }
        let mut grid=Self{keys:Vec::new(),points:Vec::new(),tetrahedra:Vec::new(),by_cell:BTreeMap::new(),fixed:Vec::new(),free_cells:Vec::new(),extent:tree.extent*2};let mut nodes=BTreeMap::new();
        fn node(key:[u32;3],grid:&mut Grid,nodes:&mut BTreeMap<[u32;3],usize>,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<usize>{b.charge(4,c)?;
            if let Some(&id)=nodes.get(&key){return Ok(id);}let id=grid.points.len();if id>=p.nodes{return Err("E_LIMIT: actual conforming Poisson unknowns".into());}
            grid.keys.push(key);grid.points.push(key.map(|v|v as f64/grid.extent as f64));grid.fixed.push(key.iter().any(|v|*v==0||*v==grid.extent));nodes.insert(key,id);Ok(id)}
        for(patch,owners)in &patches{b.charge(1,c)?;
            let boundary=patch.plane==0||patch.plane==tree.extent;if owners.len()!=if boundary{1}else{2}{return Err("E_INVARIANT: nonconforming adaptive face partition".into());}
            let corners=[patch_point(*patch,patch.u,patch.v),patch_point(*patch,patch.u+patch.width,patch.v),patch_point(*patch,patch.u+patch.width,patch.v+patch.width),patch_point(*patch,patch.u,patch.v+patch.width)];
            let mut polygon=Vec::new();for i in 0..4{let a=corners[i];let z=corners[(i+1)%4];let key=line_key(a,z)?;let mut coordinates=lines[&key].range(a[key.0].min(z[key.0])..=a[key.0].max(z[key.0])).copied().collect::<Vec<_>>();
                if a[key.0]>z[key.0]{coordinates.reverse();}coordinates.pop();for coordinate in coordinates{let mut key_point=a;key_point[key.0]=coordinate;polygon.push(node(key_point,&mut grid,&mut nodes,p,b,c)?);}}
            if polygon.len()<4||polygon.len()>16{return Err("E_INVARIANT: unbounded or incomplete balanced face boundary".into());}
            let mut center=patch_point(*patch,patch.u,patch.v);let uv=face_axes(patch.axis);center[uv[0]]+=patch.width;center[uv[1]]+=patch.width;let center=node(center,&mut grid,&mut nodes,p,b,c)?;
            for &owner in owners{let cell=tree.cells[owner];let center_cell=node(std::array::from_fn(|i|2*cell.origin[i]+cell.width),&mut grid,&mut nodes,p,b,c)?;
                for i in 0..polygon.len(){b.charge(64,c)?;if grid.tetrahedra.len()>=p.tetrahedra{return Err("E_LIMIT: actual conforming Poisson tetrahedra".into());}
                    let mut ids=[center_cell,center,polygon[i],polygon[(i+1)%polygon.len()]];let point=ids.map(|id|grid.points[id]);let a=sub(point[1],point[0]);let mut z=sub(point[2],point[0]);let mut d=sub(point[3],point[0]);
                    let mut det=dot(a,cross(z,d));if det<0.{ids.swap(2,3);std::mem::swap(&mut z,&mut d);det=-det;}
                    if !det.is_finite()||det<=0.{return Err("E_GEOMETRY: degenerate actual octree element".into());}
                    let g1=scale(cross(z,d),1./det);let g2=scale(cross(d,a),1./det);let g3=scale(cross(a,z),1./det);let g0=scale(add(add(g1,g2),g3),-1.);
                    let index=grid.tetrahedra.len();grid.tetrahedra.push(Tet{nodes:ids,gradients:[g0,g1,g2,g3],volume:det/6.,cell:owner});grid.by_cell.entry(owner).or_default().push(index);
                }
            }
        }
        // The actual tetrahedron volumes must partition every leaf, rather
        // than merely share a matching metadata face key.
        for &cell in &tree.leaves{let actual=grid.by_cell.get(&cell).ok_or("E_INVARIANT: empty leaf finite-element partition")?;
            let volume=actual.iter().map(|i|grid.tetrahedra[*i].volume).sum::<f64>();let h=tree.cells[cell].width as f64/tree.extent as f64;b.charge(actual.len()as u64,c)?;
            if (volume-h*h*h).abs()>p.barycentric*h*h*h{return Err("E_INVARIANT: adaptive finite elements do not partition their actual leaf".into());}}
        Ok(grid)
    }
    pub fn locate(&self,tree:&Tree,point:Point,tolerance:f64,b:&mut Budget,c:&AtomicBool)->Result<(usize,[f64;4])>{
        let cell=tree.locate(point,b,c)?;let candidates=self.by_cell.get(&cell).ok_or("E_INVARIANT: actual Poisson cell elements")?;
        for &index in candidates{b.charge(24,c)?;let tet=&self.tetrahedra[index];let delta=sub(point,self.points[tet.nodes[0]]);let mut phi=[0.;4];for i in 1..4{phi[i]=dot(tet.gradients[i],delta);}phi[0]=1.-phi[1]-phi[2]-phi[3];
            if phi.iter().all(|v|v.is_finite()&&*v>=-tolerance&&*v<=1.+tolerance){for v in &mut phi{*v=v.clamp(0.,1.);}let sum=phi.iter().sum::<f64>();for v in &mut phi{*v/=sum;}return Ok((index,phi));}
        }Err("E_NUMERIC: source sample could not be located in the conforming field".into())
    }
    pub fn constrain_free_space(&mut self,tree:&Tree,rays:&[Ray],p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<()>{
        let mut visited=BTreeSet::new();for ray in rays.iter().filter(|v|!v.heldout){let cells=tree.segment_cells(ray.origin,ray.end,p.free_cells,b,c)?;
            for &cell in &cells{if visited.insert(cell){if visited.len()>p.free_cells{return Err("E_LIMIT: complete conservative free-space cell set".into());}
                for &element in self.by_cell.get(&cell).ok_or("E_INVARIANT: observed free-space elements")?{b.charge(4,c)?;for node in self.tetrahedra[element].nodes{self.fixed[node]=true;}}}}
            self.free_cells.push(json!({"source":ray.source,"pixel":ray.pixel,"cellCount":cells.len(),"constraint":"zero potential throughout every intersected finite element; conservative spatial extent; exact fixed-node set retained with field"}));
        }Ok(())
    }
}
