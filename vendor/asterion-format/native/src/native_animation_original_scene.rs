//! Exact original-scene clip playback on the identical receiver. There is
//! no correspondence problem: preserve authored nodes (including nonrigged
//! objects), interpolation and complete scene identity; only retime clocks.
use super::*;
use gltf::animation::{Property,Interpolation,util::ReadOutputs};

#[derive(Clone)]
struct Curve{node:usize,path:&'static str,width:usize,scheme:Interpolation,times:Vec<f32>,values:Vec<f32>,source_output:usize}
fn read(channel:gltf::animation::Channel<'_>,bin:&[u8],b:&mut Numeric,c:&AtomicBool)->Result<Curve>{
    let target=channel.target();let (path,mut width)=match target.property(){Property::Rotation=>("rotation",4),Property::Translation=>("translation",3),Property::Scale=>("scale",3),Property::MorphTargetWeights=>("weights",0)};
    let sampler=channel.sampler();let scheme=sampler.interpolation();
    b.reserve((sampler.input().count()as u64).checked_mul(4).and_then(|n|n.checked_add((sampler.output().count()as u64).checked_mul(16)?)).ok_or("E_LIMIT: exact original scene curve")?)?;
    let reader=channel.reader(|buffer|if buffer.index()==0{Some(bin)}else{None});let times=reader.read_inputs().ok_or("E_CLOCK: exact scene clip input")?.collect::<Vec<_>>();
    let values=match (path,reader.read_outputs()){
        ("rotation",Some(ReadOutputs::Rotations(v)))=>v.into_f32().flatten().collect::<Vec<_>>(),
        ("translation",Some(ReadOutputs::Translations(v)))|("scale",Some(ReadOutputs::Scales(v)))=>v.flatten().collect(),
        ("weights",Some(ReadOutputs::MorphTargetWeights(v)))=>v.into_f32().collect(),_=>return Err("E_TYPE: actual original scene output accessor".into())};
    if times.is_empty()||times.iter().any(|v|!v.is_finite()||*v<0.)||times.windows(2).any(|v|v[0]>=v[1])||values.iter().any(|v|!v.is_finite()){return Err("E_CLOCK: invalid original scene curve".into());}
    let factor=if scheme==Interpolation::CubicSpline{3}else{1};if width==0{width=values.len()/times.len()/factor;}
    if width==0||times.len().checked_mul(width).and_then(|n|n.checked_mul(factor))!=Some(values.len()){return Err("E_SHAPE: actual scene curve incidence".into());}
    b.charge((values.len()as u64+times.len()as u64)*8,c)?;
    Ok(Curve{node:target.node().index(),path,width,scheme,times,values,source_output:sampler.output().index()})
}
fn sample(curve:&Curve,t:f64)->Result<Vec<f32>>{if curve.scheme==Interpolation::CubicSpline{crate::scene_asset::sample_portable_cubic_weights(&curve.times,&curve.values,curve.width,t)}else{crate::scene_asset::sample_portable_pose(&curve.times,&curve.values,curve.width,curve.path=="rotation",curve.scheme==Interpolation::Linear,t)}}
fn error(path:&str,a:&[f32],z:&[f32])->Result<f64>{
    if a.len()!=z.len(){return Err("E_SHAPE: actual scene sample width".into());}
    if path=="rotation"{
        let a=qnormalize(a.iter().map(|&v|f64::from(v)).collect::<Vec<_>>().try_into().map_err(|_|"E_SHAPE: actual scene quaternion")?)?;
        let z=qnormalize(z.iter().map(|&v|f64::from(v)).collect::<Vec<_>>().try_into().map_err(|_|"E_SHAPE: actual scene quaternion")?)?;
        let plus=a.iter().zip(z).map(|(&a,z)|(a+z).powi(2)).sum::<f64>();let minus=a.iter().zip(z).map(|(&a,z)|(a-z).powi(2)).sum::<f64>();return Ok(plus.min(minus).sqrt());
    }
    Ok(a.iter().zip(z).map(|(&a,&z)|{let(a,z)=(f64::from(a),f64::from(z));(a-z).abs()/a.abs().max(z.abs()).max(1.)}).fold(0.,f64::max))
}
fn retime(source:&Curve,lo:f64,hi:f64,end:f32,b:&mut Numeric,c:&AtomicBool)->Result<Curve>{
    let factor=f64::from(end)/(hi-lo);let mut out=source.clone();
    b.reserve((source.times.len()as u64+source.values.len()as u64).checked_mul(4).ok_or("E_LIMIT: exact original scene retime")?)?;
    out.times=source.times.iter().map(|&t|((f64::from(t)-lo)*factor)as f32).collect();
    if out.times.iter().any(|v|!v.is_finite()||*v<0.||*v>end)||out.times.windows(2).any(|p|p[0]>=p[1]){return Err("E_CLOCK: requested scene duration cannot retain distinct authored event clocks".into());}
    if source.scheme==Interpolation::CubicSpline{
        // Each in/out tangent is per second in glTF. Scale by the exact
        // actual portable interval ratio to retain every segment's Hermite
        // displacement after rounding times to binary32.
        for (i,pair) in source.times.windows(2).enumerate(){b.charge(source.width as u64*8,c)?;
            let ratio=(f64::from(pair[1])-f64::from(pair[0]))/(f64::from(out.times[i+1])-f64::from(out.times[i]));
            for k in 0..source.width{for offset in [(3*i+2)*source.width+k,(3*(i+1))*source.width+k]{let v=(f64::from(source.values[offset])*ratio)as f32;if !v.is_finite(){return Err("E_NUMERIC: original scene retimed tangent overflow".into());}out.values[offset]=v;}}
        }
    }
    Ok(out)
}
fn verify(source:&Curve,actual:&Curve,b:&mut Numeric,c:&AtomicBool)->Result<(usize,f64)>{
    let mut checks=0;let mut worst=0f64;
    for i in 0..source.times.len(){
        let a=sample(source,f64::from(source.times[i]))?;let z=sample(actual,f64::from(actual.times[i]))?;b.charge(source.width as u64*32,c)?;
        worst=worst.max(error(source.path,&a,&z)?);checks+=1;
        if i+1<source.times.len(){for u in [0.17320508075688773,0.5,0.8273268353539886]{
            let t=|clock:&[f32]|f64::from(clock[i])+(f64::from(clock[i+1])-f64::from(clock[i]))*u;
            let a=sample(source,t(&source.times))?;let z=sample(actual,t(&actual.times))?;b.charge(source.width as u64*64,c)?;
            worst=worst.max(error(source.path,&a,&z)?);checks+=1;
        }}
    }
    if worst>2e-6{return Err("E_EVIDENCE: exact original scene retime failed curve readback".into());}Ok((checks,worst))
}
fn append(data:&[f32],width:usize,kind:&str,time:bool,output:&mut Value,bin:&mut Vec<u8>,b:&mut Numeric,c:&AtomicBool)->Result<usize>{
    let bytes=data.len().checked_mul(4).ok_or("E_LIMIT: actual scene accessor bytes")?;b.reserve(bytes as u64+512)?;b.charge(bytes as u64*2,c)?;
    let offset=bin.len();bin.try_reserve_exact(bytes)?;for &v in data{bin.extend_from_slice(&v.to_le_bytes());}
    let views=output["bufferViews"].as_array_mut().ok_or("E_SHAPE: original scene buffer views")?;let view=views.len();views.push(json!({"buffer":0,"byteOffset":offset,"byteLength":bytes}));
    let access=output["accessors"].as_array_mut().ok_or("E_SHAPE: original scene accessors")?;let id=access.len();let mut row=json!({"bufferView":view,"componentType":5126,"count":data.len()/width,"type":kind});
    if time{row["min"]=json!([data[0]]);row["max"]=json!([data[data.len()-1]]);}access.push(row);Ok(id)
}
/// Export one derivative of the complete original scene animation. The raw
/// retained original and every previous animation remain unchanged.
pub(super) fn produce(raw:&[u8],requested:Option<usize>,frames:usize,fps:usize,closed:bool,b:&mut Numeric,c:&AtomicBool)->Result<(Vec<u8>,Value)>{
    if frames<2||fps==0{return Err("E_CLOCK: original scene playback extent".into());}
    let source=gltf::binary::Glb::from_slice(raw)?;let bin=source.bin.as_deref().ok_or("E_TYPE: original scene embedded BIN")?;
    let (doc,j,_)=crate::scene_asset::reopen_editable_glb_document(raw,&source.json,bin,None,b,c)?;
    let (output,bytes,expected,mut proof,ordinal)=retime_document(&doc,&j,bin,requested,frames,fps,closed,b,c)?;
    let result=crate::owned_codec::pack_glb(&output,&bytes,b,c)?;
    let reopened=gltf::binary::Glb::from_slice(&result)?;let out_bin=reopened.bin.as_deref().ok_or("E_INTEGRITY: derivative original scene BIN")?;
    let (actual,actual_json,_)=crate::scene_asset::reopen_editable_glb_document(&result,&reopened.json,out_bin,None,b,c)?;
    if out_bin.get(..bin.len())!=Some(bin)||actual_json!=output{return Err("E_INTEGRITY: original scene source/derivative serialization changed".into());}
    let checks=verify_encoded(&actual,out_bin,&expected,b,c)?;proof["editableContinuity"]["serializedKeysAndInterpolationVerified"]=json!(true);proof["editableContinuity"]["serializedIndependentChannelChecks"]=json!(checks);
    let sha=format!("{:x}",Sha256::digest(raw));proof["targetSha256"]=json!(sha);proof["donorSha256"]=json!(sha);
    Ok((result,json!({"rig":{"schema":"asterion.e04-general-rig/1","sourceGeometryUnmodified":true,"originalSceneClipRetained":true},"motion":proof,"originalSceneClipOrdinal":ordinal})))
}
fn retime_document(doc:&gltf::Document,j:&Value,bin:&[u8],requested:Option<usize>,frames:usize,fps:usize,closed:bool,b:&mut Numeric,c:&AtomicBool)->Result<(Value,Vec<u8>,Vec<Curve>,Value,usize)>{
    let animation=if let Some(i)=requested{doc.animations().nth(i).ok_or("E_SCOPE: exact source scene clip ordinal")?}else if doc.animations().len()==1{doc.animations().next().unwrap()}else{return Err("E_SCOPE: select one original scene clip".into());};
    let ordinal=animation.index();let original=&j["animations"][ordinal];let raw_channels=rows(&original["channels"])?;
    if raw_channels.is_empty()||raw_channels.len()!=animation.channels().count(){return Err("E_CAPABILITY: complete original scene clip has unsupported channels; retain original".into());}
    let mut curves=Vec::new();let mut seen=BTreeSet::new();let mut lo=f64::INFINITY;let mut hi=f64::NEG_INFINITY;
    for (channel,raw_channel) in animation.channels().zip(raw_channels){let curve=read(channel,bin,b,c)?;
        if raw_channel["target"]["node"].as_u64()!=Some(curve.node as u64)||raw_channel["target"]["path"]!=curve.path||!seen.insert((curve.node,curve.path)){return Err("E_BINDING: exact source scene channel roster".into());}
        lo=lo.min(f64::from(curve.times[0]));hi=hi.max(f64::from(curve.times[curve.times.len()-1]));curves.push(curve);
    }
    if !lo.is_finite()||!hi.is_finite()||hi<=lo{return Err("E_CLOCK: actual original scene duration".into());}
    let end=portable_frame_clock(frames-1,fps)?;if end<=0.{return Err("E_CLOCK: actual retimed scene duration".into());}
    if bin.len()%4!=0{return Err("E_INTEGRITY: original embedded scene BIN alignment".into());}
    b.reserve(crate::native_program::value_bytes(j,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;b.reserve(bin.len()as u64)?;
    let mut output=j.clone();let mut bytes=bin.to_vec();let mut copy=original.clone();copy["name"]=json!(format!("{} — Asterion original scene",animation.name().unwrap_or("Original clip")));
    let mut samplers=Vec::new();let mut channels=Vec::new();let mut expected=Vec::new();let mut probes=0usize;let mut worst=0f64;let mut transferred=Vec::new();
    for (curve,channel) in curves.iter().zip(raw_channels){
        if closed&&error(curve.path,&sample(curve,lo)?,&sample(curve,hi)?)?>2e-6{return Err("E_CLOCK: selected original scene is not closed; choose finite playback".into());}
        let target=retime(curve,lo,hi,end,b,c)?;let (n,e)=verify(curve,&target,b,c)?;probes=probes.checked_add(n).ok_or("E_LIMIT: actual scene sample checks")?;worst=worst.max(e);
        let original_sampler=index(&channel["sampler"])?;let mut sampler=original["samplers"][original_sampler].clone();
        sampler["input"]=json!(append(&target.times,1,"SCALAR",true,&mut output,&mut bytes,b,c)?);
        if target.scheme==Interpolation::CubicSpline{let width=if target.path=="weights"{1}else{target.width};let kind=match width{1=>"SCALAR",3=>"VEC3",4=>"VEC4",_=>return Err("E_SHAPE: cubic original scene accessor width".into())};
            sampler["output"]=json!(append(&target.values,width,kind,false,&mut output,&mut bytes,b,c)?);
        }else if sampler["output"].as_u64()!=Some(curve.source_output as u64){return Err("E_BINDING: original scene exact value accessor".into());}
        let mut channel=channel.clone();channel["sampler"]=json!(samplers.len());channels.push(channel);samplers.push(sampler);
        transferred.push(json!({"sourceNode":curve.node,"targetNode":curve.node,"path":curve.path,"interpolation":match curve.scheme{Interpolation::Linear=>"LINEAR",Interpolation::Step=>"STEP",Interpolation::CubicSpline=>"CUBICSPLINE"},"keys":curve.times.len()}));expected.push(target);
    }
    copy["samplers"]=json!(samplers);copy["channels"]=json!(channels);output["animations"].as_array_mut().unwrap().push(copy);output["buffers"][0]["byteLength"]=json!(bytes.len());
    let proof=json!({"schema":retarget::SCHEMA,"originalClipOrdinal":ordinal,"originalClipName":animation.name(),"originalSeconds":[lo,hi],"sourceAuthoredMotion":true,"exactSameSceneNodeBinding":true,"transferredChannels":transferred,"unresolvedOriginalChannels":[],"originalGeometryMaterialAndBindPreserved":true,"editableContinuity":{"sourceCurveAndSkinCompared":false,"originalSceneCurveProbes":probes,"maximumPortableCurveError":worst,"serializedKeysAndInterpolationVerified":false,"independentMotionQualityVerified":false},"independentCaptureClaimed":false,"independentMotionQualityVerified":false});
    Ok((output,bytes,expected,proof,ordinal))
}
fn verify_encoded(doc:&gltf::Document,bin:&[u8],expected:&[Curve],b:&mut Numeric,c:&AtomicBool)->Result<usize>{
    let last=doc.animations().last().ok_or("E_INTEGRITY: actual original scene derivative clip")?;if last.channels().count()!=expected.len(){return Err("E_INTEGRITY: retained scene channel count".into());}
    for (channel,want)in last.channels().zip(expected){let actual=read(channel,bin,b,c)?;let same=|a:&[f32],z:&[f32]|a.len()==z.len()&&a.iter().zip(z).all(|(&a,&z)|a.to_bits()==z.to_bits());
        if actual.node!=want.node||actual.path!=want.path||actual.scheme!=want.scheme||actual.width!=want.width||!same(&actual.times,&want.times)||!same(&actual.values,&want.values){return Err("E_INTEGRITY: reopened original scene motion changed".into());}}
    Ok(expected.len())
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn arbitrary_scene_cubic_retime_preserves_original_subframe_law()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<24,1<<27);let original=Curve{node:3,path:"translation",width:3,scheme:Interpolation::CubicSpline,times:vec![0.4,0.61,1.9],values:vec![0.,0.,0.,0.,0.,0.,1.,0.4,0.,0.2,0.,0.3,1.,2.,3.,1.,0.,0.5,0.8,0.1,0.,2.,3.,1.,0.,0.,0.],source_output:2};
        let target=retime(&original,0.4f32 as f64,1.9f32 as f64,0.37,&mut b,&c)?;assert_eq!(target.times[0],0.);assert_eq!(*target.times.last().unwrap(),0.37);assert!(verify(&original,&target,&mut b,&c)?.1<2e-6);
        let step=Curve{node:5,path:"translation",width:3,scheme:Interpolation::Step,times:vec![0.4,0.61,1.9],values:vec![0.,0.,0.,3.,0.,0.,0.,0.,0.],source_output:1};
        let target=retime(&step,0.4f32 as f64,1.9f32 as f64,0.37,&mut b,&c)?;assert_eq!(step.values,target.values);assert_eq!(verify(&step,&target,&mut b,&c)?.1,0.);Ok(())
    }
    #[test]#[ignore = "requires independent CC0 RobotExpressive and InterpolationTest originals"]
    fn full_unrigged_and_rigged_scene_clips_reopen_with_every_authored_channel()->Result<()>{
        let paths=[std::env::var("ASTERION_TEST_COMPLEX_MORPH_GLB")?,std::env::var("ASTERION_TEST_INTERPOLATION_GLB")?];let c=AtomicBool::new(false);
        let mut results=Vec::new();for path in paths{let raw=std::fs::read(path)?;let parsed=gltf::Gltf::from_slice(&raw)?;let glb=gltf::binary::Glb::from_slice(&raw)?;let bin=glb.bin.as_deref().ok_or("source BIN")?;let j:Value=serde_json::from_slice(&glb.json)?;
            let known_skin_nodes=parsed.skins().flat_map(|s|s.joints().map(|n|n.index())).collect::<BTreeSet<_>>();let (mut clips,mut total,mut non_skin,mut cubic,mut probes,mut max_error)=(0,0,0,0,0,0f64);
            for clip in parsed.animations(){let mut b=Numeric::new(1<<28,1<<31);let ordinal=clip.index();let (metadata,binary,expected,proof,_)=retime_document(&parsed.document,&j,bin,Some(ordinal),42,24,false,&mut b,&c)?;
                let output=crate::owned_codec::pack_glb(&metadata,&binary,&mut b,&c)?;let bytes=gltf::binary::Glb::from_slice(&output)?;let actual=gltf::Gltf::from_slice(&output)?;let actual_json:Value=serde_json::from_slice(&bytes.json)?;
                assert_eq!(verify_encoded(&actual.document,bytes.bin.as_deref().unwrap(),&expected,&mut b,&c)?,clip.channels().count());
                assert_eq!(actual_json,metadata);assert_eq!(actual_json["animations"].as_array().unwrap().len(),j["animations"].as_array().unwrap().len()+1);
                assert_eq!(&actual_json["animations"].as_array().unwrap()[..j["animations"].as_array().unwrap().len()],j["animations"].as_array().unwrap());
                for key in ["scenes","nodes","meshes","materials","skins","textures","images","samplers"]{assert_eq!(actual_json[key],j[key]);}
                assert_eq!(bytes.bin.as_deref().unwrap().get(..bin.len()),Some(bin));
                let new=actual.animations().last().unwrap();for channel in new.channels(){total+=1;let node=channel.target().node().index();if !known_skin_nodes.contains(&node)&&channel.target().property()!=Property::MorphTargetWeights{non_skin+=1;}
                    if channel.sampler().interpolation()==Interpolation::CubicSpline{cubic+=1;}}
                clips+=1;probes+=proof["editableContinuity"]["originalSceneCurveProbes"].as_u64().unwrap() as usize;max_error=max_error.max(proof["editableContinuity"]["maximumPortableCurveError"].as_f64().unwrap());
            }
            eprintln!("independent authored scene: {clips} clips, {total} exact reopened channels, {non_skin} original non-skin TRS, {cubic} cubic laws, {probes} event/interval probes, maximum error {max_error:.9}");results.push((clips,total,non_skin,cubic,probes));
        }
        assert!(results.iter().all(|&(clips,total,_,_,probes)|clips>0&&total>0&&probes>0));assert!(results.iter().any(|r|r.2>0&&r.3>0));assert!(results.iter().any(|r|r.1>r.2));Ok(())
    }
}
