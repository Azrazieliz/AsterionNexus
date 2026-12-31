//! Add one frame-sampled local-pose clip to a verified direct E03 rig.
//! GLB headers are written by the existing serializer. The host preserves
//! the already observed source BIN byte for byte, then streams the clock and
//! quaternion lanes in the same order as these verified accessors.
use super::*;

pub(crate) fn header(
    source:&[u8],body:usize,joints:usize,targets:&[usize],count:usize,end:f32,tail:usize,
    shape:Option<(usize,[f32;3])>,b:&mut Budget,c:&AtomicBool
)->Result<Vec<u8>>{
    let shapes=shape.into_iter().collect::<Vec<_>>();
    header_multiple(source,body,joints,targets,count,end,tail,&shapes,b,c)
}
pub(crate) fn header_multiple(
    source:&[u8],body:usize,joints:usize,targets:&[usize],count:usize,end:f32,tail:usize,
    shapes:&[(usize,[f32;3])],b:&mut Budget,c:&AtomicBool
)->Result<Vec<u8>>{
    let remaining=b.max_bytes.saturating_sub(b.live_bytes);
    let mut limits=crate::operative::Limits::default();
    limits.memory_bytes=remaining;limits.work=b.max_work.saturating_sub(b.work);
    let mut syntax=crate::operative::Budget::new(limits,c);
    let measured=crate::operative::transactions::json_extent(source,&mut syntax);
    b.charge(syntax.work,c)?;
    let memory=measured?.checked_mul(10).and_then(|v|v.checked_add((targets.len()as u64+shapes.len()as u64).checked_mul(32768)?.checked_add(131072)?))
        .ok_or("E_LIMIT: E04 GLB document")?;
    b.reserve(memory)?;b.charge(memory/8,c)?;
    let mut doc:Value=serde_json::from_slice(source)?;
    if body==0||body%4!=0||doc["buffers"]!=json!([{"byteLength":body}])||
        doc.get("animations").is_some()||doc["nodes"][0]["skin"]!=0||
        doc["skins"][0]["joints"].as_array().is_none_or(|a|a.len()!=joints)||
        doc["asset"]!=json!({"version":"2.0","generator":"Asterion native owned output"})||
        count<3||end<=0.||!end.is_finite()||(targets.is_empty()&&shapes.is_empty())||targets.len()>joints{
        return Err("E_BINDING: E04 needs a completed direct-pivot GLB and a moving clip".into())
    }
    for &(vertices,delta) in shapes{
        let prim=&doc["meshes"][0]["primitives"][0];
        if vertices<3||prim.get("targets").is_some()||doc["meshes"][0].get("weights").is_some()||
            prim["attributes"]["POSITION"]!=0||prim["attributes"]["NORMAL"]!=1||
            doc["accessors"][0]["count"]!=vertices||doc["accessors"][1]["count"]!=vertices||
            delta.iter().any(|v|!v.is_finite())||delta==[0.;3]{
            return Err("E_BINDING: shape must preserve the measured E03 rest layout".into())
        }
    }
    let mut offset=body;
    let mut append=|width:usize,rows:usize,clock:bool|->Result<usize>{
        let bytes=rows.checked_mul(width*4).ok_or("E_LIMIT: E04 clip accessor")?;
        let views=doc["bufferViews"].as_array_mut().ok_or("E_TYPE: E04 GLB views")?;
        let view=views.len();
        views.push(json!({"buffer":0,"byteOffset":offset,"byteLength":bytes}));
        offset=offset.checked_add(bytes).ok_or("E_LIMIT: E04 GLB offset")?;
        let fields=doc["accessors"].as_array_mut().ok_or("E_TYPE: E04 GLB accessors")?;
        let index=fields.len();
        let schema=match width{1=>"SCALAR",3=>"VEC3",4=>"VEC4",_=>return Err("E_SHAPE: GLB sample width".into())};
        let mut accessor=json!({"bufferView":view,"componentType":5126,"type":schema,"count":rows});
        if clock{accessor["min"]=json!([0.0]);accessor["max"]=json!([end]);}
        fields.push(accessor);
        Ok(index)
    };
    let clock=append(1,count,true)?;
    let mut samplers=Vec::with_capacity(targets.len());let mut channels=Vec::with_capacity(targets.len());
    for (i,&target) in targets.iter().enumerate(){
        b.charge(2048,c)?;
        let lane=append(4,count,false)?;
        if target>=joints||i>0&&targets[i-1]>=target{return Err("E_BINDING: E04 animation palette".into())}
        samplers.push(json!({"input":clock,"output":lane,"interpolation":"STEP"}));
        channels.push(json!({"sampler":i,"target":{"node":target+1,"path":"rotation"}}));
    }
    if !shapes.is_empty(){
        let weight=append(1,count.checked_mul(shapes.len()).ok_or("E_LIMIT: E04 multi-target weight clock")?,false)?;
        let mut morph_targets=Vec::new();let mut extrema=Vec::new();
        for &(vertices,push) in shapes{
            b.charge(8192,c)?;
            let positions=append(3,vertices,false)?;
            let normals=append(3,vertices,false)?;
            extrema.push((positions,push));
            morph_targets.push(json!({"POSITION":positions,"NORMAL":normals}));
        }
        // Exact extrema for each separately measured deformation.
        for (positions,push) in extrema{
            doc["accessors"][positions]["min"]=json!(push.map(|x|x.min(0.0)));
            doc["accessors"][positions]["max"]=json!(push.map(|x|x.max(0.0)));
        }
        doc["meshes"][0]["primitives"][0]["targets"]=json!(morph_targets);
        doc["meshes"][0]["weights"]=json!(vec![0.0;shapes.len()]);
        samplers.push(json!({"input":clock,"output":weight,"interpolation":"STEP"}));
        channels.push(json!({"sampler":targets.len(),"target":{"node":0,"path":"weights"}}));
    }
    if offset.checked_sub(body)!=Some(tail){return Err("E_INTEGRITY: E04 binary tail extent".into())}
    for &target in targets{
        b.charge(256,c)?;
        if doc["skins"][0]["joints"][target]!=target+1||doc["nodes"][target+1]["name"]!=format!("pivot-{target}"){
            return Err("E_BINDING: E04 palette changed before append".into())
        }
    }
    doc["animations"]=json!([{"name":"E04 local joint pose","channels":channels,"samplers":samplers}]);
    doc["buffers"][0]["byteLength"]=json!(offset);
    let prefix=super::material_glb::prefix(&doc,offset,false,b,c)?;
    let raw=&prefix[20..prefix.len()-8];
    let parsed=crate::scene_asset::read_material_document(raw)?;
    if parsed.animations().len()!=1||parsed.skins().len()!=1||parsed.scenes().len()!=1||
        parsed.meshes().len()!=1||parsed.nodes().len()!=joints+1||parsed.images().len()!=1||
        parsed.buffers().len()!=1||parsed.buffers().any(|r|r.length()!=offset||
            !matches!(r.source(),gltf::buffer::Source::Bin))||
        parsed.images().any(|r|matches!(r.source(),gltf::image::Source::Uri{..})){
        return Err("E_EXPORT: E04 typed header or embedded scene changed".into())
    }
    let check:Value=serde_json::from_slice(raw)?;
    if check!=doc{return Err("E_EXPORT: E04 GLB numeric or document roundtrip".into())}
    let clip=parsed.animations().next().ok_or("E_EXPORT: E04 clip")?;
    let tracks=targets.len()+usize::from(!shapes.is_empty());
    if clip.channels().count()!=tracks||clip.samplers().count()!=tracks{
        return Err("E_EXPORT: E04 sampled clip channels".into())
    }
    for (channel,&target) in clip.channels().zip(targets){
        b.charge(512,c)?;
        let lane=channel.sampler();
        let input=lane.input();let output=lane.output();
        if channel.target().node().index()!=target+1||
            channel.target().property()!=gltf::animation::Property::Rotation||
            lane.interpolation()!=gltf::animation::Interpolation::Step||
            input.index()!=clock||input.count()!=count||output.count()!=count||
            output.dimensions()!=gltf::accessor::Dimensions::Vec4||
            input.dimensions()!=gltf::accessor::Dimensions::Scalar||
            input.data_type()!=gltf::accessor::DataType::F32||output.data_type()!=gltf::accessor::DataType::F32{
            return Err("E_EXPORT: E04 rotation channel no longer matches its signed sample clock".into())
        }
    }
    if !shapes.is_empty(){
        let mesh=parsed.meshes().next().ok_or("E_EXPORT: E04 rest surface")?;
        let primitive=mesh.primitives().next().ok_or("E_EXPORT: E04 rest primitive")?;
        let targets_iter=primitive.morph_targets();
        let channel=clip.channels().nth(targets.len()).ok_or("E_EXPORT: E04 blend track")?;
        let lane=channel.sampler();
        if mesh.weights().is_none_or(|v|v.len()!=shapes.len()||v.iter().any(|x|*x!=0.0))||targets_iter.len()!=shapes.len()||
            channel.target().node().index()!=0||
            channel.target().property()!=gltf::animation::Property::MorphTargetWeights||
            lane.interpolation()!=gltf::animation::Interpolation::Step||
            lane.input().index()!=clock||lane.input().count()!=count||lane.output().count()!=count.checked_mul(shapes.len()).ok_or("E_LIMIT: E04 combined morph weights")?||
            lane.input().data_type()!=gltf::accessor::DataType::F32||lane.output().data_type()!=gltf::accessor::DataType::F32||
            lane.input().dimensions()!=gltf::accessor::Dimensions::Scalar||
            lane.output().dimensions()!=gltf::accessor::Dimensions::Scalar{
            return Err("E_EXPORT: E04 blend weight clock or rest effect changed".into())
        }
        for (target,&(vertices,_)) in targets_iter.zip(shapes){
            if target.tangents().is_some(){return Err("E_EXPORT: unexpected E04 target tangent".into());}
            for field in [target.positions(),target.normals()]{
                let v=field.ok_or("E_EXPORT: E04 target requires position and normal deltas")?;
                if v.count()!=vertices||v.dimensions()!=gltf::accessor::Dimensions::Vec3||
                    v.data_type()!=gltf::accessor::DataType::F32{
                    return Err("E_EXPORT: E04 target layout changed".into())
                }
            }
        }
    }
    Ok(prefix)
}
