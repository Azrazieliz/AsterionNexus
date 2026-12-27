//! Real portable linear-skin surface deformation, not a joint-only score.
//! Retain exact original mesh/palette bytes. Where a fitted pose introduces
//! a newly collapsed actual mixed-influence triangle, a shorter local
//! quaternion advance can still perform observed motion with no new collapse.
use super::*;
use std::collections::BTreeMap;
struct Vertex{point:Vec3,influences:Vec<(usize,f64)>}
struct Primitive{palette:Vec<(usize,Matrix)>,vertices:Vec<Vertex>,faces:Vec<([usize;3],f64)>}
pub(super) struct SkinQuality{primitives:Vec<Primitive>,faces:usize,work:u64,memory:u64}
#[derive(Default,Clone,Copy)]pub(super) struct Metrics{collapsed:usize,minimum_ratio:f64}
#[derive(Default)]pub(super) struct Correction{pub checked:usize,pub corrected:usize,pub unresolved:usize,pub deferred:usize,pub avoided:usize}
impl Correction{pub fn report(&self,bank:&SkinQuality)->Value{json!({"schema":"asterion.e04-actual-skinned-face-continuation/1","actualMixedInfluenceFaces":bank.faces,
    "checkedPresentationSamples":self.checked,"correctedPresentationSamples":self.corrected,"unresolvedNewCollapseSamples":self.unresolved,"deferredForPhysicalWorkGrant":self.deferred,
    "newCollapsesAvoided":self.avoided,"originalGeometryAndInfluencesUnchanged":true,"correctedSamplesImproveAggregateObservedJointError":true,
    "morphTargetsNotQualified":true,"posedSelfIntersectionVerified":false,"independentReferenceAnimationQualityVerified":false})}}
fn area(p:[Vec3;3])->f64{norm(cross(sub(p[1],p[0]),sub(p[2],p[0])))}
fn point(m:Matrix,p:Vec3)->Vec3{std::array::from_fn(|i|m[i][3]+(0..3).map(|k|m[i][k]*p[k]).sum::<f64>())}
pub(super) fn portable_world(rig:&Rig,pose:&[Quat],b:&mut Numeric,c:&AtomicBool)->Result<Vec<Matrix>>{
    let mut out=vec![identity();rig.locals.len()];
    for &i in &rig.order{b.charge(144,c)?;
        let local=if let Some(j)=rig.joint_index[i]{let r=rig.animated[i].unwrap();
            let q=qnormalize(qmul(pose[j],r.rotation))?.map(|v|v as f32 as f64);
            reconstruct(r.translation,qnormalize(q)?,r.scale)
        }else{rig.locals[i]};
        out[i]=rig.parents[i].map_or(local,|p|mul(out[p],local));
    }Ok(out)
}
impl SkinQuality{
    pub(super) fn read(rig:&Rig,doc:&gltf::Document,bin:&[u8],b:&mut Numeric,c:&AtomicBool)->Result<Option<Self>>{
        Self::read_impl(rig,doc,bin,None,b,c)
    }
    /// When no new weight curve owns a node, its actual glTF node/mesh
    /// defaults are part of the skinned surface at every pose. Do not
    /// silently skip that geometry merely because it has editable morphs.
    pub(super) fn read_with_static_morphs(rig:&Rig,doc:&gltf::Document,bin:&[u8],
        animated_morph_nodes:&BTreeSet<usize>,b:&mut Numeric,c:&AtomicBool)->Result<Option<Self>>{
        Self::read_impl(rig,doc,bin,Some(animated_morph_nodes),b,c)
    }
    fn read_impl(rig:&Rig,doc:&gltf::Document,bin:&[u8],static_morphs:Option<&BTreeSet<usize>>,b:&mut Numeric,c:&AtomicBool)->Result<Option<Self>>{
        let estimate=doc.nodes().filter(|v|rig.order.contains(&v.index())&&v.skin().is_some()).try_fold(0u64,|sum,node|->Result<u64>{
            let Some(mesh)=node.mesh()else{return Ok(sum)};let joints=node.skin().unwrap().joints().len()as u64;
            let m=mesh.primitives().try_fold(0u64,|sum,p|->Result<u64>{
                let count=p.get(&gltf::Semantic::Positions).map_or(0,|a|a.count())as u64;
                let sets=p.attributes().filter(|(a,_)|matches!(a,gltf::Semantic::Joints(_))).count()as u64;
                let face=p.indices().map_or(count,|a|a.count() as u64);
                sum.checked_add(count.checked_mul(256+sets*256).and_then(|v|v.checked_add(face.checked_mul(64)?)).and_then(|v|v.checked_add(joints.checked_mul(512)?)).ok_or("E_LIMIT: real skin mesh cache")?).ok_or_else(||"E_LIMIT: real skin mesh cache".into())
            })?;
            sum.checked_add(m).and_then(|v|v.checked_add(joints.checked_mul(512)?)).ok_or_else(||"E_LIMIT: real skin palette cache".into())
        })?;
        if estimate==0||estimate>b.max_bytes.saturating_sub(b.live_bytes)||estimate>b.max_work.saturating_sub(b.work){return Ok(None);}
        let result=b.with_live_scope(|b|->Result<Self>{
            b.reserve(estimate)?;let active=rig.order.iter().copied().collect::<BTreeSet<_>>();
            let mut bank=Self{primitives:Vec::new(),faces:0,work:0,memory:0};
            for node in doc.nodes().filter(|n|active.contains(&n.index())){let(Some(skin),Some(mesh))=(node.skin(),node.mesh())else{continue};
                let joint_nodes=skin.joints().map(|n|n.index()).collect::<Vec<_>>();
                let inverse=skin.reader(|buf|if buf.index()==0{Some(bin)}else{None}).read_inverse_bind_matrices().map(|m|m.map(ordinary_matrix).collect::<Vec<_>>()).unwrap_or_else(||vec![identity();joint_nodes.len()]);
                if inverse.len()!=joint_nodes.len(){continue;}let palette=joint_nodes.into_iter().zip(inverse).collect::<Vec<_>>();
                for primitive in mesh.primitives(){if primitive.mode()!=gltf::mesh::Mode::Triangles{continue;}
                    let morph_count=primitive.morph_targets().len();
                    if morph_count>0&&static_morphs.is_none_or(|dynamic|dynamic.contains(&node.index())){continue;}
                    let reader=primitive.reader(|buf|if buf.index()==0{Some(bin)}else{None});
                    let Some(raw)=reader.read_positions()else{continue};let mut positions=raw.collect::<Vec<_>>();let n=positions.len();
                    if morph_count>0{
                        let controls=node.weights().or_else(||mesh.weights());
                        if controls.is_some_and(|v|v.len()!=morph_count||v.iter().any(|w|!w.is_finite())){continue;}
                        let mut valid=true;let mut observed=0usize;
                        for (i,(delta,_,_))in reader.read_morph_targets().enumerate(){
                            b.charge(32,c)?;observed+=1;
                            let weight=controls.map_or(0.,|w|w.get(i).copied().unwrap_or(f32::NAN));
                            if !weight.is_finite(){valid=false;break;}
                            if let Some(delta)=delta{if delta.len()!=n{valid=false;break;}
                                if weight!=0.{for (p,d)in positions.iter_mut().zip(delta){
                                    b.charge(24,c)?;for k in 0..3{p[k]+=d[k]*weight;}
                                }}
                            }
                        }
                        if !valid||observed!=morph_count{continue;}
                    }
                    if positions.iter().flatten().any(|v|!v.is_finite()){continue;}
                    let positions=positions.into_iter().map(|p|p.map(f64::from)).collect::<Vec<_>>();
                    let sets=primitive.attributes().filter_map(|(semantic,_)|if let gltf::Semantic::Joints(set)=semantic{Some(set)}else{None}).collect::<BTreeSet<_>>();
                    if sets.is_empty(){continue;}
                    let mut influences=vec![BTreeMap::<usize,f64>::new();n];let mut complete=true;
                    for set in sets{let (Some(j),Some(w))=(reader.read_joints(set),reader.read_weights(set))else{complete=false;break;};
                        let j=j.into_u16();let w=w.into_f32();if j.len()!=n||w.len()!=n{complete=false;break;}
                        for (i,(j,w)) in j.zip(w).enumerate(){b.charge(32,c)?;for k in 0..4{let joint=j[k]as usize;let weight=f64::from(w[k]);if joint>=palette.len()||!weight.is_finite()||weight<0.{complete=false;break;}if weight>0.{*influences[i].entry(joint).or_default()+=weight;}}}
                    }
                    if !complete||influences.iter().any(|r|(r.values().sum::<f64>()-1.).abs()>1e-5){continue;}
                    let indices=reader.read_indices().map(|v|v.into_u32().map(|i|i as usize).collect::<Vec<_>>()).unwrap_or_else(||(0..n).collect());
                    if indices.len()%3!=0||indices.iter().any(|i|*i>=n){continue;}
                    let mut remap=BTreeMap::<usize,usize>::new();let mut faces=Vec::new();let mut vertices=Vec::new();
                    for face in indices.chunks_exact(3){b.charge(64,c)?;let ids=[face[0],face[1],face[2]];
                        // A triangle under one and the same invertible
                        // joint transform cannot collapse. Every other
                        // actual skin mixture remains in the bank.
                        if influences[ids[0]].len()==1&&ids.iter().all(|i|influences[*i]==influences[ids[0]]){continue;}
                        let rest=area(ids.map(|i|point(rig.rest[node.index()],positions[i])));
                        if !rest.is_finite()||rest<=0.{continue;}
                        let mut triangle=[0;3];for(k,i)in ids.into_iter().enumerate(){
                            triangle[k]=*remap.entry(i).or_insert_with(||{let next=vertices.len();vertices.push(Vertex{point:positions[i],influences:influences[i].iter().map(|(&j,&w)|(j,w)).collect()});next});
                        }faces.push((triangle,rest));
                    }
                    if faces.is_empty(){continue;}
                    let contributions=vertices.iter().map(|v|v.influences.len()as u64).sum::<u64>();
                    bank.work=bank.work.checked_add((palette.len()as u64).checked_mul(128).and_then(|v|v.checked_add(contributions.checked_mul(32)?)).and_then(|v|v.checked_add((faces.len()as u64).checked_mul(48)?)).ok_or("E_LIMIT: real skin evaluation work")?).ok_or("E_LIMIT: complete pose surface evaluation work")?;
                    bank.memory=bank.memory.checked_add((vertices.len()as u64).checked_mul(64).and_then(|v|v.checked_add(contributions.checked_mul(16)?)).and_then(|v|v.checked_add((faces.len()as u64).checked_mul(48)?)).and_then(|v|v.checked_add((palette.len()as u64).checked_mul(160)?)).ok_or("E_LIMIT: actual retained mixed skin geometry")?).ok_or("E_LIMIT: complete skin geometry")?;
                    bank.faces=bank.faces.checked_add(faces.len()).ok_or("E_LIMIT: actual observed skin triangle roster")?;bank.primitives.push(Primitive{palette:palette.clone(),vertices,faces});
                }
            }Ok(bank)
        })?;
        if result.faces==0{return Ok(None);}
        b.reserve(result.memory)?;Ok(Some(result))
    }
    fn evaluate(&self,world:&[Matrix],b:&mut Numeric,c:&AtomicBool)->Result<Option<Metrics>>{
        if self.work>b.max_work.saturating_sub(b.work){return Ok(None);}
        let mut metric=Metrics{collapsed:0,minimum_ratio:f64::INFINITY};
        for part in &self.primitives{let memory=(part.palette.len()as u64).checked_mul(128).and_then(|v|v.checked_add((part.vertices.len()as u64).checked_mul(32)?)).ok_or("E_LIMIT: current surface evaluation memory")?;
            if memory>b.max_bytes.saturating_sub(b.live_bytes){return Ok(None);}
            b.with_live_scope(|b|->Result<()>{
                b.reserve(memory)?;let matrices=part.palette.iter().map(|(i,m)|mul(world[*i],*m)).collect::<Vec<_>>();b.charge(part.palette.len()as u64*128,c)?;
                let mut posed=Vec::with_capacity(part.vertices.len());
                for v in &part.vertices{let mut p=ZERO;for &(joint,w)in &v.influences{b.charge(32,c)?;p=add(p,scale(point(matrices[joint],v.point),w));}posed.push(p);}
                for &(face,rest)in &part.faces{b.charge(48,c)?;let ratio=area(face.map(|i|posed[i]))/rest;
                    if !ratio.is_finite()||ratio<=f64::EPSILON.sqrt(){metric.collapsed+=1;}
                    if ratio.is_finite(){metric.minimum_ratio=metric.minimum_ratio.min(ratio);}
                }Ok(())
            })?;
        }Ok(Some(metric))
    }
    /// Optional continuous transfer must agree with the actual independently
    /// sampled source-driven target skin, not merely its joint coefficients.
    /// The positional tolerance scales with real transformed contributions
    /// (including cancellation), rather than a fixed world-space distance.
    pub(super) fn same_transfer(&self,source:&Rig,source_pose:&[Quat],emitted:&Rig,emitted_pose:&[Quat],b:&mut Numeric,c:&AtomicBool)->Result<Option<usize>>{
        let scratch=(source.locals.len()as u64).checked_mul(256).ok_or("E_LIMIT: actual transfer pose comparison")?;
        if scratch>b.max_bytes.saturating_sub(b.live_bytes)||self.work.saturating_mul(2)>b.max_work.saturating_sub(b.work){return Ok(None);}
        b.with_live_scope(|b|->Result<Option<usize>>{
            b.reserve(scratch)?;
            let a=portable_world(source,source_pose,b,c)?;let z=portable_world(emitted,emitted_pose,b,c)?;
            let mut count=0usize;
            for part in &self.primitives{
                let memory=(part.palette.len()as u64).checked_mul(256).and_then(|v|v.checked_add(part.vertices.len()as u64*48)).ok_or("E_LIMIT: actual transfer skin scratch")?;
                if memory>b.max_bytes.saturating_sub(b.live_bytes){return Ok(None);}
                let changed=b.with_live_scope(|b|->Result<Option<usize>>{
                    b.reserve(memory)?;b.charge(part.palette.len()as u64*256,c)?;
                    let first=part.palette.iter().map(|(i,m)|mul(a[*i],*m)).collect::<Vec<_>>();
                    let second=part.palette.iter().map(|(i,m)|mul(z[*i],*m)).collect::<Vec<_>>();
                    let mut pa=Vec::new();let mut pz=Vec::new();
                    for vertex in &part.vertices{
                        let mut x=ZERO;let mut y=ZERO;let mut extent=0.;
                        for &(joint,w)in &vertex.influences{b.charge(96,c)?;
                            let v=scale(point(first[joint],vertex.point),w);let q=scale(point(second[joint],vertex.point),w);
                            extent+=norm(v).max(norm(q));x=add(x,v);y=add(y,q);
                        }
                        if !extent.is_finite()||norm(sub(x,y))>64.*f64::from(f32::EPSILON)*extent.max(f64::MIN_POSITIVE){return Ok(None);}
                        pa.push(x);pz.push(y);
                    }
                    for &(face,rest)in &part.faces{
                        b.charge(96,c)?;let a=area(face.map(|i|pa[i]))/rest;let z=area(face.map(|i|pz[i]))/rest;
                        if !z.is_finite()||z<=f64::EPSILON.sqrt()&&a>f64::EPSILON.sqrt(){return Ok(None);}
                    }
                    Ok(Some(pa.len()))
                })?;
                let Some(changed)=changed else{return Ok(None)};count=count.checked_add(changed).ok_or("E_LIMIT: observed transfer skin vertices")?;
            }
            Ok(Some(count))
        })
    }

    pub(super) fn nonworse(&self,initial:&Rig,proposed:&[Quat],trial_rig:&Rig,trial:&[Quat],b:&mut Numeric,c:&AtomicBool)->Result<bool>{
        let Some(a)=self.evaluate(&portable_world(initial,proposed,b,c)?,b,c)?else{return Ok(false);};
        let Some(z)=self.evaluate(&portable_world(trial_rig,trial,b,c)?,b,c)?else{return Ok(false);};
        Ok(z.collapsed<=a.collapsed)
    }
    pub(super) fn correct(&self,rig:&Rig,previous:&[Quat],proposed:&[Quat],targets:&[Option<Vec3>],camera:Option<&registered::Projection>,travel:Vec3,
        initial_error:f64,_new_error:f64,stats:&mut Correction,b:&mut Numeric,c:&AtomicBool)->Result<Option<(Vec<Quat>,f64)>>{
        let check_work=self.work.saturating_add(rig.order.len()as u64*144);
        if check_work>b.max_work.saturating_sub(b.work){stats.deferred+=1;return Ok(None);}
        let Some(after)=self.evaluate(&portable_world(rig,proposed,b,c)?,b,c)?else{stats.deferred+=1;return Ok(None);};
        stats.checked+=1;if after.collapsed==0{return Ok(None);}
        if check_work>b.max_work.saturating_sub(b.work){stats.deferred+=1;return Ok(None);}
        let Some(before)=self.evaluate(&portable_world(rig,previous,b,c)?,b,c)?else{stats.deferred+=1;return Ok(None);};
        if after.collapsed<=before.collapsed{return Ok(None);}
        // Keep searching only while physical work remains and the
        // intermediate quaternion differs representably from the previous
        // one. Never silently replace an authored closed/mirrored endpoint.
        let mut line=0.5;
        while line>f64::EPSILON&&check_work.saturating_add(rig.order.len()as u64*144)<b.max_work.saturating_sub(b.work){
            let trial=previous.iter().zip(proposed).map(|(&a,&z)|{let sign=if a.iter().zip(z).map(|(x,y)|x*y).sum::<f64>()<0.{-1.}else{1.};
                qnormalize(std::array::from_fn(|i|a[i]+line*(sign*z[i]-a[i])))}).collect::<Result<Vec<_>>>()?;
            let world=rig.world(&trial,b,c)?;let error=projected_error(rig,&world,targets,camera,travel);
            if error.is_finite()&&error<initial_error{
                let Some(metric)=self.evaluate(&portable_world(rig,&trial,b,c)?,b,c)?else{stats.deferred+=1;break;};
                if metric.collapsed<=before.collapsed&&metric.collapsed<after.collapsed{
                    stats.corrected+=1;stats.avoided+=after.collapsed-metric.collapsed;return Ok(Some((trial,error)));
                }
            }line*=0.5;
        }stats.unresolved+=1;Ok(None)
    }
}


#[cfg(test)]mod tests{
    use super::*;
    #[test]fn actual_mixed_joint_face_collapse_is_corrected_while_motion_advances()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<24,1<<25);
        let local=|translation|Local{translation,rotation:QID,scale:[1.;3]};
        let child=reconstruct([1.,0.,0.],QID,[1.;3]);
        let rig=Rig{scene:0,order:vec![0,1,2],parents:vec![None,Some(0),None],locals:vec![identity(),child,identity()],
            animated:vec![Some(local(ZERO)),Some(local([1.,0.,0.])),Some(local(ZERO))],joints:vec![0,1,2],joint_index:vec![Some(0),Some(1),Some(2)],
            joint_parents:vec![None,Some(0),None],rest:vec![identity(),child,identity()],bind_error:0.};
        let primitive=Primitive{palette:vec![(0,identity()),(2,identity())],vertices:[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]].into_iter()
            .map(|point|Vertex{point,influences:vec![(0,0.5),(1,0.5)]}).collect(),faces:vec![([0,1,2],1.)]};
        let bank=SkinQuality{primitives:vec![primitive],faces:1,work:496,memory:1024};
        let previous=vec![QID;3];let proposed=vec![[0.,0.,1.,0.],QID,QID];let targets=vec![None,Some([-1.,0.,0.]),None];
        let old=projected_error(&rig,&rig.world(&previous,&mut b,&c)?,&targets,None,ZERO);
        let new=projected_error(&rig,&rig.world(&proposed,&mut b,&c)?,&targets,None,ZERO);
        let mut stats=Correction::default();assert_eq!(bank.evaluate(&portable_world(&rig,&proposed,&mut b,&c)?,&mut b,&c)?.unwrap().collapsed,1);
        let (corrected,error)=bank.correct(&rig,&previous,&proposed,&targets,None,ZERO,old,new,&mut stats,&mut b,&c)?.expect("noncollapsed motion advance");
        assert!(error<old);assert_eq!(stats.corrected,1);assert_eq!(stats.avoided,1);
        assert_eq!(bank.evaluate(&portable_world(&rig,&corrected,&mut b,&c)?,&mut b,&c)?.unwrap().collapsed,0);
        Ok(())
    }
}
