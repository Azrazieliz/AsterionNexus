//! Enroll a skin on actual imported unskinned geometry using independent
//! source rig/surface correspondence. The donor provides observed joint
//! locations, hierarchy and skin fields. Proportion-changed surfaces can
//! reuse that field after an exact axis fit or reciprocal local projection;
//! neither establishes independently measured target anatomy.
use super::*;

const EPS:f64=32.*f32::EPSILON as f64;
type Weights=BTreeMap<usize,f64>;
#[derive(Clone,Copy)]struct Box3{lo:Vec3,hi:Vec3}
impl Box3{
    fn empty()->Self{Self{lo:[f64::INFINITY;3],hi:[f64::NEG_INFINITY;3]}}
    fn include(&mut self,p:Vec3){for i in 0..3{self.lo[i]=self.lo[i].min(p[i]);self.hi[i]=self.hi[i].max(p[i]);}}
    fn merge(&mut self,z:Self){self.include(z.lo);self.include(z.hi);}
    fn centre(self)->Vec3{scale(add(self.lo,self.hi),0.5)}
    fn span(self)->f64{norm(sub(self.hi,self.lo))}
    fn near(self,p:Vec3)->bool{(0..3).all(|i|p[i]>=self.lo[i]-EPS&&p[i]<=self.hi[i]+EPS)}
    fn normalize(self,p:Vec3)->Vec3{scale(sub(p,self.centre()),1./self.span())}
    fn distance(self,p:Vec3)->f64{
        norm(std::array::from_fn(|i|(self.lo[i]-p[i]).max(p[i]-self.hi[i]).max(0.)))
    }
}
fn point(m:Matrix,p:Vec3)->Vec3{std::array::from_fn(|r|m[r][3]+(0..3).map(|k|m[r][k]*p[k]).sum::<f64>())}
struct Part{node:usize,mesh:usize,primitive:usize,points:Vec<Vec3>,triangles:Vec<[usize;3]>,skin:Option<Vec<Weights>>}
struct Surface{scene:usize,world:Vec<Matrix>,parts:Vec<Part>,bounds:Box3}
fn surface(doc:&gltf::Document,bin:&[u8],donor:Option<&Rig>,b:&mut Numeric,c:&AtomicBool)->Result<Surface>{
    let scene=doc.default_scene().or_else(||if doc.scenes().len()==1{doc.scenes().next()}else{None}).ok_or("E_SCOPE: one original active rig enrollment scene")?;
    let n=doc.nodes().len();b.reserve(n as u64*256)?;
    let mut world=vec![identity();n];let mut seen=BTreeSet::new();let mut pending=scene.nodes().map(|n|(n,identity())).collect::<Vec<_>>();
    let mut out=Surface{scene:scene.index(),world:Vec::new(),parts:Vec::new(),bounds:Box3::empty()};
    while let Some((node,parent))=pending.pop(){
        b.charge(256,c)?;let i=node.index();if !seen.insert(i){return Err("E_TOPOLOGY: repeated original scene node".into());}
        let local=ordinary_matrix(node.transform().matrix());world[i]=mul(parent,local);
        pending.extend(node.children().map(|v|(v,world[i])));
        let Some(mesh)=node.mesh()else{continue};
        if donor.is_some()!=node.skin().is_some(){return Err("E_EVIDENCE: exact complete source skin / unskinned target mesh scope required".into());}
        let palette=if let Some(source)=donor{
            Some(node.skin().unwrap().joints().map(|j|source.joint_index[j.index()].ok_or("E_BINDING: actual source skin palette")).collect::<std::result::Result<Vec<_>,_>>()?)
        }else{None};
        for primitive in mesh.primitives(){
            // The skin belongs to the original base/bind POSITION rows.
            // glTF morph deltas are applied before skinning. They remain
            // untouched when a source-supported skin is added; they are
            // not reinterpreted as base vertices or as joint observations.
            if primitive.mode()!=gltf::mesh::Mode::Triangles{return Err("E_CAPABILITY: surface rig enrollment needs actual base rest triangles".into());}
            let reader=primitive.reader(|v|if v.index()==0{Some(bin)}else{None});
            let positions=reader.read_positions().ok_or("E_EVIDENCE: original mesh positions")?;let count=positions.len();
            b.reserve((count as u64).checked_mul(96).ok_or("E_LIMIT: original geometric correspondence workset")?)?;
            let points=positions.map(|v|point(world[i],v.map(f64::from))).collect::<Vec<_>>();
            for &p in &points{b.charge(32,c)?;if p.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: original surface point".into());}out.bounds.include(p);}
            let index_count=primitive.indices().map_or(count,|v|v.count());
            b.reserve((index_count as u64).checked_mul(16).ok_or("E_LIMIT: original triangle incidence")?)?;
            let indices=reader.read_indices().map(|v|v.into_u32().map(|v|v as usize).collect::<Vec<_>>()).unwrap_or_else(||(0..count).collect());
            if indices.len()%3!=0||indices.iter().any(|&v|v>=count){return Err("E_TOPOLOGY: original triangle indices".into());}
            let triangles=indices.chunks_exact(3).map(|r|[r[0],r[1],r[2]]).collect::<Vec<_>>();
            let skin=if let Some(palette)=palette.as_ref(){
                let sets=primitive.attributes().filter_map(|(s,_)|if let gltf::Semantic::Joints(k)=s{Some(k)}else{None}).collect::<BTreeSet<_>>();
                let weighted=primitive.attributes().filter_map(|(s,_)|if let gltf::Semantic::Weights(k)=s{Some(k)}else{None}).collect::<BTreeSet<_>>();
                if sets.is_empty()||sets!=weighted{return Err("E_EVIDENCE: exact paired original skin attributes".into());}
                b.reserve((count as u64).checked_mul(sets.len()as u64).and_then(|v|v.checked_mul(256)).ok_or("E_LIMIT: complete donor skin field")?)?;
                let mut weights=vec![Weights::new();count];
                for set in sets{
                    let joints=reader.read_joints(set).ok_or("E_BINDING: original joints")?.into_u16();
                    let values=reader.read_weights(set).ok_or("E_BINDING: original skin weights")?.into_f32();
                    if joints.len()!=count||values.len()!=count{return Err("E_SHAPE: actual source skin vertex incidence".into());}
                    for (i,(j,w))in joints.zip(values).enumerate(){b.charge(64,c)?;
                        for (j,w)in j.into_iter().zip(w){if !w.is_finite()||w<0.{return Err("E_NUMERIC: original nonnegative skin weights".into());}
                            if w>0.{let j=*palette.get(j as usize).ok_or("E_BINDING: actual source joint ordinal")?;*weights[i].entry(j).or_default()+=f64::from(w);}
                        }
                    }
                }
                for w in &mut weights{let sum=w.values().sum::<f64>();if !sum.is_finite()||(sum-1.).abs()>EPS{return Err("E_EVIDENCE: actual donor skin weights are not normalized".into());}for v in w.values_mut(){*v/=sum;}}
                Some(weights)
            }else{
                if primitive.attributes().any(|(s,_)|matches!(s,gltf::Semantic::Joints(_)|gltf::Semantic::Weights(_))){return Err("E_BINDING: target contains unbound skin attributes".into());}None
            };
            out.parts.push(Part{node:i,mesh:mesh.index(),primitive:primitive.index(),points,triangles,skin});
        }
    }
    out.world=world;
    if out.parts.is_empty()||!out.bounds.span().is_finite()||out.bounds.span()==0.{return Err("E_EVIDENCE: actual complete source surface extent".into());}
    Ok(out)
}

#[derive(Clone)]struct Triangle{points:[Vec3;3],weights:[Weights;3],bounds:Box3}
impl Triangle{
    fn normal(&self)->Vec3{cross(sub(self.points[1],self.points[0]),sub(self.points[2],self.points[0]))}
    fn extent(&self)->f64{(0..3).map(|i|norm(sub(self.points[i],self.points[(i+1)%3]))).fold(0.,f64::max)}
    fn closest(&self,p:Vec3)->Option<([f64;3],Vec3,f64)>{
        // Independent closest point on the *actual* source face, including
        // boundary segments. The interpolation always uses a nonnegative
        // barycentric partition, never an extrapolated nearest-bone vote.
        let [a,z,w]=self.points;let u=sub(z,a);let v=sub(w,a);let q=sub(p,a);
        let uu=dot(u,u);let uv=dot(u,v);let vv=dot(v,v);let det=uu*vv-uv*uv;
        if det<=0.||!det.is_finite(){return None;}
        let beta=(dot(q,u)*vv-dot(q,v)*uv)/det;let gamma=(dot(q,v)*uu-dot(q,u)*uv)/det;
        let alpha=1.-beta-gamma;
        if [alpha,beta,gamma].iter().all(|v|v.is_finite()&&*v>=0.){
            let hit=add(add(scale(a,alpha),scale(z,beta)),scale(w,gamma));
            return Some(([alpha,beta,gamma],hit,norm(sub(p,hit))));
        }
        let mut best=None::<([f64;3],Vec3,f64)>;
        for i in 0..3{let j=(i+1)%3;let a=self.points[i];let d=sub(self.points[j],a);let n=dot(d,d);
            if n<=0.||!n.is_finite(){continue;}
            let t=(dot(sub(p,a),d)/n).clamp(0.,1.);let hit=add(a,scale(d,t));let distance=norm(sub(p,hit));
            if distance.is_finite()&&best.is_none_or(|v|distance<v.2){let mut coefficients=[0.;3];coefficients[i]=1.-t;coefficients[j]=t;
                best=Some((coefficients,hit,distance));}
        }best
    }
    fn sample(&self,p:Vec3)->Option<Weights>{
        let [a,z,w]=self.points;let u=sub(z,a);let v=sub(w,a);let q=sub(p,a);
        let uu=dot(u,u);let uv=dot(u,v);let vv=dot(v,v);let det=uu*vv-uv*uv;
        if det<=0.||!det.is_finite(){return None;}
        let beta=(dot(q,u)*vv-dot(q,v)*uv)/det;let gamma=(dot(q,v)*uu-dot(q,u)*uv)/det;
        let alpha=1.-beta-gamma;let coefficients=[alpha,beta,gamma];
        if coefficients.iter().any(|v|!v.is_finite()||*v< -EPS||*v>1.+EPS){return None;}
        let reconstructed=add(add(scale(a,alpha),scale(z,beta)),scale(w,gamma));
        if norm(sub(reconstructed,p))>EPS{return None;}
        let mut weights=Weights::new();for (coefficient,field)in coefficients.into_iter().zip(&self.weights){
            for (&j,&value)in field{*weights.entry(j).or_default()+=coefficient.max(0.)*value;}
        }
        weights.retain(|_,v|*v>0.);let sum=weights.values().sum::<f64>();if sum<=0.||!sum.is_finite(){return None;}
        for v in weights.values_mut(){*v/=sum;}
        Some(weights)
    }
}
enum Tree{Leaf(Box3,Vec<usize>),Branch(Box3,Box<Tree>,Box<Tree>)}
impl Tree{
    fn build(mut ids:Vec<usize>,triangles:&[Triangle],b:&mut Numeric,c:&AtomicBool)->Result<Self>{
        b.charge((ids.len()as u64).checked_mul(96).ok_or("E_LIMIT: actual donor spatial tree")?,c)?;
        let mut bounds=Box3::empty();for &i in &ids{bounds.merge(triangles[i].bounds);}
        if ids.len()<=8{return Ok(Self::Leaf(bounds,ids));}
        let axis=(0..3).max_by(|&a,&z|(bounds.hi[a]-bounds.lo[a]).total_cmp(&(bounds.hi[z]-bounds.lo[z]))).unwrap();
        let mid=ids.len()/2;ids.select_nth_unstable_by(mid,|&a,&z|triangles[a].bounds.centre()[axis].total_cmp(&triangles[z].bounds.centre()[axis]));
        let right=ids.split_off(mid);Ok(Self::Branch(bounds,Box::new(Self::build(ids,triangles,b,c)?),Box::new(Self::build(right,triangles,b,c)?)))
    }
    fn query(&self,p:Vec3,triangles:&[Triangle],result:&mut Option<Weights>,b:&mut Numeric,c:&AtomicBool)->Result<()>{
        b.charge(32,c)?;match self{
            Self::Leaf(bounds,ids)=>if bounds.near(p){for &i in ids{
                let tri=&triangles[i];b.charge(64,c)?;if !tri.bounds.near(p){continue;}
                let influences=tri.weights.iter().map(|w|w.len()as u64).sum::<u64>();
                b.charge(influences.checked_mul(48).and_then(|v|v.checked_add(192)).ok_or("E_LIMIT: actual donor influence query")?,c)?;
                if let Some(w)=tri.sample(p){if let Some(existing)=result.as_ref(){if discrepancy(existing,&w)>EPS{return Err("E_EVIDENCE: coincident donor skin fields disagree at actual target surface".into());}}
                    else{*result=Some(w);}}
            }},
            Self::Branch(bounds,a,z)=>if bounds.near(p){a.query(p,triangles,result,b,c)?;z.query(p,triangles,result,b,c)?;},
        }Ok(())
    }
    fn bounds(&self)->Box3{match self{Self::Leaf(bounds,_)|Self::Branch(bounds,..)=>*bounds}}
    fn nearest(&self,p:Vec3,normal:Vec3,triangles:&[Triangle],weighted:bool,result:&mut Nearest,b:&mut Numeric,c:&AtomicBool)->Result<()>{
        b.charge(32,c)?;
        if result.hit.is_some_and(|h|self.bounds().distance(p)>h.distance+EPS){return Ok(());}
        match self{
            Self::Leaf(_,ids)=>for &i in ids{
                let face=&triangles[i];b.charge(192,c)?;
                if result.hit.is_some_and(|h|face.bounds.distance(p)>h.distance+EPS){continue;}
                let Some((weights,point,distance))=face.closest(p)else{continue;};
                if !distance.is_finite(){continue;}
                let hit=Hit{face:i,coefficients:weights,point,distance};
                if result.hit.is_none_or(|h|distance<h.distance-EPS){result.hit=Some(hit);result.conflict=false;continue;}
                let old=result.hit.unwrap();
                if (old.distance-distance).abs()>EPS{continue;}
                if weighted{
                    let influences=face.weights.iter().chain(&triangles[old.face].weights).map(|w|w.len()as u64).sum::<u64>();
                    b.charge(influences.checked_mul(48).ok_or("E_LIMIT: actual competing donor skin influences")?,c)?;
                    if discrepancy(&hit.weights(triangles),&old.weights(triangles))>EPS*4.{result.conflict=true;}
                }
                // Shared mesh edges can give several equally close samples.
                // Keep an actual facing face where the field agrees, never
                // settle a competing skin field by triangle ordinal.
                let facing=dot(face.normal(),normal)>0.;let previous=dot(triangles[old.face].normal(),normal)>0.;
                if (facing&&!previous)||(facing==previous&&distance<old.distance){result.hit=Some(hit);}
            },
            Self::Branch(_,a,z)=>{
                let (first,second)=if a.bounds().distance(p)<=z.bounds().distance(p){(a,z)}else{(z,a)};
                first.nearest(p,normal,triangles,weighted,result,b,c)?;
                second.nearest(p,normal,triangles,weighted,result,b,c)?;
            }
        }Ok(())
    }
}
#[derive(Clone,Copy)]struct Hit{face:usize,coefficients:[f64;3],point:Vec3,distance:f64}
impl Hit{
    fn weights(self,triangles:&[Triangle])->Weights{
        let row=&triangles[self.face].weights;let mut result=blend([&row[0],&row[1],&row[2]],self.coefficients);
        result.retain(|_,w|*w>0.);let sum=result.values().sum::<f64>();
        if sum.is_finite()&&sum>0.{for w in result.values_mut(){*w/=sum;}}
        result
    }
}
#[derive(Default)]struct Nearest{hit:Option<Hit>,conflict:bool}
fn discrepancy(a:&Weights,z:&Weights)->f64{a.iter().map(|(i,w)|(w-z.get(i).copied().unwrap_or(0.)).abs()).sum::<f64>()+
    z.iter().filter(|(i,_)|!a.contains_key(i)).map(|(_,w)|w.abs()).sum::<f64>()}
fn blend(rows:[&Weights;3],coefficient:[f64;3])->Weights{
    let mut result=Weights::new();for (w,scale)in rows.into_iter().zip(coefficient){for (&j,&v)in w{*result.entry(j).or_default()+=v*scale;}}result
}
fn query(tree:&Tree,p:Vec3,triangles:&[Triangle],b:&mut Numeric,c:&AtomicBool)->Result<Option<Weights>>{
    let mut result=None;tree.query(p,triangles,&mut result,b,c)?;Ok(result)
}

#[derive(Clone,Copy)]struct Alignment{scale:Vec3,translation:Vec3,axis_fitted:bool,rotation:[Vec3;3],source_anchor:Vec3,target_anchor:Vec3,oriented:bool}
impl Alignment{
    fn new(source:Box3,target:Box3,axis_fitted:bool)->Option<Self>{
        let uniform=target.span()/source.span();
        if !uniform.is_finite()||uniform<=0.{return None;}
        let mut scale=[uniform;3];
        if axis_fitted{
            for i in 0..3{
                let a=source.hi[i]-source.lo[i];let z=target.hi[i]-target.lo[i];
                let flat_a=a<=EPS*source.span();let flat_z=z<=EPS*target.span();
                if flat_a!=flat_z{return None;}
                if !flat_a{scale[i]=z/a;}
            }
        }
        if scale.iter().any(|v|!v.is_finite()||*v<=0.){return None;}
        let a=source.centre();let z=target.centre();
        let translation=std::array::from_fn(|i|z[i]-a[i]*scale[i]);
        translation.iter().all(|v|v.is_finite()).then_some(Self{scale,translation,axis_fitted,rotation:[[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]],source_anchor:a,target_anchor:z,oriented:false})
    }
    fn normalized(self,p:Vec3,source:Box3,target:Box3)->Vec3{
        // Subtract the actual source frame before applying scale; an
        // irrelevant large target world origin must not destroy precision.
        if !self.oriented{let relative=sub(p,source.centre());return std::array::from_fn(|i|relative[i]*self.scale[i]/target.span());}
        let local=sub(p,self.source_anchor);let mapped=self.rotation.iter().zip(local).enumerate().fold(ZERO,|sum,(k,(&axis,v))|add(sum,scale(axis,v*self.scale[k])));
        scale(add(mapped,sub(self.target_anchor,target.centre())),1./target.span())
    }
    fn matrix(self)->Matrix{
        if !self.oriented{return reconstruct(self.translation,QID,self.scale);}
        let mut m=identity();for row in 0..3{for col in 0..3{m[row][col]=self.rotation[col][row]*self.scale[col];}m[row][3]=self.translation[row];}m
    }
}
fn triangles(surface:&Surface,normalize:impl Fn(Vec3)->Vec3,b:&mut Numeric,c:&AtomicBool)->Result<Vec<Triangle>>{
    let mut result=Vec::new();
    for part in &surface.parts{
        for &face in &part.triangles{
            b.charge(128,c)?;let p=face.map(|i|normalize(part.points[i]));
            if norm(cross(sub(p[1],p[0]),sub(p[2],p[0])))==0.{continue;}
            let mut bounds=Box3::empty();for &x in &p{bounds.include(x);}
            let row=face.map(|i|part.skin.as_ref().map(|w|w[i].clone()).unwrap_or_default());
            let memory=row.iter().map(|w|w.len()as u64*64).sum::<u64>();
            b.reserve(memory.checked_add(384).ok_or("E_LIMIT: actual triangular surface field")?)?;
            result.push(Triangle{points:p,weights:row,bounds});
        }
    }
    Ok(result)
}
fn tree(triangles:&[Triangle],b:&mut Numeric,c:&AtomicBool)->Result<Tree>{
    if triangles.is_empty(){return Err("E_EVIDENCE: original surface has no nondegenerate triangles".into());}
    b.reserve((triangles.len()as u64).checked_mul(256).ok_or("E_LIMIT: actual surface spatial tree")?)?;
    Tree::build((0..triangles.len()).collect(),triangles,b,c)
}
#[derive(Default)]struct SurfaceWitness{vertices:usize,heldout:usize,reverse:usize,max_distance:f64,max_reciprocal:f64,max_field_error:f64,max_baseline_error:f64}
struct Field{rows:Vec<Vec<Weights>>,witness:SurfaceWitness,alignment:Alignment,projected:bool}
impl Field{
    fn live_bytes(&self)->Result<u64>{
        self.rows.iter().flatten().try_fold(0u64,|size,w|size.checked_add((w.len()as u64).checked_mul(64)?.checked_add(64)?))
            .ok_or_else(||"E_LIMIT: retained donor field memory".into())
    }
}
/// Reciprocal support in both observed meshes. Distance is compared against
/// the actual local face/incident edge extent, not the overall object or an
/// arbitrary nearest-bone radius. A contrary facing face, competing skin
/// field or excessive sideways round-trip cannot silently attach a limb.
fn project(p:Vec3,normal:Vec3,local_extent:f64,destination:&[Triangle],to:&Tree,source:&[Triangle],from:&Tree,
    destination_weighted:bool,source_weighted:bool,witness:&mut SurfaceWitness,b:&mut Numeric,c:&AtomicBool)->Result<Option<Hit>>{
    if local_extent<=0.||norm(normal)<=0.{return Ok(None);}
    let mut nearest=Nearest::default();to.nearest(p,normal,destination,destination_weighted,&mut nearest,b,c)?;
    let Some(hit)=nearest.hit else{return Ok(None)};
    let face=&destination[hit.face];
    if nearest.conflict||dot(face.normal(),normal)<=0.||hit.distance>local_extent.min(face.extent())+EPS{return Ok(None);}
    let mut reverse=Nearest::default();from.nearest(hit.point,face.normal(),source,source_weighted,&mut reverse,b,c)?;
    let Some(back)=reverse.hit else{return Ok(None)};let round_trip=norm(sub(back.point,p));
    if reverse.conflict||dot(source[back.face].normal(),face.normal())<=0.||
        round_trip>hit.distance+EPS*8.||back.distance>local_extent.min(face.extent())+EPS{return Ok(None);}
    witness.max_distance=witness.max_distance.max(hit.distance);witness.max_reciprocal=witness.max_reciprocal.max(round_trip);
    Ok(Some(hit))
}
/// A serialized independently oriented receiver has binary32 coordinates.
/// Qualify geometric distance in the normalized source chart, not a
/// tessellation-sensitive barycentric coefficient epsilon on thin faces.
/// Competing nearby source skin fields still have to agree.
fn exact_oriented_sample(p:Vec3,normal:Vec3,donor:&[Triangle],tree:&Tree,witness:&mut SurfaceWitness,b:&mut Numeric,c:&AtomicBool)->Result<Option<Weights>>{
    let mut nearest=Nearest::default();tree.nearest(p,normal,donor,true,&mut nearest,b,c)?;
    let Some(hit)=nearest.hit else{return Ok(None)};
    if nearest.conflict||hit.distance>EPS||norm(normal)>0.&&dot(donor[hit.face].normal(),normal)<=0.{return Ok(None);}
    let influences=donor[hit.face].weights.iter().map(|w|w.len()as u64).sum::<u64>();b.charge(influences.checked_mul(48).ok_or("E_LIMIT: exact oriented donor field sample")?,c)?;
    witness.max_distance=witness.max_distance.max(hit.distance);Ok(Some(hit.weights(donor)))
}
fn build_fields(source:&Surface,target:&Surface,alignment:Alignment,projected:bool,b:&mut Numeric,c:&AtomicBool)->Result<Option<Field>>{
    let donor=triangles(source,|p|alignment.normalized(p,source.bounds,target.bounds),b,c)?;let donor_tree=tree(&donor,b,c)?;
    let target_triangles=if projected||alignment.oriented{triangles(target,|p|target.bounds.normalize(p),b,c)?}else{Vec::new()};
    let target_tree=if projected||alignment.oriented{Some(tree(&target_triangles,b,c)?)}else{None};
    let mut fields=Vec::<Vec<Weights>>::new();let mut witness=SurfaceWitness::default();
    for part in &target.parts{
        b.reserve((part.points.len()as u64).checked_mul(96).ok_or("E_LIMIT: local target surface correspondence workset")?)?;
        let points=part.points.iter().map(|&p|target.bounds.normalize(p)).collect::<Vec<_>>();
        let mut normals=vec![ZERO;points.len()];let mut extents=vec![0f64;points.len()];
        if projected{for &face in &part.triangles{
            b.charge(96,c)?;let [a,z,w]=face.map(|i|points[i]);let n=cross(sub(z,a),sub(w,a));
            let extent=norm(sub(z,a)).max(norm(sub(w,a))).max(norm(sub(w,z)));
            if norm(n)==0.{continue;}
            for &i in &face{normals[i]=add(normals[i],n);extents[i]=extents[i].max(extent);}
        }}
        let mut rows=Vec::new();
        for (i,&p)in points.iter().enumerate(){
            let w=if projected{let back=target_tree.as_ref().ok_or("E_BINDING: actual projected target tree")?;
                let Some(hit)=project(p,normals[i],extents[i],&donor,&donor_tree,&target_triangles,back,true,false,&mut witness,b,c)?else{return Ok(None)};
                let influences=donor[hit.face].weights.iter().map(|w|w.len()as u64).sum::<u64>();b.charge(influences.checked_mul(48).ok_or("E_LIMIT: donor projected influence field")?,c)?;
                hit.weights(&donor)
            }else if alignment.oriented{let Some(w)=exact_oriented_sample(p,ZERO,&donor,&donor_tree,&mut witness,b,c)?else{return Ok(None)};w
            }else{
                let Some(w)=query(&donor_tree,p,&donor,b,c)?else{return Ok(None)};w
            };
            b.reserve((w.len()as u64).checked_mul(64).and_then(|v|v.checked_add(64)).ok_or("E_LIMIT: actual target influence field")?)?;
            rows.push(w);witness.vertices+=1;
        }
        // Verify face centers and edges not used to fit vertex attributes.
        // On projected geometry compare the smooth transferred field with
        // an independently observed donor field and the best local
        // nearest-vertex estimate, rather than asserting exact equality.
        for &face in &part.triangles{
            let p=face.map(|i|points[i]);let w=face.map(|i|&rows[i]);let normal=cross(sub(p[1],p[0]),sub(p[2],p[0]));
            if norm(normal)==0.{continue;}
            let extent=norm(sub(p[1],p[0])).max(norm(sub(p[2],p[0]))).max(norm(sub(p[2],p[1])));
            for coefficient in [[1./3.;3],[0.5,0.5,0.],[0.5,0.,0.5],[0.,0.5,0.5]]{
                b.charge(96,c)?;let q=(0..3).fold(ZERO,|v,i|add(v,scale(p[i],coefficient[i])));
                let actual=if projected{let back=target_tree.as_ref().ok_or("E_BINDING: actual projected target tree")?;
                    let Some(hit)=project(q,normal,extent,&donor,&donor_tree,&target_triangles,back,true,false,&mut witness,b,c)?else{return Ok(None)};
                    let influences=donor[hit.face].weights.iter().map(|w|w.len()as u64).sum::<u64>();b.charge(influences.checked_mul(48).ok_or("E_LIMIT: actual held-out donor influence sample")?,c)?;
                    hit.weights(&donor)
                }else if alignment.oriented{let Some(w)=exact_oriented_sample(q,normal,&donor,&donor_tree,&mut witness,b,c)?else{return Ok(None)};w
                }else{let Some(w)=query(&donor_tree,q,&donor,b,c)?else{return Ok(None)};w};
                let error=discrepancy(&actual,&blend(w,coefficient));
                witness.max_field_error=witness.max_field_error.max(error);
                if projected{
                    let nearest=(0..3).map(|i|norm(sub(p[i],q))).fold(f64::INFINITY,f64::min);
                    let baseline=(0..3).filter(|&i|norm(sub(p[i],q))<=nearest+EPS).map(|i|discrepancy(w[i],&actual)).fold(f64::INFINITY,f64::min);
                    witness.max_baseline_error=witness.max_baseline_error.max(baseline);
                    if error>baseline+EPS*4.{return Ok(None);}
                }else if error>EPS*4.{return Ok(None);}
                witness.heldout+=1;
            }
        }
        fields.push(rows);
    }
    if witness.heldout==0{return Ok(None);}
    // Also cover the source's actual nondegenerate face interiors. Without
    // reverse coverage a nearby unrelated surface subset could satisfy
    // every target-only query; it is not sufficient donor evidence.
    if projected{let back=target_tree.as_ref().ok_or("E_BINDING: actual projected target tree")?;for face in &donor{
        let p=scale(add(add(face.points[0],face.points[1]),face.points[2]),1./3.);
        if project(p,face.normal(),face.extent(),&target_triangles,back,&donor,&donor_tree,false,true,&mut witness,b,c)?.is_none(){return Ok(None);}
        witness.reverse+=1;
    }}else if alignment.oriented{
        // A proper rotation selected from principal moments is only a
        // hypothesis. Qualify the entire reciprocal surface, including all
        // donor vertices, edges and interiors; a target subset or mirror
        // cannot establish a full source-supported rig by moment agreement.
        let back=target_tree.as_ref().ok_or("E_BINDING: actual reciprocal target tree")?;
        for face in &donor{let normal=face.normal();for coefficient in [[1.,0.,0.],[0.,1.,0.],[0.,0.,1.],[0.5,0.5,0.],[0.5,0.,0.5],[0.,0.5,0.5],[1./3.;3]]{
            b.charge(96,c)?;let p=(0..3).fold(ZERO,|sum,k|add(sum,scale(face.points[k],coefficient[k])));let mut nearest=Nearest::default();back.nearest(p,normal,&target_triangles,false,&mut nearest,b,c)?;
            let Some(hit)=nearest.hit else{return Ok(None)};if hit.distance>EPS||dot(target_triangles[hit.face].normal(),normal)<=0.{return Ok(None);}
            witness.max_reciprocal=witness.max_reciprocal.max(hit.distance);witness.reverse+=1;
        }}
    }
    Ok(Some(Field{rows:fields,witness,alignment,projected}))
}
fn infer_oriented_field(source:&Surface,target:&Surface,b:&mut Numeric,c:&AtomicBool)->Result<Option<Field>>{
    let frame=|surface:&Surface,b:&mut Numeric|morph_transfer::principal_frame(surface.parts.iter().flat_map(|part|part.triangles.iter().map(move|&face|face.map(|v|part.points[v]))),surface.bounds.centre(),surface.bounds.span(),b,c);
    let Some((source_anchor,r,from))=frame(source,b)?else{return Ok(None)};let Some((target_anchor,z,to))=frame(target,b)?else{return Ok(None)};
    let uniform=z/r;if !uniform.is_finite()||uniform<=0.{return Ok(None);}
    let mut selected:Option<(Field,u64)>=None;
    for sign in [[1.,1.,1.],[1.,-1.,-1.],[-1.,1.,-1.],[-1.,-1.,1.]]{
        b.charge(256,c)?;let target_axes:[Vec3;3]=std::array::from_fn(|i|scale(to[i],sign[i]));
        let rotation:[Vec3;3]=std::array::from_fn(|col|(0..3).fold(ZERO,|sum,i|add(sum,scale(target_axes[i],from[i][col]))));
        let transformed=rotation.iter().zip(source_anchor).fold(ZERO,|sum,(&axis,v)|add(sum,scale(axis,v*uniform)));
        let translation=sub(target_anchor,transformed);if translation.iter().any(|v|!v.is_finite()){continue;}
        let alignment=Alignment{scale:[uniform;3],translation,axis_fitted:false,rotation,source_anchor,target_anchor,oriented:true};
        let Some(field)=b.with_live_scope(|b|build_fields(source,target,alignment,false,b,c))?else{continue;};
        if let Some((old,live))=selected.as_ref(){
            // Geometry-only symmetry does not establish a single physical
            // skeleton orientation. The complete proof must identify a
            // unique proper chart, even when some skin weights coincide.
            if old.alignment.rotation.iter().zip(rotation).any(|(&a,z)|norm(sub(a,z))>EPS){b.release(*live);return Err("E_EVIDENCE: multiple proper surface rig orientations satisfy the actual reciprocal field; retain source without guessing".into());}
        }else{let live=field.live_bytes()?;b.reserve(live)?;selected=Some((field,live));}
    }
    if let Some((field,live))=selected{b.release(live);Ok(Some(field))}else{Ok(None)}
}

fn accessor(j:&mut Value,bin:&mut Vec<u8>,data:&[u8],kind:&str,component:u32,count:usize,b:&mut Numeric,c:&AtomicBool)->Result<usize>{
    b.reserve(data.len()as u64+512)?;b.charge(data.len()as u64*4,c)?;
    while bin.len()%4!=0{bin.push(0);}let start=bin.len();bin.extend_from_slice(data);
    let views=j["bufferViews"].as_array_mut().ok_or("E_SHAPE: original target buffer views")?;let view=views.len();
    views.push(json!({"buffer":0,"byteOffset":start,"byteLength":data.len()}));
    let access=j["accessors"].as_array_mut().ok_or("E_SHAPE: original target accessors")?;let i=access.len();
    access.push(json!({"bufferView":view,"componentType":component,"count":count,"type":kind}));Ok(i)
}

pub(super) fn enroll(raw:&[u8],tdoc:&gltf::Document,tjson:&Value,tbin:&[u8],donor:&Rig,sdoc:&gltf::Document,sbin:&[u8],b:&mut Numeric,c:&AtomicBool)->Result<(Vec<u8>,Value)>{
    if tdoc.animations().len()!=0||tjson["animations"].as_array().is_some_and(|v|!v.is_empty()){return Err("E_CAPABILITY: target already has independently authored animations; no silent rig enrollment over those tracks".into());}
    let source=surface(sdoc,sbin,Some(donor),b,c)?;let target=surface(tdoc,tbin,None,b,c)?;
    let uniform=Alignment::new(source.bounds,target.bounds,false).ok_or("E_NUMERIC: original source/target geometric alignment")?;
    let axes=Alignment::new(source.bounds,target.bounds,true).filter(|a|a.scale!=uniform.scale);
    // Exact uniform proof remains first. The additional routes only
    // handle a formerly unresolved source/target correspondence.
    let mut field=b.with_live_scope(|b|build_fields(&source,&target,uniform,false,b,c))?;
    if field.is_none(){if let Some(axis)=axes{field=b.with_live_scope(|b|build_fields(&source,&target,axis,false,b,c))?;}}
    if field.is_none(){
        let alignment=axes.unwrap_or(uniform);
        field=b.with_live_scope(|b|build_fields(&source,&target,alignment,true,b,c))?;
        if field.is_none()&&axes.is_some(){field=b.with_live_scope(|b|build_fields(&source,&target,uniform,true,b,c))?;}
    }
    // Qualify a new orientation only after the previously accepted
    // exact and measured local projection routes could not enroll it.
    if field.is_none(){field=infer_oriented_field(&source,&target,b,c)?;}
    let field=field.ok_or("E_EVIDENCE: no complete exact or reciprocal surface-supported donor deformation field")?;
    b.reserve(field.live_bytes()?)?;
    let Field{rows:fields,witness,alignment,projected}=field;
    b.reserve(crate::native_program::value_bytes(tjson,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
    let mut j=tjson.clone();b.reserve(tbin.len()as u64)?;let mut bin=tbin.to_vec();
    if j["skins"].is_null(){j["skins"]=json!([]);}
    if j["bufferViews"].is_null(){j["bufferViews"]=json!([]);}
    if j["accessors"].is_null(){j["accessors"]=json!([]);}
    let mut needed=BTreeSet::new();for &node in &donor.joints{let mut current=Some(node);while let Some(i)=current{needed.insert(i);current=donor.parents[i];}}
    let start=j["nodes"].as_array().ok_or("E_SHAPE: target original nodes")?.len();
    let map=donor.order.iter().copied().filter(|i|needed.contains(i)).enumerate().map(|(k,i)|(i,start+1+k)).collect::<BTreeMap<_,_>>();
    // Build actual bind palettes against the binary32 static chart that
    // will be reopened, not an ideal unquantized inferred rotation.
    let transform=if alignment.oriented{alignment.matrix().map(|row|row.map(|v|f64::from(v as f32)))}else{alignment.matrix()};
    if transform.iter().flatten().any(|v|!v.is_finite()){return Err("E_NUMERIC: original surface chart cannot be serialized".into());}
    let shift=if alignment.oriented{[transform[0][3],transform[1][3],transform[2][3]]}else{alignment.translation};
    // The source traversal is ancestors-first with a LIFO scene roster.
    // Preserve root sibling order or independent rigs could change joint
    // slots even though every individual hierarchy was copied.
    let roots=sdoc.scenes().nth(donor.scene).ok_or("E_BINDING: original source rig scene")?.nodes().map(|n|n.index()).filter(|i|needed.contains(i)).map(|i|map[&i]).collect::<Vec<_>>();
    let root=if alignment.oriented{json!({"name":"Asterion source surface rig enrollment","matrix":(0..4).flat_map(|col|(0..4).map(move|row|transform[row][col])).collect::<Vec<_>>(),"children":roots})}
        else{json!({"name":"Asterion source surface rig enrollment","translation":shift,"scale":alignment.scale,"children":roots})};j["nodes"].as_array_mut().unwrap().push(root);
    j["scenes"][target.scene]["nodes"].as_array_mut().ok_or("E_SHAPE: target original scene roots")?.push(json!(start));
    for &i in &donor.order{if !needed.contains(&i){continue;}b.charge(128,c)?;
        let mut row=json!({});if let Some(name)=sdoc.nodes().nth(i).and_then(|n|n.name().map(str::to_owned)){row["name"]=json!(name);}
        let children=sdoc.nodes().nth(i).unwrap().children().filter(|v|needed.contains(&v.index())).map(|v|map[&v.index()]).collect::<Vec<_>>();
        if !children.is_empty(){row["children"]=json!(children);}
        if alignment.oriented{
            // Preserve each actual source bind transform representation so
            // the new chart changes only its parent world, not a local rest
            // quaternion by independently normalizing the source data again.
            match sdoc.nodes().nth(i).ok_or("E_BINDING: copied original rig node")?.transform(){
                gltf::scene::Transform::Matrix{matrix}=>row["matrix"]=json!(matrix.into_iter().flatten().collect::<Vec<_>>()),
                gltf::scene::Transform::Decomposed{translation,rotation,scale}=>{row["translation"]=json!(translation);row["rotation"]=json!(rotation);row["scale"]=json!(scale);}
            }
        }else if let Some(local)=donor.animated[i]{row["translation"]=json!(local.translation);row["rotation"]=json!(local.rotation);row["scale"]=json!(local.scale);}
        else{let m=donor.locals[i];row["matrix"]=json!((0..4).flat_map(|col|(0..4).map(move|r|m[r][col])).collect::<Vec<_>>());}
        j["nodes"].as_array_mut().unwrap().push(row);
    }
    let palette=donor.joints.iter().map(|i|map[i]).collect::<Vec<_>>();
    if palette.len()>u16::MAX as usize+1{return Err("E_FORMAT: portable GLB joint index has insufficient range".into());}
    let mut by_node=BTreeMap::<usize,Vec<usize>>::new();for(i,p)in target.parts.iter().enumerate(){by_node.entry(p.node).or_default().push(i);}
    for(node,part_indices)in by_node{
        let mesh=target.parts[part_indices[0]].mesh;let mut copy=j["meshes"][mesh].clone();
        for p in part_indices{let part=&target.parts[p];let influence=&fields[p];
            let sets=influence.iter().map(|w|w.len().div_ceil(4)).max().unwrap_or(0);
            if sets==0{return Err("E_EVIDENCE: original target vertex has no source skin influences".into());}
            let size=influence.len().checked_mul(16).ok_or("E_LIMIT: actual transferred weights")?;
            b.reserve((size as u64).checked_mul(2).ok_or("E_LIMIT: actual skin accessor workset")?)?;
            for set in 0..sets{let mut indices=Vec::with_capacity(influence.len()*8);let mut weights=Vec::with_capacity(size);
                for field in influence{let mut it=field.iter().skip(set*4);
                    for _ in 0..4{let (i,w)=it.next().map(|(&i,&w)|(i as u16,w as f32)).unwrap_or((0,0.));indices.extend_from_slice(&i.to_le_bytes());weights.extend_from_slice(&w.to_le_bytes());}
                }
                let index=accessor(&mut j,&mut bin,&indices,"VEC4",5123,influence.len(),b,c)?;
                let weight=accessor(&mut j,&mut bin,&weights,"VEC4",5126,influence.len(),b,c)?;
                copy["primitives"][part.primitive]["attributes"][format!("JOINTS_{set}")]=json!(index);
                copy["primitives"][part.primitive]["attributes"][format!("WEIGHTS_{set}")]=json!(weight);
            }
        }
        let new_mesh=j["meshes"].as_array().unwrap().len();j["meshes"].as_array_mut().unwrap().push(copy);
        let mut bind=Vec::new();b.reserve(palette.len()as u64*64)?;
        for &joint in &donor.joints{b.charge(768,c)?;let m=mul(inverse(mul(transform,donor.rest[joint]))?,target.world[node]);
            for col in 0..4{for r in 0..4{let v=m[r][col]as f32;if !v.is_finite(){return Err("E_NUMERIC: actual portable bind transfer".into());}bind.extend_from_slice(&v.to_le_bytes());}}
        }
        let inverse=accessor(&mut j,&mut bin,&bind,"MAT4",5126,palette.len(),b,c)?;
        let skin=j["skins"].as_array().unwrap().len();j["skins"].as_array_mut().unwrap().push(json!({"joints":palette,"inverseBindMatrices":inverse,"skeleton":start}));
        j["nodes"][node]["mesh"]=json!(new_mesh);j["nodes"][node]["skin"]=json!(skin);
    }
    while bin.len()%4!=0{bin.push(0);}j["buffers"][0]["byteLength"]=json!(bin.len());
    let derivative=crate::owned_codec::pack_glb(&j,&bin,b,c)?;
    let glb=gltf::binary::Glb::from_slice(&derivative)?;let embedded=glb.bin.as_deref().ok_or("E_BINDING: actual enrolled skin bytes")?;
    if !embedded.starts_with(tbin){return Err("E_INTEGRITY: original mesh and material binary changed".into());}
    let (doc,j,_)=crate::scene_asset::reopen_editable_glb_document(&derivative,&glb.json,embedded,None,b,c)?;
    let rig=Rig::read(&doc,&j,embedded,b,c)?;
    if rig.joints!=palette{return Err("E_INTEGRITY: actual enrolled original joint ordinal roster changed".into());}
    Ok((derivative,json!({"schema":"asterion.e04-source-surface-rig-enrollment/1","originalSha256":format!("{:x}",Sha256::digest(raw)),
        "sourceJointCount":donor.joints.len(),"targetVertexCorrespondences":witness.vertices,"independentFaceFieldWitnesses":witness.heldout,
        "reverseDonorFaceWitnesses":witness.reverse,
        "alignedOriginalUniformScale":(!alignment.axis_fitted).then_some(alignment.scale[0]),"alignedOriginalScaleXYZ":alignment.scale,"alignedOriginalTranslation":shift,"alignedOriginalProperRotationColumns":alignment.oriented.then_some(alignment.rotation),"actualOrientedRootMatrix":alignment.oriented.then_some(transform),
        "surfaceCorrespondence":if projected{"bidirectional-local-surface-projection"}else if alignment.oriented{"unique-proper-principal-frame-reciprocal-surface"}else if alignment.axis_fitted{"exact-axis-proportion-alignment"}else{"exact-uniform-alignment"},
        "maximumNormalizedSurfaceDistance":witness.max_distance,"maximumNormalizedRoundTripError":witness.max_reciprocal,
        "maximumHeldoutInfluenceL1":witness.max_field_error,"maximumHeldoutNearestVertexBaselineL1":projected.then_some(witness.max_baseline_error),
        "inferredSurfaceCorrespondence":projected||alignment.oriented,"targetJointPositionsIndependentlyMeasured":false,"exactTargetOriginalBinaryRetained":true,
        "originalMorphBasisRetained":true,"surfaceCorrespondenceUsesBaseBindPositions":true,
        "actualBindResidual":rig.bind_error,"independentUnseenDeformationVerified":false,"arbitraryShapeJointInferenceClaimed":false})))
}

#[cfg(test)]
mod tests{
    use super::*;
    fn surface_from(points:Vec<Vec3>,faces:Vec<[usize;3]>,skin:Option<Vec<Weights>>)->Surface{
        let mut bounds=Box3::empty();for &p in &points{bounds.include(p);}
        Surface{scene:0,world:vec![identity()],parts:vec![Part{node:0,mesh:0,primitive:0,points,triangles:faces,skin}],bounds}
    }
    fn weights(u:f64)->Weights{
        [(0,1.-u),(1,u)].into_iter().filter(|(_,w)|*w>0.).collect()
    }
    fn rotated_withheld_field(source:&Surface,k:usize)->(Surface,Vec<Vec<Weights>>){
        let angle=(k as f64+0.37)*0.13;let magnitude=0.4+(k%7)as f64*0.23;let transform=reconstruct([0.3,-1.7,2.4],qstep([1.2,-2.1,3.],angle*norm([1.2,-2.1,3.])),[magnitude;3]);
        let mut out=Surface{scene:0,world:vec![identity()],parts:vec![],bounds:Box3::empty()};let mut truth=Vec::new();
        for (i,part)in source.parts.iter().enumerate(){
            // Physically distinct target chart: original positions bake into
            // binary32 after an unknown proper transform, every triangle is
            // separately refined at its centroid; source weights remain
            // outside the receiver. Neither target metadata nor vertex
            // ordering is used to infer the shared spatial frame.
            let mut points=part.points.iter().map(|&p|point(transform,p).map(|v|v as f32 as f64)).collect::<Vec<_>>();let source_weights=part.skin.as_ref().unwrap();let mut expected=source_weights.clone();let mut faces=Vec::new();
            for &f in &part.triangles{let p=f.map(|v|points[v]);let center=scale(add(add(p[0],p[1]),p[2]),1./3.).map(|v|v as f32 as f64);let new=points.len();points.push(center);
                expected.push(blend(f.map(|v|&source_weights[v]),[1./3.;3]));faces.extend([[f[0],f[1],new],[f[1],f[2],new],[f[2],f[0],new]]);
            }
            // Reverse the independent target vertex and face rosters.
            let n=points.len();points.reverse();expected.reverse();faces.reverse();for f in &mut faces{*f=f.map(|v|n-1-v);}
            for &p in &points{out.bounds.include(p);}out.parts.push(Part{node:0,mesh:0,primitive:i,points,triangles:faces,skin:None});truth.push(expected);
        }(out,truth)
    }
    fn detached_target_glb(target:&Surface,b:&mut Numeric,c:&AtomicBool)->Result<Vec<u8>>{
        let mut j=json!({"asset":{"version":"2.0"},"scene":0,"scenes":[{"nodes":[0]}],"nodes":[{"mesh":0}],"materials":[{"pbrMetallicRoughness":{"baseColorFactor":[0.27,0.31,0.46,1.]}}],
            "meshes":[{"primitives":[]}],"buffers":[{"byteLength":0}],"bufferViews":[],"accessors":[]});let mut bin=Vec::new();
        for part in &target.parts{let positions=part.points.iter().flatten().flat_map(|&v|(v as f32).to_le_bytes()).collect::<Vec<_>>();let p=accessor(&mut j,&mut bin,&positions,"VEC3",5126,part.points.len(),b,c)?;
            let mut box3=Box3::empty();for &v in &part.points{box3.include(v);}j["accessors"][p]["min"]=json!(box3.lo);j["accessors"][p]["max"]=json!(box3.hi);
            let faces=part.triangles.iter().flatten().flat_map(|&v|(v as u32).to_le_bytes()).collect::<Vec<_>>();let f=accessor(&mut j,&mut bin,&faces,"SCALAR",5125,part.triangles.len()*3,b,c)?;
            j["meshes"][0]["primitives"].as_array_mut().unwrap().push(json!({"attributes":{"POSITION":p},"indices":f,"material":0}));
        }j["buffers"][0]["byteLength"]=json!(bin.len());crate::owned_codec::pack_glb(&j,&bin,b,c)
    }
    #[test]fn independent_oriented_actual_rig_fields_and_reopening_preserve_withheld_weights()->Result<()>{
        // Independent source families, source-only qualification using the
        // retained neutral originals: CC0 PixelMannen Fox geometry and
        // CC-BY tomkranis rig, Cesium CC-BY RiggedFigure, and the CC0
        // Marco Hutter symmetric SimpleSkin (see retained source manifest).
        let actual:[&[u8];3]=[include_bytes!("../../../../app/src/main/assets/asterion/animation-neutral-originals-v1/Fox.glb"),
            include_bytes!("../../../../app/src/main/assets/asterion/animation-neutral-originals-v1/RiggedFigure.glb"),
            include_bytes!("../../../../app/src/main/assets/asterion/animation-neutral-originals-v1/SimpleSkin-derived.glb")];
        let c=AtomicBool::new(false);let mut compared=0usize;let mut worst=0f64;let mut admitted=0usize;let mut ambiguous=0usize;
        for (family,raw)in actual.into_iter().enumerate(){let mut b=Numeric::new(1<<29,1<<34);let glb=gltf::binary::Glb::from_slice(raw)?;let bin=glb.bin.as_deref().unwrap();let (doc,j,_)=crate::scene_asset::reopen_editable_glb_document(raw,&glb.json,bin,None,&mut b,&c)?;let rig=Rig::read(&doc,&j,bin,&mut b,&c)?;let source=surface(&doc,bin,Some(&rig),&mut b,&c)?;
            for k in [1,5,11,19]{let (target,truth)=rotated_withheld_field(&source,k);
                if family==2{let outcome=b.with_live_scope(|b|infer_oriented_field(&source,&target,b,&c));assert!(matches!(outcome,Err(ref e)if e.to_string().contains("multiple proper surface rig orientations")),"symmetric actual geometry cannot establish a unique receiving rig");ambiguous+=1;continue;}
                let selected=b.with_live_scope(|b|infer_oriented_field(&source,&target,b,&c))?.expect("actual rotated independent source chart");
                assert!(selected.alignment.oriented&&!selected.projected&&selected.witness.reverse>0&&selected.witness.heldout>0);
                for (row,wanted)in selected.rows.iter().zip(&truth){for (a,z)in row.iter().zip(wanted){let error=discrepancy(a,z);assert!(error<=EPS*4.,"actual held original skin field {family} {k} {error}");worst=worst.max(error);compared+=1;}}
                admitted+=1;drop(selected);
                if k==11{
                    // Full production input contains only target geometry
                    // and a material, with no original skin buffers/labels.
                    let input=detached_target_glb(&target,&mut b,&c)?;let glb=gltf::binary::Glb::from_slice(&input)?;let original=glb.bin.as_deref().unwrap();let(tdoc,tj,_)=crate::scene_asset::reopen_editable_glb_document(&input,&glb.json,original,None,&mut b,&c)?;
                    let (output,proof)=enroll(&input,&tdoc,&tj,original,&rig,&doc,bin,&mut b,&c)?;assert_eq!(proof["surfaceCorrespondence"],"unique-proper-principal-frame-reciprocal-surface");
                    let glb=gltf::binary::Glb::from_slice(&output)?;let decoded=glb.bin.as_deref().unwrap();let (new_doc,new_j,_)=crate::scene_asset::reopen_editable_glb_document(&output,&glb.json,decoded,None,&mut b,&c)?;
                    let new_rig=Rig::read(&new_doc,&new_j,decoded,&mut b,&c)?;let reopened=surface(&new_doc,decoded,Some(&new_rig),&mut b,&c)?;assert!(decoded.starts_with(original));assert_eq!(tj["materials"],new_j["materials"]);assert_eq!(new_rig.joints.len(),rig.joints.len());
                    for (part,wanted)in reopened.parts.iter().zip(&truth){for (a,z)in part.skin.as_ref().unwrap().iter().zip(wanted){assert!(discrepancy(a,z)<=EPS*4.,"serialized receiving model changed actual held donor influence");}}
                }
            }
        }assert_eq!((admitted,ambiguous),(8,4));assert!(compared>10000);eprintln!("independent actual oriented skin fields: {admitted} distinct positive charts, {ambiguous} ambiguous symmetric rejections, {compared} held skin rows, worst L1 {worst:.9}");Ok(())
    }
    #[test]fn remodeled_tessellation_transfers_actual_continuous_donor_skin_field()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<24,1<<26);
        let source=surface_from(vec![[0.,0.,0.],[1.,0.,0.],[1.,1.,0.],[0.,1.,0.]],
            vec![[0,1,2],[0,2,3]],Some(vec![weights(0.),weights(1.),weights(1.),weights(0.)]));
        let target=surface_from(vec![[0.,0.,0.],[1.,0.,0.],[1.,1.,0.],[0.,1.,0.],[0.5,0.5,0.03]],
            vec![[0,1,4],[1,2,4],[2,3,4],[3,0,4]],None);
        let alignment=Alignment::new(source.bounds,target.bounds,false).unwrap();
        assert!(build_fields(&source,&target,alignment,false,&mut b,&c)?.is_none());
        let field=build_fields(&source,&target,alignment,true,&mut b,&c)?.expect("real nearby remeshed target correspondence");
        assert_eq!(field.witness.vertices,5);
        assert_eq!(field.witness.heldout,16);
        assert_eq!(field.witness.reverse,2);
        assert!(field.witness.max_distance>EPS);
        assert!(discrepancy(&field.rows[0][4],&weights(0.5))<EPS*8.);
        assert!(field.witness.max_field_error<=field.witness.max_baseline_error+EPS*4.);
        // An equally close *different* source skin field cannot be
        // selected by incidental traversal order.
        let other=Part{node:0,mesh:0,primitive:1,points:source.parts[0].points.clone(),
            triangles:source.parts[0].triangles.clone(),skin:Some(vec![weights(1.),weights(0.),weights(0.),weights(1.)])};
        let mut source=source;source.parts.push(other);
        assert!(build_fields(&source,&target,alignment,true,&mut b,&c)?.is_none());
        Ok(())
    }
}
