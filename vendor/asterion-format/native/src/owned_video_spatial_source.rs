//! An authenticated original animated GLB can teach both native authored
//! 3D rotations and raster phenomena. The display samples are explicitly
//! source-derived renders at exact original key times, never original video
//! capture or independently observed physical depth.
use crate::{operative::Budget,owned_inference::Budget as Numeric,owned_spatial_rotation as motion,Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{collections::BTreeSet,sync::atomic::AtomicBool};
fn count(v:&Value,key:&str)->Result<usize>{Ok(usize::try_from(v[key].as_u64().filter(|n|*n>0).ok_or("E_TYPE: actual source spatial extent")?)?)}
fn rational(v:f64)->Result<Value>{
    if !v.is_finite()||v<0.{return Err("E_CLOCK: exact original spatial key time".into());}
    if v==0.{return Ok(json!({"numerator":0,"denominator":1}));}
    let bits=v.to_bits();let exp=((bits>>52)&2047)as i32-1023-52;let mut n=(bits&((1u64<<52)-1))|(1u64<<52);
    let mut exponent=exp;while n%2==0{n/=2;exponent+=1;}
    let (n,d)=if exponent>=0{(u128::from(n).checked_mul(1u128.checked_shl(exponent as u32).ok_or("E_CLOCK: spatial key numerator scale")?).ok_or("E_CLOCK: spatial key numerator")?,1)}
        else{(u128::from(n),1u128.checked_shl((-exponent) as u32).ok_or("E_CLOCK: spatial key denominator")?)};
    Ok(json!({"numerator":i64::try_from(n)?,"denominator":u64::try_from(d)?}))
}
fn hash(v:&Value)->Result<String>{Ok(format!("{:x}",Sha256::digest(serde_json::to_vec(v)?)))}
fn source_name<'a>(node:&gltf::Node<'a>)->Option<&'a str>{node.name().filter(|n|!n.trim().is_empty())}
fn rotation_lesson(doc:&gltf::Document,bin:&[u8],clip:&gltf::Animation<'_>,active:&BTreeSet<usize>,start:f64,end:f64,
    ordinal:usize,frames:usize,tokens:usize,dense:bool,b:&mut Numeric,c:&AtomicBool)->Result<Value>{
    let mut joints=BTreeSet::new();let mut parents=vec![None;doc.nodes().len()];
    b.reserve((parents.len()as u64).checked_mul(64).ok_or("E_LIMIT: original spatial joint scope")?)?;
    for node in doc.nodes().filter(|n|active.contains(&n.index())){
        b.charge(16,c)?;
        for child in node.children(){parents[child.index()]=Some(node.index());}
        if let Some(skin)=node.skin(){for joint in skin.joints(){if active.contains(&joint.index()){joints.insert(joint.index());}}}
    }
    let mut lanes=Vec::new();let mut names=BTreeSet::new();let mut duplicate=BTreeSet::new();
    for node in doc.nodes().filter(|n|joints.contains(&n.index())){if let Some(name)=source_name(&node){if !names.insert(name.to_owned()){duplicate.insert(name.to_owned());}}}
    for channel in clip.channels(){let node=channel.target().node();if channel.target().property()==gltf::animation::Property::Rotation&&joints.contains(&node.index())&&
        source_name(&node).is_some_and(|n|!duplicate.contains(n)){lanes.push(channel);}}
    if lanes.is_empty(){return Ok(Value::Null);}
    let lane=&lanes[ordinal%lanes.len()];let node=lane.target().node();
    let name=source_name(&node).unwrap();let clip_name=clip.name().unwrap_or("");
    let named=!clip_name.trim().is_empty(); // unlabeled originals may still teach measured local motion
    let (t,r,s)=node.transform().decomposed();
    let mut parent=parents[node.index()];while parent.is_some_and(|i|!joints.contains(&i)){parent=parents[parent.unwrap()];}
    let parent_name=parent.and_then(|i|doc.nodes().nth(i)).and_then(|n|n.name().map(str::to_owned));
    let context=motion::joint_context(name,parent_name.as_deref(),t.map(f64::from),motion::normalize(r.map(f64::from))?,s.map(f64::from));
    let reader=lane.reader(|buffer|if buffer.index()==0{Some(bin)}else{None});
    let clock=reader.read_inputs().ok_or("E_CLOCK: original local rotation input")?;let n=clock.len();
    b.reserve((n as u64).checked_mul(64).ok_or("E_LIMIT: exact original local rotation samples")?)?;
    let times=clock.collect::<Vec<_>>();let samples=match reader.read_outputs(){Some(gltf::animation::util::ReadOutputs::Rotations(v))=>v.into_f32().collect::<Vec<_>>(),_=>return Err("E_TYPE: exact original rotation accessor".into())};
    let scheme=match lane.sampler().interpolation(){gltf::animation::Interpolation::Step=>"STEP",gltf::animation::Interpolation::Linear=>"LINEAR",gltf::animation::Interpolation::CubicSpline=>"CUBICSPLINE"};
    let target=if dense||!named{
        let factor=if scheme=="CUBICSPLINE"{3}else{1};
        if times.len().checked_mul(factor)!=Some(samples.len())||samples.iter().flatten().any(|v|!v.is_finite()){
            return Err("E_SHAPE: actual source rotation incidence".into());}
        crate::owned_spatial_curve_sampling::target::<4>(&times,scheme,start,end,frames,tokens,
            |t|motion::relative(r.map(f64::from),motion::sample_checked(&times,&samples,scheme,t,factor)?),
            motion::slerp,|a,z|1.-a.iter().zip(z).map(|(x,y)|x*y).sum::<f64>().abs().clamp(0.,1.),true,b,c)?
    }else{motion::source_target(r.map(f64::from),&times,&samples,scheme,start,end,frames,tokens,b,c)?};
    let mut lesson=json!({"schema":motion::MARKER,"clip":clip.index(),"authoredAction":clip_name,"jointOrdinal":node.index(),"joint":context,
        "target":target,"originalInterpolation":scheme,"originalKeyCount":times.len(),"originalKeyDigest":hash(&json!({"times":times,"samples":samples}))?,
        "sampledOriginalFullPhase":[start,end],"notCaptured3d":true,"authoredLocalRotationObserved":true,"sourceUnmodified":true});
    if dense||!named{lesson["curveProjection"]=json!("adaptive-original-key-and-interpolation-residual/1");}
    if !named{
        lesson["authoredAction"]=Value::Null;
        lesson["directionSource"]=json!("measured-local-curve-structure/1");
        lesson["directionLiteral"]=json!(crate::owned_spatial_curve_sampling::rotation_direction(&lesson["target"])?);
        lesson["unobservedSemanticActionName"]=json!(true);
    }
    Ok(lesson)
}
fn translation_lesson(doc:&gltf::Document,bin:&[u8],clip:&gltf::Animation<'_>,active:&BTreeSet<usize>,start:f64,end:f64,
    ordinal:usize,frames:usize,tokens:usize,dense:bool,b:&mut Numeric,c:&AtomicBool)->Result<Value>{
    use crate::owned_spatial_translation as travel;
    let scales=travel::metric_scales(doc,active,b,c)?;
    let mut parents=vec![None;doc.nodes().len()];let mut joints=BTreeSet::new();
    for node in doc.nodes().filter(|n|active.contains(&n.index())){
        for child in node.children(){parents[child.index()]=Some(node.index());}
        if let Some(skin)=node.skin(){for joint in skin.joints(){if active.contains(&joint.index()){joints.insert(joint.index());}}}
    }
    let mut names=BTreeSet::new();let mut duplicate=BTreeSet::new();
    for node in doc.nodes().filter(|n|joints.contains(&n.index())){if let Some(name)=source_name(&node){if !names.insert(name.to_owned()){duplicate.insert(name.to_owned());}}}
    let lanes=clip.channels().filter(|channel|{let node=channel.target().node();
        channel.target().property()==gltf::animation::Property::Translation&&scales.contains_key(&node.index())&&source_name(&node).is_some_and(|n|!duplicate.contains(n))
    }).collect::<Vec<_>>();
    if lanes.is_empty(){return Ok(Value::Null);}
    let lane=&lanes[ordinal%lanes.len()];let node=lane.target().node();let name=source_name(&node).unwrap();
    let clip_name=clip.name().unwrap_or("");let named=!clip_name.trim().is_empty();
    let(t,r,s)=node.transform().decomposed();let mut parent=parents[node.index()];
    while parent.is_some_and(|i|!joints.contains(&i)){parent=parents[parent.unwrap()];}
    let parent_name=parent.and_then(|i|doc.nodes().nth(i)).and_then(|n|n.name().map(str::to_owned));
    let joint=motion::joint_context(name,parent_name.as_deref(),t.map(f64::from),motion::normalize(r.map(f64::from))?,s.map(f64::from));
    let scale=scales[&node.index()];let reader=lane.reader(|buffer|if buffer.index()==0{Some(bin)}else{None});
    let clock=reader.read_inputs().ok_or("E_CLOCK: original translation input")?;let n=clock.len();
    b.reserve((n as u64).checked_mul(64).ok_or("E_LIMIT: actual original translation samples")?)?;
    let times=clock.collect::<Vec<_>>();let samples=match reader.read_outputs(){Some(gltf::animation::util::ReadOutputs::Translations(v))=>v.collect::<Vec<_>>(),_=>return Err("E_TYPE: original translation accessor".into())};
    let scheme=match lane.sampler().interpolation(){gltf::animation::Interpolation::Step=>"STEP",gltf::animation::Interpolation::Linear=>"LINEAR",gltf::animation::Interpolation::CubicSpline=>"CUBICSPLINE"};
    let target=if dense||!named{
        let factor=if scheme=="CUBICSPLINE"{3}else{1};
        if times.len().checked_mul(factor)!=Some(samples.len())||samples.iter().flatten().any(|v|!v.is_finite()){
            return Err("E_SHAPE: actual source translation incidence".into());}
        crate::owned_spatial_curve_sampling::target::<3>(&times,scheme,start,end,frames,tokens,
            |time|{let v=travel::sample_checked(&times,&samples,scheme,time,factor)?;
                Ok(std::array::from_fn(|i|(v[i]-f64::from(t[i]))/scale))},
            |a,z,p|Ok(std::array::from_fn(|i|a[i]*(1.-p)+z[i]*p)),
            |a,z|a.iter().zip(z).fold(0f64,|sum,(x,y)|sum.hypot(x-y)),false,b,c)?
    }else{travel::source_target(t.map(f64::from),scale,&times,&samples,scheme,start,end,frames,tokens,b,c)?};
    let mut lesson=json!({"schema":travel::MARKER,"clip":clip.index(),"authoredAction":clip_name,"jointOrdinal":node.index(),"joint":joint,
        "target":target,"sourceSkeletonLocalMetric":scale,"originalInterpolation":scheme,"originalKeyCount":times.len(),
        "originalKeyDigest":hash(&json!({"times":times,"samples":samples}))?,"sampledOriginalFullPhase":[start,end],
        "authoredLocalTranslationObserved":true,"notCaptured3d":true,"sourceUnmodified":true});
    if dense||!named{lesson["curveProjection"]=json!("adaptive-original-key-and-interpolation-residual/1");}
    if !named{
        lesson["authoredAction"]=Value::Null;
        lesson["directionSource"]=json!("measured-local-curve-structure/1");
        lesson["directionLiteral"]=json!(crate::owned_spatial_curve_sampling::translation_direction(&lesson["target"])?);
        lesson["unobservedSemanticActionName"]=json!(true);
    }
    Ok(lesson)
}
pub(crate) fn condition<'b>(q:&Value,info:&Value,b:&mut Budget<'b>,mut read:impl FnMut(u64,u64,&mut Budget<'b>)->Result<Vec<u8>>)->Result<Value>{
    let size=info["size"].as_u64().filter(|v|*v>0&&*v<=q["maximumSourceBytes"].as_u64().unwrap_or(0)).ok_or("E_LIMIT: original animated GLB size")?;
    let sha=info["sha256"].as_str().filter(|s|s.len()==64).ok_or("E_INTEGRITY: exact authored animation original digest")?;
    let available=b.limits.memory_bytes;
    if size.checked_mul(2).is_none_or(|n|n>available){return Err("E_RESOURCE_EXHAUSTED: original animated GLB memory".into());}
    let raw=read(0,size,b)?;
    if raw.len()as u64!=size||format!("{:x}",Sha256::digest(&raw))!=sha{return Err("E_INTEGRITY: original animated GLB changed".into());}
    b.charge(size.div_ceil(4),0)?;
    let mut n=Numeric::new(available-size,b.limits.work.saturating_sub(b.work));let c=b.cancellation();
    let result=(||->Result<Value>{
        let g=gltf::binary::Glb::from_slice(&raw)?;
        let bin=g.bin.as_deref().ok_or("E_CAPABILITY: original animated GLB requires embedded data")?;
        let (doc,_,_)=crate::scene_asset::reopen_editable_glb_document(&raw,&g.json,bin,None,&mut n,c)?;
        let scene=doc.default_scene().or_else(||doc.scenes().next()).ok_or("E_CAPABILITY: actual animated scene")?;
        let mut active=BTreeSet::new();let mut pending=scene.nodes().collect::<Vec<_>>();
        while let Some(node)=pending.pop(){n.charge(8,c)?;if !active.insert(node.index()){return Err("E_TOPOLOGY: actual animated scene hierarchy".into());}pending.extend(node.children());}
        let clips=doc.animations().filter(|a|a.channels().any(|ch|active.contains(&ch.target().node().index()))).collect::<Vec<_>>();
        if clips.is_empty(){return Err("E_CAPABILITY: original GLB has no active authored motion".into());}
        let visit=q["nativeSpatialVisit"].as_u64().unwrap_or(0);
        let clip=if let Some(ordinal)=q["track"].as_u64(){clips.iter().find(|a|a.index()as u64==ordinal).ok_or("E_CLOCK: exact authored clip ordinal")?}
            else{&clips[(visit%clips.len()as u64)as usize]};
        let mut clock=Vec::<f32>::new();
        for channel in clip.channels().filter(|ch|active.contains(&ch.target().node().index())){
            let reader=channel.reader(|buffer|if buffer.index()==0{Some(bin)}else{None});
            let keys=reader.read_inputs().ok_or("E_CLOCK: original authored clip time accessor")?;
            n.reserve((keys.len()as u64).checked_mul(8).ok_or("E_LIMIT: actual authored clock roster")?)?;
            for t in keys{n.charge(4,c)?;if !t.is_finite()||t<0.{return Err("E_CLOCK: finite original authored time".into());}clock.push(t);}
        }
        clock.sort_by(f32::total_cmp);clock.dedup_by(|a,z|*a==*z);
        let original_key_count=clock.len();let original_clock_digest=hash(&json!(clock))?;
        let maximum=count(q,"maximumFrames")?;
        if clock.len()<2||maximum<2{return Err("E_CLOCK: actual authored clip key extent".into());}
        let dense=clock.len()>maximum;
        // Exact original union digest remains above. Dense source clips
        // are now eligible using a bounded representative render clock;
        // local channel targets still use their complete original accessors.
        if dense{clock=crate::owned_spatial_curve_sampling::render_clock(&clock,maximum,visit,&mut n,c)?;}
        // A continuous authored clip can move enormously between only two
        // original accessor keys. A derived uniform display sample roster
        // exposes those actual interpolated poses; original keys and their
        // exact source commitment are retained, never called observed video.
        let available=maximum-clock.len();
        let desired=count(q,"nativeSpatialMotionFrames")?;
        let extra=available.min(desired.saturating_sub(2));
        n.reserve((extra as u64).checked_mul(8).ok_or("E_LIMIT: authored render clock samples")?)?;
        let lo=f64::from(clock[0]);let span=f64::from(*clock.last().unwrap())-lo;
        for i in 1..=extra{n.charge(16,c)?;clock.push((lo+span*i as f64/(extra+1)as f64)as f32);}
        clock.sort_by(f32::total_cmp);clock.dedup_by(|a,z|*a==*z);
        let positions=clock.iter().map(|v|rational(f64::from(*v))).collect::<Result<Vec<_>>>()?;
        let durations=(0..clock.len()).map(|i|rational(if i+1<clock.len(){f64::from(clock[i+1])-f64::from(clock[i])}else{0.})).collect::<Result<Vec<_>>>()?;
        let clock_digest=hash(&json!({"original":sha,"clip":clip.index(),"positions":positions,"durations":durations,"schema":motion::MARKER}))?;
        let canvas=q["nativeSpatialCanvas"].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: exact signed spatial canvas")?;
        let h=usize::try_from(canvas[0].as_u64().ok_or("E_TYPE: authored render height")?)?;let w=usize::try_from(canvas[1].as_u64().ok_or("E_TYPE: authored render width")?)?;
        let pixels=w.checked_mul(h).filter(|n|*n>0&&*n<=count(q,"maximumFramePixels").unwrap_or(0)).ok_or("E_LIMIT: original authored render canvas")?;
        let shape=json!([1,4,clock.len(),h,w]);
        let mut meta=json!({"container":"glb-authored-motion","track":clip.index(),"schedule":null,"clipName":clip.name(),"sourceDerivedRendering":true,
            "captureClaimed":false,"originalSha256":sha,"authoredClock":true,"originalKeyCount":original_key_count,
            "originalKeyClockDigest":original_clock_digest,"includesDerivedIntermediatePoseSamples":clock.len()>original_key_count});
        if dense{
            meta["authoredRasterProjection"]=json!({"scheme":"ordered-original-key-strata/1","sourceVisit":visit,
                "originalKeyCount":original_key_count,"representedRasterKeys":clock.len(),
                "allOriginalKeyTimesRendered":false,"completeOriginalChannelAccessorsAvailable":true});
        }
        let mut native=json!({"source":meta,"width":w,"height":h,"frameCount":clock.len(),"declaredDurations":vec![Value::Null;clock.len()],
            "sourceShape":shape,"frameClockDigest":clock_digest,"originalResourcePreserved":true,"canonicalRepresentationReplaced":false,
            "pixelRepresentation":"source-derived-native-glb-rgba8","conversion":"authored local transform rendering","nativeSpatialMotion":motion::MARKER});
        if q["mode"]=="describe"{return Ok(json!({"frames":{"shape":shape,"dtype":"f32"},"positions":positions,"durations":durations,"sourceSha256":sha,"native":native}));}
        if q["mode"]!="window"||q["observedWindowSource"]["frameClockDigest"]!=clock_digest||q["observedWindowSource"]["sourceSha256"]!=sha||
            q["observedWindowSource"]["frameCount"]!=clock.len()as u64{return Err("E_CLOCK: actual authored GLB window binding".into());}
        let origin:[usize;4]=serde_json::from_value(q["origin"].clone())?;let extent:[usize;4]=serde_json::from_value(q["conditioningExtent"].clone())?;
        if origin[0]!=0||origin[2]!=0||origin[3]!=0||extent[0]!=4||extent[2]!=h||extent[3]!=w||origin[1]>=clock.len()||extent[1]==0{
            return Err("E_SHAPE: actual signed spatial derived raster window".into());}
        let actual=extent[1].min(clock.len()-origin[1]);
        let total=pixels.checked_mul(extent[1]).and_then(|v|v.checked_mul(4)).ok_or("E_LIMIT: actual source raster window")?;
        n.reserve((total as u64).checked_mul(64).ok_or("E_LIMIT: actual source raster wire")?)?;
        let render_limit=usize::try_from(n.max_bytes.saturating_sub(n.live_bytes))?;
        let settings=crate::scene_asset::RenderBudget{resource_bytes:raw.len(),decoded_bytes:render_limit,vertices:render_limit/64,triangles:render_limit/16,
            texture_pixels:render_limit/16,fragment_work:n.max_work.saturating_sub(n.work),nodes:doc.nodes().len()};
        let work=std::cell::Cell::new(0);let asset=crate::scene_asset::NativeAsset::load_observed(&raw,&json!({"scene":scene.index()}),json!({"source":"authored moving GLB"}),&settings,c,&work)?;
        n.charge(work.get(),c)?;n.reserve(asset.resident_bytes()?)?;
        let bounds=asset.describe()["bounds"].clone();let lo:[f64;3]=serde_json::from_value(bounds[0].clone())?;let hi:[f64;3]=serde_json::from_value(bounds[1].clone())?;
        let center=std::array::from_fn::<_,3,_>(|i|lo[i]*0.5+hi[i]*0.5);let span=(hi[0]-lo[0]).hypot(hi[1]-lo[1]).hypot(hi[2]-lo[2]);
        if !span.is_finite()||span<=0.{return Err("E_EVIDENCE: actual authored model bounds".into());}
        let height=span.max((hi[0]-lo[0])*h as f64/w as f64)*1.5;
        let camera=json!({"projection":"orthographic","height":height,"position":[center[0],center[1],center[2]+3.*span],
            "target":center,"up":[0,1,0],"near":span*0.001,"far":span*8.});
        let mut raster=vec![0f32;total];
        for f in 0..actual{
            let view=crate::scene_asset::NativeView::from_value(&json!({"mode":"surface","background":[0,0,0,0],"camera":camera,"loopAnimation":false,
                "animation":clip.index(),"time":clock[origin[1]+f]}))?;
            let mut settings=settings.clone();settings.fragment_work=n.max_work.saturating_sub(n.work);
            settings.decoded_bytes=usize::try_from(n.max_bytes.saturating_sub(n.live_bytes))?;
            let mut work=0;let rendered=asset.render_observed(w as u32,h as u32,&view,&settings,c,1,&mut work)?;
            n.charge(work,c)?;n.charge(pixels as u64*4,c)?;
            for (p,pixel)in rendered.rgba().chunks_exact(4).enumerate(){for ch in 0..4{raster[(ch*extent[1]+f)*pixels+p]=f32::from(pixel[ch])/127.5-1.;}}
        }
        let past=origin[1]+actual;
        native["declaredDurations"]=json!(vec![Value::Null;actual]);
        native["clockWindow"]=json!({"firstFrame":origin[1],"frameCount":actual,"clockDigest":clock_digest,"digestCoversFullSource":true});
        native["conditioning"]=json!({"origin":origin,"validExtent":[4,actual,h,w],"viewExtent":extent,"paddingIsObserved":false,
            "coordinateSystem":"source-derived-native-glb-raster"});
        native["actualRenderCamera"]=camera;
        if q["nativeSpatialMotionTokens"].as_u64().is_some(){
            let frame_count=count(q,"nativeSpatialMotionFrames")?;let tokens=count(q,"nativeSpatialMotionTokens")?;
            let ordinal=origin[1].wrapping_add(visit as usize);
            let spatial_travel=q["nativeSpatialTranslation"]==crate::owned_spatial_translation::MARKER;
            let travel_first=spatial_travel&&(q["nativeSpatialTravelCourse"]==true||(ordinal+usize::from(u8::from_str_radix(&sha[..2],16)?))%2==1);
            if spatial_travel{
                native["nativeSpatialTranslation"]=json!(crate::owned_spatial_translation::MARKER);
                let lesson=n.with_live_scope(|n|translation_lesson(&doc,bin,clip,&active,f64::from(clock[0]),f64::from(*clock.last().unwrap()),
                    ordinal/2,frame_count,tokens,dense,n,c));
                match lesson{Ok(v)=>native["authoredTranslation"]=v,Err(e)if e.to_string().starts_with("E_EVIDENCE:")=>{},Err(e)=>return Err(e)}
            }
            let lesson=n.with_live_scope(|n|rotation_lesson(&doc,bin,clip,&active,f64::from(clock[0]),f64::from(*clock.last().unwrap()),
                if spatial_travel{ordinal/2}else{ordinal},frame_count,tokens,dense,n,c));
            match lesson{Ok(v)=>native["authoredRotation"]=v,Err(e)if e.to_string().starts_with("E_EVIDENCE:")=>{},Err(e)=>return Err(e)}
            if spatial_travel{native["preferAuthoredTranslation"]=json!(travel_first);}
        }
        Ok(json!({"frames":{"shape":[1,4,extent[1],h,w],"dtype":"f32","values":raster},"positions":positions[origin[1]..past],
            "durations":durations[origin[1]..past],"sourceSha256":sha,"native":native}))
    })();
    b.record_observed(n.work,0,true)?;result
}
