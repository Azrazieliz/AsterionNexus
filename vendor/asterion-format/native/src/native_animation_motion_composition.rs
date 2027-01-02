//! Reconcile independently admitted donor and Knowledge receiver tracks in
//! the original receiver's local coordinates. No source clip is overwritten.
use super::*;
use gltf::animation::{Property,Interpolation,util::ReadOutputs};

struct Curve{track:Track,linear:bool,cubic:bool}
impl Curve{fn continuous(&self)->bool{self.linear||self.cubic}}
fn property(p:Property)->(&'static str,usize){
    match p{Property::Rotation=>("rotation",4),Property::Translation=>("translation",3),
        Property::Scale=>("scale",3),Property::MorphTargetWeights=>("weights",0)}
}
fn read_curve(channel:gltf::animation::Channel<'_>,bin:&[u8],source_nodes:usize,b:&mut Numeric,c:&AtomicBool)->Result<Curve>{
    let target=channel.target();let node=target.node();
    let ordinal=if node.index()<source_nodes{node.index()}else if node.index()==source_nodes&&node.name()==Some("E04 observed root travel"){usize::MAX}else{
        return Err("E_BINDING: independent motion changed receiver node identity".into());};
    let(path,mut width)=property(target.property());
    let (linear,cubic)=match channel.sampler().interpolation(){Interpolation::Linear=>(true,false),Interpolation::Step=>(false,false),
        Interpolation::CubicSpline=>(false,true)};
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
    let factor=if cubic{3}else{1};
    if width==0{width=values.len()/times.len()/factor;}
    if width==0||times.len().checked_mul(width).and_then(|n|n.checked_mul(factor))!=Some(values.len()){return Err("E_SHAPE: independent actual receiver samples".into());}
    b.charge((values.len()as u64+times.len()as u64).checked_mul(8).ok_or("E_LIMIT: composite curve verification")?,c)?;
    Ok(Curve{track:Track{node:ordinal,path,times,values,width},linear,cubic})
}
fn read_last(raw:&[u8],source_nodes:usize,allow_optics:bool,b:&mut Numeric,c:&AtomicBool)->Result<(BTreeMap<(usize,&'static str),Curve>,usize)>{
    let glb=gltf::binary::Glb::from_slice(raw)?;let bin=glb.bin.as_deref().ok_or("E_INTEGRITY: complete composite input BIN")?;
    let(doc,j,view)=crate::scene_asset::reopen_editable_glb_document(raw,&glb.json,bin,None,b,c)?;
    let ordinal=rows(&j["animations"])?.len().checked_sub(1).ok_or("E_EVIDENCE: actual independently derived clip")?;
    let raw_channels=rows(&j["animations"][ordinal]["channels"])?;let optical_count=raw_channels.iter().filter(|ch|ch["target"]["path"]=="pointer").count();
    if optical_count>0&&!allow_optics{return Err("E_CAPABILITY: K06 cannot silently override an independently authored optical lane".into());}
    let appearance=view["materialPointerClips"].as_array().and_then(|r|r.get(ordinal));
    let core=if let Some(row)=appearance{if row["index"].as_u64()!=Some(ordinal as u64){return Err("E_BINDING: actual composite source raw ordinal".into());}row["coreIndex"].as_u64().map(usize::try_from).transpose()?}else{Some(ordinal)};
    let mut result=BTreeMap::new();
    if let Some(core)=core{
        let animation=doc.animations().nth(core).ok_or("E_EVIDENCE: actual independently derived core clip")?;
        for channel in animation.channels(){let curve=read_curve(channel,bin,source_nodes,b,c)?;let key=(curve.track.node,curve.track.path);
            if result.insert(key,curve).is_some(){return Err("E_BINDING: ambiguous duplicate receiver channel".into());}}
    }
    if result.len().checked_add(optical_count)!=Some(raw_channels.len())||result.is_empty()&&optical_count==0{return Err("E_EVIDENCE: incomplete actual independent receiver channels".into());}
    Ok((result,optical_count))
}
fn inverse_quat(q:Quat)->Quat{[-q[0],-q[1],-q[2],q[3]]}
fn sample(curve:&Curve,at:f64)->Result<Vec<f64>>{
    let t=&curve.track;
    // The exact source-to-compound law must use the same normalized
    // shortest-arc and binary32 linear arithmetic as actual GLB rendering.
    let values=if curve.cubic{crate::scene_asset::sample_portable_cubic_weights(&t.times,&t.values,t.width,at)?}
        else{crate::scene_asset::sample_portable_pose(&t.times,&t.values,t.width,t.path=="rotation",curve.linear,at)?};
    Ok(values.into_iter().map(f64::from).collect())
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
    let local=scene_local(doc,rig,node)?;
    Ok(match path{"rotation"=>local.rotation.to_vec(),"translation"=>local.translation.to_vec(),"scale"=>local.scale.to_vec(),_=>return Err("E_TYPE: composite receiver".into())})
}
/// Active joints use the original validated rig TRS. Authored nonjoint
/// transforms use the exact source node's TRS, not a fabricated skin joint.
fn scene_local(doc:&gltf::Document,rig:&Rig,node:usize)->Result<Local>{
    if let Some(local)=rig.animated.get(node).copied().flatten(){return Ok(local);}
    let target=doc.nodes().nth(node).ok_or("E_BINDING: exact source scene local transform")?;
    let (t,q,s)=target.transform().decomposed();let local=Local{translation:t.map(f64::from),rotation:qnormalize(q.map(f64::from))?,scale:s.map(f64::from)};
    if local.translation.iter().chain(&local.scale).any(|v|!v.is_finite())||local.scale.contains(&0.){return Err("E_NUMERIC: original scene local receiver axes".into());}
    // Decomposition is admitted only if it preserves the original affine
    // matrix; never reinterpret an irreducible shear as rotation/scale.
    let matrix=ordinary_matrix(target.transform().matrix());
    matrix_joint_local(matrix,local)
}

fn set_scene_pose<'a>(doc:&gltf::Document,original:&Rig,rig:&mut Rig,active:&BTreeSet<usize>,curves:impl Iterator<Item=&'a Curve>,t:f64,b:&mut Numeric,c:&AtomicBool)->Result<()>{
    // Every sampled pose starts from the immutable selected scene,
    // rather than carrying a previous time's unskinned ancestor TRS.
    b.charge((original.locals.len()as u64).checked_mul(32).ok_or("E_LIMIT: actual sampled scene restoration")?,c)?;
    rig.animated.clone_from(&original.animated);rig.locals.clone_from(&original.locals);
    b.with_live_scope(|b|{let mut transforms=BTreeMap::<usize,Local>::new();
    for curve in curves{b.charge(96,c)?;let node=curve.track.node;
        if node>=rig.locals.len()||curve.track.path=="weights"||!active.contains(&node){continue;}
        if !transforms.contains_key(&node){b.reserve(160)?;transforms.insert(node,scene_local(doc,original,node)?);}
        let local=transforms.get_mut(&node).unwrap();let value=sample(curve,t)?;
        match curve.track.path{"rotation"=>local.rotation=qnormalize(value.as_slice().try_into()?)?,"translation"=>local.translation=value.as_slice().try_into()?,"scale"=>local.scale=value.as_slice().try_into()?,_=>{}}
    }
    for (node,local) in transforms{b.charge(144,c)?;
        if rig.joint_index[node].is_some(){rig.animated[node]=Some(local);}else{let q=qnormalize(local.rotation.map(|v|v as f32 as f64))?;rig.locals[node]=reconstruct(local.translation,q,local.scale);}
    }
    Ok(())})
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
fn constant_hold(curve:&Curve)->bool{
    let t=&curve.track;
    if t.width==0||t.values.len()%t.width!=0{return false}
    let Some(first)=t.values.get(..t.width)else{return false};
    // An exact sign flip is the same physical orientation; do not
    // manufacture interpolation eligibility from merely similar poses.
    t.values.chunks_exact(t.width).all(|row|row==first||t.path=="rotation"&&row.iter().zip(first).all(|(&x,&y)|x==-y))
}
fn continuous_pair(a:&Curve,z:&Curve)->bool{
    (a.continuous()||z.continuous())&&(a.continuous()||constant_hold(a))&&(z.continuous()||constant_hold(z))
}
// A portable GLB cannot encode mixed STEP/LINEAR on one channel.
// Retain the continuous law except for a single adjacent f32 clock
// transition immediately before each actual authored STEP event.
fn jump_events(a:&Curve,z:&Curve,end:f32,b:&mut Numeric,c:&AtomicBool)->Result<BTreeSet<u32>>{
    let mut jumps=BTreeSet::new();
    if !(a.continuous()||z.continuous())||continuous_pair(a,z){return Ok(jumps)}
    for curve in [a,z]{
        if curve.continuous(){continue}
        let t=&curve.track;
        for (i,pair) in t.times.windows(2).enumerate(){
            b.charge(t.width as u64+16,c)?;
            if pair[1]>end{break}
            let x=&t.values[i*t.width..(i+1)*t.width];let y=&t.values[(i+1)*t.width..(i+2)*t.width];
            if x!=y&&!(t.path=="rotation"&&x.iter().zip(y).all(|(&x,&y)|x==-y)){
                b.reserve(64)?;jumps.insert(pair[1].to_bits());
            }
        }
    }
    Ok(jumps)
}
fn curve_contributes(curve:&Curve,reference:&[f64])->bool{
    curve.track.values.chunks_exact(curve.track.width).enumerate().any(|(i,row)|{
        if curve.cubic&&i%3!=1{
            let rows=curve.track.values.len()/curve.track.width;
            return i!=0&&i+1!=rows&&row.iter().any(|v|*v!=0.)
        }
        let values=row.iter().map(|v|f64::from(*v)).collect::<Vec<_>>();changed(curve.track.path,reference,&values)
    })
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
// Numeric agreement of two actual continuous local laws, not an artistic
// quality threshold. The receiving portable sampler must stay within a
// small multiple of binary32 precision throughout independently checked
// subintervals. Refine only nonlinear paths, never replace either source.
const PATH_TOL:f64=128.*f32::EPSILON as f64;
#[derive(Default)]struct Continuity{source_events:usize,inserted:usize,qualified_probes:usize,
    worst_baseline:f64,worst_retained:f64,cubic_retained:bool,bridge_keys:usize,jump_bridges:usize,maximum_bridge_seconds:f64}
fn composed_at(a:&Curve,z:&Curve,reference:&[f64],t:f64,b:&mut Numeric,c:&AtomicBool)->Result<Vec<f64>>{
    let search=(usize::BITS-a.track.times.len().leading_zeros())as u64+(usize::BITS-z.track.times.len().leading_zeros())as u64;
    b.charge((a.track.width as u64).checked_mul(96).and_then(|v|v.checked_add(search*16)).ok_or("E_LIMIT: compound local motion")?,c)?;
    combine(a.track.path,&sample(a,t)?,&sample(z,t)?,reference)
}
fn portable_value(path:&str,value:&[f64])->Result<Vec<f32>>{
    let out=value.iter().map(|&v|v as f32).collect::<Vec<_>>();
    if out.iter().any(|v|!v.is_finite())||path=="scale"&&out.contains(&0.){
        return Err("E_NUMERIC: composed portable local law".into())
    }
    Ok(out)
}
fn portable_interp(path:&str,a:&[f32],z:&[f32],u:f64)->Result<Vec<f64>>{
    let values=a.iter().chain(z).copied().collect::<Vec<_>>();
    Ok(crate::scene_asset::sample_portable_pose(&[0.,1.],&values,a.len(),path=="rotation",true,u)?
        .into_iter().map(f64::from).collect())
}
fn error(path:&str,a:&[f64],z:&[f64])->Result<f64>{
    if path=="rotation"{
        let a=qnormalize(a.try_into()?)?;let z=qnormalize(z.try_into()?)?;
        let direct=a.iter().zip(z).map(|(a,z)|(a-z)*(a-z)).sum::<f64>();
        let opposite=a.iter().zip(z).map(|(a,z)|(a+z)*(a+z)).sum::<f64>();
        // Unit-quaternion chord, sign-invariant; gives a stable rotation
        // discrepancy even at near-exact agreement, unlike acos(dot).
        return Ok(direct.min(opposite).sqrt())
    }
    // TRS scale is dimensionless relative; translation and morphs can
    // legitimately cancel to zero and must use absolute error there.
    let floor=if path=="scale"{f64::MIN_POSITIVE}else{1.};
    Ok(a.iter().zip(z).map(|(&a,&z)|(a-z).abs()/a.abs().max(z.abs()).max(floor)).fold(0.,f64::max))
}
fn interval_error(a:&Curve,z:&Curve,reference:&[f64],lo:f32,hi:f32,lv:&[f32],hv:&[f32],
    probes:&[f64],b:&mut Numeric,c:&AtomicBool)->Result<f64>{
    let mut worst=0f64;let lo=f64::from(lo);let hi=f64::from(hi);
    for &u in probes{
        let t=lo+(hi-lo)*u;let exact=composed_at(a,z,reference,t,b,c)?;
        let approx=portable_interp(a.track.path,lv,hv,u)?;
        worst=worst.max(error(a.track.path,&exact,&approx)?);
    }Ok(worst)
}
/// The exact source knot union partitions linear scale and shortest-path
/// orientation laws. Their product is generally not another linear/slerp
/// curve. Preserve every authored event and adaptively subdivide only where
/// the true independently composed trajectory disagrees with portable
/// interpolation. The original source GLBs remain unchanged.
fn refine_continuous(a:&Curve,z:&Curve,reference:&[f64],base:Track,jumps:&BTreeSet<u32>,bridge_keys:usize,b:&mut Numeric,c:&AtomicBool)->Result<(Track,Continuity)>{
    let mut proof=Continuity{source_events:base.times.len()-bridge_keys,bridge_keys,..Continuity::default()};
    let path=base.path;let width=base.width;
    if !(a.continuous()||z.continuous())||base.times.len()<2{return Ok((base,proof))}
    if jumps.is_empty()&&!matches!(path,"rotation"|"scale")&&!a.cubic&&!z.cubic{return Ok((base,proof))}
    let mut out=Track{node:base.node,path,times:Vec::new(),values:Vec::new(),width};
    let mut push=|at:f32,row:&[f32],b:&mut Numeric,c:&AtomicBool|->Result<()>{
        b.charge(width as u64+8,c)?;
        b.reserve((width as u64+1).checked_mul(8).ok_or("E_LIMIT: adaptive actual motion keys")?)?;
        if out.times.last().is_some_and(|&old|old>=at){return Err("E_CLOCK: adaptive compound key order".into())}
        let mut row=row.to_vec();
        if path=="rotation"&&out.values.chunks_exact(4).last().is_some_and(|prior|prior.iter().zip(&row).map(|(a,z)|a*z).sum::<f32>()<0.){
            for value in &mut row{*value=-*value;}
        }
        out.times.push(at);out.values.extend(row);Ok(())
    };
    push(base.times[0],&base.values[..width],b,c)?;
    // Work/bytes/cancellation govern the frontier. Every subdivision creates
    // representable f32 times; no fixed recursion depth/sample ceiling.
    for i in 0..base.times.len()-1{
        let lo=base.times[i];let hi=base.times[i+1];
        let lv=base.values[i*width..(i+1)*width].to_vec();let hv=base.values[(i+1)*width..(i+2)*width].to_vec();
        if path=="scale"{
            // A linear source component changing sign necessarily has a
            // zero somewhere in this source-event interval, even if a
            // coarse composed sample happens to miss the collapsed pose.
            for source in [a,z]{
                if !source.linear{continue}
                let x=sample(source,f64::from(lo))?;let y=sample(source,f64::from(hi))?;
                if x.iter().zip(y).any(|(&x,y)|x==0.||y==0.||x.is_sign_negative()!=y.is_sign_negative()){
                    return Err("E_EVIDENCE: independently observed scale path crosses a singular transform".into())
                }
            }
        }
        let bridge=jumps.contains(&hi.to_bits())&&hi.to_bits().checked_sub(1)==Some(lo.to_bits());
        if bridge{
            // A single portable real-time bridge must not interpolate
            // through a collapsed signed scale.
            if path=="scale"&&lv.iter().zip(&hv).any(|(x,y)|x.is_sign_negative()!=y.is_sign_negative()){
                return Err("E_EVIDENCE: portable mixed motion jump crosses a singular transform".into());
            }
            proof.jump_bridges+=1;
            proof.maximum_bridge_seconds=proof.maximum_bridge_seconds.max(f64::from(hi)-f64::from(lo));
            push(hi,&hv,b,c)?;continue
        }
        let baseline=interval_error(a,z,reference,lo,hi,&lv,&hv,&[0.25,0.5,0.75],b,c)?;
        proof.worst_baseline=proof.worst_baseline.max(baseline);
        // Iterative depth-first subdivision preserves temporal ordering.
        let row_bytes=(width as u64).checked_mul(16).and_then(|v|v.checked_add(160)).ok_or("E_LIMIT: compound motion frontier")?;
        b.reserve(row_bytes)?;
        let mut stack=vec![(lo,hi,lv,hv,baseline)];
        while let Some((lo,hi,lv,hv,measured))=stack.pop(){
            b.charge(96,c)?;
            if measured<=PATH_TOL/2.{
                // Independent probe locations not used to select the
                // subdivision; no favorable samples simply reused as proof.
                let qualified=interval_error(a,z,reference,lo,hi,&lv,&hv,&[1./7.,3./7.,5./7.,6./7.],b,c)?;
                if qualified<=PATH_TOL{
                    proof.qualified_probes=proof.qualified_probes.checked_add(4).ok_or("E_LIMIT: independent trajectory probes")?;
                    proof.worst_retained=proof.worst_retained.max(qualified);
                    push(hi,&hv,b,c)?;b.release(row_bytes);continue
                }
            }
            let middle=((f64::from(lo)+f64::from(hi))*0.5)as f32;
            if middle<=lo||middle>=hi{return Err("E_CLOCK: exact compound motion cannot be represented within the portable clock".into())}
            let mv=portable_value(path,&composed_at(a,z,reference,f64::from(middle),b,c)?)?;
            let left=interval_error(a,z,reference,lo,middle,&lv,&mv,&[0.25,0.5,0.75],b,c)?;
            let right=interval_error(a,z,reference,middle,hi,&mv,&hv,&[0.25,0.5,0.75],b,c)?;
            // Each resident frontier row is metered; accepted keys are
            // separately retained in the output allocation above.
            b.reserve(row_bytes.checked_mul(2).ok_or("E_LIMIT: compound motion frontier")?)?;
            stack.push((middle,hi,mv.clone(),hv,right));stack.push((lo,middle,lv,mv,left));b.release(row_bytes);
            proof.inserted=proof.inserted.checked_add(1).ok_or("E_LIMIT: adaptive compound keys")?;
        }
    }
    drop(push);
    if out.times.len()!=proof.source_events.checked_add(proof.bridge_keys).and_then(|v|v.checked_add(proof.inserted)).ok_or("E_LIMIT: complete compound event roster")?{
        return Err("E_INTEGRITY: adaptive compound source event roster changed".into())
    }
    Ok((out,proof))
}
fn coefficient_tangent(curve:&Curve,t:f64,outgoing:bool)->Result<Vec<f64>>{
    let x=&curve.track;let first=f64::from(x.times[0]);let last=f64::from(*x.times.last().unwrap());
    if !curve.continuous()||t<first||t>last||outgoing&&t==last||!outgoing&&t==first{return Ok(vec![0.;x.width])}
    if curve.cubic{return morph_transfer::cubic_tangent(&x.times,&x.values,x.width,t,outgoing)}
    let upper=x.times.partition_point(|v|f64::from(*v)<=t);let mut lower=upper.saturating_sub(1);
    if !outgoing&&f64::from(x.times[lower])==t{lower=lower.checked_sub(1).ok_or("E_CLOCK: incoming continuous coefficient source")?;}
    let dt=f64::from(x.times[lower+1])-f64::from(x.times[lower]);
    if !dt.is_finite()||dt<=0.{return Err("E_CLOCK: continuous coefficient source extent".into())}
    Ok((0..x.width).map(|k|(f64::from(x.values[(lower+1)*x.width+k])-f64::from(x.values[lower*x.width+k]))/dt).collect())
}
/// The sum of continuous scalar Hermite/linear positional laws is another
/// piecewise cubic law on their exact knot union. Preserve the derivative
/// on each side of each original event rather than densely sampling when
/// that actual portable curve independently qualifies. A genuine STEP
/// bridge remains only the one binary32 clock transition, with no tangent
/// overshoot inside that transition.
fn qualified_cubic_overlap(a:&Curve,z:&Curve,reference:&[f64],base:&Track,jumps:&BTreeSet<u32>,bridge_keys:usize,b:&mut Numeric,c:&AtomicBool)->Result<Option<(Track,Continuity)>>{
    if !matches!(base.path,"weights"|"translation")||!a.cubic&&!z.cubic{return Ok(None)}
    let answer=b.with_live_scope(|b|->Result<Option<(Track,Continuity)>>{
        let width=base.width;let scalar_count=base.times.len().checked_mul(width).and_then(|v|v.checked_mul(3)).ok_or("E_LIMIT: compound cubic weight extent")?;
        b.reserve((scalar_count as u64).checked_mul(8).and_then(|n|n.checked_add((base.times.len()as u64).checked_mul(8)?)).ok_or("E_LIMIT: compound cubic weight storage")?)?;
        let bridge=|lo:f32,hi:f32|jumps.contains(&hi.to_bits())&&hi.to_bits().checked_sub(1)==Some(lo.to_bits());
        let mut values=Vec::new();values.try_reserve_exact(scalar_count)?;
        for (i,&tick) in base.times.iter().enumerate(){
            b.charge((width as u64).checked_mul(192).ok_or("E_LIMIT: actual compound cubic tangents")?,c)?;
            let merged=|outgoing|->Result<Vec<f32>>{let x=coefficient_tangent(a,f64::from(tick),outgoing)?;let y=coefficient_tangent(z,f64::from(tick),outgoing)?;
                portable_value(base.path,&x.iter().zip(y).map(|(a,z)|a+z).collect::<Vec<_>>())};
            let incoming=if i>0&&bridge(base.times[i-1],tick){vec![0.;width]}else{merged(false)?};
            let outgoing=if base.times.get(i+1).is_some_and(|&next|bridge(tick,next)){vec![0.;width]}else{merged(true)?};
            values.extend(incoming);values.extend_from_slice(&base.values[i*width..(i+1)*width]);values.extend(outgoing);
        }
        let actual=Curve{track:Track{node:base.node,path:base.path,times:base.times.clone(),values,width},linear:false,cubic:true};
        let mut proof=Continuity{source_events:base.times.len()-bridge_keys,bridge_keys,cubic_retained:true,..Continuity::default()};
        for (i,pair)in base.times.windows(2).enumerate(){
            if bridge(pair[0],pair[1]){proof.jump_bridges+=1;proof.maximum_bridge_seconds=proof.maximum_bridge_seconds.max(f64::from(pair[1])-f64::from(pair[0]));continue}
            let lv=&base.values[i*width..(i+1)*width];let hv=&base.values[(i+1)*width..(i+2)*width];
            let lo=f64::from(pair[0]);let hi=f64::from(pair[1]);
            for u in [1./7.,3./7.,5./7.,6./7.]{
                b.charge(width as u64*96,c)?;let t=lo+(hi-lo)*u;let expected=composed_at(a,z,reference,t,b,c)?;
                let observed=sample(&actual,t)?;let retained=error(base.path,&expected,&observed)?;
                if retained>PATH_TOL{return Ok(None)}
                proof.worst_retained=proof.worst_retained.max(retained);
                proof.worst_baseline=proof.worst_baseline.max(error(base.path,&expected,&portable_interp(base.path,lv,hv,u)?)?);
                proof.qualified_probes+=1;
            }
        }
        Ok(Some((actual.track,proof)))
    })?;
    if let Some((track,proof))=answer{b.reserve((track.times.len()as u64+track.values.len()as u64).checked_mul(8).ok_or("E_LIMIT: retained compound cubic weight curve")?)?;Ok(Some((track,proof)))}else{Ok(None)}
}
fn compose_overlap(a:&Curve,z:&Curve,reference:&[f64],frames:usize,fps:usize,b:&mut Numeric,c:&AtomicBool)->Result<(Track,bool,Continuity)>{
    let width=a.track.width;let path=a.track.path;
    let mut times=composite_clock(frames,fps,[&a.track,&z.track].into_iter(),b,c)?;
    let source_count=times.len();
    let jumps=jump_events(a,z,*times.last().ok_or("E_CLOCK: empty composition")?,b,c)?;
    b.reserve((jumps.len()as u64).checked_mul(4).ok_or("E_LIMIT: compound jump clocks")?)?;
    times.try_reserve(jumps.len())?;
    for &bits in &jumps{times.push(f32::from_bits(bits-1));}
    if !jumps.is_empty(){
        b.charge((times.len()as u64).checked_mul(1+u64::from(usize::BITS-times.len().leading_zeros())).ok_or("E_LIMIT: compound bridge ordering")?,c)?;
        times.sort_unstable_by(f32::total_cmp);times.dedup_by(|a,z|*a==*z);
    }
    let bridge_keys=times.len()-source_count;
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
    if !contribution&&z.cubic{
        // A nonzero Hermite tangent can carry actual motion entirely
        // between authored/picture keys. Test the independent positional
        // law, not merely the stored center values or unused end tangents.
        for pair in track.times.windows(2){let lo=f64::from(pair[0]);let hi=f64::from(pair[1]);
            for u in [0.2,0.5,0.8]{let t=lo+(hi-lo)*u;let original=sample(a,t)?;let composed=composed_at(a,z,reference,t,b,c)?;
                contribution|=changed(path,&original,&composed);}
            if contribution{break}
        }
    }
    if let Some((exact,proof))=qualified_cubic_overlap(a,z,reference,&track,&jumps,bridge_keys,b,c)?{return Ok((exact,contribution,proof))}
    let (track,proof)=refine_continuous(a,z,reference,track,&jumps,bridge_keys,b,c)?;
    Ok((track,contribution,proof))
}
fn exact_readback(doc:&gltf::Document,bin:&[u8],expected:&[Track],linear:&BTreeSet<(usize,&'static str)>,cubic:&BTreeSet<(usize,&'static str)>,source_nodes:usize,b:&mut Numeric,c:&AtomicBool)->Result<()>{
    let actual=doc.animations().last().ok_or("E_INTEGRITY: missing composed clip")?;
    if actual.channels().count()!=expected.len(){return Err("E_INTEGRITY: actual composed channel roster".into());}
    for (channel,t) in actual.channels().zip(expected){
        let curve=read_curve(channel,bin,source_nodes,b,c)?;
        let same=|a:&[f32],z:&[f32]|a.len()==z.len()&&a.iter().zip(z).all(|(a,z)|a.to_bits()==z.to_bits());
        if curve.track.node!=t.node||curve.track.path!=t.path||curve.track.width!=t.width||
            curve.linear!=linear.contains(&(t.node,t.path))||curve.cubic!=cubic.contains(&(t.node,t.path))||!same(&curve.track.times,&t.times)||!same(&curve.track.values,&t.values){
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
    let (mut original,donor_optics)=read_last(donor,nodes,true,b,c)?;let (mut selected,_)=read_last(knowledge,nodes,false,b,c)?;
    let donor_count=original.len();let knowledge_count=selected.len();
    let keys=original.keys().chain(selected.keys()).copied().collect::<BTreeSet<_>>();
    let mut tracks=Vec::new();let mut linear=BTreeSet::new();let mut cubic=BTreeSet::new();let mut overlap=0usize;let mut distinct=0usize;let mut contribution=false;let mut continuity=Vec::new();
    for key in keys{
        match (original.remove(&key),selected.remove(&key)){
            (Some(a),Some(z))=>{
                overlap+=1;
                let width=a.track.width;
                if width!=z.track.width{return Err("E_SHAPE: incompatible original and K06 receiver channels".into());}
                let reference=rest(&doc,&rig,key.0,key.1,width)?;
                let (track,observed,path_proof)=compose_overlap(&a,&z,&reference,frames,fps,b,c)?;
                contribution|=observed;
                if path_proof.qualified_probes>0||path_proof.jump_bridges>0{continuity.push(json!({"node":key.0,"path":key.1,"sourceEventKnots":path_proof.source_events,
                    "addedSubframeKnots":path_proof.inserted,"independentTrajectoryProbes":path_proof.qualified_probes,
                    "retainedCubicMorphLaw":path_proof.cubic_retained&&key.1=="weights","retainedCubicLaw":path_proof.cubic_retained,"portableStepBridges":path_proof.jump_bridges,"addedBridgeKnots":path_proof.bridge_keys,"maximumBridgeSeconds":path_proof.maximum_bridge_seconds,
                    "maximumBaselineProbeError":path_proof.worst_baseline,"maximumRetainedProbeError":path_proof.worst_retained,
                    "errorMeasure":match key.1{"rotation"=>"unit-quaternion-chord","scale"=>"component-relative",_=>"component-relative-with-unit-floor"},
                    "claimsAllTimeBound":false}));}
                // Preserve both paths between authored STEP events.
                let normalized=(if key.0==usize::MAX{nodes}else{key.0},key.1);
                if path_proof.cubic_retained{cubic.insert(normalized);}else if a.continuous()||z.continuous(){linear.insert(normalized);}
                if closed{
                    let offset=if path_proof.cubic_retained{width}else{0};let last=track.values.len()-width-offset;
                    let a=track.values[offset..offset+width].iter().map(|v|f64::from(*v)).collect::<Vec<_>>();
                    let z=track.values[last..last+width].iter().map(|v|f64::from(*v)).collect::<Vec<_>>();
                    if changed(key.1,&a,&z){return Err("E_CLOCK: composite loop endpoints differ".into());}
                }
                tracks.push(track);
            },
            (Some(a),None)=>{
                if a.linear{linear.insert((if key.0==usize::MAX{nodes}else{key.0},key.1));}
                if a.cubic{cubic.insert((if key.0==usize::MAX{nodes}else{key.0},key.1));}
                distinct+=1;tracks.push(a.track);
            },
            (None,Some(a))=>{
                if a.linear{linear.insert((if key.0==usize::MAX{nodes}else{key.0},key.1));}
                if a.cubic{cubic.insert((if key.0==usize::MAX{nodes}else{key.0},key.1));}
                let reference=rest(&doc,&rig,key.0,key.1,a.track.width)?;
                contribution|=curve_contributes(&a,&reference);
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
        let (base,_)=read_last(donor,nodes,true,b,c)?;
        let copy_bytes=tracks.iter().try_fold(0u64,|sum,t|sum.checked_add((t.times.len()as u64+t.values.len()as u64)*4+128).ok_or("E_LIMIT: composite sample working set"))?;
        b.reserve(copy_bytes)?;
        let composed=tracks.iter().filter(|v|v.path!="weights"&&v.node<nodes).map(|v|{
            let is_linear=linear.contains(&(v.node,v.path));Curve{track:v.clone(),linear:is_linear,cubic:cubic.contains(&(v.node,v.path))}
        }).collect::<Vec<_>>();
        let mut before=rig.clone();let mut after=rig.clone();let pose=vec![QID;rig.joints.len()];
        b.reserve((rig.order.len()as u64).checked_mul(64).ok_or("E_LIMIT: actual composed skin ancestor roster")?)?;
        let mut active=BTreeSet::new();for &joint in &rig.joints{let mut cursor=Some(joint);while let Some(node)=cursor{b.charge(16,c)?;if !active.insert(node){break;}cursor=rig.parents[node];}}
        // Independent camera and unskinned props are retained in the output
        // but cannot be rejected by an irrelevant skin-only local-axis check.
        let clock=composite_clock(frames,fps,base.values().chain(composed.iter()).map(|v|&v.track),b,c)?;
        let check_pose=|t:f64,b:&mut Numeric,before:&mut Rig,after:&mut Rig|->Result<()>{
            set_scene_pose(&doc,&rig,before,&active,base.values(),t,b,c)?;
            set_scene_pose(&doc,&rig,after,&active,composed.iter(),t,b,c)?;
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
    let normalized_cubic=cubic.iter().map(|&(n,p)|(if n==nodes&&expected.iter().any(|t|t.node==usize::MAX&&t.path==p){usize::MAX}else{n},p)).collect::<BTreeSet<_>>();
    let result=append_tracks_named_modes(raw,&doc,&j,bin,&rig,tracks,&linear,&cubic,b,c,
        |d,z,b,c|exact_readback(d,z,&expected,&normalized_linear,&normalized_cubic,nodes,b,c),"Asterion E04 composed original and K06 motion")?;
    let dynamic=if morphs.is_empty(){json!({"status":"not-applicable","sampledOnly":true})}else{
        // This additional independent witness cannot consume an unmetered
        // complete animated model. Preserve existing editable output when
        // only the new witness itself is resource-deferred; an observed
        // actual face collapse still rejects publication.
        match b.with_live_scope(|b|{
            let clock=composite_clock(frames,fps,expected.iter(),b,c)?;
            crate::scene_asset::original_world_guard::sampled_morph_surface_continuation(donor,&result,rig.scene,&morphs,&clock,b,c)
        }){
            Ok(value)=>value,
            Err(e) if e.to_string().starts_with("E_LIMIT")||e.to_string().starts_with("E_RESOURCE_EXHAUSTED")=>json!({"status":"deferred-or-unsupported","reason":e.to_string(),"sampledOnly":true}),
            Err(e)=>return Err(e),
        }
    };
    let (result,optical_count)=if donor_optics>0{
        let (bytes,count)=b.with_live_scope(|b|original_scene::preserve_appearance_lanes(donor,&result,b,c))?;
        if count!=donor_optics{return Err("E_INTEGRITY: final composite lost original optical lanes".into());}
        let old=result.len();drop(result);b.release(old as u64);b.reserve(bytes.len()as u64)?;(bytes,count)
    }else{(result,0)};
    Ok((result,json!({"schema":"asterion.e04-original-k06-composition/1","frames":frames,"fps":fps,"loop":closed,
        "originalTrackCount":donor_count+optical_count,"knowledgeTrackCount":knowledge_count,"overlappingTracks":overlap,"distinctTracks":distinct+optical_count,
        "finalTracks":expected.len()+optical_count,"retainedIndependentOpticalTracks":optical_count,"retainedCubicMorphTracks":cubic.iter().filter(|(_,path)|*path=="weights").count(),"retainedCubicSceneTracks":cubic.len(),"actualKnowledgeContribution":contribution,"serializedComposedTrackReadback":true,
        "actualContinuousCompoundTrajectoryChecks":continuity,"actualCheckedStaticSkinSamples":skin_checked,"actualCheckedStaticSkinEventAndMidpointSamples":skin_event_checks,"actualDynamicMorphSampledGeometryChecks":dynamic,"dynamicMorphSkinInteractionQualified":false,"independentMotionQualityVerified":false})))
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
    #[test]fn compound_nonlinear_paths_generalize_between_independent_source_knots()->Result<()>{
        let cancel=AtomicBool::new(false);let mut maximum_before=0f64;let mut maximum_after=0f64;
        let mut total=0usize;let mut keys=0usize;let mut cases=0usize;
        for ordinal in 0..96{
            let mut b=Numeric::new(1<<24,1<<30);
            let f=ordinal as f64/97.;
            let rest=qstep([0.,0.,1.],0.2+0.3*f);
            let rotate=|axis:Vec3,angles:[f64;3],times:Vec<f32>|Curve{track:Track{node:3,path:"rotation",width:4,times,
                values:angles.into_iter().flat_map(|angle|qmul(qstep(axis,angle),rest).map(|v|v as f32)).collect()},linear:true,cubic:false};
            // Arbitrary orientations and unequal independently authored
            // key clocks; noncommuting fields, not a particular named rig.
            let a=rotate([1.,0.,0.],[0.12,0.8+0.4*f,-0.25],vec![0.,0.21+f as f32*0.13,1.]);
            let z=rotate([0.,1.,0.],[-0.24,0.9-0.2*f,0.15],vec![0.,0.62-f as f32*0.11,1.]);
            let linear=|axis:f32,times:Vec<f32>,values:[f32;3]|{
                Curve{track:Track{node:3,path:"scale",width:3,times,values:values.into_iter().flat_map(|v|[v,axis+0.3*v,1.]).collect()},linear:true,cubic:false}
            };
            let x=linear(0.7,vec![0.,0.34+f as f32*0.2,1.],[0.5+f as f32*0.2,1.5,0.8]);
            let y=linear(0.8,vec![0.,0.76-f as f32*0.2,1.],[1.3,0.61,1.1]);
            for (a,z,r) in [(&a,&z,rest.to_vec()),(&x,&y,vec![1.;3])]{
                let times=composite_clock(3,2,[&a.track,&z.track].into_iter(),&mut b,&cancel)?;
                let width=a.track.width;let path=a.track.path;
                let values=times.iter().map(|t|composed_at(a,z,&r,f64::from(*t),&mut b,&cancel)
                    .and_then(|v|portable_value(path,&v))).collect::<Result<Vec<_>>>()?.into_iter().flatten().collect();
                let baseline=Curve{track:Track{node:3,path,times:times.clone(),values,width},linear:true,cubic:false};
                let (refined,observed,proof)=compose_overlap(a,z,&r,3,2,&mut b,&cancel)?;
                assert!(observed&&proof.inserted>0&&proof.qualified_probes>0);
                assert!(times.iter().all(|t|refined.times.contains(t)));
                keys+=proof.inserted;
                let audited=Curve{track:refined,linear:true,cubic:false};
                for k in 0..257{
                    // Held-out irrationally offset clock probes independent
                    // of both the adaptive selection and local validation.
                    let t=(k as f64+0.3819660112501051)/257.;
                    let want=composed_at(a,z,&r,t,&mut b,&cancel)?;
                    let before=error(path,&want,&sample(&baseline,t)?)?;
                    let after=error(path,&want,&sample(&audited,t)?)?;
                    maximum_before=maximum_before.max(before);maximum_after=maximum_after.max(after);
                    assert!(after<=PATH_TOL*1.05);total+=1;
                }
                cases+=1;
            }
        }
        assert!(maximum_before>1e-3&&maximum_after<=PATH_TOL*1.05);
        eprintln!("compound motion: {cases} independent trajectories, {total} held-out probes, {keys} added knots, largest baseline error={maximum_before:.9}, largest retained error={maximum_after:.9}");
        Ok(())
    }
    #[test]fn constant_discrete_pose_preserves_independent_continuous_motion()->Result<()>{
        let signal=AtomicBool::new(false);let mut b=Numeric::new(1<<20,1<<25);
        let curve=|times:Vec<f32>,x:Vec<f32>,linear|Curve{track:Track{node:0,path:"translation",width:3,
            times,values:x.into_iter().flat_map(|x|[x,0.,0.]).collect()},linear,cubic:false};
        let moving=curve(vec![0.,0.27,1.],vec![0.,1.1,0.2],true);
        let held=curve(vec![0.,0.51,1.],vec![0.4,0.4,0.4],false);
        assert!(continuous_pair(&moving,&held));assert!(continuous_pair(&held,&moving));
        let(merged,observed,_)=compose_overlap(&moving,&held,&[0.;3],3,2,&mut b,&signal)?;
        assert!(observed&&merged.times.contains(&0.51));
        let actual=Curve{track:merged,linear:true,cubic:false};
        for i in 0..103{
            let time=(i as f64+0.382)/103.;
            assert!((sample(&actual,time)?[0]-sample(&moving,time)?[0]-0.4).abs()<2e-6);
        }
        let changing=curve(vec![0.,0.51,1.],vec![0.4,0.41,0.4],false);
        assert!(!continuous_pair(&moving,&changing));
        Ok(())
    }
    #[test]fn mixed_motion_generalizes_across_independent_rotation_scale_and_morph_changes()->Result<()>{
        let c=AtomicBool::new(false);let mut max_baseline=0f64;let mut max_error=0f64;let mut calls=0usize;
        for trial in 0..32{
            let mut b=Numeric::new(1<<24,1<<30);let f=trial as f32/32.;
            let joint=|path,width,linear,times,values|Curve{track:Track{node:3,path,width,times,values},linear,cubic:false};
            let rotate=|angles:[f64;3],axis:Vec3|angles.into_iter().flat_map(|angle|qstep(axis,angle).map(|v|v as f32)).collect();
            let clocks=vec![0.,0.26+0.14*f,1.];let event=0.63-0.09*f;let holds=vec![0.,event,1.];
            let a=joint("rotation",4,true,clocks.clone(),rotate([0.11,0.87,-0.23],[1.,0.2,0.1]));
            let z=joint("rotation",4,false,holds.clone(),rotate([0.21,-0.71,0.14],[0.2,1.,0.1]));
            let x=joint("scale",3,true,clocks.clone(),vec![1.2,0.9,1.,0.81,1.3,1.,1.,1.,1.]);
            let y=joint("scale",3,false,holds.clone(),vec![0.9,1.,1.,1.7,1.,0.8,1.,0.71,1.]);
            let m=joint("weights",5,true,clocks.clone(),vec![0.,0.2,0.3,0.,0.4,0.5,0.8,0.1,0.2,0.3,0.7,0.,0.2,0.5,0.1]);
            let n=joint("weights",5,false,holds.clone(),vec![0.1,0.3,0.,0.,0.,0.4,0.,0.5,0.,0.,0.,0.1,0.2,0.,0.1]);
            for (a,z,r) in [(&a,&z,QID.to_vec()),(&x,&y,vec![1.;3]),(&m,&n,vec![0.;5])]{
                let (track,observed,proof)=compose_overlap(a,z,&r,3,2,&mut b,&c)?;
                assert!(observed&&proof.jump_bridges==2&&proof.qualified_probes>0);
                assert!(proof.maximum_bridge_seconds<=f64::from(f32::EPSILON));
                let old_times=composite_clock(3,2,[&a.track,&z.track].into_iter(),&mut b,&c)?;
                let old_values=old_times.iter().map(|t|composed_at(a,z,&r,f64::from(*t),&mut b,&c).and_then(|v|portable_value(a.track.path,&v))).collect::<Result<Vec<_>>>()?.into_iter().flatten().collect();
                let old=Curve{track:Track{node:3,path:a.track.path,width:a.track.width,times:old_times,values:old_values},linear:false,cubic:false};
                let updated=Curve{track,linear:true,cubic:false};
                for t in (0..199).map(|k|(k as f64+0.6180339887498949)/199.).chain([f64::from(event),f64::from(f32::from_bits(event.to_bits()-1))]){
                    let expected=composed_at(a,z,&r,t,&mut b,&c)?;
                    max_baseline=max_baseline.max(error(a.track.path,&expected,&sample(&old,t)?)?);
                    let actual=error(a.track.path,&expected,&sample(&updated,t)?)?;
                    max_error=max_error.max(actual);assert!(actual<=PATH_TOL*1.05);calls+=1;
                }
            }
        }
        assert!(max_baseline>0.1);
        eprintln!("mixed independent laws: 96 trajectories, {calls} held-out/event probes, baseline max error={max_baseline:.9}, portable max error={max_error:.9}");
        Ok(())
    }
    #[test]fn overlapping_cubic_positional_weights_retain_authored_tangents_and_step_events()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<24,1<<30);
        let a=Curve{track:Track{node:0,path:"weights",width:2,times:vec![0.,0.37,1.],
            values:vec![0.0,0.0,0.1,0.,0.8,-0.1,0.3,0.4,0.3,0.05,-0.6,0.5,0.1,-0.2,0.2,0.1,0.,0.]},linear:false,cubic:true};
        let linear=Curve{track:Track{node:0,path:"weights",width:2,times:vec![0.,0.63,1.],values:vec![0.,0.,0.2,0.08,0.,0.1]},linear:true,cubic:false};
        let step=Curve{track:Track{node:0,path:"weights",width:2,times:vec![0.,0.413,0.86,1.],values:vec![0.,0.,0.05,0.13,0.,0.,0.,0.]},linear:false,cubic:false};
        let mut maximum=0f64;let mut count=0;
        for z in [&linear,&step]{let(track,contribution,proof)=compose_overlap(&a,z,&[0.;2],3,2,&mut b,&c)?;
            assert!(contribution&&proof.cubic_retained&&proof.qualified_probes>0);assert_eq!(track.values.len(),track.times.len()*6);
            let retained=Curve{track,linear:false,cubic:true};
            for k in 0..397{let t=(k as f64+0.381966011)/397.;let want=composed_at(&a,z,&[0.;2],t,&mut b,&c)?;let actual=error("weights",&want,&sample(&retained,t)?)?;maximum=maximum.max(actual);assert!(actual<=PATH_TOL);count+=1;}
        }
        eprintln!("actual mixed cubic coefficient overlaps: {count} held-out probes, maximum error={maximum:.9}");
        // K06 contribution whose source centers are all rest but real used
        // tangents create a short sub-frame motion must not be discarded.
        let zero=Curve{track:Track{node:0,path:"weights",width:1,times:vec![0.,1.],values:vec![0.,0.]},linear:true,cubic:false};
        let tangent=Curve{track:Track{node:0,path:"weights",width:1,times:vec![0.,1.],values:vec![0.,0.,0.6,-0.6,0.,0.]},linear:false,cubic:true};
        let (_,observed,proof)=compose_overlap(&zero,&tangent,&[0.],2,1,&mut b,&c)?;assert!(observed&&proof.cubic_retained);
        let unused=Curve{track:Track{node:0,path:"weights",width:1,times:vec![0.,1.],values:vec![0.6,0.,0.,0.,0.,0.6]},linear:false,cubic:true};
        assert!(!curve_contributes(&unused,&[0.]));Ok(())
    }
    #[test]#[ignore = "requires independent CC0 InterpolationTest original GLB"]
    fn actual_scene_cubic_trs_laws_compose_and_reopen_without_losing_distinct_channels()->Result<()>{
        let raw=std::fs::read(std::env::var("ASTERION_TEST_INTERPOLATION_GLB")?)?;let parsed=gltf::Gltf::from_slice(&raw)?;let glb=gltf::binary::Glb::from_slice(&raw)?;let bin=glb.bin.as_deref().ok_or("source BIN")?;let source_json:Value=serde_json::from_slice(&glb.json)?;
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<27,1<<31);let nodes=parsed.nodes().len();let mut tracks=Vec::new();let mut cubic=BTreeSet::new();let mut linear=BTreeSet::new();let mut paired=Vec::new();
        // Original independently authored interpolation curves. Their
        // known neutral local-coordinate charts are aligned in this test
        // fixture (not an asserted cross-character identity or signed K06).
        for (cubic_index,linear_index,path) in [(2,1,"scale"),(4,5,"rotation"),(7,8,"translation")]{
            let a=read_curve(parsed.animations().nth(cubic_index).unwrap().channels().next().unwrap(),bin,nodes,&mut b,&c)?;
            let mut z=read_curve(parsed.animations().nth(linear_index).unwrap().channels().next().unwrap(),bin,nodes,&mut b,&c)?;
            let reference=match path{"scale"=>vec![1.;3],"rotation"=>QID.to_vec(),_=>parsed.nodes().nth(a.track.node).unwrap().transform().decomposed().0.into_iter().map(f64::from).collect()};
            if path=="translation"{let source=parsed.nodes().nth(z.track.node).unwrap().transform().decomposed().0;for row in z.track.values.chunks_exact_mut(3){for k in 0..3{row[k]=(f64::from(row[k])-f64::from(source[k])+reference[k])as f32;}}}
            z.track.node=a.track.node;let end=a.track.times.last().copied().unwrap().max(z.track.times.last().copied().unwrap());let frames=(end*24.).ceil()as usize+1;
            // The authored scale source includes a real zero scale. Do not
            // fabricate an invertible compound law around that singularity;
            // retain the distinct exact cubic source instead.
            if path=="scale"{assert!(compose_overlap(&a,&z,&reference,frames,24,&mut b,&c).is_err());cubic.insert((a.track.node,a.track.path));tracks.push(a.track);continue;}
            let (mixed,_,proof)=compose_overlap(&a,&z,&reference,frames,24,&mut b,&c)?;
            if path=="translation"{assert!(proof.cubic_retained,"affine scene translation must retain authored cubic tangents");}
            let key=(mixed.node,mixed.path);if proof.cubic_retained{cubic.insert(key);}else{linear.insert(key);}
            tracks.push(mixed.clone());paired.push((a,z,reference,mixed,proof.cubic_retained));
        }
        // Distinct actual source tracks retain their independent original
        // clocks and curves exactly (not merely frame-center poses).
        for i in [0,3,6]{let curve=read_curve(parsed.animations().nth(i).unwrap().channels().next().unwrap(),bin,nodes,&mut b,&c)?;assert!(!curve.continuous());tracks.push(curve.track);}
        let mut metadata=source_json.clone();let binary=append_motion_channels(&mut metadata,bin,tracks.clone(),&linear,&cubic,&mut b,&c,"Mixed original scene qualification")?;
        let output=crate::owned_codec::pack_glb(&metadata,&binary,&mut b,&c)?;let final_glb=gltf::binary::Glb::from_slice(&output)?;let final_bin=final_glb.bin.as_deref().unwrap();let final_doc=gltf::Gltf::from_slice(&output)?.document;
        assert!(final_bin.starts_with(bin));assert_eq!(final_doc.animations().len(),parsed.animations().len()+1);exact_readback(&final_doc,final_bin,&tracks,&linear,&cubic,nodes,&mut b,&c)?;
        let (mut count,mut worst)=(0,0f64);for (a,z,reference,mixed,cubic_mode)in paired{let actual=Curve{track:mixed,linear:!cubic_mode,cubic:cubic_mode};let end=*actual.track.times.last().unwrap()as f64;
            for i in 0..503{let t=end*(i as f64+0.381966011)/503.;let wanted=composed_at(&a,&z,&reference,t,&mut b,&c)?;let error=error(a.track.path,&wanted,&sample(&actual,t)?)?;worst=worst.max(error);assert!(error<=PATH_TOL*1.05);count+=1;}}
        eprintln!("independent authored scene mixed TRS: {} exact reopened channels, {count} independent trajectory probes, max error {worst:.9}",tracks.len());Ok(())
    }
    #[test]#[ignore = "requires independent CC0 SimpleSkin and InterpolationTest original GLB files"]
    fn original_nonjoint_cubic_scene_pose_reaches_actual_skinned_hierarchy_at_subframe_times()->Result<()>{
        let simple=std::fs::read(std::env::var("ASTERION_TEST_SIMPLE_SKIN_GLB")?)?;let source=gltf::binary::Glb::from_slice(&simple)?;let bin=source.bin.as_deref().ok_or("actual SimpleSkin BIN")?;let mut j:Value=serde_json::from_slice(&source.json)?;
        let parent=j["nodes"].as_array().unwrap().len();let children=j["scenes"][0]["nodes"].clone();j["nodes"].as_array_mut().unwrap().push(json!({"children":children}));j["scenes"][0]["nodes"]=json!([parent]);
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<26,1<<29);let raw=crate::owned_codec::pack_glb(&j,bin,&mut b,&c)?;let doc=gltf::Gltf::from_slice(&raw)?.document;
        let rig=Rig::read(&doc,&j,bin,&mut b,&c)?;assert_eq!(rig.joint_index[parent],None);assert!(!rig.joints.is_empty());
        let joint=read_curve(doc.animations().next().unwrap().channels().next().unwrap(),bin,doc.nodes().len(),&mut b,&c)?;
        let neutral=std::fs::read(std::env::var("ASTERION_TEST_INTERPOLATION_GLB")?)?;let glb=gltf::binary::Glb::from_slice(&neutral)?;let neutral_bin=glb.bin.as_deref().unwrap();let neutral_doc=gltf::Gltf::from_slice(&neutral)?.document;
        let mut ancestor=read_curve(neutral_doc.animations().nth(7).unwrap().channels().next().unwrap(),neutral_bin,neutral_doc.nodes().len(),&mut b,&c)?;assert!(ancestor.cubic&&ancestor.track.path=="translation");
        // Controlled affine chart transfer of an independently authored
        // neutral source law into one identity ancestor, with actual original
        // geometry and skin unchanged. Does not assert a semantic K06 map.
        let rest=neutral_doc.nodes().nth(ancestor.track.node).unwrap().transform().decomposed().0;
        ancestor.track.node=parent;for row in ancestor.track.values.chunks_exact_mut(9){for k in 0..3{row[3+k]-=rest[k];}}
        let active=rig.order.iter().copied().collect::<BTreeSet<_>>();let mut before=rig.clone();let mut after=rig.clone();let pose=vec![QID;rig.joints.len()];let mut checks=0;
        let end=f64::from(*ancestor.track.times.last().unwrap());let mut worst=0f64;
        for i in 0..257{let t=end*((i*113%257)as f64+0.381966011)/257.;
            // Deliberately nonmonotonic probe order tests complete restoration.
            set_scene_pose(&doc,&rig,&mut before,&active,[&joint].into_iter(),t,&mut b,&c)?;
            set_scene_pose(&doc,&rig,&mut after,&active,[&joint,&ancestor].into_iter(),t,&mut b,&c)?;
            let a=skin_quality::portable_world(&before,&pose,&mut b,&c)?;let z=skin_quality::portable_world(&after,&pose,&mut b,&c)?;
            let delta:Vec3=sample(&ancestor,t)?.try_into().unwrap();
            for &node in &rig.order{let mut target=a[node];for k in 0..3{target[k][3]+=delta[k];}let e=bounded_error(target,z[node]);worst=worst.max(e);assert!(e<1e-8);checks+=1;}
        }
        assert!(checks>0);eprintln!("independent authored SimpleSkin hierarchy: {checks} exact nonjoint scene world witnesses, max error {worst:.9}");Ok(())
    }
    #[test]fn compound_scale_rejects_an_unobserved_singular_crossing()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<20,1<<24);
        let source=|x:Vec<f32>|Curve{track:Track{node:0,path:"scale",width:3,times:vec![0.,1.],
            values:x.into_iter().flat_map(|v|[v,1.,1.]).collect()},linear:true,cubic:false};
        let a=source(vec![-0.8,1.2]);let z=source(vec![1.,1.]);
        assert!(compose_overlap(&a,&z,&[1.;3],3,2,&mut b,&c).is_err());
        Ok(())
    }
    #[test]fn overlapping_motion_retains_subframe_authored_and_knowledge_events()->Result<()>{
        let signal=AtomicBool::new(false);let mut b=Numeric::new(1<<24,1<<28);
        let curve=|times:Vec<f32>,x:Vec<f32>,linear|Curve{track:Track{node:0,path:"translation",width:3,
            times,values:x.into_iter().flat_map(|x|[x,0.,0.]).collect()},linear,cubic:false};
        let original=curve(vec![0.,0.125,0.25,1.],vec![0.,2.,0.,0.],true);
        let knowledge=curve(vec![0.,0.375,0.5,1.],vec![0.,3.,0.,0.],false);
        let (track,contribution,_)=compose_overlap(&original,&knowledge,&[0.;3],3,2,&mut b,&signal)?;
        assert!(contribution);
        for (clock,value) in [(0.,0.),(0.125,2.),(0.25,0.),(0.375,3.),(0.5,0.),(1.,0.)]{
            let i=track.times.iter().position(|&t|t==clock).unwrap();assert_eq!(track.values[i*3],value);
        }
        let actual=Curve{track,linear:true,cubic:false};
        for i in 0..103{
            let time=(i as f64+0.382)/103.;
            assert!((sample(&actual,time)?[0]-sample(&original,time)?[0]-sample(&knowledge,time)?[0]).abs()<2e-6);
        }
        Ok(())
    }

}
