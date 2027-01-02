//! General E03 → E04 native rig application, independent of the historical
//! translation-only open-strip interchange. Preserve every original BIN
//! byte, mesh/material/skin ordinal and authored rest TRS. Apply actual
//! E04/K06 observed screen motion through the full affine hierarchy and
//! append standard quaternion tracks, never substitute a fabricated rig.
use crate::{owned_inference::Budget as Numeric,owned_spatial_corpus_surface::rig::{identity,inverse,mul,reconstruct,Matrix},operative::Budget,Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{collections::{BTreeMap,BTreeSet},sync::{Arc,atomic::AtomicBool}};
#[path="native_animation_general_stage.rs"]mod stage;
#[path="native_animation_motion_field.rs"]mod motion_field;
#[path="native_animation_registered_camera.rs"]mod registered;
#[path="native_animation_visibility.rs"]mod visibility;
#[path="native_animation_responsive_bank.rs"]mod responsive_bank;
#[path="native_animation_root_continuation.rs"]mod root_continuation;
#[path="native_animation_skin_quality.rs"]mod skin_quality;
#[path="native_animation_subject_roots.rs"]mod subject_roots;
#[path="native_animation_contact_stage.rs"]mod contact_stage;
#[path="native_animation_interpolated_rig.rs"]mod interpolated_rig;
#[path="native_animation_pose_bridges.rs"]mod pose_bridges;
#[path="native_animation_terminal_motion.rs"]mod terminal_motion;
#[path="native_animation_morph_motion.rs"]mod morph_motion;
#[path="native_animation_direct_actions.rs"]pub(super) mod direct_actions;
#[path="native_animation_retarget.rs"]mod retarget;
#[path="native_animation_motion_composition.rs"]mod motion_composition;
#[path="native_animation_original_scene.rs"]mod original_scene;
#[path="native_animation_observed_cycle.rs"]mod observed_cycle;
#[path="native_animation_surface_rig.rs"]mod surface_rig;
#[path="native_animation_morph_transfer.rs"]mod morph_transfer;
#[path="native_animation_avatar_speech.rs"]mod avatar_speech;
type Vec3=[f64;3];type Quat=[f64;4];
const ZERO:Vec3=[0.;3];const QID:Quat=[0.,0.,0.,1.];
fn index(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_SCOPE: actual GLB ordinal")?)?)}
fn rows(v:&Value)->Result<&Vec<Value>>{v.as_array().ok_or_else(||"E_SHAPE: actual GLB collection".into())}
fn finite(v:&Value)->Result<f64>{v.as_f64().filter(|v|v.is_finite()).ok_or_else(||"E_NUMERIC: actual finite rig motion".into())}
fn add(a:Vec3,z:Vec3)->Vec3{std::array::from_fn(|i|a[i]+z[i])}
fn sub(a:Vec3,z:Vec3)->Vec3{std::array::from_fn(|i|a[i]-z[i])}
fn scale(a:Vec3,x:f64)->Vec3{a.map(|v|v*x)}
fn dot(a:Vec3,z:Vec3)->f64{(0..3).map(|i|a[i]*z[i]).sum()}
fn cross(a:Vec3,z:Vec3)->Vec3{[a[1]*z[2]-a[2]*z[1],a[2]*z[0]-a[0]*z[2],a[0]*z[1]-a[1]*z[0]]}
fn norm(a:Vec3)->f64{a[0].hypot(a[1]).hypot(a[2])}
fn qnormalize(q:Quat)->Result<Quat>{let n=q.iter().fold(0f64,|z,v|z.hypot(*v));if !n.is_finite()||n==0.{return Err("E_NUMERIC: actual local rotation".into());}Ok(q.map(|v|v/n))}
fn qmul(a:Quat,z:Quat)->Quat{let av=[a[0],a[1],a[2]];let zv=[z[0],z[1],z[2]];let v=add(add(scale(zv,a[3]),scale(av,z[3])),cross(av,zv));[v[0],v[1],v[2],a[3]*z[3]-dot(av,zv)]}
fn qstep(axis:Vec3,angle:f64)->Quat{let v=scale(axis,(angle/2.).sin()/norm(axis));[v[0],v[1],v[2],(angle/2.).cos()]}
fn origin(m:Matrix)->Vec3{[m[0][3],m[1][3],m[2][3]]}
fn ordinary_matrix(m:[[f32;4];4])->Matrix{std::array::from_fn(|r|std::array::from_fn(|c|f64::from(m[c][r])))}
fn bounded_error(a:Matrix,z:Matrix)->f64{(0..4).flat_map(|r|(0..4).map(move|c|(a[r][c]-z[r][c]).abs())).fold(0.,f64::max)}
#[derive(Clone,Copy)]struct Local{translation:Vec3,rotation:Quat,scale:Vec3}
// Only a genuinely representable affine joint may become editable TRS.
// Check the actual binary32 node transform, including signed scale and
// original translation. A rotated nonuniform scale is fine; shear is not.
fn matrix_joint_local(original:Matrix,local:Local)->Result<Local>{
    if original[3]!=[0.,0.,0.,1.]||original.iter().flatten().any(|v|!v.is_finite()){return Err("E_EVIDENCE: original joint matrix is not finite affine".into());}
    let reconstructed=reconstruct(local.translation,local.rotation,local.scale);
    for col in 0..3{
        let magnitude=(0..3).map(|r|original[r][col].abs()).fold(0.,f64::max);
        let tolerance=8.*f64::from(f32::EPSILON)*magnitude.max(f64::MIN_POSITIVE);
        if (0..3).any(|r|(reconstructed[r][col]-original[r][col]).abs()>tolerance){return Err("E_CAPABILITY: original joint matrix is not representable as editable TRS".into());}
    }
    if origin(original)!=local.translation{return Err("E_EVIDENCE: original joint translation changed during decomposition".into());}
    Ok(local)
}
#[derive(Clone)]struct Rig{scene:usize,order:Vec<usize>,parents:Vec<Option<usize>>,locals:Vec<Matrix>,animated:Vec<Option<Local>>,
    joints:Vec<usize>,joint_index:Vec<Option<usize>>,joint_parents:Vec<Option<usize>>,rest:Vec<Matrix>,bind_error:f64}
impl Rig{
    fn read(doc:&gltf::Document,json:&Value,bin:&[u8],b:&mut Numeric,c:&AtomicBool)->Result<Self>{
        let scene=doc.default_scene().or_else(||if doc.scenes().len()==1{doc.scenes().next()}else{None}).ok_or("E_SCOPE: exact active E03 scene")?;
        let n=doc.nodes().len();b.reserve((n as u64).checked_mul(1536).ok_or("E_LIMIT: actual general rig hierarchy")?)?;
        let mut parents=vec![None;n];let mut order=Vec::new();let mut active=BTreeSet::new();let mut pending=scene.nodes().map(|n|(n,None)).collect::<Vec<_>>();
        while let Some((node,parent))=pending.pop(){b.charge(96,c)?;let i=node.index();if !active.insert(i){return Err("E_TOPOLOGY: active rig has repeated or cyclic node".into());}
            parents[i]=parent;order.push(i);pending.extend(node.children().map(|n|(n,Some(i))));}
        let locals=doc.nodes().map(|node|ordinary_matrix(node.transform().matrix())).collect::<Vec<_>>();
        let mut rest=vec![identity();n];for &i in &order{rest[i]=parents[i].map_or(locals[i],|p|mul(rest[p],locals[i]));}
        let mut present=BTreeSet::new();let mut error=0f64;
        for node in doc.nodes().filter(|node|active.contains(&node.index())){if let Some(skin)=node.skin(){
            if node.mesh().is_none(){return Err("E_SCOPE: active skin is not bound to a mesh".into());}
            let joints=skin.joints().collect::<Vec<_>>();let inverses=skin.reader(|buffer|if buffer.index()==0{Some(bin)}else{None}).read_inverse_bind_matrices();
            let inv=inverses.map(|v|v.map(ordinary_matrix).collect::<Vec<_>>()).unwrap_or_else(||vec![identity();joints.len()]);
            if inv.len()!=joints.len(){return Err("E_SHAPE: actual general rig inverse bind palette".into());}
            for (joint,bind) in joints.into_iter().zip(inv){b.charge(768,c)?;let i=joint.index();if !active.contains(&i){return Err("E_SCOPE: actual skin joint outside active source scene".into());}
                present.insert(i);let observed=mul(rest[i],bind);error=error.max(bounded_error(observed,rest[node.index()]));}
        }}
        if present.is_empty()&&!doc.nodes().filter(|n|active.contains(&n.index())).any(|n|n.mesh().is_some_and(|m|m.primitives().any(|p|p.morph_targets().any(|t|t.positions().is_some())))){
            return Err("E_EVIDENCE: selected E03 model has no active editable skin or positional morph basis".into());
        }
        if !error.is_finite()||error>1e-5{return Err("E_EVIDENCE: original portable bind matrices do not close in the selected actual scene".into());}
        let mut animated=vec![None;n];let mut joints=Vec::new();let mut joint_index=vec![None;n];let mut joint_parents=Vec::new();
        for &i in &order{if present.contains(&i){b.charge(384,c)?;
            let node=doc.nodes().nth(i).ok_or("E_SCOPE: original actual joint")?;let (t,q,s)=node.transform().decomposed();
            let local=Local{translation:t.map(f64::from),rotation:qnormalize(q.map(f64::from))?,scale:s.map(f64::from)};
            if local.scale.iter().any(|v|!v.is_finite()||*v==0.){return Err("E_NUMERIC: original invertible joint scale".into());}
            let mut parent=parents[i];while let Some(p)=parent{if joint_index[p].is_some(){break;}parent=parents[p];}
            let local=if !json["nodes"][i]["matrix"].is_null(){matrix_joint_local(locals[i],local)?}else{local};
            joint_parents.push(parent.and_then(|p|joint_index[p]));joint_index[i]=Some(joints.len());joints.push(i);animated[i]=Some(local);
        }}
        Ok(Self{scene:scene.index(),order,parents,locals,animated,joints,joint_index,joint_parents,rest,bind_error:error})
    }
    fn world(&self,delta:&[Quat],b:&mut Numeric,c:&AtomicBool)->Result<Vec<Matrix>>{
        let mut out=vec![identity();self.locals.len()];for &i in &self.order{b.charge(144,c)?;
            let local=if let Some(j)=self.joint_index[i]{let r=self.animated[i].unwrap();reconstruct(r.translation,qnormalize(qmul(delta[j],r.rotation))?,r.scale)}else{self.locals[i]};
            out[i]=self.parents[i].map_or(local,|p|mul(out[p],local));
            if out[i].iter().flatten().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual posed general rig transform".into());}
        }Ok(out)
    }
    fn description(&self)->Value{json!({"schema":"asterion.e04-general-rig/1","scene":self.scene,"joints":self.joints.iter().enumerate().map(|(i,&node)|json!({
        "node":node,"parentJoint":self.joint_parents[i],"parentNode":self.parents[node],"restWorld":origin(self.rest[node]),"restRotation":self.animated[node].unwrap().rotation,
        "restScale":self.animated[node].unwrap().scale})).collect::<Vec<_>>(),"originalBindResidual":self.bind_error,
        "restTRSPreserved":true,"sourceGeometryUnmodified":true,"depthMotionIndependentlyObserved":false})}
}
struct Law{strength:f64,fps:f64,closed:bool,tracks:Vec<Vec<Option<[f64;2]>>>,measured:Vec<motion_field::MotionField>,adaptive:Option<crate::knowledge_media::RasterAnchors>}
impl Law{
    fn read(v:&Value,b:&mut Numeric,c:&AtomicBool)->Result<Self>{let m=&v["model"];if m["kind"]!="Motion"{return Err("E_TYPE: actual motion Knowledge law".into());}
        let strength=finite(&v["strength"])?;let fps=finite(&m["fps"])?;if !(0. ..=1.).contains(&strength)||fps<=0.{return Err("E_RANGE: actual acquired motion strength and clock".into());}
        let tracks=rows(&m["tracks"])?.iter().map(|frame|->Result<_>{let values=rows(frame)?;if values.len()!=16{return Err("E_SHAPE: exact observed regional motion field".into());}
            values.iter().map(|v|if v.is_null(){Ok(None)}else{let z=rows(v)?;if z.len()!=2{return Err("E_SHAPE: actual planar motion vector".into());}Ok(Some([finite(&z[0])?,finite(&z[1])?]))}).collect::<Result<Vec<_>>>()}).collect::<Result<Vec<_>>>()?;
        if tracks.is_empty(){return Err("E_EVIDENCE: actual nonempty motion intervals".into());}
        let measured=if let Some(e)=m.get("observedRasterAnchors"){
            if e["schema"]!="e04.actual-reciprocal-anchors/1"||e["independentMotionCapture"]!=false{return Err("E_BINDING: actual generated motion raster anchors".into());}
            let canvas=rows(&e["canvas"])?;let intervals=rows(&e["intervals"])?;
            if canvas.len()!=2||intervals.len()!=tracks.len(){return Err("E_SHAPE: complete observed motion interval roster".into());}
            let canvas=[index(&canvas[0])?,index(&canvas[1])?];b.reserve((intervals.len()as u64).checked_mul(std::mem::size_of::<motion_field::MotionField>()as u64).ok_or("E_LIMIT: actual motion anchor bank")?)?;
            intervals.iter().zip(&tracks).map(|(row,field)|motion_field::MotionField::read(row,canvas,field,b,c)).collect::<Result<Vec<_>>>()?
        }else{Vec::new()};
        let adaptive=if let Some(source)=m.get("adaptiveRasterAnchors"){
            if !measured.is_empty()||m["correspondence"]!=2{return Err("E_SCOPE: adaptive field requires an actual independently acquired original-raster Motion law".into());}
            let value:crate::knowledge_media::RasterAnchors=serde_json::from_value(source.clone())?;
            value.validate(tracks.len())?;
            let held=value.intervals.iter().try_fold(0u64,|sum,row|sum.checked_add(row.anchors.len()as u64*128+256).ok_or("E_LIMIT: adaptive Motion field residency"))?;
            b.reserve(held)?;b.charge(held,c)?;
            // A closed regional law can use only separately verified local
            // material seams; never wrap its per-interval sparse field.
            if m["cycle"]==true&&value.periodic_paths.is_empty(){None}else{Some(value)}
        }else{None};
        Ok(Self{strength,fps,closed:m["cycle"]==true,tracks,measured,adaptive})
    }
    fn step_cost(&self,i:usize)->u64{
        let adaptive=if self.closed{0}else{self.adaptive.as_ref().and_then(|value|value.intervals.get(i)).map_or(0,|row|row.anchors.len()as u64*32+512)};
        adaptive.saturating_add(if self.measured.get(i).is_some_and(|field|field.accepted){512}else{32})
    }
    fn step(&self,i:usize,p:[f64;2])->(Option<[f64;2]>,bool){
        if let Some(v)=self.adaptive.as_ref().filter(|_|!self.closed).and_then(|field|field.step(i,p)){(Some(v),true)}
        else if let Some(v)=self.measured.get(i).and_then(|field|field.at(p)){(Some(v),true)}
        else{(motion_field::grid(&self.tracks[i],p,None),false)}
    }
    fn paths(&self,rest:&[[f64;2]],parents:&[Option<usize>],b:&mut Numeric,c:&AtomicBool)->Result<(Vec<Vec<Option<[f64;2]>>>,usize)>{
        let mut all=Vec::<Vec<Option<[f64;2]>>>::new();let mut fitted=0usize;for(i,&p)in rest.iter().enumerate(){
            if self.closed{if let Some(bank)=&self.adaptive{
                let cost=(bank.periodic_paths.len()as u64).checked_mul(64).and_then(|v|v.checked_add(self.tracks.len()as u64*128))
                    .ok_or("E_LIMIT: adaptive cyclic joint trace")?;
                b.charge(cost,c)?;
                if let Some(trace)=bank.closed_trace(p,c)?{
                    fitted=fitted.checked_add(self.tracks.len()).ok_or("E_LIMIT: actual closed adaptive joint intervals")?;
                    all.push(trace);continue;
                }
            }}
            let mut path=vec![Some(p)];let mut point=p;
            for frame in 0..self.tracks.len(){b.charge(self.step_cost(frame),c)?;let (step,actual)=self.step(frame,point);
                if actual{fitted=fitted.checked_add(1).ok_or("E_LIMIT: actual fitted joint path samples")?;}
                if let Some(v)=step{point=[point[0]+v[0],point[1]+v[1]];path.push(Some(point));}
                else{if let Some(parent)=parents[i]{if let(Some(a),Some(z))=(all[parent][frame],all[parent][frame+1]){point=[point[0]+z[0]-a[0],point[1]+z[1]-a[1]];}}path.push(None);}}
            all.push(path);}Ok((all,fitted))
    }
    /// One source/destination pair for every joint, read once in temporal
    /// order. A transparent/unsupported point is not an observed joint;
    /// carry only a parent's real supported displacement as a search hint
    /// when a branch is temporarily absent.
    fn paths_visible(&self,rest:&[[f64;2]],parents:&[Option<usize>],visibility:visibility::Visibility,b:&mut Numeric,c:&AtomicBool)->Result<(Vec<Vec<Option<[f64;2]>>>,usize,Value)>{
        let (paths,fitted,proof,_)=self.paths_visible_extra(rest,parents,visibility,&[],b,c)?;
        Ok((paths,fitted,proof))
    }
    fn paths_visible_extra(&self,rest:&[[f64;2]],parents:&[Option<usize>],mut visibility:visibility::Visibility,extra:&[[f64;2]],b:&mut Numeric,c:&AtomicBool)->Result<(Vec<Vec<Option<[f64;2]>>>,usize,Value,Vec<Vec<Option<[f64;2]>>>)>{
        visibility.check_clock(self.tracks.len()+1,None)?;
        let mut extra_paths=extra.iter().map(|&p|vec![visibility.source(p).then_some(p)]).collect::<Vec<_>>();
        let mut current=rest.to_vec();let mut all=rest.iter().map(|&p|vec![visibility.source(p).then_some(p)]).collect::<Vec<_>>();
        let mut fitted=0usize;let mut source_missing=0usize;let mut destination_missing=0usize;let mut accepted=0usize;let mut regained=0usize;
        for frame in 0..self.tracks.len(){visibility.advance(frame,b,c)?;
            for path in &mut extra_paths{
                b.charge(512,c)?;
                // Terminal surface identity has no parent-search
                // substitute. Once the actual visible source path breaks,
                // this anchor stays unobserved for all subsequent samples.
                let next=path.last().copied().flatten().filter(|&p|visibility.source(p))
                    .and_then(|p|self.measured.get(frame).and_then(|m|m.measured_at(p)).map(|d|[p[0]+d[0],p[1]+d[1]]))
                    .filter(|&p|visibility.destination(p));
                path.push(next);
            }
            for i in 0..rest.len(){b.charge(self.step_cost(frame).saturating_add(32),c)?;
                let position=current[i];let visible=visibility.source(position);
                if !visible{source_missing=source_missing.checked_add(1).ok_or("E_LIMIT: source visibility sample count")?;}
                let (step,actual)=if visible{self.step(frame,position)}else{(None,false)};
                if let Some(v)=step{let next=[position[0]+v[0],position[1]+v[1]];
                    if visibility.destination(next){current[i]=next;
                        if all[i][frame].is_none(){regained=regained.checked_add(1).ok_or("E_LIMIT: regained raster support")?;}
                        all[i].push(Some(next));accepted=accepted.checked_add(1).ok_or("E_LIMIT: visibility-supported path count")?;
                        if actual{fitted=fitted.checked_add(1).ok_or("E_LIMIT: visibility-supported fitted paths")?;}continue;
                    }
                    destination_missing=destination_missing.checked_add(1).ok_or("E_LIMIT: destination visibility sample count")?;
                }
                if let Some(parent)=parents[i]{if let(Some(a),Some(z))=(all[parent][frame],all[parent][frame+1]){
                    current[i]=[current[i][0]+z[0]-a[0],current[i][1]+z[1]-a[1]];
                }}
                all[i].push(None);
            }
        }
        let bank=visibility.evidence();visibility.finish()?;
        Ok((all,fitted,json!({"schema":"e04.actual-source-visibility-paths/1","bank":bank,"sourceUnsupportedJointIntervals":source_missing,
            "destinationUnsupportedJointIntervals":destination_missing,"acceptedJointIntervals":accepted,"regainedAdjacentRasterSupport":regained,
            "alphaThreshold":128,"exactConsumedBankVerified":true,"parentTransportIsObservation":false,"jointIdentityIndependentlyEstablished":false,
            "jointDepthIndependentlyObserved":false,"occlusionVersusOutsideFrameDistinguished":false}),extra_paths))
    }
    fn endpoint(trace:&[Option<[f64;2]>])->Option<[f64;2]>{
        let first=trace.first().copied().flatten()?;let last=trace.last().copied().flatten()?;
        Some([last[0]-first[0],last[1]-first[1]])
    }
    fn cycle_travel(&self,paths:&[Vec<Option<[f64;2]>>],parents:&[Option<usize>])->Option<[f64;2]>{
        if !self.closed{return None;}
        let mut sum=[0.;2];let mut n=0usize;
        for(i,trace)in paths.iter().enumerate(){if parents[i].is_none(){if let Some(d)=Self::endpoint(trace){sum[0]+=d[0];sum[1]+=d[1];n+=1;}}}
        (n>0).then(||sum.map(|v|v/n as f64))
    }
    fn repeat_count(&self,frames:usize,fps:f64)->f64{
        ((frames-1)as f64*self.fps/(fps*self.tracks.len()as f64)).round().max(1.)
    }
    fn point(&self,trace:&[Option<[f64;2]>],frame:usize,frames:usize,fps:f64,closed:bool,common:Option<[f64;2]>)->Option<[f64;2]>{
        let period=self.tracks.len()as f64;
        if !self.closed{
            let phase=period*frame as f64/(frames-1)as f64;
            return Self::sample(trace,phase);
        }
        // Source duration is not a request to slow one dance/walk cycle
        // over the whole film. Closed playback uses whole repetitions;
        // ordinary playback keeps the original clock and cumulative travel.
        let elapsed=if closed{self.repeat_count(frames,fps)*period*frame as f64/(frames-1)as f64}else{frame as f64*self.fps/fps};
        let completed=(elapsed/period).floor();let phase=elapsed-completed*period;
        let endpoint=Self::endpoint(trace);
        if closed&&endpoint.is_none(){return None;}
        if closed&&frame==frames-1{return trace.first().copied().flatten();}
        if !closed&&common.is_none(){
            // No actual root endpoint establishes common locomotion.
            // Retain only the first observed cycle, never repeat a guessed transform.
            return if elapsed<=period{Self::sample(trace,elapsed)}else{None};
        }
        let Some(net)=endpoint else{return if completed==0.{Self::sample(trace,phase)}else{None}};
        let actual=Self::sample(trace,phase)?;let shared=if closed{[0.;2]}else{common?};
        let progress=phase/period;
        // Remove only the measured relative endpoint residual. Preserve
        // actual within-cycle shape and shared root travel across cycles.
        Some(std::array::from_fn(|k|actual[k]-(net[k]-shared[k])*progress+completed*shared[k]))
    }
    fn sample(trace:&[Option<[f64;2]>],phase:f64)->Option<[f64;2]>{
        let i=phase.floor()as usize;let t=phase-i as f64;let a=trace.get(i).copied().flatten()?;
        if t<=1e-12{return Some(a);}let z=trace.get(i+1).copied().flatten()?;
        Some([a[0]+(z[0]-a[0])*t,a[1]+(z[1]-a[1])*t])
    }
}
fn residual(point:Vec3,target:Vec3,camera:Option<&registered::Projection>,travel:Vec3)->Option<(f64,Vec3)>{
    if let Some(camera)=camera{return camera.residual(add(point,travel),target);}
    let f=[target[0]-point[0],target[1]-point[1],0.];Some((dot(f,f),f))
}
fn projected_error(rig:&Rig,world:&[Matrix],targets:&[Option<Vec3>],camera:Option<&registered::Projection>,travel:Vec3)->f64{
    rig.joints.iter().zip(targets).map(|(&i,target)|target.map_or(0.,|p|residual(origin(world[i]),p,camera,travel).map_or(f64::INFINITY,|v|v.0))).sum()
}
/// Analytic Jacobian over the original affine parent basis. The torque is
/// obtained from descendant moments in one reverse hierarchy traversal;
/// nonuniform inherited scale is not silently discarded or normalized.
fn solve(rig:&Rig,initial:&[Quat],target:&[Option<Vec3>],span:f64,b:&mut Numeric,c:&AtomicBool)->Result<(Vec<Quat>,f64,f64)>{
    solve_with_camera(rig,initial,target,span,None,ZERO,b,c)
}
fn solve_with_camera(rig:&Rig,initial:&[Quat],target:&[Option<Vec3>],span:f64,camera:Option<&registered::Projection>,travel:Vec3,b:&mut Numeric,c:&AtomicBool)->Result<(Vec<Quat>,f64,f64)>{
    solve_with_mask(rig,initial,target,span,camera,travel,None,b,c)
}
fn solve_with_mask(rig:&Rig,initial:&[Quat],target:&[Option<Vec3>],span:f64,camera:Option<&registered::Projection>,travel:Vec3,
    allowed:Option<&[bool]>,b:&mut Numeric,c:&AtomicBool)->Result<(Vec<Quat>,f64,f64)>{
    if allowed.is_some_and(|v|v.len()!=rig.joints.len()){return Err("E_SHAPE: actual articulation solver scope".into());}
    let mut q=initial.to_vec();let mut world=rig.world(&q,b,c)?;let before=projected_error(rig,&world,target,camera,travel);let mut error=before;
    if !error.is_finite(){return Err("E_NUMERIC: actual projected motion objective".into());}
    let n=world.len();let prior=span*span*0.001;
    let objective=|pose:&[Quat],e:f64|e+prior*pose.iter().zip(initial).map(|(a,z)|{let d=(0..4).map(|k|a[k]*z[k]).sum::<f64>().clamp(-1.,1.);1.-d*d}).sum::<f64>();
    let mut cost=objective(&q,error);
    while error>span*span*1e-14&&b.max_work.saturating_sub(b.work)>(n as u64).saturating_mul(4096){b.charge((n as u64).checked_mul(768).ok_or("E_LIMIT: general rig Jacobian")?,c)?;
        let mut force=vec![ZERO;n];let mut position=vec![ZERO;n];let mut square=vec![0.;n];let mut mass=vec![0.;n];let mut moments=vec![[[0.;3];3];n];
        for (&node,t) in rig.joints.iter().zip(target){if let Some(p)=t{let x=origin(world[node]);let (_,f)=residual(x,*p,camera,travel).ok_or("E_NUMERIC: valid actual projected trajectory residual")?;force[node]=f;position[node]=x;square[node]=dot(x,x);mass[node]=1.;
            moments[node]=std::array::from_fn(|i|std::array::from_fn(|j|x[i]*f[j]));}}
        for &i in rig.order.iter().rev(){if let Some(p)=rig.parents[i]{force[p]=add(force[p],force[i]);position[p]=add(position[p],position[i]);square[p]+=square[i];mass[p]+=mass[i];for r in 0..3{for k in 0..3{moments[p][r][k]+=moments[i][r][k];}}}}
        let mut steps=Vec::new();for (joint,&i) in rig.joints.iter().enumerate(){b.charge(256,c)?;
            if allowed.is_some_and(|v|!v[joint]){steps.push(ZERO);continue;}
            let p=origin(world[i]);let parent=rig.parents[i].map_or(identity(),|p|world[p]);let inv=inverse(parent)?;
            let m:[[f64;3];3]=std::array::from_fn(|r|std::array::from_fn(|j|moments[i][r][j]-p[r]*force[i][j]));
            let local:[[f64;3];3]=std::array::from_fn(|r|std::array::from_fn(|j|(0..3).flat_map(|u|(0..3).map(move|v|inv[r][u]*m[u][v]*parent[v][j])).sum()));
            let torque=[local[1][2]-local[2][1],local[2][0]-local[0][2],local[0][1]-local[1][0]];
            let moment=(square[i]-2.*dot(p,position[i])+mass[i]*dot(p,p)).max(0.);let magnitude=norm(torque);
            let step=if magnitude<=span*span*1e-12||moment<=span*span*1e-12{ZERO}else{scale(torque,(magnitude/moment).min(std::f64::consts::PI/8.)/magnitude)};steps.push(step);
        }
        if steps.iter().all(|v|norm(*v)<=1e-10){break;}
        let mut line=1.;let mut accepted=None;
        while line>=1./1024.{b.charge(q.len()as u64*24,c)?;
            let trial=q.iter().zip(&steps).map(|(&q,&d)|if norm(d)>0.{qnormalize(qmul(qstep(d,norm(d)*line),q))}else{Ok(q)}).collect::<Result<Vec<_>>>()?;
            let posed=rig.world(&trial,b,c)?;let value=projected_error(rig,&posed,target,camera,travel);
            if value<error-span*span*1e-14&&objective(&trial,value)<cost-span*span*1e-14{accepted=Some((trial,posed,value));break;}line*=0.5;
        }
        let Some((trial,posed,value))=accepted else{break;};let gain=error-value;cost=objective(&trial,value);q=trial;world=posed;error=value;
        if gain<=span*span*1e-10{break;}
    }Ok((q,before,error))
}
// The actual GLB clock is binary32 and explicitly rounds toward the
// preceding representable instant. Use this same conversion at production
// and shared-window admission, including the final requested frame.
fn portable_frame_clock(frame:usize,fps:usize)->Result<f32>{
    if fps==0{return Err("E_CLOCK: positive portable frame rate".into());}
    let exact=frame as f64/fps as f64;let mut clock=exact as f32;
    if f64::from(clock)>exact{clock=f32::from_bits(clock.to_bits()-1);}
    if !clock.is_finite()||(exact-f64::from(clock))*fps as f64>=0.5{return Err("E_CLOCK: portable actual animation samples cannot remain distinct".into());}
    Ok(clock)
}
#[derive(Clone)]struct Track{node:usize,path:&'static str,times:Vec<f32>,values:Vec<f32>,width:usize}
impl Track{
    fn push(&mut self,frame:usize,fps:usize,values:&[f32],end:bool)->Result<()>{
        if values.len()!=self.width||values.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual portable animation sample".into());}
        if !end&&self.values.chunks_exact(self.width).last().is_some_and(|v|v==values){return Ok(());}
        let clock=portable_frame_clock(frame,fps)?;
        if self.times.last().is_some_and(|v|*v>=clock){return Err("E_CLOCK: portable actual animation samples cannot remain distinct".into());}
        self.times.push(clock);self.values.extend_from_slice(values);Ok(())
    }
}
fn motion(rig:&Rig,rules:&Value,frames:usize,fps:usize,closed:bool,mirror:bool,camera:Option<&registered::Projection>,visibility:Option<visibility::Visibility>,b:&mut Numeric,c:&AtomicBool)->Result<(Vec<Track>,Vec<f32>,Value)>{
    motion_with_response(rig,rules,frames,fps,closed,mirror,camera,visibility,None,None,None,None,None,None,b,c)
}
fn motion_with_response(rig:&Rig,rules:&Value,frames:usize,fps:usize,closed:bool,mirror:bool,camera:Option<&registered::Projection>,visibility:Option<visibility::Visibility>,mut responsive:Option<responsive_bank::Bank>,skin:Option<&skin_quality::SkinQuality>,subjects:Option<&subject_roots::Roots>,contact:Option<&contact_stage::Stage>,terminal:Option<&terminal_motion::Opening>,morph:Option<&morph_motion::Opening>,b:&mut Numeric,c:&AtomicBool)->Result<(Vec<Track>,Vec<f32>,Value)>{
    if responsive.is_some()&&(mirror||camera.is_some()||visibility.is_some()){return Err("E_SCOPE: authored responsive receiver is separate from generated registered motion".into());}
    if frames<2||fps==0{return Err("E_CLOCK: actual E04 animation duration".into());}
    let laws=rows(rules)?.iter().map(|v|Law::read(v,b,c)).collect::<Result<Vec<_>>>()?;if responsive.is_none()&&laws.iter().all(|m|m.strength==0.)||closed&&!mirror&&laws.iter().any(|m|m.strength>0.&&!m.closed){return Err("E_EVIDENCE: actual motion law cannot establish requested playback".into());}
    let rest=rig.joints.iter().map(|&i|origin(rig.rest[i])).collect::<Vec<_>>();let mut lo=[f64::INFINITY;2];let mut hi=[f64::NEG_INFINITY;2];for p in &rest{for i in 0..2{lo[i]=lo[i].min(p[i]);hi[i]=hi[i].max(p[i]);}}
    let span=if camera.is_some(){let low=rest.iter().map(|p|p[2]).fold(f64::INFINITY,f64::min);let high=rest.iter().map(|p|p[2]).fold(f64::NEG_INFINITY,f64::max);
        (hi[0]-lo[0]).hypot(hi[1]-lo[1]).hypot(high-low)}else{(hi[0]-lo[0]).max(hi[1]-lo[1])};
    let span=if span>0.&&span.is_finite(){span}else if morph.is_some(){camera.map(|v|v.depth_scale()).ok_or("E_EVIDENCE: actual morph source projection")?}
        else{return Err("E_EVIDENCE: no measurable projected rig extent".into());};
    let center=if rest.is_empty(){[0.;2]}else{[(hi[0]+lo[0])/2.,(hi[1]+lo[1])/2.]};
    let projected=rest.iter().map(|p|if let Some(camera)=camera{camera.screen(*p)}else{Some([0.5+(p[0]-center[0])*0.8/span,0.5-(p[1]-center[1])*0.8/span])}).collect::<Vec<_>>();
    let screen=projected.iter().map(|p|p.unwrap_or([-1.;2])).collect::<Vec<_>>();
    if camera.is_some()&&projected.iter().all(Option::is_none)&&morph.is_none(){return Err("E_EVIDENCE: actual original rig has no projected opening joints".into());}
    let n=rig.joints.len();let bytes=(n as u64).checked_mul(frames as u64).and_then(|v|v.checked_mul(32)).ok_or("E_LIMIT: actual portable pose key bank")?;
    let path_bytes=laws.iter().try_fold(0u64,|sum,m|(m.tracks.len()as u64+1).checked_mul(n as u64).and_then(|v|v.checked_mul(32)).and_then(|v|sum.checked_add(v)).ok_or("E_LIMIT: actual observed rig paths"))?;
    b.reserve(bytes.checked_add(path_bytes).and_then(|v|v.checked_add(rig.locals.len()as u64*2048)).ok_or("E_LIMIT: actual general rig solver workspace")?)?;
    let mut terminal_active=terminal;
    if let Some(opening)=terminal_active{
        let count=(opening.anchors.len()as u64).checked_mul(laws.first().map_or(0,|law|law.tracks.len()as u64+1)).ok_or("E_LIMIT: terminal actual source trace extent")?;
        let bytes=count.checked_mul(48).ok_or("E_LIMIT: terminal actual trace memory")?;
        if bytes>b.max_bytes.saturating_sub(b.live_bytes)/4||count.saturating_mul(512)>b.max_work.saturating_sub(b.work)/8{terminal_active=None;}else{b.reserve(bytes)?;}
    }
    let mut morph_active=morph;
    if let Some(opening)=morph_active{
        let count=(opening.anchors()as u64).checked_mul(laws.first().map_or(0,|law|law.tracks.len()as u64+1)).ok_or("E_LIMIT: actual morph trace extent")?;
        let track_width=opening.initial().iter().map(|v|v.len()as u64).sum::<u64>();
        let bytes=count.checked_mul(48).and_then(|n|n.checked_add(track_width.checked_mul(frames as u64)?.checked_mul(if mirror{12}else{8})?)).ok_or("E_LIMIT: actual morph animation track memory")?;
        if bytes>b.max_bytes.saturating_sub(b.live_bytes)/4||count.saturating_mul(512)>b.max_work.saturating_sub(b.work)/8{morph_active=None;}else{b.reserve(bytes)?;}
    }
    if rig.joints.is_empty()&&morph_active.is_none(){return Err("E_EVIDENCE: actual morph-only model needs registered visible surface motion and working grant".into());}
    let (paths,visibility_witness,mut terminal_paths)=if let Some(source)=visibility{
        if laws.len()!=1{return Err("E_SCOPE: one observed source guide visibility law".into());}
        let mut extra=terminal_active.map(|v|v.anchors.iter().map(|a|a.screen).collect::<Vec<_>>()).unwrap_or_default();
        if let Some(morph)=morph_active{extra.extend(morph.screens());}
        let (paths,fitted,proof,extra_paths)=laws[0].paths_visible_extra(&screen,&rig.joint_parents,source,&extra,b,c)?;
        (vec![(paths,fitted)],Some(proof),extra_paths)
    }else{(laws.iter().map(|m|m.paths(&screen,&rig.joint_parents,b,c)).collect::<Result<Vec<_>>>()?,None,Vec::new())};
    let mut terminal_witness=terminal_motion::Witness::default();
    let split=terminal_active.map_or(0,|v|v.anchors.len());
    let morph_paths=if morph_active.is_some(){terminal_paths.split_off(split)}else{Vec::new()};
    let mut morph_witness=morph_motion::Witness::default();
    let mut morph_values=morph_active.map(|v|v.initial().to_vec()).unwrap_or_default();
    let mut morph_tracks=morph_active.map(|v|v.nodes().iter().zip(v.initial()).map(|(&node,w)|Track{node,path:"weights",times:Vec::new(),values:Vec::new(),width:w.len()}).collect::<Vec<_>>()).unwrap_or_default();
    let mut morph_history=Vec::<Vec<Vec<f32>>>::new();
    let bridge_limit=b.max_work;b.max_work=b.work.saturating_add(bridge_limit.saturating_sub(b.work)/8);
    let bridge_paths=b.with_live_scope(|b|paths.iter().map(|(p,_)|pose_bridges::build(p,&rig.joint_parents,b,c)).collect::<Result<Vec<_>>>());
    b.max_work=bridge_limit;
    let bridge_paths=match bridge_paths{
        Ok(v)=>{
            let bytes=v.iter().flat_map(|b|b.traces.iter().flatten()).try_fold(0u64,|sum,trace|->Result<u64>{
                sum.checked_add((trace.capacity()as u64).checked_mul(std::mem::size_of::<Option<[f64;2]>>()as u64).ok_or("E_LIMIT: retained bridge trace bytes")?).ok_or_else(||"E_LIMIT: actual retained bridge bank".into())
            })?;
            if bytes>b.max_bytes.saturating_sub(b.live_bytes){Vec::new()}else{b.reserve(bytes)?;v}
        },
        Err(e)if ["E_BUDGET","E_LIMIT","E_RESOURCE"].iter().any(|code|e.to_string().contains(code))=>Vec::new(),Err(e)=>return Err(e)
    };
    let bridge_gaps=bridge_paths.iter().map(|v|v.gaps).sum::<usize>();
    let bridge_samples=bridge_paths.iter().map(|v|v.samples).sum::<usize>();
    let mut bridge_witness=pose_bridges::Witness::default();
    let cycle_travel=laws.iter().zip(&paths).map(|(law,path)|law.cycle_travel(&path.0,&rig.joint_parents)).collect::<Vec<_>>();
    let measured_intervals=laws.iter().map(|law|law.measured.len()).sum::<usize>();
    let (refined_intervals,heldout,grid_error,measured_error)=laws.iter().flat_map(|law|law.measured.iter()).filter(|v|v.accepted).fold((0usize,0usize,0.,0.),|(f,n,a,z),v|(f+1,n+v.pairs,a+v.grid_error,z+v.measured_error));
    let actual_joint_intervals=paths.iter().try_fold(0usize,|sum,row|sum.checked_add(row.1).ok_or("E_LIMIT: actual fitted joint paths"))?;
    let mut tracks=rig.joints.iter().map(|&node|Track{node,path:"rotation",times:Vec::new(),values:Vec::new(),width:4}).collect::<Vec<_>>();
    let mut travel=Track{node:usize::MAX,path:"translation",times:Vec::new(),values:Vec::new(),width:3};let mut last_travel=[0.;2];let mut last_registered=ZERO;let mut q=vec![QID;n];let mut before=0.;let mut after=0.;let mut observed=0usize;
    let branch_ids=root_continuation::labels(&rig.joint_parents);let mut direct_travel=false;let mut inferred_frames=0usize;let mut inferred_branches=0usize;
    let mut inferred_samples=0usize;let mut root_baseline=0.;let mut root_withheld=0.;let mut root_applied=0.;
    let forward=if mirror{frames.div_ceil(2)}else{frames};if mirror&&(!closed||forward<2){return Err("E_CLOCK: generated reflected motion requires an actual forward interval".into());}
    let mut skin_correction=skin_quality::Correction::default();let mut contact_witness=contact_stage::Witness::default();
    let mut subject_pose=subjects.map(|s|s.initial(rig)).unwrap_or_default();
    let subject_rest=subject_pose.clone();let mut subject_tracks=subjects.map(|s|s.roots.iter().map(|&i|Track{node:rig.joints[i],path:"translation",times:Vec::new(),values:Vec::new(),width:3}).collect::<Vec<_>>()).unwrap_or_default();
    let mut subject_checked=0usize;let mut subject_unsupported=0usize;
    let mut subject_inferred=0usize;let mut subject_inferred_branches=0usize;let mut subject_inferred_samples=0usize;
    let mut subject_baseline=0.;let mut subject_withheld=0.;let mut subject_applied=0.;
    let mut subject_rig=subjects.map(|_|rig.clone());
    if let Some(s)=subjects{b.reserve((s.roots.len()as u64).checked_mul(frames as u64).and_then(|v|v.checked_mul(if mirror{48}else{24})).and_then(|v|v.checked_add(rig.locals.len()as u64*512)).ok_or("E_LIMIT: actual subject root motion tracks")?)?;}
    let mut history=Vec::<(Vec<Quat>,Vec3,Vec<Vec3>)>::new();let mut cycle_initial=None::<(Vec<Quat>,Vec3,Vec<Vec3>)>;
    if mirror{b.reserve(bytes)?;}
    for frame in 0..frames{b.charge(n as u64*32,c)?;
        let root_motion;
        if mirror&&frame>=forward{let (pose,root,subject)=&history[frames-1-frame];q.clone_from(pose);subject_pose.clone_from(subject);root_motion=*root;
            if morph_active.is_some(){morph_values.clone_from(&morph_history[frames-1-frame]);}}
        else{
        let old_roots=if contact.is_some(){subject_pose.clone()}else{Vec::new()};
        let old_subject_rig=if contact.is_some(){subject_rig.clone()}else{None};
        let responsive_fields=responsive.as_mut().map(|bank|bank.frame(frame,b,c)).transpose()?.unwrap_or_default();
        let mut target=vec![None;n];let mut hint=vec![None;n];let mut root=[0.;2];let mut registered_root=ZERO;let mut roots=0usize;
        for i in 0..n{if projected[i].is_none(){continue;}let mut sum=[0.;2];let mut mass=0.;let mut hinted=[0.;2];let mut hint_mass=0.;
            for (k,m) in laws.iter().enumerate(){
                if m.strength==0.{continue;}
                let common=if let Some(s)=subjects{Law::endpoint(&paths[k].0[s.roots[s.owner[i]]])}else{cycle_travel[k]};
                if let Some(p)=m.point(&paths[k].0[i],frame,forward,fps as f64,closed&&!mirror,common){
                    for a in 0..2{sum[a]+=m.strength*(p[a]-screen[i][a]);}mass+=m.strength;
                }else if let Some(trace)=bridge_paths.get(k).and_then(|v|v.traces[i].as_ref()){
                    if let Some(p)=m.point(trace,frame,forward,fps as f64,closed&&!mirror,common){
                        for a in 0..2{hinted[a]+=m.strength*(p[a]-screen[i][a]);}hint_mass+=m.strength;
                    }
                }
            }
            for field in &responsive_fields{b.charge(32,c)?;if let Some(delta)=motion_field::grid(field,screen[i],None){for a in 0..2{sum[a]+=delta[a];}mass+=1.;}}
            if mass>0.{let delta=sum.map(|v|v/mass.max(1.));target[i]=Some(delta);observed+=1;if rig.joint_parents[i].is_none(){
                if let Some(camera)=camera{let point=[screen[i][0]+delta[0],screen[i][1]+delta[1]];
                    if let Some(world)=camera.unproject_at_rest_depth(point,rest[i]){registered_root=add(registered_root,sub(world,rest[i]));roots+=1;}
                }else{root[0]+=delta[0];root[1]+=delta[1];roots+=1;}
            }}else if hint_mass>0.&&rig.joint_parents[i].is_some(){hint[i]=Some(hinted.map(|v|v/hint_mass.max(1.)));}
        }
        if let Some(s)=subjects{
            // Source scene palettes establish physically independent
            // rooted skins. Preserve each root trajectory separately,
            // without dragging unrelated static scene objects along.
            let continuations=if frame!=0&&!(closed&&!mirror&&frame==frames-1){
                root_continuation::infer_subjects(subject_rig.as_ref().unwrap_or(rig),&q,s,&branch_ids,
                    &target,&screen,&rest,span,camera,b,c)?
            }else{(0..s.roots.len()).map(|_|None).collect()};
            for (slot,(&i,inferred)) in s.roots.iter().zip(continuations).enumerate(){b.charge(64,c)?;
                if let Some(d)=target[i]{let shift=if let Some(camera)=camera{camera.unproject_at_rest_depth([screen[i][0]+d[0],screen[i][1]+d[1]],rest[i]).map(|w|sub(w,rest[i]))}
                    else{Some([d[0]*span/0.8,-d[1]*span/0.8,0.])};
                    if let Some(shift)=shift{subject_pose[slot]=s.desired(slot,rig,shift);subject_checked+=1;}else{subject_unsupported+=1;}
                }else if let Some(inferred)=inferred{
                    subject_pose[slot]=s.advance(slot,subject_pose[slot],inferred.travel);
                    subject_inferred+=1;subject_inferred_branches+=inferred.branches;subject_inferred_samples+=inferred.samples;
                    subject_baseline+=inferred.baseline;subject_withheld+=inferred.withheld;subject_applied+=inferred.applied;
                }else{subject_unsupported+=1;}
            }
            if frame==0&&responsive.is_none(){subject_pose.clone_from(&subject_rest);}
            if closed&&!mirror&&frame==frames-1{if let Some((_,_,first))=&cycle_initial{subject_pose.clone_from(first);}}
            last_travel=[0.;2];last_registered=ZERO;
            s.update(rig,subject_rig.as_mut().unwrap(),&subject_pose);
        }else if roots>0{
            if camera.is_some(){last_registered=scale(registered_root,1./roots as f64);}else{last_travel=root.map(|v|v/roots as f64);}
            if frame!=0&&!(closed&&!mirror&&frame==frames-1){direct_travel|=if camera.is_some(){norm(last_registered)>0.}else{last_travel!=[0.;2]};}
        }else if frame!=0&&!(closed&&!mirror&&frame==frames-1){
            let previous=if camera.is_some(){last_registered}else{[last_travel[0]*span/0.8,-last_travel[1]*span/0.8,0.]};
            if let Some(inferred)=root_continuation::infer(rig,&q,&branch_ids,&target,&screen,&rest,span,camera,previous,b,c)?{
                if camera.is_some(){last_registered=inferred.travel;}else{last_travel=[inferred.travel[0]*0.8/span,-inferred.travel[1]*0.8/span];}
                inferred_frames=inferred_frames.checked_add(1).ok_or("E_LIMIT: actual inferred travel samples")?;
                inferred_branches=inferred_branches.checked_add(inferred.branches).ok_or("E_LIMIT: actual inferred branch votes")?;
                inferred_samples=inferred_samples.checked_add(inferred.samples).ok_or("E_LIMIT: actual inferred descendant samples")?;
                root_baseline+=inferred.baseline;root_withheld+=inferred.withheld;root_applied+=inferred.applied;
            }
        }
        if camera.is_some()&&(frame==0||closed&&!mirror&&frame==frames-1){last_registered=ZERO;}
        if closed&&!mirror&&frame==frames-1{if let Some((_,root,_))=&cycle_initial{if camera.is_some(){last_registered=*root;}else{last_travel=[root[0]*0.8/span,-root[1]*0.8/span];}}}
        root_motion=if camera.is_some(){last_registered}else{[last_travel[0]*span/0.8,-last_travel[1]*span/0.8,0.]};
        let project_targets=|values:&[Option<[f64;2]>]|values.iter().enumerate().map(|(i,v)|v.map(|d|if let Some(camera)=camera{camera.target([screen[i][0]+d[0],screen[i][1]+d[1]])}
            else{add(rest[i],[(d[0]-last_travel[0])*span/0.8,-(d[1]-last_travel[1])*span/0.8,0.])})).collect::<Vec<_>>();
        let desired=project_targets(&target);let hint_desired=project_targets(&hint);
        if closed&&!mirror&&frame==frames-1{q.clone_from(&cycle_initial.as_ref().ok_or("E_CLOCK: actual closed cycle initial pose")?.0);
            if let Some(opening)=morph_active{morph_values.clone_from_slice(opening.initial());}}
        else if (frame!=0||responsive.is_some())&&!(closed&&!mirror&&frame==frames-1){
            let motion_rig=subject_rig.as_ref().unwrap_or(rig);
            let (next,a,z)=if camera.is_some(){solve_with_camera(motion_rig,&q,&desired,span,camera,root_motion,b,c)?}else{solve(motion_rig,&q,&desired,span,b,c)?};
            let corrected=skin.map(|bank|bank.correct(motion_rig,&q,&next,&desired,camera,root_motion,a,z,&mut skin_correction,b,c)).transpose()?.flatten();
            let (mut candidate,mut error)=corrected.unwrap_or((next,z));
            let staged=contact.map(|bank|bank.correct(old_subject_rig.as_ref().unwrap_or(rig),motion_rig,&q,&candidate,&desired,camera,root_motion,
                subjects,&old_roots,&subject_pose,skin,&mut contact_witness,b,c)).transpose()?.flatten();
            if let Some((pose,roots,result_error))=staged{
                candidate=pose;error=result_error;subject_pose=roots;if let Some(s)=subjects{s.update(rig,subject_rig.as_mut().unwrap(),&subject_pose);}
            }
            let motion_rig=subject_rig.as_ref().unwrap_or(rig);
            if let Some((pose,result_error))=pose_bridges::refine(motion_rig,&candidate,&desired,&hint_desired,span,camera,root_motion,skin,contact,&mut bridge_witness,b,c)?{
                candidate=pose;error=result_error;
            }
            if let (Some(opening),Some(camera))=(terminal_active,camera){
                let law=&laws[0];
                let common=cycle_travel[0];
                // For separate moving subjects, use each independently
                // observed root's net source displacement as its clock law.
                let terminal_targets=terminal_paths.iter().enumerate().map(|(i,trace)|{
                    let common=if let Some(s)=subjects{
                        let joint=opening.anchors[i].joint_index();
                        Law::endpoint(&paths[0].0[s.roots[s.owner[joint]]])
                    }else{common};
                    law.point(trace,frame,forward,fps as f64,closed&&!mirror,common)
                }).collect::<Vec<_>>();
                if let Some(pose)=terminal_motion::refine(opening,motion_rig,&candidate,&terminal_targets,camera,root_motion,skin,contact,&mut terminal_witness,b,c)?{candidate=pose;}
            }
            if let (Some(opening),Some(camera))=(morph_active,camera){
                let common=if subjects.is_some(){None}else{cycle_travel[0]};
                let actual_targets=morph_paths.iter().map(|trace|laws[0].point(trace,frame,forward,fps as f64,closed&&!mirror,common)).collect::<Vec<_>>();
                if let Some(next)=opening.refine(motion_rig,&candidate,&morph_values,&actual_targets,camera,root_motion,&mut morph_witness,b,c)?{morph_values=next;}
            }
            q=candidate;before+=a;after+=error;
        }else{q.fill(QID);}
        if (responsive.is_some()||closed&&!mirror)&&frame==0{cycle_initial=Some((q.clone(),root_motion,subject_pose.clone()));}
        if mirror{history.push((q.clone(),root_motion,subject_pose.clone()));if morph_active.is_some(){morph_history.push(morph_values.clone());}}
        }
        for (i,&node) in rig.joints.iter().enumerate(){let local=rig.animated[node].unwrap();let mut rotation=qnormalize(qmul(q[i],local.rotation))?.map(|v|v as f32);
            if let Some(prior)=tracks[i].values.chunks_exact(4).last(){if prior.iter().zip(rotation).map(|(a,z)|a*z).sum::<f32>()<0.{rotation=rotation.map(|v|-v);}}
            tracks[i].push(frame,fps,&rotation,false)?;
        }
        for (track,local) in subject_tracks.iter_mut().zip(&subject_pose){track.push(frame,fps,&local.map(|v|v as f32),false)?;}
        travel.push(frame,fps,&root_motion.map(|v|v as f32),false)?;
        for (track,weights)in morph_tracks.iter_mut().zip(&morph_values){track.push(frame,fps,weights,false)?;}
    }
    if observed==0&&morph_witness.accepted==0{return Err("E_EVIDENCE: no supported observed motion on actual general rig or authored morph surface".into());}
    for t in &mut tracks{let final_=t.values[t.values.len()-4..].to_vec();t.push(frames,fps,&final_,true)?;}
    let final_=travel.values[travel.values.len()-3..].to_vec();travel.push(frames,fps,&final_,true)?;
    // Constant channels need no appended animation sampler; original node
    // rest values already express the exact samples. Keep one closed hold
    // when the entire observation is static to preserve the user clock.
    tracks.retain(|t|t.values.chunks_exact(t.width).any(|v|v!=&t.values[..t.width])||
        responsive.is_some()&&t.values[..4]!=rig.animated[t.node].unwrap().rotation.map(|v|v as f32));
    let travel_changed=travel.values.chunks_exact(3).any(|v|v!=&travel.values[..3])||responsive.is_some()&&travel.values[..3]!=[0.;3];
    let travel_values=if travel_changed{let values=travel.values.clone();tracks.push(travel);values}else{Vec::new()};
    let mut active_subject_tracks=0usize;
    for(mut track,rest)in subject_tracks.into_iter().zip(&subject_rest){if track.values.chunks_exact(3).any(|v|v!=&rest.map(|v|v as f32)){
        let final_=track.values[track.values.len()-3..].to_vec();track.push(frames,fps,&final_,true)?;tracks.push(track);active_subject_tracks+=1;
    }}
    let mut active_morph_tracks=0usize;
    if let Some(opening)=morph_active{
        for (mut track,original)in morph_tracks.into_iter().zip(opening.initial()){
            if track.values.chunks_exact(track.width).any(|v|v!=original.as_slice()){
                let final_=track.values[track.values.len()-track.width..].to_vec();track.push(frames,fps,&final_,true)?;
                tracks.push(track);active_morph_tracks+=1;
            }
        }
    }
    if tracks.is_empty(){return Err("E_EVIDENCE: actual acquired field did not establish changing general rig pose, root travel or authored morph controls".into());}
    let mut witness=json!({"schema":"asterion.e04-general-affine-motion/1","observedJointSamples":observed,"projectedSquaredErrorBefore":before,"projectedSquaredErrorAfter":after,
        "depthMotionIndependentlyObserved":false,"originalRestScalePreserved":true,"rootTravelObserved":travel_changed&&direct_travel&&responsive.is_none(),"rootTravelChannelChanged":travel_changed,"actualJointCount":n,"generatedReflectedCycle":mirror});
    if let Some(s)=subjects{witness["independentSkinRootMotion"]=json!({"schema":"asterion.e04-independent-skin-root-motion/1","sourceIndependentRoots":s.roots.len(),"actualRootChannels":active_subject_tracks,"observedRootSamples":subject_checked,"unobservedRootSamplesHeld":subject_unsupported,"sharedRootAveraging":false,"staticSceneGeometryMovedByRootWrapper":false,"independentDepthObserved":false});}
    if subject_inferred>0{witness["independentOccludedSubjectContinuation"]=json!({"schema":"asterion.e04-independent-withheld-subject-travel/1",
        "inferredRootSamples":subject_inferred,"independentDescendantBranchVotes":subject_inferred_branches,"supportedDescendantSamples":subject_inferred_samples,
        "retainPreviousTravelSquaredError":subject_baseline,"leaveOneBranchOutSquaredError":subject_withheld,"appliedCommonTravelSquaredError":subject_applied,
        "exclusiveOriginalAndCurrentRasterRegions":true,"rootIndependentlyObserved":false,"depthMotionIndependentlyObserved":false,"sharedMotionFieldNotIndependentCapture":true});}
    if let Some(opening)=morph_active{witness["actualEditableMorphMotion"]=json!({"schema":"asterion.e04-original-morph-surface-motion/1",
        "openingOriginalSurfaceAnchors":opening.anchors(),"sourceSupportedPathSamples":morph_paths.iter().flatten().filter(|p|p.is_some()).count(),
        "actualEditableWeightTracks":active_morph_tracks,"acceptedShapeUpdates":morph_witness.accepted,"acceptedSurfaceAnchorRows":morph_witness.supported,
        "fitSquaredErrorBefore":morph_witness.fit_before,"fitSquaredErrorAfter":morph_witness.fit_after,
        "heldoutSquaredErrorBefore":morph_witness.held_before,"heldoutSquaredErrorAfter":morph_witness.held_after,
        "originalMorphBasisAndDefaultControlsPreserved":true,"actualPosedFaceCollapseChecked":true,
        "completeOriginalCrossPartContactSceneRetained":opening.complete_contact_scene(),
        "exactCrossPartContactChecks":morph_witness.contact_checked,"contactRejectedControlProposals":morph_witness.contact_rejected,
        "contactCorrectedShorterShapeUpdates":morph_witness.contact_shortened,"contactDeferredForActualGrant":morph_witness.contact_deferred,
        "continuousSweptOrSamePartContactEstablished":false,
        "sourceVisibilityAndMeasuredFieldSupportRequired":true,"independentDepthMotionObserved":false,
        "continuousMorphIdentityIndependentlyEstablished":false,"posedSelfIntersectionOrContinuousContactVerified":false});}
    if let Some(opening)=terminal_active{witness["actualTerminalSurfaceMotion"]=json!({"schema":"asterion.e04-registered-terminal-surface-motion/1",
        "exactOpeningSurfaceAnchors":opening.anchors.len(),"sourceSupportedPathSamples":terminal_paths.iter().flatten().filter(|p|p.is_some()).count(),
        "acceptedLeafPoseUpdates":terminal_witness.accepted,"acceptedActualSurfaceSamples":terminal_witness.samples,
        "fitSquaredErrorBefore":terminal_witness.fit_before,"fitSquaredErrorAfter":terminal_witness.fit_after,
        "heldoutSquaredErrorBefore":terminal_witness.held_before,"heldoutSquaredErrorAfter":terminal_witness.held_after,
        "originalJointCentersAndNonterminalRotationsPreserved":true,"actualOpeningFrontRayAndRigidSkinVerified":true,
        "sourceRasterVisibilityAndMeasuredFieldSupportRequired":true,"independentDepthMotionObserved":false,
        "continuousSurfaceIdentityIndependentlyEstablished":false});}
    if bridge_gaps>0{witness["parentRelativeOccludedPoseContinuation"]=json!({"schema":"asterion.e04-parent-relative-occluded-pose/1",
        "sourceBracketedGaps":bridge_gaps,"sourceInterpolatedPointHints":bridge_samples,"comparedPresentationSamples":bridge_witness.compared,
        "acceptedPortablePoseSamples":bridge_witness.accepted,"resourceDeferredSamples":bridge_witness.deferred,
        "hintSquaredErrorBefore":bridge_witness.hint_before,"hintSquaredErrorAfter":bridge_witness.hint_after,
        "observedPointRowsUnchanged":true,"noWorseningOfObservedJointFit":true,"rootTravelNotInferredFromHints":true,
        "parentContinuouslySupportedInSource":true,"jointIdentityIndependentlyEstablished":false,"depthMotionObserved":false,
        "independentMotionCapture":false,"offlineEndpointInterpolationNotObservation":true});}
    if let Some(bank)=skin{witness["actualPosedSkinCorrection"]=skin_correction.report(bank);}
    if let Some(bank)=contact{witness["actualStageContactCorrection"]=contact_witness.report(bank);}
    if inferred_frames>0{witness["unsupportedRootContinuation"]=json!({"schema":"asterion.e04-withheld-branch-common-planar-travel/1",
        "inferredPresentationSamples":inferred_frames,"branchVotes":inferred_branches,"supportedDescendantSamples":inferred_samples,
        "retainPreviousTravelSquaredError":root_baseline,"leaveOneBranchOutSquaredError":root_withheld,"appliedCommonTravelSquaredError":root_applied,
        "unknownRootBecameObserved":false,"independentMotionCapture":false,"distinctTargetRegionsRequired":true,"sharedMotionFieldNotIndependentCapture":true,"depthInferred":false,"cameraMotionInferred":false});}
    if let Some(bank)=responsive.as_ref(){witness["responsiveK06"]=bank.proof()?;}
    if let Some(proof)=visibility_witness{witness["sourceVisibility"]=proof;}
    if camera.is_some(){witness["actualOpeningProjection"]=json!({"actualRegisteredOpening":true,"projectedOpeningJoints":projected.iter().filter(|v|v.is_some()).count(),
        "metricResidualSpace":"opening-camera-reference-depth-plane","fullPerspectiveJacobian":true,"rootDepthAssumption":"original-opening-camera-plane",
        "sourceCameraMotionIndependentlyObserved":false,"actualAuthoredRenderCameraSeparate":true,"jointVisibilityIndependentlyEstablished":false,"depthMotionIndependentlyObserved":false});}
    let cycles=laws.iter().zip(&paths).zip(&cycle_travel).filter(|((law,_),_)|law.closed).map(|((law,path),travel)|json!({
        "authoredPeriodSeconds":law.tracks.len()as f64/law.fps,"wholeRepeatsForClosedPlayback":if closed&&!mirror{Some(law.repeat_count(frames,fps as f64))}else{None},
        "commonRootEndpointDisplacement":travel,"endpointSupportedJoints":path.0.iter().filter(|trace|Law::endpoint(trace).is_some()).count(),
        "closedPlaybackInPlace":closed&&!mirror,"unknownEndpointsExtrapolated":false,"sourceCameraMotionIndependentlyObserved":false})).collect::<Vec<_>>();
    if !cycles.is_empty(){witness["actualCycleTiming"]=json!(cycles);}
    let adaptive=laws.iter().filter_map(|law|law.adaptive.as_ref()).collect::<Vec<_>>();
    if !adaptive.is_empty(){
        witness["adaptiveOriginalRasterField"]=json!({"schema":"asterion.e04-adaptive-original-motion/1",
            "sourceLaws":adaptive.len(),"actualAnchorCounts":adaptive.iter().map(|bank|bank.intervals.iter().map(|row|row.anchors.len()).collect::<Vec<_>>()).collect::<Vec<_>>(),
            "spatiallyValidatedIntervals":adaptive.iter().flat_map(|bank|bank.intervals.iter()).filter(|row|row.interpolation_accepted).count(),
            "actualJointPathIntervals":actual_joint_intervals,
            "verifiedPeriodicMaterialPaths":adaptive.iter().map(|bank|bank.periodic_paths.len()).sum::<usize>(),
            "cyclicInterpolationValidatedSameCapture":adaptive.iter().filter(|bank|bank.periodic_validation.as_ref().is_some_and(|v|v.accepted)).count(),
            "cyclicFieldUsesFixedExactlyClosedMaterialPathWeights":true,
            "perIntervalSparseFieldNotWrapped":true,
            "outsideObservedHullNotExtrapolatedByAdaptiveField":true,"anatomicalIdentityIndependentlyObserved":false});
    }
    if measured_intervals>0{witness["actualRasterAnchorFit"]=json!({"intervals":measured_intervals,"selectedIntervals":refined_intervals,"actualJointPathIntervals":actual_joint_intervals,
        "heldoutAnchorPairs":heldout,"baselineHeldoutSquaredError":grid_error,"actualPositionHeldoutSquaredError":measured_error,"heldoutSameRasterNotIndependentCapture":true,"extrapolationClaimed":false});}
    Ok((tracks,travel_values,witness))
}

fn append_tracks(raw:&[u8],doc:&gltf::Document,json:&Value,bin:&[u8],rig:&Rig,tracks:Vec<Track>,b:&mut Numeric,c:&AtomicBool)->Result<Vec<u8>>{
    append_tracks_checked(raw,doc,json,bin,rig,tracks,&BTreeSet::new(),b,c,|_,_,_,_|Ok(()))
}
/// Existing learned and authored raster routes retain their exact sampled
/// STEP contract. Only independently qualified source-transfer tracks may
/// opt into continuous glTF interpolation.
fn append_tracks_checked(raw:&[u8],doc:&gltf::Document,json:&Value,bin:&[u8],rig:&Rig,tracks:Vec<Track>,
    linear:&BTreeSet<(usize,&'static str)>,b:&mut Numeric,c:&AtomicBool,
    readback:impl FnOnce(&gltf::Document,&[u8],&mut Numeric,&AtomicBool)->Result<()>)->Result<Vec<u8>>{
    append_tracks_named(raw,doc,json,bin,rig,tracks,linear,b,c,readback,"Asterion E04 observed motion")
}
fn append_tracks_named(raw:&[u8],doc:&gltf::Document,json:&Value,bin:&[u8],rig:&Rig,tracks:Vec<Track>,
    linear:&BTreeSet<(usize,&'static str)>,b:&mut Numeric,c:&AtomicBool,
    readback:impl FnOnce(&gltf::Document,&[u8],&mut Numeric,&AtomicBool)->Result<()>,clip_name:&str)->Result<Vec<u8>>{
    append_tracks_named_modes(raw,doc,json,bin,rig,tracks,linear,&BTreeSet::new(),b,c,readback,clip_name)
}
// Shared binary/accessor writer for every exact portable local animation
// channel. The caller retains scene/node authority and independently reopens
// the final GLB. Cubic TRS uses the same standard accessor incidence as morph
// weights (VEC3/VEC4 rows rather than scalar morph coefficients).
fn append_motion_channels(output:&mut Value,bin:&[u8],tracks:Vec<Track>,linear:&BTreeSet<(usize,&'static str)>,cubic:&BTreeSet<(usize,&'static str)>,b:&mut Numeric,c:&AtomicBool,clip_name:&str)->Result<Vec<u8>>{
    let mut binary=Vec::new();let extent=tracks.iter().try_fold(bin.len(),|sum,t|sum.checked_add(t.times.len().checked_add(t.values.len())?.checked_mul(4)?))
        .ok_or("E_LIMIT: actual GLB animation binary extent")?;
    b.reserve(extent as u64)?;binary.try_reserve_exact(extent)?;binary.extend_from_slice(bin);
    let mut samplers=Vec::new();let mut channels=Vec::new();
    for track in tracks{b.charge((track.times.len()+track.values.len())as u64*8,c)?;
        if cubic.contains(&(track.node,track.path))&&(!matches!(track.path,"weights"|"translation"|"scale"|"rotation")||track.times.len().checked_mul(track.width).and_then(|n|n.checked_mul(3))!=Some(track.values.len())){
            return Err("E_SHAPE: actual cubic scene accessor extent".into())
        }
        let mut append=|data:&[f32],width:usize,kind:&str,bounds:Option<[f32;2]>|->Result<usize>{
            let start=binary.len();for v in data{binary.extend_from_slice(&v.to_le_bytes());}
            let views=output["bufferViews"].as_array_mut().ok_or("E_SHAPE: actual GLB buffer views")?;let view=views.len();views.push(json!({"buffer":0,"byteOffset":start,"byteLength":data.len()*4}));
            let access=output["accessors"].as_array_mut().ok_or("E_SHAPE: actual GLB accessors")?;let index=access.len();let mut row=json!({"bufferView":view,"componentType":5126,"count":data.len()/width,"type":kind});
            if let Some([a,z])=bounds{row["min"]=json!([a]);row["max"]=json!([z]);}access.push(row);Ok(index)
        };
        let input=append(&track.times,1,"SCALAR",Some([track.times[0],*track.times.last().unwrap()]))?;
        let out=if track.path=="weights"{append(&track.values,1,"SCALAR",None)?}
            else{append(&track.values,track.width,if track.width==4{"VEC4"}else{"VEC3"},None)?};
        let s=samplers.len();samplers.push(json!({"input":input,"output":out,"interpolation":if cubic.contains(&(track.node,track.path)){"CUBICSPLINE"}else if linear.contains(&(track.node,track.path)){"LINEAR"}else{"STEP"}}));channels.push(json!({"sampler":s,"target":{"node":track.node,"path":track.path}}));
    }
    if output["animations"].is_null(){output["animations"]=json!([]);}let animations=output["animations"].as_array_mut().ok_or("E_SHAPE: original GLB animations")?;
    animations.push(json!({"name":clip_name,"samplers":samplers,"channels":channels}));
    output["buffers"][0]["byteLength"]=json!(binary.len());Ok(binary)
}
fn append_tracks_named_modes(raw:&[u8],doc:&gltf::Document,json:&Value,bin:&[u8],rig:&Rig,mut tracks:Vec<Track>,
    linear:&BTreeSet<(usize,&'static str)>,cubic:&BTreeSet<(usize,&'static str)>,b:&mut Numeric,c:&AtomicBool,
    readback:impl FnOnce(&gltf::Document,&[u8],&mut Numeric,&AtomicBool)->Result<()>,clip_name:&str)->Result<Vec<u8>>{
    if !linear.is_disjoint(cubic){return Err("E_CONFLICT: actual track interpolation policy".into())}
    let source_scene=&json["scenes"][rig.scene];let mut output=json.clone();
    let reservation=crate::native_program::value_bytes(&output,b.max_bytes.saturating_sub(b.live_bytes),0)?;b.reserve(reservation)?;
    if tracks.iter().any(|t|t.node==usize::MAX){
        // A new derivative-only root carries the observed global motion of
        // *all* selected geometry and joints. Source node ordinals, local
        // transforms, and any unskinned accessories stay untouched.
        if doc.scenes().len()!=1{return Err("E_SCOPE: global travel needs an unambiguous single selected source scene".into());}
        let children=source_scene["nodes"].clone();let list=output["nodes"].as_array_mut().ok_or("E_SHAPE: actual source nodes")?;
        let root=list.len();list.push(json!({"name":"E04 observed root travel","children":children,"translation":[0.,0.,0.]}));
        output["scenes"][rig.scene]["nodes"]=json!([root]);for t in &mut tracks{if t.node==usize::MAX{t.node=root;}}
    }
    let mut decomposed=BTreeSet::new();
    for track in &tracks{
        let i=track.node;
        if track.path=="weights"||i>=rig.locals.len()||json["nodes"][i]["matrix"].is_null()||!decomposed.insert(i){continue;}
        let local=matrix_joint_local(rig.locals[i],rig.animated[i].ok_or("E_BINDING: animated matrix joint")?)?;
        // Existing animation-pointer channels that target this matrix cannot
        // silently change their meaning as a result of a derivative edit.
        let matrix_pointer=format!("/nodes/{i}/matrix");
        if json["animations"].as_array().into_iter().flatten().any(|a|a["channels"].as_array().into_iter().flatten().any(|v|
            v["target"]["extensions"]["KHR_animation_pointer"]["pointer"].as_str().is_some_and(|p|p==matrix_pointer||p.starts_with(&format!("{matrix_pointer}/"))))){
            return Err("E_CAPABILITY: an original animation addresses this joint matrix directly".into());
        }
        let node=output["nodes"][i].as_object_mut().ok_or("E_SHAPE: original matrix joint node")?;
        node.remove("matrix");
        node.insert("translation".into(),json!(local.translation.map(|v|v as f32)));
        node.insert("rotation".into(),json!(local.rotation.map(|v|v as f32)));
        node.insert("scale".into(),json!(local.scale.map(|v|v as f32)));
    }
    let binary=append_motion_channels(&mut output,bin,tracks,linear,cubic,b,c,clip_name)?;let mut encoded=serde_json::to_vec(&output)?;while encoded.len()%4!=0{encoded.push(b' ');}
    let total=28usize.checked_add(encoded.len()).and_then(|v|v.checked_add(binary.len())).ok_or("E_LIMIT: actual portable rig output bytes")?;
    let total32=u32::try_from(total)?;b.reserve(total as u64)?;let mut result=Vec::with_capacity(total);
    for word in [0x46546c67u32,2,total32,u32::try_from(encoded.len())?,0x4e4f534a]{result.extend_from_slice(&word.to_le_bytes());}result.extend_from_slice(&encoded);
    result.extend_from_slice(&u32::try_from(binary.len())?.to_le_bytes());result.extend_from_slice(&0x004e4942u32.to_le_bytes());result.extend_from_slice(&binary);
    // Independently reopen exact compiled source and derivative. Original
    // bytes and every original material/skin/node/accessor remain exact.
    let reopened=gltf::binary::Glb::from_slice(&result)?;let newbin=reopened.bin.as_deref().ok_or("E_INTEGRITY: derivative GLB complete BIN")?;
    if newbin.get(..bin.len())!=Some(bin){return Err("E_INTEGRITY: original native geometry/material bytes changed".into());}
    let (actual_doc,actual,_)=crate::scene_asset::reopen_editable_glb_document(&result,&reopened.json,newbin,None,b,c)?;
    readback(&actual_doc,newbin,b,c)?;
    if !decomposed.is_empty(){
        // Independently parse the serialized derivative, re-evaluate all
        // original node worlds before animation, and verify unchanged bind
        // matrices against their actual skinned mesh worlds.
        b.reserve((rig.locals.len() as u64).checked_mul(128).ok_or("E_LIMIT: editable original matrix world verification")?)?;
        let mut world=vec![identity();rig.locals.len()];
        for &i in &rig.order{
            b.charge(256,c)?;
            let node=actual_doc.nodes().nth(i).ok_or("E_SCOPE: reopened original joint ordinal")?;
            let m=ordinary_matrix(node.transform().matrix());
            if decomposed.contains(&i){
                let local=rig.animated[i].unwrap();
                matrix_joint_local(rig.locals[i],local)?;
                for col in 0..4{let magnitude=(0..4).map(|r|rig.locals[i][r][col].abs()).fold(0.,f64::max);
                    if (0..4).any(|r|(m[r][col]-rig.locals[i][r][col]).abs()>8.*f64::from(f32::EPSILON)*magnitude.max(f64::MIN_POSITIVE)){return Err("E_INTEGRITY: serialized editable joint changed original matrix".into());}}
            }
            world[i]=rig.parents[i].map_or(m,|p|mul(world[p],m));
            if bounded_error(world[i],rig.rest[i])>1e-5{return Err("E_INTEGRITY: serialized editable joint altered original bind-world geometry".into());}
        }
        for &node_index in &rig.order{let node=actual_doc.nodes().nth(node_index).ok_or("E_SCOPE: reopened original active node")?;
            if let Some(skin)=node.skin(){let binds=skin.reader(|buffer|if buffer.index()==0{Some(newbin)}else{None}).read_inverse_bind_matrices();
                let joints=skin.joints().collect::<Vec<_>>();
                let matrices=binds.map(|rows|rows.map(ordinary_matrix).collect::<Vec<_>>()).unwrap_or_else(||vec![identity();joints.len()]);
                if matrices.len()!=joints.len(){return Err("E_INTEGRITY: reopened editable bind palette extent".into());}
                for(joint,bind)in joints.iter().zip(matrices){b.charge(768,c)?;if bounded_error(mul(world[joint.index()],bind),world[node.index()])>1e-5{return Err("E_INTEGRITY: reopened editable matrix joint inverse bind closure".into());}}
            }
        }
    }
    for key in ["meshes","skins","materials","images","textures","samplers"]{if actual[key]!=json[key]{return Err("E_INTEGRITY: original GLB material or skin topology changed".into());}}
    let original_nodes=json["nodes"].as_array().ok_or("E_SHAPE: original nodes")?;
    let actual_nodes=actual["nodes"].as_array().ok_or("E_SHAPE: derivative nodes")?;
    for (i,old) in original_nodes.iter().enumerate(){
        let new=actual_nodes.get(i).ok_or("E_INTEGRITY: derivative original node ordinal")?;
        if decomposed.contains(&i){
            let mut a=old.clone();let mut z=new.clone();
            for field in ["matrix","translation","rotation","scale"]{a.as_object_mut().unwrap().remove(field);z.as_object_mut().unwrap().remove(field);}
            if a!=z||new.get("matrix").is_some(){return Err("E_INTEGRITY: derivative original matrix node changed non-transform metadata".into());}
        }else if old!=new{return Err("E_INTEGRITY: original editable node changed".into());}
    }
    for key in ["accessors","bufferViews","animations"]{let old=json[key].as_array().map(Vec::as_slice).unwrap_or(&[]);
        if actual[key].as_array().and_then(|v|v.get(..old.len()))!=Some(old){return Err("E_INTEGRITY: original editable GLB catalog changed".into());}}
    b.charge((raw.len()as u64).checked_add(total as u64).ok_or("E_LIMIT: actual output reread digest")?,c)?;Ok(result)
}
// The same actual named local joint and rest axes used by original-source
// teacher; duplicated or unnamed source labels are not silently retargeted.
fn direct_joint_contexts(rig:&Rig,doc:&gltf::Document)->Value{
    let mut counts=std::collections::BTreeMap::<String,usize>::new();
    for &i in &rig.joints{if let Some(name)=doc.nodes().nth(i).and_then(|n|n.name().map(str::to_owned)).filter(|s|!s.trim().is_empty()){
        *counts.entry(name).or_default()+=1;}}
    let mut rows=Vec::new();
    for (slot,&i) in rig.joints.iter().enumerate(){
        let Some(name)=doc.nodes().nth(i).and_then(|n|n.name().map(str::to_owned)).filter(|n|counts.get(n)==Some(&1))else{continue;};
        let parent=rig.joint_parents[slot].and_then(|p|doc.nodes().nth(rig.joints[p])).and_then(|n|n.name().map(str::to_owned));
        let l=rig.animated[i].unwrap();rows.push(json!({"node":i,"joint":crate::owned_spatial_rotation::joint_context(&name,parent.as_deref(),l.translation,l.rotation,l.scale)}));
    }
    json!(rows)
}
fn translation_metrics(rig:&Rig,doc:&gltf::Document,b:&mut Numeric,c:&AtomicBool)->Result<Value>{
    let active=rig.order.iter().copied().collect::<BTreeSet<_>>();
    let scales=b.with_live_scope(|b|crate::owned_spatial_translation::metric_scales(doc,&active,b,c))?;
    Ok(json!(scales.iter().map(|(&node,&scale)|json!({"node":node,"metric":scale})).collect::<Vec<_>>()))
}
fn produce_direct(raw:&[u8],plan:&Value,frames:usize,fps:usize,closed:bool,b:&mut Numeric,c:&AtomicBool)->Result<(Vec<u8>,Value)>{
    let initial_memory=b.live_bytes;let initial_work=b.work;
    match produce_direct_once(raw,plan,frames,fps,closed,b,c){
        Err(error)if plan["schema"]==direct_actions::SCHEMA&&plan["transitionPolicy"]==direct_actions::TRANSITION&&
            error.to_string().starts_with("E_EVIDENCE: direct learned motion introduced an unresolved actual skinned-face collapse")=>{
            // A proposed eased blend is not independent physical truth. If
            // actual skin checks reject it, retain the previous endpoint
            // bridge algorithm as a whole-clip alternative, never splice
            // individually valid poses from unrelated candidates. Charge
            // the failed candidate's real work; retry only with actual grant.
            b.live_bytes=initial_memory;
            if b.max_work.saturating_sub(b.work)<b.work.saturating_sub(initial_work){return Err(error);}
            let mut fallback=plan.clone();fallback.as_object_mut().unwrap().remove("transitionPolicy");
            let (bytes,mut witness)=produce_direct_once(raw,&fallback,frames,fps,closed,b,c)?;
            witness["motion"]["actualTransitionCompetitor"]=json!({"requested":direct_actions::TRANSITION,
                "selected":"endpoint-only-bridge","easedCandidatePassedSkinChecks":false,
                "completeFallbackSkinChecksRequired":true,"independentMotionQualityVerified":false});
            Ok((bytes,witness))
        }
        result=>result
    }
}
fn produce_direct_once(raw:&[u8],plan:&Value,frames:usize,fps:usize,closed:bool,b:&mut Numeric,c:&AtomicBool)->Result<(Vec<u8>,Value)>{
    use crate::{owned_spatial_rotation as learned,owned_spatial_translation as travel};
    if frames<2||fps==0||!matches!(plan["schema"].as_str(),Some(learned::MARKER|direct_actions::SCHEMA)){return Err("E_CLOCK: actual learned spatial action".into());}
    let actual_sha=format!("{:x}",Sha256::digest(raw));if plan["sourceSha256"]!=actual_sha{return Err("E_BINDING: direct learned animation source changed".into());}
    let glb=gltf::binary::Glb::from_slice(raw)?;let bin=glb.bin.as_deref().ok_or("E_TYPE: original portable rig buffer")?;
    let (doc,j,_)=crate::scene_asset::reopen_editable_glb_document(raw,&glb.json,bin,None,b,c)?;
    let rig=Rig::read(&doc,&j,bin,b,c)?;let contexts=direct_joint_contexts(&rig,&doc);
    let digest=crate::operative::digest("e04-actual-direct-rig-contexts/1",&contexts)?;
    if plan["rigDigest"]!=digest{return Err("E_BINDING: actual learned motion target rig changed".into());}
    let joined=if plan["schema"]==direct_actions::SCHEMA{
        let roots=rig.joints.iter().enumerate().filter(|(slot,_)|rig.joint_parents[*slot].is_none()).map(|(_,node)|*node).collect::<BTreeSet<_>>();
        Some(direct_actions::join(plan,frames,fps,&roots,b,c)?)
    }else{None};
    let plan=joined.as_ref().map_or(plan,|(value,_)|value);
    let candidates=rows(&plan["tracks"])?;let mut rotation_keys=BTreeMap::new();let mut translation_keys=BTreeMap::new();
    let metrics=if candidates.iter().any(|r|r["kind"]=="translation"){
        let metrics=translation_metrics(&rig,&doc,b,c)?;
        if plan["travelMetricDigest"]!=crate::operative::digest("e04-native-local-skeleton-metric/1",&metrics)?{
            return Err("E_BINDING: actual learned metric movement target changed".into());}
        metrics
    }else{Value::Null};
    for row in candidates{
        let node=index(&row["node"])?;
        rows(&contexts)?.iter().find(|v|v["node"]==node as u64&&v["joint"]==row["joint"]).ok_or("E_BINDING: exact learned joint identity and rest axes")?;
        let slot=rig.joint_index.get(node).copied().flatten().ok_or("E_BINDING: actual learned joint scope")?;
        if row["kind"]=="translation"{
            let metric=rows(&metrics)?.iter().find(|r|r["node"]==node as u64).ok_or("E_EVIDENCE: exact target skeleton metric")?;
            let scale=finite(&metric["metric"])?;let keys=travel::read_keys(&row["curve"])?;
            if closed&&!travel::closed(&keys){return Err("E_EVIDENCE: direct learned travel is not a closed action".into());}
            if translation_keys.insert(slot,(scale,keys)).is_some(){return Err("E_BINDING: duplicate learned translation joint".into());}
        }else{
            if !matches!(row["kind"].as_str(),None|Some("rotation")){return Err("E_TYPE: actual learned spatial channel".into());}
            let keys=learned::read_keys(&row["curve"])?;
            if closed{
                let a=keys.first().unwrap().1;let z=keys.last().unwrap().1;
                if (0..4).map(|i|a[i]*z[i]).sum::<f64>().abs()<0.99999{return Err("E_EVIDENCE: direct learned rotation is not a closed action".into());}
            }
            if rotation_keys.insert(slot,keys).is_some(){return Err("E_BINDING: duplicate learned rotation joint".into());}
        }
    }
    let count=(rotation_keys.len()+translation_keys.len())as u64;
    if count==0{return Err("E_EVIDENCE: no actual learned local motion tracks".into());}
    b.reserve(count.checked_mul(frames as u64).and_then(|n|n.checked_mul(32)).ok_or("E_LIMIT: actual direct local tracks")?)?;
    let bank=skin_quality::SkinQuality::read_with_static_morphs(&rig,&doc,bin,&BTreeSet::new(),b,c)?;
    let rest=vec![QID;rig.joints.len()];b.reserve((rig.locals.len()as u64).checked_mul(1536).ok_or("E_LIMIT: actual translated rig working set")?)?;let mut posed_rig=rig.clone();
    let mut rotations=rotation_keys.keys().map(|&slot|Track{node:rig.joints[slot],path:"rotation",times:Vec::new(),values:Vec::new(),width:4}).collect::<Vec<_>>();
    let mut translations=translation_keys.keys().map(|&slot|Track{node:rig.joints[slot],path:"translation",times:Vec::new(),values:Vec::new(),width:3}).collect::<Vec<_>>();
    let mut moving=false;let mut checked=0usize;let mut first=BTreeMap::new();let mut first_translation=BTreeMap::new();let mut travelled=false;
    for frame in 0..frames{
        b.charge(count*96,c)?;let phase=if closed&&frame==frames-1{0.}else{frame as f64/(frames-1)as f64};
        let mut pose=rest.clone();
        for ((&slot,keys),track) in rotation_keys.iter().zip(rotations.iter_mut()){
            let r=rig.animated[rig.joints[slot]].unwrap().rotation;
            let target=learned::compose(r,learned::interpolate(keys,phase)?)?;
            pose[slot]=qnormalize(qmul(target,[-r[0],-r[1],-r[2],r[3]]))?;
            let initial=first.entry(slot).or_insert(target);moving|=(0..4).map(|i|initial[i]*target[i]).sum::<f64>().abs()<1.-1e-10;
            track.push(frame,fps,&target.map(|v|v as f32),frame+1==frames)?;
        }
        for ((&slot,(scale,keys)),track) in translation_keys.iter().zip(translations.iter_mut()){
            let node=rig.joints[slot];let r=rig.animated[node].unwrap();
            let target=travel::compose(r.translation,*scale,travel::interpolate(keys,phase))?.map(|v|v as f32);
            let initial=first_translation.entry(slot).or_insert(target);let displacement=target.iter().zip(initial.iter()).any(|(a,z)|a!=z);
            moving|=displacement;travelled|=displacement&&rig.joint_parents[slot].is_none();
            posed_rig.animated[node]=Some(Local{translation:target.map(f64::from),..r});
            track.push(frame,fps,&target,frame+1==frames)?;
        }
        if let Some(bank)=bank.as_ref(){
            if !bank.nonworse(&rig,&rest,&posed_rig,&pose,b,c)?{return Err("E_EVIDENCE: direct learned motion introduced an unresolved actual skinned-face collapse or exceeded pose check resources".into());}
            checked+=1;
        }
    }
    if !moving{return Err("E_EVIDENCE: direct learned local tracks produce no actual motion".into());}
    rotations.extend(translations);
    let output=append_tracks(raw,&doc,&j,bin,&rig,rotations,b,c)?;
    let mut witness=json!({"rig":rig.description(),"motion":{"schema":learned::MARKER,"sourceBoundDirectLearnedLocalRotations":!rotation_keys.is_empty(),
        "sourceBoundDirectLearnedLocalTranslations":!translation_keys.is_empty(),"learnedTrackCount":count,"actualCheckedSkinSamples":checked,
        "rootTravelChannelChanged":travelled,"independentCaptureClaimed":false,"rasterIkUsed":false,
        "untargetedJointsRetained":true,"originalGeometryMaterialAndBindPreserved":true,"independentMotionQualityVerified":false}});
    if let Some((_,clock))=joined{witness["motion"]["authoredActionClock"]=clock;}
    Ok((output,witness))
}
const AUTHORED_E03_KEYS:&str="asterion.e03-authored-editable-keys/1";
/// Explicitly authored joint poses are an E03 editable construction, not
/// learned E04 inference or a hidden Motion Knowledge dependency. Observe
/// the actual receiver's joint identities, retain all other tracks and
/// original surface bytes, and reject collapsed sampled skin.
fn authored_pose_keys(raw:&[u8],plan:&Value,frames:usize,fps:usize,closed:bool,b:&mut Numeric,c:&AtomicBool)->Result<(Vec<u8>,Value)>{
    if frames==0||fps==0||plan["schema"]!=AUTHORED_E03_KEYS||plan["frames"]!=frames as u64||plan["fps"]!=fps as u64{
        return Err("E_CLOCK: exact authored E03 model motion".into());
    }
    let source=format!("{:x}",Sha256::digest(raw));
    if plan["sourceSha256"]!=source{return Err("E_BINDING: authored E03 model changed".into());}
    let glb=gltf::binary::Glb::from_slice(raw)?;let bin=glb.bin.as_deref().ok_or("E_TYPE: authored E03 embedded GLB")?;
    let (doc,j,_)=crate::scene_asset::reopen_editable_glb_document(raw,&glb.json,bin,None,b,c)?;
    let rig=Rig::read(&doc,&j,bin,b,c)?;
    let contexts=direct_joint_contexts(&rig,&doc);
    if plan["rigDigest"]!=crate::operative::digest("e04-actual-direct-rig-contexts/1",&contexts)?{
        return Err("E_BINDING: authored E03 receiver joint roster changed".into());
    }
    let mut keys=BTreeMap::<usize,Vec<(usize,Quat)>>::new();
    for row in rows(&plan["tracks"])?{
        let node=index(&row["node"])?;
        let slot=rig.joint_index.get(node).copied().flatten().ok_or("E_SCOPE: authored actual editable joint")?;
        if keys.contains_key(&slot){return Err("E_BINDING: duplicate authored joint track".into());}
        let mut curve=Vec::<(usize,Quat)>::new();
        for key in rows(&row["keys"])?{
            b.charge(96,c)?;
            let frame=index(&key["frame"])?;
            if frame>=frames||curve.last().is_some_and(|(previous,_)|*previous>=frame){return Err("E_CLOCK: authored key is outside or unordered on exact film clock".into());}
            let values=rows(&key["rotation"])?;
            if values.len()!=4{return Err("E_SHAPE: authored local quaternion".into());}
            let q=[finite(&values[0])?,finite(&values[1])?,finite(&values[2])?,finite(&values[3])?];
            let length=q.iter().fold(0f64,|sum,v|sum.hypot(*v));
            if (length-1.).abs()>1e-5{return Err("E_NUMERIC: authored unit quaternion".into());}
            curve.push((frame,qnormalize(q)?));
        }
        if curve.is_empty(){return Err("E_EVIDENCE: authored joint requires a key".into());}
        // Unauthored beginning holds rest and an unauthored tail holds
        // the last actual selected pose; no guessed endpoint is inserted.
        if curve[0].0!=0{curve.insert(0,(0,QID));}
        if curve.last().unwrap().0!=frames-1{curve.push((frames-1,curve.last().unwrap().1));}
        if closed{
            let first=curve[0].1;let last=curve.last().unwrap().1;
            if (0..4).map(|i|first[i]*last[i]).sum::<f64>().abs()<1.-1e-8{return Err("E_CLOCK: authored loop endpoints do not close".into());}
        }
        keys.insert(slot,curve);
    }
    if keys.is_empty(){return Err("E_EVIDENCE: no authored editable joint selection".into());}
    let count=keys.len()as u64;
    let key_count=keys.values().try_fold(0u64,|total,curve|total.checked_add(curve.len()as u64).ok_or("E_LIMIT: authored key roster"))?;
    b.reserve(key_count.checked_mul(64).and_then(|n|n.checked_add(count.checked_mul(frames as u64)?.checked_mul(32)?)).ok_or("E_LIMIT: authored editable animation tracks")?)?;
    let bank=skin_quality::SkinQuality::read_with_static_morphs(&rig,&doc,bin,&BTreeSet::new(),b,c)?
        .ok_or("E_EVIDENCE: actual skin samples unavailable for authored E03 pose validation")?;
    let rest=vec![QID;rig.joints.len()];
    let mut tracks=keys.keys().map(|&slot|Track{node:rig.joints[slot],path:"rotation",times:Vec::new(),values:Vec::new(),width:4}).collect::<Vec<_>>();
    let mut changed=false;
    for frame in 0..frames{
        b.charge(count.checked_mul(96).ok_or("E_LIMIT: authored joint sample work")?,c)?;
        let mut pose=rest.clone();
        for ((&slot,curve),track) in keys.iter().zip(tracks.iter_mut()){
            let upper=curve.partition_point(|(at,_)|*at<=frame);
            let lower=upper.saturating_sub(1);
            let (at,a)=curve[lower];
            let delta=if at==frame||upper==curve.len(){a}else{
                let (next,mut z)=curve[upper];
                let t=(frame-at)as f64/(next-at)as f64;
                let mut dot=(0..4).map(|i|a[i]*z[i]).sum::<f64>();
                if dot<0.{z=z.map(|v|-v);dot=-dot;}
                if dot>0.9995{qnormalize(std::array::from_fn(|i|a[i]*(1.-t)+z[i]*t))?}
                else{
                    let angle=dot.clamp(-1.,1.).acos();let denominator=angle.sin();
                    qnormalize(std::array::from_fn(|i|(a[i]*((1.-t)*angle).sin()+z[i]*(t*angle).sin())/denominator))?
                }
            };
            changed|=delta[3].abs()<1.-1e-10;
            pose[slot]=delta;
            let target=qnormalize(qmul(delta,rig.animated[rig.joints[slot]].unwrap().rotation))?;
            track.push(frame,fps,&target.map(|v|v as f32),frame+1==frames)?;
        }
        if !bank.nonworse(&rig,&rest,&rig,&pose,b,c)?{
            return Err("E_EVIDENCE: authored E03 pose introduced an unresolved actual skinned-face collapse or exceeded pose check resources".into());
        }
    }
    if !changed{return Err("E_EVIDENCE: authored track leaves every joint at its original rest rotation".into());}
    let mut expected=BTreeMap::new();
    for track in &tracks{
        b.charge((track.times.len()+track.values.len())as u64*4,c)?;
        let mut hash=Sha256::new();
        for value in track.times.iter().chain(track.values.iter()){hash.update(value.to_le_bytes());}
        expected.insert(track.node,(track.times.len(),format!("{:x}",hash.finalize())));
    }
    let bytes=append_tracks_named(raw,&doc,&j,bin,&rig,tracks,&BTreeSet::new(),b,c,|actual,actual_bin,numeric,cancel|{
        let clip=actual.animations().last().ok_or("E_INTEGRITY: reopened authored E03 clip")?;
        if clip.channels().count()!=expected.len(){return Err("E_INTEGRITY: authored output omitted an exact joint channel".into());}
        let mut seen=BTreeSet::new();
        for channel in clip.channels(){
            use gltf::animation::{Property,Interpolation,util::ReadOutputs};
            let node=channel.target().node().index();
            let (times,digest)=expected.get(&node).ok_or("E_INTEGRITY: unexpected authored joint channel")?;
            if !seen.insert(node)||channel.target().property()!=Property::Rotation||channel.sampler().interpolation()!=Interpolation::Step{
                return Err("E_INTEGRITY: reopened authored channel semantics changed".into());
            }
            let reader=channel.reader(|buffer|if buffer.index()==0{Some(actual_bin)}else{None});
            let mut hash=Sha256::new();let mut n=0usize;
            for time in reader.read_inputs().ok_or("E_INTEGRITY: reopened authored timestamps")?{numeric.charge(4,cancel)?;hash.update(time.to_le_bytes());n+=1;}
            let mut values=0usize;
            if let Some(ReadOutputs::Rotations(rotations))=reader.read_outputs(){
                for row in rotations.into_f32(){numeric.charge(16,cancel)?;for value in row{hash.update(value.to_le_bytes());}values+=1;}
            }else{return Err("E_INTEGRITY: reopened authored quaternion output".into());}
            if n!=*times||values!=*times||format!("{:x}",hash.finalize())!=*digest{return Err("E_INTEGRITY: reopened actual authored key samples differ".into());}
        }
        Ok(())
    },"Asterion E03 authored local keyframes")?;
    Ok((bytes,json!({"rig":rig.description(),"motion":{"schema":AUTHORED_E03_KEYS,
        "sourceSha256":source,"rigDigest":plan["rigDigest"],"actualCheckedSkinSamples":frames,
        "authoredTrackCount":count,"authoredKeyCount":key_count,"explicitKeyframes":true,
        "sourceBoundAuthoredLocalRotations":true,"untargetedJointsRetained":true,
        "originalGeometryMaterialAndBindPreserved":true,"interpolation":"shortest-quaternion-spherical",
        "continuousSweptContactEstablished":false,"independentMotionQualityVerified":false}})))
}
const SIGNED_K06_MOTION:&str="asterion.e04-signed-k06-local-motion/1";
const RELATIVE_REST_TRAVEL:&str="asterion.measured-nonroot-rest-travel/1";

/// Optional receiver variant for a measured nonroot repeated local law.
/// The metric route is always retained; match physical rest-link axes
/// before scaling and compare the portable delivered coordinates rather
/// than accepting a symbolic scale factor as motion evidence.
fn relative_rest_variant(row:&Value,source_rest:Vec3,receiver_rest:Vec3,chart:Quat,metric:&[Vec3],
    samples:&[Value],closed:bool,b:&mut Numeric,c:&AtomicBool)->Result<Option<(Vec<Vec3>,Value)>>{
    let proof=&row["relativeRestTravel"];
    let tolerance=32.*f64::from(f32::EPSILON);
    if row["operation"]!="motion.sample-rig-cycle"||row["domain"]["parent"].as_str().is_none_or(str::is_empty)||
        proof["schema"]!=RELATIVE_REST_TRAVEL||proof["exactSeam"]!=true||proof["crossBodyApplicabilityEstablished"]!=false||
        proof["heldoutSamples"].as_u64().is_none_or(|n|n==0)||proof["tolerance"].as_f64()!=Some(tolerance)||
        ["maximumFitError","maximumDisjointPhaseError"].iter().any(|key|proof[*key].as_f64().is_none_or(|v|!v.is_finite()||v<0.||v>tolerance)){
        return Ok(None);
    }
    let length=norm(source_rest);let target_length=norm(receiver_rest);
    let source_length=proof["sourceRestLength"].as_f64().unwrap_or(f64::NAN);
    if !length.is_finite()||!target_length.is_finite()||length<=0.||target_length<=0.||
        !source_length.is_finite()||(source_length-length).abs()>tolerance*length{return Ok(None);}
    let source_direction=scale(source_rest,1./length);let target_direction=scale(receiver_rest,1./target_length);
    let Ok(declared)=serde_json::from_value::<Vec3>(proof["sourceRestDirection"].clone())else{return Ok(None)};
    let inverse=[-chart[0],-chart[1],-chart[2],chart[3]];
    let rotate=|v:Vec3|{let z=qmul(qmul(chart,[v[0],v[1],v[2],0.]),inverse);[z[0],z[1],z[2]]};
    if declared.iter().any(|v|!v.is_finite())||norm(sub(declared,source_direction))>tolerance||
        norm(sub(rotate(source_direction),target_direction))>tolerance{return Ok(None);}
    let ratio=target_length/length;
    if !ratio.is_finite()||ratio<=0.||(ratio-1.).abs()<=tolerance{return Ok(None);}
    if samples.len()!=metric.len()||samples.is_empty(){return Ok(None);}
    b.reserve((samples.len()as u64).checked_mul(24).ok_or("E_LIMIT: relative receiver samples")?)?;
    let mut variant=Vec::new();variant.try_reserve_exact(samples.len()).map_err(|_|"E_RESOURCE_EXHAUSTED: relative receiver allocation")?;
    let mut strict=0usize;let mut before=0f64;let mut after=0f64;
    for (sample,old) in samples.iter().zip(metric){
        b.charge(160,c)?;
        let source:Vec3=serde_json::from_value(sample.clone())?;
        let delta=rotate(source);let desired=scale(delta,1./length);
        let new=add(receiver_rest,scale(delta,ratio));
        // Both branches use the same binary32 glTF accessor and actual
        // recipient rest. Compare observed normalized displacement there.
        let portable=|p:Vec3|p.map(|x|x as f32 as f64);
        let a=portable(*old);let z=portable(new);
        let e=|v:Vec3|norm(sub(scale(sub(v,receiver_rest),1./target_length),desired));
        let x=e(a);let y=e(z);
        if !x.is_finite()||!y.is_finite()||y>x||y>tolerance*(1.+norm(desired)){return Ok(None);}
        if y<x{strict+=1;}
        before=before.max(x);after=after.max(y);variant.push(z);
    }
    // Do not turn an approximate seam into exact closure or introduce
    // proportional root locomotion.
    if strict==0||closed&&variant[0]!=variant[variant.len()-1]{return Ok(None);}
    Ok(Some((variant,json!({"schema":"asterion.e04-measured-relative-rest-candidate/1","sourceRestLength":length,
        "receiverRestLength":target_length,"scale":ratio,"strictlyImprovedSamples":strict,"sampleCount":samples.len(),
        "maximumMetricNormalizedError":before,"maximumProportionalNormalizedError":after,
        "sourceHeldoutReadback":proof,"sourceChartMatched":true,"actualPortableDisplacementCompared":true}))))
}

/// Compare complete recipient geometry for the whole proportional clip
/// rather than accepting isolated joints independently. If any actual
/// sample lacks coverage or introduces collapse/contact changes, retain
/// the original metric clip.
fn relative_clip_nonworse(rig:&Rig,doc:&gltf::Document,bin:&[u8],keys:&BTreeMap<usize,Vec<Quat>>,
    metric:&BTreeMap<usize,Vec<Vec3>>,relative:&BTreeMap<usize,(Vec<Vec3>,Value)>,frames:usize,
    skin:&skin_quality::SkinQuality,b:&mut Numeric,c:&AtomicBool)->Result<bool>{
    let subjects=subject_roots::Roots::read(rig,doc,b,c)?;
    // If multiple root domains exist but the actual skin cannot assign
    // them independently, treating them as one domain would erase the
    // contact difference we are required to compare.
    if subjects.is_none()&&rig.joint_parents.iter().filter(|v|v.is_none()).count()>1{return Ok(false);}
    let Some(stage)=contact_stage::Stage::read_complete(rig,doc,bin,subjects.as_ref(),b,c)?else{return Ok(false)};
    b.reserve((rig.locals.len()as u64).checked_mul(1536).ok_or("E_LIMIT: proportional receiver copies")?)?;
    let rest=vec![QID;rig.joints.len()];let mut a=rig.clone();let mut z=rig.clone();
    for frame in 0..frames{
        b.charge((keys.len()+metric.len())as u64*96,c)?;
        let mut pose=rest.clone();
        for (&slot,samples) in keys{
            let target=samples[frame];
            let r=rig.animated[rig.joints[slot]].unwrap().rotation;
            pose[slot]=qnormalize(qmul(target,[-r[0],-r[1],-r[2],r[3]]))?;
        }
        for (&slot,samples) in metric{
            let node=rig.joints[slot];let l=rig.animated[node].unwrap();
            let original=samples[frame].map(|v|v as f32 as f64);
            let changed=relative.get(&slot).map_or(original,|(v,_)|v[frame]);
            a.animated[node]=Some(Local{translation:original,..l});
            z.animated[node]=Some(Local{translation:changed,..l});
        }
        if !skin.nonworse(rig,&rest,&z,&pose,b,c)?||!skin.nonworse(&a,&pose,&z,&pose,b,c)?||
            !stage.same_incidence(&a,&pose,&z,&pose,b,c)?{return Ok(false);}
    }
    Ok(true)
}

/// The Android owner reader reopened and sampled each exact K06 revision.
/// Native verifies the genuine receiver hierarchy/rest frame and absolute
/// local samples, not E04 learned weights. Preserve actual sample cadence
/// including held poses and the original skinned geometry/material/binds.
/// Compare actual mixed portable LINEAR samples with the original signed
/// finite accessor law, not a synthesized trajectory. Parent-local chart
/// transport is the same exact operation used for presentation samples.
fn corroborate_signed_interpolation(candidates:&[Value],bindings:&[Value],tracks:&[Track],linear:&BTreeSet<(usize,&'static str)>,
    frames:usize,fps:usize,b:&mut Numeric,c:&AtomicBool)->Result<Option<Value>>{
    use crate::native_program::rig_cycle_law::FiniteTrack;
    let mut reports=Vec::new();
    for &(node,path) in linear{
        let Some(row)=candidates.iter().find(|r|r["node"]==node as u64&&r["kind"]==path)else{return Ok(None)};
        let Some(binding)=bindings.iter().find(|r|r["node"]==node as u64&&r["path"]==path)else{return Ok(None)};
        let Some(track)=tracks.iter().find(|r|r.node==node&&r.path==path)else{return Ok(None)};
        let exact=&row["finiteSourceTrack"];let count=row["finiteSourceFrames"].as_u64().ok_or("E_CLOCK: retained finite source extent")?;
        let source_fps=row["finiteSourceFps"].as_u64().ok_or("E_CLOCK: retained finite source fps")?;
        if row["operation"]!="motion.sample-rig-finite"||exact["kind"]!=path||exact["system"]!=row["system"]||
            exact["domain"]!=row["domain"]||exact["interpolation"]!="LINEAR"||source_fps!=fps as u64||count<frames as u64{
            return Ok(None)
        }
        let source=FiniteTrack::parse(exact,count,source_fps,b,c)?;
        let chart:[f64;4]=serde_json::from_value(binding["sourceToReceiverRestChart"].clone())?;
        let chart=qnormalize(chart)?;
        let inverse=[-chart[0],-chart[1],-chart[2],chart[3]];
        let dest=if path=="translation"{Some(serde_json::from_value::<[f64;3]>(binding["receiverRestTranslation"].clone())?)}else{None};
        let mut maximum=0f64;let mut checked=0u64;
        for frame in 0..frames{
            // Probe every sampled interval, including presentation ticks.
            // These are observed points, not a continuous mathematical
            // source-equivalence or swept-contact assertion.
            for phase in if frame+1==frames{&[0.][..]}else{&[0.,0.25,0.5,0.75][..]}{
                b.charge(256,c)?;
                let ordinal=frame as f64+*phase;let original=source.at_frame(ordinal,source_fps)?;
                let actual=interpolated_rig::sample(track,"LINEAR",ordinal/fps as f64)?;
                let error=if let Some(rest)=dest{
                    let v:[f64;3]=original.try_into().map_err(|_|"E_SHAPE: actual source displacement")?;
                    let rotated=qmul(qmul(chart,[v[0],v[1],v[2],0.]),inverse);
                    let target=add(rest,[rotated[0],rotated[1],rotated[2]]);
                    let scale=norm(rest).max(norm(v)).max(norm(target)).max(f64::from(f32::MIN_POSITIVE));
                    target.iter().zip(actual).map(|(a,z)|(a-f64::from(z)).abs()/scale).fold(0.,f64::max)
                }else{
                    let q:[f64;4]=original.try_into().map_err(|_|"E_SHAPE: actual source local quaternion")?;
                    let target=qnormalize(qmul(chart,q))?;
                    let actual=qnormalize(std::array::from_fn(|i|f64::from(actual[i])))?;
                    let sign=if target.iter().zip(actual).map(|(a,z)|a*z).sum::<f64>()<0.{-1.}else{1.};
                    target.iter().zip(actual).map(|(a,z)|(a-sign*z).abs()).fold(0.,f64::max)
                };
                if !error.is_finite()||error>64.*f64::from(f32::EPSILON){return Ok(None)}
                maximum=maximum.max(error);checked+=1;
            }
        }
        reports.push(json!({"node":node,"path":path,"system":row["system"],"sourceSamplesCompared":checked,
            "sourceNativeFps":source_fps,"maximumNormalizedReceiverError":maximum,"sourceInterpolation":"LINEAR"}));
    }
    Ok((reports.len()==linear.len()&&!reports.is_empty()).then(||json!({"sourceTracks":reports,
        "independentlySampledOriginalAccessorLaw":true,"sameExactPresentationClock":true,
        "continuousSourceEquivalenceEstablished":false,"independentMotionQualityEstablished":false})))
}
fn produce_signed_k06(raw:&[u8],plan:&Value,frames:usize,fps:usize,closed:bool,b:&mut Numeric,c:&AtomicBool)->Result<(Vec<u8>,Value)>{
    if frames<2||fps==0||plan["schema"]!=SIGNED_K06_MOTION||plan["frames"]!=frames as u64||plan["fps"]!=fps as u64||plan["loop"]!=closed{
        return Err("E_CLOCK: exact signed K06 receiver clock".into());
    }
    let source_sha=format!("{:x}",Sha256::digest(raw));
    if plan["sourceSha256"]!=source_sha{return Err("E_BINDING: signed K06 target model changed".into());}
    let pins=rows(&plan["pins"])?;
    if pins.is_empty()||pins.iter().any(|p|p["profile"]!="K06"||p["namespace"].as_str().is_none_or(str::is_empty)||
        ["sha256","revision","manifestChunk"].iter().any(|key|p[*key].as_str().is_none_or(|v|v.len()!=64||!v.bytes().all(|x|x.is_ascii_hexdigit())))){
        return Err("E_BINDING: signed K06 source roster".into());
    }
    let glb=gltf::binary::Glb::from_slice(raw)?;let bin=glb.bin.as_deref().ok_or("E_TYPE: actual original embedded GLB")?;
    let (doc,j,_)=crate::scene_asset::reopen_editable_glb_document(raw,&glb.json,bin,None,b,c)?;
    let rig=Rig::read(&doc,&j,bin,b,c)?;let contexts=direct_joint_contexts(&rig,&doc);
    if plan["rigDigest"]!=crate::operative::digest("e04-actual-direct-rig-contexts/1",&contexts)?{
        return Err("E_BINDING: signed K06 target rig changed".into());
    }
    let quaternion=|value:&Value|->Result<[f64;4]>{
        let q:[f64;4]=serde_json::from_value(value.clone())?;
        let norm=q.iter().map(|x|x*x).sum::<f64>();
        if !norm.is_finite()||(norm-1.).abs()>1e-5{return Err("E_EVIDENCE: signed K06 actual unit quaternion".into());}
        qnormalize(q)
    };
    let candidates=rows(&plan["tracks"])?;
    if candidates.is_empty(){return Err("E_EVIDENCE: signed K06 actual rotation roster".into());}
    b.reserve((candidates.len()as u64).checked_mul(frames as u64).and_then(|n|n.checked_mul(96)).ok_or("E_LIMIT: signed K06 frame workset")?)?;
    let mut keys=BTreeMap::<usize,Vec<[f64;4]>>::new();let mut travel=BTreeMap::<usize,Vec<[f64;3]>>::new();let mut bindings=Vec::new();
    // Only candidates backed by a reopened measured periodic K06 are
    // eligible. Never replace an authored or legacy metric law.
    let mut relative=BTreeMap::<usize,(Vec<Vec3>,Value)>::new();
    let optional_memory=b.max_bytes.saturating_sub(b.live_bytes)/8;let mut retained_relative=0u64;
    let optional_work=b.max_work.saturating_sub(b.work)/8;let mut relative_work=0u64;
    for row in candidates{
        b.charge(64,c)?;
        let node=index(&row["node"])?;let context=rows(&contexts)?.iter().find(|r|r["node"]==node as u64&&r["joint"]==row["joint"]).ok_or("E_BINDING: exact signed K06 receiver node")?;
        let slot=rig.joint_index.get(node).copied().flatten().ok_or("E_BINDING: actual signed K06 skin joint")?;
        let named_parent=rig.joint_parents[slot].map(|parent|rig.joints[parent]);
        // An identity-only organizational node is transparent. A genuine
        // intervening affine change has no signed source chart and cannot
        // be treated as the same parent-local receiver.
        let mut actual_parent=rig.parents[node];
        while actual_parent!=named_parent{
            let parent=actual_parent.ok_or("E_BINDING: signed parent-local ancestor absent")?;
            if rig.joint_index[parent].is_some()||bounded_error(rig.locals[parent],identity())>1e-8{
                return Err("E_BINDING: signed parent-local motion has an unmapped intervening transform".into());
            }
            actual_parent=rig.parents[parent];
        }
        let domain=&row["domain"];let receiver=&context["joint"];
        let source_rest=quaternion(&domain["restQuaternion"])?;let rest=quaternion(&receiver["restRotation"])?;
        let dot=|a:[f64;4],z:[f64;4]|a.iter().zip(z).map(|(x,y)|x*y).sum::<f64>();
        let translation=row["kind"]=="translation";
        let expected=if translation{("parent-local-xyz","m","translation-displacement")}else{("body","unit-quaternion-xyzw","joint-local-quaternion")};
        if row["frame"]!=expected.0||row["units"]!=expected.1||domain["quantity"]!=expected.2||
            domain["joint"]!=receiver["joint"]||domain.get("parent").is_none()||domain["parent"]!=receiver["parent"]||
            !pins.contains(&row["source"])||row["system"].as_str().is_none_or(str::is_empty){
            return Err("E_BINDING: independent K06 source local axes or named receiver topology differ".into());
        }
        // The source and receiver are explicitly named parent-local charts.
        // Transfer displacement relative to the authored zero, not the
        // source absolute orientation in an unrelated rest pose.
        let inverse=|q:[f64;4]|[-q[0],-q[1],-q[2],q[3]];
        let chart=qnormalize(qmul(rest,inverse(source_rest)))?;
        let samples=rows(&row["samples"])?;if samples.len()!=frames{return Err("E_CLOCK: every actual K06 sample is required".into());}
        if translation{
            // Local GLB translation is relative to the immediate parent,
            // not an arbitrary nearest ancestor with unobserved transforms.
            let source_translation:[f64;3]=serde_json::from_value(domain["restTranslation"].clone())?;
            if source_translation.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: signed K06 metric source rest translation".into());}
            let receiver_translation=rig.animated[node].unwrap().translation;
            let rotate=|q:[f64;4],v:[f64;3]|{
                let z=qmul(qmul(q,[v[0],v[1],v[2],0.]),inverse(q));[z[0],z[1],z[2]]
            };
            let mut actual=Vec::<[f64;3]>::with_capacity(frames);
            for sample in samples{
                b.charge(48,c)?;
                let source:[f64;3]=serde_json::from_value(sample.clone())?;
                if source.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: signed K06 authored local displacement".into());}
                let delta=rotate(chart,source);let back=rotate(inverse(chart),delta);
                if norm(sub(back,source))>1e-8*norm(source).max(1.)||(norm(delta)-norm(source)).abs()>1e-8*norm(source).max(1.){
                    return Err("E_NUMERIC: signed K06 metre displacement transport".into());
                }
                let target=add(receiver_translation,delta);
                if target.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: signed K06 receiver metric position".into());}
                actual.push(target);
            }
            if closed&&norm(sub(actual[0],actual[frames-1]))>1e-8*norm(actual[0]).max(1.){
                return Err("E_EVIDENCE: signed K06 authored local translation does not close".into());
            }
            if named_parent.is_some()&&row.get("relativeRestTravel").is_some()&&relative_work<optional_work{
                // Optional computation must not consume the mandatory
                // output's full work or memory grant, including across
                // many independently eligible joints.
                let remaining=b.max_work.saturating_sub(b.work);let limit=b.max_work;let start=b.work;
                b.max_work=b.work.saturating_add(remaining.min(optional_work-relative_work));
                let result=b.with_live_scope(|b|relative_rest_variant(row,source_translation,receiver_translation,chart,&actual,samples,closed,b,c));
                relative_work=relative_work.saturating_add(b.work-start);b.max_work=limit;
                match result{
                    Ok(Some(candidate))=>{
                        let bytes=(candidate.0.len()as u64).checked_mul(24).and_then(|n|n.checked_add(2048)).ok_or("E_LIMIT: proportional receiver retention")?;
                        if retained_relative.checked_add(bytes).is_some_and(|n|n<=optional_memory)&&bytes<=b.max_bytes.saturating_sub(b.live_bytes)/8{
                            b.reserve(bytes)?;retained_relative+=bytes;relative.insert(slot,candidate);
                        }
                    },
                    Ok(None)=>{},
                    Err(e)if ["E_BUDGET","E_RESOURCE","E_LIMIT"].iter().any(|code|e.to_string().contains(code))=>{},
                    Err(e)=>return Err(e),
                }
            }
            if travel.insert(slot,actual).is_some(){return Err("E_BINDING: overlapping signed K06 translation authority".into());}
            bindings.push(json!({"node":node,"path":"translation","source":row["source"],"system":row["system"],"operation":row["operation"],"joint":receiver["joint"],"parent":receiver["parent"],
                "sourceRestRotation":source_rest,"receiverRestRotation":rest,"sourceRestTranslation":source_translation,"receiverRestTranslation":receiver_translation,
                "sourceToReceiverRestChart":chart,"metricUnits":"m","restRelativeInverseTransportVerified":true,"sampleCount":frames}));
            continue;
        }
        let mut actual=Vec::<[f64;4]>::with_capacity(frames);
        for sample in samples{
            b.charge(32,c)?;
            let source=quaternion(sample)?;
            let q=qnormalize(qmul(chart,source))?;
            let back=qnormalize(qmul(inverse(chart),q))?;
            if dot(back,source).abs()<1.-1e-10||(dot(rest,q).abs()-dot(source_rest,source).abs()).abs()>1e-10{
                return Err("E_NUMERIC: signed K06 rest-relative rotation did not preserve source displacement".into());
            }
            // Align signs continuously on the actual receiver clock.
            let q=if actual.last().is_some_and(|prior|dot(*prior,q)<0.){q.map(|v|-v)}else{q};
            actual.push(q);
        }
        if closed&&dot(actual[0],actual[frames-1]).abs()<1.-1e-10{return Err("E_EVIDENCE: signed finite source does not close".into());}
        if keys.insert(slot,actual).is_some(){return Err("E_BINDING: overlapping signed K06 rotation authority".into());}
        bindings.push(json!({"node":node,"path":"rotation","source":row["source"],"system":row["system"],"joint":receiver["joint"],"parent":receiver["parent"],"sourceRestRotation":source_rest,"receiverRestRotation":rest,"sourceToReceiverRestChart":chart,
            "restRelativeInverseTransportVerified":true,"sampleCount":frames}));
    }
    if pins.iter().any(|pin|!bindings.iter().any(|row|row["source"]==*pin)){return Err("E_BINDING: unused signed K06 source".into());}
    let bank=skin_quality::SkinQuality::read_with_static_morphs(&rig,&doc,bin,&BTreeSet::new(),b,c)?;
    let mut relative_report=None;
    if let Some(skin)=bank.as_ref().filter(|_|!relative.is_empty()){
        let limit=b.max_work;b.max_work=b.work.saturating_add(limit.saturating_sub(b.work)/3);
        let verified=b.with_live_scope(|b|relative_clip_nonworse(&rig,&doc,bin,&keys,&travel,&relative,frames,skin,b,c));
        b.max_work=limit;
        match verified{
            Ok(true)=>{
                let mut chosen=Vec::new();
                for (slot,(values,mut report)) in std::mem::take(&mut relative){
                    let node=rig.joints[slot];
                    report["node"]=json!(node);
                    if let Some(binding)=bindings.iter_mut().find(|r|r["node"]==node as u64&&r["path"]=="translation"){
                        binding["deliveredLocalTravel"]=json!("measured-proportional-rest-link");
                        binding["metricBaselineRetainedBySource"]=json!(true);
                    }
                    // The earlier metric allocation is replaced, not kept
                    // in memory. Retain the comparison record's allowance.
                    if let Some(metric)=travel.insert(slot,values){b.release((metric.len()as u64)*24);}
                    chosen.push(report);
                }
                relative_report=Some(json!({"schema":"asterion.e04-proportional-rest-travel/1","selected":chosen,
                    "completePresentationSamples":frames,"actualSkinnedCollapseNonregression":true,
                    "sameCrossDomainTransverseContactIncidence":true,"continuousSweptOrSelfContactEstablished":false,
                    "independentlyAccepted":false}));
            },
            Ok(false)=>{},
            Err(e)if ["E_BUDGET","E_RESOURCE","E_LIMIT","E_GEOMETRY","E_EVIDENCE","E_NUMERIC"].iter().any(|code|e.to_string().contains(code))=>{},
            Err(e)=>return Err(e),
        }
    }
    if !relative.is_empty(){drop(relative);b.release(retained_relative);}
    let rest_pose=vec![QID;rig.joints.len()];let mut tracks=keys.keys().map(|slot|Track{node:rig.joints[*slot],path:"rotation",times:Vec::new(),values:Vec::new(),width:4}).collect::<Vec<_>>();
    let mut translations=travel.keys().map(|slot|Track{node:rig.joints[*slot],path:"translation",times:Vec::new(),values:Vec::new(),width:3}).collect::<Vec<_>>();
    b.reserve((rig.locals.len()as u64).checked_mul(1536).ok_or("E_LIMIT: signed K06 receiver workset")?)?;
    let mut posed=rig.clone();let mut checked=0usize;
    for frame in 0..frames{
        b.charge((keys.len()+travel.len())as u64*96,c)?;
        let mut pose=rest_pose.clone();
        for ((&slot,samples),track) in keys.iter().zip(tracks.iter_mut()){
            let target=samples[frame];let r=rig.animated[rig.joints[slot]].unwrap().rotation;
            pose[slot]=qnormalize(qmul(target,[-r[0],-r[1],-r[2],r[3]]))?;
            // No dropped repeated sample: an actual held pose must remain
            // held until its next measured output clock.
            track.push(frame,fps,&target.map(|v|v as f32),true)?;
        }
        for ((&slot,samples),track) in travel.iter().zip(translations.iter_mut()){
            let node=rig.joints[slot];let local=rig.animated[node].unwrap();let target=samples[frame].map(|v|v as f32);
            posed.animated[node]=Some(Local{translation:target.map(f64::from),..local});
            track.push(frame,fps,&target,true)?;
        }
        if let Some(bank)=bank.as_ref(){
            if !bank.nonworse(&rig,&rest_pose,&posed,&pose,b,c)?{return Err("E_EVIDENCE: signed K06 poses introduce actual skinned-face collapse".into());}
            checked+=1;
        }
    }
    tracks.extend(translations);
    // Host reopens the exact signed finite law. Only matching-clock
    // retained LINEAR tracks may propose continuous interpolation; STEP
    // source tracks stay byte-exact sampled holds in the mixed candidate.
    let mut linear=BTreeSet::new();
    for row in candidates{
        if row.get("finiteSourceTrack").is_some(){
            let node=index(&row["node"])?;
            let path=if row["kind"]=="rotation"{"rotation"}else{"translation"};
            if closed||row["operation"]!="motion.sample-rig-finite"||row["finiteSourceTrack"]["interpolation"]!="LINEAR"||
                row["finiteSourceFps"]!=fps as u64||row["finiteSourceFrames"].as_u64().is_none_or(|n|n<frames as u64)||!linear.insert((node,path)){
                return Err("E_BINDING: exact retained finite LINEAR source roster".into());
            }
        }
    }
    let qualified=if linear.is_empty(){None}else{
        let limit=b.max_work;b.max_work=b.work.saturating_add(limit.saturating_sub(b.work)/2);
        let result=b.with_live_scope(|b|->Result<Option<(Vec<u8>,Value)>>{
            let Some(candidate)=interpolated_rig::attempt_selected(&rig,&doc,bin,&tracks,&linear,frames,fps,None,None,b,c)?else{return Ok(None)};
            let Some(comparison)=corroborate_signed_interpolation(candidates,&bindings,&candidate.tracks,&linear,frames,fps,b,c)?else{return Ok(None)};
            b.reserve(candidate.bytes)?;let expected=candidate.tracks.clone();
            let output=append_tracks_checked(raw,&doc,&j,bin,&rig,candidate.tracks,&linear,b,c,
                |doc,bin,b,c|interpolated_rig::readback_selected(doc,bin,&expected,&linear,rig.locals.len(),b,c))?;
            let mut proof=candidate.report;proof["actualEmittedCurveReadback"]=json!(true);
            proof["sourceAccessorComparison"]=comparison;
            proof["linearTracks"]=json!(linear.len());proof["exactStepTracksRetained"]=json!(tracks.len()-linear.len());
            Ok(Some((output,proof)))
        });
        b.max_work=limit;
        match result{
            Ok(Some((output,proof))) if output.len()as u64<=b.max_bytes.saturating_sub(b.live_bytes)=>{b.reserve(output.len()as u64)?;Some((output,proof))},
            Ok(_)=>None,
            Err(e)if ["E_RESOURCE","E_LIMIT","E_BUDGET","E_GEOMETRY: degenerate"].iter().any(|code|e.to_string().contains(code))=>None,
            Err(e)=>return Err(e)
        }
    };
    let(output,interpolation)=if let Some((output,proof))=qualified{(output,Some(proof))}else{(append_tracks(raw,&doc,&j,bin,&rig,tracks,b,c)?,None)};
    let mut witness=json!({"rig":rig.description(),"motion":{"schema":SIGNED_K06_MOTION,"sourcePins":pins,
        "hostReopenedSourceSamples":true,"actualReceiverBindingVerified":true,"bindings":bindings,"actualCheckedSkinSamples":checked,
        "exactDeliveredFrames":frames,"fps":fps,"rotationTracks":keys.len(),"translationTracks":travel.len(),"rasterIkUsed":false,"untargetedJointsRetained":true,
        "originalGeometryMaterialAndBindPreserved":true,"independentMotionQualityVerified":false}});
    if let Some(report)=relative_report{witness["motion"]["actualRelativeRestTravel"]=report;}
    if let Some(proof)=interpolation{witness["motion"]["qualifiedPortableInterpolation"]=proof;}
    Ok((output,witness))
}


/// Independently validate the signed local and raster/responsive K06
/// receivers before reconciliation. A single file's signed receiver is
/// selected once by the host; separate selected laws retain their pins.
fn produce_knowledge_composite(raw:&[u8],rules:&Value,signed:Option<&Value>,frames:usize,fps:usize,closed:bool,
    responsive:Option<responsive_bank::Bank>,b:&mut Numeric,c:&AtomicBool)->Result<(Vec<u8>,Value)>{
    let Some(plan)=signed else{return produce_with_response(raw,rules,frames,fps,closed,false,None,responsive,b,c);};
    if responsive.is_none()&&rows(rules)?.is_empty(){return produce_signed_k06(raw,plan,frames,fps,closed,b,c);}
    let (a,mut witness)=b.with_live_scope(|b|produce_signed_k06(raw,plan,frames,fps,closed,b,c))?;
    b.reserve(a.len()as u64)?;
    let (z,other)=b.with_live_scope(|b|produce_with_response(raw,rules,frames,fps,closed,false,None,responsive,b,c))?;
    b.reserve(z.len()as u64)?;
    let (output,mut proof)=motion_composition::compose(raw,&a,&z,frames,fps,closed,b,c)?;
    proof["schema"]=json!("asterion.e04-k06-receiver-composition/1");
    proof["signedDerivativeSha256"]=json!(format!("{:x}",Sha256::digest(&a)));
    proof["rasterDerivativeSha256"]=json!(format!("{:x}",Sha256::digest(&z)));
    proof["signedMotion"]=witness["motion"].clone();
    proof["rasterMotion"]=other["motion"].clone();
    // Independently qualified evidence is retained as source proof, not
    // asserted as final continuous or physical motion quality.
    witness["motion"]["knowledgeComposition"]=proof;
    if let Some(known)=other["motion"].get("responsiveK06"){
        witness["motion"]["responsiveK06"]=known.clone();
    }
    witness["motion"].as_object_mut().unwrap().remove("qualifiedPortableInterpolation");
    Ok((output,witness))
}
fn produce(raw:&[u8],rules:&Value,frames:usize,fps:usize,closed:bool,mirror:bool,b:&mut Numeric,c:&AtomicBool)->Result<(Vec<u8>,Value)>{
    produce_with_visibility(raw,rules,frames,fps,closed,mirror,None,b,c)
}
fn produce_with_visibility(raw:&[u8],rules:&Value,frames:usize,fps:usize,closed:bool,mirror:bool,visibility_file:Option<std::fs::File>,b:&mut Numeric,c:&AtomicBool)->Result<(Vec<u8>,Value)>{
    produce_with_response(raw,rules,frames,fps,closed,mirror,visibility_file,None,b,c)
}
fn produce_with_response(raw:&[u8],rules:&Value,frames:usize,fps:usize,closed:bool,mirror:bool,visibility_file:Option<std::fs::File>,responsive:Option<responsive_bank::Bank>,b:&mut Numeric,c:&AtomicBool)->Result<(Vec<u8>,Value)>{
    let glb=gltf::binary::Glb::from_slice(raw)?;let bin=glb.bin.as_deref().ok_or("E_TYPE: actual original embedded GLB")?;
    let (doc,json,_)=crate::scene_asset::reopen_editable_glb_document(raw,&glb.json,bin,None,b,c)?;
    let rig=Rig::read(&doc,&json,bin,b,c)?;let description=rig.description();
    let registered=rows(rules)?.iter().filter_map(|row|row["model"].get("registeredOpening")).collect::<Vec<_>>();
    if !registered.is_empty()&&(registered.len()!=1||rows(rules)?.len()!=1){return Err("E_SCOPE: one exact original registered motion guide".into());}
    let camera=registered.first().map(|row|registered::Projection::read(row,raw,&rig,&doc,bin,b,c)).transpose()?;
    let visible=rows(rules)?.iter().filter_map(|row|row["model"].get("visibilityBank").map(|v|(v,&row["model"]))).collect::<Vec<_>>();
    let visibility=match (visible.as_slice(),visibility_file){
        ([],None)=>None,
        ([(meta,model)],Some(file)) if rows(rules)?.len()==1=>{
            let reader=visibility::Visibility::open(file,meta,b,c)?;
            let canvas=rows(&model["observedRasterAnchors"]["canvas"])?;
            if canvas.len()!=2{return Err("E_SHAPE: actual observed raster visibility canvas".into());}
            let extent=[index(&canvas[0])?,index(&canvas[1])?];
            reader.check_clock(rows(&model["tracks"])?.len().checked_add(1).ok_or("E_LIMIT: actual visibility clock")?,Some(extent))?;
            Some(reader)
        },
        _=>return Err("E_BINDING: exact source motion visibility bank descriptor".into()),
    };
    // The registered original opening and actual reciprocal source pixels
    // are the only route to a terminal surface target. No legacy unbound
    // regional field is allowed to invent a leaf orientation.
    let (terminal,morph)=if let (Some(camera),Some(_))=(camera.as_ref(),visibility.as_ref()){
        let limit=b.max_work;b.max_work=b.work.saturating_add(limit.saturating_sub(b.work)/8);
        let result=b.with_live_scope(|b|->Result<(Option<terminal_motion::Opening>,Option<morph_motion::Opening>)>{
            let m=&rows(rules)?[0]["model"];
            let Some(e)=m.get("observedRasterAnchors")else{return Ok((None,None));};
            let canvas:[usize;2]=serde_json::from_value(e["canvas"].clone())?;
            let track=rows(&m["tracks"])?.first().ok_or("E_SCOPE: actual source first raster interval")?;
            let field=rows(track)?.iter().map(|r|if r.is_null(){Ok(None)}else{Ok(Some(serde_json::from_value::<[f64;2]>(r.clone())?))}).collect::<Result<Vec<_>>>()?;
            let row=rows(&e["intervals"])?.first().ok_or("E_SCOPE: actual first anchor interval")?;
            let points=motion_field::MotionField::read(row,canvas,&field,b,c)?.source_points();
            if doc.nodes().any(|node|rig.order.contains(&node.index())&&node.mesh().is_some_and(|mesh|mesh.primitives().any(|p|p.morph_targets().len()>0))){
                Ok((None,morph_motion::Opening::read(&rig,&doc,bin,camera,&points,frames,b,c)?))
            }else{Ok((terminal_motion::Opening::read(&rig,&doc,bin,camera,&points,b,c)?,None))}
        });b.max_work=limit;
        match result{
            Ok((Some(v),None))=>{let bytes=(v.anchors.capacity()as u64).checked_mul(128).ok_or("E_LIMIT: actual terminal retained anchors")?;
                if bytes>b.max_bytes.saturating_sub(b.live_bytes){(None,None)}else{b.reserve(bytes)?;(Some(v),None)}},
            Ok((None,Some(v)))=>{let bytes=v.memory();if bytes>b.max_bytes.saturating_sub(b.live_bytes){(None,None)}else{b.reserve(bytes)?;(None,Some(v))}},
            Ok((None,None))=> (None,None),Ok((Some(_),Some(_)))=>return Err("E_INTERNAL: incompatible actual opening surface banks".into()),
            Err(e)if ["E_BUDGET","E_LIMIT","E_RESOURCE","E_GEOMETRY","E_EVIDENCE","E_NUMERIC"].iter().any(|code|e.to_string().contains(code))=>(None,None),
            Err(e)=>return Err(e),
        }
    }else{(None,None)};
    let skin=skin_quality::SkinQuality::read(&rig,&doc,bin,b,c)?;
    let subjects=subject_roots::Roots::read(&rig,&doc,b,c)?;
    // The static contact bank may retain the source's actual default
    // morphs, but never pretend those are the dynamically synthesized
    // morph geometry. The latter is checked by its combined pose bank.
    let contact=if morph.is_none(){contact_stage::Stage::read(&rig,&doc,bin,subjects.as_ref(),b,c)?}else{None};
    let permit_interpolation=responsive.is_none(); // the exact authored responsive route retains STEP
    let (tracks,_,mut witness)=motion_with_response(&rig,rules,frames,fps,closed,mirror,camera.as_ref(),visibility,responsive,skin.as_ref(),subjects.as_ref(),contact.as_ref(),terminal.as_ref(),morph.as_ref(),b,c)?;
    let converted=tracks.iter().filter(|t|t.path!="weights"&&t.node<rig.locals.len()&&!json["nodes"][t.node]["matrix"].is_null()).map(|t|t.node).collect::<BTreeSet<_>>();
    let interpolation=if permit_interpolation{
        let limit=b.max_work;b.max_work=b.work.saturating_add(limit.saturating_sub(b.work)/2);
        let result=b.with_live_scope(|b|->Result<Option<(Vec<u8>,Value)>>{
            let Some(candidate)=interpolated_rig::attempt(&rig,&doc,bin,&tracks,frames,fps,subjects.as_ref(),contact.as_ref(),b,c)?else{return Ok(None)};
            b.reserve(candidate.bytes)?;
            let expected=candidate.tracks.clone();
            let linear=expected.iter().map(|t|(if t.node==usize::MAX{rig.locals.len()}else{t.node},t.path)).collect::<BTreeSet<_>>();
            let output=append_tracks_checked(raw,&doc,&json,bin,&rig,candidate.tracks,&linear,b,c,
                |doc,bin,b,c|interpolated_rig::readback(doc,bin,&expected,rig.locals.len(),b,c))?;
            let mut proof=candidate.report;proof["actualEmittedCurveReadback"]=Value::Bool(true);
            // Where the source permits it, reuse the existing independent
            // directed world-shell verifier over the actual reopened GLB.
            // Unlike the probe admission above, this covers closed time
            // cells with the renderer's interval-bounded rounded evaluator.
            // An unsupported/overlapping shell must not erase the ordinary
            // sampled motion competence, or turn a probe into a theorem.
            if let Some(node)=doc.nodes().find(|n|rig.order.contains(&n.index())&&n.mesh().is_some()){
                let remaining=b.max_work.saturating_sub(b.work);
                let maximum=usize::try_from(remaining/128).unwrap_or(usize::MAX);
                if maximum>=2{
                    use crate::operative::contracts::Rational;
                    let verified=crate::scene_asset::original_world_guard::scoped_world_sweep(&output,rig.scene,doc.animations().len(),
                        Rational::new(0,1)?,Rational::new(i64::try_from(frames)?,u64::try_from(fps)?)?,
                        node.index(),maximum,b,c);
                    match verified{
                        Ok(receipt) if receipt["wholeActiveWorldBoundaryIntersectionFreeApartFromExplicitIncidence"]==true=>{
                            proof["independentContinuousWorldBoundary"]=receipt;
                            proof["continuousBoundaryClearanceEstablished"]=Value::Bool(true);
                        }
                        Ok(_)=>{},
                        Err(e) if ["E_SCOPE","E_RESOURCE","E_LIMIT","E_BUDGET","E_BINDING","E_GEOMETRY","E_CAPABILITY","E_NUMERIC","E_CLOCK"].iter().any(|code|e.to_string().contains(code))=>{},
                        Err(e)=>return Err(e)
                    }
                }
            }
            Ok(Some((output,proof)))
        });
        b.max_work=limit;
        match result{
            Ok(Some((output,proof))) if (output.len()as u64)<=b.max_bytes.saturating_sub(b.live_bytes)=>{b.reserve(output.len()as u64)?;Some((output,proof))},
            Ok(_)=>None,
            Err(e) if ["E_RESOURCE","E_LIMIT","E_BUDGET","E_GEOMETRY: degenerate"].iter().any(|code|e.to_string().contains(code))=>None,
            Err(e)=>return Err(e)
        }
    }else{None};
    let result=if let Some((result,proof))=interpolation{witness["qualifiedPortableInterpolation"]=proof;result}
        else{append_tracks(raw,&doc,&json,bin,&rig,tracks,b,c)?};
    if !converted.is_empty(){witness["editableOriginalMatrixJoints"]=json!({"schema":"asterion.e04-original-matrix-joint-trs/1","actualConvertedNodes":converted,
        "originalGeometryAndSkinBytesUnchanged":true,"sameRestWorldAndInverseBindClosureVerified":true,"nonTransformNodeMetadataPreserved":true,"arbitraryShearApproximated":false});}
    Ok((result,json!({"rig":description,"motion":witness})))
}

fn prepare_render(raw:&[u8],rest:bool,b:&mut Numeric,c:&AtomicBool)->Result<Arc<crate::scene_asset::NativeAsset>>{
    let glb=gltf::binary::Glb::from_slice(raw)?;let bin=glb.bin.as_deref().ok_or("E_TYPE: actual original embedded GLB")?;
    let (scene,slot,nodes,travel,last_time)=b.with_live_scope(|b|{
        let (doc,_,_)=crate::scene_asset::reopen_editable_glb_document(raw,&glb.json,bin,None,b,c)?;
        let scene=doc.default_scene().or_else(||doc.scenes().next()).ok_or("E_SCOPE: actual render scene")?.index();
        let slot=if rest{None}else{Some(doc.animations().len().checked_sub(1).ok_or("E_SCOPE: actual general rig has no retained animated clip")?)};
        let mut travel=[ZERO,ZERO];let mut last_time=0f64;
        if let Some(animation)=slot.and_then(|i|doc.animations().nth(i)){for channel in animation.channels(){
            let reader=channel.reader(|buffer|if buffer.index()==0{Some(bin)}else{None});
            if let Some(times)=reader.read_inputs(){for time in times{b.charge(4,c)?;let time=f64::from(time);if !time.is_finite()||time<0.{return Err("E_CLOCK: actual portable sample time".into());}last_time=last_time.max(time);}}
            if channel.target().node().name()!=Some("E04 observed root travel"){continue;}
            if let Some(gltf::animation::util::ReadOutputs::Translations(rows))=channel.reader(|buffer|if buffer.index()==0{Some(bin)}else{None}).read_outputs(){
                for row in rows{b.charge(12,c)?;for a in 0..3{travel[0][a]=travel[0][a].min(f64::from(row[a]));travel[1][a]=travel[1][a].max(f64::from(row[a]));}}
            }
        }}Ok((scene,slot,doc.nodes().len(),travel,last_time))
    })?;
    let available=b.max_bytes.saturating_sub(b.live_bytes) as usize;
    let budget=crate::scene_asset::RenderBudget{resource_bytes:raw.len(),decoded_bytes:available,vertices:available/64,triangles:available/16,texture_pixels:available/16,
        fragment_work:b.max_work.saturating_sub(b.work),nodes};
    let prepared=std::cell::Cell::new(0);let mut asset=crate::scene_asset::NativeAsset::load_observed(raw,&json!({"scene":scene}),json!({}),&budget,c,&prepared)?;
    b.charge(prepared.get(),c)?;
    asset.retain_general_rig_clock(json!({"nodes":nodes,"animation":slot,"travel":travel,"lastTime":last_time}))?;
    b.reserve(asset.resident_bytes()?)?;Ok(Arc::new(asset))
}
/// Render from the identical scene/clock on both paths. Only verified native
/// preparation is reused; no cached rendered frames or previous poses.
fn render(raw:&[u8],source_size:usize,q:&Value,stage_cameras:Option<&[[f64;7]]>,cached:Option<Arc<crate::scene_asset::NativeAsset>>,retained:&mut Option<Arc<crate::scene_asset::NativeAsset>>,b:&mut Numeric,c:&AtomicBool)->Result<Value>{
    let w=u32::try_from(index(&q["width"])?)?;let h=u32::try_from(index(&q["height"])?)?;
    let count=index(&q["count"])?;let first=index(&q["offset"])?;let fps=index(&q["fps"])?;
    let clip_first=if q.get("clipOffset").is_some(){index(&q["clipOffset"])?}else{first};
    if clip_first<first{return Err("E_CLOCK: clip window precedes shot-local clock".into());}
    if w==0||h==0||count==0||fps==0{return Err("E_CLOCK: actual generalized rig render extent".into());}
    let bytes=(w as usize).checked_mul(h as usize).and_then(|n|n.checked_mul(count)).and_then(|n|n.checked_mul(4)).ok_or("E_LIMIT: actual general rig render extent")?;
    b.reserve((bytes as u64).checked_mul(3).ok_or("E_LIMIT: actual render wire bytes")?)?;
    let hit=cached.is_some();
    let asset=if let Some(asset)=cached{asset}else{prepare_render(raw,q["rest"]==true,b,c)?};
    let clock=&asset.describe()["nativeGeneralRigClock"];
    let nodes=index(&clock["nodes"])?;
    let slot=if clock["animation"].is_null(){None}else{Some(index(&clock["animation"])?) };
    let travel: [Vec3;2]=serde_json::from_value(clock["travel"].clone())?;
    if q.get("clipOffset").is_some(){
        let last=clip_first.checked_add(count-1).ok_or("E_CLOCK: actual shared clip extent")?;
        if slot.is_none()||f64::from(portable_frame_clock(last,fps)?)>finite(&clock["lastTime"])?{return Err("E_CLOCK: shared clip sample exceeds actual portable animation".into());}
    }
    let available=b.max_bytes.saturating_sub(b.live_bytes) as usize;
    let budget=crate::scene_asset::RenderBudget{resource_bytes:source_size,decoded_bytes:available,vertices:available/64,triangles:available/16,texture_pixels:available/16,
        fragment_work:b.max_work.saturating_sub(b.work),nodes};
    // Fix one physical camera for the entire clip. Automatic framing on
    // each posed surface would counteract the observed root travel and
    // cause a new unrelated zoom/crop at every frame window.
    let bounds=rows(&asset.describe()["bounds"])?;
    if bounds.len()!=2{return Err("E_SHAPE: actual source rest bounds".into());}
    let point=|v:&Value|->Result<Vec3>{let r=rows(v)?;if r.len()!=3{return Err("E_SHAPE: actual camera bound".into());}Ok([finite(&r[0])?,finite(&r[1])?,finite(&r[2])?])};
    let rest_low=point(&bounds[0])?;let rest_high=point(&bounds[1])?;
    let rest_center=scale(add(rest_low,rest_high),0.5);let rest_span=norm(sub(rest_high,rest_low));
    let low=add(rest_low,travel[0]);let high=add(rest_high,travel[1]);let center=scale(add(low,high),0.5);let extent=sub(high,low);
    let span=norm(extent);if span<=0.||!span.is_finite(){return Err("E_NUMERIC: actual static general rig camera extent".into());}
    let aspect=f64::from(w)/f64::from(h);let height=1.25*span.max(extent[0]/aspect);let distance=span*3.;
    let camera=json!({"projection":"orthographic","height":height,"position":[center[0],center[1],center[2]+distance],"target":center,"up":[0,1,0],"near":span*0.01,"far":distance+span*3.});
    let stage_placements=if stage_cameras.is_some(){
        let rows=rows(&q["stagePlacements"])?;if rows.len()!=count{return Err("E_CLOCK: exact authored model placement at each window frame".into());}
        Some(rows.iter().map(|row|Ok(serde_json::from_value::<[f64;7]>(row.clone())?)).collect::<Result<Vec<_>>>()?)
    }else{None};
    let mut camera_hash=Sha256::new();let mut camera_frames=Vec::new();let fixed_camera_sha=format!("{:x}",Sha256::digest(serde_json::to_vec(&camera)?));
    let register=q["registerOpening"]==true;
    if register&&(!(q["rest"]==true)||count!=1||first!=0||clip_first!=0||stage_cameras.is_none()){return Err("E_SCOPE: registered original stage opening only".into());}
    let mut opening=None;
    let mut rgba=Vec::with_capacity(bytes);let mut frames=Vec::new();let mut visible=0u64;let mut beyond=0u64;
    for i in first..first.checked_add(count).ok_or("E_CLOCK: actual general render sample")?{
        let stage=stage_cameras.zip(stage_placements.as_ref()).map(|(samples,placements)|stage::StageCamera::new(samples[i-first],placements[i-first],rest_center,rest_span,span)).transpose()?;
        let active_camera=stage.map(|v|v.value()).transpose()?.unwrap_or_else(||camera.clone());
        if register{opening=Some(json!({"schema":"e04.actual-model-opening-camera/1","originalSha256":q["sourceSha256"],"camera":active_camera,
            "modelBounds":bounds,"stagePose":stage_cameras.unwrap()[0],"placement":stage_placements.as_ref().unwrap()[0],"canvas":[w,h]}));}
        if stage.is_some(){let digest=Sha256::digest(serde_json::to_vec(&active_camera)?);camera_hash.update(digest);camera_frames.push(format!("{:x}",digest));}
        let mut view=crate::scene_asset::NativeView::from_value(&json!({"mode":"surface","yaw":0.,"pitch":0.,"zoom":1.,"background":[0,0,0,0],"camera":active_camera,"loopAnimation":false,"animation":slot,"time":clip_first.checked_add(i-first).ok_or("E_CLOCK: actual shared rig sample")? as f64/fps as f64}))?;
        view.loop_animation=false;
        let mut work=0u64;let mut limit=budget.clone();limit.fragment_work=b.max_work.saturating_sub(b.work);
        let rendered=asset.render_observed(w,h,&view,&limit,c,1,&mut work)?;b.charge(work,c)?;
        let pixels=rendered.rgba();if pixels.len()!=w as usize*h as usize*4{return Err("E_SHAPE: actual general rig rendered pixels".into());}
        let start=rgba.len();
        if let Some(stage)=stage{
            let depth=rendered.depth();if depth.len()!=pixels.len()/4{return Err("E_SHAPE: actual native model depth plane".into());}
            b.charge((pixels.len() as u64).checked_mul(36).ok_or("E_LIMIT: model depth-plane observations")?,c)?;
            for (p,pixel) in pixels.chunks_exact(4).enumerate(){if pixel[3]==0{rgba.extend_from_slice(pixel);continue;}
                if stage.front_of_plane(p%w as usize,p/w as usize,w as usize,h as usize,depth[p])?{rgba.extend_from_slice(pixel);visible+=1;}
                else{rgba.extend_from_slice(&[0;4]);beyond+=1;}
            }
        }else{rgba.extend_from_slice(pixels);}
        frames.push(format!("{:x}",Sha256::digest(&rgba[start..])));
    }
    let camera_sha=if stage_cameras.is_some(){format!("{:x}",camera_hash.finalize())}else{fixed_camera_sha};
    let sha=format!("{:x}",Sha256::digest(&rgba));let mut encoded=String::with_capacity(rgba.len()*2);let digits=b"0123456789abcdef";
    for block in rgba.chunks(65536){b.charge(block.len()as u64*8,c)?;for &v in block{encoded.push(digits[(v>>4)as usize]as char);encoded.push(digits[(v&15)as usize]as char);}}
    if !hit{*retained=Some(asset);}
    let mut result=json!({"schema":"asterion.e04-general-rig-render/1","width":w,"height":h,"offset":first,"count":count,"fps":fps,"orderedRgba":encoded,"sha256":sha,
        "frames":frames,"cameraSha256":camera_sha,"cameraFrames":camera_frames,"actualNativeMaterialAndSkinRenderer":true,"nativePreparationReused":hit,"stageProjection":stage_cameras.is_some(),"actualFrontDepthBeforeDeclaredPlane":visible,"actualFrontDepthBeyondDeclaredPlane":beyond,"learnedPlateMetricDepthKnown":false,"qualityAccepted":false});
    if q.get("clipOffset").is_some(){result["clipOffset"]=json!(clip_first);}
    if let Some(mut opening)=opening{opening["rasterSha256"]=json!(sha);result["openingRegistration"]=opening;}Ok(result)
}

#[cfg(unix)]
fn descriptor(q:&Value,key:&str,write:bool)->Result<std::fs::File>{
    let fd=q[key].as_i64().filter(|v|*v>=3&&*v<=i64::from(i32::MAX)).ok_or("E_AUTHORITY: exact same-process rig file descriptor")?;
    let file=std::fs::OpenOptions::new().read(true).write(write).open(format!("/proc/self/fd/{fd}"))?;
    if !file.metadata()?.is_file(){return Err("E_AUTHORITY: regular host-authorized rig file descriptor".into());}Ok(file)
}
#[cfg(not(unix))]
fn descriptor(_: &Value,_:&str,_:bool)->Result<std::fs::File>{Err("E_CAPABILITY: general rig descriptor transport is unavailable on this host".into())}

/// E09 reopens the exact host-held original derivative through the same
/// native GLB parser and assessment as E04. No witness-only construction.
pub(super) fn retained_cycle_law(q:&Value,b:&mut Budget<'_>,memory:u64,c:&AtomicBool)->Result<(Vec<u8>,Value)>{
    use std::io::Read;
    let mut source=descriptor(q,"sourceFd",false)?;let size=source.metadata()?.len();
    let expected=crate::operative::field(q,"sourceSha256")?;
    if size==0||q["sourceBytes"].as_u64()!=Some(size)||size.checked_mul(4).is_none_or(|n|n>memory)||
        size.checked_mul(2).is_none_or(|n|n>b.limits.output_bytes.saturating_sub(b.output_bytes)){
        return Err("E_RESOURCE_EXHAUSTED: exact retained rig source and signed result workspace".into());
    }
    let mut numeric=Numeric::new(memory,b.limits.work.saturating_sub(b.work));numeric.reserve(size)?;
    let mut raw=Vec::new();raw.try_reserve_exact(usize::try_from(size)?)?;
    let mut digest=Sha256::new();let mut remaining=size;let mut block=[0u8;65536];
    while remaining>0{let n=remaining.min(block.len()as u64)as usize;b.charge(n as u64*8,n as u64)?;source.read_exact(&mut block[..n])?;digest.update(&block[..n]);raw.extend_from_slice(&block[..n]);remaining-=n as u64;}
    if format!("{:x}",digest.finalize())!=expected||source.metadata()?.len()!=size{return Err("E_INTEGRITY: exact measured source rig changed".into());}
    numeric.max_work=b.limits.work.saturating_sub(b.work);
    let mut measured={
        let glb=gltf::binary::Glb::from_slice(&raw)?;let bin=glb.bin.as_deref().ok_or("E_TYPE: actual original embedded GLB")?;
        let (doc,j,_)=crate::scene_asset::reopen_editable_glb_document(&raw,&glb.json,bin,None,&mut numeric,c)?;
        let rig=Rig::read(&doc,&j,bin,&mut numeric,c)?;
        let mut query=q["rigCycleOriginal"].clone();query["constructLaw"]=json!(true);
        observed_cycle::observe(&doc,bin,&rig,&query,&mut numeric,c)?
    };
    b.record_observed(numeric.work,0,false)?;
    let mut law=measured.as_object_mut().and_then(|m|m.remove("constructedLaw")).ok_or("E_INCONCLUSIVE: no exact retained readback-supported local rig law")?;
    if measured!=q["rigCycleOriginal"]["observation"]{return Err("E_BINDING: exact retained E04 native curve observation changed".into());}
    law["sourceSha256"]=json!(expected);law["sourceBytes"]=json!(size);law["sourceClip"]=measured["clip"].clone();
    law["sourceRigDigest"]=measured["directRigDigest"].clone();
    Ok((raw,json!({"law":law,"observation":measured})))
}
/// The app opens exact private result/output descriptors after verifying the
/// retained producer and selected source. No filename or external URL enters
/// native execution. Output writes only to a new empty host-granted stage.
pub(super) fn cache_key(q:&Value)->Option<String>{
    if q["mode"]!="general-rig-render"{return None;}
    let sha=q["sourceSha256"].as_str()?;
    if sha.len()!=64||!sha.bytes().all(|v|v.is_ascii_hexdigit()){return None;}
    Some(format!("e04-general-rig/1/{}/{}",sha,q["rest"]==true))
}
pub(super) fn request(q:&Value,b:&mut Budget<'_>,memory:u64,cached:Option<Arc<crate::scene_asset::NativeAsset>>,retained:&mut Option<Arc<crate::scene_asset::NativeAsset>>,c:&AtomicBool)->Result<Value>{
    use std::io::{Read,Write};
    let mut source=descriptor(q,"sourceFd",false)?;let size=source.metadata()?.len();let expected=crate::operative::field(q,"sourceSha256")?;
    if size==0||q["sourceBytes"].as_u64()!=Some(size)||cached.is_none()&&size>memory{return Err("E_RESOURCE_EXHAUSTED: exact original general rig source".into());}
    if expected.len()!=64||!expected.bytes().all(|v|v.is_ascii_hexdigit()){return Err("E_INTEGRITY: exact original rig SHA-256".into());}
    let mut numeric=Numeric::new(memory,b.limits.work.saturating_sub(b.work));if cached.is_none(){numeric.reserve(size)?;}
    let mut raw=Vec::new();if cached.is_none(){raw.try_reserve_exact(usize::try_from(size)?)?;}let mut digest=Sha256::new();let mut left=size;let mut block=[0u8;65536];
    while left>0{let n=left.min(block.len()as u64)as usize;b.charge(n as u64*8,n as u64)?;source.read_exact(&mut block[..n])?;digest.update(&block[..n]);if cached.is_none(){raw.extend_from_slice(&block[..n]);}left-=n as u64;}
    if format!("{:x}",digest.finalize())!=expected||source.metadata()?.len()!=size{return Err("E_INTEGRITY: verified original general rig changed".into());}
    let stage_cameras=if q["stageCamera"].is_object(){
        let count=index(&q["count"])?;let extra=super::camera::motion::reserve(&q["stageCamera"])?;
        numeric.reserve(extra.checked_add((count as u64).checked_mul(256).ok_or("E_LIMIT: actual stage camera/placement samples")?).ok_or("E_LIMIT: actual stage camera workset")?)?;
        Some(super::camera::general_rig_poses(&q["stageCamera"],index(&q["width"])?,index(&q["height"])?,index(&q["offset"])?,count,b)?)
    }else{None};
    numeric.max_work=b.limits.work.saturating_sub(b.work);
    let mode=crate::operative::field(q,"mode")?;
    let result=(||->Result<Value>{
        if mode=="general-rig-speech"{
            let frames=index(&q["frames"])?;let fps=index(&q["fps"])?;let closed=q["loop"].as_bool().ok_or("E_CLOCK: actual avatar speech loop choice")?;
            let Some((bytes,proof))=avatar_speech::articulate(&raw,&q["speechClock"],frames,fps,closed,&mut numeric,c)?else{
                return Ok(json!({"schema":avatar_speech::SCHEMA,"state":"source-mouth-unresolved"}));
            };
            let length=bytes.len()as u64;
            if b.output_bytes.checked_add(length).is_none_or(|v|v>b.limits.output_bytes){return Err("E_RESOURCE_EXHAUSTED: actual avatar speech derivative output grant".into());}
            let mut out=descriptor(q,"destinationFd",true)?;
            if out.metadata()?.len()!=0{return Err("E_AUTHORITY: write only a new empty voice derivative stage".into());}
            #[cfg(unix)]{use std::os::unix::fs::MetadataExt;let a=source.metadata()?;let z=out.metadata()?;if a.dev()==z.dev()&&a.ino()==z.ino(){return Err("E_AUTHORITY: never overwrite retained body animation".into());}}
            let mut hash=Sha256::new();for chunk in bytes.chunks(65536){numeric.charge(chunk.len()as u64*4,c)?;out.write_all(chunk)?;hash.update(chunk);}out.sync_all()?;
            if out.metadata()?.len()!=length{return Err("E_INTEGRITY: incomplete native voice derivative".into());}
            b.output_bytes+=length;
            return Ok(json!({"schema":avatar_speech::SCHEMA,"state":"articulated","sha256":format!("{:x}",hash.finalize()),"bytes":length,"proof":proof}));
        }
        if mode=="general-rig-build"{
            let frames=index(&q["frames"])?;let fps=index(&q["fps"])?;let closed=q["loop"].as_bool().ok_or("E_CLOCK: actual general rig loop choice")?;
            let visibility=q.get("visibilityFd").map(|_|descriptor(q,"visibilityFd",false)).transpose()?;
            let responsive=match (q.get("responsiveFd"),q.get("responsiveBank")){
                (None,None)=>None,(Some(_),Some(meta))=>{
                    let extent=meta["bytes"].as_u64().ok_or("E_TYPE: actual response extent")?;
                    b.charge(0,extent.checked_mul(2).ok_or("E_LIMIT: actual response read accounting")?)?;
                    Some(responsive_bank::Bank::open(descriptor(q,"responsiveFd",false)?,meta,expected,frames,fps,closed,&mut numeric,c)?)
                },_=>return Err("E_BINDING: exact K06 responsive descriptor and metadata".into()),
            };
            let mut donor_handle=None;
            let (bytes,witness)=if let Some(plan)=q.get("authoredGeometryMotion"){
                if visibility.is_some()||responsive.is_some()||q.get("motionSource").is_some()||q.get("motionSourceFd").is_some()||
                    q.get("directLearnedMotion").is_some()||q.get("signedK06Motion").is_some()||q["motionRules"].as_array().is_none_or(|r|!r.is_empty()){
                    return Err("E_SCOPE: authored E03 model keys cannot silently replace a separate motion source".into());
                }
                authored_pose_keys(&raw,plan,frames,fps,closed,&mut numeric,c)?
            }else if let Some(meta)=q.get("motionSource"){
                if visibility.is_some()||q.get("directLearnedMotion").is_some(){return Err("E_SCOPE: original donor composition requires independently admitted receiver-local Knowledge, not a second generated action".into());}
                let rows=rows(&q["motionRules"])?;
                let signed=q.get("signedK06Motion");
                let compose=signed.is_some()||responsive.is_some()||!rows.is_empty();

                let mut donor=descriptor(q,"motionSourceFd",false)?;
                let n=donor.metadata()?.len();
                let sha=crate::operative::field(meta,"sha256")?;
                if n==0||meta["bytes"].as_u64()!=Some(n)||sha.len()!=64||!sha.bytes().all(|v|v.is_ascii_hexdigit()){return Err("E_INTEGRITY: exact original motion source".into());}
                numeric.reserve(n)?;
                let mut original=Vec::new();original.try_reserve_exact(usize::try_from(n)?)?;
                let mut digest=Sha256::new();let mut left=n;
                while left>0{let k=left.min(block.len()as u64)as usize;b.charge(k as u64*8,k as u64)?;donor.read_exact(&mut block[..k])?;digest.update(&block[..k]);original.extend_from_slice(&block[..k]);left-=k as u64;}
                if format!("{:x}",digest.finalize())!=sha||donor.metadata()?.len()!=n{return Err("E_INTEGRITY: verified motion donor changed".into());}
                let clip=meta.get("clip").map(index).transpose()?;
                numeric.max_work=b.limits.work.saturating_sub(b.work);
                donor_handle=Some(donor);
                if compose{
                    let (donor_bytes,mut witness)=numeric.with_live_scope(|b|if sha==expected{original_scene::produce(&raw,clip,frames,fps,closed,b,c)}else{retarget::produce(&raw,&original,clip,frames,fps,closed,b,c)})?;
                    numeric.reserve(donor_bytes.len()as u64)?;
                    let (knowledge_bytes,knowledge_witness)=numeric.with_live_scope(|b|
                        produce_knowledge_composite(&raw,&q["motionRules"],signed,frames,fps,closed,responsive,b,c))?;
                    numeric.reserve(knowledge_bytes.len()as u64)?;
                    let (combined,mut proof)=motion_composition::compose(&raw,&donor_bytes,&knowledge_bytes,frames,fps,closed,&mut numeric,c)?;
                    proof["knowledgeMotion"]=knowledge_witness["motion"].clone();
                    proof["donorMotion"]=witness["motion"].clone();
                    proof["donorDerivativeSha256"]=json!(format!("{:x}",Sha256::digest(&donor_bytes)));
                    proof["knowledgeDerivativeSha256"]=json!(format!("{:x}",Sha256::digest(&knowledge_bytes)));
                    witness["motion"]["composition"]=proof;
                    // Independent donor-source curve continuity does not qualify
                    // the subsequently reconciled output's subframe animation.
                    witness["motion"]["editableContinuity"]=json!({"schema":"asterion.e04-source-curve-continuity/1",
                        "serializedKeysAndInterpolationVerified":true,"sourceCurveAndSkinCompared":false,
                        "compositionChangesOverlappingCurves":true,"composedPresentationClock":true,
                        "independentMotionQualityVerified":false});
                    (combined,witness)
                }else if sha==expected{original_scene::produce(&raw,clip,frames,fps,closed,&mut numeric,c)?
                }else{retarget::produce(&raw,&original,clip,frames,fps,closed,&mut numeric,c)?}
            }else if q.get("motionSourceFd").is_some(){return Err("E_BINDING: exact motion source metadata and descriptor".into());}
            else if let Some(plan)=q.get("signedK06Motion"){
                if visibility.is_some()||q.get("directLearnedMotion").is_some(){
                    return Err("E_SCOPE: signed K06 local motion requires independent validated receiver laws, not an unbound generated guide".into());
                }
                produce_knowledge_composite(&raw,&q["motionRules"],Some(plan),frames,fps,closed,responsive,&mut numeric,c)?
            }else if let Some(plan)=q.get("directLearnedMotion"){
                if visibility.is_some()||responsive.is_some()||q["motionRules"].as_array().is_none_or(|r|!r.is_empty()){
                    return Err("E_SCOPE: direct learned local rotation is independent of raster/K06 trajectory".into());
                }
                produce_direct(&raw,plan,frames,fps,closed,&mut numeric,c)?
            }else{produce_with_response(&raw,&q["motionRules"],frames,fps,closed,q["generatedReflectedCycle"]==true,visibility,responsive,&mut numeric,c)?};
            let length=bytes.len()as u64;
            if b.output_bytes.checked_add(length).is_none_or(|v|v>b.limits.output_bytes){return Err("E_RESOURCE_EXHAUSTED: general rig derivative output grant".into());}
            let mut out=descriptor(q,"destinationFd",true)?;
            if out.metadata()?.len()!=0{return Err("E_AUTHORITY: write only a new empty general rig derivative stage".into());}
            #[cfg(unix)]{use std::os::unix::fs::MetadataExt;let a=source.metadata()?;let z=out.metadata()?;if a.dev()==z.dev()&&a.ino()==z.ino(){return Err("E_AUTHORITY: never overwrite original rig source".into());}if let Some(donor)=donor_handle{let d=donor.metadata()?;if d.dev()==z.dev()&&d.ino()==z.ino(){return Err("E_AUTHORITY: never overwrite original motion source".into());}}}
            let mut hash=Sha256::new();for chunk in bytes.chunks(65536){numeric.charge(chunk.len()as u64*4,c)?;out.write_all(chunk)?;hash.update(chunk);}out.sync_all()?;
            if out.metadata()?.len()!=length{return Err("E_INTEGRITY: incomplete native general rig derivative".into());}
            b.output_bytes+=length;return Ok(json!({"schema":"asterion.e04-general-rig-clip/1","sourceSha256":expected,"sha256":format!("{:x}",hash.finalize()),"bytes":length,"frames":frames,"fps":fps,"witness":witness,"sourceUnchanged":true,"qualityAccepted":false}));
        }
        if mode=="general-rig-render"{return render(&raw,usize::try_from(size)?,q,stage_cameras.as_deref(),cached,retained,&mut numeric,c);}
        if mode=="general-rig-inspect"{
            let glb=gltf::binary::Glb::from_slice(&raw)?;let bin=glb.bin.as_deref().ok_or("E_TYPE: actual original embedded GLB")?;
            let (doc,j,view)=crate::scene_asset::reopen_editable_glb_document(&raw,&glb.json,bin,None,&mut numeric,c)?;
            let all_clips=original_scene::roster(&doc,&j,&view,&mut numeric,c)?;let core_ordinals=original_scene::core_ordinals(&doc,&j,&view)?;
            let rig=match Rig::read(&doc,&j,bin,&mut numeric,c){Ok(r)=>r,Err(e)if e.to_string().starts_with("E_EVIDENCE: selected E03 model has no active editable skin")&&all_clips.as_array().is_some_and(|r|!r.is_empty())&&q.get("observedPeriodicCurve").is_none()&&q["includeSpatialTranslation"]!=true=>{
                return Ok(json!({"schema":"asterion.e04-general-rig/1","joints":[],"authoredClips":[],"originalSceneClips":all_clips,"originalCoreClipOrdinals":core_ordinals,"directJointContexts":[],"sourceGeometryUnmodified":true,"rigAvailable":false}));
            },Err(e)=>return Err(e)};let mut description=rig.description();description["originalSceneClips"]=all_clips;description["originalCoreClipOrdinals"]=core_ordinals;
            description["directJointContexts"]=direct_joint_contexts(&rig,&doc);
            description["authoredClips"]=json!(doc.animations().filter(|clip|clip.channels().any(|ch|rig.joint_index[ch.target().node().index()].is_some()||morph_transfer::actual_channel(&rig,&ch))).map(|clip|json!({"ordinal":clip.index(),"name":clip.name()})).collect::<Vec<_>>());
            description["directRigDigest"]=json!(crate::operative::digest("e04-actual-direct-rig-contexts/1",&description["directJointContexts"])?);
            if let Some(assessment)=q.get("observedPeriodicCurve"){
                let previous=rows(&assessment["previousOrdinals"])?.iter().map(index).collect::<Result<BTreeSet<_>>>()?;
                let actual=rows(&description["authoredClips"])?.iter().map(|row|index(&row["ordinal"])).collect::<Result<BTreeSet<_>>>()?;
                let added=actual.difference(&previous).copied().collect::<Vec<_>>();
                if !previous.is_subset(&actual)||added.len()!=1{return Err("E_BINDING: exact newly produced native rig clip roster".into());}
                let mut selected=assessment.clone();selected["clip"]=json!(added[0]);
                description["observedPeriodicCurve"]=observed_cycle::observe(&doc,bin,&rig,&selected,&mut numeric,c)?;
            }
            if q["includeSpatialTranslation"]==true{
                let metrics=translation_metrics(&rig,&doc,&mut numeric,c)?;
                description["directTranslationMetrics"]=metrics;
                description["directTranslationMetricDigest"]=json!(crate::operative::digest("e04-native-local-skeleton-metric/1",&description["directTranslationMetrics"])?);
            }
            return Ok(description);
        }
        Err("E_OPERATION: general E04 rig operation".into())
    })();b.record_observed(numeric.work,0,false)?;let mut out=result?;out["sourceSha256"]=json!(expected);Ok(out)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn proportional_rest_travel_requires_measured_nonroot_support_and_improves_portable_ratio()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<20,1<<20);
        let mut row=json!({"operation":"motion.sample-rig-cycle","domain":{"parent":"a"},
            "relativeRestTravel":{"schema":RELATIVE_REST_TRAVEL,"sourceRestLength":1.,"sourceRestDirection":[1.,0.,0.],
                "maximumFitError":0.,"maximumDisjointPhaseError":0.,"heldoutSamples":3,"tolerance":32.*f64::from(f32::EPSILON),
                "exactSeam":true,"crossBodyApplicabilityEstablished":false}});
        let samples=vec![json!([0.,0.,0.]),json!([0.5,0.,0.]),json!([0.,0.,0.])];
        let metric=[[2.,0.,0.],[2.5,0.,0.],[2.,0.,0.]];
        let (candidate,proof)=relative_rest_variant(&row,[1.,0.,0.],[2.,0.,0.],QID,&metric,&samples,true,&mut b,&c)?.unwrap();
        assert_eq!(candidate,vec![[2.,0.,0.],[3.,0.,0.],[2.,0.,0.]]);
        assert_eq!(proof["strictlyImprovedSamples"],1);
        assert!(relative_rest_variant(&row,[1.,0.,0.],[0.,2.,0.],QID,&metric,&samples,true,&mut b,&c)?.is_none());
        row["domain"]["parent"]=Value::Null;
        assert!(relative_rest_variant(&row,[1.,0.,0.],[2.,0.,0.],QID,&metric,&samples,true,&mut b,&c)?.is_none());
        row["domain"]["parent"]=json!("a");row["relativeRestTravel"]["heldoutSamples"]=json!(0);
        assert!(relative_rest_variant(&row,[1.,0.,0.],[2.,0.,0.],QID,&metric,&samples,true,&mut b,&c)?.is_none());
        Ok(())
    }
    #[test]
    fn signed_k06_receiver_transports_distinct_rest_rotation_and_actual_translation()->Result<()>{
        let raw=original()?;let cancelled=AtomicBool::new(false);
        let glb=gltf::binary::Glb::from_slice(&raw)?;let bin=glb.bin.as_deref().unwrap();
        let mut b=Numeric::new(1<<28,1<<34);
        let (doc,j,_)=crate::scene_asset::reopen_editable_glb_document(&raw,&glb.json,bin,None,&mut b,&cancelled)?;
        let rig=Rig::read(&doc,&j,bin,&mut b,&cancelled)?;
        let contexts=direct_joint_contexts(&rig,&doc);
        let root=rows(&contexts)?.iter().find(|r|r["joint"]["joint"]=="root").unwrap();
        let source=json!({"profile":"K06","namespace":"signed-motion","revision":"a".repeat(64),"sha256":"b".repeat(64),"manifestChunk":"c".repeat(64)});
        let turn=qstep([0.,1.,0.],0.1);
        let plan=json!({"schema":SIGNED_K06_MOTION,"sourceSha256":format!("{:x}",Sha256::digest(&raw)),
            "rigDigest":crate::operative::digest("e04-actual-direct-rig-contexts/1",&contexts)?,"frames":3,"fps":2,"loop":false,"pins":[source],
            "tracks":[{"kind":"rotation","node":root["node"],"joint":root["joint"],"domain":{"quantity":"joint-local-quaternion","joint":"root","parent":null,"restQuaternion":QID},
                "source":source,"system":"observed-turn","frame":"body","units":"unit-quaternion-xyzw","samples":[QID,QID,turn]},
              {"kind":"translation","node":root["node"],"joint":root["joint"],"domain":{"quantity":"translation-displacement","joint":"root","parent":null,"restQuaternion":QID,"restTranslation":[0.,0.,0.]},
                "source":source,"system":"authored-slide","operation":"motion.sample-timeline","frame":"parent-local-xyz","units":"m","samples":[[0.,0.,0.],[0.,0.,0.],[0.1,0.,0.]]}]});
        let (output,witness)=produce_signed_k06(&raw,&plan,3,2,false,&mut b,&cancelled)?;
        assert_eq!(witness["motion"]["rotationTracks"],1);assert_eq!(witness["motion"]["translationTracks"],1);
        let animated=gltf::binary::Glb::from_slice(&output)?;let document=gltf::Gltf::from_slice(&output)?.document;
        let clip=document.animations().last().unwrap();let actual_bin=animated.bin.as_deref().unwrap();
        for channel in clip.channels(){
            let reader=channel.reader(|_|Some(actual_bin));
            let times=reader.read_inputs().unwrap().collect::<Vec<_>>();assert_eq!(times,vec![0.,0.5,1.]);
        }
        let mut bad=plan.clone();bad["tracks"][0]["domain"]["parent"]=json!("another-parent");
        assert!(produce_signed_k06(&raw,&bad,3,2,false,&mut b,&cancelled).is_err());
        Ok(())
    }
    #[test]fn ordinary_optional_continuous_translation_rejects_actual_hidden_stage_crossing()->Result<()>{
        let c=AtomicBool::new(false);let raw=original()?;let source=gltf::binary::Glb::from_slice(&raw)?;let mut j:Value=serde_json::from_slice(&source.json)?;let mut bin=source.bin.as_deref().unwrap().to_vec();
        // Independent vertical stage triangle, with positions from this
        // controlled fixture. The bound actor's actual decoded original
        // triangle moves entirely past it before the quarter-frame probe.
        let points=[0f32,0.15,-0.2,0.,0.7,-0.1,0.,0.3,0.3];let offset=bin.len();for v in points{bin.extend(v.to_le_bytes());}
        let view=j["bufferViews"].as_array().unwrap().len();j["bufferViews"].as_array_mut().unwrap().push(json!({"buffer":0,"byteOffset":offset,"byteLength":36}));
        let accessor=j["accessors"].as_array().unwrap().len();j["accessors"].as_array_mut().unwrap().push(json!({"bufferView":view,"componentType":5126,"count":3,"type":"VEC3","min":[0,0.15,-0.2],"max":[0,0.7,0.3]}));
        let mesh=j["meshes"].as_array().unwrap().len();j["meshes"].as_array_mut().unwrap().push(json!({"primitives":[{"attributes":{"POSITION":accessor},"mode":4}]}));
        let obstacle=j["nodes"].as_array().unwrap().len();j["nodes"].as_array_mut().unwrap().push(json!({"mesh":mesh}));j["scenes"][0]["nodes"].as_array_mut().unwrap().push(json!(obstacle));j["buffers"][0]["byteLength"]=json!(bin.len());
        for (height,expect) in [(0.,false),(3.,true)]{let mut b=Numeric::new(1<<28,1<<32);let mut scene=j.clone();scene["nodes"][obstacle]["translation"]=json!([0.,height,0.]);let model=crate::owned_codec::pack_glb(&scene,&bin,&mut b,&c)?;let glb=gltf::binary::Glb::from_slice(&model)?;let actual_bin=glb.bin.as_deref().unwrap();let (doc,meta,_)=crate::scene_asset::reopen_editable_glb_document(&model,&glb.json,actual_bin,None,&mut b,&c)?;let rig=Rig::read(&doc,&meta,actual_bin,&mut b,&c)?;
            let root=doc.nodes().find(|n|n.name()==Some("root")).unwrap().index();let rest=rig.animated[root].unwrap().translation;
            let a=add(rest,[-1.3,0.,0.]);let z=add(rest,[10.7,0.,0.]);let track=Track{node:root,path:"translation",width:3,times:vec![0.,1.],values:a.into_iter().chain(z).map(|v|v as f32).collect()};
            // Physically verify endpoint/quarter poses are all clear before
            // relying on the new event nomination to discover the miss.
            let stage=contact_stage::Stage::read_complete(&rig,&doc,actual_bin,None,&mut b,&c)?.ok_or("actual test scene faces")?;
            let mut first=rig.clone();first.animated[root]=Some(Local{translation:a,..rig.animated[root].unwrap()});
            let pose=vec![QID;rig.joints.len()];for t in [0.25,0.5,0.75,1.]{let mut later=rig.clone();later.animated[root]=Some(Local{translation:add(a,scale(sub(z,a),t)),..rig.animated[root].unwrap()});assert!(stage.same_incidence(&first,&pose,&later,&pose,&mut b,&c)?);}
            let result=interpolated_rig::attempt_selected(&rig,&doc,actual_bin,&[track],&BTreeSet::from([(root,"translation")]),2,1,None,Some(&stage),&mut b,&c)?;
            assert_eq!(result.is_some(),expect);if let Some(result)=result{assert_eq!(result.report["sweptTranslationResourceDeferredIntervals"],0);}
        }Ok(())
    }
    #[test]fn ordinary_original_plus_signed_motion_emits_one_reopenable_combined_clip()->Result<()>{
        let signal=AtomicBool::new(false);let raw=original()?;let mut b=Numeric::new(1<<29,1<<34);
        let glb=gltf::binary::Glb::from_slice(&raw)?;let bin=glb.bin.as_deref().unwrap();
        let(doc,j,_)=crate::scene_asset::reopen_editable_glb_document(&raw,&glb.json,bin,None,&mut b,&signal)?;
        let rig=Rig::read(&doc,&j,bin,&mut b,&signal)?;
        let contexts=direct_joint_contexts(&rig,&doc);
        let root=rows(&contexts)?.iter().find(|r|r["joint"]["joint"]=="root").unwrap();
        let tip=rows(&contexts)?.iter().find(|r|r["joint"]["joint"]=="tip").unwrap();
        let rig_digest=crate::operative::digest("e04-actual-direct-rig-contexts/1",&contexts)?;
        let source_sha=format!("{:x}",Sha256::digest(&raw));
        let authored=json!({"schema":AUTHORED_E03_KEYS,"sourceSha256":source_sha,"rigDigest":rig_digest,
            "frames":3,"fps":2,"tracks":[{"node":tip["node"],"keys":[{"frame":0,"rotation":QID},{"frame":2,"rotation":qstep([1.,0.,0.],0.08)}]}]});
        let (donor,_)=authored_pose_keys(&raw,&authored,3,2,false,&mut b,&signal)?;
        let(retargeted,_)=retarget::produce(&raw,&donor,Some(0),3,2,false,&mut b,&signal)?;
        let source=json!({"profile":"K06","namespace":"signed-motion","revision":"a".repeat(64),"sha256":"b".repeat(64),"manifestChunk":"c".repeat(64)});
        let k06=json!({"schema":SIGNED_K06_MOTION,"sourceSha256":source_sha,"rigDigest":rig_digest,
            "frames":3,"fps":2,"loop":false,"pins":[source],
            "tracks":[{"kind":"rotation","node":root["node"],"joint":root["joint"],"domain":{"quantity":"joint-local-quaternion","joint":"root","parent":null,"restQuaternion":QID},
                "source":source,"system":"observed-turn","frame":"body","units":"unit-quaternion-xyzw","samples":[QID,QID,qstep([0.,1.,0.],0.08)]}]});
        let (selected,_)=produce_signed_k06(&raw,&k06,3,2,false,&mut b,&signal)?;
        let (output,proof)=motion_composition::compose(&raw,&retargeted,&selected,3,2,false,&mut b,&signal)?;
        let actual=gltf::Gltf::from_slice(&output)?.document;
        assert_eq!(actual.animations().len(),doc.animations().len()+1);
        assert_eq!(proof["actualKnowledgeContribution"],true);
        assert_eq!(proof["serializedComposedTrackReadback"],true);
        let targets=actual.animations().last().unwrap().channels().map(|ch|ch.target().node().index()).collect::<BTreeSet<_>>();
        assert_eq!(targets,BTreeSet::from([index(&root["node"])?,index(&tip["node"])?]));
        assert!(gltf::binary::Glb::from_slice(&output)?.bin.as_deref().unwrap().starts_with(bin));
        Ok(())
    }
    #[test]fn original_cubic_joint_motion_cross_model_reopens_with_subframe_trajectory_and_skin()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<29,1<<34);
        let raw=original()?;let glb=gltf::binary::Glb::from_slice(&raw)?;let bin=glb.bin.as_deref().unwrap();let(doc,j,_)=crate::scene_asset::reopen_editable_glb_document(&raw,&glb.json,bin,None,&mut b,&c)?;let rig=Rig::read(&doc,&j,bin,&mut b,&c)?;
        let node=doc.nodes().find(|n|n.name()==Some("tip")).unwrap().index();let rest=rig.animated[node].unwrap();
        // Controlled small-amplitude axial fixture based on independently
        // authored CC0 InterpolationTest actual source times and TRS fields.
        // This does not claim semantic correspondence between the cube and
        // the synthetic rig: chart, amplitude and receiving identity are
        // explicitly chosen to isolate the complete cross-model execution.
        let evidence=include_bytes!("../../../../app/src/main/assets/asterion/geometry-neutral-originals-v1/InterpolationTest.glb");
        let source=gltf::binary::Glb::from_slice(evidence)?;let actual=gltf::Gltf::from_slice(evidence)?;let source_bin=source.bin.as_deref().unwrap();let mut tracks=Vec::new();
        for clip in actual.animations(){for ch in clip.channels(){if ch.sampler().interpolation()!=gltf::animation::Interpolation::CubicSpline{continue;}
            let reader=ch.reader(|_|Some(source_bin));let times=reader.read_inputs().unwrap().collect::<Vec<_>>();
            let (path,width,values)=match reader.read_outputs().unwrap(){
                gltf::animation::util::ReadOutputs::Translations(v)=>{let v=v.collect::<Vec<_>>();let base=v[1][1];("translation",3,v.into_iter().enumerate().flat_map(|(i,row)|if i%3==1{[rest.translation[0]as f32+(row[1]-base)*0.0125,rest.translation[1]as f32,rest.translation[2]as f32]}else{[row[1]*0.0125,0.,0.]}).collect::<Vec<_>>())},
                gltf::animation::util::ReadOutputs::Scales(v)=>("scale",3,v.enumerate().flat_map(|(i,row)|if i%3==1{rest.scale.map(|x|(x*(1.+0.02*(f64::from(row[0])-1.)))as f32)}else{rest.scale.map(|x|(x*0.02*f64::from(row[0]))as f32)}).collect()),
                gltf::animation::util::ReadOutputs::Rotations(v)=>("rotation",4,v.into_f32().enumerate().flat_map(|(i,row)|if i%3==1{qmul(rest.rotation,qstep([1.,0.,0.],0.06*f64::from(row[2]))).map(|v|v as f32)}else{let q=qmul(rest.rotation,[0.02*f64::from(row[2]),0.,0.,0.02*f64::from(row[3])]);q.map(|v|v as f32)}).collect()),_=>continue};
            tracks.push(Track{node,path,width,times,values});
        }}assert_eq!(tracks.len(),3);
        let cubic=tracks.iter().map(|t|(t.node,t.path)).collect::<BTreeSet<_>>();let donor=append_tracks_named_modes(&raw,&doc,&j,bin,&rig,tracks.clone(),&BTreeSet::new(),&cubic,&mut b,&c,|_,_,_,_|Ok(()),"Controlled original cubic laws")?;
        let (output,proof)=retarget::produce(&raw,&donor,Some(0),3,2,false,&mut b,&c)?;
        let continuity=&proof["motion"]["editableContinuity"];assert_eq!(continuity["cubicJointTracks"],3);assert_eq!(continuity["cubicMorphTracks"],0);assert!(continuity["actualSubFrameChecks"].as_u64().unwrap()>2);assert!(continuity["actualSkinnedVertexChecks"].as_u64().unwrap()>0);
        let glb=gltf::binary::Glb::from_slice(&output)?;let output_bin=glb.bin.as_deref().unwrap();let actual=gltf::Gltf::from_slice(&output)?;assert!(output_bin.starts_with(bin));
        for ch in actual.animations().last().unwrap().channels(){let kind=match ch.target().property(){gltf::animation::Property::Rotation=>"rotation",gltf::animation::Property::Translation=>"translation",gltf::animation::Property::Scale=>"scale",_=>panic!("actual cubic joint field")};
            assert_eq!(ch.sampler().interpolation(),gltf::animation::Interpolation::CubicSpline);let source=tracks.iter().find(|v|v.path==kind).unwrap();let reader=ch.reader(|_|Some(output_bin));let times=reader.read_inputs().unwrap().collect::<Vec<_>>();let values=match reader.read_outputs().unwrap(){gltf::animation::util::ReadOutputs::Rotations(v)=>v.into_f32().flatten().collect(),gltf::animation::util::ReadOutputs::Translations(v)|gltf::animation::util::ReadOutputs::Scales(v)=>v.flatten().collect(),_=>panic!("reopened actual cubic keys")};
            let output=Track{node,path:kind,width:source.width,times,values};
            for i in 0..=1000{let t=i as f64/1000.;let a=retarget::portable_sample(source,"CUBICSPLINE",2.*t)?;let z=retarget::portable_sample(&output,"CUBICSPLINE",t)?;
                assert!(a.iter().zip(&z).all(|(a,z)|(a-z).abs()<2e-5),"actual reopened cubic {kind} at {t}");}
        }Ok(())
    }
    #[test]fn ordinary_original_optics_and_signed_joint_motion_keep_one_exact_clip_and_raw_ordinals()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<29,1<<34);
        let base=original()?;let glb=gltf::binary::Glb::from_slice(&base)?;
        let mut j:Value=serde_json::from_slice(&glb.json)?;let mut bin=glb.bin.as_deref().unwrap().to_vec();
        // Independent, CC0 Ed Mackey source-only optical example. Explicitly
        // construct a controlled material lane on the existing editable rig;
        // no color or model correspondence is inferred across these sources.
        let optical=include_bytes!("../../../../scripts/qualification_assets/AnimatedColorsCube.glb");
        let source=gltf::binary::Glb::from_slice(optical)?;let(_,_,view)=crate::scene_asset::reopen_editable_glb_document(optical,&source.json,source.bin.as_deref().unwrap(),None,&mut b,&c)?;
        let field=&view["materialPointerClips"][0]["materialTracks"][0];assert_eq!(field["path"],"/materials/0/pbrMetallicRoughness/baseColorFactor");
        let original_times:Vec<f32>=serde_json::from_value(field["times"].clone())?;
        let original_rgba=rows(&field["samples"])?.iter().map(|r|serde_json::from_value::<Vec<f32>>(r.clone()).map_err(Into::into)).collect::<Result<Vec<_>>>()?.into_iter().flatten().collect::<Vec<_>>();
        fn add(j:&mut Value,bin:&mut Vec<u8>,v:&[f32],width:usize,kind:&str,time:bool)->usize{
            let start=bin.len();for &v in v{bin.extend(v.to_le_bytes());}let view=j["bufferViews"].as_array().unwrap().len();j["bufferViews"].as_array_mut().unwrap().push(json!({"buffer":0,"byteOffset":start,"byteLength":bin.len()-start}));
            let i=j["accessors"].as_array().unwrap().len();let mut a=json!({"bufferView":view,"componentType":5126,"count":v.len()/width,"type":kind});if time{a["min"]=json!([v[0]]);a["max"]=json!([v[v.len()-1]]);}j["accessors"].as_array_mut().unwrap().push(a);i
        }
        let t=add(&mut j,&mut bin,&original_times,1,"SCALAR",true);let rgba=add(&mut j,&mut bin,&original_rgba,4,"VEC4",false);
        let clock=add(&mut j,&mut bin,&[0.,3.],1,"SCALAR",true);let rotation=QID.into_iter().chain(qstep([1.,0.,0.],0.04)).map(|v|v as f32).collect::<Vec<_>>();let q=add(&mut j,&mut bin,&rotation,4,"VEC4",false);
        let pointer=json!({"sampler":0,"target":{"path":"pointer","extensions":{"KHR_animation_pointer":{"pointer":field["path"]}}}});
        j["extensionsUsed"]=json!(["KHR_animation_pointer"]);j["animations"]=json!([{"name":"Original appearance only","samplers":[{"input":t,"output":rgba,"interpolation":"LINEAR"}],"channels":[pointer.clone()]},
            {"name":"Exact source appearance and tip","samplers":[{"input":t,"output":rgba,"interpolation":"LINEAR"},{"input":clock,"output":q,"interpolation":"LINEAR"}],"channels":[pointer,{"sampler":1,"target":{"node":1,"path":"rotation"}}]}]);j["buffers"][0]["byteLength"]=json!(bin.len());
        let raw=crate::owned_codec::pack_glb(&j,&bin,&mut b,&c)?;let glb=gltf::binary::Glb::from_slice(&raw)?;let source_bin=glb.bin.as_deref().unwrap();let(doc,meta,view)=crate::scene_asset::reopen_editable_glb_document(&raw,&glb.json,source_bin,None,&mut b,&c)?;
        assert_eq!(doc.animations().len(),1);assert_eq!(original_scene::core_ordinals(&doc,&meta,&view)?,json!([{"ordinal":1,"coreOrdinal":0}]));
        let rig=Rig::read(&doc,&meta,source_bin,&mut b,&c)?;let contexts=direct_joint_contexts(&rig,&doc);let tip=rows(&contexts)?.iter().find(|r|r["joint"]["joint"]=="tip").unwrap();
        let source_sha=format!("{:x}",Sha256::digest(&raw));let digest=crate::operative::digest("e04-actual-direct-rig-contexts/1",&contexts)?;
        let pin=json!({"profile":"K06","namespace":"signed-motion","revision":"a".repeat(64),"sha256":"b".repeat(64),"manifestChunk":"c".repeat(64)});
        let k06=json!({"schema":SIGNED_K06_MOTION,"sourceSha256":source_sha,"rigDigest":digest,"frames":7,"fps":2,"loop":false,"pins":[pin],
            "tracks":[{"kind":"rotation","node":tip["node"],"joint":tip["joint"],"domain":{"quantity":"joint-local-quaternion","joint":"tip","parent":"root","restQuaternion":QID},
                "source":pin,"system":"observed-turn","frame":"body","units":"unit-quaternion-xyzw","samples":[QID,QID,qstep([0.,1.,0.],0.02),qstep([0.,1.,0.],0.03),QID,QID,QID]}]});
        let (knowledge,_)=produce_signed_k06(&raw,&k06,7,2,false,&mut b,&c)?;
        for ordinal in [0,1]{let (donor,_)=original_scene::produce(&raw,Some(ordinal),7,2,false,&mut b,&c)?;let donor_glb=gltf::binary::Glb::from_slice(&donor)?;let(_,_,source_view)=crate::scene_asset::reopen_editable_glb_document(&donor,&donor_glb.json,donor_glb.bin.as_deref().unwrap(),None,&mut b,&c)?;
            let (combined,proof)=motion_composition::compose(&raw,&donor,&knowledge,7,2,false,&mut b,&c)?;
            let result=gltf::binary::Glb::from_slice(&combined)?;let final_bin=result.bin.as_deref().unwrap();let(_,actual,final_view)=crate::scene_asset::reopen_editable_glb_document(&combined,&result.json,final_bin,None,&mut b,&c)?;
            assert_eq!(proof["retainedIndependentOpticalTracks"],1);assert_eq!(proof["actualKnowledgeContribution"],true);assert_eq!(proof["finalTracks"],2);assert_eq!(actual["animations"][0],meta["animations"][0]);assert_eq!(actual["animations"][1],meta["animations"][1]);assert!(final_bin.starts_with(source_bin));
            assert_eq!(final_view["materialPointerClips"][2]["materialTracks"],source_view["materialPointerClips"][2]["materialTracks"]);
        }
        let(_,retargeted)=retarget::produce(&base,&raw,Some(1),7,2,false,&mut b,&c)?;
        assert_eq!(retargeted["motion"]["originalClipOrdinal"],1);assert!(rows(&retargeted["motion"]["unresolvedOriginalChannels"])?.iter().any(|row|row["pointer"]==field["path"]));
        assert!(retarget::produce(&base,&raw,Some(0),7,2,false,&mut b,&c).is_err());Ok(())
    }
    #[test]fn ordinary_same_scene_plus_signed_motion_preserves_cubic_nonjoint_ancestor_and_overlapping_joint()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<29,1<<34);let base=original()?;let glb=gltf::binary::Glb::from_slice(&base)?;let bin=glb.bin.as_deref().unwrap();let mut j:Value=serde_json::from_slice(&glb.json)?;
        // Identity ancestor surrounds the actual bound mesh and both joints;
        // its authored translation is a legitimate non-skin scene channel.
        j["nodes"].as_array_mut().unwrap().push(json!({"name":"scene ancestor","children":[0,2]}));j["scenes"][0]["nodes"]=json!([3]);
        let model=crate::owned_codec::pack_glb(&j,bin,&mut b,&c)?;let glb=gltf::binary::Glb::from_slice(&model)?;let bin=glb.bin.as_deref().unwrap();
        let (doc,j,_)=crate::scene_asset::reopen_editable_glb_document(&model,&glb.json,bin,None,&mut b,&c)?;let rig=Rig::read(&doc,&j,bin,&mut b,&c)?;
        let ancestor=Track{node:3,path:"translation",width:3,times:vec![0.,0.23,1.],values:vec![0.,0.,0.,0.,0.,0.,1.,0.2,0.,0.1,0.,0.,0.25,0.12,0.,0.1,-0.2,0.,0.1,0.,0.,0.,0.,0.,0.,0.,0.]};
        let tip=Track{node:1,path:"rotation",width:4,times:vec![0.,0.23,1.],values:QID.into_iter().chain(qstep([1.,0.,0.],0.04)).chain(QID).map(|v|v as f32).collect()};
        let authored=append_tracks_named_modes(&model,&doc,&j,bin,&rig,vec![ancestor.clone(),tip],&BTreeSet::from([(1,"rotation")]),&BTreeSet::from([(3,"translation")]),&mut b,&c,|_,_,_,_|Ok(()),"Original scene")?;
        let glb=gltf::binary::Glb::from_slice(&authored)?;let before_bin=glb.bin.as_deref().unwrap();let (doc,meta,_)=crate::scene_asset::reopen_editable_glb_document(&authored,&glb.json,before_bin,None,&mut b,&c)?;let rig=Rig::read(&doc,&meta,before_bin,&mut b,&c)?;
        let (donor,source_proof)=original_scene::produce(&authored,Some(0),3,2,false,&mut b,&c)?;
        assert_eq!(source_proof["motion"]["transferredChannels"].as_array().unwrap().len(),2);
        let contexts=direct_joint_contexts(&rig,&doc);let tip=rows(&contexts)?.iter().find(|r|r["joint"]["joint"]=="tip").unwrap();let source_sha=format!("{:x}",Sha256::digest(&authored));let digest=crate::operative::digest("e04-actual-direct-rig-contexts/1",&contexts)?;
        let source=json!({"profile":"K06","namespace":"signed-motion","revision":"a".repeat(64),"sha256":"b".repeat(64),"manifestChunk":"c".repeat(64)});
        let k06=json!({"schema":SIGNED_K06_MOTION,"sourceSha256":source_sha,"rigDigest":digest,"frames":3,"fps":2,"loop":false,"pins":[source],
            "tracks":[{"kind":"rotation","node":tip["node"],"joint":tip["joint"],"domain":{"quantity":"joint-local-quaternion","joint":"tip","parent":"root","restQuaternion":QID},"source":source,"system":"observed-turn","frame":"body","units":"unit-quaternion-xyzw","samples":[QID,qstep([0.,1.,0.],0.03),QID]}]});
        let (knowledge,_)=produce_signed_k06(&authored,&k06,3,2,false,&mut b,&c)?;let (combined,proof)=motion_composition::compose(&authored,&donor,&knowledge,3,2,false,&mut b,&c)?;
        let final_glb=gltf::binary::Glb::from_slice(&combined)?;let final_bin=final_glb.bin.as_deref().unwrap();let (final_doc,final_meta,_)=crate::scene_asset::reopen_editable_glb_document(&combined,&final_glb.json,final_bin,None,&mut b,&c)?;
        assert_eq!(proof["overlappingTracks"],1);assert_eq!(proof["distinctTracks"],1);assert_eq!(proof["retainedCubicSceneTracks"],1);assert_eq!(proof["retainedCubicMorphTracks"],0);assert!(proof["actualCheckedStaticSkinEventAndMidpointSamples"].as_u64().unwrap()>3);
        assert_eq!(final_doc.animations().len(),2);assert_eq!(final_meta["animations"][0],meta["animations"][0]);assert_eq!(final_meta["nodes"],meta["nodes"]);assert!(final_bin.starts_with(before_bin));
        let channel=final_doc.animations().last().unwrap().channels().find(|v|v.target().node().index()==3).unwrap();assert_eq!(channel.sampler().interpolation(),gltf::animation::Interpolation::CubicSpline);
        let reader=channel.reader(|_|Some(final_bin));assert_eq!(reader.read_inputs().unwrap().collect::<Vec<_>>(),ancestor.times);let values=match reader.read_outputs().unwrap(){gltf::animation::util::ReadOutputs::Translations(v)=>v.flatten().collect::<Vec<_>>(),_=>panic!("actual ancestor translation")};assert_eq!(values,ancestor.values);
        Ok(())
    }
    #[test]fn composed_overlapping_continuous_events_survive_portable_reopening()->Result<()>{
        let signal=AtomicBool::new(false);let raw=original()?;let mut b=Numeric::new(1<<29,1<<34);
        let glb=gltf::binary::Glb::from_slice(&raw)?;let bin=glb.bin.as_deref().unwrap();
        let(doc,j,_)=crate::scene_asset::reopen_editable_glb_document(&raw,&glb.json,bin,None,&mut b,&signal)?;
        let rig=Rig::read(&doc,&j,bin,&mut b,&signal)?;
        let node=doc.nodes().find(|n|n.name()==Some("root")).unwrap().index();
        let rest=rig.animated[node].unwrap().translation.map(|v|v as f32);
        let linear=BTreeSet::from([(node,"translation")]);
        let track=|times:Vec<f32>,axis:usize,amount:f32|{let mut peak=rest;peak[axis]+=amount;
            Track{node,path:"translation",width:3,times,values:rest.into_iter().chain(peak).chain(rest).collect()}};
        let donor=append_tracks_checked(&raw,&doc,&j,bin,&rig,vec![track(vec![0.,0.125,0.25],0,0.125)],&linear,&mut b,&signal,|_,_,_,_|Ok(()))?;
        let knowledge=append_tracks_checked(&raw,&doc,&j,bin,&rig,vec![track(vec![0.,0.375,0.5],1,0.125)],&linear,&mut b,&signal,|_,_,_,_|Ok(()))?;
        let (output,proof)=motion_composition::compose(&raw,&donor,&knowledge,3,2,false,&mut b,&signal)?;
        assert_eq!(proof["overlappingTracks"],1);
        assert!(proof["actualCheckedStaticSkinEventAndMidpointSamples"].as_u64().unwrap_or(0)>3);
        let actual=gltf::binary::Glb::from_slice(&output)?;let actual_bin=actual.bin.as_deref().unwrap();
        assert!(actual_bin.starts_with(bin));
        let(doc,meta,_)=crate::scene_asset::reopen_editable_glb_document(&output,&actual.json,actual_bin,None,&mut b,&signal)?;
        assert_eq!(meta["skins"],j["skins"]);assert_eq!(meta["materials"],j["materials"]);
        assert_eq!(doc.animations().len(),1);
        let channel=doc.animations().last().unwrap().channels().next().unwrap();
        assert_eq!(channel.sampler().interpolation(),gltf::animation::Interpolation::Linear);
        let reader=channel.reader(|_|Some(actual_bin));
        assert_eq!(reader.read_inputs().unwrap().collect::<Vec<_>>(),vec![0.,0.125,0.25,0.375,0.5,1.]);
        let values=match reader.read_outputs().unwrap(){gltf::animation::util::ReadOutputs::Translations(v)=>v.collect::<Vec<_>>(),_=>panic!("expected composed translation")};
        let mut donor_peak=rest;donor_peak[0]+=0.125;let mut both_peak=rest;both_peak[1]+=0.125;
        // The first donor event and the later independently supplied event
        // both survive the 2 fps picture clock in the actual portable lane.
        assert!((values[1][0]-donor_peak[0]).abs()<1e-6);
        assert!((values[3][1]-both_peak[1]).abs()<1e-6);
        Ok(())
    }
    #[test]fn mixed_discrete_and_continuous_motion_reopens_without_frame_quantization()->Result<()>{
        let signal=AtomicBool::new(false);let raw=original()?;let mut b=Numeric::new(1<<28,1<<32);
        let glb=gltf::binary::Glb::from_slice(&raw)?;let bin=glb.bin.as_deref().unwrap();
        let(doc,j,_)=crate::scene_asset::reopen_editable_glb_document(&raw,&glb.json,bin,None,&mut b,&signal)?;
        let rig=Rig::read(&doc,&j,bin,&mut b,&signal)?;
        let node=doc.nodes().find(|n|n.name()==Some("root")).unwrap().index();
        let rest=rig.animated[node].unwrap().translation.map(|v|v as f32);
        let linear=BTreeSet::from([(node,"translation")]);
        let mut peak=rest;peak[0]+=0.31;
        let moving=Track{node,path:"translation",width:3,times:vec![0.,0.27,1.],values:rest.into_iter().chain(peak).chain(rest).collect()};
        let mut held=rest;held[1]+=0.15;let jump=0.413f32;
        let steps=Track{node,path:"translation",width:3,times:vec![0.,jump,0.89,1.],values:rest.into_iter().chain(held).chain(rest).chain(rest).collect()};
        let donor=append_tracks_checked(&raw,&doc,&j,bin,&rig,vec![moving.clone()],&linear,&mut b,&signal,|_,_,_,_|Ok(()))?;
        let selected=append_tracks_checked(&raw,&doc,&j,bin,&rig,vec![steps.clone()],&BTreeSet::new(),&mut b,&signal,|_,_,_,_|Ok(()))?;
        let(output,proof)=motion_composition::compose(&raw,&donor,&selected,3,2,false,&mut b,&signal)?;
        let reopened=gltf::binary::Glb::from_slice(&output)?;let actual_bin=reopened.bin.as_deref().unwrap();
        assert!(actual_bin.starts_with(bin));
        let(actual,meta,_)=crate::scene_asset::reopen_editable_glb_document(&output,&reopened.json,actual_bin,None,&mut b,&signal)?;
        assert_eq!(meta["skins"],j["skins"]);assert_eq!(meta["materials"],j["materials"]);
        let channel=actual.animations().last().unwrap().channels().next().unwrap();
        assert_eq!(channel.sampler().interpolation(),gltf::animation::Interpolation::Linear);
        let reader=channel.reader(|_|Some(actual_bin));let times=reader.read_inputs().unwrap().collect::<Vec<_>>();
        let values=match reader.read_outputs().unwrap(){gltf::animation::util::ReadOutputs::Translations(v)=>v.flatten().collect::<Vec<_>>(),_=>panic!("translation required")};
        let before=f32::from_bits(jump.to_bits()-1);
        assert!(times.contains(&before)&&times.contains(&jump));assert_eq!(proof["actualContinuousCompoundTrajectoryChecks"][0]["portableStepBridges"],2);
        let exact=|t:f64|->Result<[f32;3]>{let a=crate::scene_asset::sample_portable_pose(&moving.times,&moving.values,3,false,true,t)?;
            let z=crate::scene_asset::sample_portable_pose(&steps.times,&steps.values,3,false,false,t)?;Ok(std::array::from_fn(|i|a[i]+z[i]-rest[i]))};
        let mut maximum=0f32;
        for t in (0..409).map(|i|(i as f64+0.371)/409.).chain([f64::from(before),f64::from(jump)]){
            let observed=crate::scene_asset::sample_portable_pose(&times,&values,3,false,true,t)?;
            let expected=exact(t)?;for i in 0..3{maximum=maximum.max((observed[i]-expected[i]).abs());}
        }
        assert!(maximum<=2e-6,"held-out actual reopened motion error {maximum}");
        eprintln!("mixed independent reopened GLB: 411 held-out/event samples, max error={maximum}, {} portable keys",times.len());
        Ok(())
    }
    #[test]fn independent_constant_discrete_motion_preserves_native_continuous_travel()->Result<()>{
        let signal=AtomicBool::new(false);let raw=original()?;let mut b=Numeric::new(1<<28,1<<32);
        let glb=gltf::binary::Glb::from_slice(&raw)?;let bin=glb.bin.as_deref().unwrap();
        let(doc,j,_)=crate::scene_asset::reopen_editable_glb_document(&raw,&glb.json,bin,None,&mut b,&signal)?;
        let rig=Rig::read(&doc,&j,bin,&mut b,&signal)?;
        let node=doc.nodes().find(|n|n.name()==Some("root")).unwrap().index();
        let rest=rig.animated[node].unwrap().translation.map(|v|v as f32);
        let mut peak=rest;peak[0]+=0.31;
        let moving=Track{node,path:"translation",width:3,times:vec![0.,0.27,1.],values:rest.into_iter().chain(peak).chain(rest).collect()};
        let mut hold=rest;hold[1]+=0.19;
        let held=Track{node,path:"translation",width:3,times:vec![0.,0.61,1.],values:hold.into_iter().chain(hold).chain(hold).collect()};
        let donor=append_tracks_checked(&raw,&doc,&j,bin,&rig,vec![moving.clone()],&BTreeSet::from([(node,"translation")]),&mut b,&signal,|_,_,_,_|Ok(()))?;
        let knowledge=append_tracks(&raw,&doc,&j,bin,&rig,vec![held],&mut b,&signal)?;
        let(output,proof)=motion_composition::compose(&raw,&donor,&knowledge,3,2,false,&mut b,&signal)?;
        assert_eq!(proof["actualKnowledgeContribution"],true);
        let glb=gltf::binary::Glb::from_slice(&output)?;let bytes=glb.bin.as_deref().unwrap();
        let(actual,meta,_)=crate::scene_asset::reopen_editable_glb_document(&output,&glb.json,bytes,None,&mut b,&signal)?;
        assert!(bytes.starts_with(bin));assert_eq!(meta["skins"],j["skins"]);assert_eq!(meta["meshes"],j["meshes"]);
        let channel=actual.animations().last().unwrap().channels().next().unwrap();
        assert_eq!(channel.sampler().interpolation(),gltf::animation::Interpolation::Linear);
        let reader=channel.reader(|_|Some(bytes));let time=reader.read_inputs().unwrap().collect::<Vec<_>>();
        let Some(gltf::animation::util::ReadOutputs::Translations(values))=reader.read_outputs()else{panic!("actual continuous travel")};
        let values=values.flatten().collect::<Vec<_>>();assert!(time.contains(&0.27)&&time.contains(&0.61));
        for n in 0..103{
            let t=(n as f64+0.382)/103.;
            let expected=crate::scene_asset::sample_portable_pose(&moving.times,&moving.values,3,false,true,t)?;
            let found=crate::scene_asset::sample_portable_pose(&time,&values,3,false,true,t)?;
            assert!((found[0]-expected[0]).abs()<2e-6&&((found[1]-expected[1])-0.19).abs()<2e-6);
        }Ok(())
    }
    #[test]fn nonlinear_independent_glb_motion_laws_reopen_with_qualified_subframe_trajectories()->Result<()>{
        let signal=AtomicBool::new(false);let raw=original()?;let mut b=Numeric::new(1<<29,1<<34);
        let glb=gltf::binary::Glb::from_slice(&raw)?;let bin=glb.bin.as_deref().unwrap();
        let(doc,j,_)=crate::scene_asset::reopen_editable_glb_document(&raw,&glb.json,bin,None,&mut b,&signal)?;
        let rig=Rig::read(&doc,&j,bin,&mut b,&signal)?;
        let node=doc.nodes().find(|n|n.name()==Some("root")).unwrap().index();
        let rest=rig.animated[node].unwrap();
        let track=|axis:Vec3,angles:[f64;3],times:Vec<f32>|Track{node,path:"rotation",width:4,times,
            values:angles.into_iter().flat_map(|angle|qmul(qstep(axis,angle),rest.rotation).map(|v|v as f32)).collect()};
        let scale_track=|factors:[[f64;3];3],times:Vec<f32>|Track{node,path:"scale",width:3,times,
            values:factors.into_iter().flat_map(|v|std::array::from_fn::<f32,3,_>(|i|(v[i]*rest.scale[i])as f32)).collect()};
        let a=vec![track([1.,0.,0.],[0.02,0.43,-0.09],vec![0.,0.23,1.]),
            scale_track([[1.,1.,1.],[1.16,0.92,1.08],[1.,1.05,1.]],vec![0.,0.31,1.])];
        let k=vec![track([0.,1.,0.],[-0.06,0.37,0.12],vec![0.,0.69,1.]),
            scale_track([[1.1,1.,1.],[0.96,1.12,1.02],[1.04,1.,0.97]],vec![0.,0.57,1.])];
        let linear=BTreeSet::from([(node,"rotation"),(node,"scale")]);
        let donor=append_tracks_checked(&raw,&doc,&j,bin,&rig,a.clone(),&linear,&mut b,&signal,|_,_,_,_|Ok(()))?;
        let knowledge=append_tracks_checked(&raw,&doc,&j,bin,&rig,k.clone(),&linear,&mut b,&signal,|_,_,_,_|Ok(()))?;
        let (output,proof)=motion_composition::compose(&raw,&donor,&knowledge,3,2,false,&mut b,&signal)?;
        let witness=rows(&proof["actualContinuousCompoundTrajectoryChecks"])?;
        assert_eq!(witness.len(),2);
        assert!(witness.iter().all(|v|v["addedSubframeKnots"].as_u64().unwrap_or(0)>0&&v["independentTrajectoryProbes"].as_u64().unwrap_or(0)>0));
        let out=gltf::binary::Glb::from_slice(&output)?;let bytes=out.bin.as_deref().unwrap();
        let(actual,meta,_)=crate::scene_asset::reopen_editable_glb_document(&output,&out.json,bytes,None,&mut b,&signal)?;
        assert!(bytes.starts_with(bin));assert_eq!(meta["skins"],j["skins"]);assert_eq!(meta["meshes"],j["meshes"]);
        assert_eq!(meta["nodes"],j["nodes"]);assert_eq!(meta["materials"],j["materials"]);assert_eq!(actual.animations().len(),1);
        let clip=actual.animations().last().unwrap();assert_eq!(clip.channels().count(),2);
        let mut count=0usize;
        for channel in clip.channels(){
            let rotation=channel.target().property()==gltf::animation::Property::Rotation;
            let source=usize::from(!rotation);let width=a[source].width;
            assert_eq!(channel.sampler().interpolation(),gltf::animation::Interpolation::Linear);
            let reader=channel.reader(|_|Some(bytes));let time=reader.read_inputs().unwrap().collect::<Vec<_>>();
            let values=match reader.read_outputs().unwrap(){
                gltf::animation::util::ReadOutputs::Rotations(v)=>v.into_f32().flatten().collect::<Vec<_>>(),
                gltf::animation::util::ReadOutputs::Scales(v)=>v.flatten().collect::<Vec<_>>(),
                _=>panic!("actual composed nonlinear track")
            };
            assert!(a[source].times.iter().chain(&k[source].times).all(|t|time.contains(t)));
            // Evaluate the serialized derivative with the actual retained
            // scene sampler, comparing held-out times to independent source
            // transformations (not just JSON keys or receipt labels).
            for i in 0..257{
                let t=(i as f64+0.3819660112501051)/257.;
                let sample=|track:&Track|crate::scene_asset::sample_portable_pose(&track.times,&track.values,width,rotation,true,t);
                let x=sample(&a[source])?;let y=sample(&k[source])?;
                let actual=crate::scene_asset::sample_portable_pose(&time,&values,width,rotation,true,t)?;
                if rotation{
                    let r=rest.rotation;let inverse=[-r[0],-r[1],-r[2],r[3]];
                    let expected=qnormalize(qmul(qmul(qnormalize(std::array::from_fn(|i|f64::from(y[i])))?,inverse),
                        qnormalize(std::array::from_fn(|i|f64::from(x[i])))?))?;
                    let actual=qnormalize(std::array::from_fn(|i|f64::from(actual[i])))?;
                    let distance=expected.iter().zip(actual).map(|(x,y)|(x-y)*(x-y)).sum::<f64>()
                        .min(expected.iter().zip(actual).map(|(x,y)|(x+y)*(x+y)).sum::<f64>()).sqrt();
                    assert!(distance<2e-5);
                }else{for n in 0..width{
                    let expected=f64::from(x[n])*f64::from(y[n])/rest.scale[n];
                    assert!((f64::from(actual[n])-expected).abs()/expected.abs()<2e-5);
                }}
                count+=1;
            }
        }
        assert_eq!(count,514);
        Ok(())
    }
    #[test]fn authored_e03_local_keys_reopen_actual_skin_and_exact_samples()->Result<()>{
        let raw=original()?;let cancelled=AtomicBool::new(false);
        let glb=gltf::binary::Glb::from_slice(&raw)?;let bin=glb.bin.as_deref().unwrap();
        let mut b=Numeric::new(1<<28,1<<34);
        let(doc,j,_)=crate::scene_asset::reopen_editable_glb_document(&raw,&glb.json,bin,None,&mut b,&cancelled)?;
        let rig=Rig::read(&doc,&j,bin,&mut b,&cancelled)?;
        let contexts=direct_joint_contexts(&rig,&doc);
        let node=rows(&contexts)?.iter().find(|r|r["joint"]["joint"]=="root").unwrap()["node"].clone();
        let turn=qstep([0.,1.,0.],0.1);
        let plan=json!({"schema":AUTHORED_E03_KEYS,"sourceSha256":format!("{:x}",Sha256::digest(&raw)),
            "rigDigest":crate::operative::digest("e04-actual-direct-rig-contexts/1",&contexts)?,"frames":3,"fps":2,
            "tracks":[{"node":node,"keys":[{"frame":0,"rotation":QID},{"frame":2,"rotation":turn}]}]});
        let (output,witness)=authored_pose_keys(&raw,&plan,3,2,false,&mut b,&cancelled)?;
        assert_eq!(witness["motion"]["actualCheckedSkinSamples"],3);
        assert_eq!(witness["motion"]["explicitKeyframes"],true);
        let actual=gltf::binary::Glb::from_slice(&output)?;let actual_bin=actual.bin.as_deref().unwrap();
        assert!(actual_bin.starts_with(bin));
        let document=gltf::Gltf::from_slice(&output)?.document;
        let clip=document.animations().last().unwrap();assert_eq!(clip.name(),Some("Asterion E03 authored local keyframes"));
        let ch=clip.channels().next().unwrap();
        let reader=ch.reader(|_|Some(actual_bin));
        assert_eq!(reader.read_inputs().unwrap().collect::<Vec<_>>(),vec![0.,0.5,1.]);
        let values=match reader.read_outputs().unwrap(){gltf::animation::util::ReadOutputs::Rotations(v)=>v.into_f32().collect::<Vec<_>>(),_=>panic!("expected authored local rotation")};
        assert_eq!(values.len(),3);assert_ne!(values.first(),values.last());
        let mut bad=plan.clone();bad["rigDigest"]=json!("0".repeat(64));
        assert!(authored_pose_keys(&raw,&bad,3,2,false,&mut b,&cancelled).is_err());
        assert!(authored_pose_keys(&raw,&plan,3,2,true,&mut b,&cancelled).is_err());
        Ok(())
    }
    fn original()->Result<Vec<u8>>{
        let root=reconstruct([1.,2.,0.],[0.,0.,2f64.sqrt()/2.,2f64.sqrt()/2.],[1.5,0.8,1.]);
        let child=mul(root,reconstruct([1.,0.,0.],[0.,0.,0.,1.],[1.,1.2,1.]));
        let binds=[inverse(child)?,inverse(root)?];let mut bytes=Vec::new();let mut views=Vec::new();let mut access=Vec::new();
        fn append(bytes:&mut Vec<u8>,views:&mut Vec<Value>,access:&mut Vec<Value>,raw:Vec<u8>,kind:&str,component:u32,n:usize,bounds:Option<Value>)->usize{
            let start=bytes.len();bytes.extend(raw);while bytes.len()%4!=0{bytes.push(0);}let view=views.len();views.push(json!({"buffer":0,"byteOffset":start,"byteLength":bytes.len()-start}));
            let i=access.len();let mut a=json!({"bufferView":view,"componentType":component,"count":n,"type":kind});if let Some(v)=bounds{a["min"]=v[0].clone();a["max"]=v[1].clone();}access.push(a);i
        }
        let positions=[0f32,0.,0.,1.,0.,0.,0.,1.,0.];let pos=append(&mut bytes,&mut views,&mut access,positions.into_iter().flat_map(f32::to_le_bytes).collect(),"VEC3",5126,3,Some(json!([[0,0,0],[1,1,0]])));
        let normal=append(&mut bytes,&mut views,&mut access,[0f32,0.,1.,0.,0.,1.,0.,0.,1.].into_iter().flat_map(f32::to_le_bytes).collect(),"VEC3",5126,3,None);
        let joints=append(&mut bytes,&mut views,&mut access,[0u16,1,0,0,0,1,0,0,0,1,0,0].into_iter().flat_map(u16::to_le_bytes).collect(),"VEC4",5123,3,None);
        let weights=append(&mut bytes,&mut views,&mut access,[0.6f32,0.4,0.,0.,1.,0.,0.,0.,0.,1.,0.,0.].into_iter().flat_map(f32::to_le_bytes).collect(),"VEC4",5126,3,None);
        let index=append(&mut bytes,&mut views,&mut access,[0u32,1,2].into_iter().flat_map(u32::to_le_bytes).collect(),"SCALAR",5125,3,None);
        let inverse=append(&mut bytes,&mut views,&mut access,binds.iter().flat_map(|m|(0..4).flat_map(move|c|(0..4).flat_map(move|r|(m[r][c]as f32).to_le_bytes()))).collect(),"MAT4",5126,2,None);
        let primitive=|material:usize|json!({"attributes":{"POSITION":pos,"NORMAL":normal,"JOINTS_0":joints,"WEIGHTS_0":weights},"indices":index,"material":material,"mode":4});
        let j=json!({"asset":{"version":"2.0"},"scene":0,"scenes":[{"nodes":[0,2]}],"nodes":[{"mesh":0,"skin":0},{"name":"tip","translation":[1.,0.,0.],"scale":[1.,1.2,1.]},{"name":"root","children":[1],"translation":[1.,2.,0.],"rotation":[0.,0.,2f64.sqrt()/2.,2f64.sqrt()/2.],"scale":[1.5,0.8,1.]}],
            "meshes":[{"primitives":[primitive(0),primitive(1)]}],"skins":[{"joints":[1,2],"inverseBindMatrices":inverse}],"materials":[{"pbrMetallicRoughness":{"baseColorFactor":[0.8,0.2,0.1,1.],"metallicFactor":0.6}},{"pbrMetallicRoughness":{"baseColorFactor":[0.1,0.4,0.7,1.]}}],
            "accessors":access,"bufferViews":views,"buffers":[{"byteLength":bytes.len()}]});
        let mut header=serde_json::to_vec(&j)?;while header.len()%4!=0{header.push(b' ');}let total=28+header.len()+bytes.len();let mut out=Vec::new();
        for v in [0x46546c67u32,2,total as u32,header.len()as u32,0x4e4f534a]{out.extend_from_slice(&v.to_le_bytes());}out.extend(header);out.extend_from_slice(&(bytes.len()as u32).to_le_bytes());out.extend_from_slice(&0x004e4942u32.to_le_bytes());out.extend(bytes);Ok(out)
    }
    #[test]fn composed_dynamic_morph_validates_actual_skinned_faces_and_rejects_new_collapse()->Result<()>{
        let c=AtomicBool::new(false);let raw=original()?;let glb=gltf::binary::Glb::from_slice(&raw)?;
        let mut j:Value=serde_json::from_slice(&glb.json)?;let mut bin=glb.bin.as_deref().unwrap().to_vec();
        // Both actual joints have exact non-singular identity bind maps;
        // mixed influences are retained so the actual renderer skins the
        // same morphing positions rather than using a standalone array.
        j["nodes"][1]=json!({"name":"tip"});j["nodes"][2]=json!({"name":"root","children":[1]});
        let accessor=j["skins"][0]["inverseBindMatrices"].as_u64().unwrap()as usize;
        let view=j["accessors"][accessor]["bufferView"].as_u64().unwrap()as usize;
        let offset=j["bufferViews"][view]["byteOffset"].as_u64().unwrap()as usize;
        for matrix in 0..2{for column in 0..4{for row in 0..4{
            let start=offset+matrix*64+(column*4+row)*4;
            bin[start..start+4].copy_from_slice(&(if column==row{1f32}else{0f32}).to_le_bytes());
        }}}
        let start=bin.len();for v in [0f32,0.,0.,-1.,0.,0.,0.,0.,0.]{bin.extend(v.to_le_bytes());}
        let view=j["bufferViews"].as_array().unwrap().len();j["bufferViews"].as_array_mut().unwrap().push(json!({"buffer":0,"byteOffset":start,"byteLength":36}));
        let accessor=j["accessors"].as_array().unwrap().len();j["accessors"].as_array_mut().unwrap().push(json!({"bufferView":view,"componentType":5126,"count":3,"type":"VEC3","min":[-1,0,0],"max":[0,0,0]}));
        for primitive in j["meshes"][0]["primitives"].as_array_mut().unwrap(){primitive["targets"]=json!([{"POSITION":accessor}]);}
        j["meshes"][0]["weights"]=json!([0.]);j["buffers"][0]["byteLength"]=json!(bin.len());
        let mut b=Numeric::new(1<<28,1<<32);let receiver=crate::owned_codec::pack_glb(&j,&bin,&mut b,&c)?;
        let glb=gltf::binary::Glb::from_slice(&receiver)?;let bin=glb.bin.as_deref().unwrap();
        let(doc,meta,_)=crate::scene_asset::reopen_editable_glb_document(&receiver,&glb.json,bin,None,&mut b,&c)?;
        let rig=Rig::read(&doc,&meta,bin,&mut b,&c)?;
        let make=|middle|Track{node:0,path:"weights",width:1,times:vec![0.,0.5,1.],values:vec![0.,middle,0.]};
        let linear=BTreeSet::from([(0,"weights")]);
        let donor=append_tracks_checked(&receiver,&doc,&meta,bin,&rig,vec![make(0.)],&linear,&mut b,&c,|_,_,_,_|Ok(()))?;
        let good=append_tracks_checked(&receiver,&doc,&meta,bin,&rig,vec![make(0.2)],&linear,&mut b,&c,|_,_,_,_|Ok(()))?;
        let bad=append_tracks_checked(&receiver,&doc,&meta,bin,&rig,vec![make(1.)],&linear,&mut b,&c,|_,_,_,_|Ok(()))?;
        let(output,report)=motion_composition::compose(&receiver,&donor,&good,3,2,false,&mut b,&c)?;
        let witness=&report["actualDynamicMorphSampledGeometryChecks"];
        assert_eq!(witness["status"],"sampled-no-new-collapse");assert_eq!(witness["actualSampledPoses"],5);
        assert_eq!(witness["comparedOriginalFaceSamples"],10);assert!(witness["minimumCandidateToDonorFaceArea"].as_f64().unwrap()>0.79);
        let reopened=gltf::binary::Glb::from_slice(&output)?;assert!(reopened.bin.as_deref().unwrap().starts_with(bin));
        let error=motion_composition::compose(&receiver,&donor,&bad,3,2,false,&mut b,&c).expect_err("actual newly collapsed face must be rejected");
        assert!(error.to_string().contains("newly collapses actual morph/skin surface face"),"{error}");
        Ok(())
    }
    #[test]fn cubic_original_morph_retargets_and_composes_with_exact_portable_readback()->Result<()>{
        let c=AtomicBool::new(false);let raw=original()?;let glb=gltf::binary::Glb::from_slice(&raw)?;
        let mut j:Value=serde_json::from_slice(&glb.json)?;let mut bin=glb.bin.as_deref().unwrap().to_vec();
        let offset=bin.len();for v in [0f32,0.,0.,0.,0.,0.,0.,0.,0.2]{bin.extend(v.to_le_bytes());}
        let view=j["bufferViews"].as_array().unwrap().len();j["bufferViews"].as_array_mut().unwrap().push(json!({"buffer":0,"byteOffset":offset,"byteLength":36}));
        let accessor=j["accessors"].as_array().unwrap().len();j["accessors"].as_array_mut().unwrap().push(json!({"bufferView":view,"componentType":5126,"count":3,"type":"VEC3","min":[0,0,0],"max":[0,0,0.2]}));
        for p in j["meshes"][0]["primitives"].as_array_mut().unwrap(){p["targets"]=json!([{"POSITION":accessor}]);}
        j["meshes"][0]["weights"]=json!([0.1]);j["buffers"][0]["byteLength"]=json!(bin.len());
        let mut b=Numeric::new(1<<28,1<<34);let receiver=crate::owned_codec::pack_glb(&j,&bin,&mut b,&c)?;
        let glb=gltf::binary::Glb::from_slice(&receiver)?;let bin=glb.bin.as_deref().unwrap();let(doc,meta,_)=crate::scene_asset::reopen_editable_glb_document(&receiver,&glb.json,bin,None,&mut b,&c)?;let rig=Rig::read(&doc,&meta,bin,&mut b,&c)?;
        let authored=Track{node:0,path:"weights",width:1,times:vec![0.,0.4,1.],values:vec![0.05,0.1,0.5,0.15,0.25,-0.2,0.2,0.1,0.07]};let cubic=BTreeSet::from([(0,"weights")]);
        let source=append_tracks_named_modes(&receiver,&doc,&meta,bin,&rig,vec![authored.clone()],&BTreeSet::new(),&cubic,&mut b,&c,|_,_,_,_|Ok(()),"authored cubic morph")?;
        let(retargeted,report)=retarget::produce(&receiver,&source,Some(0),3,2,false,&mut b,&c)?;
        assert_eq!(report["motion"]["editableContinuity"]["cubicMorphTracks"],1);
        let g=gltf::binary::Glb::from_slice(&retargeted)?;let bytes=g.bin.as_deref().unwrap();let d=gltf::Gltf::from_slice(&retargeted)?.document;let ch=d.animations().last().unwrap().channels().next().unwrap();assert_eq!(ch.sampler().interpolation(),gltf::animation::Interpolation::CubicSpline);
        let read=ch.reader(|_|Some(bytes));let keys=read.read_inputs().unwrap().collect::<Vec<_>>();let vals=match read.read_outputs().unwrap(){gltf::animation::util::ReadOutputs::MorphTargetWeights(v)=>v.into_f32().collect::<Vec<_>>(),_=>panic!("actual cubic weight accessor")};
        assert_eq!(keys,authored.times);assert_eq!(vals,authored.values);
        let node=doc.nodes().find(|n|n.name()==Some("root")).unwrap().index();let rest=rig.animated[node].unwrap().translation.map(|v|v as f32);let mut peak=rest;peak[0]+=0.043;
        let travel=Track{node,path:"translation",width:3,times:vec![0.,0.5,1.],values:rest.into_iter().chain(peak).chain(rest).collect()};
        let selected=append_tracks_checked(&receiver,&doc,&meta,bin,&rig,vec![travel],&BTreeSet::from([(node,"translation")]),&mut b,&c,|_,_,_,_|Ok(()))?;
        let(distinct,proof)=motion_composition::compose(&receiver,&retargeted,&selected,3,2,false,&mut b,&c)?;assert_eq!(proof["retainedCubicMorphTracks"],1);
        let g=gltf::binary::Glb::from_slice(&distinct)?;assert!(g.bin.as_deref().unwrap().starts_with(bin));let actual=gltf::Gltf::from_slice(&distinct)?.document;
        let ch=actual.animations().last().unwrap().channels().find(|ch|ch.target().property()==gltf::animation::Property::MorphTargetWeights).unwrap();assert_eq!(ch.sampler().interpolation(),gltf::animation::Interpolation::CubicSpline);
        let read=ch.reader(|_|g.bin.as_deref());assert_eq!(read.read_inputs().unwrap().collect::<Vec<_>>(),keys);
        let values=match read.read_outputs().unwrap(){gltf::animation::util::ReadOutputs::MorphTargetWeights(v)=>v.into_f32().collect::<Vec<_>>(),_=>panic!("actual cubic morph accessor")};assert_eq!(values,vals);
        let added=Track{node:0,path:"weights",width:1,times:vec![0.,0.413,0.86,1.],values:vec![0.1,0.18,0.1,0.1]};
        let selected=append_tracks_checked(&receiver,&doc,&meta,bin,&rig,vec![added.clone()],&BTreeSet::new(),&mut b,&c,|_,_,_,_|Ok(()))?;
        let(compound,proof)=motion_composition::compose(&receiver,&retargeted,&selected,3,2,false,&mut b,&c)?;
        assert_eq!(proof["retainedCubicMorphTracks"],1);assert_eq!(proof["actualContinuousCompoundTrajectoryChecks"][0]["retainedCubicMorphLaw"],true);
        let g=gltf::binary::Glb::from_slice(&compound)?;let data=g.bin.as_deref().unwrap();let (d,actual_meta,_)=crate::scene_asset::reopen_editable_glb_document(&compound,&g.json,data,None,&mut b,&c)?;assert_eq!(actual_meta["meshes"],meta["meshes"]);assert_eq!(actual_meta["skins"],meta["skins"]);
        let channel=d.animations().last().unwrap().channels().next().unwrap();let r=channel.reader(|_|Some(data));let times=r.read_inputs().unwrap().collect::<Vec<_>>();let output=match r.read_outputs().unwrap(){gltf::animation::util::ReadOutputs::MorphTargetWeights(v)=>v.into_f32().collect::<Vec<_>>(),_=>panic!("actual compound cubic weights")};assert_eq!(channel.sampler().interpolation(),gltf::animation::Interpolation::CubicSpline);
        for k in 0..127{let t=(k as f64+0.381966)/127.;let a=crate::scene_asset::sample_portable_cubic_weights(&keys,&vals,1,t)?[0];let z=crate::scene_asset::sample_portable_pose(&added.times,&added.values,1,false,false,t)?[0];let actual=crate::scene_asset::sample_portable_cubic_weights(&times,&output,1,t)?[0];assert!((actual-(a+z-0.1)).abs()<2e-6);}
        Ok(())
    }
    #[test]fn mixed_original_morph_and_skeletal_curves_verify_combined_actual_deformation()->Result<()>{
        let cancel=AtomicBool::new(false);let raw=original()?;let glb=gltf::binary::Glb::from_slice(&raw)?;
        let mut j:Value=serde_json::from_slice(&glb.json)?;let mut bin=glb.bin.as_deref().unwrap().to_vec();
        let offset=bin.len();for v in [0f32,0.,0.,0.,0.,0.,0.,0.,0.2]{bin.extend(v.to_le_bytes());}
        let view=j["bufferViews"].as_array().unwrap().len();
        j["bufferViews"].as_array_mut().unwrap().push(json!({"buffer":0,"byteOffset":offset,"byteLength":36}));
        let accessor=j["accessors"].as_array().unwrap().len();
        j["accessors"].as_array_mut().unwrap().push(json!({"bufferView":view,"componentType":5126,"count":3,"type":"VEC3","min":[0,0,0],"max":[0,0,0.2]}));
        for primitive in j["meshes"][0]["primitives"].as_array_mut().unwrap(){primitive["targets"]=json!([{"POSITION":accessor}]);}
        j["meshes"][0]["weights"]=json!([0.1]);j["buffers"][0]["byteLength"]=json!(bin.len());
        let mut b=Numeric::new(1<<28,1<<29);let target=crate::owned_codec::pack_glb(&j,&bin,&mut b,&cancel)?;
        let target_glb=gltf::binary::Glb::from_slice(&target)?;let target_bin=target_glb.bin.as_deref().unwrap();
        let(doc,meta,_)=crate::scene_asset::reopen_editable_glb_document(&target,&target_glb.json,target_bin,None,&mut b,&cancel)?;
        let rig=Rig::read(&doc,&meta,target_bin,&mut b,&cancel)?;
        let mut q=vec![0.,0.,0.,1.];q.extend(qstep([1.,0.,0.],0.2).map(|v|v as f32));
        let rotation=Track{node:1,path:"rotation",times:vec![0.,1.],values:q,width:4};
        let morph=Track{node:0,path:"weights",times:vec![0.,1.],values:vec![0.1,0.4],width:1};
        let donor=append_tracks_checked(&target,&doc,&meta,target_bin,&rig,vec![rotation,morph],&BTreeSet::from([(1,"rotation"),(0,"weights")]),&mut b,&cancel,|_,_,_,_|Ok(()))?;
        let(out,proof)=retarget::produce(&target,&donor,Some(0),3,2,false,&mut b,&cancel)?;
        let qualified=&proof["motion"]["editableContinuity"];
        assert_eq!(qualified["linearTracks"],2);assert!(qualified["actualMorphVertexChecks"].as_u64().unwrap_or(0)>0);
        assert_eq!(qualified["serializedKeysAndInterpolationVerified"],true);
        let glb=gltf::binary::Glb::from_slice(&out)?;let bin=glb.bin.as_deref().unwrap();
        let(doc,meta,_)=crate::scene_asset::reopen_editable_glb_document(&out,&glb.json,bin,None,&mut b,&cancel)?;
        assert_eq!(meta["skins"],j["skins"]);assert_eq!(meta["meshes"],j["meshes"]);
        let animation=doc.animations().last().unwrap();assert_eq!(animation.channels().count(),2);
        assert!(animation.channels().all(|v|v.sampler().interpolation()==gltf::animation::Interpolation::Linear));Ok(())
    }
    #[test]fn actual_static_morph_surface_participates_in_body_contact_before_skinning()->Result<()>{
        let cancel=AtomicBool::new(false);let raw=original()?;let glb=gltf::binary::Glb::from_slice(&raw)?;
        let mut j:Value=serde_json::from_slice(&glb.json)?;let mut bin=glb.bin.as_deref().unwrap().to_vec();
        let mut b=Numeric::new(1<<28,1<<29);
        let(doc,meta,_)=crate::scene_asset::reopen_editable_glb_document(&raw,&glb.json,&bin,None,&mut b,&cancel)?;
        let rig=Rig::read(&doc,&meta,&bin,&mut b,&cancel)?;
        let stage=contact_stage::Stage::read_complete(&rig,&doc,&bin,None,&mut b,&cancel)?.ok_or("E_TEST: complete original contact surface")?;
        let base=stage.interpolation_geometry(&rig,&vec![QID;rig.joints.len()],&mut b,&cancel)?;
        let offset=bin.len();for value in [0f32,0.,0.,0.,0.,0.,0.,0.,0.4]{bin.extend(value.to_le_bytes());}
        let view=rows(&j["bufferViews"])?.len();j["bufferViews"].as_array_mut().unwrap().push(json!({"buffer":0,"byteOffset":offset,"byteLength":36}));
        let acc=rows(&j["accessors"])?.len();j["accessors"].as_array_mut().unwrap().push(json!({"bufferView":view,"componentType":5126,"count":3,"type":"VEC3","min":[0,0,0],"max":[0.,0.,0.4]}));
        for primitive in j["meshes"][0]["primitives"].as_array_mut().unwrap(){primitive["targets"]=json!([{"POSITION":acc}]);}
        j["meshes"][0]["weights"]=json!([0.75]);j["nodes"][0]["weights"]=json!([0.5]);j["buffers"][0]["byteLength"]=json!(bin.len());
        let target=crate::owned_codec::pack_glb(&j,&bin,&mut b,&cancel)?;
        let encoded=gltf::binary::Glb::from_slice(&target)?;let bytes=encoded.bin.as_deref().unwrap();
        let(doc,meta,_)=crate::scene_asset::reopen_editable_glb_document(&target,&encoded.json,bytes,None,&mut b,&cancel)?;
        let rig=Rig::read(&doc,&meta,bytes,&mut b,&cancel)?;
        let stage=contact_stage::Stage::read_complete(&rig,&doc,bytes,None,&mut b,&cancel)?.ok_or("E_TEST: contact admits actual constant morph basis")?;
        let observed=stage.interpolation_geometry(&rig,&vec![QID;rig.joints.len()],&mut b,&cancel)?;
        assert_eq!(base.len(),observed.len());
        for (a,z) in base.iter().zip(&observed){
            assert!(norm(sub(a[0],z[0]))<1e-6&&norm(sub(a[1],z[1]))<1e-6);
            assert!((z[2][2]-a[2][2]-0.2).abs()<2e-6);
        }
        assert_eq!(meta["nodes"][0]["weights"],json!([0.5]));assert_eq!(meta["meshes"][0]["weights"],json!([0.75]));
        Ok(())
    }
    #[test]fn unlabeled_remeshed_surface_recovers_actual_motion_field_and_rejects_misleading_interior()->Result<()>{
        use gltf::animation::util::ReadOutputs;
        fn surface(points:&[[f32;3]],indices:&[u32],fields:&[Vec<[f32;3]>],weights:&[f32],transform:Value,b:&mut Numeric,c:&AtomicBool)->Result<Vec<u8>>{
            let mut bin=Vec::<u8>::new();let mut views=Vec::<Value>::new();let mut access=Vec::<Value>::new();
            fn triples(rows:&[[f32;3]],bin:&mut Vec<u8>,views:&mut Vec<Value>,access:&mut Vec<Value>)->usize{
                let offset=bin.len();
                for r in rows{for v in r{bin.extend(v.to_le_bytes());}}
                let low=std::array::from_fn::<_,3,_>(|k|rows.iter().map(|p|p[k]).fold(f32::INFINITY,f32::min));
                let high=std::array::from_fn::<_,3,_>(|k|rows.iter().map(|p|p[k]).fold(f32::NEG_INFINITY,f32::max));
                views.push(json!({"buffer":0,"byteOffset":offset,"byteLength":bin.len()-offset}));
                access.push(json!({"bufferView":views.len()-1,"componentType":5126,"count":rows.len(),"type":"VEC3","min":low,"max":high}));
                access.len()-1
            }
            let pos=triples(points,&mut bin,&mut views,&mut access);
            let normal=triples(&vec![[0.,0.,1.];points.len()],&mut bin,&mut views,&mut access);
            let targets=fields.iter().map(|f|json!({"POSITION":triples(f,&mut bin,&mut views,&mut access)})).collect::<Vec<_>>();
            let offset=bin.len();for i in indices{bin.extend(i.to_le_bytes());}
            views.push(json!({"buffer":0,"byteOffset":offset,"byteLength":bin.len()-offset}));
            let index=access.len();access.push(json!({"bufferView":views.len()-1,"componentType":5125,"count":indices.len(),"type":"SCALAR"}));
            let mut node=transform;node["mesh"]=json!(0);
            let j=json!({"asset":{"version":"2.0"},"scene":0,"scenes":[{"nodes":[0]}],"nodes":[node],
                "meshes":[{"weights":weights,"primitives":[{"attributes":{"POSITION":pos,"NORMAL":normal},"indices":index,"targets":targets,"material":0,"mode":4}]}],
                "materials":[{"pbrMetallicRoughness":{"baseColorFactor":[0.2,0.4,0.8,1.]}}],
                "accessors":access,"bufferViews":views,"buffers":[{"byteLength":bin.len()}]});
            crate::owned_codec::pack_glb(&j,&bin,b,c)
        }
        let cancel=AtomicBool::new(false);let mut b=Numeric::new(1<<28,1<<29);
        let source_points=[[0f32,0.,0.],[1.,0.,0.],[0.,1.,0.]];
        let target_points=[[0f32,1.,0.],[0.25,0.25,0.],[0.,0.,0.],[1.,0.,0.]];
        let field=|points:&[[f32;3]],gain:f32|points.iter().map(|p|[0.,0.,gain*(0.1*p[0]+0.2*p[1])]).collect::<Vec<_>>();
        let distractor=|points:&[[f32;3]]|points.iter().map(|p|[0.12*p[0],0.,0.]).collect::<Vec<_>>();
        let source=surface(&source_points,&[0,1,2],&[field(&source_points,1.),distractor(&source_points)],&[0.1,0.2],json!({}),&mut b,&cancel)?;
        let glb=gltf::binary::Glb::from_slice(&source)?;let bin=glb.bin.as_deref().unwrap();
        let(doc,j,_)=crate::scene_asset::reopen_editable_glb_document(&source,&glb.json,bin,None,&mut b,&cancel)?;
        let rig=Rig::read(&doc,&j,bin,&mut b,&cancel)?;
        let motion=Track{node:0,path:"weights",times:vec![0.,1.],values:vec![0.1,0.2,0.6,0.2],width:2};
        let donor=append_tracks_checked(&source,&doc,&j,bin,&rig,vec![motion],&BTreeSet::from([(0,"weights")]),&mut b,&cancel,|_,_,_,_|Ok(()))?;
        let target_fields=[distractor(&target_points),field(&target_points,2.)];
        let target_indices=[2,3,1,3,0,1,0,2,1];
        let transform=json!({"translation":[4.,-2.,1.],"scale":[2.,2.,2.]});
        let target=surface(&target_points,&target_indices,&target_fields,&[0.2,0.1],transform.clone(),&mut b,&cancel)?;
        let(out,proof)=retarget::produce(&target,&donor,Some(0),3,2,false,&mut b,&cancel)?;
        let witness=&proof["motion"]["transferredChannels"][0];
        assert_eq!(witness["surfaceCorrespondence"],"reciprocal-sampled-original-surface");
        assert!(witness["reciprocalVertexEdgeInteriorFieldWitnesses"].as_u64().unwrap_or(0)>20);
        let law=&witness["actualMorphBasisCorrespondence"][0];
        assert_eq!(law["sourceBasis"],0);assert_eq!(law["targetBasis"],1);
        assert!((law["coefficientScale"].as_f64().unwrap()-0.5).abs()<2e-6);
        let original=gltf::binary::Glb::from_slice(&target)?;let actual=gltf::binary::Glb::from_slice(&out)?;
        let actual_bin=actual.bin.as_deref().unwrap();assert!(actual_bin.starts_with(original.bin.as_deref().unwrap()));
        let(doc,meta,_)=crate::scene_asset::reopen_editable_glb_document(&out,&actual.json,actual_bin,None,&mut b,&cancel)?;
        let source_meta:Value=serde_json::from_slice(&original.json)?;
        assert_eq!(meta["meshes"],source_meta["meshes"]);assert_eq!(meta["materials"],source_meta["materials"]);
        let channel=doc.animations().last().unwrap().channels().next().unwrap();
        let reader=channel.reader(|_|Some(actual_bin));
        let values=match reader.read_outputs().unwrap(){ReadOutputs::MorphTargetWeights(v)=>v.into_f32().collect::<Vec<_>>(),_=>panic!("expected retained morph weights")};
        let end=&values[values.len()-2..];assert!((end[0]-0.2).abs()<2e-6);assert!((end[1]-0.35).abs()<2e-6);
        // A differently oriented scene has no shared world-axis roster.
        // Recover the independent physical frame from area moments, not
        // target metadata, and still verify actual speech/morph weights.
        let rotated_transform=json!({"translation":[-3.,6.,2.],"scale":[1.4,1.4,1.4],"rotation":qstep([1.,2.,3.],0.7)});
        let rotated=surface(&target_points,&target_indices,&target_fields,&[0.2,0.1],rotated_transform,&mut b,&cancel)?;
        let(_,rotated_proof)=retarget::produce(&rotated,&donor,Some(0),3,2,false,&mut b,&cancel)?;
        let witness=&rotated_proof["motion"]["transferredChannels"][0];
        assert_eq!(witness["surfaceCorrespondence"],"reciprocal-principal-frame-sampled-surface");
        assert!((witness["actualMorphBasisCorrespondence"][0]["coefficientScale"].as_f64().unwrap()-0.5).abs()<2e-6);
        // Same exterior and still-unlabeled target: a misleading field on
        // a genuinely unseen interior vertex cannot inherit the old law.
        let mut bad=target_fields;bad[1][1][2]+=0.12;
        let invalid=surface(&target_points,&target_indices,&bad,&[0.2,0.1],transform,&mut b,&cancel)?;
        assert!(retarget::produce(&invalid,&donor,Some(0),3,2,false,&mut b,&cancel).is_err());
        Ok(())
    }
    #[test]fn positional_morph_only_original_transfers_reordered_actual_basis_with_target_defaults()->Result<()>{
        let cancel=AtomicBool::new(false);let raw=original()?;let glb=gltf::binary::Glb::from_slice(&raw)?;
        let mut j:Value=serde_json::from_slice(&glb.json)?;let mut bin=glb.bin.as_deref().unwrap().to_vec();
        // Keep the entire original base geometry and material; enroll two
        // actual independent positional bases with distinct geometry.
        let mut accessors=Vec::new();
        for values in [[0f32,0.,0.,0.,0.,0.,0.,0.,0.2],[0f32,0.,0.,0.1,0.,0.,0.,0.,0.]]{
            let offset=bin.len();for v in values{bin.extend(v.to_le_bytes());}
            let view=j["bufferViews"].as_array().unwrap().len();
            j["bufferViews"].as_array_mut().unwrap().push(json!({"buffer":0,"byteOffset":offset,"byteLength":36}));
            let accessor=j["accessors"].as_array().unwrap().len();
            let lower=std::array::from_fn::<_,3,_>(|k|values.chunks_exact(3).map(|p|p[k]).fold(f32::INFINITY,f32::min));
            let upper=std::array::from_fn::<_,3,_>(|k|values.chunks_exact(3).map(|p|p[k]).fold(f32::NEG_INFINITY,f32::max));
            j["accessors"].as_array_mut().unwrap().push(json!({"bufferView":view,"componentType":5126,"count":3,"type":"VEC3","min":lower,"max":upper}));accessors.push(accessor);
        }
        j.as_object_mut().unwrap().remove("skins");j["scenes"][0]["nodes"]=json!([0]);j["nodes"][0].as_object_mut().unwrap().remove("skin");
        for primitive in j["meshes"][0]["primitives"].as_array_mut().unwrap(){
            let attributes=primitive["attributes"].as_object_mut().unwrap();attributes.remove("JOINTS_0");attributes.remove("WEIGHTS_0");
            primitive["targets"]=json!([{"POSITION":accessors[0]},{"POSITION":accessors[1]}]);
        }
        j["meshes"][0]["weights"]=json!([0.1,0.2]);j["buffers"][0]["byteLength"]=json!(bin.len());
        let mut b=Numeric::new(1<<28,1<<29);
        let source=crate::owned_codec::pack_glb(&j,&bin,&mut b,&cancel)?;
        let source_glb=gltf::binary::Glb::from_slice(&source)?;let source_bin=source_glb.bin.as_deref().unwrap();
        let(doc,meta,_)=crate::scene_asset::reopen_editable_glb_document(&source,&source_glb.json,source_bin,None,&mut b,&cancel)?;
        let rig=Rig::read(&doc,&meta,source_bin,&mut b,&cancel)?;
        let motion=Track{node:0,path:"weights",times:vec![0.,1.],values:vec![0.1,0.2,0.6,0.2],width:2};
        let donor=append_tracks_checked(&source,&doc,&meta,source_bin,&rig,vec![motion],&BTreeSet::from([(0,"weights")]),&mut b,&cancel,|_,_,_,_|Ok(()))?;
        let mut target=j.clone();target["meshes"][0]["weights"]=json!([0.2,0.1]);
        for primitive in target["meshes"][0]["primitives"].as_array_mut().unwrap(){primitive["targets"]=json!([{"POSITION":accessors[1]},{"POSITION":accessors[0]}]);}
        target["nodes"][0]["translation"]=json!([2.,-3.,0.]);target["nodes"][0]["scale"]=json!([2.,2.,2.]);
        let target_raw=crate::owned_codec::pack_glb(&target,&bin,&mut b,&cancel)?;
        let(out,proof)=retarget::produce(&target_raw,&donor,Some(0),3,2,false,&mut b,&cancel)?;
        assert_eq!(proof["motion"]["actualMorphPresentationChecks"],3);
        assert!(proof["motion"]["actualMorphFaceChecks"].as_u64().unwrap_or(0)>0);
        assert_eq!(proof["motion"]["editableContinuity"]["linearTracks"],1);
        assert!(proof["motion"]["editableContinuity"]["actualMorphVertexChecks"].as_u64().unwrap_or(0)>0);
        let law=&proof["motion"]["transferredChannels"][0]["actualMorphBasisCorrespondence"][0];
        assert_eq!(law["sourceBasis"],0);assert_eq!(law["targetBasis"],1);
        let output=gltf::binary::Glb::from_slice(&out)?;let output_bin=output.bin.as_deref().unwrap();assert!(output_bin.starts_with(&bin));
        let(doc,meta,_)=crate::scene_asset::reopen_editable_glb_document(&out,&output.json,output_bin,None,&mut b,&cancel)?;
        assert_eq!(meta["meshes"],target["meshes"]);assert_eq!(meta["materials"],target["materials"]);
        let animation=doc.animations().last().unwrap();let channel=animation.channels().next().unwrap();
        assert_eq!(channel.target().property(),gltf::animation::Property::MorphTargetWeights);
        let reader=channel.reader(|v|if v.index()==0{Some(output_bin)}else{None});
        let values=match reader.read_outputs().unwrap(){gltf::animation::util::ReadOutputs::MorphTargetWeights(v)=>v.into_f32().collect::<Vec<_>>(),_=>panic!("expected morph weights")};
        let end=&values[values.len()-2..];assert!((end[0]-0.2).abs()<2e-6);assert!((end[1]-0.6).abs()<2e-6);
        Ok(())
    }
    #[test]fn original_simultaneous_scale_and_translation_transfer_preserves_actual_bind_and_stretch(){
        let result=(||->Result<()>{
            let cancel=AtomicBool::new(false);let raw=original()?;let glb=gltf::binary::Glb::from_slice(&raw)?;
            let bin=glb.bin.as_deref().unwrap();let mut b=Numeric::new(1<<28,1<<29);
            let(doc,j,_)=crate::scene_asset::reopen_editable_glb_document(&raw,&glb.json,bin,None,&mut b,&cancel)?;
            let rig=Rig::read(&doc,&j,bin,&mut b,&cancel)?;
            let scale=Track{node:1,path:"scale",times:vec![0.,1.],values:vec![1.,1.2,1.,1.1,1.2,1.],width:3};
            let travel=Track{node:1,path:"translation",times:vec![0.,1.],values:vec![1.,0.,0.,1.1,0.,0.],width:3};
            let linear=BTreeSet::from([(1,"scale"),(1,"translation")]);
            let donor=append_tracks_checked(&raw,&doc,&j,bin,&rig,vec![scale,travel],&linear,&mut b,&cancel,|_,_,_,_|Ok(()))?;
            let(out,proof)=retarget::produce(&raw,&donor,Some(0),3,2,false,&mut b,&cancel)?;
            let transferred=proof["motion"]["transferredChannels"].as_array().unwrap();
            assert!(transferred.iter().any(|v|v["path"]=="scale"));
            assert!(transferred.iter().any(|v|v["path"]=="translation"));
            assert_eq!(proof["motion"]["editableContinuity"]["linearTracks"],2);
            let output=gltf::binary::Glb::from_slice(&out)?;let attached=output.bin.as_deref().unwrap();assert!(attached.starts_with(bin));
            let (reopened,metadata,_)=crate::scene_asset::reopen_editable_glb_document(&out,&output.json,attached,None,&mut b,&cancel)?;
            assert_eq!(metadata["skins"],j["skins"]);assert_eq!(metadata["nodes"][1]["scale"],j["nodes"][1]["scale"]);
            let animation=reopened.animations().last().unwrap();let scale=animation.channels().find(|v|v.target().property()==gltf::animation::Property::Scale).unwrap();
            let reader=scale.reader(|v|if v.index()==0{Some(attached)}else{None});
            let times=reader.read_inputs().unwrap().collect::<Vec<_>>();let values=match reader.read_outputs().unwrap(){gltf::animation::util::ReadOutputs::Scales(v)=>v.collect::<Vec<_>>(),_=>panic!("expected scale")};
            let middle=crate::owned_spatial_translation::sample(&times,&values,"LINEAR",0.5)?;
            assert!((middle[0]-1.05).abs()<2e-6);assert!((middle[1]-1.2).abs()<2e-6);assert!((middle[2]-1.).abs()<2e-6);
            Ok(())
        })();result.unwrap();
    }
    #[test]fn source_motion_retains_continuous_quaternion_and_subframe_discrete_events()->Result<()>{
        let cancel=AtomicBool::new(false);let raw=original()?;let glb=gltf::binary::Glb::from_slice(&raw)?;
        let bin=glb.bin.as_deref().unwrap();let mut b=Numeric::new(1<<28,1<<29);
        let(doc,j,_)=crate::scene_asset::reopen_editable_glb_document(&raw,&glb.json,bin,None,&mut b,&cancel)?;
        let rig=Rig::read(&doc,&j,bin,&mut b,&cancel)?;
        // An actual held first half and a continuous second half. Preserve
        // equal-valued original key rather than advancing its start early.
        let mut values=vec![0f32,0.,0.,1.,0.,0.,0.,1.];
        values.extend(qstep([1.,0.,0.],0.5).map(|v|v as f32));
        let authored=Track{node:1,path:"rotation",times:vec![0.,0.5,1.],values,width:4};
        let linear=BTreeSet::from([(1,"rotation")]);
        let donor=append_tracks_checked(&raw,&doc,&j,bin,&rig,vec![authored],&linear,&mut b,&cancel,|_,_,_,_|Ok(()))?;
        let(out,proof)=retarget::produce(&raw,&donor,Some(0),3,2,false,&mut b,&cancel)?;
        let evidence=&proof["motion"]["editableContinuity"];
        assert_eq!(evidence["linearTracks"],1);
        assert!(evidence["actualSubFrameChecks"].as_u64().unwrap_or(0)>0);
        assert!(evidence["actualSkinnedVertexChecks"].as_u64().unwrap_or(0)>0);
        assert_eq!(evidence["serializedKeysAndInterpolationVerified"],true);
        let glb=gltf::binary::Glb::from_slice(&out)?;let bin=glb.bin.as_deref().unwrap();
        let(doc,_,_)=crate::scene_asset::reopen_editable_glb_document(&out,&glb.json,bin,None,&mut b,&cancel)?;
        let animation=doc.animations().last().unwrap();let ch=animation.channels().next().unwrap();
        assert_eq!(ch.sampler().interpolation(),gltf::animation::Interpolation::Linear);
        let reader=ch.reader(|v|if v.index()==0{Some(bin)}else{None});
        let times=reader.read_inputs().unwrap().collect::<Vec<_>>();
        assert_eq!(times,vec![0.,0.5,1.]);
        let keys=match reader.read_outputs().unwrap(){gltf::animation::util::ReadOutputs::Rotations(v)=>v.into_f32().collect::<Vec<_>>(),_=>panic!("expected rotation")};
        let midpoint=crate::owned_spatial_rotation::sample(&times,&keys,"LINEAR",0.75)?;
        let expected=qstep([1.,0.,0.],0.25);
        assert!(midpoint.iter().zip(expected).all(|(a,z)|(a-z).abs()<2e-6));
        let discrete=Track{node:1,path:"rotation",times:vec![0.,0.3,1.],values:vec![0.,0.,0.,1.,0.05,0.,0.,(1f32-0.05f32*0.05f32).sqrt(),0.05,0.,0.,(1f32-0.05f32*0.05f32).sqrt()],width:4};
        let glb0=gltf::binary::Glb::from_slice(&raw)?;let bin0=glb0.bin.as_deref().unwrap();
        let(doc0,j0,_)=crate::scene_asset::reopen_editable_glb_document(&raw,&glb0.json,bin0,None,&mut b,&cancel)?;
        let donor=append_tracks(&raw,&doc0,&j0,bin0,&rig,vec![discrete],&mut b,&cancel)?;
        let(out,proof)=retarget::produce(&raw,&donor,Some(0),3,2,false,&mut b,&cancel)?;
        assert_eq!(proof["motion"]["editableContinuity"]["exactDiscreteTracks"],1);
        let glb=gltf::binary::Glb::from_slice(&out)?;let bin=glb.bin.as_deref().unwrap();
        let(doc,_,_)=crate::scene_asset::reopen_editable_glb_document(&out,&glb.json,bin,None,&mut b,&cancel)?;
        let animation=doc.animations().last().unwrap();let ch=animation.channels().next().unwrap();
        assert_eq!(ch.sampler().interpolation(),gltf::animation::Interpolation::Step);
        assert_eq!(ch.reader(|v|if v.index()==0{Some(bin)}else{None}).read_inputs().unwrap().collect::<Vec<_>>(),vec![0.,0.3,1.]);
        Ok(())
    }
    #[test]fn exact_source_surface_enrollment_recovers_unskinned_original_and_applies_motion()->Result<()>{
        let cancel=AtomicBool::new(false);let donor_raw=original()?;
        let source=gltf::binary::Glb::from_slice(&donor_raw)?;let bin=source.bin.as_deref().unwrap();
        let mut b=Numeric::new(1<<28,1<<29);
        let (doc,j,_)=crate::scene_asset::reopen_editable_glb_document(&donor_raw,&source.json,bin,None,&mut b,&cancel)?;
        let rig=Rig::read(&doc,&j,bin,&mut b,&cancel)?;
        let mut authored=Track{node:1,path:"rotation",times:Vec::new(),values:Vec::new(),width:4};
        authored.push(0,24,&[0.,0.,0.,1.],false)?;
        authored.push(1,24,&qstep([1.,0.,0.],0.1).map(|v|v as f32),true)?;
        let donor=append_tracks(&donor_raw,&doc,&j,bin,&rig,vec![authored],&mut b,&cancel)?;
        let mut target=j.clone();target.as_object_mut().unwrap().remove("skins");
        target["scenes"][0]["nodes"]=json!([0]);target["nodes"][0].as_object_mut().unwrap().remove("skin");
        target["nodes"][0]["translation"]=json!([2.,-1.,0.]);
        target["nodes"][0]["scale"]=json!([2.,2.,2.]);
        for primitive in target["meshes"][0]["primitives"].as_array_mut().unwrap(){
            let attributes=primitive["attributes"].as_object_mut().unwrap();attributes.remove("JOINTS_0");attributes.remove("WEIGHTS_0");
        }
        let target_raw=crate::owned_codec::pack_glb(&target,bin,&mut b,&cancel)?;
        let (out,proof)=retarget::produce(&target_raw,&donor,Some(0),2,24,false,&mut b,&cancel)?;
        let evidence=&proof["motion"]["sourceSurfaceRigEnrollment"];
        assert_eq!(evidence["targetVertexCorrespondences"],6);
        assert_eq!(evidence["independentFaceFieldWitnesses"],8);
        assert_eq!(evidence["alignedOriginalUniformScale"],2.);
        let glb=gltf::binary::Glb::from_slice(&out)?;
        assert!(glb.bin.as_ref().unwrap().starts_with(bin));
        let j:Value=serde_json::from_slice(&glb.json)?;
        assert_eq!(j["materials"],target["materials"]);
        assert_eq!(j["nodes"][0]["translation"],target["nodes"][0]["translation"]);
        assert!(j["nodes"][0]["skin"].is_number());
        assert_eq!(proof["motion"]["targetSha256"],format!("{:x}",Sha256::digest(&target_raw)));
        // Different measured axis proportions with the same actual
        // corresponding surface are now directly enrollable, including
        // correct portable inverse binds and the original authored motion.
        let mut proportioned=target.clone();proportioned["nodes"][0]["scale"]=json!([3.,1.,2.]);
        let proportioned=crate::owned_codec::pack_glb(&proportioned,bin,&mut b,&cancel)?;
        let (output,proof)=retarget::produce(&proportioned,&donor,Some(0),2,24,false,&mut b,&cancel)?;
        let evidence=&proof["motion"]["sourceSurfaceRigEnrollment"];
        assert_eq!(evidence["surfaceCorrespondence"],"exact-axis-proportion-alignment");
        assert_eq!(evidence["targetVertexCorrespondences"],6);
        assert_eq!(evidence["independentFaceFieldWitnesses"],8);
        let glb=gltf::binary::Glb::from_slice(&output)?;
        assert!(glb.bin.as_ref().unwrap().starts_with(bin));
        let j:Value=serde_json::from_slice(&glb.json)?;
        assert_eq!(j["nodes"][0]["scale"],json!([3.,1.,2.]));
        assert!(j["nodes"][0]["skin"].is_number());

        // Preserve the actual target's editable positional morph basis
        // while adding the donor-supported missing skeletal field.
        let mut shape=target.clone();let mut shape_bin=bin.to_vec();let offset=shape_bin.len();
        for v in [0f32,0.,0.,0.,0.,0.,0.,0.,0.2]{shape_bin.extend(v.to_le_bytes());}
        let view=shape["bufferViews"].as_array().unwrap().len();
        shape["bufferViews"].as_array_mut().unwrap().push(json!({"buffer":0,"byteOffset":offset,"byteLength":36}));
        let accessor=shape["accessors"].as_array().unwrap().len();
        shape["accessors"].as_array_mut().unwrap().push(json!({"bufferView":view,"componentType":5126,"count":3,"type":"VEC3","min":[0,0,0],"max":[0,0,0.2]}));
        for primitive in shape["meshes"][0]["primitives"].as_array_mut().unwrap(){primitive["targets"]=json!([{"POSITION":accessor}]);}
        shape["meshes"][0]["weights"]=json!([0.15]);shape["nodes"][0]["weights"]=json!([0.25]);
        shape["buffers"][0]["byteLength"]=json!(shape_bin.len());
        let target_shape=crate::owned_codec::pack_glb(&shape,&shape_bin,&mut b,&cancel)?;
        let (output,proof)=retarget::produce(&target_shape,&donor,Some(0),2,24,false,&mut b,&cancel)?;
        assert_eq!(proof["motion"]["sourceSurfaceRigEnrollment"]["originalMorphBasisRetained"],true);
        assert_eq!(proof["motion"]["actualCheckedSkinSamples"],2);
        let glb=gltf::binary::Glb::from_slice(&output)?;assert!(glb.bin.as_ref().unwrap().starts_with(&shape_bin));
        let j:Value=serde_json::from_slice(&glb.json)?;let mesh=j["nodes"][0]["mesh"].as_u64().unwrap()as usize;
        assert_eq!(j["meshes"][mesh]["weights"],shape["meshes"][0]["weights"]);
        assert_eq!(j["nodes"][0]["weights"],shape["nodes"][0]["weights"]);
        assert_eq!(j["meshes"][mesh]["primitives"][0]["targets"],shape["meshes"][0]["primitives"][0]["targets"]);
        assert!(j["nodes"][0]["skin"].is_number());
        Ok(())
    }
    #[test]fn original_authored_retarget_preserves_target_bytes_and_transfers_actual_joint_motion()->Result<()>{
        let cancel=AtomicBool::new(false);let raw=original()?;let glb=gltf::binary::Glb::from_slice(&raw)?;
        let bin=glb.bin.as_deref().unwrap();let mut b=Numeric::new(1<<28,1<<29);
        let (doc,j,_)=crate::scene_asset::reopen_editable_glb_document(&raw,&glb.json,bin,None,&mut b,&cancel)?;
        let rig=Rig::read(&doc,&j,bin,&mut b,&cancel)?;
        let mut track=Track{node:1,path:"rotation",times:Vec::new(),values:Vec::new(),width:4};
        track.push(0,24,&[0.,0.,0.,1.],false)?;
        track.push(1,24,&qstep([1.,0.,0.],0.1).map(|v|v as f32),true)?;
        let donor=append_tracks(&raw,&doc,&j,bin,&rig,vec![track],&mut b,&cancel)?;
        let (derivative,witness)=retarget::produce(&raw,&donor,Some(0),2,24,false,&mut b,&cancel)?;
        assert_eq!(witness["motion"]["transferredChannels"][0]["sourceNode"],1);
        assert!(witness["motion"]["actualCheckedSkinSamples"].as_u64().unwrap_or(0)>0);
        let output=gltf::binary::Glb::from_slice(&derivative)?;
        assert!(output.bin.as_ref().unwrap().starts_with(bin));
        let j:Value=serde_json::from_slice(&output.json)?;
        assert_eq!(j["skins"],serde_json::from_slice::<Value>(&glb.json)?["skins"]);
        assert_eq!(j["animations"][0]["channels"][0]["target"]["node"],1);
        Ok(())
    }
    #[test]fn declared_avatar_expression_emits_one_reopenable_body_and_mouth_clip()->Result<()>{
        let c=AtomicBool::new(false);let raw=original()?;let glb=gltf::binary::Glb::from_slice(&raw)?;
        let mut j:Value=serde_json::from_slice(&glb.json)?;let mut bin=glb.bin.as_deref().unwrap().to_vec();
        let mut targets=Vec::new();
        for k in 0..6{
            let offset=bin.len();for value in [0f32,0.,0.,0.,0.,0.,0.05*(k+1)as f32,0.,0.]{bin.extend(value.to_le_bytes());}
            let view=rows(&j["bufferViews"])?.len();j["bufferViews"].as_array_mut().unwrap().push(json!({"buffer":0,"byteOffset":offset,"byteLength":36}));
            let acc=rows(&j["accessors"])?.len();j["accessors"].as_array_mut().unwrap().push(json!({"bufferView":view,"componentType":5126,"count":3,"type":"VEC3","min":[0,0,0],"max":[0.05*(k+1)as f32,0,0]}));
            targets.push(json!({"POSITION":acc}));
        }
        for primitive in j["meshes"][0]["primitives"].as_array_mut().unwrap(){primitive["targets"]=json!(targets);}
        j["meshes"][0]["weights"]=json!([0.,0.,0.,0.,0.,0.]);j["buffers"][0]["byteLength"]=json!(bin.len());
        for (i,key) in ["aa","ih","ou","ee","oh"].iter().enumerate(){j["extensions"]["VRMC_vrm"]["expressions"]["preset"][*key]=json!({"morphTargetBinds":[{"node":0,"index":i,"weight":1.}]});}
        j["extensionsUsed"]=json!(["VRMC_vrm"]);
        let mut b=Numeric::new(1<<28,1<<31);let model=crate::owned_codec::pack_glb(&j,&bin,&mut b,&c)?;
        let (doc,_,_)=crate::scene_asset::reopen_editable_glb_document(&model,&gltf::binary::Glb::from_slice(&model)?.json,&bin,None,&mut b,&c)?;
        let rig=Rig::read(&doc,&j,&bin,&mut b,&c)?;
        let mut track=Track{node:1,path:"rotation",times:vec![],values:vec![],width:4};track.push(0,2,&[0.,0.,0.,1.],false)?;track.push(2,2,&qstep([1.,0.,0.],0.1).map(|v|v as f32),true)?;
        let body=append_tracks(&model,&doc,&j,&bin,&rig,vec![track.clone()],&mut b,&c)?;
        let clock=json!({"schema":avatar_speech::SCHEMA,"frames":3,"fps":2,"speaker":"retained actor","actualPronunciationSourceSha256":"a".repeat(64),"observedPhoneIntervals":1,"unmappedPhoneIntervals":0,"runs":[{"first":0,"end":1,"weights":[0.,0.,0.,0.,0.]},{"first":1,"end":2,"weights":[1.,0.,0.,0.,0.]},{"first":2,"end":3,"weights":[0.,0.,0.,0.,0.]}]});
        let (result,proof)=avatar_speech::articulate(&body,&clock,3,2,false,&mut b,&c)?.ok_or("E_TEST: expected actual source-declared expression")?;
        assert_eq!(proof["serializedWeightReadback"],true);assert_eq!(proof["independentMouthLocalizationQualified"],false);
        let out=gltf::binary::Glb::from_slice(&result)?;let out_bin=out.bin.as_deref().unwrap();
        assert!(out_bin.starts_with(gltf::binary::Glb::from_slice(&body)?.bin.as_deref().unwrap()));
        let(doc,meta,_)=crate::scene_asset::reopen_editable_glb_document(&result,&out.json,out_bin,None,&mut b,&c)?;
        assert_eq!(doc.animations().len(),1);assert_eq!(doc.animations().last().unwrap().channels().count(),2);
        let voice=doc.animations().last().unwrap().channels().find(|ch|ch.target().property()==gltf::animation::Property::MorphTargetWeights).unwrap();
        let reader=voice.reader(|_|Some(out_bin));let Some(gltf::animation::util::ReadOutputs::MorphTargetWeights(values))=reader.read_outputs()else{panic!("actual mouth weights");};
        assert_eq!(values.into_f32().collect::<Vec<_>>(),vec![0.,0.,0.,0.,0.,0.,1.,0.,0.,0.,0.,0.,0.,0.,0.,0.,0.,0.]);
        assert_eq!(meta["meshes"],j["meshes"]);assert_eq!(meta["extensions"],j["extensions"]);
        let mut unsupported=meta.clone();unsupported.as_object_mut().unwrap().remove("extensions");unsupported.as_object_mut().unwrap().remove("extensionsUsed");
        let still=crate::owned_codec::pack_glb(&unsupported,out_bin,&mut b,&c)?;
        assert!(avatar_speech::articulate(&still,&clock,3,2,false,&mut b,&c)?.is_none());
        let body_glb=gltf::binary::Glb::from_slice(&body)?;let mut labels:Value=serde_json::from_slice(&body_glb.json)?;
        labels.as_object_mut().unwrap().remove("extensions");labels.as_object_mut().unwrap().remove("extensionsUsed");
        labels["meshes"][0]["extras"]["targetNames"]=json!(["viseme_aa","viseme_I","viseme_U","viseme_E","viseme_O","blink"]);
        let named=crate::owned_codec::pack_glb(&labels,body_glb.bin.as_deref().unwrap(),&mut b,&c)?;
        let(_,witness)=avatar_speech::articulate(&named,&clock,3,2,false,&mut b,&c)?.ok_or("E_TEST: exact explicitly declared viseme roster")?;
        assert_eq!(witness["expressionAuthority"],"source-declared-viseme-target-roster");
        let (source_doc,_,_)=crate::scene_asset::reopen_editable_glb_document(&model,&gltf::binary::Glb::from_slice(&model)?.json,&bin,None,&mut b,&c)?;
        let mut face=Track{node:0,path:"weights",times:vec![],values:vec![],width:6};
        face.push(0,4,&[0.,0.,0.,0.,0.,0.],false)?;
        face.push(1,4,&[0.,0.,0.,0.,0.,0.75],false)?;
        face.push(4,4,&[0.,0.,0.,0.,0.,0.],true)?;
        let simultaneous=append_tracks(&model,&source_doc,&j,&bin,&rig,vec![track,face.clone()],&mut b,&c)?;
        let (combined,proof)=avatar_speech::articulate(&simultaneous,&clock,3,2,false,&mut b,&c)?.ok_or("E_TEST: exact independent STEP expression")?;
        assert_eq!(proof["combinedIndependentFacialTracks"],1);
        let glb=gltf::binary::Glb::from_slice(&combined)?;let bytes=glb.bin.as_deref().unwrap();
        let(doc,_,_)=crate::scene_asset::reopen_editable_glb_document(&combined,&glb.json,bytes,None,&mut b,&c)?;
        assert_eq!(doc.animations().last().unwrap().channels().count(),2);
        let ch=doc.animations().last().unwrap().channels().find(|c|c.target().property()==gltf::animation::Property::MorphTargetWeights).unwrap();
        let reader=ch.reader(|_|Some(bytes));assert_eq!(reader.read_inputs().unwrap().collect::<Vec<_>>(),[0.,0.25,0.5,1.]);
        let Some(gltf::animation::util::ReadOutputs::MorphTargetWeights(values))=reader.read_outputs()else{panic!("actual combined face weights");};
        assert_eq!(values.into_f32().collect::<Vec<_>>(),vec![0.,0.,0.,0.,0.,0.,0.,0.,0.,0.,0.,0.75,1.,0.,0.,0.,0.,0.75,0.,0.,0.,0.,0.,0.]);
        // A LINEAR original expression is not converted into STEP or
        // sampled away. It remains mathematically the same continuous law.
        let linear=append_tracks_checked(&model,&source_doc,&j,&bin,&rig,vec![face.clone()],&BTreeSet::from([(0,"weights")]),&mut b,&c,|_,_,_,_|Ok(()))?;
        let (joint,proof)=avatar_speech::articulate(&linear,&clock,3,2,false,&mut b,&c)?.ok_or("E_TEST: exact independent LINEAR expression")?;
        assert_eq!(proof["combinedContinuousFacialTracks"],1);
        let glb=gltf::binary::Glb::from_slice(&joint)?;let bytes=glb.bin.as_deref().unwrap();
        let(doc,_,_)=crate::scene_asset::reopen_editable_glb_document(&joint,&glb.json,bytes,None,&mut b,&c)?;
        let ch=doc.animations().last().unwrap().channels().find(|c|c.target().property()==gltf::animation::Property::MorphTargetWeights).unwrap();
        assert_eq!(ch.sampler().interpolation(),gltf::animation::Interpolation::CubicSpline);
        let reader=ch.reader(|_|Some(bytes));let time=reader.read_inputs().unwrap().collect::<Vec<_>>();
        let Some(gltf::animation::util::ReadOutputs::MorphTargetWeights(values))=reader.read_outputs()else{panic!("actual independent expression")};
        let values=values.into_f32().collect::<Vec<_>>();assert_eq!(values.len(),time.len()*6*3);
        for (i,t)in time.into_iter().enumerate(){let expected=if t<=0.25{3.*t}else{1.-t};
            assert!((values[i*18+11]-expected).abs()<1e-6);
            if t==0.5{assert_eq!(values[i*18+6],1.);}
        }
        let mut held=face.clone();held.push(3,2,&[0.,0.,0.,0.,0.,0.4],true)?;
        let held=append_tracks_checked(&model,&source_doc,&j,&bin,&rig,vec![held],&BTreeSet::from([(0,"weights")]),&mut b,&c,|_,_,_,_|Ok(()))?;
        let (joint,proof)=avatar_speech::articulate(&held,&clock,3,2,false,&mut b,&c)?.ok_or("E_TEST: native body terminal hold")?;
        assert_eq!(proof["combinedContinuousFacialTracks"],1);
        let glb=gltf::binary::Glb::from_slice(&joint)?;let bytes=glb.bin.as_deref().unwrap();
        let(doc,_,_)=crate::scene_asset::reopen_editable_glb_document(&joint,&glb.json,bytes,None,&mut b,&c)?;
        let reader=doc.animations().last().unwrap().channels().next().unwrap().reader(|_|Some(bytes));
        assert_eq!(reader.read_inputs().unwrap().last(),Some(1.5));
        let mut cubic=face.clone();cubic.values=face.values.chunks_exact(6).enumerate().flat_map(|(i,row)|{
            let mut incoming=[0f32;6];let mut outgoing=[0f32;6];incoming[5]=i as f32*0.25-0.4;outgoing[5]=i as f32*-0.3+0.9;
            incoming.into_iter().chain(row.iter().copied()).chain(outgoing)
        }).collect();
        let cubic=append_tracks_named_modes(&model,&source_doc,&j,&bin,&rig,vec![cubic],&BTreeSet::new(),&BTreeSet::from([(0,"weights")]),&mut b,&c,|_,_,_,_|Ok(()),"Authored continuous face")?;
        let (joint,proof)=avatar_speech::articulate(&cubic,&clock,3,2,false,&mut b,&c)?.ok_or("E_TEST: exact independent CUBICSPLINE expression")?;
        assert_eq!(proof["combinedContinuousFacialTracks"],1);
        let glb=gltf::binary::Glb::from_slice(&joint)?;let bytes=glb.bin.as_deref().unwrap();assert!(bytes.starts_with(gltf::binary::Glb::from_slice(&cubic)?.bin.as_deref().unwrap()));
        let(doc,_,_)=crate::scene_asset::reopen_editable_glb_document(&joint,&glb.json,bytes,None,&mut b,&c)?;
        assert_eq!(doc.animations().last().unwrap().channels().next().unwrap().sampler().interpolation(),gltf::animation::Interpolation::CubicSpline);
        face.values[0]=0.1;
        let competing=append_tracks(&model,&source_doc,&j,&bin,&rig,vec![face],&mut b,&c)?;
        assert!(avatar_speech::articulate(&competing,&clock,3,2,false,&mut b,&c)?.is_none());
        // A declared name backed by a zero or duplicate actual deformation
        // is not an independent vowel shape.
        for primitive in labels["meshes"][0]["primitives"].as_array_mut().unwrap(){
            let original=primitive["targets"][0].clone();primitive["targets"][1]=original;
        }
        let duplicate=crate::owned_codec::pack_glb(&labels,body_glb.bin.as_deref().unwrap(),&mut b,&c)?;
        assert!(avatar_speech::articulate(&duplicate,&clock,3,2,false,&mut b,&c)?.is_none());Ok(())
    }
    #[test]fn actual_portable_weight_channel_preserves_original_morph_basis_and_binary_data()->Result<()>{
        let c=AtomicBool::new(false);let source=original()?;let raw=gltf::binary::Glb::from_slice(&source)?;
        let mut j:Value=serde_json::from_slice(&raw.json)?;let mut bin=raw.bin.as_deref().unwrap().to_vec();
        let offset=bin.len();for value in [0f32,0.,0.,0.,0.,0.,0.25,0.,0.]{bin.extend(value.to_le_bytes());}
        let view=j["bufferViews"].as_array().unwrap().len();j["bufferViews"].as_array_mut().unwrap().push(json!({"buffer":0,"byteOffset":offset,"byteLength":36}));
        let accessor=j["accessors"].as_array().unwrap().len();j["accessors"].as_array_mut().unwrap().push(json!({"bufferView":view,"componentType":5126,"count":3,"type":"VEC3","min":[0,0,0],"max":[0.25,0,0]}));
        for p in j["meshes"][0]["primitives"].as_array_mut().unwrap(){p["targets"]=json!([{"POSITION":accessor}]);}
        j["meshes"][0]["weights"]=json!([0.25]);j["buffers"][0]["byteLength"]=json!(bin.len());
        let mut header=serde_json::to_vec(&j)?;while header.len()%4!=0{header.push(b' ');}
        let mut model=Vec::new();for word in [0x46546c67u32,2,(28+header.len()+bin.len())as u32,header.len()as u32,0x4e4f534a]{model.extend(word.to_le_bytes());}
        model.extend(&header);model.extend((bin.len()as u32).to_le_bytes());model.extend(0x004e4942u32.to_le_bytes());model.extend(&bin);
        let mut b=Numeric::new(1<<28,1<<29);let(doc,_,_)=crate::scene_asset::reopen_editable_glb_document(&model,&header,&bin,None,&mut b,&c)?;
        let rig=Rig::read(&doc,&j,&bin,&mut b,&c)?;
        let mut track=Track{node:0,path:"weights",times:Vec::new(),values:Vec::new(),width:1};
        track.push(0,24,&[0.25],false)?;track.push(1,24,&[0.5],false)?;track.push(2,24,&[0.5],true)?;
        let derivative=append_tracks(&model,&doc,&j,&bin,&rig,vec![track],&mut b,&c)?;
        let output=gltf::binary::Glb::from_slice(&derivative)?;let new_bin=output.bin.as_deref().unwrap();assert_eq!(new_bin.get(..bin.len()),Some(bin.as_slice()));
        let actual:gltf::Gltf=gltf::Gltf::from_slice(&derivative)?;
        let animation=actual.animations().last().unwrap();let channel=animation.channels().next().unwrap();
        assert_eq!(channel.target().property(),gltf::animation::Property::MorphTargetWeights);
        let reader=channel.reader(|buf|if buf.index()==0{Some(new_bin)}else{None});
        match reader.read_outputs().unwrap(){gltf::animation::util::ReadOutputs::MorphTargetWeights(w)=>assert_eq!(w.into_f32().collect::<Vec<_>>(),vec![0.25,0.5,0.5]),_=>panic!("actual morph weight accessor shape")}
        let parsed:Value=serde_json::from_slice(&output.json)?;assert_eq!(parsed["meshes"],j["meshes"]);assert_eq!(parsed["nodes"],j["nodes"]);
        Ok(())
    }
    #[test]fn actual_matrix_authored_skin_is_animated_as_editable_trs_without_replacing_original_surfaces()->Result<()>{
        let cancel=AtomicBool::new(false);let source=original()?;let glb=gltf::binary::Glb::from_slice(&source)?;
        let bin=glb.bin.as_deref().unwrap();let mut j:Value=serde_json::from_slice(&glb.json)?;
        let (doc,_,_)=crate::scene_asset::reopen_editable_glb_document(&source,&glb.json,bin,None,&mut Numeric::new(1<<28,1<<29),&cancel)?;
        for i in [1usize,2]{
            let matrix=doc.nodes().nth(i).unwrap().transform().matrix();
            let node=j["nodes"][i].as_object_mut().unwrap();for field in ["translation","rotation","scale"]{node.remove(field);}
            node.insert("matrix".into(),json!(matrix.into_iter().flatten().collect::<Vec<_>>()));
        }
        let mut header=serde_json::to_vec(&j)?;while header.len()%4!=0{header.push(b' ');}
        let mut raw=Vec::new();for word in [0x46546c67u32,2,(28+header.len()+bin.len())as u32,header.len()as u32,0x4e4f534a]{raw.extend(word.to_le_bytes());}
        raw.extend(header);raw.extend((bin.len()as u32).to_le_bytes());raw.extend(0x004e4942u32.to_le_bytes());raw.extend(bin);
        let field=(0..16).map(|i|json!([if i/4<2{0.06}else{0.005},0.])).collect::<Vec<_>>();
        let rules=json!([{"strength":1.,"model":{"kind":"Motion","fps":24,"tracks":[field.clone(),field.clone(),field]}}]);
        let (output,witness)=produce(&raw,&rules,4,24,false,false,&mut Numeric::new(1<<28,1<<29),&cancel)?;
        let converted=witness["motion"]["editableOriginalMatrixJoints"]["actualConvertedNodes"].as_array().ok_or("actual converted matrix joint")?;
        assert!(!converted.is_empty());let reopened=gltf::binary::Glb::from_slice(&output)?;
        let derivative:Value=serde_json::from_slice(&reopened.json)?;
        assert_eq!(reopened.bin.as_deref().unwrap().get(..bin.len()),Some(bin));
        assert_eq!(derivative["skins"],j["skins"]);assert_eq!(derivative["meshes"],j["meshes"]);assert_eq!(derivative["materials"],j["materials"]);
        assert_eq!(derivative["nodes"][0],j["nodes"][0]);
        for i in converted{let n=i.as_u64().unwrap() as usize;assert!(derivative["nodes"][n].get("matrix").is_none());assert!(derivative["nodes"][n].get("rotation").is_some());}
        Ok(())
    }
    #[test]fn nonrepresentable_matrix_shear_is_not_silently_converted(){
        let l=Local{translation:[1.,2.,3.],rotation:QID,scale:[2.,-3.,4.]};
        let m=reconstruct(l.translation,l.rotation,l.scale);assert!(matrix_joint_local(m,l).is_ok());
        let mut sheared=m;sheared[0][1]=0.13;assert!(matrix_joint_local(sheared,l).is_err());
    }
    #[test]fn true_cycle_clock_preserves_locomotion_and_closes_relative_pose(){
        let law=Law{strength:1.,fps:4.,closed:true,tracks:vec![vec![Some([0.,0.]);16];4],measured:vec![],adaptive:None};
        let root=vec![Some([0.2,0.5]),Some([0.25,0.5]),Some([0.3,0.5]),Some([0.35,0.5]),Some([0.4,0.5])];
        let limb=vec![Some([0.2,0.2]),Some([0.28,0.1]),Some([0.33,0.2]),Some([0.41,0.3]),Some([0.44,0.2])];
        let shared=law.cycle_travel(&[root.clone(),limb.clone()],[None,Some(0)].as_slice()).unwrap();
        let before=law.point(&root,3,13,4.,false,Some(shared)).unwrap();let after=law.point(&root,4,13,4.,false,Some(shared)).unwrap();
        assert!((after[0]-before[0]-0.05).abs()<1e-12);
        let repeated=law.point(&root,8,13,4.,false,Some(shared)).unwrap();assert!((repeated[0]-0.6).abs()<1e-12);
        let relative=law.point(&limb,8,13,4.,false,Some(shared)).unwrap();assert!((relative[0]-0.6).abs()<1e-12);
        assert_eq!(law.repeat_count(13,4.),3.);
        assert_eq!(law.point(&limb,12,13,4.,true,Some(shared)),limb[0]);assert_eq!(law.point(&limb,4,13,4.,true,Some(shared)),limb[0]);
        assert!((law.point(&limb,1,13,4.,true,Some(shared)).unwrap()[1]-0.1).abs()<1e-12);
        let mut missing=limb.clone();missing[4]=None;
        assert!(law.point(&missing,5,13,4.,false,Some(shared)).is_none());
        assert!(law.point(&missing,1,13,4.,true,Some(shared)).is_none());
    }
    #[test]fn exact_k06_responsive_bank_drives_full_portable_glb_without_optical_flow()->Result<()>{
        use std::{fs::OpenOptions,io::Write};
        let cancel=AtomicBool::new(false);let raw=original()?;let mut b=Numeric::new(1<<28,1<<29);
        let mut bytes=Vec::new();for frame in 0..3{for _ in 0..16{bytes.push(1u8);bytes.extend((frame as f64*0.02).to_le_bytes());bytes.extend(0f64.to_le_bytes());}}
        let sha=format!("{:x}",Sha256::digest(&raw));let meta=json!({"schema":"e04.actual-k06-responsive-bank/1","source":sha,"frames":3,"fps":24,"loop":false,"bytes":bytes.len(),
            "sha256":format!("{:x}",Sha256::digest(&bytes)),"laws":[{"profile":"K06","namespace":"fixture","revision":"b".repeat(64),"sha256":"c".repeat(64),"manifestChunk":"d".repeat(64)}]});
        let path=std::env::temp_dir().join(format!("e04-responsive-{}-{:?}",std::process::id(),std::thread::current().id()));
        let mut file=OpenOptions::new().read(true).write(true).create_new(true).open(&path)?;
        let result=(||->Result<()>{use std::io::{Seek,SeekFrom};file.write_all(&bytes)?;file.sync_all()?;file.seek(SeekFrom::Start(0))?;
            let bank=responsive_bank::Bank::open(file.try_clone()?,&meta,&sha,3,24,false,&mut b,&cancel)?;
            let (new,witness)=produce_with_response(&raw,&json!([]),3,24,false,false,None,Some(bank),&mut b,&cancel)?;
            assert_eq!(witness["motion"]["responsiveK06"]["bankSha256"],meta["sha256"]);assert_eq!(witness["motion"]["responsiveK06"]["opticalFlowClaimed"],false);
            assert_eq!(witness["motion"]["rootTravelObserved"],false);assert_eq!(witness["motion"]["rootTravelChannelChanged"],true);
            let original=gltf::binary::Glb::from_slice(&raw)?;let changed=gltf::binary::Glb::from_slice(&new)?;
            let bin=original.bin.as_deref().unwrap();assert_eq!(changed.bin.as_deref().unwrap().get(..bin.len()),Some(bin));Ok(())
        })();let _=std::fs::remove_file(path);result
    }
    #[test]fn exact_source_scoped_preparation_keys_do_not_alias_rest_and_animation(){
        let source="a".repeat(64);let q=json!({"mode":"general-rig-render","sourceSha256":source,"rest":true,"offset":0,"count":1});
        let mut next=q.clone();next["offset"]=json!(9);next["count"]=json!(4);assert_eq!(cache_key(&q),cache_key(&next));
        next["rest"]=json!(false);assert_ne!(cache_key(&q),cache_key(&next));next["sourceSha256"]=json!("b".repeat(64));
        assert_ne!(cache_key(&q),cache_key(&next));next["sourceSha256"]=json!("../invalid");assert!(cache_key(&next).is_none());
    }
    #[test]fn actual_cached_general_rig_raster_is_byte_exact_and_avoids_preparation_work()->Result<()>{
        let c=AtomicBool::new(false);let raw=original()?;
        let q=json!({"width":32,"height":32,"count":2,"offset":0,"fps":24,"rest":true});
        let mut a=Numeric::new(1<<28,1<<29);let mut retained=None;
        let first=render(&raw,raw.len(),&q,None,None,&mut retained,&mut a,&c)?;
        let source=retained.take().ok_or("actual decoded reusable scene")?;
        let bytes=source.resident_bytes()?;assert!(bytes>0);
        let mut b=Numeric::new((1<<28)-bytes,1<<29);
        let again=render(&[],raw.len(),&q,None,Some(source),&mut retained,&mut b,&c)?;
        for field in ["orderedRgba","sha256","frames","cameraSha256"]{assert_eq!(first[field],again[field]);}
        assert_eq!(first["nativePreparationReused"],false);assert_eq!(again["nativePreparationReused"],true);
        assert!(retained.is_none());assert!(b.work<a.work,"{} -> {}",a.work,b.work);Ok(())
    }
    #[test]fn actual_stage_camera_raster_changes_with_lens_and_preserves_known_plane_depth()->Result<()>{
        let c=AtomicBool::new(false);let raw=original()?;let mut q=json!({"width":48,"height":48,"count":1,"offset":0,"fps":24,"rest":true,"stagePlacements":[[0.,0.,-0.5,0.65,0.,0.,0.]]});
        let mut a=Numeric::new(1<<28,1<<29);let mut retained=None;
        let first=render(&raw,raw.len(),&q,Some(&[[0.,0.,1.,0.,0.,0.,90.]]),None,&mut retained,&mut a,&c)?;
        assert!(first["actualFrontDepthBeforeDeclaredPlane"].as_u64().unwrap()>0);
        let source=retained.take().ok_or("actual native stage source")?;let bytes=source.resident_bytes()?;
        let mut b=Numeric::new((1<<28)-bytes,1<<29);
        let changed=render(&[],raw.len(),&q,Some(&[[0.12,0.,1.,0.,0.,15.,60.]]),Some(source.clone()),&mut retained,&mut b,&c)?;
        assert_ne!(first["sha256"],changed["sha256"]);assert_ne!(first["cameraSha256"],changed["cameraSha256"]);
        assert!(changed["actualFrontDepthBeforeDeclaredPlane"].as_u64().unwrap()>0);
        // Explicit fixture moves the actual native model behind the known
        // backdrop plane; no opaque rendered subject may leak through it.
        q["stagePlacements"]=json!([[0.,0.,0.5,0.65,0.,0.,0.]]);
        let mut b=Numeric::new((1<<28)-bytes,1<<29);
        let hidden=render(&[],raw.len(),&q,Some(&[[0.,0.,1.,0.,0.,0.,90.]]),Some(source),&mut retained,&mut b,&c)?;
        assert_eq!(hidden["actualFrontDepthBeforeDeclaredPlane"],0);assert!(hidden["actualFrontDepthBeyondDeclaredPlane"].as_u64().unwrap()>0);
        assert_eq!(hidden["learnedPlateMetricDepthKnown"],false);Ok(())
    }
    #[test]fn shared_clip_camera_cut_does_not_restart_the_actual_skinned_motion()->Result<()>{
        let c=AtomicBool::new(false);let raw=original()?;let mut numeric=Numeric::new(1<<28,1<<29);
        let field=(0..16).map(|i|json!([if i/4<2{0.06}else{0.005},0.])).collect::<Vec<_>>();
        let rules=json!([{"strength":1.,"model":{"kind":"Motion","fps":24,"tracks":[field.clone(),field.clone(),field]}}]);
        let (output,_)=produce(&raw,&rules,4,24,false,false,&mut numeric,&c)?;
        let mut q=json!({"width":48,"height":48,"count":1,"offset":0,"fps":24,"stagePlacements":[[0.,0.,-0.5,0.65,0.,0.,0.]]});
        let camera=[[0.,0.,1.,0.,0.,0.,90.]];
        let mut retained=None;let mut b=Numeric::new(1<<28,1<<29);
        let first=render(&output,output.len(),&q,Some(&camera),None,&mut retained,&mut b,&c)?;
        let source=retained.take().ok_or("actual decoded rig fixture")?;
        let mut b=Numeric::new(1<<28,1<<29);q["offset"]=json!(2);
        let uninterrupted=render(&[],output.len(),&q,Some(&camera),Some(source.clone()),&mut retained,&mut b,&c)?;
        let mut b=Numeric::new(1<<28,1<<29);q["offset"]=json!(0);q["clipOffset"]=json!(2);
        let next_cut=render(&[],output.len(),&q,Some(&camera),Some(source),&mut retained,&mut b,&c)?;
        assert_eq!(next_cut["offset"],0);assert_eq!(next_cut["clipOffset"],2);
        assert_eq!(next_cut["sha256"],uninterrupted["sha256"]);assert_ne!(next_cut["sha256"],first["sha256"]);
        Ok(())
    }
    #[test]fn shared_clip_accepts_exact_portable_final_frame_and_rejects_later_ticks()->Result<()>{
        let signal=AtomicBool::new(false);let raw=original()?;let mut b=Numeric::new(1<<28,1<<29);
        let glb=gltf::binary::Glb::from_slice(&raw)?;let bin=glb.bin.as_deref().unwrap();
        let(doc,j,_)=crate::scene_asset::reopen_editable_glb_document(&raw,&glb.json,bin,None,&mut b,&signal)?;
        let rig=Rig::read(&doc,&j,bin,&mut b,&signal)?;
        let node=doc.nodes().find(|n|n.name()==Some("tip")).unwrap().index();
        let mut track=Track{node,path:"rotation",width:4,times:Vec::new(),values:Vec::new()};
        track.push(0,30,&[0.,0.,0.,1.],true)?;
        track.push(3,30,&qstep([1.,0.,0.],0.1).map(|v|v as f32),true)?;
        assert!(f64::from(track.times[1])<3f64/30.);
        let output=append_tracks_checked(&raw,&doc,&j,bin,&rig,vec![track],&BTreeSet::from([(node,"rotation")]),&mut b,&signal,|_,_,_,_|Ok(()))?;
        let mut q=json!({"width":32,"height":32,"count":1,"offset":3,"fps":30});
        let mut retained=None;let mut b=Numeric::new(1<<28,1<<29);
        let uninterrupted=render(&output,output.len(),&q,None,None,&mut retained,&mut b,&signal)?;
        let source=retained.take().ok_or("actual decoded rig fixture")?;
        let mut b=Numeric::new(1<<28,1<<29);q["offset"]=json!(0);q["clipOffset"]=json!(3);
        let last=render(&[],output.len(),&q,None,Some(source.clone()),&mut retained,&mut b,&signal)?;
        assert_eq!(last["sha256"],uninterrupted["sha256"]);
        let mut b=Numeric::new(1<<28,1<<29);q["clipOffset"]=json!(4);
        assert!(render(&[],output.len(),&q,None,Some(source),&mut retained,&mut b,&signal).is_err());
        Ok(())
    }
    fn enclosing_fixture()->Result<Vec<u8>>{
        let raw=original()?;let glb=gltf::binary::Glb::from_slice(&raw)?;let mut j:Value=serde_json::from_slice(&glb.json)?;
        let mut bin=glb.bin.as_deref().unwrap().to_vec();
        let positions=[-2f32,-1.,-0.5,4.,-1.,0.5,1.,6.,0.];
        for (i,p) in positions.into_iter().enumerate(){bin[i*4..i*4+4].copy_from_slice(&p.to_le_bytes());}
        j["accessors"][0]["min"]=json!([-2,-1,-0.5]);j["accessors"][0]["max"]=json!([4,6,0.5]);
        let mut head=serde_json::to_vec(&j)?;while head.len()%4!=0{head.push(b' ');}let total=28+head.len()+bin.len();
        let mut out=Vec::new();for v in [0x46546c67u32,2,total as u32,head.len()as u32,0x4e4f534a]{out.extend_from_slice(&v.to_le_bytes());}
        out.extend(head);out.extend_from_slice(&(bin.len()as u32).to_le_bytes());out.extend_from_slice(&0x004e4942u32.to_le_bytes());out.extend(bin);Ok(out)
    }
    #[test]fn actual_rendered_opening_receipt_rederives_the_same_registered_projection()->Result<()>{
        let cancel=AtomicBool::new(false);let raw=enclosing_fixture()?;let mut numeric=Numeric::new(1<<28,1<<29);
        let stage=[[0.1,-0.05,1.3,-0.02,0.04,18.,68.]];
        let q=json!({"width":120,"height":80,"count":1,"offset":0,"fps":24,"rest":true,"registerOpening":true,
            "sourceSha256":format!("{:x}",Sha256::digest(&raw)),"stagePlacements":[[0.02,0.0,-0.55,0.9,17.,-24.,5.]]});
        let mut retained=None;let observed=render(&raw,raw.len(),&q,Some(&stage),None,&mut retained,&mut numeric,&cancel)?;
        let mut record=observed["openingRegistration"].clone();assert_eq!(record["rasterSha256"],observed["sha256"]);
        record["guideOpeningSha256"]=record["rasterSha256"].clone();
        let glb=gltf::binary::Glb::from_slice(&raw)?;let bin=glb.bin.as_deref().unwrap();let mut b=Numeric::new(1<<28,1<<29);
        let (doc,j,_)=crate::scene_asset::reopen_editable_glb_document(&raw,&glb.json,bin,None,&mut b,&cancel)?;
        let rig=Rig::read(&doc,&j,bin,&mut b,&cancel)?;
        let camera=registered::Projection::read(&record,&raw,&rig,&doc,bin,&mut b,&cancel)?;
        assert!(rig.joints.iter().all(|i|camera.screen(origin(rig.rest[*i])).is_some()));
        Ok(())
    }
    #[test]fn registered_original_projection_drives_portable_motion_and_rejects_changed_camera()->Result<()>{
        let c=AtomicBool::new(false);let raw=enclosing_fixture()?;let mut b=Numeric::new(1<<28,1<<29);
        let glb=gltf::binary::Glb::from_slice(&raw)?;let bin=glb.bin.as_deref().unwrap();
        let (doc,j,_)=crate::scene_asset::reopen_editable_glb_document(&raw,&glb.json,bin,None,&mut b,&c)?;
        let rig=Rig::read(&doc,&j,bin,&mut b,&c)?;let bounds=registered::bounds(&rig,&doc,bin,&mut b,&c)?;
        assert_eq!(bounds,[[-2.,-1.,-0.5],[4.,6.,0.5]]);
        let center=scale(add(bounds[0],bounds[1]),0.5);let diag=norm(sub(bounds[1],bounds[0]));
        let pose=[0.1,-0.05,1.3,-0.02,0.04,18.,68.];let placement=[0.02,0.0,-0.55,0.9,17.,-24.,5.];
        let camera=stage::StageCamera::new(pose,placement,center,diag,diag)?.value()?;
        // Camera/geometry are actual source-derived, but the small source
        // fixture can replace the full renderer's raster receipt boundary.
        let record=json!({"schema":"e04.actual-model-opening-camera/1","originalSha256":format!("{:x}",Sha256::digest(&raw)),
            "rasterSha256":"a".repeat(64),"guideOpeningSha256":"a".repeat(64),"modelBounds":bounds,"stagePose":pose,"placement":placement,"camera":camera,"canvas":[120,80]});
        let projection=registered::Projection::read(&record,&raw,&rig,&doc,bin,&mut b,&c)?;
        let root=origin(rig.rest[rig.joints[0]]);let initial=projection.screen(root).ok_or("actual original root in registered camera")?;
        assert_ne!(initial,[0.5,0.9]);
        let field=(0..16).map(|i|json!([if i/4<2{0.018}else{0.005},0.007])).collect::<Vec<_>>();
        let mut rule=json!([{"strength":1.,"model":{"kind":"Motion","fps":24,"tracks":[field.clone(),field.clone(),field]}}]);
        let (generic,_)=produce(&raw,&rule,4,24,false,false,&mut Numeric::new(1<<28,1<<29),&c)?;
        rule[0]["model"]["registeredOpening"]=record.clone();
        let (actual,witness)=produce(&raw,&rule,4,24,false,false,&mut Numeric::new(1<<28,1<<29),&c)?;
        assert_ne!(actual,generic);assert_eq!(witness["motion"]["actualOpeningProjection"]["projectedOpeningJoints"],2);
        assert!(witness["motion"]["projectedSquaredErrorAfter"].as_f64().unwrap()<=witness["motion"]["projectedSquaredErrorBefore"].as_f64().unwrap());
        let final_=gltf::binary::Glb::from_slice(&actual)?;assert_eq!(final_.bin.as_deref().unwrap().get(..bin.len()),Some(bin));
        rule[0]["model"]["registeredOpening"]["camera"]["verticalFovDegrees"]=json!(95.);
        assert!(produce(&raw,&rule,4,24,false,false,&mut Numeric::new(1<<28,1<<29),&c).is_err());
        Ok(())
    }
    #[test]fn actual_position_motion_field_changes_the_portable_joint_trajectory()->Result<()>{
        let cancel=AtomicBool::new(false);let raw=original()?;let mut pixels=Vec::new();let mut field=Vec::new();
        for k in 0..16{let x=15+25*(k%4)+if k%2==0{4}else{-4};let y=8+27*(k/4)+if k/4%2==0{-4}else{4};
            let p=[(x as f64+0.5)/100.,(y as f64+0.5)/100.];pixels.push(json!([x,y]));field.push(json!([0.025*p[0]-0.06*p[1],0.01+0.025*p[1]]));}
        let mut rules=json!([{"strength":1.,"model":{"kind":"Motion","fps":24,"tracks":[field.clone(),field.clone(),field]}}]);
        let (old,_)=produce(&raw,&rules,4,24,false,false,&mut Numeric::new(1<<28,1<<29),&cancel)?;
        let intervals=(0..3).map(|i|json!({"sourceAnchorPixels":pixels,"reciprocalMargins":vec![1.;16],
            "windowSourceSha256":"a".repeat(64),"windowEvidenceDigest":"b".repeat(64),"windowFrames":4,"windowInterval":i})).collect::<Vec<_>>();
        rules[0]["model"]["observedRasterAnchors"]=json!({"schema":"e04.actual-reciprocal-anchors/1","canvas":[100,100],"intervals":intervals,"independentMotionCapture":false});
        let (new,witness)=produce(&raw,&rules,4,24,false,false,&mut Numeric::new(1<<28,1<<29),&cancel)?;
        let fit=&witness["motion"]["actualRasterAnchorFit"];
        assert!(fit["selectedIntervals"].as_u64().unwrap()>0);
        assert!(fit["actualJointPathIntervals"].as_u64().unwrap()>0,"{fit}");
        assert_ne!(old,new);let original=gltf::binary::Glb::from_slice(&raw)?;let actual=gltf::binary::Glb::from_slice(&new)?;
        let original=original.bin.as_deref().unwrap();assert_eq!(actual.bin.as_deref().unwrap().get(..original.len()),Some(original));
        println!("actual portable trajectory fit {fit}");Ok(())
    }
    #[test]fn temporary_unobserved_branch_keeps_parent_search_without_claiming_hidden_motion()->Result<()>{
        use std::{fs::OpenOptions,io::Write};
        let cancel=AtomicBool::new(false);let mut b=Numeric::new(1<<28,1<<29);
        let field=vec![Some([0.1,0.]);16];let law=Law{strength:1.,fps:24.,closed:false,tracks:vec![field;4],measured:Vec::new(),adaptive:None};
        let mut bytes=b"A4V1".to_vec();for v in [16u32,16,5]{bytes.extend(v.to_le_bytes());}
        for f in 0..5{let mut mask=[0u8;32];for y in 0..16{for x in 0..16{
            // The child is not visible at the second presentation
            // sample. Root is visible throughout the real source.
            if y>=8&&f==1{continue;}let at=y*16+x;mask[at/8]|=1<<(at%8);
        }}bytes.extend(mask);}
        let path=std::env::temp_dir().join(format!("e04-joint-vis-{}-{:?}",std::process::id(),std::thread::current().id()));
        let mut file=OpenOptions::new().read(true).write(true).create_new(true).open(&path)?;
        let result=(||->Result<()>{
            file.write_all(&bytes)?;file.sync_all()?;
            let metadata=json!({"schema":"e04.actual-source-visibility/1","width":16,"height":16,"frames":5,
                "alphaThreshold":128,"bytes":bytes.len(),"sha256":format!("{:x}",Sha256::digest(&bytes))});
            let rest=[[0.2,0.2],[0.2,0.6]];let parents=[None,Some(0)];
            let (unmasked,_)=law.paths(&rest,&parents,&mut b,&cancel)?;
            let bank=visibility::Visibility::open(file.try_clone()?,&metadata,&mut b,&cancel)?;
            let (actual,_,proof)=law.paths_visible(&rest,&parents,bank,&mut b,&cancel)?;
            assert_eq!(actual[0],unmasked[0]);assert!(unmasked[1].iter().all(Option::is_some));
            assert_eq!(actual[1][1],None);assert_eq!(actual[1][2],None);
            assert!((actual[1][3].unwrap()[0]-0.5).abs()<1e-12);assert_eq!(proof["regainedAdjacentRasterSupport"],1);
            assert_eq!(proof["sourceUnsupportedJointIntervals"],1);assert_eq!(proof["destinationUnsupportedJointIntervals"],1);
            assert_eq!(proof["exactConsumedBankVerified"],true);println!("actual visibility path proof {proof}");Ok(())
        })();let _=std::fs::remove_file(path);result
    }
    #[test]fn exact_source_visibility_changes_the_portable_articulation_without_a_mesh_replacement()->Result<()>{
        use std::{fs::OpenOptions,io::Write};
        let cancel=AtomicBool::new(false);let raw=original()?;let mut b=Numeric::new(1<<28,1<<29);
        let field=(0..16).map(|i|json!([if i/4<2{0.06}else{0.005},0.])).collect::<Vec<_>>();
        let mut rules=json!([{"strength":1.,"model":{"kind":"Motion","fps":24,"tracks":[field.clone(),field.clone(),field.clone(),field]}}]);
        let (old,_)=produce(&raw,&rules,5,24,false,false,&mut b,&cancel)?;
        let mut bytes=b"A4V1".to_vec();for v in [16u32,16,5]{bytes.extend(v.to_le_bytes());}
        for f in 0..5{let mut mask=[0xffu8;32];if f==1||f==2{mask[..16].fill(0);}bytes.extend(mask);}
        let source_sha=format!("{:x}",Sha256::digest(&bytes));
        rules[0]["model"]["visibilityBank"]=json!({"schema":"e04.actual-source-visibility/1","width":16,"height":16,"frames":5,
            "alphaThreshold":128,"bytes":bytes.len(),"sha256":source_sha});
        let intervals=(0..4).map(|i|json!({"sourceAnchorPixels":vec![Value::Null;16],"reciprocalMargins":vec![Value::Null;16],
            "windowSourceSha256":"a".repeat(64),"windowEvidenceDigest":"b".repeat(64),"windowFrames":5,"windowInterval":i})).collect::<Vec<_>>();
        rules[0]["model"]["observedRasterAnchors"]=json!({"schema":"e04.actual-reciprocal-anchors/1","canvas":[16,16],"intervals":intervals,"independentMotionCapture":false});
        let path=std::env::temp_dir().join(format!("e04-glb-vis-{}-{:?}",std::process::id(),std::thread::current().id()));
        let mut file=OpenOptions::new().read(true).write(true).create_new(true).open(&path)?;
        let result=(||->Result<()>{
            file.write_all(&bytes)?;file.sync_all()?;
            let (new,receipt)=produce_with_visibility(&raw,&rules,5,24,false,false,Some(file.try_clone()?),&mut Numeric::new(1<<28,1<<29),&cancel)?;
            let proof=&receipt["motion"]["sourceVisibility"];assert_eq!(proof["bank"]["bankSha256"],source_sha);
            assert!(proof["sourceUnsupportedJointIntervals"].as_u64().unwrap()>0);
            assert!(proof["destinationUnsupportedJointIntervals"].as_u64().unwrap()>0);
            assert_ne!(old,new);let original=gltf::binary::Glb::from_slice(&raw)?;let actual=gltf::binary::Glb::from_slice(&new)?;
            let original=original.bin.as_deref().unwrap();assert_eq!(actual.bin.as_deref().unwrap().get(..original.len()),Some(original));
            println!("actual portable visibility-conditioned pose {proof}");Ok(())
        })();let _=std::fs::remove_file(path);result
    }
    #[test]fn arbitrary_original_rest_hierarchy_and_portable_material_bytes_survive_actual_animation()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<28,1<<29);let raw=original()?;
        let header=gltf::binary::Glb::from_slice(&raw)?;let bin=header.bin.as_deref().unwrap();let (doc,j,_)=crate::scene_asset::reopen_editable_glb_document(&raw,&header.json,bin,None,&mut b,&c)?;
        let rig=Rig::read(&doc,&j,bin,&mut b,&c)?;assert_eq!(rig.joints,vec![2,1]);assert!(rig.bind_error<1e-5);
        let target_pose=rig.world(&[qstep([0.,0.,1.],0.5),QID],&mut b,&c)?;
        let targets=rig.joints.iter().map(|&i|Some(origin(target_pose[i]))).collect::<Vec<_>>();
        let (_,prior,improved)=solve(&rig,&[QID,QID],&targets,1.5,&mut b,&c)?;assert!(improved<prior*0.1,"{prior} -> {improved}");
        let field=(0..16).map(|i|json!([if i/4<2{0.06}else{0.005},0.])).collect::<Vec<_>>();
        let rules=json!([{"strength":1.,"model":{"kind":"Motion","fps":24,"tracks":[field.clone(),field.clone(),field]}}]);
        let (output,witness)=produce(&raw,&rules,4,24,false,false,&mut b,&c)?;
        let result=gltf::binary::Glb::from_slice(&output)?;assert_eq!(result.bin.as_ref().unwrap().get(..bin.len()),Some(bin));
        let parsed:Value=serde_json::from_slice(&result.json)?;assert_eq!(parsed["materials"],j["materials"]);assert_eq!(parsed["skins"],j["skins"]);assert_eq!(parsed["nodes"].as_array().unwrap()[..3],j["nodes"].as_array().unwrap()[..]);
        assert!(parsed["animations"].as_array().unwrap().last().unwrap()["channels"].as_array().unwrap().iter().any(|c|c["target"]["path"]=="rotation"));
        assert_eq!(parsed["animations"].as_array().unwrap().last().unwrap()["channels"].as_array().unwrap().len()>1,true);
        assert!(witness["motion"]["projectedSquaredErrorAfter"].as_f64().unwrap()<=witness["motion"]["projectedSquaredErrorBefore"].as_f64().unwrap());Ok(())
    }
}
