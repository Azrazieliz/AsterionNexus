//! Future native viewer contract tests. Intentionally unexecuted in the
//! implementation-only phase; these are geometry/media assertions, not a
//! substitute for the full qualitative derivative/UX acceptance programme.
use asterion_store::{scene_asset::{rasterize_native_scene,NativeAsset,NativeAssetCache,NativeMode,NativeView,RenderBudget},scene::{gesture,Hit},Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

fn square()->Value{json!({"vertices":[[-1.0,-1.0,0.0],[1.0,-1.0,0.0],[1.0,1.0,0.0],[-1.0,1.0,0.0]],
    "faces":[[0,1,2],[0,2,3]],"normals":[[0.0,0.0,1.0],[0.0,0.0,1.0],[0.0,0.0,1.0],[0.0,0.0,1.0]],
    "uvs":[[0.0,0.0],[1.0,0.0],[1.0,1.0],[0.0,1.0]],"material":{"baseColor":[0.8,0.2,0.1,1.0],"unlit":true},
    "semanticBindings":[{"node":0,"primitive":0,"target":"feature:surface","label":"Authored surface"}]})}
fn camera()->NativeView{let mut view=NativeView::default();view.yaw=0.;view.pitch=0.;view}

fn production_view()->Value{json!({"camera":{"projection":"perspective","position":[0,0,2],"target":[0,0,0],"up":[0,1,0],"near":0.1,"far":20,"verticalFovDegrees":60},
    "lighting":{"ambient":[0,0,0],"directional":[{"direction":[0,0,1],"radiance":[2,0,0]}],"exposure":1,"toneMap":"aces"},"background":[0,0,0,0],"loopAnimation":false})}
#[test]
fn independent_scene_projection_uses_explicit_camera_lights_depth_and_source_face_ids()->Result<()>{
    let c=AtomicBool::new(false);let budget=RenderBudget::default();let mut mesh=square();mesh["material"]["unlit"]=json!(false);let original=mesh.clone();let settings=production_view();
    let resolve=|_:&str,_:usize,_:&AtomicBool|->Result<Vec<u8>>{Err("unexpected texture dependency".into())};
    let frame=rasterize_native_scene(&mesh,&settings,64,64,&budget,&resolve,&c)?;let center=32*64+32;
    assert!((frame.depth[center]-2.).abs()<1e-5);assert_ne!(frame.face_ids[center],u32::MAX);assert!(frame.rgba[center*4]>frame.rgba[center*4+2]);
    assert_eq!(frame.rgba[3],0);assert_eq!(frame.depth[0],f32::INFINITY);assert_eq!(frame.face_ids[0],u32::MAX);assert_eq!(mesh,original);
    let mut blue=settings.clone();blue["lighting"]["directional"][0]["radiance"]=json!([0,0,2]);
    let changed=rasterize_native_scene(&mesh,&blue,64,64,&budget,&resolve,&c)?;assert!(changed.rgba[center*4+2]>changed.rgba[center*4]);
    assert_eq!(changed.depth,frame.depth);assert_eq!(changed.face_ids,frame.face_ids);
    let mut small=budget.clone();small.fragment_work=100;assert!(rasterize_native_scene(&mesh,&settings,64,64,&small,&resolve,&c).is_err());
    let mut unsupported=settings.clone();unsupported["lighting"]["shadows"]=json!(true);assert!(rasterize_native_scene(&mesh,&unsupported,64,64,&budget,&resolve,&c).is_err());Ok(())
}
#[test]
fn camera_near_clipping_retains_visible_native_triangle_and_orthographic_depth()->Result<()>{
    let c=AtomicBool::new(false);let budget=RenderBudget::default();let mut mesh=square();mesh["vertices"][2]=json!([0,1,2.2]);mesh["material"]["doubleSided"]=json!(true);
    let asset=NativeAsset::from_mesh(&mesh,json!({}),&budget,&c)?;let mut settings=production_view();settings["camera"]["near"]=json!(0.5);
    let view=NativeView::from_value(&settings)?;let frame=asset.render(64,64,&view,&budget,&c)?;
    assert!(frame.face_ids().iter().any(|id|*id!=u32::MAX));
    assert!(frame.depth().iter().filter(|depth|depth.is_finite()).all(|depth|*depth>=0.5-1e-5));
    if let Some(at)=frame.face_ids().iter().position(|id|*id!=u32::MAX){assert!(!asset.pick(&frame,at as u32%64,at as u32/64,&c)?["selection"].is_null());}
    settings["camera"]["projection"]=json!("orthographic");settings["camera"]["height"]=json!(3);
    let asset=NativeAsset::from_mesh(&square(),json!({}),&budget,&c)?;let frame=asset.render(64,64,&NativeView::from_value(&settings)?,&budget,&c)?;
    assert!((frame.depth()[32*64+32]-2.).abs()<1e-5);assert!(asset.pick(&frame,32,32,&c)?["selection"]["point"][2].as_f64().ok_or("point")?.abs()<1e-5);Ok(())
}

#[test]
fn explicit_native_surface_uv_and_picking_share_actual_topology()->Result<()>{
    let c=AtomicBool::new(false);let budget=RenderBudget::default();let source=square();
    let asset=NativeAsset::from_mesh(&source,json!({"address":"mesh:source","revision":"pin"}),&budget,&c)?;
    let view=camera();let rendered=asset.render(256,256,&view,&budget,&c)?;
    let selected=asset.pick(&rendered,128,128,&c)?;
    assert!(!selected["selection"].is_null());assert_eq!(selected["selection"]["semanticBindings"][0]["target"],"feature:surface");
    assert_eq!(selected["selection"]["indices"].as_array().map(Vec::len),Some(3));
    assert!(selected["selection"]["point"][2].as_f64().ok_or("point")?.abs()<1e-6);
    let mut uv=view.clone();uv.mode=NativeMode::Uv;let mapped=asset.render(256,256,&uv,&budget,&c)?;
    let selected=asset.pick(&mapped,128,128,&c)?;let u=selected["selection"]["uvSets"]["0"][0].as_f64().ok_or("UV")?;
    assert!((u-0.502_232).abs()<0.01);assert_eq!(source,square());
    let mut unavailable=uv;unavailable.uv_set=2;assert!(asset.render(256,256,&unavailable,&budget,&c).is_err());Ok(())
}
#[test]
fn exact_cross_section_and_isolation_do_not_edit_the_asset()->Result<()>{
    let c=AtomicBool::new(false);let budget=RenderBudget::default();let asset=NativeAsset::from_mesh(&square(),json!({}),&budget,&c)?;
    let mut view=camera();view.mode=NativeMode::CrossSection;view.section_axis=0;view.section_position=0.25;
    let clipped=asset.render(256,256,&view,&budget,&c)?;
    assert!(asset.pick(&clipped,160,128,&c)?["selection"].is_null());
    view.mode=NativeMode::Surface;let restored=asset.render(256,256,&view,&budget,&c)?;
    assert!(!asset.pick(&restored,160,128,&c)?["selection"].is_null());
    view.isolation.push((99,None));assert!(asset.render(256,256,&view,&budget,&c).is_err());Ok(())
}
#[test]
fn geometry_resource_limits_and_cancellation_remain_explicit()->Result<()>{
    let c=AtomicBool::new(false);let mut budget=RenderBudget::default();budget.vertices=3;
    assert!(NativeAsset::from_mesh(&square(),json!({}),&budget,&c).is_err());
    let mut bad=square();bad["faces"][0][1]=json!(100);assert!(NativeAsset::from_mesh(&bad,json!({}),&RenderBudget::default(),&c).is_err());
    let cancel=AtomicBool::new(true);assert!(NativeAsset::from_mesh(&square(),json!({}),&RenderBudget::default(),&cancel).is_err());Ok(())
}
#[test]
fn native_cache_retention_includes_geometry_metadata_and_all_real_frame_buffers()->Result<()>{
    let c=AtomicBool::new(false);let budget=RenderBudget::default();let mut cache=NativeAssetCache::default();let empty=cache.resident_bytes()?;
    let asset=cache.load_mesh("actual-native-square",&square(),json!({"title":"retained origin"}),&budget,&c)?;let loaded=cache.resident_bytes()?;assert!(loaded>empty);
    let frame=cache.frame("actual-native-square",&asset,64,64,&camera(),&budget,&c)?;
    assert!(cache.resident_bytes()? >= loaded+frame.rgba().len()as u64+frame.depth().len()as u64*4+frame.face_ids().len()as u64*4);
    cache.clear();assert_eq!(cache.resident_bytes()?,empty);Ok(())
}
#[test]
fn native_skin_keeps_every_sparse_influence_after_four_slot_grouping()->Result<()>{
    let c=AtomicBool::new(false);let budget=RenderBudget::default();let mut component=square();component["id"]=json!("surface");
    component["weights"]=json!(vec![vec![0.1,0.1,0.1,0.1,0.6];4]);component["joint_indices"]=json!(vec![vec![0,1,2,3,4];4]);
    let identity=json!([[1.0,0.0,0.0,0.0],[0.0,1.0,0.0,0.0],[0.0,0.0,1.0,0.0],[0.0,0.0,0.0,1.0]]);
    let source=json!({"components":[component],"joints":[{"id":"j0","parent":null},{"id":"j1","parent":null},{"id":"j2","parent":null},{"id":"j3","parent":null},
        {"id":"j4","parent":null,"translation":[0.5,0.0,0.0]}],"inverse_bind_matrices":vec![identity;5]});
    let before=source.clone();let asset=NativeAsset::from_mesh(&source,json!({}),&budget,&c)?;let frame=asset.render(256,256,&camera(),&budget,&c)?;
    let hit=asset.pick(&frame,128,128,&c)?;let positions=hit["selection"]["positions"].as_array().ok_or("actual skinned hit")?;
    for(index,position)in positions.iter().enumerate(){let vertex=hit["selection"]["indices"][index].as_u64().ok_or("source index")?as usize;
        assert!((position[0].as_f64().ok_or("posed x")?-source["components"][0]["vertices"][vertex][0].as_f64().ok_or("source x")?-0.3).abs()<1e-5);}
    assert_eq!(source,before);let mut invalid=source;invalid["components"][0]["weights"][0][4]=json!(0.7);
    assert!(NativeAsset::from_mesh(&invalid,json!({}),&budget,&c).is_err());Ok(())
}
#[test]
fn original_gltf_material_images_and_texture_transforms_remain_operative_on_world_geometry()->Result<()>{
    use sha2::{Digest,Sha256};
    let c=AtomicBool::new(false);let budget=RenderBudget::default();let mut component=square();component["id"]=json!("posed-source");
    component["material"]=json!(0);component["texcoords"]=json!({"17":component["uvs"]});component.as_object_mut().ok_or("component")?.remove("uvs");
    component["space"]=json!("world");component["deformation"]=json!("final");component["weights"]=json!([]);component["joint_indices"]=json!([]);
    component["morphTargets"]=json!([{"positions":vec![[10.0,0.0,0.0];4]}]);component["morphWeights"]=json!([1.0]);
    component["colors"]=json!({"0":vec![[1.0,1.0,1.0,1.0];4],"3":vec![[0.0,0.0,1.0,1.0];4]});
    let pixels=image::RgbaImage::from_raw(2,1,vec![255,0,0,255,0,255,0,255]).ok_or("pixels")?;let mut encoded=std::io::Cursor::new(Vec::new());
    image::DynamicImage::ImageRgba8(pixels).write_to(&mut encoded,image::ImageFormat::Png)?;let bytes=encoded.into_inner();let hash=format!("{:x}",Sha256::digest(&bytes));
    let original=json!({"pbrMetallicRoughness":{"baseColorTexture":{"index":0,"texCoord":17,
        "extensions":{"KHR_texture_transform":{"offset":[0.75,0.5],"scale":[0.0,0.0]}}}},"extensions":{"KHR_materials_unlit":{}}});
    let source=json!({"components":[component],"materials":[{"gltf":original,"source":{"material":0}}],"joints":[],"inverse_bind_matrices":[],
        "sourceGltf":{"document":{"asset":{"version":"2.0"},"materials":[original],"textures":[{"source":0,"sampler":0}],
            "samplers":[{"magFilter":9728,"minFilter":9728,"wrapS":33071,"wrapT":33071}]},
            "images":[{"index":0,"mime":"image/png","state":"materialized","sha256":hash,"bytes":{"nativeBytes":bytes}}]}});
    let unchanged=source.clone();let asset=NativeAsset::from_mesh(&source,json!({}),&budget,&c)?;let frame=asset.render(128,128,&camera(),&budget,&c)?;
    assert_eq!(&frame.rgba()[(64*128+64)*4..(64*128+64)*4+4],&[0,255,0,255]);assert!(!asset.pick(&frame,64,64,&c)?["selection"].is_null());assert_eq!(source,unchanged);
    let mut missing=source.clone();missing["sourceGltf"]["images"][0]["state"]=json!("external-dependency-not-acquired");assert!(NativeAsset::from_mesh(&missing,json!({}),&budget,&c).is_err());
    let mut altered=source.clone();altered["sourceGltf"]["images"][0]["sha256"]=json!("00".repeat(32));assert!(NativeAsset::from_mesh(&altered,json!({}),&budget,&c).is_err());
    let mut unsupported=source;unsupported["materials"][0]["gltf"]["extensions"]["KHR_materials_clearcoat"]=json!({"clearcoatFactor":1.0});
    unsupported["sourceGltf"]["document"]["materials"][0]=unsupported["materials"][0]["gltf"].clone();assert!(NativeAsset::from_mesh(&unsupported,json!({}),&budget,&c).is_err());Ok(())
}
#[test]
fn raw_glb_preserves_texture_transform_uv_override_and_original_material_extensions()->Result<()>{
    let c=AtomicBool::new(false);let budget=RenderBudget::default();let source=square();let mut bin=Vec::new();
    for row in source["vertices"].as_array().ok_or("vertices")?{for n in row.as_array().ok_or("vertex")?{bin.extend((n.as_f64().ok_or("coordinate")?as f32).to_le_bytes());}}
    for row in source["uvs"].as_array().ok_or("uvs")?{for n in row.as_array().ok_or("uv")?{bin.extend((n.as_f64().ok_or("uv coordinate")?as f32).to_le_bytes());}}
    for index in [0u16,1,2,0,2,3]{bin.extend(index.to_le_bytes());}
    let image=image::RgbaImage::from_raw(2,1,vec![255,0,0,255,0,255,0,255]).ok_or("pixels")?;let mut image_bytes=std::io::Cursor::new(Vec::new());
    image::DynamicImage::ImageRgba8(image).write_to(&mut image_bytes,image::ImageFormat::Png)?;let image_bytes=image_bytes.into_inner();
    let image_offset=bin.len();bin.extend(&image_bytes);let byte_length=bin.len();while bin.len()%4!=0{bin.push(0);}
    let transform=json!({"offset":[0.75,0.5],"scale":[0,0],"rotation":0,"texCoord":17});
    let document=json!({"asset":{"version":"2.0"},"extensionsUsed":["KHR_texture_transform","KHR_materials_unlit","KHR_materials_emissive_strength"],
        "buffers":[{"byteLength":byte_length}],"bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":48},{"buffer":0,"byteOffset":48,"byteLength":32},
            {"buffer":0,"byteOffset":80,"byteLength":12},{"buffer":0,"byteOffset":image_offset,"byteLength":image_bytes.len()}],
        "accessors":[{"bufferView":0,"componentType":5126,"count":4,"type":"VEC3","min":[-1,-1,0],"max":[1,1,0]},
            {"bufferView":1,"componentType":5126,"count":4,"type":"VEC2"},{"bufferView":2,"componentType":5123,"count":6,"type":"SCALAR"}],
        "images":[{"bufferView":3,"mimeType":"image/png"}],"samplers":[{"magFilter":9728,"minFilter":9728,"wrapS":33071,"wrapT":33071}],"textures":[{"sampler":0,"source":0}],
        "materials":[{"pbrMetallicRoughness":{"baseColorTexture":{"index":0,"extensions":{"KHR_texture_transform":transform}}},
            "normalTexture":{"index":0,"scale":-1,"extensions":{"KHR_texture_transform":transform}},
            "occlusionTexture":{"index":0,"extensions":{"KHR_texture_transform":transform}},"extensions":{"KHR_materials_unlit":{},"KHR_materials_emissive_strength":{"emissiveStrength":2}}}],
        "meshes":[{"primitives":[{"attributes":{"POSITION":0,"TEXCOORD_17":1},"indices":2,"material":0}]}],"nodes":[{"mesh":0}],"scenes":[{"nodes":[0]}],"scene":0});
    let mut json=serde_json::to_vec(&document)?;while json.len()%4!=0{json.push(b' ');}
    let mut raw=b"glTF".to_vec();raw.extend(2u32.to_le_bytes());raw.extend(u32::try_from(12+8+json.len()+8+bin.len())?.to_le_bytes());
    raw.extend(u32::try_from(json.len())?.to_le_bytes());raw.extend(b"JSON");raw.extend(json);raw.extend(u32::try_from(bin.len())?.to_le_bytes());raw.extend(b"BIN\0");raw.extend(bin);
    let asset=NativeAsset::load(&raw,&json!({}),json!({}),&budget,&c)?;assert_eq!(asset.describe()["renderSupported"],true);
    assert_eq!(asset.describe()["materials"][0]["normalTexture"]["extensions"]["KHR_texture_transform"],transform);
    let frame=asset.render(128,128,&camera(),&budget,&c)?;assert_eq!(&frame.rgba()[(64*128+64)*4..(64*128+64)*4+4],&[0,255,0,255]);
    let mut denied=budget;denied.decoded_bytes=4096;assert!(NativeAsset::load(&raw,&json!({}),json!({}),&denied,&c).is_err());Ok(())
}
#[test]
fn transparent_native_surfaces_composite_real_layers_and_pick_the_visible_front()->Result<()>{
    let c=AtomicBool::new(false);let budget=RenderBudget::default();let mut back=square();let mut front=square();
    back["node"]=json!(0);back["material"]["baseColor"]=json!([0.0,0.0,1.0,1.0]);
    front["node"]=json!(1);front["material"]["baseColor"]=json!([1.0,0.0,0.0,0.5]);
    for point in front["vertices"].as_array_mut().ok_or("vertices")?{point[2]=json!(0.1);}
    let source=json!({"parts":[back,front],"semanticBindings":[{"node":1,"primitive":0,"target":"feature:front"}]});
    let asset=NativeAsset::from_mesh(&source,json!({}),&budget,&c)?;let frame=asset.render(256,256,&camera(),&budget,&c)?;
    let pixel=&frame.rgba()[(128*256+128)*4..(128*256+128)*4+4];
    assert!(pixel[0]>150&&pixel[2]>150&&pixel[1]<10);assert_eq!(asset.pick(&frame,128,128,&c)?["selection"]["node"],1);Ok(())
}
#[test]
fn native_exploration_gestures_never_become_manual_geometry_edits(){
    let hits=vec![Hit{rect:[10.,20.,200.,200.],action:json!({"method":"scenePick","object":"mesh","expected":"pin","width":200,"height":200,
        "orbit":true,"view":{"yaw":0.0,"pitch":0.0}})}];
    let orbit=gesture(&hits,[50.,60.],[100.,80.]).expect("orbit");assert_eq!(orbit["method"],"viewOrbit");assert_eq!(orbit["expected"],"pin");
    let pick=gesture(&hits,[50.,60.],[50.,60.]).expect("pick");assert_eq!(pick["method"],"scenePick");assert_eq!(pick["x"],40);assert_eq!(pick["y"],40);
    let timeline=vec![Hit{rect:[10.,20.,100.,20.],action:json!({"method":"mediaScrub","object":"clip","expected":"pin","durationMs":1250})}];
    let seek=gesture(&timeline,[10.,25.],[60.,25.]).expect("seek");assert_eq!(seek["method"],"mediaSeek");assert_eq!(seek["milliseconds"],625);
    let image=vec![Hit{rect:[20.,40.,200.,200.],action:json!({"method":"imagePick","object":"illustration","expected":"pin","inputScale":[2.0,2.0],
        "pan":true,"imagePanX":5.0,"imagePanY":-3.0})}];
    let pan=gesture(&image,[40.,60.],[80.,100.]).expect("image pan");assert_eq!(pan["method"],"viewImage");assert_eq!(pan["imagePanX"],25.0);assert_eq!(pan["imagePanY"],17.0);
}
#[test]
fn native_layer_projection_keeps_actual_geometry_and_alpha()->Result<()>{
    let source=json!({"width":8,"height":8,"layers":[{"regions":[{"points":[[0,0],[4,0],[4,8],[0,8]],"fill":"#ff000080"}]}]});
    let cancel=AtomicBool::new(false);
    let unavailable=|_:&str,_:usize,_:&AtomicBool|->Result<Vec<u8>>{Err("undeclared resource".into())};
    let image=asterion_store::neutral_view::rasterize_illustration(&source,None,&unavailable,&cancel)?;
    assert_eq!(image.dimensions(),(8,8));assert_eq!(image.get_pixel(1,4).0,[255,0,0,128]);assert_eq!(image.get_pixel(6,4).0,[0,0,0,0]);
    assert!(asterion_store::neutral_view::rasterize_illustration(&source,None,&unavailable,&AtomicBool::new(true)).is_err());
    let projected=asterion_store::neutral_view::rasterize_illustration(&source,Some([16,16]),&unavailable,&cancel)?;assert_eq!(projected.dimensions(),(16,16));
    assert_eq!(source["width"],8);assert_eq!(source["layers"][0]["regions"][0]["points"][1],json!([4,0]));Ok(())
}
#[test]
fn owned_components_materials_and_joint_state_are_consumed_without_interchange_conversion()->Result<()>{
    let cancel=AtomicBool::new(false);let budget=RenderBudget::default();let mut component=square();
    component["id"]=json!("surface");component["uv"]=component["uvs"].clone();component["material"]=json!(0);
    component["weights"]=json!(vec![[1.0,0.0,0.0,0.0];4]);component["joint_indices"]=json!(vec![[0,0,0,0];4]);
    let source=json!({"components":[component],"materials":[{"id":"paint","base_color":[1.0,1.0,1.0,1.0],"unlit":true,"texture_rgba":[[[0.0,1.0,0.0,1.0]]]}],
        "joints":[{"id":"joint","parent":null,"translation":[0.25,0.0,0.0]}],
        "inverse_bind_matrices":[[[1.0,0.0,0.0,0.0],[0.0,1.0,0.0,0.0],[0.0,0.0,1.0,0.0],[0.0,0.0,0.0,1.0]]],
        "semanticBindings":[{"component":"surface","target":"feature:surface"}]});
    let asset=NativeAsset::from_mesh(&source,json!({}),&budget,&cancel)?;assert_eq!(asset.describe()["animation"]["skins"],1);
    let frame=asset.render(256,256,&camera(),&budget,&cancel)?;let pixel=&frame.rgba()[(128*256+128)*4..(128*256+128)*4+4];
    assert_eq!(pixel,[0,255,0,255]);let picked=asset.pick(&frame,128,128,&cancel)?;
    let positions=&picked["selection"]["positions"];let indices=&picked["selection"]["indices"];
    for(index,position)in positions.as_array().ok_or("native positions")?.iter().enumerate(){let vertex=indices[index].as_u64().ok_or("native index")?as usize;
        assert!((position[0].as_f64().ok_or("x")?-source["components"][0]["vertices"][vertex][0].as_f64().ok_or("source x")?-0.25).abs()<1e-6);}
    assert_eq!(source["components"][0]["vertices"][0][0],-1.0);assert_eq!(source["materials"][0]["texture_rgba"][0][0],json!([0.0,1.0,0.0,1.0]));Ok(())
}

#[test]
fn retained_timeline_cloth_uses_final_world_samples_and_preserves_exact_native_state()->Result<()>{
    let c=AtomicBool::new(false);let budget=RenderBudget::default();let mut component=square();component["id"]=json!("cloth");
    component["weights"]=json!(vec![[1.0,0.0,0.0,0.0];4]);component["joint_indices"]=json!(vec![[0,0,0,0];4]);
    let first=component["vertices"].clone();let mut last=first.clone();for row in last.as_array_mut().ok_or("vertices")?{row[0]=json!(row[0].as_f64().ok_or("x")?+0.4);}
    let source=json!({"components":[component],"joints":[{"id":"root","parent":null,"translation":[3.0,0.0,0.0]}],
        "inverse_bind_matrices":[[[1.0,0.0,0.0,0.0],[0.0,1.0,0.0,0.0],[0.0,0.0,1.0,0.0],[0.0,0.0,0.0,1.0]]],
        "timeline":{"duration":{"numerator":1,"denominator":1},"times":[{"numerator":0,"denominator":1},{"numerator":1,"denominator":1}],
            "units":{"position":"m","time":"s","rotation":"unit-quaternion-xyzw"},"channels":[],
            "cloth":[{"component":"cloth","space":"world","deformation":"final","positions":[first,last]}]}});
    let original=source.clone();let asset=NativeAsset::from_mesh(&source,json!({}),&budget,&c)?;
    assert_eq!(asset.describe()["animation"]["clips"][0]["surfaceTracks"],1);
    assert_eq!(asset.describe()["animation"]["clips"][0]["clock"]["times"][1],json!({"numerator":1,"denominator":1}));
    let mut view=camera();view.animation=Some(0);view.time=0.5;view.loop_animation=false;
    let frame=asset.render(256,256,&view,&budget,&c)?;let selected=asset.pick(&frame,128,128,&c)?;
    let positions=selected["selection"]["positions"].as_array().ok_or("posed positions")?;
    for(index,position)in positions.iter().enumerate(){let vertex=selected["selection"]["indices"][index].as_u64().ok_or("vertex")?as usize;
        assert!((position[0].as_f64().ok_or("x")?-source["components"][0]["vertices"][vertex][0].as_f64().ok_or("source x")?-0.2).abs()<1e-6,"final world positions must not receive the joint's additional 3m translation");}
    assert_eq!(source,original);
    let mut bad=source.clone();bad["timeline"]["times"][1]["denominator"]=json!(0);assert!(NativeAsset::from_mesh(&bad,json!({}),&budget,&c).is_err());
    let mut bad=source;bad["timeline"]["cloth"][0]["positions"][0].as_array_mut().ok_or("cloth frame")?.pop();assert!(NativeAsset::from_mesh(&bad,json!({}),&budget,&c).is_err());Ok(())
}

#[test]
fn retained_joint_clock_evaluates_actual_translation_without_exporting_glb()->Result<()>{
    let c=AtomicBool::new(false);let budget=RenderBudget::default();let mut component=square();component["id"]=json!("surface");
    component["weights"]=json!(vec![[1.0,0.0,0.0,0.0];4]);component["joint_indices"]=json!(vec![[0,0,0,0];4]);
    let source=json!({"components":[component],"joints":[{"id":"root","parent":null,"translation":[0.0,0.0,0.0]}],
        "inverse_bind_matrices":[[[1.0,0.0,0.0,0.0],[0.0,1.0,0.0,0.0],[0.0,0.0,1.0,0.0],[0.0,0.0,0.0,1.0]]],
        "timeline":{"duration":{"numerator":1,"denominator":1},"times":[{"numerator":0,"denominator":1},{"numerator":1,"denominator":1}],
            "units":{"position":"m","time":"s","rotation":"unit-quaternion-xyzw"},
            "channels":[{"target":{"kind":"joint","id":"root"},"path":"translation","interpolation":"LINEAR","samples":[[0.0,0.0,0.0],[0.4,0.0,0.0]]}],"cloth":[]}});
    let asset=NativeAsset::from_mesh(&source,json!({}),&budget,&c)?;let mut view=camera();view.animation=Some(0);view.time=0.5;view.loop_animation=false;
    let frame=asset.render(256,256,&view,&budget,&c)?;let selected=asset.pick(&frame,128,128,&c)?;
    for(index,position)in selected["selection"]["positions"].as_array().ok_or("posed positions")?.iter().enumerate(){let vertex=selected["selection"]["indices"][index].as_u64().ok_or("index")?as usize;
        assert!((position[0].as_f64().ok_or("x")?-source["components"][0]["vertices"][vertex][0].as_f64().ok_or("source x")?-0.2).abs()<1e-6);}
    Ok(())
}

fn floats(values:&[f32])->Vec<u8>{values.iter().flat_map(|v|v.to_le_bytes()).collect()}
fn buffer(raw:&mut Vec<u8>,bytes:&[u8])->(usize,usize){while raw.len()%4!=0{raw.push(0);}let start=raw.len();raw.extend_from_slice(bytes);(start,bytes.len())}
fn animated_glb()->Result<Vec<u8>>{
    let mut binary=Vec::new();let mut views=Vec::new();
    let inputs=[
        floats(&[-0.5,-0.5,0.,0.5,-0.5,0.,0.,0.5,0.]),
        floats(&[0.,0.,1.,0.,0.,1.,0.,0.,1.]),
        [0u16,1,2].into_iter().flat_map(u16::to_le_bytes).collect(),
        vec![0;24],floats(&[1.,0.,0.,0.,1.,0.,0.,0.,1.,0.,0.,0.]),
        floats(&[1.,0.,0.,0.,0.,1.,0.,0.,0.,0.,1.,0.,0.,0.,0.,1.]),
        floats(&[0.,1.]),floats(&[0.,0.,0.,0.2,0.,0.]),
        floats(&[0.,0.25,0.,0.,0.25,0.,0.,0.25,0.]),floats(&[0.,1.]),
    ];
    for data in inputs{let(offset,length)=buffer(&mut binary,&data);views.push(json!({"buffer":0,"byteOffset":offset,"byteLength":length}));}
    let mut document=json!({"asset":{"version":"2.0"},"buffers":[{"byteLength":binary.len()}],"bufferViews":views,
        "accessors":[
            {"bufferView":0,"componentType":5126,"count":3,"type":"VEC3","min":[-0.5,-0.5,0.0],"max":[0.5,0.5,0.0]},
            {"bufferView":1,"componentType":5126,"count":3,"type":"VEC3"},
            {"bufferView":2,"componentType":5123,"count":3,"type":"SCALAR"},
            {"bufferView":3,"componentType":5123,"count":3,"type":"VEC4"},
            {"bufferView":4,"componentType":5126,"count":3,"type":"VEC4"},
            {"bufferView":5,"componentType":5126,"count":1,"type":"MAT4"},
            {"bufferView":6,"componentType":5126,"count":2,"type":"SCALAR","min":[0.0],"max":[1.0]},
            {"bufferView":7,"componentType":5126,"count":2,"type":"VEC3"},
            {"bufferView":8,"componentType":5126,"count":3,"type":"VEC3"},
            {"bufferView":9,"componentType":5126,"count":2,"type":"SCALAR"}],
        "meshes":[{"weights":[0.0],"primitives":[{"attributes":{"POSITION":0,"NORMAL":1,"JOINTS_0":3,"WEIGHTS_0":4},"indices":2,"targets":[{"POSITION":8}]}]}],
        "nodes":[{"mesh":0,"skin":0},{"name":"Authored joint"}],"skins":[{"joints":[1],"inverseBindMatrices":5}],
        "scenes":[{"nodes":[0,1]}],"scene":0,
        "animations":[{"name":"Owned motion","samplers":[{"input":6,"output":7,"interpolation":"LINEAR"},{"input":6,"output":9,"interpolation":"LINEAR"}],
            "channels":[{"sampler":0,"target":{"node":1,"path":"translation"}},{"sampler":1,"target":{"node":0,"path":"weights"}}]}]});
    while binary.len()%4!=0{binary.push(0);}document["buffers"][0]["byteLength"]=json!(binary.len());
    let mut text=serde_json::to_vec(&document)?;while text.len()%4!=0{text.push(b' ');}
    let length=12+8+text.len()+8+binary.len();let mut glb=Vec::with_capacity(length);glb.extend(b"glTF");glb.extend(2u32.to_le_bytes());glb.extend((length as u32).to_le_bytes());
    glb.extend((text.len()as u32).to_le_bytes());glb.extend(b"JSON");glb.extend(text);glb.extend((binary.len()as u32).to_le_bytes());glb.extend(b"BIN\0");glb.extend(binary);Ok(glb)
}
#[test]
fn authored_skin_and_morph_animation_changes_exact_selected_geometry()->Result<()>{
    let c=AtomicBool::new(false);let budget=RenderBudget::default();let bytes=animated_glb()?;
    let asset=NativeAsset::load(&bytes,&json!({"semanticBindings":[{"node":0,"primitive":0,"target":"feature:triangle"}]}),json!({}),&budget,&c)?;
    assert_eq!(asset.describe()["renderSupported"],true);assert_eq!(asset.describe()["animation"]["skins"],1);
    let mut view=camera();view.animation=Some(0);view.loop_animation=false;
    let first=asset.render(256,256,&view,&budget,&c)?;let selected=asset.pick(&first,128,128,&c)?;
    let initial=selected["selection"]["positions"].clone();assert!(!initial.is_null());
    view.time=1.;let last=asset.render(256,256,&view,&budget,&c)?;
    let mut result=Value::Null;
    for y in (16..240).step_by(8){for x in (16..240).step_by(8){let pick=asset.pick(&last,x,y,&c)?;if !pick["selection"].is_null(){result=pick;break;}}if !result.is_null(){break;}}
    let positions=&result["selection"]["positions"];assert!(!positions.is_null());
    for i in 0..3{assert!((positions[i][0].as_f64().ok_or("position")?-initial[i][0].as_f64().ok_or("position")?-0.2).abs()<1e-5);
        assert!((positions[i][1].as_f64().ok_or("position")?-initial[i][1].as_f64().ok_or("position")?-0.25).abs()<1e-5);}
    view.time=0.;assert_eq!(asset.render(256,256,&view,&budget,&c)?.rgba(),first.rgba());
    assert_eq!(bytes,animated_glb()?);Ok(())
}
