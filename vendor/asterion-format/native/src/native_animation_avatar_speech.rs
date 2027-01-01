//! The VRM 1.0/0.x avatar contract declares actual mouth expressions, even
//! when all node and target names are unfamiliar. Bind those expressions
//! to the receiver's decoded nonzero positional morph fields; never infer
//! a speaking actor from a mesh label or invent an unobserved mouth.
use super::*;

pub(super) const SCHEMA: &str = "asterion.e04-avatar-speech/1";
const KEYS: [&str; 5] = ["aa", "ih", "ou", "ee", "oh"];

#[derive(Clone,Copy)] struct Binding { node: usize, target: usize, factor: f64 }
fn bindings(doc:&gltf::Document,j:&Value,rig:&Rig,bin:&[u8],b:&mut Numeric,c:&AtomicBool)->Result<Option<Vec<Vec<Binding>>>>{
    let mut groups=Vec::new();
    let modern=j.pointer("/extensions/VRMC_vrm/expressions/preset");
    let old=j.pointer("/extensions/VRM/blendShapeMaster/blendShapeGroups");
    if modern.is_some()&&old.is_some(){return Ok(None);}
    for (n,name) in KEYS.iter().enumerate(){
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
            let Some(mesh)=doc.nodes().nth(node).and_then(|n|n.mesh())else{return Ok(None);};
            let mut observed=false;
            for primitive in mesh.primitives(){
                if target>=primitive.morph_targets().len(){return Ok(None);}
                let reader=primitive.reader(|v|if v.index()==0{Some(bin)}else{None});
                let Some((Some(positions),_,_))=reader.read_morph_targets().nth(target)else{continue};
                for delta in positions{b.charge(12,c)?;if delta.iter().any(|v|!v.is_finite()){return Ok(None)}
                    observed|=delta.iter().any(|v|*v!=0.);}
            }
            if !observed{return Ok(None)}
            group.push(Binding{node,target,factor});
        }
        groups.push(group);
    }
    Ok(Some(groups))
}

/// The host supplies a compact contiguous clock derived from the exact E06
/// sample timeline. This operation only changes one not-yet-published body
/// derivative's existing final clip. All prior authored clips are preserved.
pub(super) fn articulate(raw:&[u8],plan:&Value,frames:usize,fps:usize,closed:bool,b:&mut Numeric,c:&AtomicBool)->Result<Option<(Vec<u8>,Value)>>{
    if plan["schema"]!=SCHEMA||plan["frames"]!=frames as u64||plan["fps"]!=fps as u64||frames<2||fps==0||closed||
        plan["speaker"].as_str().is_none_or(str::is_empty){return Err("E_BINDING: exact finite avatar speech clock".into());}
    let glb=gltf::binary::Glb::from_slice(raw)?;let bin=glb.bin.as_deref().ok_or("E_TYPE: actual embedded avatar GLB")?;
    let(doc,j,_)=crate::scene_asset::reopen_editable_glb_document(raw,&glb.json,bin,None,b,c)?;
    let rig=Rig::read(&doc,&j,bin,b,c)?;
    let Some(groups)=bindings(&doc,&j,&rig,bin,b,c)?else{return Ok(None);};
    let Some(last)=doc.animations().last()else{return Ok(None);};
    let already=last.channels().filter(|ch|ch.target().property()==gltf::animation::Property::MorphTargetWeights).map(|ch|ch.target().node().index()).collect::<BTreeSet<_>>();
    let all=groups.iter().flatten().map(|v|v.node).collect::<BTreeSet<_>>();
    // Do not suppress a body or facial curve already supplied by a source.
    // Its per-target expression arbitration requires separate evidence.
    if !already.is_disjoint(&all){return Ok(None);}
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
    b.reserve(per_run.checked_mul(runs.len()as u64+1).ok_or("E_LIMIT: retained avatar speech curve")?)?;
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
    // Reuse the already validated native writer for real binary32 weight
    // accessors, then join its samplers to the previous final body clip.
    let expected=tracks.clone();let temporary=append_tracks(raw,&doc,&j,bin,&rig,tracks,b,c)?;
    let stage=gltf::binary::Glb::from_slice(&temporary)?;let stage_bin=stage.bin.as_deref().ok_or("E_INTEGRITY: actual voice morph bytes")?;
    let mut meta:Value=serde_json::from_slice(&stage.json)?;
    let animations=meta["animations"].as_array_mut().ok_or("E_SHAPE: actual avatar clips")?;
    let speech=animations.pop().ok_or("E_INTEGRITY: actual speech derivative")?;
    let main=animations.last_mut().ok_or("E_INTEGRITY: actual body derivative")?;
    let offset=rows(&main["samplers"])?.len();let old_channels=rows(&main["channels"])?.len();
    main["samplers"].as_array_mut().unwrap().extend(rows(&speech["samplers"])?.iter().cloned());
    for channel in rows(&speech["channels"])?{let mut ch=channel.clone();ch["sampler"]=json!(index(&ch["sampler"])?.checked_add(offset).ok_or("E_LIMIT: combined avatar sampler")?);main["channels"].as_array_mut().unwrap().push(ch);}
    let output=crate::owned_codec::pack_glb(&meta,stage_bin,b,c)?;
    let actual=gltf::binary::Glb::from_slice(&output)?;let actual_bin=actual.bin.as_deref().ok_or("E_INTEGRITY: reopened avatar speech bytes")?;
    let (actual_doc,actual_j,_)=crate::scene_asset::reopen_editable_glb_document(&output,&actual.json,actual_bin,None,b,c)?;
    if !actual_bin.starts_with(bin)||actual_doc.animations().len()!=doc.animations().len(){return Err("E_INTEGRITY: preserved body derivative and clip roster".into());}
    let a=rows(&actual_j["animations"])?;let z=rows(&j["animations"])?;
    if a[..a.len()-1]!=z[..z.len()-1]||rows(&a.last().unwrap()["channels"])?.get(..old_channels)!=Some(rows(&z.last().unwrap()["channels"])?.as_slice())||
       rows(&a.last().unwrap()["samplers"])?.get(..offset)!=Some(rows(&z.last().unwrap()["samplers"])?.as_slice()){
        return Err("E_INTEGRITY: existing authored animation changed".into());
    }
    for (channel,t) in actual_doc.animations().last().unwrap().channels().skip(old_channels).zip(&expected){
        b.charge((t.values.len()as u64+t.times.len()as u64)*4,c)?;
        if channel.target().node().index()!=t.node||channel.target().property()!=gltf::animation::Property::MorphTargetWeights{return Err("E_BINDING: reopened actual mouth target".into());}
        let reader=channel.reader(|v|if v.index()==0{Some(actual_bin)}else{None});
        let times=reader.read_inputs().ok_or("E_INTEGRITY: reopened articulation clock")?.collect::<Vec<_>>();
        let Some(gltf::animation::util::ReadOutputs::MorphTargetWeights(values))=reader.read_outputs()else{return Err("E_INTEGRITY: reopened actual weight accessors".into());};
        if times!=t.times||!values.into_f32().eq(t.values.iter().copied()){return Err("E_INTEGRITY: reopened actual articulation differs".into());}
    }
    if actual_doc.animations().last().unwrap().channels().count()!=old_channels+expected.len(){return Err("E_INTEGRITY: complete mouth channel roster".into());}
    Ok(Some((output,json!({"schema":SCHEMA,"frames":frames,"fps":fps,"expressionAuthority":"source-declared-vrm-avatar",
        "speaker":plan["speaker"],"sourceClockDigest":crate::operative::digest(SCHEMA,plan)?,"mouthNodes":mouth_nodes.iter().map(|(node,_)|*node).collect::<Vec<_>>(),
        "originalBodyChannels":old_channels,"actualMorphTracks":expected.len(),"serializedWeightReadback":true,
        "independentMouthLocalizationQualified":false,"independentPerformanceQualityQualified":false}))))
}
