//! Native E04 optional continuous portable playback of actual solved poses.
//! Presentation samples and authored frame holds remain exact; no new
//! observations, interpolated reference evidence or new learned joint keys.
//! Only a complete retained scene whose sampled geometry has no newly
//! introduced/lost transverse intersections or collapsing face admits this
//! representation. The old discrete native clip remains the fallback.
use super::*;
use crate::native_geometry::{Bvh,Triangle};
#[path="native_animation_swept_translation.rs"]mod swept_translation;

pub(super) struct Candidate{pub tracks:Vec<Track>,pub report:Value,pub bytes:u64}
pub(super) fn sample(t:&Track,scheme:&str,time:f64)->Result<Vec<f32>>{
    crate::scene_asset::sample_portable_pose(&t.times,&t.values,t.width,t.path=="rotation",scheme=="LINEAR",time)
}
fn identical_rotation(a:&[f32],z:&[f32])->Result<bool>{
    let a=qnormalize(std::array::from_fn(|i|f64::from(a[i])))?;
    let z=qnormalize(std::array::from_fn(|i|f64::from(z[i])))?;
    Ok(a.iter().zip(z).map(|(a,z)|a*z).sum::<f64>().abs()>=1.-8.*f64::EPSILON)
}
fn presentation_same(a:&[f32],z:&[f32],track:&Track)->Result<bool>{
    if track.path=="rotation"{identical_rotation(a,z)}else{Ok(a==z)}
}
fn dense(source:&Track,frames:usize,fps:usize,b:&mut Numeric,c:&AtomicBool)->Result<Option<Track>>{
    if !matches!((source.path,source.width),("rotation",4)|("translation",3))||source.times.is_empty(){return Ok(None);}
    let extent=frames.checked_add(1).and_then(|n|n.checked_mul(2)).ok_or("E_LIMIT: exact dense portable clock")?;
    let mut track=Track{node:source.node,path:source.path,times:Vec::new(),values:Vec::new(),width:source.width};
    track.times.try_reserve_exact(extent)?;
    track.values.try_reserve_exact(extent.checked_mul(source.width).ok_or("E_LIMIT: exact dense portable samples")?)?;
    let mut push=|at:f32,value:&[f32]|->Result<bool>{
        if !at.is_finite()||track.times.last().is_some_and(|&old|at<old){return Ok(false);}
        if track.times.last()==Some(&at){return presentation_same(&track.values[track.values.len()-source.width..],value,source);}
        track.times.push(at);track.values.extend_from_slice(value);Ok(true)
    };
    for frame in 0..=frames{
        b.charge(96,c)?;
        let time=frame as f64/fps as f64;
        let value=sample(source,"STEP",time)?;
        // Rational presentation can lie between two binary32 key times.
        // Bracket it with the same exact value, rather than allowing LINEAR
        // interpolation to move an already approved presentation by one ULP.
        let a=retarget::clock_portable(time,false);let z=retarget::clock_portable(time,true);
        if !push(a,&value)?||!push(z,&value)?{return Ok(None);}
    }
    drop(push);
    for frame in 0..=frames{
        b.charge(96,c)?;
        let time=frame as f64/fps as f64;
        let a=sample(source,"STEP",time)?;
        let z=sample(&track,"LINEAR",time)?;
        if !presentation_same(&a,&z,source)?{return Ok(None);}
    }
    Ok(Some(track))
}
fn triangles(stage:&contact_stage::Stage,rig:&Rig,tracks:&[Track],linear:&BTreeSet<(usize,&'static str)>,time:f64,b:&mut Numeric,c:&AtomicBool)->Result<Vec<Triangle>>{
    let mut posed=rig.clone();let mut delta=vec![QID;rig.joints.len()];
    let mut seen=BTreeSet::new();
    for track in tracks{
        b.charge(96,c)?;
        // The global root moves all selected source geometry equally. Its
        // rigid translation cancels in area and contact incidence tests.
        if track.node==usize::MAX&&track.path=="translation"{continue;}
        if !seen.insert((track.node,track.path)){return Err("E_BINDING: duplicate generated joint trajectory".into());}
        let slot=rig.joint_index.get(track.node).copied().flatten().ok_or("E_BINDING: actual interpolated source joint")?;
        let local=rig.animated[track.node].unwrap();
        let value=sample(track,if linear.contains(&(track.node,track.path)){"LINEAR"}else{"STEP"},time)?;
        if track.path=="rotation"{
            let q=qnormalize(std::array::from_fn(|i|f64::from(value[i])))?;
            let rest=local.rotation;
            delta[slot]=qnormalize(qmul(q,[-rest[0],-rest[1],-rest[2],rest[3]]))?;
        }else if track.path=="translation"{
            posed.animated[track.node]=Some(Local{translation:std::array::from_fn(|i|f64::from(value[i])),..local});
        }else{return Err("E_CAPABILITY: source triangle interpolation requires native rotation/translation tracks".into());}
    }
    stage.interpolation_geometry(&posed,&delta,b,c)
}
fn area(t:Triangle)->f64{norm(cross(sub(t[1],t[0]),sub(t[2],t[0])))}
fn surface_admits(a:&[Triangle],z:&[Triangle],v:&[Triangle],b:&mut Numeric,c:&AtomicBool)->Result<bool>{
    if a.len()!=z.len()||a.len()!=v.len()||a.is_empty(){return Ok(false);}
    for ((a,z),v)in a.iter().zip(z).zip(v){
        b.charge(96,c)?;
        let (a,z,v)=(area(*a),area(*z),area(*v));
        if !a.is_finite()||!z.is_finite()||!v.is_finite()||a<=0.||z<=0.||v<=f64::EPSILON.sqrt()*a.min(z){return Ok(false);}
    }
    Ok(true)
}
fn proof(stage:&contact_stage::Stage,rig:&Rig,source:&[Track],candidate:&[Track],linear:&BTreeSet<(usize,&'static str)>,frames:usize,fps:usize,b:&mut Numeric,c:&AtomicBool)->Result<Option<(usize,usize,usize,usize)>>{
    let discrete=BTreeSet::new();
    let faces=stage.face_roster();
    // Distinct per-face domains deliberately include same-component
    // transverse intersections, rather than overlooking self crossings.
    // The exact predicate rejects ordinary coplanar/tangent contacts.
    b.reserve((faces.len()as u64).checked_mul(384).and_then(|n|n.checked_add((rig.locals.len()as u64).checked_mul(2048)?)).ok_or("E_LIMIT: complete interpolated source geometry")?)?;
    let domains=(0..faces.len()).collect::<Vec<_>>();
    let mut checked=0usize;let mut held=0usize;let mut nominated_checked=0usize;let mut nomination_deferred=0usize;
    for frame in 0..frames{
        let at=frame as f64/fps as f64;let end=(frame+1)as f64/fps as f64;
        // Exact held local coefficients imply identical posed surfaces
        // throughout the interval. Global translation moves all selected
        // geometry together. Avoid rebuilding the same complete BVH.
        let mut unchanged=true;
        for t in source.iter().filter(|t|t.node!=usize::MAX){
            b.charge(96,c)?;
            if sample(t,"STEP",at)?!=sample(t,"STEP",end)?{unchanged=false;break;}
        }
        if unchanged{
            if frame==0{
                let valid=b.with_live_scope(|b|->Result<bool>{
                    let a=triangles(stage,rig,source,&discrete,at,b,c)?;
                    surface_admits(&a,&a,&a,b,c)
                })?;
                if !valid{return Ok(None);}
            }
            held=held.checked_add(1).ok_or("E_LIMIT: exact unchanged pose intervals")?;
            continue;
        }
        let passed=b.with_live_scope(|b|->Result<bool>{
            let a=triangles(stage,rig,source,&discrete,at,b,c)?;
            let z=triangles(stage,rig,source,&discrete,end,b,c)?;
            if !surface_admits(&a,&z,&a,b,c)?||!surface_admits(&a,&z,&z,b,c)?{return Ok(false);}
            let first=Bvh::build(a.len(),8,|i|Ok(a[i]),b,c)?;
            let last=Bvh::build(z.len(),8,|i|Ok(z[i]),b,c)?;
            // A changing endpoint contact has no independent intermediate
            // law. Keep the existing sampled representation for this clip.
            if first.cross_transverse_delta(&last,faces,&domains,b,c)?["sameExactFaceContactIncidence"]!=true{return Ok(false);}
            let last_bytes=last.resident_bytes();drop(last);b.release(last_bytes);
            let mut probe_tree=Bvh::build(z.len(),8,|i|Ok(z[i]),b,c)?;
            // Evaluate actual interval interiors, including both sides of
            // the center, not just endpoint/midpoint equality. This remains
            // a sampled observation, not a continuous swept bound.
            for phase in [0.25,0.5,0.75]{
                let t=at+(end-at)*phase;
                let v=triangles(stage,rig,candidate,linear,t,b,c)?;
                if !surface_admits(&a,&z,&v,b,c)?{return Ok(false);}
                probe_tree.refit(|i|Ok(v[i]),b,c)?;
                let changed=first.cross_transverse_delta(&probe_tree,faces,&domains,b,c)?;
                if changed["sameExactFaceContactIncidence"]!=true{return Ok(false);}
                checked=checked.checked_add(1).ok_or("E_LIMIT: actual intermediate pose incidence")?;
            }
            // A fast, small translated element may cross another actual face
            // entirely between quarter-frame probes. Partition the actual
            // authored portable clock before nominating swept translation
            // events. Never assume a varying rotation or STEP jump affine.
            let mut cells=vec![at,end];for t in candidate.iter().filter(|t|t.node!=usize::MAX){
                let from=t.times.partition_point(|v|f64::from(*v)<=at);let to=t.times.partition_point(|v|f64::from(*v)<end);
                for &clock in &t.times[from..to]{b.charge(4,c)?;b.reserve(8)?;cells.push(f64::from(clock));}}
            b.charge((cells.len()as u64).saturating_mul(1+cells.len().ilog2()as u64),c)?;cells.sort_unstable_by(f64::total_cmp);cells.dedup();
            for times in cells.windows(2){let(lo,hi)=(times[0],times[1]);let mut affine=true;let mut translation=false;
                for track in candidate.iter().filter(|t|t.node!=usize::MAX){b.charge(64,c)?;let lerp=linear.contains(&(track.node,track.path));let mode=if lerp{"LINEAR"}else{"STEP"};
                    let first=sample(track,mode,lo)?;let last=sample(track,mode,hi)?;
                    if track.path=="rotation"{if !identical_rotation(&first,&last)?{affine=false;break;}}
                    else if first!=last{if !lerp{affine=false;break;}translation=true;}
                }
                if !affine||!translation{continue;}
                // This new optional contact nomination may not exhaust the
                // existing presentation proof or force unrelated source
                // scenes into a new low-quality default. Divide remaining
                // work across the unprocessed picture intervals; resource
                // deferral is explicit and never claimed as separation.
                let work_limit=b.max_work;let grant=work_limit.saturating_sub(b.work)/(frames-frame).max(1) as u64/4;
                b.max_work=b.work.saturating_add(grant);
                let observation=b.with_live_scope(|b|->Result<bool>{
                    let start=triangles(stage,rig,candidate,linear,lo,b,c)?;let finish=triangles(stage,rig,candidate,linear,hi,b,c)?;
                    let (_,rejected)=swept_translation::visit_events(&start,&finish,b,c,|phase,b|{
                        let t=lo+(hi-lo)*phase;if !(at..end).contains(&t){return Ok(false);}
                        let v=triangles(stage,rig,candidate,linear,t,b,c)?;
                        if !surface_admits(&a,&z,&v,b,c)?{return Ok(true);}
                        probe_tree.refit(|i|Ok(v[i]),b,c)?;
                        let changed=first.cross_transverse_delta(&probe_tree,faces,&domains,b,c)?;
                        if changed["sameExactFaceContactIncidence"]!=true{return Ok(true);}
                        checked=checked.checked_add(1).ok_or("E_LIMIT: actual intermediate pose incidence")?;
                        nominated_checked=nominated_checked.checked_add(1).ok_or("E_LIMIT: actual swept nominated scene probes")?;
                        Ok(false)
                    })?;Ok(!rejected)
                });b.max_work=work_limit;
                match observation{Ok(true)=>{},Ok(false)=>return Ok(false),Err(e)if ["E_RESOURCE","E_BUDGET","E_LIMIT"].iter().any(|code|e.to_string().contains(code))=>{nomination_deferred=nomination_deferred.checked_add(1).ok_or("E_LIMIT: actual deferred sweep intervals")?;},Err(e)=>return Err(e)}
            }
            Ok(true)
        })?;
        if !passed{return Ok(None);}
    }
    Ok((checked>0||held==frames).then_some((checked,held,nominated_checked,nomination_deferred)))
}
pub(super) fn attempt(rig:&Rig,doc:&gltf::Document,bin:&[u8],source:&[Track],frames:usize,fps:usize,
    subjects:Option<&subject_roots::Roots>,retained_stage:Option<&contact_stage::Stage>,b:&mut Numeric,c:&AtomicBool)->Result<Option<Candidate>>{
    let linear=source.iter().map(|track|(track.node,track.path)).collect::<BTreeSet<_>>();
    attempt_selected(rig,doc,bin,source,&linear,frames,fps,subjects,retained_stage,b,c)
}
/// Actual mixed-source interpolation. An authored STEP channel is never
/// converted just because a different selected source law is continuous.
pub(super) fn attempt_selected(rig:&Rig,doc:&gltf::Document,bin:&[u8],source:&[Track],linear:&BTreeSet<(usize,&'static str)>,frames:usize,fps:usize,
    subjects:Option<&subject_roots::Roots>,retained_stage:Option<&contact_stage::Stage>,b:&mut Numeric,c:&AtomicBool)->Result<Option<Candidate>>{
    if source.is_empty()||linear.is_empty()||source.iter().any(|t|!matches!(t.path,"rotation"|"translation"))||
        linear.iter().any(|k|!source.iter().any(|t|(t.node,t.path)==*k)){return Ok(None);}
    let previous_limit=b.max_work;
    // Leave the actual existing output construction and rendering grant
    // available. The optional alternative must not consume required work.
    b.max_work=b.work.saturating_add(previous_limit.saturating_sub(b.work)/3);
    let result=b.with_live_scope(|b|->Result<Option<Candidate>>{
        let owned;
        let stage=if let Some(stage)=retained_stage{stage}else{
            owned=contact_stage::Stage::read_complete(rig,doc,bin,subjects,b,c)?;
            let Some(stage)=owned.as_ref()else{return Ok(None)};stage
        };
        let bytes=(source.len()as u64).checked_mul(2).and_then(|n|n.checked_mul(frames as u64+1)).and_then(|n|n.checked_mul(32)).ok_or("E_LIMIT: complete portable key bank")?;
        b.reserve(bytes)?;
        let mut candidate=Vec::new();
        for t in source{
            if linear.contains(&(t.node,t.path)){
                let Some(t)=dense(t,frames,fps,b,c)?else{return Ok(None)};
                candidate.push(t);
            }else{candidate.push(t.clone());}
        }
        let Some((samples,held,nominated,deferred))=proof(stage,rig,source,&candidate,linear,frames,fps,b,c)?else{return Ok(None)};
        Ok(Some(Candidate{tracks:candidate,bytes,report:json!({"schema":"asterion.e04-qualified-portable-interpolation/1",
            "sourcePresentationSamples":frames,"observedIntermediatePoseProbes":samples,"sweptTranslationNominatedActualPoseProbes":nominated,"sweptTranslationResourceDeferredIntervals":deferred,"exactUnchangedLocalPoseIntervals":held,"originalSceneTriangleFaces":stage.face_roster().len(),
            "unchangedPresentationSamples":true,"exactOriginalMeshAndSkinPreserved":true,"sameFaceTransverseIncidenceAtProbes":true,
            "allSourceTriangleAreasChecked":true,"sampledPoseInterpolationNotIndependentMotionCapture":true,
            "continuousSweptContactEstablished":false,"penetrationClassified":false,"independentMotionQualityEstablished":false})}))
    });
    b.max_work=previous_limit;
    match result{
        Ok(Some(candidate))=>{if candidate.bytes>b.max_bytes.saturating_sub(b.live_bytes){Ok(None)}else{b.reserve(candidate.bytes)?;Ok(Some(candidate))}},
        Ok(None)=>Ok(None),
        Err(e) if ["E_RESOURCE","E_LIMIT","E_BUDGET","E_CLOCK","E_NUMERIC","E_GEOMETRY: degenerate"].iter().any(|code|e.to_string().contains(code))=>Ok(None),
        Err(e)=>Err(e)
    }
}
/// Check actual emitted glTF interpolation, exact key clock and coefficient
/// bytes, including the derivative-only global travel node when present.
pub(super) fn readback(doc:&gltf::Document,bin:&[u8],expected:&[Track],source_nodes:usize,b:&mut Numeric,c:&AtomicBool)->Result<()>{
    let linear=expected.iter().map(|t|(t.node,t.path)).collect::<BTreeSet<_>>();
    readback_selected(doc,bin,expected,&linear,source_nodes,b,c)
}
pub(super) fn readback_selected(doc:&gltf::Document,bin:&[u8],expected:&[Track],linear:&BTreeSet<(usize,&'static str)>,
    source_nodes:usize,b:&mut Numeric,c:&AtomicBool)->Result<()>{
    let animation=doc.animations().last().ok_or("E_INTEGRITY: actual exported interpolation")?;
    if animation.channels().count()!=expected.len(){return Err("E_INTEGRITY: interpolated native track roster".into());}
    for (channel,t)in animation.channels().zip(expected){
        b.charge(96,c)?;
        let node=if t.node==usize::MAX{source_nodes}else{t.node};
        let property=match t.path{"rotation"=>gltf::animation::Property::Rotation,"translation"=>gltf::animation::Property::Translation,_=>return Err("E_TYPE: interpolated native track property".into())};
        let scheme=if linear.contains(&(t.node,t.path)){gltf::animation::Interpolation::Linear}else{gltf::animation::Interpolation::Step};
        if channel.target().node().index()!=node||channel.target().property()!=property||channel.sampler().interpolation()!=scheme{
            return Err("E_INTEGRITY: interpolated native sampler binding".into());
        }
        let reader=channel.reader(|buffer|if buffer.index()==0{Some(bin)}else{None});
        let times=reader.read_inputs().ok_or("E_INTEGRITY: actual emitted interpolation clock")?;
        if times.len()!=t.times.len()||times.zip(&t.times).any(|(a,&z)|a.to_bits()!=z.to_bits()){return Err("E_INTEGRITY: interpolated native clock changed".into());}
        b.charge((t.times.len()+t.values.len())as u64*8,c)?;
        let exact=|values:&mut dyn Iterator<Item=f32>|->bool{
            t.values.iter().all(|&x|values.next().is_some_and(|v|v.to_bits()==x.to_bits()))&&values.next().is_none()
        };
        let same=match reader.read_outputs(){
            Some(gltf::animation::util::ReadOutputs::Rotations(v))=>exact(&mut v.into_f32().flatten()),
            Some(gltf::animation::util::ReadOutputs::Translations(v))=>exact(&mut v.flatten()),
            _=>false
        };
        if !same{return Err("E_INTEGRITY: actual emitted interpolation changed generated keys".into());}
    }Ok(())
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn retains_sampled_holds_and_brackets_nonbinary_clock()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<20,1<<25);
        let mut t=Track{node:0,path:"translation",times:vec![],values:vec![],width:3};
        t.push(0,3,&[0.,0.,0.],false)?;
        t.push(1,3,&[0.,0.,0.],false)?; // omitted duplicate in ordinary STEP
        t.push(2,3,&[2.,0.,0.],false)?;
        t.push(3,3,&[2.,0.,0.],true)?;
        let z=dense(&t,3,3,&mut b,&c)?.unwrap();
        assert_eq!(sample(&z,"LINEAR",1./3.)?,vec![0.,0.,0.]);
        assert_eq!(sample(&z,"LINEAR",2./3.)?,vec![2.,0.,0.]);
        assert!((sample(&z,"LINEAR",0.5)?[0]-1.).abs()<1e-5);
        assert_eq!(sample(&z,"LINEAR",0.15)?,vec![0.,0.,0.]);Ok(())
    }
    #[test]fn intermediate_collapsed_triangle_rejects_candidate()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<20,1<<20);
        let a=[[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]]];
        let collapsed=[[[0.,0.,0.],[0.5,0.,0.],[1.,0.,0.]]];
        assert!(surface_admits(&a,&a,&a,&mut b,&c)?);
        assert!(!surface_admits(&a,&a,&collapsed,&mut b,&c)?);Ok(())
    }
}
