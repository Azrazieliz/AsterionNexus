//! Optional whole-scene conventional carrier for a qualified anchored rotor.
//! Only the mounted owner's analytic track is projected to a rigid one-joint
//! skin. All other components and channels stay in the ordinary full-scene
//! encoder and independent geometry/material verifier. The rotor's actual
//! final decoded accessors are then observed against the original E04 holds.
use super::{mechanical_glb,number,Budget,Result,Value};
use crate::owned_mechanics::{rotor_glb_keys as proof,spatial_rigid_glb_keys as rigid};
use serde_json::json;
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

const CANDIDATE:&str="asterion.binary32-conventional-rotor-transform-keys/1";
const SPATIAL_CARRIER:&str="asterion:conventional-spatial-rigid-centre";
const CARRIER:&str="asterion:conventional-immersed-rotor-pivot";
const IDENTITY:[[f32;4];4]=[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]];
fn row(v:&Value)->Result<&[Value]>{v.as_array().map(Vec::as_slice).ok_or_else(||"E_BINDING: exact conventional rotor scene array".into())}
fn unavailable(why:&'static str)->Box<dyn std::error::Error>{Box::new(mechanical_glb::Unavailable(why))}
fn reserve(b:&mut Budget,n:usize,width:u64)->Result<()>{
    b.reserve(u64::try_from(n)?.checked_mul(width).ok_or("E_LIMIT: decoded conventional rotor allocation")?)
}
pub(super) fn has_rotor(scene:&Value)->bool{
    scene["timeline"]["coordinatePath"]["segments"].as_array().is_some_and(|s|s.iter().any(|e|!e["immersedRotorWindow"].is_null()))
}
pub(super) fn has_spatial(scene:&Value)->bool{
    scene["timeline"]["coordinatePath"]["segments"].as_array().is_some_and(|s|s.iter().any(|e|!e["spatialRigidWindow"].is_null()))
}
// Decode IEEE-754 fields directly. The ordinary authored joint verifier
// independently checks this reduced rational key against the raw GLB float.
fn exact_clock(v:&Value)->Result<Value>{
    let f=number(v)? as f32;
    if f<0.||!f.is_finite()||f64::from(f)!=number(v)?{return Err("E_CLOCK: exact mounted rotor binary32 animation key".into());}
    if f==0.{return Ok(json!({"numerator":0,"denominator":1}));}
    let bits=f.to_bits();let exponent=((bits>>23)&255)as i32;
    let mut m=u64::from((bits&0x7f_ffff)|if exponent==0{0}else{0x80_0000});
    let mut e=if exponent==0{-149}else{exponent-150};
    let trim=m.trailing_zeros();m>>=trim;e+=trim as i32;
    let (n,d)=if e>=0{
        let shift=e as u32;
        let n=(u128::from(m)).checked_shl(shift).filter(|x|*x<=i64::MAX as u128)
            .ok_or_else(||unavailable("mounted rotor clock exceeds exact conventional carrier numerator"))?;
        (n as u64,1)
    }else{
        (m,1u64.checked_shl(e.unsigned_abs()).ok_or_else(||unavailable("mounted rotor clock exceeds exact conventional carrier denominator"))?)
    };
    Ok(json!({"numerator":n,"denominator":d}))
}

fn carrier(source:&Value,candidate:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    pack_carrier(source,candidate,false,b,c)
}
fn pack_carrier(source:&Value,candidate:&Value,spatial:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let joint=if spatial{SPATIAL_CARRIER}else{CARRIER};
    let field=if spatial{"spatialRigidWindow"}else{"immersedRotorWindow"};
    let components=row(&source["components"])?;
    if !row(&source["joints"])?.is_empty()||!source["inverse_bind_matrices"].as_array().is_none_or(|v|v.is_empty()){
        return Err(unavailable("rotor carrier requires an original unrigged scene; existing skin ownership cannot be replaced"));
    }
    let id=candidate["component"].as_str().ok_or("E_BINDING: actual mounted rotor canonical component")?;
    let mut select=components.iter().enumerate().filter(|(_,part)|part["id"]==id);
    let (part,body)=select.next().ok_or("E_BINDING: original mounted rotor absent from the source scene")?;
    if select.next().is_some()||components.iter().any(|p|p["id"]==joint){
        return Err("E_CONFLICT: mounted rotor/component conventional carrier identity".into());
    }
    if ["weights","joint_indices","joints","morphTargets","morph_targets"].into_iter()
        .any(|field|body[field].as_array().is_some_and(|v|!v.is_empty()))||
        !body["transform"].is_null(){
        return Err(unavailable("rotor carrier cannot discard an original skin, morph or base transform"));
    }
    let original=&source["timeline"]["coordinatePath"];
    let coordinates=row(&original["bindings"])?;
    reserve(b,coordinates.len(),32)?;
    let mut retained=Vec::new();retained.try_reserve_exact(coordinates.len())?;
    for (i,coord) in coordinates.iter().enumerate(){
        b.charge(32,c)?;
        if coord["kind"]!="component"{return Err(unavailable("rotor carrier requires the original component-only immersed liquid path"));}
        if coord["id"]!=id{retained.push(i);}
    }
    if retained.is_empty()||retained.len()==coordinates.len(){return Err("E_BINDING: full-scene rotor carrier must retain independent original liquid coordinates".into());}
    let positions=row(&candidate["localPositions"])?;
    if row(&body["vertices"])?.len()!=positions.len(){return Err("E_BINDING: rotor carrier cannot remove actual source vertices".into());}
    let capacity=crate::native_program::value_bytes(source,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(capacity)?;
    b.charge(capacity.div_ceil(16),c)?;
    let mut output=source.clone();
    reserve(b,positions.len(),320)?;
    let receptor=&mut output["components"][part];
    receptor["vertices"]=candidate["localPositions"].clone();
    receptor["joint_indices"]=json!(vec![[0u16];positions.len()]);
    receptor["weights"]=json!(vec![[1f32];positions.len()]);
    receptor["normals"]=Value::Null;
    // The exact world-coordinate rotor renderer derives normals and its
    // tangent basis from the current rigid surfaces/UVs, not rest tangents.
    receptor["tangents"]=Value::Null;
    b.reserve(8192)?;
    output["joints"]=json!([{"id":joint,"parent":null,"translation":candidate["translation"],
        "rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.]}]);
    output["inverse_bind_matrices"]=json!([IDENTITY]);
    let track=&mut output["timeline"]["coordinatePath"];
    reserve(b,retained.len(),512)?;
    track["bindings"]=Value::Array(retained.iter().map(|&i|coordinates[i].clone()).collect());
    let states=track["states"].as_array_mut().ok_or("E_BINDING: actual immersed coordinate states")?;
    for state in states{
        for field in ["coordinates","velocity"]{
            let originals=row(&state[field])?;
            if originals.len()!=coordinates.len(){return Err("E_BINDING: actual immersed phase coordinate width".into());}
            b.charge(u64::try_from(retained.len())?.checked_mul(16).ok_or("E_LIMIT: conventional liquid phase filtering work")?,c)?;
            state[field]=Value::Array(retained.iter().map(|&i|originals[i].clone()).collect());
        }
        if state.get("outgoingVelocity").is_some(){
            return Err(unavailable("actual one-sided impact cannot be replaced by an immersed rotor carrier"));
        }
    }
    for segment in track["segments"].as_array_mut().ok_or("E_CLOCK: actual immersed coordinate intervals")?{
        b.charge(32,c)?;
        segment.as_object_mut().ok_or("E_BINDING: actual coordinate interval record")?.remove(field);
    }
    let keys=row(&candidate["keys"])?;
    reserve(b,keys.len(),1600)?;
    let mut times=Vec::new();let mut rotations=Vec::new();let mut positions=Vec::new();
    times.try_reserve_exact(keys.len())?;rotations.try_reserve_exact(keys.len())?;
    if spatial{positions.try_reserve_exact(keys.len())?;}
    for key in keys{
        b.charge(64,c)?;
        times.push(exact_clock(&key["time"])?);rotations.push(key["rotationXyzw"].clone());
        if spatial{positions.push(key["translation"].clone());}
    }
    output["timeline"]["channels"].as_array_mut().ok_or("E_BINDING: original independent scene channels")?.push(json!({
        "target":{"kind":"joint","id":joint},"path":"rotation","interpolation":"LINEAR",
        "clock":{"timeUnit":"s","encoding":"rational"},"times":times,"samples":rotations
    }));
    if spatial{
        output["timeline"]["channels"].as_array_mut().ok_or("E_BINDING: original scene channel list")?.push(json!({
            "target":{"kind":"joint","id":joint},"path":"translation","interpolation":"LINEAR",
            "clock":{"timeUnit":"s","encoding":"rational"},"times":times,"samples":positions
        }));
    }
    Ok(output)
}

fn decoded_candidate(source:&Value,bytes:&[u8],name:&str,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    decode_carrier(source,bytes,name,maximum,false,b,c)
}
fn decode_carrier(source:&Value,bytes:&[u8],name:&str,maximum:usize,spatial:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let joint=if spatial{SPATIAL_CARRIER}else{CARRIER};
    use gltf::animation::{Interpolation,Property,util::ReadOutputs};
    reserve(b,bytes.len(),8)?;b.charge(u64::try_from(bytes.len())?.checked_mul(4).ok_or("E_LIMIT: final rotor GLB read work")?,c)?;
    let container=gltf::binary::Glb::from_slice(bytes)?;
    let raw=container.bin.as_deref().ok_or("E_EXPORT: conventional rotor binary buffer absent")?;
    // The crate's typed core parser does not understand node-less
    // KHR_animation_pointer channels. The material/light projections are
    // separately proved by their encoders. Reopen the actual signed camera
    // path too: only its independently decoded bound lens can be removed
    // from the private typed parse view, never from owner bytes.
    let mut parse_view=super::direct_light_glb::document(bytes,b,c)?;
    let camera_config=&source["explicitNativeViewCamera"];
    let camera_present=!camera_config["camera"].is_null();
    let dolly=camera_present&&!camera_config["dolly"].is_null();
    let scene_index=usize::try_from(parse_view["scene"].as_u64().ok_or("E_EXPORT: actual conventional carrier active scene index")?)?;
    let camera=super::view_camera_glb::read_scene_camera(&parse_view,bytes,scene_index,c)?;
    if camera.is_some()!=camera_present||camera.as_ref().is_some_and(|v|!v["cameraDolly"].is_null())!=dolly{
        return Err("E_EXPORT: actual conventional camera roster does not match the authorized production view".into());
    }
    let lens=camera.as_ref().is_some_and(|v|v["decodedPerspectiveFieldKeysRadians"].as_array().is_some_and(|r|!r.is_empty()));
    if parse_view["extensionsUsed"].as_array().is_some_and(|v|v.iter().any(|e|e=="KHR_animation_pointer")){
        for animation in parse_view["animations"].as_array_mut().ok_or("E_EXPORT: final conventional clip list")?{
            let channels=animation["channels"].as_array_mut().ok_or("E_EXPORT: final conventional channel list")?;
            for channel in channels.iter(){
                b.charge(42,c)?;
                if channel["target"]["path"]=="pointer"{
                    let path=channel["target"]["extensions"]["KHR_animation_pointer"]["pointer"].as_str()
                        .ok_or("E_EXPORT: pointer clip has no independently verified target")?;
                    let allowed=path.starts_with("/materials/")&&!source["timeline"]["materialChannels"].is_null()||
                        path.starts_with("/extensions/KHR_lights_punctual/lights/")&&!source["explicitNativeViewLighting"].is_null()||
                        lens&&path=="/cameras/0/perspective/yfov";
                    if !allowed||channel["target"].get("node").is_some(){
                        return Err("E_EXPORT: unrelated pointer channel cannot bypass actual rotor verification".into());
                    }
                }
            }
            channels.retain(|channel|channel["target"]["path"]!="pointer");
        }
        if let Some(ext)=parse_view["extensionsRequired"].as_array_mut(){ext.retain(|v|v!="KHR_animation_pointer");}
    }
    reserve(b,container.json.len(),2)?;
    let encoded=serde_json::to_vec(&parse_view)?;
    b.charge(u64::try_from(encoded.len())?,c)?;
    let glb=gltf::Gltf::from_reader(std::io::Cursor::new(encoded))?;
    let expected=row(&source["components"])?;
    let scene=glb.default_scene().ok_or("E_EXPORT: conventional rotor active scene absent")?;
    let lights=source["explicitNativeViewLighting"]["directional"].as_array().map_or(0,Vec::len);
    let cameras=usize::from(camera_present);
    let optical=lights.checked_add(cameras).ok_or("E_LIMIT: original optical root count")?;
    let count=expected.len().checked_add(1).and_then(|v|v.checked_add(optical)).ok_or("E_LIMIT: actual conventional scene extent")?;
    let nodes=count.checked_add(usize::from(dolly)).ok_or("E_LIMIT: actual conventional camera hierarchy extent")?;
    if glb.nodes().count()!=nodes||glb.cameras().count()!=cameras||glb.meshes().count()!=expected.len(){
        return Err("E_EXPORT: packed conventional scene omitted or duplicated an original component".into());
    }
    reserve(b,expected.len(),160)?;
    let mut roster=BTreeMap::new();
    for (i,p) in expected.iter().enumerate(){
        b.charge(42,c)?;
        let id=p["id"].as_str().ok_or("E_EXPORT: exact original component identity")?;
        if roster.insert(id,i).is_some(){return Err("E_EXPORT: duplicate original component identity".into());}
    }
    let mut seen=BTreeSet::new();let mut rotor=None;let mut carrier=None;
    let (mut actual_camera,mut actual_lights)=(0usize,0usize);
    for node in scene.nodes(){
        b.charge(96,c)?;
        if !seen.insert(node.index()){return Err("E_EXPORT: unexpected repeated conventional rotor scene root".into());}
        let id=node.name().ok_or("E_EXPORT: original conventional component/joint name")?;
        if dolly&&id==super::view_camera_glb::DOLLY_ROOT{
            let mut children=node.children();
            let child=children.next().ok_or("E_EXPORT: actual dolly optical child absent")?;
            if node.mesh().is_some()||node.skin().is_some()||node.camera().is_some()||children.next().is_some()||
                child.name()!=Some(super::view_camera_glb::NAME)||child.camera().is_none()||child.mesh().is_some()||
                child.skin().is_some()||child.children().next().is_some(){
                return Err("E_EXPORT: only the independently reopened optical child may use the production camera hierarchy".into());
            }
            actual_camera+=1;
            continue;
        }
        if node.children().next().is_some(){return Err("E_EXPORT: unrelated conventional rotor scene hierarchy".into());}
        if id==joint{
            if node.mesh().is_some()||node.skin().is_some()||node.camera().is_some()||carrier.is_some(){
                return Err("E_EXPORT: isolated mounted rotor pivot must not change geometry ownership".into());
            }
            carrier=Some(node);continue;
        }
        if node.mesh().is_none(){
            if node.skin().is_some(){return Err("E_EXPORT: non-geometry conventional root cannot inherit the rotor skin".into());}
            if node.camera().is_some(){actual_camera+=1;continue;}
            if lights>0&&parse_view["nodes"][node.index()]["extensions"]["KHR_lights_punctual"]["light"].is_u64(){
                actual_lights+=1;continue;
            }
            return Err("E_EXPORT: unrelated conventional scene root in rotor alternate".into());
        }
        if node.mesh().is_none_or(|m|m.name()!=Some(id))||roster.remove(id).is_none()||
            node.transform().matrix()!=IDENTITY||node.camera().is_some(){
            return Err("E_EXPORT: visible conventional component omitted or transformed outside its admitted authority".into());
        }
        if id==name{rotor=Some(node);}
        else if node.skin().is_some(){return Err("E_EXPORT: unrelated native geometry was assigned to the mounted rotor carrier".into());}
    }
    if seen.len()!=count||!roster.is_empty()||actual_camera!=cameras||actual_lights!=lights{
        return Err("E_EXPORT: conventional active scene is incomplete".into());
    }
    let carrier=carrier.ok_or("E_EXPORT: decoded mounted rotor pivot absent")?;
    let (translation,rest,scale)=carrier.transform().decomposed();
    if rest!=[0.,0.,0.,1.]||scale!=[1.,1.,1.]||translation.iter().any(|v|!v.is_finite()){
        return Err("E_EXPORT: decoded mounted rotor changed the unit rigid transform basis".into());
    }
    let body=rotor.ok_or("E_EXPORT: decoded mounted rotor surface absent")?;
    let skin=body.skin().ok_or("E_EXPORT: actual mounted rotor skin binding absent")?;
    let mut roster=skin.joints();
    if roster.next().is_none_or(|n|n.index()!=carrier.index())||roster.next().is_some()||glb.skins().count()!=1{
        return Err("E_EXPORT: decoded rotor must bind exactly the independent pivot joint".into());
    }
    let reader=skin.reader(|buffer|if buffer.index()==0{Some(raw)}else{None});
    let mut inverse=reader.read_inverse_bind_matrices().ok_or("E_EXPORT: actual rotor inverse bind matrix accessor")?;
    if inverse.next()!=Some(IDENTITY)||inverse.next().is_some(){return Err("E_EXPORT: conventional rotor local coordinates must bind through identity".into());}
    let mesh=body.mesh().ok_or("E_EXPORT: actual mounted rotor mesh")?;
    let expected_part=expected.iter().find(|x|x["id"]==name).ok_or("E_EXPORT: actual authored mounted rotor geometry")?;
    let vertices=row(&expected_part["vertices"])?.len();
    reserve(b,vertices,192)?;
    let mut local=Vec::new();local.try_reserve_exact(vertices)?;
    let mut references=None;
    for primitive in mesh.primitives(){
        b.charge(64,c)?;
        if primitive.mode()!=gltf::mesh::Mode::Triangles||primitive.morph_targets().next().is_some(){return Err("E_EXPORT: mounted rotor skin cannot discard or morph its actual topology".into());}
        let mut current=[None;3];
        for (semantic,accessor) in primitive.attributes(){
            use gltf::accessor::DataType;
            match semantic{
                gltf::Semantic::Positions if accessor.data_type()==DataType::F32=>current[0]=Some(accessor.index()),
                gltf::Semantic::Joints(0) if accessor.data_type()==DataType::U16=>current[1]=Some(accessor.index()),
                gltf::Semantic::Weights(0) if accessor.data_type()==DataType::F32=>current[2]=Some(accessor.index()),
                gltf::Semantic::Joints(_)|gltf::Semantic::Weights(_)=>return Err("E_EXPORT: nonrigid conventional rotor influence".into()),
                _=>{}
            }
        }
        if current.iter().any(Option::is_none){return Err("E_EXPORT: missing decoded rotor position/joint/weight accessor".into());}
        if let Some(first)=references{
            if first!=current{return Err("E_EXPORT: rotor material primitives cannot change their positional or joint buffers".into());}
            continue;
        }
        references=Some(current);
        let reader=primitive.reader(|buffer|if buffer.index()==0{Some(raw)}else{None});
        let mut p=reader.read_positions().ok_or("E_EXPORT: actual conventional rotor positions")?;
        let mut j=reader.read_joints(0).ok_or("E_EXPORT: actual conventional rotor joint indices")?.into_u16();
        let mut w=reader.read_weights(0).ok_or("E_EXPORT: actual conventional rotor weights")?.into_f32();
        for _ in 0..vertices{
            b.charge(42,c)?;
            if j.next()!=Some([0;4])||w.next()!=Some([1.,0.,0.,0.]){return Err("E_EXPORT: mounted surface must be attached only to the actual pivot".into());}
            let point=p.next().ok_or("E_EXPORT: actual mounted local position accessor truncated")?;
            if point.iter().any(|v|!v.is_finite()){return Err("E_EXPORT: valid conventional local rotor data".into());}
            local.push(point.map(f64::from));
        }
        if p.next().is_some()||j.next().is_some()||w.next().is_some(){return Err("E_EXPORT: excess conventional mounted vertex incidence".into());}
    }
    if local.len()!=vertices{return Err("E_EXPORT: mounted rotor active vertex catalog absent".into());}
    let mut animations=glb.animations();
    let animation=animations.next().ok_or("E_EXPORT: actual conventional rotor clip absent")?;
    if animations.next().is_some(){return Err("E_EXPORT: ambiguous conventional rotor clip".into());}
    let mut channel=None;let mut position=None;
    for v in animation.channels().filter(|v|v.target().node().index()==carrier.index()){
        b.charge(72,c)?;
        match v.target().property(){
            Property::Rotation if channel.is_none()=>{channel=Some(v);},
            Property::Translation if spatial&&position.is_none()=>{position=Some(v);},
            _=>return Err("E_EXPORT: decoded rigid joint has duplicate or unauthorized transform channels".into()),
        }
    }
    let channel=channel.ok_or("E_EXPORT: actual decoded rigid rotation channel absent")?;
    if spatial!=position.is_some()||
        channel.sampler().interpolation()!=Interpolation::Linear||
        channel.sampler().input().data_type()!=gltf::accessor::DataType::F32||
        channel.sampler().output().data_type()!=gltf::accessor::DataType::F32{
        return Err("E_EXPORT: actual pivot clip must use only ordinary LINEAR quaternion rotation".into());
    }
    let reader=channel.reader(|buffer|if buffer.index()==0{Some(raw)}else{None});
    let mut clock=reader.read_inputs().ok_or("E_EXPORT: actual mounted rotor binary32 clock")?;
    let mut values=match reader.read_outputs(){Some(ReadOutputs::Rotations(v))=>v.into_f32(),
        _=>return Err("E_EXPORT: actual mounted rotor binary32 rotations".into())};
    let mut linear=if let Some(channel)=position.as_ref(){
        if channel.sampler().interpolation()!=Interpolation::Linear||
            channel.sampler().input().data_type()!=gltf::accessor::DataType::F32||
            channel.sampler().output().data_type()!=gltf::accessor::DataType::F32{
            return Err("E_EXPORT: actual conventional centre channel must use LINEAR binary32 translation and clock".into());
        }
        let reader=channel.reader(|buffer|if buffer.index()==0{Some(raw)}else{None});
        let time=reader.read_inputs().ok_or("E_EXPORT: actual spatial centre sampler clock")?;
        let values=match reader.read_outputs(){Some(ReadOutputs::Translations(v))=>v,
            _=>return Err("E_EXPORT: actual conventional spatial translation accessor".into())};
        Some((time,values))
    }else{None};
    let mut keys=Vec::new();
    while let Some(time)=clock.next(){
        b.charge(96,c)?;
        if keys.len()==maximum{return Err("E_EXPORT: conventional rotor exceeds admitted decoded key extent".into());}
        let rotation=values.next().ok_or("E_EXPORT: actual mounted rotor rotation track truncated")?;
        if !time.is_finite()||rotation.iter().any(|v|!v.is_finite()){return Err("E_EXPORT: nonfinite mounted key".into());}
        reserve(b,1,2304)?;
        let mut key=json!({"time":f64::from(time),"rotationXyzw":rotation.map(f64::from)});
        if let Some((clock,values))=&mut linear{
            let v=values.next().ok_or("E_EXPORT: actual decoded spatial translation track truncated")?;
            if clock.next()!=Some(time)||v.iter().any(|v|!v.is_finite()){
                return Err("E_EXPORT: decoded spatial centre source times must agree with actual quaternion accessor".into());
            }
            key["translation"]=json!(v.map(f64::from));
        }
        keys.push(key);
    }
    if values.next().is_some()||linear.is_some_and(|(mut time,mut values)|time.next().is_some()||values.next().is_some()){
        return Err("E_EXPORT: extra conventional rigid rotation or translation values".into());
    }
    reserve(b,vertices,192)?;b.reserve(3072)?;
    Ok(json!({"schema":if spatial{rigid::CANDIDATE}else{CANDIDATE},"component":name,"property":"rotation","interpolation":"LINEAR",
        "translation":translation.map(f64::from),"localPositions":local,"keys":keys}))
}

pub(super) fn encode(source:&Value,harmonic:&Value,signed:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Vec<u8>,Value)>{
    if signed.is_null(){return Err(unavailable("exact rotor motion requires a separately signed conventional approximation policy"));}
    let candidate=match proof::build_export(&source["timeline"],signed,b,c){
        Ok(v)=>v,
        Err(e) if e.to_string().starts_with("E_UNIDENTIFIED:")=>return Err(unavailable("no exact binary32 hold schedule or key subdivision satisfies the signed rotor bounds")),
        Err(e)=>return Err(e),
    };
    let name=candidate["component"].as_str().ok_or("E_BINDING: actual conventional rotor owner")?;
    let maximum=usize::try_from(signed["maximumKeys"].as_u64().ok_or("E_LIMIT: signed conventional rotor key extent")?)?;
    let lowered=carrier(source,&candidate,b,c)?;
    let (bytes,mut observation)=super::glb_with_material_policy(&lowered,harmonic,b,c)?;
    let admitted=b.with_live_scope(|b|{
        let decoded=decoded_candidate(source,&bytes,name,maximum,b,c)?;
        proof::observe_export(&source["timeline"],signed,&decoded,b,c)
    })?;
    let retention=crate::native_program::value_bytes(&admitted,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(retention.checked_add(1024).ok_or("E_LIMIT: final parsed rotor evidence")?)?;
    observation["rotorConventionalObservation"]=admitted;
    observation["rotorConventionalObservation"]["glbBytesVerified"]=json!(true);
    observation["rotorConventionalObservation"]["completeOriginalComponentRosterVerified"]=json!(true);
    observation["rotorConventionalObservation"]["conventionalCarrierSkinDecoded"]=json!("single pivot; unit influences; identity inverse bind");
    Ok((bytes,observation))
}

pub(super) fn encode_spatial(source:&Value,harmonic:&Value,signed:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Vec<u8>,Value)>{
    if signed.is_null(){return Err(unavailable("exact spatial motion requires a separately signed conventional approximation policy"));}
    if has_rotor(source){return Err(unavailable("mixed spatial and anchored rotor carriers are not independently qualified"));}
    let plan=match rigid::build(&source["timeline"],signed,b,c){
        Ok(v)=>v,
        Err(e) if e.to_string().starts_with("E_UNIDENTIFIED:")=>return Err(unavailable("exact unretimed binary32 pressure holds or adaptive rigid-key bounds could not be qualified")),
        Err(e)=>return Err(e),
    };
    let id=plan["component"].as_str().ok_or("E_BINDING: actual conventional spatial rigid owner")?;
    let maximum=usize::try_from(signed["maximumKeys"].as_u64().ok_or("E_LIMIT: signed conventional spatial key extent")?)?;
    let lowered=pack_carrier(source,&plan,true,b,c)?;
    let (bytes,mut metadata)=super::glb_with_material_policy(&lowered,harmonic,b,c)?;
    let decoded=b.with_live_scope(|b|{
        let actual=decode_carrier(source,&bytes,id,maximum,true,b,c)?;
        rigid::witness(&source["timeline"],signed,&actual,b,c)
    })?;
    let retained=crate::native_program::value_bytes(&decoded,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(retained.checked_add(1024).ok_or("E_LIMIT: retained decoded conventional spatial rigid observation")?)?;
    metadata["spatialRigidConventionalObservation"]=decoded;
    metadata["spatialRigidConventionalObservation"]["glbBytesVerified"]=json!(true);
    metadata["spatialRigidConventionalObservation"]["completeOriginalComponentRosterVerified"]=json!(true);
    metadata["spatialRigidConventionalObservation"]["decodedCarrier"]=json!("one unit-weight rigid joint, identity bind, standard binary32 translation and quaternion tracks");
    Ok((bytes,metadata))
}

#[cfg(test)]
mod fixtures{
    use super::*;
    fn scene()->Value{
        let mut timeline=crate::owned_mechanics::rotor_glb_keys::fixtures::original();
        let angle=timeline["closure"]["conservation"]["frames"][0]["immersedParticle"]["angularPositionRadians"].as_f64().unwrap();
        let rotor=[[1.,0.25,0.],[0.,0.25,0.],[0.,0.25,1.]];
        let water=[[0.,1.,0.],[1.,1.,0.],[0.,1.,1.]];
        let closed=[[angle.cos(),0.25,-angle.sin()],[0.,0.25,0.],[angle.sin(),0.25,angle.cos()]];
        let mut bindings=Vec::new();
        for name in ["rotor","liquid"]{
            for i in 0..3{for axis in 0..3{
                bindings.push(json!({"kind":"component","id":name,"vertex":i,"axis":axis,"unit":"m","frame":"world"}));
            }}
        }
        let flatten=|body:[[f64;3];3]|body.into_iter().chain(water).flatten().collect::<Vec<_>>();
        timeline["coordinatePath"]["bindings"]=json!(bindings);
        timeline["coordinatePath"]["states"]=json!([{"coordinates":flatten(rotor),"velocity":vec![0.;18]},
            {"coordinates":flatten(closed),"velocity":vec![0.;18]}]);
        timeline["channels"]=json!([]);timeline["cloth"]=json!([]);
        json!({"matrixConvention":"row-major","skinConvention":"world-joint-times-inverse-bind","componentCoordinates":"bind-world",
            "joints":[],"inverse_bind_matrices":[],"materials":[],
            "components":[{"id":"rotor","vertices":rotor,"triangles":[[0,1,2]]},
                {"id":"liquid","vertices":water,"triangles":[[0,1,2]]}],"timeline":timeline})
    }
    fn policy()->Value{
        json!({"schema":"asterion.authorized-conventional-immersed-rotor-approximation/1","maximumPositionErrorMetres":0.02,
            "maximumAngleErrorRadians":0.02,"maximumAngularSpeedErrorRadiansPerSecond":0.08,
            "maximumVertexSpeedErrorMetresPerSecond":0.09,"maximumKeys":128})
    }
    #[test]
    fn conventional_full_scene_reopens_actual_rotor_keys_and_rejects_mutated_accessor(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let source=scene();let signed=policy();
        assert!(encode(&source,&Value::Null,&Value::Null,&mut b,&c).is_err());
        let (bytes,witness)=encode(&source,&Value::Null,&signed,&mut b,&c).unwrap();
        let p=&witness["rotorConventionalObservation"];
        assert_eq!(p["glbBytesVerified"],true);
        assert_eq!(p["completeOriginalComponentRosterVerified"],true);
        assert_eq!(p["exactAnalyticEquivalence"],false);
        assert_eq!(gltf::Gltf::from_slice(&bytes).unwrap().meshes().count(),2);
        // Corrupt an actual binary quaternion component, without altering
        // the candidate JSON, source declaration, clocks, topology or the
        // independent signed tolerances.
        let glb=gltf::Gltf::from_slice(&bytes).unwrap();
        let channel=glb.animations().next().unwrap().channels().find(|c|c.target().node().name()==Some(CARRIER)).unwrap();
        let output=channel.sampler().output();let view=output.view().unwrap();
        let binary_start=bytes.len()-glb.blob.as_ref().unwrap().len();
        let at=binary_start+view.offset()+output.offset()+16+8;
        let mut changed=bytes.clone();changed[at..at+4].copy_from_slice(&0.125_f32.to_le_bytes());
        let actual=decoded_candidate(&source,&changed,"rotor",128,&mut b,&c).unwrap();
        assert!(proof::observe_export(&source["timeline"],&signed,&actual,&mut b,&c).is_err());

        let mut additional=source;
        additional["components"].as_array_mut().unwrap().push(json!({"id":"omitted-source",
            "vertices":[[0.,2.,0.],[1.,2.,0.],[0.,2.,1.]],"triangles":[[0,1,2]]}));
        assert!(decoded_candidate(&additional,&bytes,"rotor",128,&mut b,&c).is_err());
    }
}

#[cfg(test)]
mod spatial_fixtures{
    use super::*;
    fn fixture()->Value{
        let a=json!({"numerator":0,"denominator":1});let z=json!({"numerator":1,"denominator":1});
        let clock=json!({"start":a,"end":z,"units":"s"});
        let centre=[0.,0.25,0.];
        let world=[[1.,0.25,0.],[0.,0.25,1.],[0.,1.25,0.]];
        let water=[[0.,2.,0.],[1.,2.,0.],[0.,2.,1.]];
        let chart=(0.0625+0.125)/(1.-0.0625*0.125);
        let phase=|shift,linear,q,omega|json!({"displacementWorldMetres":[shift,0.,0.],
            "velocityWorldMetresPerSecond":[linear,0.,0.],"unitQuaternionChart":[0.,q,0.],
            "angularVelocityWorldRadiansPerSecond":[0.,omega,0.]});
        let window=json!({"schema":"asterion.native-spatial-rigid-replay-window/1",
            "scope":"actual-pose-and-rates-of-solved-pressure-holds; body-sphere-hydraulic-clearance; no curved-pair-collision-claim",
            "clock":clock,"model":{"schema":"asterion.native-spatial-rigid-replay-model/1","component":"body",
                "originalCentreOfMassMetres":centre,"verifiedSolidSphereRadiusMetres":1.00000001,
                "maximumRigidProjectionErrorMetres":1e-10,"maximumTranslationResidualMetres":1e-10,
                "maximumQuaternionChartResidual":1e-10},"holds":[
                {"rangeSeconds":[0.,0.5],"integratedHalfStepSeconds":0.5,"initial":phase(0.,0.,0.,0.),"terminal":phase(0.125,0.5,0.0625,0.5)},
                {"rangeSeconds":[0.5,1.],"integratedHalfStepSeconds":0.5,"initial":phase(0.125,0.5,0.0625,0.5),"terminal":phase(0.375,0.5,chart,0.5)}
            ]});
        let mut bindings=Vec::new();
        for id in ["body","liquid"]{for i in 0..3{for axis in 0..3{
            bindings.push(json!({"id":id,"kind":"component","vertex":i,"axis":axis,"frame":"world","unit":"m"}));
        }}}
        let end=world.map(|p|{
            let d=1.+chart*chart;let co=(1.-chart*chart)/d;let si=2.*chart/d;
            [0.375+co*p[0]+si*p[2],p[1],-si*p[0]+co*p[2]]
        });
        let state=|p:[[f64;3];3]|json!({"coordinates":p.into_iter().chain(water).flatten().collect::<Vec<_>>(),"velocity":vec![0.;18]});
        json!({"matrixConvention":"row-major","skinConvention":"world-joint-times-inverse-bind","componentCoordinates":"bind-world",
            "components":[{"id":"body","vertices":world,"triangles":[[0,1,2]]},{"id":"liquid","vertices":water,"triangles":[[0,1,2]]}],
            "joints":[],"inverse_bind_matrices":[],"materials":[],
            "timeline":{"times":[a,z],"duration":z,"periodic":false,"channels":[],"cloth":[],
                "coordinateProofBinding":{"complete":true,"coversWholeTrajectory":true,"nativeSpatialRigidReplayWindows":1},
                "closure":{"conservation":{"frames":[{"time":z,"spatialRigidWindow":window}]}},
                "coordinatePath":{"schema":"asterion.mechanical-coordinate-trajectory/1","interpolation":"linear",
                    "states":[state(world),state(end)],"bindings":bindings,
                    "segments":[{"startTime":0.,"dt":1.,"sourceClock":clock,"spatialRigidWindow":window}]}}})
    }
    fn policy()->Value{
        json!({"schema":"asterion.authorized-conventional-spatial-rigid-approximation/1",
            "maximumPositionErrorMetres":0.025,"maximumAngleErrorRadians":0.02,"maximumKeys":256})
    }
    #[test]
    fn spatial_glb_keeps_the_actual_moving_camera_lens_with_its_independent_rigid_carrier()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<30,1<<30);
        let mut scene=fixture();
        let time=|n,d|json!({"numerator":n,"denominator":d});
        scene["explicitNativeViewCamera"]=json!({"width":160,"height":100,"camera":{
            "position":[0.,0.,3.],"target":[0.,0.,0.],"up":[0.,1.,0.],
            "projection":"perspective","verticalFovDegrees":52.,"near":0.1,"far":100.},
            "dolly":{"schema":"asterion.native-camera-transform-track/1","interpolation":"step",
                "times":[time(0,1),time(1,2),time(1,1)],"positions":[[0.,0.,3.],[1.,0.,3.],[2.,0.,3.]],
                "orientations":[[0.,0.,0.,1.],[0.,0.,0.,1.],[0.,0.,0.,1.]],
                "verticalFovDegrees":[52.,48.,40.]}});
        let (bytes,evidence)=encode_spatial(&scene,&Value::Null,&policy(),&mut b,&c)?;
        let proof=&evidence["spatialRigidConventionalObservation"];
        assert_eq!(proof["glbBytesVerified"],true);
        assert_eq!(evidence["productionCameraObservation"]["actualStandardPerspectiveFieldChannel"],true);
        let actual=super::super::direct_light_glb::document(&bytes,&mut b,&c)?;
        let lens=super::super::view_camera_glb::read_scene_camera(&actual,&bytes,0,&c)?.unwrap();
        assert_eq!(lens["decodedPerspectiveFieldKeysRadians"].as_array().unwrap().len(),3);
        let reopened=decode_carrier(&scene,&bytes,"body",256,true,&mut b,&c)?;
        assert!(reopened["keys"].as_array().unwrap().len()>3);
        let mut wrong=actual.clone();
        let lane=wrong["animations"][0]["channels"].as_array_mut().unwrap().iter_mut().find(|row|
            row["target"]["extensions"]["KHR_animation_pointer"]["pointer"]=="/cameras/0/perspective/yfov").unwrap();
        lane["target"]["extensions"]["KHR_animation_pointer"]["pointer"]=json!("/cameras/0/perspective/near");
        assert!(super::super::view_camera_glb::read_scene_camera(&wrong,&bytes,0,&c).is_err());
        Ok(())
    }

    #[test]
    fn spatial_glb_reopens_both_standard_transform_accessors_and_preserves_other_geometry(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<29);
        let scene=fixture();let signed=policy();
        assert!(encode_spatial(&scene,&Value::Null,&Value::Null,&mut b,&c).is_err());
        let (binary,evidence)=encode_spatial(&scene,&Value::Null,&signed,&mut b,&c).unwrap();
        let proof=&evidence["spatialRigidConventionalObservation"];
        assert_eq!(proof["glbBytesVerified"],true);
        assert_eq!(proof["exactNativeEquivalenceClaimed"],false);
        assert!(proof["actualDecodedKeys"].as_u64().unwrap()>3);
        let glb=gltf::Gltf::from_slice(&binary).unwrap();
        assert_eq!(glb.meshes().count(),2);
        let clip=glb.animations().next().unwrap();
        let translation=clip.channels().find(|c|c.target().node().name()==Some(SPATIAL_CARRIER)&&
            c.target().property()==gltf::animation::Property::Translation).unwrap();
        let output=translation.sampler().output();let view=output.view().unwrap();
        let begin=binary.len()-glb.blob.as_ref().unwrap().len()+view.offset()+output.offset();
        let mut changed=binary.clone();
        changed[begin+12..begin+16].copy_from_slice(&3_f32.to_le_bytes());
        let decoded=decode_carrier(&scene,&changed,"body",256,true,&mut b,&c).unwrap();
        assert!(rigid::witness(&scene["timeline"],&signed,&decoded,&mut b,&c).is_err());
        let mut corrupted=scene.clone();
        corrupted["timeline"]["closure"]["conservation"]["frames"][0]["spatialRigidWindow"]["holds"][0]["terminal"]
            ["angularVelocityWorldRadiansPerSecond"]=json!([1.,0.,0.]);
        assert!(encode_spatial(&corrupted,&Value::Null,&signed,&mut b,&c).is_err());
        let mut tight=signed;
        tight["maximumKeys"]=json!(2);
        assert!(encode_spatial(&scene,&Value::Null,&tight,&mut b,&c).unwrap_err().is::<mechanical_glb::Unavailable>());
    }
}
