//! Enroll a skin on actual imported unskinned geometry using independent
//! source rig/surface correspondence. The donor provides observed joint
//! locations, hierarchy and skin fields; arbitrary static silhouettes do
//! not establish their own physical joint pivots or deformation laws.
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
            if primitive.mode()!=gltf::mesh::Mode::Triangles||primitive.morph_targets().len()>0{return Err("E_CAPABILITY: surface rig enrollment needs actual rest triangles without separate morph bases".into());}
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
}
fn discrepancy(a:&Weights,z:&Weights)->f64{a.iter().map(|(i,w)|(w-z.get(i).copied().unwrap_or(0.)).abs()).sum::<f64>()+
    z.iter().filter(|(i,_)|!a.contains_key(i)).map(|(_,w)|w.abs()).sum::<f64>()}
fn blend(rows:[&Weights;3],coefficient:[f64;3])->Weights{
    let mut result=Weights::new();for (w,scale)in rows.into_iter().zip(coefficient){for (&j,&v)in w{*result.entry(j).or_default()+=v*scale;}}result
}
fn query(tree:&Tree,p:Vec3,triangles:&[Triangle],b:&mut Numeric,c:&AtomicBool)->Result<Weights>{
    let mut result=None;tree.query(p,triangles,&mut result,b,c)?;
    result.ok_or_else(||"E_EVIDENCE: target surface is not supported by actual donor geometry in the aligned source frame".into())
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
    if tdoc.animations().len()!=0{return Err("E_CAPABILITY: target already has independently authored animations; no silent rig enrollment over those tracks".into());}
    let source=surface(sdoc,sbin,Some(donor),b,c)?;let target=surface(tdoc,tbin,None,b,c)?;
    let source_span=source.bounds.span();let target_span=target.bounds.span();let ratio=target_span/source_span;
    if !ratio.is_finite()||ratio<=0.{return Err("E_NUMERIC: actual source/target object scale".into());}
    // Exact geometry support after corresponding rest-frame scale and
    // translation, not a guessed semantic assignment of an unrelated mesh.
    let mut triangles=Vec::new();
    for part in &source.parts{let weights=part.skin.as_ref().unwrap();
        for &face in &part.triangles{
            b.charge(128,c)?;let p=face.map(|i|source.bounds.normalize(part.points[i]));
            if norm(cross(sub(p[1],p[0]),sub(p[2],p[0])))==0.{continue;}
            let mut bounds=Box3::empty();for &x in &p{bounds.include(x);}
            let row=face.map(|i|weights[i].clone());let memory=row.iter().map(|w|w.len()as u64*64).sum::<u64>();
            b.reserve(memory.checked_add(384).ok_or("E_LIMIT: actual donor triangular influence field")?)?;
            triangles.push(Triangle{points:p,weights:row,bounds});
        }
    }
    if triangles.is_empty(){return Err("E_EVIDENCE: donor has no nondegenerate weighted surface".into());}
    b.reserve((triangles.len()as u64).checked_mul(256).ok_or("E_LIMIT: actual donor spatial tree")?)?;
    let tree=Tree::build((0..triangles.len()).collect(),&triangles,b,c)?;
    let mut fields=Vec::<Vec<Weights>>::new();let mut vertices=0usize;let mut heldout=0usize;
    for part in &target.parts{
        let mut rows=Vec::new();for &p in &part.points{
            let w=query(&tree,target.bounds.normalize(p),&triangles,b,c)?;
            b.reserve((w.len()as u64).checked_mul(64).and_then(|v|v.checked_add(64)).ok_or("E_LIMIT: actual target influence field")?)?;
            rows.push(w);vertices+=1;
        }
        // Verify support at independently sampled face interiors and edge
        // midpoints, not merely coincident vertex coordinates. A topology
        // change whose interpolated deformation law disagrees is unresolved.
        for &face in &part.triangles{let p=face.map(|i|target.bounds.normalize(part.points[i]));let w=face.map(|i|&rows[i]);
            if norm(cross(sub(p[1],p[0]),sub(p[2],p[0])))==0.{continue;}
            for coefficient in [[1./3.;3],[0.5,0.5,0.],[0.5,0.,0.5],[0.,0.5,0.5]]{
                b.charge(96,c)?;let q=(0..3).fold(ZERO,|v,i|add(v,scale(p[i],coefficient[i])));
                let actual=query(&tree,q,&triangles,b,c)?;
                if discrepancy(&actual,&blend(w,coefficient))>EPS*4.{return Err("E_EVIDENCE: target topology does not preserve the donor's actual surface deformation field".into());}
                heldout+=1;
            }
        }
        fields.push(rows);
    }
    if heldout==0{return Err("E_EVIDENCE: no nondegenerate target surface deformation witnesses".into());}
    b.reserve(crate::native_program::value_bytes(tjson,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
    let mut j=tjson.clone();b.reserve(tbin.len()as u64)?;let mut bin=tbin.to_vec();
    if j["skins"].is_null(){j["skins"]=json!([]);}
    if j["bufferViews"].is_null(){j["bufferViews"]=json!([]);}
    if j["accessors"].is_null(){j["accessors"]=json!([]);}
    let mut needed=BTreeSet::new();for &node in &donor.joints{let mut current=Some(node);while let Some(i)=current{needed.insert(i);current=donor.parents[i];}}
    let start=j["nodes"].as_array().ok_or("E_SHAPE: target original nodes")?.len();
    let map=donor.order.iter().copied().filter(|i|needed.contains(i)).enumerate().map(|(k,i)|(i,start+1+k)).collect::<BTreeMap<_,_>>();
    let shift=sub(target.bounds.centre(),scale(source.bounds.centre(),ratio));
    let transform=reconstruct(shift,QID,[ratio;3]);
    let roots=donor.order.iter().copied().filter(|i|needed.contains(i)&&donor.parents[*i].is_none()).map(|i|map[&i]).collect::<Vec<_>>();
    j["nodes"].as_array_mut().unwrap().push(json!({"name":"Asterion exact source rig enrollment","translation":shift,"scale":[ratio,ratio,ratio],"children":roots}));
    j["scenes"][target.scene]["nodes"].as_array_mut().ok_or("E_SHAPE: target original scene roots")?.push(json!(start));
    for &i in &donor.order{if !needed.contains(&i){continue;}b.charge(128,c)?;
        let mut row=json!({});if let Some(name)=sdoc.nodes().nth(i).and_then(|n|n.name().map(str::to_owned)){row["name"]=json!(name);}
        let children=sdoc.nodes().nth(i).unwrap().children().filter(|v|needed.contains(&v.index())).map(|v|map[&v.index()]).collect::<Vec<_>>();
        if !children.is_empty(){row["children"]=json!(children);}
        if let Some(local)=donor.animated[i]{row["translation"]=json!(local.translation);row["rotation"]=json!(local.rotation);row["scale"]=json!(local.scale);}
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
    if rig.joints.len()!=donor.joints.len(){return Err("E_INTEGRITY: actual enrolled original joint roster changed".into());}
    Ok((derivative,json!({"schema":"asterion.e04-source-surface-rig-enrollment/1","originalSha256":format!("{:x}",Sha256::digest(raw)),
        "sourceJointCount":donor.joints.len(),"targetVertexCorrespondences":vertices,"independentFaceFieldWitnesses":heldout,
        "alignedOriginalUniformScale":ratio,"alignedOriginalTranslation":shift,"exactTargetOriginalBinaryRetained":true,
        "actualBindResidual":rig.bind_error,"independentUnseenDeformationVerified":false,"arbitraryShapeJointInferenceClaimed":false})))
}
