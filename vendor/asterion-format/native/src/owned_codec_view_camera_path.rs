//! Standard glTF dolly animation and independent conventional reopening.
//! Animate a translation-only parent, preserving the child camera's exact
//! admitted static orientation and optical model without proprietary extras.
use super::{document,index,relative,row,section,View,NAME,DOLLY_ROOT,Budget,Result,Value};
use crate::scene_camera_dolly::{camera_basis,normalized,Dolly,Interpolation,Key,MAX_KEYS};
use serde_json::json;
use std::sync::atomic::{AtomicBool,Ordering};

const EXT:&str="KHR_animation_pointer";
fn array(value:&mut Value)->Result<&mut Vec<Value>>{
    value.as_array_mut().ok_or_else(||"E_EXPORT: conventional camera channel catalog".into())
}
fn binary(raw:&[u8])->Result<&[u8]>{
    let tail=section(raw)?.1;
    if tail.get(4..8)!=Some(b"BIN\0".as_slice()){return Err("E_EXPORT: actual production camera GLB buffer header".into());}
    let length=usize::try_from(u32::from_le_bytes(tail.get(..4).ok_or("E_EXPORT: actual camera buffer extent")?.try_into()?))?;
    if length.checked_add(8)!=Some(tail.len()){return Err("E_EXPORT: exact production camera GLB binary extent".into());}
    Ok(&tail[8..])
}
fn f32_at(src:&[u8],at:usize)->Result<f32>{
    let start=at.checked_mul(4).ok_or("E_LIMIT: actual camera sample offset")?;
    let end=start.checked_add(4).ok_or("E_LIMIT: actual camera sample extent")?;
    let result=f32::from_le_bytes(src.get(start..end).ok_or("E_EXPORT: truncated camera sample")?.try_into()?);
    if !result.is_finite(){return Err("E_EXPORT: finite actual camera sample".into());}Ok(result)
}
fn ratio(time:f32)->Result<[u64;2]>{
    if time==0.{return Ok([0,1]);}
    if time<0.||time>1e12{return Err("E_CLOCK: bounded standard camera clock".into());}
    let bits=time.to_bits();
    let power=((bits>>23)&255)as i32-150;
    let significand=u64::from((1<<23)|(bits&0x7f_ffff));
    if bits>>23==0{return Err("E_CLOCK: camera sample has no retained u64 rational representation".into());}
    let shift=significand.trailing_zeros();
    let n=significand>>shift;let exponent=power+shift as i32;
    if exponent>=0{Ok([n.checked_mul(1u64.checked_shl(exponent as u32).ok_or("E_CLOCK: portable camera numerator")?)
        .ok_or("E_CLOCK: portable camera numerator extent")?,1])}
    else{Ok([n,1u64.checked_shl((-exponent)as u32).ok_or("E_CLOCK: portable camera denominator extent")?])}
}
fn accessor<'a>(doc:&Value,bin:&'a[u8],i:usize,kind:&str,width:usize)->Result<(usize,usize,&'a[u8])>{
    let acc=row(&doc["accessors"])?.get(i).ok_or("E_EXPORT: actual camera channel accessor")?;
    let count=index(&acc["count"])?;
    if acc["type"]!=kind||acc["componentType"]!=5126||!(2..=MAX_KEYS).contains(&count)||acc.get("sparse").is_some()
        ||acc.get("byteOffset").is_some()||acc.get("normalized").is_some(){
        return Err("E_EXPORT: actual packed FLOAT production camera accessor".into());
    }
    let view=row(&doc["bufferViews"])?.get(index(&acc["bufferView"])?).ok_or("E_EXPORT: actual camera buffer view")?;
    let start=index(&view["byteOffset"])?;
    let length=count.checked_mul(width).and_then(|v|v.checked_mul(4)).ok_or("E_LIMIT: packed camera channel bytes")?;
    if view["buffer"]!=0||view.get("byteStride").is_some()||index(&view["byteLength"])?!=length||start%4!=0{
        return Err("E_EXPORT: exact conventional camera buffer incidence".into());
    }
    Ok((count,start,bin.get(start..start.checked_add(length).ok_or("E_LIMIT: packed camera view range")?)
        .ok_or("E_EXPORT: complete actual conventional camera path bytes")?))
}
struct Observed{view:View,dolly:Dolly,root:usize,child:usize,projection:usize,channel:usize,sampler:usize,input:usize,output:usize,keys_at:usize,positions_at:usize,rotation:Option<[usize;4]>,lens:Option<[usize;4]>,raw_lens:Vec<f32>}
fn reopen(doc:&Value,raw:&[u8],scene:usize,c:&AtomicBool)->Result<Option<Observed>>{
    let Some(nodes)=doc["nodes"].as_array()else{return Ok(None);};
    let mut root=None;
    for (i,node) in nodes.iter().enumerate(){
        if c.load(Ordering::Relaxed){return Err("E_CANCELLED: production camera dolly root incidence".into());}
        if node["name"]==DOLLY_ROOT&&root.replace(i).is_some(){return Err("E_EXPORT: competing native production dolly roots".into());}
    }
    let Some(root)=root else{return Ok(None);};
    let selected=row(&doc["scenes"])?.get(scene).ok_or("E_EXPORT: actual conventional dolly active scene")?;
    if row(&selected["nodes"])?.iter().filter(|v|v.as_u64()==Some(root as u64)).count()!=1{return Ok(None);}
    let roots=row(&selected["nodes"])?;
    let parent=&nodes[root];
    let child_id=row(&parent["children"])?;
    let rotates=parent.get("rotation").is_some();
    if child_id.len()!=1||parent.as_object().is_none_or(|v|v.len()!=if rotates{4}else{3}){
        return Err("E_EXPORT: camera track is an independent authored TRS parent".into());
    }
    let child=index(&child_id[0])?;
    if child==root||roots.iter().any(|id|id.as_u64()==Some(child as u64)){
        return Err("E_EXPORT: camera dolly child is duplicated or recursively parented".into());
    }
    let child_node=nodes.get(child).ok_or("E_EXPORT: actual dolly child camera")?;
    if child_node["name"]!=NAME||child_node.as_object().is_none_or(|v|v.len()!=3){
        return Err("E_EXPORT: actual independent fixed optical child of camera dolly".into());
    }
    for (i,node) in nodes.iter().enumerate(){
        if c.load(Ordering::Relaxed){return Err("E_CANCELLED: exact animated camera parent walk".into());}
        if node["children"].as_array().is_some_and(|v|v.iter().any(|id|id.as_u64()==Some(root as u64)||i!=root&&id.as_u64()==Some(child as u64))){
            return Err("E_EXPORT: competing camera node transform authority".into());
        }
    }
    let projection=index(&child_node["camera"])?;
    let camera=row(&doc["cameras"])?.get(projection).ok_or("E_EXPORT: actual dolly child frustum")?;
    let mut view=View::from_glb(child_node,camera)?;
    if view.eye!=[0.;3]{return Err("E_EXPORT: dolly optical child must have no independent translation".into());}
    let mut channel=None;let mut rotation=None;let mut lens=None;
    let lens_target=format!("/cameras/{projection}/perspective/yfov");
    let animations=row(&doc["animations"])?;
    for (a,animation) in animations.iter().enumerate(){
        for (i,channel_row) in row(&animation["channels"])?.iter().enumerate(){
            if c.load(Ordering::Relaxed){return Err("E_CANCELLED: production camera channel incidence".into());}
            let target=&channel_row["target"];
            if target["node"].as_u64()==Some(child as u64){return Err("E_EXPORT: unexpected changing optical child basis".into());}
            if let Some(path)=target["extensions"][EXT]["pointer"].as_str(){
                let prefix=format!("/cameras/{projection}/");
                if path.starts_with(&prefix){
                    if path!=lens_target||a!=0||view.ortho||target["path"]!="pointer"||target.get("node").is_some()||lens.replace(i).is_some(){
                        return Err("E_EXPORT: actual production camera accepts only one bound finite perspective lens channel".into());
                    }
                }
            }
            if target["node"].as_u64()==Some(root as u64){
                let field=match target["path"].as_str(){
                    Some("translation")=>&mut channel,
                    Some("rotation") if rotates=>&mut rotation,
                    _=>return Err("E_EXPORT: unauthorized conventional production camera path".into()),
                };
                if a!=0||field.replace(i).is_some(){
                    return Err("E_EXPORT: single primary standard channel per camera transform property".into());
                }
            }
        }
    }
    let channel=channel.ok_or("E_EXPORT: signed dolly lost its actual animation channel")?;
    let target=&row(&animations[0]["channels"])?[channel];
    let sampler=index(&target["sampler"])?;
    let sampler_row=row(&animations[0]["samplers"])?.get(sampler).ok_or("E_EXPORT: actual scene camera animation sampler")?;
    let input=index(&sampler_row["input"])?;let output=index(&sampler_row["output"])?;
    let interpolation=match sampler_row["interpolation"].as_str(){
        Some("LINEAR")=>Interpolation::Linear,Some("STEP")=>Interpolation::Step,
        _=>return Err("E_EXPORT: conventional camera change law".into()),
    };
    let buffer=binary(raw)?;
    let (n,keys_at,keys)=accessor(doc,buffer,input,"SCALAR",1)?;
    let (m,positions_at,positions)=accessor(doc,buffer,output,"VEC3",3)?;
    if n!=m{return Err("E_EXPORT: paired actual camera key and translation cardinality".into());}
    let raw_rotation=if rotates{
        let at=rotation.ok_or("E_EXPORT: conventional camera lost actual orientation channel")?;
        let key=&row(&animations[0]["channels"])?[at];
        let registered=index(&key["sampler"])?;
        let channel=row(&animations[0]["samplers"])?.get(registered).ok_or("E_EXPORT: actual camera orientation sampler")?;
        if index(&channel["input"])?!=input||channel["interpolation"]!=sampler_row["interpolation"]{
            return Err("E_CLOCK: camera orientation and eye moved to different real clocks or interpolation".into());
        }
        let output=index(&channel["output"])?;
        let (actual,offset,values)=accessor(doc,buffer,output,"VEC4",4)?;
        if actual!=n{return Err("E_EXPORT: exact orientation key coverage".into());}
        Some(([at,registered,output,offset],values))
    }else{None};
    let raw_lens=if let Some(at)=lens{
        let record=&row(&animations[0]["channels"])?[at];
        let registered=index(&record["sampler"])?;
        let channel=row(&animations[0]["samplers"])?.get(registered).ok_or("E_EXPORT: actual camera lens sampler")?;
        if index(&channel["input"])?!=input||channel["interpolation"]!=sampler_row["interpolation"]{
            return Err("E_CLOCK: lens stream does not share the actual camera transform interpolation and clock".into());
        }
        let output=index(&channel["output"])?;
        let (actual,offset,values)=accessor(doc,buffer,output,"SCALAR",1)?;
        if actual!=n{return Err("E_EXPORT: exact optical key coverage".into());}
        Some(([at,registered,output,offset],values))
    }else{None};
    let mut lens_keys=Vec::new();
    if lens.is_some(){lens_keys.try_reserve_exact(n)?;}
    let mut decoded=Vec::new();decoded.try_reserve_exact(n)?;
    for i in 0..n{
        if c.load(Ordering::Relaxed){return Err("E_CANCELLED: actual camera channel sampling".into());}
        let time=f32_at(keys,i)?;
        if i==0&&time!=0.||decoded.last().is_some_and(|v:&Key|v.time>=f64::from(time)){
            return Err("E_CLOCK: actual decoded production camera keys must start at zero and increase".into());
        }
        let eye=[f32_at(positions,3*i)?,f32_at(positions,3*i+1)?,f32_at(positions,3*i+2)?];
        let orientation=if let Some((_,raw))=raw_rotation{
            let value=[f32_at(raw,4*i)?,f32_at(raw,4*i+1)?,f32_at(raw,4*i+2)?,f32_at(raw,4*i+3)?];
            normalized(value)?;Some(value)
        }else{None};
        let fov=if let Some((_,raw))=raw_lens{
            let value=f32_at(raw,i)?;
            if !super::perspective(f64::from(value)){return Err("E_EXPORT: actual conventional camera lens leaves the finite perspective range".into());}
            if i==0&&view.extent!=f64::from(value){return Err("E_EXPORT: standard lens base frustum and first animated key differ".into());}
            let degrees=f64::from(value).to_degrees()as f32;
            if !(0.01..179.).contains(&degrees){return Err("E_EXPORT: bounded native replay of actual conventional optical key".into());}
            lens_keys.push(value);Some(degrees)
        }else{None};
        decoded.push(Key{rational:ratio(time)?,time:f64::from(time),eye,orientation,fov});
    }
    view.eye=super::tuple::<3>(&parent["translation"])?.map(super::float);
    if view.eye!=decoded[0].eye.map(f64::from){return Err("E_EXPORT: base camera translation differs from its first actual channel sample".into());}
    if rotates{
        let q=super::tuple::<4>(&parent["rotation"])?.map(|v|v as f32);
        if decoded[0].orientation!=Some(q){
            return Err("E_EXPORT: base camera orientation differs from sampled orientation at zero".into());
        }
        for i in 0..3{
            for j in 0..3{
                if view.axes[i][j]!=(if i==j{1.}else{0.}){
                    return Err("E_EXPORT: rotating camera acquires a competing optical child basis".into());
                }
            }
        }
        view.axes=camera_basis(normalized(q)?);
    }
    Ok(Some(Observed{view,dolly:Dolly{keys:decoded,interpolation},root,child,projection,channel,sampler,input,output,keys_at,positions_at,
        rotation:raw_rotation.map(|v|v.0),lens:raw_lens.map(|v|v.0),raw_lens:lens_keys}))
}
pub(super) fn read_scene(doc:&Value,raw:&[u8],scene:usize,c:&AtomicBool)->Result<Option<Value>>{
    reopen(doc,raw,scene,c)?.map(|observed|Ok(json!({"camera":observed.view.native()?,"aspectRatio":observed.view.aspect,
        "cameraDolly":observed.dolly.value(),
        "decodedOpticalExtent":observed.view.extent,
        "decodedOpticalUnit":if observed.view.ortho{"metres"}else{"radians"},
        "decodedPerspectiveFieldKeysRadians":observed.raw_lens}))).transpose()
}

fn append(doc:&mut Value,tail:&mut Vec<u8>,base:usize,samples:&[f32],kind:&str,width:usize)->Result<usize>{
    let views=array(&mut doc["bufferViews"])?;let index=views.len();
    let offset=base.checked_add(tail.len()).ok_or("E_LIMIT: camera binary offset")?;
    let length=samples.len().checked_mul(4).ok_or("E_LIMIT: camera binary size")?;
    views.push(json!({"buffer":0,"byteOffset":offset,"byteLength":length}));
    for sample in samples{tail.extend_from_slice(&sample.to_le_bytes());}
    let accessors=array(&mut doc["accessors"])?;let index_access=accessors.len();
    let mut accessor=json!({"bufferView":index,"componentType":5126,"count":samples.len()/width,"type":kind});
    if width==1{accessor["min"]=json!([samples[0]]);accessor["max"]=json!([samples[samples.len()-1]]);}
    accessors.push(accessor);Ok(index_access)
}

fn bytelength(doc:&Value)->Result<usize>{
    let buffers=row(&doc["buffers"])?;
    if buffers.len()!=1||!buffers[0]["uri"].is_null(){return Err("E_EXPORT: exactly one embedded camera export buffer".into());}
    index(&buffers[0]["byteLength"])
}
fn optical_error(track:&Dolly,actual:&[f32],b:&mut Budget,c:&AtomicBool)->Result<Option<(f64,f64)>>{
    use crate::owned_mechanics::interval::{sine_cosine,Range};
    if !track.has_lens(){return Ok(None);}
    if actual.len()!=track.keys.len(){return Err("E_EXPORT: exactly one actual camera focal sample per retained key".into());}
    let mut error=0f64;let mut low=f64::INFINITY;let mut high=f64::NEG_INFINITY;
    for (key,&new) in track.keys.iter().zip(actual){
        b.charge(96,c)?;
        let old=f64::from(key.fov.ok_or("E_BINDING: actual original perspective field")?).to_radians();
        let new=f64::from(new);
        low=low.min(old).min(new);high=high.max(old).max(new);
        let x=Range::exact(old).sub(Range::exact(new));
        if !x.defined{return Err("E_EXPORT: finite actual focal curve error".into());}
        error=error.max(x.low.abs().max(x.high.abs()));
    }
    // Linear interpolation preserves endpoint delta bounds. Include the
    // renderer's binary32 degree conversion and clamp domains. The
    // relative difference of cotangent gains is bounded by the identity
    // |cot(a)-cot(z)|/cot(a)=|sin(z-a)|/(sin(z)cos(a)).
    let guard=high*f64::from(f32::EPSILON)*3.;
    let difference=Range::exact(error).add(Range::exact(guard)).mul(Range::exact(0.5));
    let min_sin=sine_cosine(Range::exact((low-guard)*0.5),false,b,c)?;
    let min_cos=sine_cosine(Range::exact((high+guard)*0.5),true,b,c)?;
    let denom=Range::exact(min_sin.low).mul(Range::exact(min_cos.low));
    let relative=difference.div(denom);
    if !relative.defined||denom.low<=0.||relative.high>1e-4{
        return Err(crate::owned_codec::mechanical_glb::Unavailable("projected camera focal trajectory cannot be bounded in the portable angle representation").into());
    }
    Ok(Some((error,relative.high)))
}
fn verify(expected:&View,track:&Dolly,original:&Value,seed:&Option<Value>,base:&[u8],out:&[u8],scene:usize,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(u64::try_from(base.len())?,c)?;
    let received=binary(out)?;
    let rotates=track.has_orientation();let lens=track.has_lens();
    let extra=usize::from(rotates)+usize::from(lens);
    let sample_bytes=16+(if rotates{16}else{0})+(if lens{4}else{0});

    if !received.starts_with(base)||received.len()!=base.len().checked_add(track.keys.len()*sample_bytes).ok_or("E_LIMIT: decoded camera append extent")?{
        return Err("E_EXPORT: camera track changed the actual verified base scene binary".into());
    }
    let mut doc=document(out,b,c)?;
    let observed=reopen(&doc,out,scene,c)?.ok_or("E_EXPORT: actual final standard camera translation not found")?;
    super::super::primary_glb_clip::check(&doc,original,seed,1+extra)?;
    let channels=super::super::primary_glb_clip::prefix(original,seed,"channels")?.len();
    let samplers=super::super::primary_glb_clip::prefix(original,seed,"samplers")?.len();
    let accessors=row(&original["accessors"])?.len();let views=row(&original["bufferViews"])?.len();
    let nodes=row(&original["nodes"])?.len();
    let original_roots=row(&original["scenes"][scene]["nodes"])?.len();
    if observed.root!=nodes||observed.child!=nodes+1||observed.projection!=0||observed.channel!=channels||observed.sampler!=samplers
        ||observed.input!=accessors||observed.output!=accessors+1||observed.keys_at!=base.len()
        ||observed.positions_at!=base.len()+track.keys.len()*4||row(&doc["nodes"])?.len()!=nodes+2
        ||row(&doc["cameras"])?.len()!=1||row(&doc["scenes"][scene]["nodes"])?.len()!=original_roots+1
        ||row(&doc["animations"][0]["channels"])?.len()!=channels+1+extra||row(&doc["animations"][0]["samplers"])?.len()!=samplers+1+extra
        ||row(&doc["bufferViews"])?.len()!=views+2+extra||row(&doc["accessors"])?.len()!=accessors+2+extra||bytelength(&doc)?!=received.len()
        ||observed.rotation!=rotates.then_some([channels+1,samplers+1,accessors+2,base.len()+track.keys.len()*16])
        ||observed.lens!=lens.then_some([channels+1+usize::from(rotates),samplers+1+usize::from(rotates),accessors+2+usize::from(rotates),
            base.len()+track.keys.len()*(if rotates{32}else{16})])
        ||observed.dolly.interpolation!=track.interpolation||observed.dolly.keys.len()!=track.keys.len(){
        return Err("E_EXPORT: complete independently decoded source camera incidence".into());
    }
    let new_view=&observed.view;
    let axes=expected.axes.into_iter().zip(new_view.axes).map(|(a,z)|super::length(super::sub(a,z))).fold(0.,f64::max);
    let extent=relative(new_view.extent,expected.extent).max(relative(new_view.aspect,expected.aspect));
    if expected.eye!=new_view.eye||expected.near!=new_view.near||expected.far!=new_view.far||expected.ortho!=new_view.ortho||axes>2e-6||extent>2e-6{
        return Err("E_EXPORT: production camera track changed the fixed source basis or optical model".into());
    }
    for (old,new) in track.keys.iter().zip(&observed.dolly.keys){
        b.charge(96,c)?;
        let source_key=json!({"numerator":old.rational[0],"denominator":old.rational[1]});
        if !crate::owned_codec::mechanical_glb::exact_clock_key(&source_key,new.time as f32,b,c)?||old.eye!=new.eye||old.orientation!=new.orientation{
            return Err("E_EXPORT: actual conventional camera path changed its exact authored clock or eye coordinates".into());
        }
    }
    let optical=optical_error(track,&observed.raw_lens,b,c)?;
    if lens{
        for field in ["extensionsUsed","extensionsRequired"]{
            let extensions=array(&mut doc[field])?;
            if extensions.iter().filter(|v|*v==EXT).count()!=1{return Err("E_EXPORT: actual production lens extension declaration".into());}
            if !original[field].as_array().is_some_and(|v|v.iter().any(|entry|entry==EXT)){
                extensions.retain(|v|v!=EXT);
                if original.get(field).is_none(){doc.as_object_mut().ok_or("E_EXPORT: actual scene extension record")?.remove(field);}
            }
        }
    }
    array(&mut doc["nodes"])?.truncate(nodes);
    array(&mut doc["scenes"][scene]["nodes"])?.truncate(original_roots);
    super::super::primary_glb_clip::restore(&mut doc,original,seed)?;
    array(&mut doc["accessors"])?.truncate(accessors);
    array(&mut doc["bufferViews"])?.truncate(views);
    doc["buffers"][0]["byteLength"]=original["buffers"][0]["byteLength"].clone();
    doc.as_object_mut().ok_or("E_EXPORT: actual camera output document")?.remove("cameras");
    if doc!=*original{return Err("E_EXPORT: production camera track modified another original scene authority".into());}
    Ok(json!({"state":"independently-reopened-standard-camera-dolly","exactClockAndEyeSamples":true,
        "actualKeys":track.keys.len(),"formedActualAppearanceOnlyClip":seed.is_some(),"maximumDecodedBasisVectorError":axes,"maximumRelativeFrustumError":extent,
        "sameAnalyticLawBetweenKeys":!lens,"sameTransformLawBetweenKeys":true,"actualStandardRotationChannel":rotates,
        "actualStandardPerspectiveFieldChannel":lens,"maximumLensEndpointRadianError":optical.map(|v|v.0),
        "maximumSourceToPortableRelativeOpticalScaleError":optical.map(|v|v.1),
        "rotationEquivalenceScope":if rotates&&track.interpolation==Interpolation::Linear{Some("native-and-conventional-shortest-slerp-playback")}else{None::<&str>},
        "rotationInterpolation":if rotates&&track.interpolation==Interpolation::Linear{Some("shortest-arc-normalized-quaternion-slerp")}else{None::<&str>},
        "pixelEquivalence":false,"viewerAutomaticallySelectsCamera":false}))
}
pub(super) fn extend(source:&Value,timeline:&Value,base:&[u8],b:&mut Budget,c:&AtomicBool)->Result<(Vec<u8>,Value)>{
    let baseline=b.live_bytes;
    let result=(||->Result<_>{
        let count=Dolly::count(&source["dolly"])?;
        b.reserve(u64::try_from(count)?.checked_mul(384).and_then(|v|v.checked_add(8192)).ok_or("E_LIMIT: owned decoded camera tracks")?)?;
        b.charge(u64::try_from(count)?.checked_mul(256).ok_or("E_LIMIT: owned camera path projection work")?,c)?;
        let track=Dolly::read(&source["dolly"],c)?;
        let scene_times=row(&timeline["times"])?;
        track.validate_extent(scene_times.first().ok_or("E_CLOCK: source scene start")?,scene_times.last().ok_or("E_CLOCK: source scene end")?)?;
        let camera=View::from_source(source)?;
        if camera.eye!=track.keys[0].eye.map(f64::from){return Err("E_BINDING: original fixed camera eye differs from the dolly at zero".into());}
        let rotates=track.has_orientation();let lens=track.has_lens();
        if let Some(first)=track.keys[0].fov{
            if camera.ortho||f64::from(first).to_radians()!=camera.extent{
                return Err("E_BINDING: exact first authored lens value must match the retained finite perspective camera".into());
            }
        }
        if rotates&&track.interpolation==Interpolation::Linear{
            for pair in track.keys.windows(2){
                let a=pair[0].orientation.ok_or("E_BINDING: source camera quaternion start")?.map(f64::from);
                let z=pair[1].orientation.ok_or("E_BINDING: source camera quaternion end")?.map(f64::from);
                let dot=crate::native_geometry::exact_affine_enclosure(&a,&z,0.,b,c)?;
                let margin=8.*f64::from(f32::EPSILON);
                if dot[0]<=margin&&dot[1]>=-margin{
                    return Err(crate::owned_codec::mechanical_glb::Unavailable("authored half-turn camera sign is not independently stable across conventional viewers").into());
                }
            }
        }
        let mut keys=Vec::new();let mut positions=Vec::new();let mut orientations=Vec::new();let mut lens_keys=Vec::new();
        keys.try_reserve_exact(count)?;positions.try_reserve_exact(count*3)?;
        if rotates{orientations.try_reserve_exact(count*4)?;}
        if lens{lens_keys.try_reserve_exact(count)?;}
        for key in &track.keys{
            let time=key.time as f32;
            let source_key=json!({"numerator":key.rational[0],"denominator":key.rational[1]});
            if !crate::owned_codec::mechanical_glb::exact_clock_key(&source_key,time,b,c)?{
                return Err(crate::owned_codec::mechanical_glb::Unavailable("authored fixed-basis camera clock is not exactly portable binary32").into());
            }
            keys.push(time);positions.extend(key.eye);
            if let Some(q)=key.orientation{orientations.extend(q);}
            if let Some(degrees)=key.fov{lens_keys.push(f64::from(degrees).to_radians()as f32);}
        }
        let original=document(base,b,c)?;
        if original.get("cameras").is_some(){
            return Err("E_BINDING: camera dolly has competing original camera authority".into());
        }
        b.reserve(crate::native_program::value_bytes(&original,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
        let mut doc=original.clone();
        let seed=super::super::primary_glb_clip::stage(&mut doc,timeline,b,c)?;
        let data=binary(base)?;
        if bytelength(&original)?!=data.len()||data.len()%4!=0{return Err("E_EXPORT: exact camera append base extent".into());}
        let scene=index(&doc["scene"])?;
        let root=row(&doc["nodes"])?.len();let child=root.checked_add(1).ok_or("E_LIMIT: camera dolly node")?;
        let [a,u,z]=if rotates{[[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]]}else{camera.axes};
        let matrix=[a[0],a[1],a[2],0.,u[0],u[1],u[2],0.,z[0],z[1],z[2],0.,0.,0.,0.,1.];
        let mut parent=json!({"name":DOLLY_ROOT,"translation":camera.eye,"children":[child]});
        if let Some(q)=track.keys[0].orientation{parent["rotation"]=json!(q);}
        array(&mut doc["nodes"])?.push(parent);
        array(&mut doc["nodes"])?.push(json!({"name":NAME,"matrix":matrix,"camera":0}));
        array(&mut doc["scenes"][scene]["nodes"])?.push(json!(root));
        doc["cameras"]=json!([if camera.ortho{
            json!({"type":"orthographic","orthographic":{"xmag":camera.extent*camera.aspect*0.5,"ymag":camera.extent*0.5,"znear":camera.near,"zfar":camera.far}})
        }else{
            json!({"type":"perspective","perspective":{"yfov":camera.extent,"aspectRatio":camera.aspect,"znear":camera.near,"zfar":camera.far}})
        }]);
        let mut tail=Vec::new();tail.try_reserve_exact(count*(16+(if rotates{16}else{0})+(if lens{4}else{0})))?;
        let input=append(&mut doc,&mut tail,data.len(),&keys,"SCALAR",1)?;
        let output=append(&mut doc,&mut tail,data.len(),&positions,"VEC3",3)?;
        let samplers=array(&mut doc["animations"][0]["samplers"])?;let sampler=samplers.len();
        samplers.push(json!({"input":input,"output":output,"interpolation":match track.interpolation{
            Interpolation::Linear=>"LINEAR",Interpolation::Step=>"STEP"}}));
        array(&mut doc["animations"][0]["channels"])?.push(json!({"sampler":sampler,"target":{"node":root,"path":"translation"}}));
        if rotates{
            let output=append(&mut doc,&mut tail,data.len(),&orientations,"VEC4",4)?;
            let samplers=array(&mut doc["animations"][0]["samplers"])?;let sampler=samplers.len();
            samplers.push(json!({"input":input,"output":output,"interpolation":match track.interpolation{
                Interpolation::Linear=>"LINEAR",Interpolation::Step=>"STEP"}}));
            array(&mut doc["animations"][0]["channels"])?.push(json!({"sampler":sampler,"target":{"node":root,"path":"rotation"}}));
        }
        if lens{
            let output=append(&mut doc,&mut tail,data.len(),&lens_keys,"SCALAR",1)?;
            let samplers=array(&mut doc["animations"][0]["samplers"])?;let sampler=samplers.len();
            samplers.push(json!({"input":input,"output":output,"interpolation":match track.interpolation{
                Interpolation::Linear=>"LINEAR",Interpolation::Step=>"STEP"}}));
            array(&mut doc["animations"][0]["channels"])?.push(json!({"sampler":sampler,"target":{
                "path":"pointer","extensions":{(EXT):{"pointer":"/cameras/0/perspective/yfov"}}}}));
            for field in ["extensionsUsed","extensionsRequired"]{
                if doc[field].is_null(){doc[field]=json!([]);}
                let list=array(&mut doc[field])?;
                if !list.iter().any(|v|v==EXT){list.push(json!(EXT));}
            }
        }
        let size=data.len().checked_add(tail.len()).ok_or("E_LIMIT: actual production dolly BIN")?;
        doc["buffers"][0]["byteLength"]=json!(size);
        let (_,extent)=crate::native_program::canonical_extent(&doc,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(extent.checked_mul(3).and_then(|v|v.checked_add(u64::try_from(size).ok()?)).ok_or("E_LIMIT: actual conventional dolly serialization memory")?)?;
        b.charge(extent.checked_add(u64::try_from(size)?).ok_or("E_LIMIT: actual conventional dolly serialization work")?,c)?;
        let mut text=serde_json::to_vec(&doc)?;super::padded(&mut text,b' ');
        let length=28usize.checked_add(text.len()).and_then(|n|n.checked_add(size)).ok_or("E_LIMIT: actual camera GLB envelope")?;
        let mut bytes=Vec::new();bytes.try_reserve_exact(length)?;
        bytes.extend_from_slice(b"glTF");
        for word in [2,u32::try_from(length)?,u32::try_from(text.len())?,0x4e4f534a]{bytes.extend_from_slice(&word.to_le_bytes());}
        bytes.extend(text);
        bytes.extend_from_slice(&u32::try_from(size)?.to_le_bytes());bytes.extend_from_slice(b"BIN\0");bytes.extend_from_slice(data);bytes.extend(tail);
        let proof=verify(&camera,&track,&original,&seed,data,&bytes,scene,b,c)?;
        Ok((bytes,proof))
    })();
    b.live_bytes=baseline;
    if let Ok((out,proof))=&result{
        b.reserve(u64::try_from(out.capacity())?.checked_add(crate::native_program::value_bytes(proof,b.max_bytes,0)?)
            .ok_or("E_LIMIT: retained conventional dolly output and proof")?)?;
    }
    result
}

#[cfg(test)]
mod fixtures{
    use super::*;
    fn raw(doc:&Value,data:&[u8])->Vec<u8>{
        let mut text=serde_json::to_vec(doc).unwrap();super::super::padded(&mut text,b' ');
        let mut raw=b"glTF".to_vec();
        for word in [2,(28+text.len()+data.len())as u32,text.len()as u32,0x4e4f534a]{raw.extend_from_slice(&word.to_le_bytes());}
        raw.extend(text);raw.extend_from_slice(&(data.len()as u32).to_le_bytes());raw.extend_from_slice(b"BIN\0");raw.extend_from_slice(data);raw
    }
    #[test]
    fn actual_standard_camera_channel_uses_exact_admitted_knots_without_rewriting_base_motion(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let input=json!({"asset":{"version":"2.0"},"scene":0,"scenes":[{"nodes":[0]}],
            "nodes":[{"name":"existing object"}],"animations":[{"channels":[{"sampler":0,"target":{"node":0,"path":"translation"}}],
                "samplers":[{"input":0,"output":1,"interpolation":"STEP"}]}],
            "buffers":[{"byteLength":4}],"bufferViews":[],"accessors":[]});
        let time=|n,d|json!({"numerator":n,"denominator":d});
        let timeline=json!({"times":[time(0,1),time(1,1)]});
        let source=json!({"width":1920,"height":1080,"camera":{"position":[0.,0.,3.],"target":[0.,0.,0.],"up":[0.,1.,0.],
            "projection":"perspective","verticalFovDegrees":52.,"near":0.1,"far":100.},
            "dolly":{"schema":"asterion.native-fixed-basis-camera-dolly/1","interpolation":"linear",
                "times":[time(0,1),time(1,2),time(1,1)],"positions":[[0.,0.,3.],[1.,0.,3.],[3.,0.,3.]]}});
        let (alternate,proof)=extend(&source,&timeline,&raw(&input,&[1,2,3,4]),&mut b,&c).unwrap();
        assert_eq!(proof["state"],"independently-reopened-standard-camera-dolly");
        let actual:Value=serde_json::from_slice(section(&alternate).unwrap().0).unwrap();
        let observed=reopen(&actual,&alternate,0,&c).unwrap().unwrap();
        assert_eq!(observed.dolly.sample(0.75).unwrap(),[2.,0.,3.]);
        assert_eq!(observed.dolly.interpolation,Interpolation::Linear);
        let mut damaged=actual.clone();
        damaged["animations"][0]["channels"][1]["target"]["path"]=json!("rotation");
        assert!(reopen(&damaged,&alternate,0,&c).is_err());
        let mut inexact=source.clone();inexact["dolly"]["times"][1]=time(1,3);
        assert!(extend(&inexact,&timeline,&raw(&input,&[1,2,3,4]),&mut b,&c).unwrap_err()
            .is::<crate::owned_codec::mechanical_glb::Unavailable>());

        let mut rotated=source.clone();
        let half=std::f64::consts::FRAC_1_SQRT_2;
        rotated["dolly"]["schema"]=json!("asterion.native-camera-transform-track/1");
        rotated["dolly"]["orientations"]=json!([[0.,0.,0.,1.],[0.,0.,0.,1.],[0.,half,0.,half]]);
        let (rotation,proof)=extend(&rotated,&timeline,&raw(&input,&[1,2,3,4]),&mut b,&c).unwrap();
        assert_eq!(proof["actualStandardRotationChannel"],true);
        let reopened:Value=serde_json::from_slice(section(&rotation).unwrap().0).unwrap();
        let restored=reopen(&reopened,&rotation,0,&c).unwrap().unwrap();
        assert!(restored.rotation.is_some());
        let basis=restored.dolly.sample_basis(0.75,None).unwrap().unwrap();
        assert!((basis[2][0]-half).abs()<1e-6&&(basis[2][2]-half).abs()<1e-6);
        rotated["dolly"]["orientations"][2]=json!([0.,1.,0.,0.]);
        assert!(extend(&rotated,&timeline,&raw(&input,&[1,2,3,4]),&mut b,&c).unwrap_err()
            .is::<crate::owned_codec::mechanical_glb::Unavailable>());
        rotated["dolly"]["interpolation"]=json!("step");
        assert!(extend(&rotated,&timeline,&raw(&input,&[1,2,3,4]),&mut b,&c).is_ok());
        rotated["dolly"]["verticalFovDegrees"]=json!([52.,48.,40.]);
        let (zoom,proof)=extend(&rotated,&timeline,&raw(&input,&[1,2,3,4]),&mut b,&c).unwrap();
        assert_eq!(proof["actualStandardPerspectiveFieldChannel"],true);
        assert!(proof["maximumSourceToPortableRelativeOpticalScaleError"].as_f64().unwrap()<1e-4);
        let mut doc:Value=serde_json::from_slice(section(&zoom).unwrap().0).unwrap();
        let actual=read_scene(&doc,&zoom,0,&c).unwrap().unwrap();
        let lens=Dolly::read(&actual["cameraDolly"],&c).unwrap();
        assert!((lens.sample_lens(0.75,None).unwrap().unwrap()-48.).abs()<1e-5);
        let last=doc["animations"][0]["channels"].as_array_mut().unwrap().last_mut().unwrap();
        last["target"]["extensions"][EXT]["pointer"]=json!("/cameras/0/perspective/znear");
        assert!(read_scene(&doc,&zoom,0,&c).is_err());

    }
}
