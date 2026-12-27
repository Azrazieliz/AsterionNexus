//! Surface-driven terminal joint motion. Joint-center IK cannot constrain
//! a leaf's orientation. Bind actual reciprocal source raster anchors to
//! uniquely frontmost rigid terminal surface patches at the registered
//! original opening, then solve the editable leaf rotation from the
//! supported image trajectory, never by interpreting its name or pose.
use super::*;
use crate::native_geometry::{Bvh,Triangle};
use std::collections::BTreeMap;
type XY=[f64;2];
#[derive(Clone)]pub(super) struct Anchor{joint:usize,local:Vec3,pub screen:XY,heldout:bool}
pub(super) struct Opening{pub anchors:Vec<Anchor>}
impl Anchor{pub(super) fn joint_index(&self)->usize{self.joint}}
#[derive(Default)]pub(super) struct Witness{pub compared:usize,pub accepted:usize,pub samples:usize,pub fit_before:f64,pub fit_after:f64,pub held_before:f64,pub held_after:f64}
fn point(m:Matrix,p:Vec3)->Vec3{std::array::from_fn(|i|m[i][3]+(0..3).map(|k|m[i][k]*p[k]).sum::<f64>())}
impl Opening{
    pub(super) fn read(rig:&Rig,doc:&gltf::Document,bin:&[u8],camera:&registered::Projection,points:&[XY],b:&mut Numeric,c:&AtomicBool)->Result<Option<Self>>{
        if points.len()<3{return Ok(None);}
        let mut leaf=vec![true;rig.joints.len()];
        for parent in rig.joint_parents.iter().flatten(){leaf[*parent]=false;}
        // Root-only rigid objects already have a different motion semantics;
        // here a leaf must belong to an actual articulated parent.
        for(i,parent)in rig.joint_parents.iter().enumerate(){if parent.is_none(){leaf[i]=false;}}
        if !leaf.iter().any(|v|*v){return Ok(None);}
        let nodes=doc.nodes().collect::<Vec<_>>();
        let mut triangles=Vec::<Triangle>::new();let mut owners=Vec::<Option<(usize,bool)>>::new();
        for &node in &rig.order{let Some(mesh)=nodes[node].mesh()else{continue;};
            let palette=nodes[node].skin().map(|s|s.joints().map(|n|n.index()).collect::<Vec<_>>()).unwrap_or_default();
            for primitive in mesh.primitives(){
                // Unsupported geometry may be in front of a candidate;
                // do not silently omit it from the opening ray scene.
                if primitive.mode()!=gltf::mesh::Mode::Triangles||primitive.morph_targets().len()!=0{return Ok(None);}
                let reader=primitive.reader(|buf|if buf.index()==0{Some(bin)}else{None});
                let Some(raw)=reader.read_positions()else{return Ok(None)};
                let n=raw.len();b.reserve((n as u64).checked_mul(128).ok_or("E_LIMIT: terminal source vertex roster")?)?;
                let positions=raw.map(|p|point(rig.rest[node],p.map(f64::from))).collect::<Vec<_>>();
                let mut rigid=vec![None;n];
                if !palette.is_empty(){
                    let sets=primitive.attributes().filter_map(|(k,_)|if let gltf::Semantic::Joints(i)=k{Some(i)}else{None}).collect::<BTreeSet<_>>();
                    if sets.is_empty(){return Ok(None);}
                    let mut sum=vec![0.;n];let mut mixed=vec![false;n];
                    for set in sets{
                        let(Some(j),Some(w))=(reader.read_joints(set),reader.read_weights(set))else{return Ok(None)};
                        let j=j.into_u16();let w=w.into_f32();if j.len()!=n||w.len()!=n{return Ok(None);}
                        for(i,(j,w))in j.zip(w).enumerate(){b.charge(64,c)?;
                            for k in 0..4{let mass=f64::from(w[k]);let Some(&node)=palette.get(j[k]as usize)else{return Ok(None)};
                                if !mass.is_finite()||mass<0.{return Ok(None);}
                                if mass==0.{continue;}sum[i]+=mass;
                                let Some(joint)=rig.joint_index[node]else{return Ok(None)};
                                if rigid[i].is_some_and(|old|old!=joint){mixed[i]=true;}rigid[i]=Some(joint);
                            }
                        }
                    }
                    for i in 0..n{if (sum[i]-1.).abs()>1e-5{return Ok(None);}
                        if mixed[i]||rigid[i].is_some_and(|j|!leaf[j]){rigid[i]=None;}}
                }
                let ids=reader.read_indices().map(|v|v.into_u32().map(|i|i as usize).collect::<Vec<_>>()).unwrap_or_else(||(0..n).collect());
                if ids.len()%3!=0||ids.iter().any(|&i|i>=n){return Ok(None);}
                b.reserve((ids.len()as u64).checked_mul(64).ok_or("E_LIMIT: complete terminal opening triangle bank")?)?;
                let opaque=primitive.material().alpha_mode()==gltf::material::AlphaMode::Opaque;
                for f in ids.chunks_exact(3){b.charge(64,c)?;
                    let p=[positions[f[0]],positions[f[1]],positions[f[2]]];
                    if norm(cross(sub(p[1],p[0]),sub(p[2],p[0])))==0.{continue;}
                    triangles.push(p);
                    owners.push(rigid[f[0]].filter(|j|opaque&&rigid[f[1]]==Some(*j)&&rigid[f[2]]==Some(*j)).map(|j|(j,primitive.material().double_sided())));
                }
            }
        }
        if triangles.is_empty()||owners.iter().all(Option::is_none){return Ok(None);}
        let tree=Bvh::build(triangles.len(),8,|i|Ok(triangles[i]),b,c)?;
        let mut anchors=Vec::new();
        for &screen in points{
            let Some((ray,interval))=camera.ray(screen)else{continue;};
            let Some(hit)=tree.closest(ray,interval,&[],b,c)?else{continue;};
            let Some((joint,double_sided))=owners[hit.index]else{continue;};
            if !hit.front_facing&&!double_sided{continue;}
            if hit.barycentric_bounds.iter().any(|v|v[0]<=0.){continue;}
            // A coincident competing face cannot establish a unique
            // surface correspondence. The real first-hit ray is otherwise
            // independent of the acquired optical flow.
            if tree.closest(ray,interval,&[hit.index],b,c)?.is_some_and(|z|z.parameter_bounds[0]<=hit.parameter_bounds[1]){continue;}
            let local=point(inverse(rig.rest[rig.joints[joint]])?,hit.position);
            anchors.push(Anchor{joint,local,screen,heldout:false});
        }
        // Multiple actual points must constrain a joint, never one ray.
        let mut counts=BTreeMap::<usize,usize>::new();for a in &anchors{*counts.entry(a.joint).or_default()+=1;}
        anchors.retain(|a|counts[&a.joint]>=3);
        let mut sequence=BTreeMap::<usize,usize>::new();for a in &mut anchors{let index=sequence.entry(a.joint).or_default();a.heldout=*index%3==2;*index+=1;}
        Ok((!anchors.is_empty()).then_some(Self{anchors}))
    }
}
fn error(camera:&registered::Projection,parent:Matrix,local:Local,pose:Quat,travel:Vec3,points:&[(Vec3,Vec3)])->Option<f64>{
    let rotation=qnormalize(qmul(pose,local.rotation)).ok()?.map(|v|v as f32 as f64);
    let world=mul(parent,reconstruct(local.translation,qnormalize(rotation).ok()?,local.scale));
    points.iter().try_fold(0.,|sum,(p,target)|camera.residual(add(point(world,*p),travel),*target).map(|v|sum+v.0))
}
fn fit(camera:&registered::Projection,parent:Matrix,local:Local,start:Quat,travel:Vec3,measured:&[(Vec3,Vec3,bool)],b:&mut Numeric,c:&AtomicBool)->Result<Option<(Quat,[f64;4])>>{
    if measured.len()<3{return Ok(None);}
    // Fixed fit/heldout separation before any pose proposal. At least
    // two nonparallel real local lever arms determine a usable fit.
    let (fit,held):(Vec<_>,Vec<_>)=measured.iter().copied().partition(|(_,_,heldout)|!*heldout);
    let fit=fit.into_iter().map(|(p,t,_)|(p,t)).collect::<Vec<_>>();let held=held.into_iter().map(|(p,t,_)|(p,t)).collect::<Vec<_>>();
    if held.is_empty()||!fit.iter().any(|(a,_)|fit.iter().any(|(z,_)|norm(cross(*a,*z))>f64::EPSILON*norm(*a)*norm(*z)*32.)){return Ok(None);}
    let Some(initial)=error(camera,parent,local,start,travel,&fit)else{return Ok(None)};
    let Some(held_before)=error(camera,parent,local,start,travel,&held)else{return Ok(None)};
    let mut current=start;let mut cost=initial;let mut step=0.25f64;
    // Local continuous perturbation of the *actual* terminal quaternion.
    // Select by fit only, then independently verify measured heldout anchors.
    while step>=1e-4{
        let mut best=None::<(Quat,f64)>;
        for axis in [[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]]{for sign in [-1.,1.]{
            b.charge((fit.len()as u64).checked_mul(384).ok_or("E_LIMIT: actual terminal surface fit work")?,c)?;
            let proposal=qnormalize(qmul(qstep(axis,sign*step),current))?;
            if let Some(v)=error(camera,parent,local,proposal,travel,&fit){if v<cost&&best.as_ref().is_none_or(|(_,old)|v<*old){best=Some((proposal,v));}}
        }}
        if let Some((next,z))=best{let gain=cost-z;current=next;cost=z;if gain<=f64::EPSILON*initial.max(1.)*32.{step*=0.5;}}
        else{step*=0.5;}
    }
    let Some(held_after)=error(camera,parent,local,current,travel,&held)else{return Ok(None)};
    if cost>=initial||held_after>=held_before{return Ok(None);}
    Ok(Some((current,[initial,cost,held_before,held_after])))
}
pub(super) fn refine(opening:&Opening,rig:&Rig,initial:&[Quat],targets:&[Option<XY>],camera:&registered::Projection,travel:Vec3,
    skin:Option<&skin_quality::SkinQuality>,contact:Option<&contact_stage::Stage>,w:&mut Witness,b:&mut Numeric,c:&AtomicBool)->Result<Option<Vec<Quat>>>{
    let limit=b.max_work;b.max_work=b.work.saturating_add(limit.saturating_sub(b.work)/8);
    let result=b.with_live_scope(|b|->Result<Option<(Vec<Quat>,Witness)>>{
        let world=rig.world(initial,b,c)?;
        let mut groups=BTreeMap::<usize,Vec<(Vec3,Vec3,bool)>>::new();
        for(a,target)in opening.anchors.iter().zip(targets){
            if let Some(p)=target{groups.entry(a.joint).or_default().push((a.local,camera.target(*p),a.heldout));}
        }
        let mut proposal=initial.to_vec();let mut proof=Witness::default();
        for(joint,points)in groups{
            proof.compared+=1;
            let node=rig.joints[joint];let parent=rig.parents[node].map_or(identity(),|n|world[n]);
            if let Some((rotation,errors))=fit(camera,parent,rig.animated[node].unwrap(),initial[joint],travel,&points,b,c)?{
                proposal[joint]=rotation;proof.accepted+=1;proof.samples+=points.len();
                proof.fit_before+=errors[0];proof.fit_after+=errors[1];proof.held_before+=errors[2];proof.held_after+=errors[3];
            }
        }
        if proof.accepted==0{return Ok(None);}
        // Terminal rotations cannot alter any other joint origin. Retain
        // accepted mixed-skin and cross-domain contact evidence as well.
        if let Some(bank)=skin{if !bank.nonworse(rig,initial,rig,&proposal,b,c)?{return Ok(None);}}
        if let Some(bank)=contact{if !bank.nonworse(rig,initial,&proposal,b,c)?{return Ok(None);}}
        Ok(Some((proposal,proof)))
    });b.max_work=limit;
    match result{
        Ok(Some((proposal,proof)))=>{w.compared+=proof.compared;w.accepted+=proof.accepted;w.samples+=proof.samples;w.fit_before+=proof.fit_before;w.fit_after+=proof.fit_after;w.held_before+=proof.held_before;w.held_after+=proof.held_after;Ok(Some(proposal))},
        Ok(None)=>Ok(None),
        Err(e)if ["E_BUDGET","E_LIMIT","E_RESOURCE"].iter().any(|code|e.to_string().contains(code))=>Ok(None),
        Err(e)=>Err(e),
    }
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn actual_leaf_surface_points_recover_unobserved_center_rotation_with_heldout_support()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<25,1<<26);
        let camera=registered::Projection::terminal_fixture();
        let local=Local{translation:[0.2,-0.1,0.],rotation:QID,scale:[1.,1.,1.]};
        let parent=reconstruct([0.1,0.2,0.],QID,[1.,1.,1.]);
        let actual=qstep([0.,0.,1.],0.5);
        let world=mul(parent,reconstruct(local.translation,actual,local.scale));
        let points=[[0.4,0.1,0.],[0.1,0.5,0.],[-0.35,0.1,0.],[-0.1,-0.4,0.],[0.3,-0.3,0.],[-0.2,0.3,0.]];
        let measured=points.into_iter().enumerate().map(|(i,p)|Ok((p,camera.target(camera.screen(point(world,p)).ok_or("actual visible fixture surface")?),i%3==2))).collect::<Result<Vec<_>>>()?;
        let (recovered,errors)=fit(&camera,parent,local,QID,ZERO,&measured,&mut b,&c)?.expect("actual heldout supported terminal rotation");
        assert!(errors[1]<errors[0]*0.1&&errors[3]<errors[2]*0.1,"{errors:?}");
        let before=mul(parent,reconstruct(local.translation,QID,local.scale));
        let after=mul(parent,reconstruct(local.translation,recovered,local.scale));
        assert_eq!(origin(before),origin(after));assert_ne!(point(before,points[0]),point(after,points[0]));
        assert!(fit(&camera,parent,local,QID,ZERO,&measured[..2],&mut b,&c)?.is_none());
        Ok(())
    }
}
