//! Independent actual source GLB surface crossing observation for articulated
//! motion against other skin subjects and unskinned environment geometry.
//! Source palettes and original geometry are retained, not reconstructed.
use super::*;
use crate::native_geometry::{Bvh,Triangle};
struct Vertex{point:Vec3,influences:Vec<(usize,f64)>}
struct Part{node:usize,palette:Vec<(usize,Matrix)>,vertices:Vec<Vertex>,faces:Vec<[usize;3]>}
pub(super) struct Stage{parts:Vec<Part>,faces:Vec<[usize;3]>,domains:Vec<usize>}
#[derive(Default)]pub(super) struct Witness{pub checked:usize,pub corrected:usize,pub unresolved:usize,pub deferred:usize,pub avoided:usize}
impl Witness{
    pub(super) fn report(&self,stage:&Stage)->Value{json!({"schema":"asterion.e04-actual-transverse-stage-contact/1",
        "originalTriangleFaces":stage.faces.len(),"independentDomains":stage.domains.iter().copied().collect::<BTreeSet<_>>().len(),
        "evaluatedPresentationSamples":self.checked,"correctedSamples":self.corrected,"unresolvedSamples":self.unresolved,"resourceDeferredSamples":self.deferred,
        "newTransverseFaceCrossingsAvoided":self.avoided,"originalSkinGeometryUnmodified":true,"tangentialAndCoplanarContactNotVetoed":true,
        "closedAndMirroredEndpointsRetained":true,"continuousSweptContactEstablished":false,"penetrationClassified":false,"independentCapturedContactEstablished":false})}
}
fn portable(rig:&Rig,pose:&[Quat],b:&mut Numeric,c:&AtomicBool)->Result<Vec<Matrix>>{
    let mut copy=rig.clone();
    for j in copy.animated.iter_mut().flatten(){j.translation=j.translation.map(|v|v as f32 as f64);}
    skin_quality::portable_world(&copy,pose,b,c)
}
fn point(m:Matrix,p:Vec3)->Vec3{std::array::from_fn(|i|m[i][3]+(0..3).map(|k|m[i][k]*p[k]).sum::<f64>())}
fn domain(rig:&Rig,node:usize,subjects:Option<&subject_roots::Roots>)->usize{
    let mut current=Some(node);
    while let Some(i)=current{if let Some(j)=rig.joint_index[i]{return subjects.map_or(0,|s|s.owner[j]);}current=rig.parents[i];}
    usize::MAX
}
impl Stage{
    pub(super) fn read(rig:&Rig,doc:&gltf::Document,bin:&[u8],subjects:Option<&subject_roots::Roots>,b:&mut Numeric,c:&AtomicBool)->Result<Option<Self>>{
        Self::read_impl(rig,doc,bin,subjects,true,b,c)
    }
    pub(super) fn read_complete(rig:&Rig,doc:&gltf::Document,bin:&[u8],subjects:Option<&subject_roots::Roots>,b:&mut Numeric,c:&AtomicBool)->Result<Option<Self>>{
        Self::read_impl(rig,doc,bin,subjects,false,b,c)
    }
    fn read_impl(rig:&Rig,doc:&gltf::Document,bin:&[u8],subjects:Option<&subject_roots::Roots>,require_multiple_domains:bool,b:&mut Numeric,c:&AtomicBool)->Result<Option<Self>>{
        let active=rig.order.iter().copied().collect::<BTreeSet<_>>();
        // Entire active source triangle roster; no arbitrary face subset.
        // The validated optional checker admits constant source morphs
        // before skinning. Dynamic morph trajectories use the combined
        // evaluator; nontriangle geometry or insufficient grants defer.
        let mut estimated=0u64;
        for node in doc.nodes().filter(|n|active.contains(&n.index())){
            if let Some(mesh)=node.mesh(){for p in mesh.primitives(){
                if p.mode()!=gltf::mesh::Mode::Triangles{return Ok(None);}
                let morphs=p.morph_targets().len() as u64;
                let defaults=node.weights().or_else(||mesh.weights());
                if defaults.is_some_and(|r|r.len()as u64!=morphs||r.iter().any(|v|!v.is_finite())){return Ok(None);}
                b.charge(morphs.checked_mul(16).ok_or("E_LIMIT: actual constant morph roster")?,c)?;
                let active_morphs=defaults.map_or(0,|r|r.iter().filter(|v|**v!=0.).count())as u64;

                let n=p.get(&gltf::Semantic::Positions).map_or(0,|a|a.count())as u64;
                let sets=p.attributes().filter(|(a,_)|matches!(a,gltf::Semantic::Joints(_))).count()as u64;
                let ids=p.indices().map_or(n,|a|a.count()as u64);
                let joints=node.skin().map_or(0,|s|s.joints().len())as u64;
                estimated=estimated.checked_add(n.checked_mul(128+sets*128).and_then(|v|v.checked_add(n.checked_mul(active_morphs.checked_mul(32)?)?)).and_then(|v|v.checked_add(ids.checked_mul(64)?)).and_then(|v|v.checked_add(joints.checked_mul(256)?)).ok_or("E_LIMIT: actual contact stage roster")?).ok_or("E_LIMIT: actual contact stage roster")?;
            }}
        }
        if estimated==0||estimated>b.max_bytes.saturating_sub(b.live_bytes)/4||estimated>b.max_work.saturating_sub(b.work)/4{return Ok(None);}
        let state=b.with_live_scope(|b|->Result<Option<Self>>{
            b.reserve(estimated)?;
            let mut out=Self{parts:vec![],faces:vec![],domains:vec![]};let mut offset=0usize;
            for node in doc.nodes().filter(|n|active.contains(&n.index())){let Some(mesh)=node.mesh()else{continue};
                let (palette,owner)=if let Some(skin)=node.skin(){
                    let joints=skin.joints().map(|n|n.index()).collect::<Vec<_>>();
                    let inv=skin.reader(|buf|if buf.index()==0{Some(bin)}else{None}).read_inverse_bind_matrices().map(|m|m.map(ordinary_matrix).collect::<Vec<_>>()).unwrap_or_else(||vec![identity();joints.len()]);
                    if joints.len()!=inv.len()||joints.is_empty(){return Ok(None);}
                    let owner=domain(rig,joints[0],subjects);if joints.iter().any(|&j|domain(rig,j,subjects)!=owner){return Ok(None);}
                    (joints.into_iter().zip(inv).collect::<Vec<_>>(),owner)
                }else{(Vec::new(),domain(rig,node.index(),subjects))};
                for primitive in mesh.primitives(){
                    let reader=primitive.reader(|buf|if buf.index()==0{Some(bin)}else{None});
                    let Some(raw)=reader.read_positions()else{return Ok(None)};
                    let mut vertices=raw.map(|p|Vertex{point:p.map(f64::from),influences:Vec::new()}).collect::<Vec<_>>();
                    let n=vertices.len();
                    // A model's ordinary base/rest expression is part of
                    // its actual contact surface. Static glTF morph weights
                    // apply before the inherited skin, so a face or shape
                    // roster no longer disables unrelated body contact.
                    // Dynamic morph production uses its own combined
                    // geometry checker; this stage only sees fixed weights.
                    let defaults=node.weights().or_else(||mesh.weights());
                    let targets=primitive.morph_targets().len();
                    if defaults.is_some_and(|v|v.len()!=targets){return Ok(None)}
                    for (target,(positions,_,_)) in reader.read_morph_targets().enumerate(){
                        b.charge(16,c)?;
                        let weight=defaults.map_or(0.,|w|f64::from(w[target]));
                        if !weight.is_finite(){return Ok(None)}
                        if weight==0.{continue}
                        if let Some(positions)=positions{
                            if positions.len()!=n{return Ok(None)}
                            for (v,d) in vertices.iter_mut().zip(positions){
                                b.charge(32,c)?;
                                v.point=add(v.point,scale(d.map(f64::from),weight));
                                if v.point.iter().any(|x|!x.is_finite()){return Ok(None)}
                            }
                        }
                    }
                    if !palette.is_empty(){
                        let sets=primitive.attributes().filter_map(|(semantic,_)|if let gltf::Semantic::Joints(set)=semantic{Some(set)}else{None}).collect::<BTreeSet<_>>();
                        if sets.is_empty(){return Ok(None);}
                        for set in sets{
                            let(Some(j),Some(w))=(reader.read_joints(set),reader.read_weights(set))else{return Ok(None)};
                            let j=j.into_u16();let w=w.into_f32();if j.len()!=n||w.len()!=n{return Ok(None);}
                            for(i,(j,w))in j.zip(w).enumerate(){b.charge(64,c)?;
                                for k in 0..4{let joint=j[k]as usize;let mass=f64::from(w[k]);
                                    if joint>=palette.len()||!mass.is_finite()||mass<0.{return Ok(None);}
                                    if mass>0.{vertices[i].influences.push((joint,mass));}
                                }
                            }
                        }
                        if vertices.iter().any(|v|(v.influences.iter().map(|v|v.1).sum::<f64>()-1.).abs()>1e-5){return Ok(None);}
                    }
                    let indices=reader.read_indices().map(|v|v.into_u32().map(|i|i as usize).collect::<Vec<_>>()).unwrap_or_else(||(0..n).collect());
                    if indices.len()%3!=0||indices.iter().any(|&i|i>=n){return Ok(None);}
                    let mut faces=Vec::new();for tri in indices.chunks_exact(3){b.charge(32,c)?;let face=[tri[0],tri[1],tri[2]];
                        if face[0]==face[1]||face[1]==face[2]||face[2]==face[0]{return Ok(None);}
                        faces.push(face);out.faces.push(face.map(|i|offset+i));out.domains.push(owner);
                    }
                    offset=offset.checked_add(n).ok_or("E_LIMIT: complete contact vertices")?;
                    out.parts.push(Part{node:node.index(),palette:palette.clone(),vertices,faces});
                }
            }
            if out.faces.is_empty()||require_multiple_domains&&out.domains.iter().copied().collect::<BTreeSet<_>>().len()<2{return Ok(None);}
            Ok(Some(out))
        });
        match state{
            Ok(state)=>{if state.is_some(){b.reserve(estimated)?;}Ok(state)},
            Err(e) if ["E_RESOURCE","E_LIMIT","E_BUDGET"].iter().any(|code|e.to_string().contains(code))=>Ok(None),
            Err(e)=>Err(e)
        }
    }
    fn triangles(&self,world:&[Matrix],b:&mut Numeric,c:&AtomicBool)->Result<Vec<Triangle>>{
        let mut output=Vec::with_capacity(self.faces.len());
        for part in &self.parts{
            let palettes=part.palette.iter().map(|(i,m)|mul(world[*i],*m)).collect::<Vec<_>>();
            b.charge(palettes.len()as u64*128,c)?;
            let mut vertices=Vec::with_capacity(part.vertices.len());
            for v in &part.vertices{
                b.charge(32+v.influences.len()as u64*64,c)?;
                let p=if palettes.is_empty(){point(world[part.node],v.point)}else{
                    v.influences.iter().fold(ZERO,|p,&(i,m)|add(p,scale(point(palettes[i],v.point),m)))
                };
                vertices.push(p);
            }
            for face in &part.faces{b.charge(48,c)?;output.push(face.map(|i|vertices[i]));}
        }
        Ok(output)
    }
    /// Complete posed source triangles, including actual all-influence skin
    /// and independent or unskinned geometry. No selected-face subset.
    pub(super) fn interpolation_geometry(&self,rig:&Rig,pose:&[Quat],b:&mut Numeric,c:&AtomicBool)->Result<Vec<Triangle>>{
        self.triangles(&portable(rig,pose,b,c)?,b,c)
    }
    pub(super) fn face_roster(&self)->&[[usize;3]]{&self.faces}
    fn tree(&self,rig:&Rig,pose:&[Quat],b:&mut Numeric,c:&AtomicBool)->Result<Bvh>{
        let world=portable(rig,pose,b,c)?;
        let triangles=self.triangles(&world,b,c)?;
        Bvh::build(triangles.len(),8,|i|Ok(triangles[i]),b,c)
    }
    /// Optional synthesized-motion hints must not introduce or remove
    /// certified source transverse intersections relative to the already
    /// accepted observed pose. No guess when the check cannot complete.
    pub(super) fn nonworse(&self,rig:&Rig,original:&[Quat],candidate:&[Quat],b:&mut Numeric,c:&AtomicBool)->Result<bool>{
        self.same_incidence(rig,original,rig,candidate,b,c)
    }
    /// The same complete triangle roster must preserve cross-domain
    /// transverse incidence even when local translation changes.
    pub(super) fn same_incidence(&self,original_rig:&Rig,original:&[Quat],candidate_rig:&Rig,candidate:&[Quat],b:&mut Numeric,c:&AtomicBool)->Result<bool>{
        b.with_live_scope(|b|{
            let memory=(self.faces.len()as u64).checked_mul(512).and_then(|v|v.checked_add(4<<20)).ok_or("E_LIMIT: actual pose bridge contact workspace")?;
            if memory>b.max_bytes.saturating_sub(b.live_bytes){return Ok(false);}
            b.reserve(memory)?;let a=self.tree(original_rig,original,b,c)?;let z=self.tree(candidate_rig,candidate,b,c)?;
            Ok(a.cross_transverse_delta(&z,&self.faces,&self.domains,b,c)?["sameExactFaceContactIncidence"]==true)
        })
    }
    /// Compare actual sampled transverse crossing incidence; do not veto
    /// ordinary new boundary touch. Only accept a smaller motion step that
    /// still improves actual projected evidence and retains old crossings
    /// (their original significance is unknown).
    pub(super) fn correct(&self,old_rig:&Rig,new_rig:&Rig,previous:&[Quat],proposed:&[Quat],targets:&[Option<Vec3>],
        camera:Option<&registered::Projection>,travel:Vec3,subjects:Option<&subject_roots::Roots>,old_roots:&[Vec3],new_roots:&[Vec3],
        skin:Option<&skin_quality::SkinQuality>,stats:&mut Witness,b:&mut Numeric,c:&AtomicBool)->Result<Option<(Vec<Quat>,Vec<Vec3>,f64)>>{
        let memory=(self.faces.len()as u64).checked_mul(512).and_then(|v|v.checked_add(4<<20)).ok_or("E_LIMIT: actual staged contact workspace")?;
        if memory>b.max_bytes.saturating_sub(b.live_bytes){stats.deferred+=1;return Ok(None);}
        let work_limit=b.max_work;let remaining=work_limit.saturating_sub(b.work);
        if remaining<(self.faces.len()as u64).saturating_mul(512){stats.deferred+=1;return Ok(None);}
        // Optional stage geometry may not exhaust the existing solver's
        // remaining required output. Meter exactly and retain the candidate
        // if the independently bounded check cannot complete.
        b.max_work=b.work.saturating_add(remaining/4);
        let result=b.with_live_scope(|b|->Result<Option<(Vec<Quat>,Vec<Vec3>,f64)>>{
            b.reserve(memory)?;
            let before=self.tree(old_rig,previous,b,c)?;let mut after=self.tree(new_rig,proposed,b,c)?;
            let delta=before.cross_transverse_delta(&after,&self.faces,&self.domains,b,c)?;
            let introduced=index(&delta["introducedExactCrossFaceContacts"])?;
            stats.checked+=1;if introduced==0{return Ok(None);}
            let baseline=projected_error(old_rig,&old_rig.world(previous,b,c)?,targets,camera,travel);
            let mut factor=0.5;
            while factor>f64::EPSILON{
                let trial=previous.iter().zip(proposed).map(|(&a,&z)|{
                    let sign=if dot([a[0],a[1],a[2]],[z[0],z[1],z[2]])+a[3]*z[3]<0.{-1.}else{1.};
                    qnormalize(std::array::from_fn(|i|a[i]+factor*(sign*z[i]-a[i])))
                }).collect::<Result<Vec<_>>>()?;
                let roots=old_roots.iter().zip(new_roots).map(|(&a,&z)|add(a,scale(sub(z,a),factor))).collect::<Vec<_>>();
                let mut posed=new_rig.clone();if let Some(s)=subjects{s.update(new_rig,&mut posed,&roots);}
                let error=projected_error(&posed,&posed.world(&trial,b,c)?,targets,camera,travel);
                if error.is_finite()&&error<baseline{
                    let world=portable(&posed,&trial,b,c)?;
                    let triangles=self.triangles(&world,b,c)?;
                    after.refit(|i|Ok(triangles[i]),b,c)?;
                    let delta=before.cross_transverse_delta(&after,&self.faces,&self.domains,b,c)?;
                    if delta["introducedExactCrossFaceContacts"]==0&&delta["lostExactCrossFaceContacts"]==0{
                        if let Some(skin)=skin{
                            if !skin.nonworse(new_rig,proposed,&posed,&trial,b,c)?{factor*=0.5;continue;}
                        }
                        stats.corrected+=1;stats.avoided+=introduced;return Ok(Some((trial,roots,error)));
                    }
                }
                factor*=0.5;
            }stats.unresolved+=1;Ok(None)
        });
        b.max_work=work_limit;
        match result{Err(e)if ["E_RESOURCE","E_LIMIT","E_BUDGET","E_GEOMETRY: degenerate"].iter().any(|code|e.to_string().contains(code))=>{stats.deferred+=1;Ok(None)},r=>r}
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn articulated_swing_avoids_new_transverse_scene_crossing_and_still_advances()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<27,1<<30);
        let root=reconstruct([-1.5,0.,0.],QID,[1.;3]);let child=reconstruct([0.,2.,0.],QID,[1.;3]);
        let l=|translation|Local{translation,rotation:QID,scale:[1.;3]};
        let rig=Rig{scene:0,order:vec![0,1,2],parents:vec![None,Some(0),None],locals:vec![root,child,identity()],
            animated:vec![Some(l([-1.5,0.,0.])),Some(l([0.,2.,0.])),None],joints:vec![0,1],joint_index:vec![Some(0),Some(1),None],
            joint_parents:vec![None,Some(0)],rest:vec![root,mul(root,child),identity()],bind_error:0.};
        let actor=Part{node:0,palette:vec![(0,identity())],vertices:[[0.,0.,0.],[0.,2.,0.],[-0.2,0.,0.]].into_iter().map(|point|Vertex{point,influences:vec![(0,1.)]}).collect(),faces:vec![[0,1,2]]};
        let ground=Part{node:2,palette:vec![],vertices:[[0.,-2.,-1.],[0.,2.,-1.],[0.,0.,1.]].into_iter().map(|point|Vertex{point,influences:vec![]}).collect(),faces:vec![[0,1,2]]};
        let bank=Stage{parts:vec![actor,ground],faces:vec![[0,1,2],[3,4,5]],domains:vec![0,usize::MAX]};
        let before=[QID;2];let after=[qstep([0.,0.,1.],-std::f64::consts::FRAC_PI_2),QID];
        let target=[None,Some([0.5,0.,0.])];let mut stats=Witness::default();
        let first=bank.tree(&rig,&before,&mut b,&c)?;
        let last=bank.tree(&rig,&after,&mut b,&c)?;
        assert_eq!(first.cross_transverse_delta(&last,&bank.faces,&bank.domains,&mut b,&c)?["introducedExactCrossFaceContacts"],1);
        let baseline=projected_error(&rig,&rig.world(&before,&mut b,&c)?,&target,None,ZERO);
        let (trial,_,error)=bank.correct(&rig,&rig,&before,&after,&target,None,ZERO,None,&[],&[],None,&mut stats,&mut b,&c)?.expect("actual collision-avoiding advancing pose");
        assert!(error<baseline);assert_eq!(stats.corrected,1);assert_eq!(stats.avoided,1);
        let z=bank.tree(&rig,&trial,&mut b,&c)?;
        assert_eq!(first.cross_transverse_delta(&z,&bank.faces,&bank.domains,&mut b,&c)?["introducedExactCrossFaceContacts"],0);
        Ok(())
    }
}
