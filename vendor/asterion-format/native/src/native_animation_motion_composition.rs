//! Reconcile independently admitted donor and Knowledge receiver tracks in
//! the original receiver's local coordinates. No source clip is overwritten.
use super::*;
use gltf::animation::{Property,Interpolation,util::ReadOutputs};

struct Curve{track:Track,linear:bool}
fn property(p:Property)->(&'static str,usize){
    match p{Property::Rotation=>("rotation",4),Property::Translation=>("translation",3),
        Property::Scale=>("scale",3),Property::MorphTargetWeights=>("weights",0)}
}
fn read_curve(channel:gltf::animation::Channel<'_>,bin:&[u8],source_nodes:usize,b:&mut Numeric,c:&AtomicBool)->Result<Curve>{
    let target=channel.target();let node=target.node();
    let ordinal=if node.index()<source_nodes{node.index()}else if node.index()==source_nodes&&node.name()==Some("E04 observed root travel"){usize::MAX}else{
        return Err("E_BINDING: independent motion changed receiver node identity".into());};
    let(path,mut width)=property(target.property());
    let linear=match channel.sampler().interpolation(){Interpolation::Linear=>true,Interpolation::Step=>false,
        _=>return Err("E_BINDING: receiver must emit verified portable linear or sampled step motion".into())};
    let sampler=channel.sampler();
    b.reserve((sampler.input().count()as u64).checked_mul(4).and_then(|n|n.checked_add((sampler.output().count()as u64).checked_mul(16)?)).ok_or("E_LIMIT: composite actual curve residency")?)?;
    let reader=channel.reader(|buffer|if buffer.index()==0{Some(bin)}else{None});
    let times=reader.read_inputs().ok_or("E_INTEGRITY: composite receiver clock")?.collect::<Vec<_>>();
    let values:Vec<f32>=match (path,reader.read_outputs()){
        ("rotation",Some(ReadOutputs::Rotations(v)))=>v.into_f32().flatten().collect(),
        ("translation",Some(ReadOutputs::Translations(v)))|("scale",Some(ReadOutputs::Scales(v)))=>v.flatten().collect(),
        ("weights",Some(ReadOutputs::MorphTargetWeights(v)))=>v.into_f32().collect(),
        _=>return Err("E_TYPE: composite receiver curve accessors".into())};
    if times.is_empty()||times.iter().any(|v|!v.is_finite()||*v<0.)||times.windows(2).any(|p|p[0]>=p[1])||
        values.iter().any(|v|!v.is_finite())||values.len()%times.len()!=0{
        return Err("E_CLOCK: independent actual receiver curve clock".into());}
    if width==0{width=values.len()/times.len();}
    if width==0||times.len().checked_mul(width)!=Some(values.len()){return Err("E_SHAPE: independent actual receiver samples".into());}
    b.charge((values.len()as u64+times.len()as u64).checked_mul(8).ok_or("E_LIMIT: composite curve verification")?,c)?;
    Ok(Curve{track:Track{node:ordinal,path,times,values,width},linear})
}
fn read_last(raw:&[u8],source_nodes:usize,b:&mut Numeric,c:&AtomicBool)->Result<BTreeMap<(usize,&'static str),Curve>>{
    let glb=gltf::binary::Glb::from_slice(raw)?;let bin=glb.bin.as_deref().ok_or("E_INTEGRITY: complete composite input BIN")?;
    let(doc,_,_)=crate::scene_asset::reopen_editable_glb_document(raw,&glb.json,bin,None,b,c)?;
    let animation=doc.animations().last().ok_or("E_EVIDENCE: actual independently derived clip")?;
    let mut result=BTreeMap::new();
    for channel in animation.channels(){let curve=read_curve(channel,bin,source_nodes,b,c)?;let key=(curve.track.node,curve.track.path);
        if result.insert(key,curve).is_some(){return Err("E_BINDING: ambiguous duplicate receiver channel".into());}}
    if result.is_empty(){return Err("E_EVIDENCE: no actual independent receiver channels".into());}
    Ok(result)
}
fn inverse_quat(q:Quat)->Quat{[-q[0],-q[1],-q[2],q[3]]}
fn sample(curve:&Curve,at:f64)->Result<Vec<f64>>{
    let t=&curve.track;
    let last=t.times.partition_point(|v|f64::from(*v)<=at);
    let i=last.saturating_sub(1);let j=last.min(t.times.len()-1);
    let a=&t.values[i*t.width..(i+1)*t.width];let z=&t.values[j*t.width..(j+1)*t.width];
    let u=if curve.linear&&i!=j&&at>=f64::from(t.times[0]){((at-f64::from(t.times[i]))/f64::from(t.times[j]-t.times[i])).clamp(0.,1.)}else{0.};
    if t.path=="rotation"{
        let a=qnormalize(std::array::from_fn(|i|f64::from(a[i])))?;
        let mut z=qnormalize(std::array::from_fn(|i|f64::from(z[i])))?;
        let mut dot=a.iter().zip(z).map(|(x,y)|x*y).sum::<f64>();
        if dot<0.{z=z.map(|v|-v);dot=-dot;}
        let q=if dot>0.9995{qnormalize(std::array::from_fn(|i|a[i]*(1.-u)+z[i]*u))?}else{
            let omega=dot.clamp(-1.,1.).acos();qnormalize(std::array::from_fn(|i|(a[i]*((1.-u)*omega).sin()+z[i]*(u*omega).sin())/omega.sin()))?};
        Ok(q.to_vec())
    }else{Ok(a.iter().zip(z).map(|(&a,&z)|f64::from(a)*(1.-u)+f64::from(z)*u).collect())}
}
fn rest(doc:&gltf::Document,rig:&Rig,node:usize,path:&str,width:usize)->Result<Vec<f64>>{
    if node==usize::MAX&&path=="translation"&&width==3{return Ok(ZERO.to_vec());}
    let target=doc.nodes().nth(node).ok_or("E_BINDING: exact composite receiver node")?;
    if path=="weights"{
        let mesh=target.mesh().ok_or("E_BINDING: composite actual morph receiver")?;
        let v=target.weights().or_else(||mesh.weights()).map(|v|v.iter().copied().map(f64::from).collect::<Vec<_>>()).unwrap_or_else(||vec![0.;width]);
        if v.len()!=width{return Err("E_SHAPE: actual default morph coefficient roster".into());}
        return Ok(v);
    }
    let local=rig.animated.get(node).copied().flatten().ok_or("E_BINDING: exact composite local receiver axes")?;
    Ok(match path{"rotation"=>local.rotation.to_vec(),"translation"=>local.translation.to_vec(),"scale"=>local.scale.to_vec(),_=>return Err("E_TYPE: composite receiver".into())})
}
fn combine(path:&str,base:&[f64],additive:&[f64],rest:&[f64])->Result<Vec<f64>>{
    if base.len()!=additive.len()||base.len()!=rest.len(){return Err("E_SHAPE: actual paired local channels".into());}
    let result=match path{
        "rotation"=>{
            let a=qnormalize(base.try_into()?)?;let k=qnormalize(additive.try_into()?)?;let r=qnormalize(rest.try_into()?)?;
            // Apply K06's parent-local displacement to the donor pose,
            // not its absolute rest orientation. Both inputs retain their
            // independently established receiver-local chart.
            qnormalize(qmul(qmul(k,inverse_quat(r)),a))?.to_vec()
        },
        "scale"=>base.iter().zip(additive).zip(rest).map(|((&a,&k),&r)|a*k/r).collect(),
        _=>base.iter().zip(additive).zip(rest).map(|((&a,&k),&r)|a+k-r).collect(),
    };
    if result.iter().any(|v|!v.is_finite())||path=="scale"&&result.contains(&0.){return Err("E_NUMERIC: incompatible actual composite pose".into());}
    Ok(result)
}
fn changed(path:&str,a:&[f64],z:&[f64])->bool{
    if path=="rotation"{
        let an=a.iter().map(|x|x*x).sum::<f64>().sqrt();let zn=z.iter().map(|x|x*x).sum::<f64>().sqrt();
        an==0.||zn==0.||a.iter().zip(z).map(|(x,y)|x*y).sum::<f64>().abs()/(an*zn)<1.-1e-9
    }
    else{a.iter().zip(z).any(|(x,y)|(x-y).abs()>1e-8)}
}
// Keep the actual serialized receiver event clocks, including subframe
// keys. Restrict the union to the requested covering picture interval. A
// frame-only resample can otherwise entirely erase a short authored gesture.
fn composite_clock<'a>(frames:usize,fps:usize,curves:impl Iterator<Item=&'a Track>,b:&mut Numeric,c:&AtomicBool)->Result<Vec<f32>>{
    if frames<2||fps==0{return Err("E_CLOCK: composed actual film clock".into());}
    let mut keys=Vec::new();
    b.reserve((frames as u64).checked_mul(4).ok_or("E_LIMIT: composite sample clock")?)?;
    keys.try_reserve_exact(frames)?;
    for frame in 0..frames{
        b.charge(16,c)?;
        let exact=frame as f64/fps as f64;let mut clock=exact as f32;
        if f64::from(clock)>exact{clock=f32::from_bits(clock.to_bits()-1);}
        if !clock.is_finite()||keys.last().is_some_and(|v|*v>=clock)||(exact-f64::from(clock))*fps as f64>=0.5{
            return Err("E_CLOCK: composite picture samples cannot remain distinct".into());
        }
        keys.push(clock);
    }
    let end=*keys.last().unwrap();
    for t in curves{
        b.reserve((t.times.len()as u64).checked_mul(4).ok_or("E_LIMIT: source event clock")?)?;
        keys.try_reserve(t.times.len())?;
        for &clock in &t.times{b.charge(16,c)?;if clock<=end{keys.push(clock);}}
    }
    // Sorting finite nonnegative f32 values keeps source event identity exact.
    b.charge((keys.len()as u64).checked_mul(1+u64::from(usize::BITS-keys.len().leading_zeros())).ok_or("E_LIMIT: composite event ordering")?,c)?;
    keys.sort_unstable_by(f32::total_cmp);keys.dedup_by(|a,z|*a==*z);
    Ok(keys)
}
fn compose_overlap(a:&Curve,z:&Curve,reference:&[f64],frames:usize,fps:usize,b:&mut Numeric,c:&AtomicBool)->Result<(Track,bool)>{
    let width=a.track.width;let path=a.track.path;
    let times=composite_clock(frames,fps,[&a.track,&z.track].into_iter(),b,c)?;
    b.reserve((times.len()as u64).checked_mul((width as u64).checked_mul(4).ok_or("E_LIMIT: composed track extent")?).ok_or("E_LIMIT: composed event extent")?)?;
    let mut track=Track{node:a.track.node,path,width,times,values:Vec::new()};
    track.values.try_reserve_exact(track.times.len().checked_mul(width).ok_or("E_LIMIT: composed event extent")?)?;
    let mut contribution=false;
    for &clock in &track.times{
        b.charge((width as u64)*64,c)?;
        let t=f64::from(clock);let av=sample(a,t)?;let zv=sample(z,t)?;
        let composed=combine(path,&av,&zv,reference)?;
        contribution|=changed(path,&av,&composed);
        let mut row=composed.into_iter().map(|v|v as f32).collect::<Vec<_>>();
        if row.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: composed portable sample".into());}
        if path=="rotation"&&track.values.chunks_exact(4).last().is_some_and(|p|p.iter().zip(&row).map(|(x,y)|x*y).sum::<f32>()<0.){
            for x in &mut row{*x=-*x;}
        }
        track.values.extend(row);
    }
    Ok((track,contribution))
}
fn exact_readback(doc:&gltf::Document,bin:&[u8],expected:&[Track],linear:&BTreeSet<(usize,&'static str)>,source_nodes:usize,b:&mut Numeric,c:&AtomicBool)->Result<()>{
    let actual=doc.animations().last().ok_or("E_INTEGRITY: missing composed clip")?;
    if actual.channels().count()!=expected.len(){return Err("E_INTEGRITY: actual composed channel roster".into());}
    for (channel,t) in actual.channels().zip(expected){
        let curve=read_curve(channel,bin,source_nodes,b,c)?;
        let same=|a:&[f32],z:&[f32]|a.len()==z.len()&&a.iter().zip(z).all(|(a,z)|a.to_bits()==z.to_bits());
        if curve.track.node!=t.node||curve.track.path!=t.path||curve.track.width!=t.width||
            curve.linear!=linear.contains(&(t.node,t.path))||!same(&curve.track.times,&t.times)||!same(&curve.track.values,&t.values){
            return Err("E_INTEGRITY: composed clip readback differs".into());}
    }
    Ok(())
}
/// Both intermediate derivatives were independently generated using the exact
/// original receiver. Preserve distinct channels byte-for-byte, and reconcile
/// overlapping local channels with rest-relative displacement on the requested
/// film clock. The final GLB contains only one new composed clip.
pub(super) fn compose(raw:&[u8],donor:&[u8],knowledge:&[u8],frames:usize,fps:usize,closed:bool,b:&mut Numeric,c:&AtomicBool)->Result<(Vec<u8>,Value)>{
    if frames<2||fps==0{return Err("E_CLOCK: composed actual film clock".into());}
    let glb=gltf::binary::Glb::from_slice(raw)?;let bin=glb.bin.as_deref().ok_or("E_TYPE: actual original embedded receiver")?;
    let(doc,j,_)=crate::scene_asset::reopen_editable_glb_document(raw,&glb.json,bin,None,b,c)?;
    let rig=Rig::read(&doc,&j,bin,b,c)?;
    let nodes=doc.nodes().len();
    let mut original=read_last(donor,nodes,b,c)?;let mut selected=read_last(knowledge,nodes,b,c)?;
    let donor_count=original.len();let knowledge_count=selected.len();
    let keys=original.keys().chain(selected.keys()).copied().collect::<BTreeSet<_>>();
    let mut tracks=Vec::new();let mut linear=BTreeSet::new();let mut overlap=0usize;let mut distinct=0usize;let mut contribution=false;
    for key in keys{
        match (original.remove(&key),selected.remove(&key)){
            (Some(a),Some(z))=>{
                overlap+=1;
                let width=a.track.width;
                if width!=z.track.width{return Err("E_SHAPE: incompatible original and K06 receiver channels".into());}
                let reference=rest(&doc,&rig,key.0,key.1,width)?;
                let (track,observed)=compose_overlap(&a,&z,&reference,frames,fps,b,c)?;
                contribution|=observed;
                // Two continuous source lanes stay continuous. Mixed
                // LINEAR/STEP channels retain every discrete event and image
                // sample using STEP because a single portable GLB sampler
                // cannot encode both interpolation rules at once.
                if a.linear&&z.linear{linear.insert((if key.0==usize::MAX{nodes}else{key.0},key.1));}
                if closed{
                    let a=track.values[..width].iter().map(|v|f64::from(*v)).collect::<Vec<_>>();
                    let z=track.values[track.values.len()-width..].iter().map(|v|f64::from(*v)).collect::<Vec<_>>();
                    if changed(key.1,&a,&z){return Err("E_CLOCK: composite loop endpoints differ".into());}
                }
                tracks.push(track);
            },
            (Some(a),None)=>{
                if a.linear{linear.insert((if key.0==usize::MAX{nodes}else{key.0},key.1));}
                distinct+=1;tracks.push(a.track);
            },
            (None,Some(a))=>{
                if a.linear{linear.insert((if key.0==usize::MAX{nodes}else{key.0},key.1));}
                let reference=rest(&doc,&rig,key.0,key.1,a.track.width)?;
                contribution|=a.track.values.chunks_exact(a.track.width).any(|row|{
                    let q=row.iter().map(|v|f64::from(*v)).collect::<Vec<_>>();changed(key.1,&reference,&q)
                });
                distinct+=1;tracks.push(a.track);
            },_=>unreachable!()
        }
    }
    if !contribution{return Err("E_EVIDENCE: selected K06 contributes no different actual receiver sample".into());}
    // Check actual skinned-face collapse against the already admitted donor
    // after combining local rotations, translations and scale. Root travel
    // cannot change internal skin shape. Morph geometry is separately preserved
    // and no collision or independent quality claim follows from this check.
    let morphs=tracks.iter().filter(|v|v.path=="weights").map(|v|v.node).collect::<BTreeSet<_>>();
    let skin=skin_quality::SkinQuality::read_with_static_morphs(&rig,&doc,bin,&morphs,b,c)?;
    let mut skin_checked=0usize;let mut skin_event_checks=0usize;
    if let Some(skin)=skin.as_ref(){
        let base=read_last(donor,nodes,b,c)?;
        let copy_bytes=tracks.iter().try_fold(0u64,|sum,t|sum.checked_add((t.times.len()as u64+t.values.len()as u64)*4+128).ok_or("E_LIMIT: composite sample working set"))?;
        b.reserve(copy_bytes)?;
        let composed=tracks.iter().filter(|v|v.path!="weights"&&v.node<nodes).map(|v|{
            let is_linear=linear.contains(&(v.node,v.path));Curve{track:v.clone(),linear:is_linear}
        }).collect::<Vec<_>>();
        let mut before=rig.clone();let mut after=rig.clone();let pose=vec![QID;rig.joints.len()];
        fn set(rig:&mut Rig,curve:&Curve,t:f64)->Result<()>{
            let node=curve.track.node;if node>=rig.locals.len()||curve.track.path=="weights"{return Ok(());}
            let local=rig.animated.get_mut(node).and_then(Option::as_mut).ok_or("E_BINDING: sampled composite actual skin chart")?;
            let value=sample(curve,t)?;
            match curve.track.path{"rotation"=>local.rotation=qnormalize(value.as_slice().try_into()?)?,"translation"=>local.translation=value.as_slice().try_into()?,
                "scale"=>local.scale=value.as_slice().try_into()?,_=>{}}
            Ok(())
        }
        let clock=composite_clock(frames,fps,base.values().chain(composed.iter()).map(|v|&v.track),b,c)?;
        let check_pose=|t:f64,b:&mut Numeric,before:&mut Rig,after:&mut Rig|->Result<()>{
            for curve in base.values(){set(before,curve,t)?;}
            for curve in &composed{set(after,curve,t)?;}
            if !skin.nonworse(before,&pose,after,&pose,b,c)?{return Err("E_EVIDENCE: combined original and K06 causes an unresolved sampled skin collapse".into());}
            Ok(())
        };
        for (i,&tick) in clock.iter().enumerate(){
            check_pose(f64::from(tick),b,&mut before,&mut after)?;
            skin_event_checks+=1;
            // Guard representative between-key deformation as well as exact
            // key poses. This is measured coverage, not an all-time proof.
            if let Some(&next)=clock.get(i+1){
                check_pose((f64::from(tick)+f64::from(next))*0.5,b,&mut before,&mut after)?;
                skin_event_checks+=1;
            }
        }
        skin_checked=frames;
    }
    // append_tracks_named normalizes the derivative-only root ordinal before
    // applying sampler schemes. Readback uses the normalized map as well.
    let copy_bytes=tracks.iter().try_fold(0u64,|sum,t|sum.checked_add((t.times.len()as u64+t.values.len()as u64)*4+128).ok_or("E_LIMIT: composite readback sample working set"))?;
    b.reserve(copy_bytes)?;
    let expected=tracks.clone();
    let normalized_linear=linear.iter().map(|&(n,p)|(if n==nodes&&expected.iter().any(|t|t.node==usize::MAX&&t.path==p){usize::MAX}else{n},p)).collect::<BTreeSet<_>>();
    let result=append_tracks_named(raw,&doc,&j,bin,&rig,tracks,&linear,b,c,
        |d,z,b,c|exact_readback(d,z,&expected,&normalized_linear,nodes,b,c),"Asterion E04 composed original and K06 motion")?;
    Ok((result,json!({"schema":"asterion.e04-original-k06-composition/1","frames":frames,"fps":fps,"loop":closed,
        "originalTrackCount":donor_count,"knowledgeTrackCount":knowledge_count,"overlappingTracks":overlap,"distinctTracks":distinct,
        "finalTracks":expected.len(),"actualKnowledgeContribution":contribution,"serializedComposedTrackReadback":true,
        "actualCheckedStaticSkinSamples":skin_checked,"actualCheckedStaticSkinEventAndMidpointSamples":skin_event_checks,"dynamicMorphSkinInteractionQualified":false,"independentMotionQualityVerified":false})))
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn rest_relative_rotations_and_travel_preserve_both_sources()->Result<()>{
        let r=qstep([0.,0.,1.],0.2);let a=qmul(qstep([1.,0.,0.],0.3),r);
        let k=qmul(qstep([0.,1.,0.],0.4),r);
        let q=combine("rotation",&a,&k,&r)?;
        let expected=qmul(qstep([0.,1.,0.],0.4),a);
        assert!(q.iter().zip(expected).map(|(x,y)|x*y).sum::<f64>().abs()>1.-1e-9);
        assert_eq!(combine("translation",&[2.,4.,8.],&[1.,3.,5.],&[1.,2.,3.])?,vec![2.,5.,10.]);
        Ok(())
    }
    #[test]fn overlapping_motion_retains_subframe_authored_and_knowledge_events()->Result<()>{
        let signal=AtomicBool::new(false);let mut b=Numeric::new(1<<24,1<<28);
        let curve=|times:Vec<f32>,x:Vec<f32>,linear|Curve{track:Track{node:0,path:"translation",width:3,
            times,values:x.into_iter().flat_map(|x|[x,0.,0.]).collect()},linear};
        let original=curve(vec![0.,0.125,0.25,1.],vec![0.,2.,0.,0.],true);
        let knowledge=curve(vec![0.,0.375,0.5,1.],vec![0.,3.,0.,0.],false);
        let (track,contribution)=compose_overlap(&original,&knowledge,&[0.;3],3,2,&mut b,&signal)?;
        assert!(contribution);
        assert_eq!(track.times,vec![0.,0.125,0.25,0.375,0.5,1.]);
        assert_eq!(track.values.chunks_exact(3).map(|row|row[0]).collect::<Vec<_>>(),vec![0.,2.,0.,3.,0.,0.]);
        Ok(())
    }

}
