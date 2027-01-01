//! The VRM 1.0/0.x avatar contract declares actual mouth expressions, even
//! when all node and target names are unfamiliar. Bind those expressions
//! to the receiver's decoded nonzero positional morph fields; never infer
//! a speaking actor from a mesh label or invent an unobserved mouth.
use super::*;
#[path="native_animation_facial_composition.rs"]mod continuous;

pub(super) const SCHEMA: &str = "asterion.e04-avatar-speech/1";
const KEYS: [&str; 5] = ["aa", "ih", "ou", "ee", "oh"];

#[derive(Clone,Copy)] struct Binding { node: usize, target: usize, factor: f64 }
/// Read actual positional differences, including zero values and primitive
/// order. Two distinct labels for the same field do not establish distinct
/// avatar vowel shapes.
fn positional_field(doc:&gltf::Document,node:usize,target:usize,bin:&[u8],b:&mut Numeric,c:&AtomicBool)->Result<Option<String>>{
    let Some(mesh)=doc.nodes().nth(node).and_then(|n|n.mesh())else{return Ok(None);};
    let mut observed=false;let mut digest=Sha256::new();
    for primitive in mesh.primitives(){
        if target>=primitive.morph_targets().len(){return Ok(None);}
        let reader=primitive.reader(|v|if v.index()==0{Some(bin)}else{None});
        let Some((Some(positions),_,_))=reader.read_morph_targets().nth(target)else{digest.update([0]);continue};
        digest.update([1]);
        for delta in positions{b.charge(12,c)?;if delta.iter().any(|v|!v.is_finite()){return Ok(None)}
            observed|=delta.iter().any(|v|*v!=0.);
            for v in delta{digest.update(v.to_le_bytes());}
        }
    }
    Ok(observed.then(||format!("{:x}",digest.finalize())))
}
fn bindings(doc:&gltf::Document,j:&Value,rig:&Rig,bin:&[u8],b:&mut Numeric,c:&AtomicBool)->Result<Option<(Vec<Vec<Binding>>,&'static str)>>{
    let mut groups=Vec::new();
    let modern=j.pointer("/extensions/VRMC_vrm/expressions/preset");
    let old=j.pointer("/extensions/VRM/blendShapeMaster/blendShapeGroups");
    if modern.is_some()&&old.is_some(){return Ok(None);}
    let authority=if modern.is_some(){"source-declared-vrm-avatar"}else if old.is_some(){"source-declared-vrm-avatar"}else{"source-declared-viseme-target-roster"};
    if modern.is_none()&&old.is_none(){
        // Common explicitly exported viseme roster (Oculus convention).
        // Accept exact declared target names on one actual active mesh-node,
        // not arbitrary mouth keywords, mesh names, positions or colors.
        let names=["viseme_aa","viseme_i","viseme_u","viseme_e","viseme_o"];
        let mut candidate=None;
        for node in doc.nodes().filter(|n|rig.order.contains(&n.index())){
            b.charge(32,c)?;
            let Some(mesh)=node.mesh()else{continue};
            let Some(target_names)=j["meshes"][mesh.index()].pointer("/extras/targetNames").and_then(Value::as_array)else{continue};
            let picked=names.iter().map(|name|{
                let mut hits=target_names.iter().enumerate().filter(|(_,v)|v.as_str().is_some_and(|s|s.eq_ignore_ascii_case(name)));
                let first=hits.next().map(|(i,_)|i);if hits.next().is_some(){None}else{first}
            }).collect::<Option<Vec<_>>>();
            let Some(picked)=picked else{continue};
            if candidate.is_some(){return Ok(None)}
            candidate=Some(picked.into_iter().map(|target|vec![Binding{node:node.index(),target,factor:1.}]).collect::<Vec<_>>());
        }
        let Some(candidate)=candidate else{return Ok(None)};groups=candidate;
    }else{for (n,name) in KEYS.iter().enumerate(){
        let source=if let Some(preset)=modern{
            let expression=preset.get(*name);
            // Do not approximate binary expression thresholds with continuous
            // weights. More complex expression arbitration stays unsupported.
            if expression.is_some_and(|v|v["isBinary"]==true){return Ok(None);}
            expression.and_then(|v|v.get("morphTargetBinds"))
        }
        else if let Some(old)=old.and_then(Value::as_array){
            let legacy=["a","i","u","e","o"][n];
            let matches=old.iter().filter(|v|v["presetName"].as_str().is_some_and(|s|s.eq_ignore_ascii_case(legacy))).collect::<Vec<_>>();
            if matches.len()>1||matches.first().is_some_and(|v|v["isBinary"]==true){return Ok(None);}matches.first().and_then(|v|v.get("binds"))
        }else{return Ok(None)};
        let Some(source)=source.and_then(Value::as_array).filter(|r|!r.is_empty())else{return Ok(None)};
        b.reserve((source.len()as u64).checked_mul(96).ok_or("E_LIMIT: avatar expression bindings")?)?;
        let mut group=Vec::new();let mut unique=BTreeSet::new();
        for row in source{
            b.charge(96,c)?;
            let node=if modern.is_some(){index(&row["node"])?}else{
                let mesh=index(&row["mesh"])?;
                let mut nodes=doc.nodes().filter(|n|rig.order.contains(&n.index())&&n.mesh().is_some_and(|m|m.index()==mesh));
                let Some(first)=nodes.next()else{return Ok(None);};if nodes.next().is_some(){return Ok(None);}first.index()
            };
            let target=index(&row["index"])?;
            let factor=finite(&row["weight"])?/if modern.is_some(){1.}else{100.};
            if !rig.order.contains(&node)||!(0. ..=1.).contains(&factor)||factor==0.||!unique.insert((node,target)){return Ok(None)}
            group.push(Binding{node,target,factor});
        }
        groups.push(group);
    }}
    let mut distinct=BTreeSet::new();
    for group in &groups{
        let mut signature=Vec::new();
        for v in group{
            let Some(actual)=positional_field(doc,v.node,v.target,bin,b,c)?else{return Ok(None)};
            signature.push((v.node,actual,v.factor.to_bits()));
        }
        signature.sort_unstable();if !distinct.insert(signature){return Ok(None)}
    }
    Ok(Some((groups,authority)))
}

/// STEP glTF channels encode a whole morph roster on one clock. Preserve
/// independently authored non-mouth weights by joining the exact key times;
/// refuse a competing mouth weight or an incompatible interpolation law.
fn combine_step(other:Track,speech:&Track,mouth:&BTreeSet<usize>,b:&mut Numeric,c:&AtomicBool)->Result<Option<Track>>{
    if other.width!=speech.width||other.times.is_empty()||speech.times.is_empty()||other.times.windows(2).any(|w|w[0]>=w[1])||
        other.values.len()!=other.width.checked_mul(other.times.len()).ok_or("E_LIMIT: actual facial track")?||
        other.values.iter().any(|v|!v.is_finite())||other.times.iter().any(|v|!v.is_finite())||
        other.values.chunks_exact(other.width).any(|v|mouth.iter().any(|i|v[*i]!=0.)){return Ok(None)}
    if other.times.last()>speech.times.last(){return Ok(None)}
    let count=other.times.len().checked_add(speech.times.len()).ok_or("E_LIMIT: facial speech key roster")?;
    b.reserve((count as u64).checked_mul((speech.width as u64+1)*4).ok_or("E_LIMIT: facial speech key bytes")?)?;
    let mut times=other.times.clone();times.extend_from_slice(&speech.times);times.sort_by(f32::total_cmp);times.dedup();
    let mut a=0usize;let mut z=0usize;
    let mut joint=Track{node:speech.node,path:"weights",times:Vec::new(),values:Vec::new(),width:speech.width};
    for time in times{
        b.charge((speech.width as u64+1)*8,c)?;
        while a+1<other.times.len()&&other.times[a+1]<=time{a+=1}
        while z+1<speech.times.len()&&speech.times[z+1]<=time{z+=1}
        joint.times.push(time);
        joint.values.extend((0..speech.width).map(|i|if mouth.contains(&i){speech.values[z*speech.width+i]}else{other.values[a*speech.width+i]}));
    }
    Ok(Some(joint))
}
/// The host supplies a compact contiguous clock derived from the exact E06
/// sample timeline. This operation only changes one not-yet-published body
/// derivative's existing final clip. All prior authored clips are preserved.
pub(super) fn articulate(raw:&[u8],plan:&Value,frames:usize,fps:usize,closed:bool,b:&mut Numeric,c:&AtomicBool)->Result<Option<(Vec<u8>,Value)>>{
    if plan["schema"]!=SCHEMA||plan["frames"]!=frames as u64||plan["fps"]!=fps as u64||frames<2||fps==0||closed||
        plan["speaker"].as_str().is_none_or(str::is_empty)||
        plan["actualPronunciationSourceSha256"].as_str().is_none_or(|v|v.len()!=64||!v.bytes().all(|b|b.is_ascii_hexdigit()))||
        plan["observedPhoneIntervals"].as_u64().is_none_or(|n|n==0||plan["unmappedPhoneIntervals"].as_u64().is_none_or(|v|v>=n)){return Err("E_BINDING: exact finite avatar speech clock".into());}
    let glb=gltf::binary::Glb::from_slice(raw)?;let bin=glb.bin.as_deref().ok_or("E_TYPE: actual embedded avatar GLB")?;
    let(doc,j,_)=crate::scene_asset::reopen_editable_glb_document(raw,&glb.json,bin,None,b,c)?;
    let rig=Rig::read(&doc,&j,bin,b,c)?;
    let Some((groups,authority))=bindings(&doc,&j,&rig,bin,b,c)?else{return Ok(None);};
    let Some(last)=doc.animations().last()else{return Ok(None);};
    let all=groups.iter().flatten().map(|v|v.node).collect::<BTreeSet<_>>();
    let existing=last.channels().enumerate().filter(|(_,ch)|ch.target().property()==gltf::animation::Property::MorphTargetWeights&&all.contains(&ch.target().node().index())).collect::<Vec<_>>();
    let mut mouth_nodes=Vec::new();
    for node in all{
        let n=doc.nodes().nth(node).ok_or("E_SCOPE: actual avatar node")?;
        let mesh=n.mesh().ok_or("E_SCOPE: actual avatar mesh")?;let width=mesh.primitives().next().ok_or("E_SCOPE: actual avatar primitives")?.morph_targets().len();
        if width==0||mesh.primitives().any(|p|p.morph_targets().len()!=width){return Ok(None)}
        let defaults=n.weights().or_else(||mesh.weights()).map(|a|a.to_vec()).unwrap_or_else(||vec![0.;width]);
        if defaults.len()!=width||defaults.iter().any(|v|!v.is_finite()){return Ok(None)}
        let targets=groups.iter().flatten().filter(|x|x.node==node).map(|x|x.target).collect::<BTreeSet<_>>();
        // A nonzero resting mouth already has an authored pose. The
        // expression contract does not establish how to override it.
        if targets.iter().any(|&i|defaults[i]!=0.){return Ok(None)}
        mouth_nodes.push((node,defaults));
    }
    let runs=rows(&plan["runs"])?;let mut at=0usize;let mut observed=false;
    let mut tracks=mouth_nodes.iter().map(|(node,defaults)|Track{node:*node,path:"weights",times:vec![],values:vec![],width:defaults.len()}).collect::<Vec<_>>();
    let per_run=mouth_nodes.iter().try_fold(0u64,|sum,(_,d)|sum.checked_add((d.len()as u64+1)*4)) .ok_or("E_LIMIT: actual avatar mouth fields")?;
    b.reserve(per_run.checked_mul(runs.len()as u64+1).and_then(|v|v.checked_mul(2)).ok_or("E_LIMIT: retained avatar speech curve")?)?;
    for row in runs{
        let first=index(&row["first"])?;let end=index(&row["end"])?;
        let weights:[f64;5]=serde_json::from_value(row["weights"].clone())?;
        if first!=at||end<=first||end>frames||weights.iter().any(|v|!v.is_finite()||!(0. ..=1.).contains(v))||weights.iter().sum::<f64>()>1.+1e-6{return Err("E_CLOCK: exact contiguous avatar speech samples".into());}
        let mut values=mouth_nodes.iter().map(|(_,d)|d.clone()).collect::<Vec<_>>();
        for (&weight,group) in weights.iter().zip(&groups){for bind in group{
            b.charge(16,c)?;let slot=mouth_nodes.iter().position(|(n,_)|*n==bind.node).ok_or("E_BINDING: actual avatar mouth roster")?;
            let d=&mut values[slot][bind.target];*d+=(weight*bind.factor)as f32;
            if !d.is_finite()||*d>1.+1e-6{return Err("E_NUMERIC: incompatible actual avatar expression weights".into());}
            observed|=*d>0.;
        }}
        for (track,v) in tracks.iter_mut().zip(values){
            b.charge(v.len()as u64*8,c)?;track.push(first,fps,&v,end==frames&&end-1==first)?;
            if end==frames&&end-1>first{track.push(end-1,fps,&v,true)?;}
        }
        at=end;
    }
    if at!=frames{return Err("E_CLOCK: missing avatar speech interval".into());}
    if !observed{return Ok(None);}
    let mut replacements=BTreeMap::new();let mut continuous_tracks=BTreeMap::new();
    for (channel_index,channel) in existing{
        let interpolation=channel.sampler().interpolation();
        let node=channel.target().node().index();
        let slot=tracks.iter().position(|t|t.node==node).ok_or("E_BINDING: actual facial receiver")?;
        if replacements.insert(node,channel_index).is_some(){return Ok(None)}
        let reader=channel.reader(|v|if v.index()==0{Some(bin)}else{None});
        let times=reader.read_inputs().ok_or("E_INTEGRITY: original facial clock")?;
        let Some(gltf::animation::util::ReadOutputs::MorphTargetWeights(weights))=reader.read_outputs()else{return Ok(None)};
        let values=weights.into_f32();
        let reserve=(channel.sampler().input().count()as u64).checked_add(channel.sampler().output().count()as u64).and_then(|n|n.checked_mul(4)).ok_or("E_LIMIT: original facial curve bytes")?;
        b.reserve(reserve)?;
        let prior=Track{node,path:"weights",times:times.collect(),values:values.collect(),width:tracks[slot].width};
        let mouth=groups.iter().flatten().filter(|x|x.node==node).map(|x|x.target).collect::<BTreeSet<_>>();
        // Actual native body motion writes its terminal hold at frames/fps,
        // one presentation interval after the last visible sample. Preserve
        // that authored extent by retaining the final known mouth sample
        // through the terminal hold; never extrapolate a longer body clock.
        if let Some(&terminal)=prior.times.last(){
            if terminal> *tracks[slot].times.last().ok_or("E_CLOCK: actual mouth clock")?{
                if terminal>portable_frame_clock(frames,fps)?{return Ok(None)}
                let track=&mut tracks[slot];let width=track.width;
                b.reserve((width as u64+1)*4)?;b.charge(width as u64*4,c)?;
                let held=track.values[track.values.len()-width..].to_vec();
                track.times.push(terminal);track.values.extend_from_slice(&held);
            }
        }
        match interpolation{
            gltf::animation::Interpolation::Step=>{
                let Some(combined)=combine_step(prior,&tracks[slot],&mouth,b,c)?else{return Ok(None)};
                tracks[slot]=combined;
            }
            gltf::animation::Interpolation::Linear|gltf::animation::Interpolation::CubicSpline=>{
                let curve=if interpolation==gltf::animation::Interpolation::Linear{continuous::Curve::Linear}else{continuous::Curve::Cubic};
                let Some(composed)=continuous::compose(prior,&tracks[slot],curve,&mouth,fps,b,c)?else{return Ok(None)};
                let clone_bytes=(composed.track.times.len()as u64).checked_add(composed.track.values.len()as u64).and_then(|v|v.checked_mul(4)).ok_or("E_LIMIT: retained continuous facial curve")?;
                b.reserve(clone_bytes)?;
                tracks[slot]=composed.track.clone();
                continuous_tracks.insert(node,composed);
            }
        }
    }
    // Reuse the already validated native writer for real binary32 weight
    // accessors, then join its samplers to the previous final body clip.
    let expected=tracks.clone();let cubic=continuous_tracks.keys().map(|&node|(node,"weights")).collect::<BTreeSet<_>>();
    let temporary=append_tracks_named_modes(raw,&doc,&j,bin,&rig,tracks,&BTreeSet::new(),&cubic,b,c,|_,_,_,_|Ok(()),"Asterion E04 observed motion")?;
    let stage=gltf::binary::Glb::from_slice(&temporary)?;let stage_bin=stage.bin.as_deref().ok_or("E_INTEGRITY: actual voice morph bytes")?;
    let mut meta:Value=serde_json::from_slice(&stage.json)?;
    let animations=meta["animations"].as_array_mut().ok_or("E_SHAPE: actual avatar clips")?;
    let speech=animations.pop().ok_or("E_INTEGRITY: actual speech derivative")?;
    let main=animations.last_mut().ok_or("E_INTEGRITY: actual body derivative")?;
    let offset=rows(&main["samplers"])?.len();let old_channels=rows(&main["channels"])?.len();
    main["samplers"].as_array_mut().unwrap().extend(rows(&speech["samplers"])?.iter().cloned());
    let mut expected_channels=rows(&main["channels"])?.clone();
    let mut mouth_channel_indices=Vec::new();
    for channel in rows(&speech["channels"])?{
        let mut ch=channel.clone();
        let node=index(&ch["target"]["node"])?;
        ch["sampler"]=json!(index(&ch["sampler"])?.checked_add(offset).ok_or("E_LIMIT: combined avatar sampler")?);
        if let Some(&prior)=replacements.get(&node){
            // Preserve all source channel metadata except its sampler, which
            // now addresses the exact combined active non-mouth/mouth curve.
            expected_channels[prior]["sampler"]=ch["sampler"].clone();
            mouth_channel_indices.push(prior);
        }else{mouth_channel_indices.push(expected_channels.len());expected_channels.push(ch);}
    }
    main["channels"]=json!(expected_channels);
    let output=crate::owned_codec::pack_glb(&meta,stage_bin,b,c)?;
    let actual=gltf::binary::Glb::from_slice(&output)?;let actual_bin=actual.bin.as_deref().ok_or("E_INTEGRITY: reopened avatar speech bytes")?;
    let (actual_doc,actual_j,_)=crate::scene_asset::reopen_editable_glb_document(&output,&actual.json,actual_bin,None,b,c)?;
    if !actual_bin.starts_with(bin)||actual_doc.animations().len()!=doc.animations().len(){return Err("E_INTEGRITY: preserved body derivative and clip roster".into());}
    let a=rows(&actual_j["animations"])?;let z=rows(&j["animations"])?;
    if a[..a.len()-1]!=z[..z.len()-1]||rows(&a.last().unwrap()["channels"])?!=&expected_channels||
       rows(&a.last().unwrap()["samplers"])?.get(..offset)!=Some(rows(&z.last().unwrap()["samplers"])?.as_slice()){
        return Err("E_INTEGRITY: existing authored animation changed".into());
    }
    for (&idx,t) in mouth_channel_indices.iter().zip(&expected){
        let channel=actual_doc.animations().last().unwrap().channels().nth(idx).ok_or("E_INTEGRITY: reopened combined facial channel")?;
        b.charge((t.values.len()as u64+t.times.len()as u64)*4,c)?;
        if channel.target().node().index()!=t.node||channel.target().property()!=gltf::animation::Property::MorphTargetWeights{return Err("E_BINDING: reopened actual mouth target".into());}
        let reader=channel.reader(|v|if v.index()==0{Some(actual_bin)}else{None});
        let times=reader.read_inputs().ok_or("E_INTEGRITY: reopened articulation clock")?.collect::<Vec<_>>();
        let Some(gltf::animation::util::ReadOutputs::MorphTargetWeights(values))=reader.read_outputs()else{return Err("E_INTEGRITY: reopened actual weight accessors".into());};
        let values=values.into_f32().collect::<Vec<_>>();
        let interpolation=if continuous_tracks.contains_key(&t.node){gltf::animation::Interpolation::CubicSpline}else{gltf::animation::Interpolation::Step};
        if times!=t.times||values!=t.values||channel.sampler().interpolation()!=interpolation{return Err("E_INTEGRITY: reopened actual articulation differs".into());}
        if let Some(composed)=continuous_tracks.get(&t.node){
            let retained=Track{node:t.node,path:"weights",times,values,width:t.width};
            if !composed.verify(&retained,b,c)?{return Err("E_INTEGRITY: reopened independent continuous facial law changed".into())}
        }
    }
    if actual_doc.animations().last().unwrap().channels().count()!=old_channels+expected.len()-replacements.len(){return Err("E_INTEGRITY: complete mouth channel roster".into());}
    Ok(Some((output,json!({"schema":SCHEMA,"frames":frames,"fps":fps,"expressionAuthority":authority,
        "speaker":plan["speaker"],"sourceClockDigest":crate::operative::digest(SCHEMA,plan)?,"mouthNodes":mouth_nodes.iter().map(|(node,_)|*node).collect::<Vec<_>>(),
        "originalBodyChannels":old_channels,"actualMorphTracks":expected.len(),"combinedIndependentFacialTracks":replacements.len(),"combinedContinuousFacialTracks":continuous_tracks.len(),"serializedWeightReadback":true,
        "independentMouthLocalizationQualified":false,"independentPerformanceQualityQualified":false}))))
}
