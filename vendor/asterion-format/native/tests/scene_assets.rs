//! Operational asset fidelity and hostile-input tests. Synthetic surfaces have
//! independent numerical pixel oracles; an optional unchanged external GLB is
//! exercised by the same runtime. None of these assert artistic intelligence.
use asterion_store::{persistence::{hash,Delta},scene::{self,Frame},scene_asset,session::Session,Package};
use serde_json::{json,Value};
use std::{io::Cursor,path::{Path,PathBuf},sync::atomic::AtomicBool};

fn object(id:&str,ty:&str,value:Value)->Value{json!({"id":id,"type":ty,"authority":"fixed","refs":[],"value":value})}
fn blank(w:u32,h:u32)->Frame{Frame{pixels:tiny_skia::Pixmap::new(w,h).unwrap(),hits:vec![],semantics:vec![],diagnostic:None}}
fn ask(s:&mut Session,q:Value)->Value{s.request(&q,&AtomicBool::new(false)).unwrap_or_else(|e|panic!("{q}: {e}"))}
fn unlit(color:[f32;4])->Value{json!({"pbrMetallicRoughness":{"baseColorFactor":color},"extensions":{"KHR_materials_unlit":{}}})}
struct Surface{positions:Vec<[f32;3]>,uvs:Option<Vec<[f32;2]>>,indices:Vec<u32>,material:Value}
fn surface(positions:Vec<[f32;3]>,color:[f32;4])->Surface{Surface{positions,uvs:None,indices:vec![0,1,2],material:unlit(color)}}
fn array(doc:&mut Value,bin:&mut Vec<u8>,bytes:Vec<u8>,count:usize,ty:&str,component:u32,min:Option<Value>,max:Option<Value>)->usize{
    while bin.len()%4!=0{bin.push(0);}
    let view=doc["bufferViews"].as_array().unwrap().len();let offset=bin.len();bin.extend(&bytes);
    doc["bufferViews"].as_array_mut().unwrap().push(json!({"buffer":0,"byteOffset":offset,"byteLength":bytes.len()}));
    let at=doc["accessors"].as_array().unwrap().len();let mut a=json!({"bufferView":view,"componentType":component,"count":count,"type":ty});
    if let Some(min)=min{a["min"]=min;}if let Some(max)=max{a["max"]=max;}
    doc["accessors"].as_array_mut().unwrap().push(a);at
}
fn geometry(surfaces:Vec<Surface>,image:Option<([u8;16],u32,u32)>)->(Value,Vec<u8>){
    let mut doc=json!({"asset":{"version":"2.0","generator":"independent regression author"},"buffers":[],"bufferViews":[],"accessors":[],
        "meshes":[],"nodes":[],"materials":[],"scene":0,"scenes":[{"name":"Surface study","nodes":[]}],"extensionsUsed":["KHR_materials_unlit"]});
    let mut bin=vec![];
    for (i,s) in surfaces.into_iter().enumerate(){
        let min=std::array::from_fn::<_,3,_>(|k|s.positions.iter().map(|p|p[k]).fold(f32::INFINITY,f32::min));
        let max=std::array::from_fn::<_,3,_>(|k|s.positions.iter().map(|p|p[k]).fold(f32::NEG_INFINITY,f32::max));
        let pos=array(&mut doc,&mut bin,s.positions.iter().flatten().flat_map(|v|v.to_le_bytes()).collect(),s.positions.len(),"VEC3",5126,Some(json!(min)),Some(json!(max)));
        let idx=array(&mut doc,&mut bin,s.indices.iter().flat_map(|v|v.to_le_bytes()).collect(),s.indices.len(),"SCALAR",5125,None,None);
        let mut attrs=json!({"POSITION":pos});
        if let Some(uv)=s.uvs{let a=array(&mut doc,&mut bin,uv.iter().flatten().flat_map(|v|v.to_le_bytes()).collect(),uv.len(),"VEC2",5126,None,None);attrs["TEXCOORD_0"]=json!(a);}
        doc["meshes"].as_array_mut().unwrap().push(json!({"primitives":[{"attributes":attrs,"indices":idx,"material":i}]}));
        doc["nodes"].as_array_mut().unwrap().push(json!({"name":format!("Surface {i}"),"mesh":i}));
        doc["scenes"][0]["nodes"].as_array_mut().unwrap().push(json!(i));doc["materials"].as_array_mut().unwrap().push(s.material);
    }
    if let Some((rgba,w,h))=image{
        let mut encoded=Cursor::new(Vec::new());image::RgbaImage::from_raw(w,h,rgba.to_vec()).unwrap().write_to(&mut encoded,image::ImageFormat::Png).unwrap();
        while bin.len()%4!=0{bin.push(0);}let view=doc["bufferViews"].as_array().unwrap().len();
        doc["bufferViews"].as_array_mut().unwrap().push(json!({"buffer":0,"byteOffset":bin.len(),"byteLength":encoded.get_ref().len()}));
        bin.extend(encoded.into_inner());doc["images"]=json!([{"bufferView":view,"mimeType":"image/png"}]);
        doc["samplers"]=json!([{"magFilter":9728,"minFilter":9728,"wrapS":33071,"wrapT":33071}]);
        doc["textures"]=json!([{"source":0,"sampler":0}]);
    }
    doc["buffers"]=json!([{"byteLength":bin.len()}]);(doc,bin)
}
fn glb(doc:&Value,bin:&[u8])->Vec<u8>{
    let mut js=serde_json::to_vec(doc).unwrap();while js.len()%4!=0{js.push(b' ');}
    let mut bin=bin.to_vec();while bin.len()%4!=0{bin.push(0);}
    let mut out=b"glTF".to_vec();out.extend(2u32.to_le_bytes());out.extend((28u32+js.len()as u32+bin.len()as u32).to_le_bytes());
    out.extend((js.len()as u32).to_le_bytes());out.extend(0x4e4f534au32.to_le_bytes());out.extend(js);
    out.extend((bin.len()as u32).to_le_bytes());out.extend(0x004e4942u32.to_le_bytes());out.extend(bin);out
}
struct Fixture{root:PathBuf,asset:PathBuf,knowledge:PathBuf,asset_pin:String,knowledge_pin:String}
fn fixture(dir:&Path,bytes:&[u8],node:usize,bad_digest:bool)->Fixture{fixture_with_provenance(dir,bytes,node,bad_digest,Value::Null)}
fn fixture_with_provenance(dir:&Path,bytes:&[u8],node:usize,bad_digest:bool,provenance:Value)->Fixture{
    let asset=dir.join("Geometry.asta");let knowledge=dir.join("Meaning.astk");let root=dir.join("Study.asterion");
    let mut raw=Cursor::new(bytes);
    let asset_pin=Package::create(&asset,"Geometry","asset","unchanged original GLB",Delta{objects:&[
        object("GLB","core:binary",json!({"version":1,"resource":"scene","offset":0,"byteLength":bytes.len(),
            "sha256":if bad_digest{"0".repeat(64)}else{hash(bytes)},"interface":"model/gltf-binary/2","contract":{"schema":"gltf/2"}}))],
        resources:vec![("scene",&mut raw)],metadata:Some(json!({"assetProvenance":provenance})),..Default::default()}).unwrap();
    let original=Package::open(&asset).unwrap();
    let knowledge_pin=Package::create(&knowledge,"Meaning","knowledge","independent authored semantics",Delta{objects:&[
        object("Surface","knowledge:concept",json!({"title":"Original authored surface","role":"operational-asset"})),
        object("Scene","asset:gltf",json!({"version":1,"binary":"Geometry/GLB","semanticBindings":[
            {"node":node,"target":"Meaning/Surface","label":"Original authored surface"}]}))],
        embedded:vec![(&original,&asset_pin)],dependencies:Some(json!({"Geometry":asset_pin})),..Default::default()}).unwrap();
    let meanings=Package::open(&knowledge).unwrap();
    let workspace=object("Workspace","core:representation",json!({"kind":"workspace","version":1,"title":"Operational surface study","sections":[
        {"id":"surface","title":"Surface","layout":{"id":"root","type":"column","children":[
            {"id":"view","type":"viewport","title":"Authored asset","projection":"gltf","source":"Meaning/Scene","minHeight":520},
            {"id":"notes","type":"text","title":"Source and meaning","text":"The original surface and material resources remain in their independent asset package. Select geometry to inspect its authored meaning."}]}}]}));
    Package::create(&root,"Study","intelligence","authored workspace",Delta{objects:&[workspace],
        metadata:Some(json!({"studio":{"home":"Study/Workspace"}})),embedded:vec![(&meanings,&knowledge_pin)],
        dependencies:Some(json!({"Meaning":knowledge_pin})),..Default::default()}).unwrap();
    Fixture{root,asset,knowledge,asset_pin,knowledge_pin}
}
fn draw(s:&Session,w:u32,h:u32)->Frame{let mut f=blank(w,h);scene_asset::draw(s,&mut f,"Meaning/Scene",[0.,0.,w as f32,h as f32],&AtomicBool::new(false)).unwrap();f}
fn pick(s:&mut Session,f:&Frame,x:u32,y:u32)->Value{let q=scene::gesture(&f.hits,[x as f32+0.5,y as f32+0.5],[x as f32+0.5,y as f32+0.5]).unwrap();ask(s,q)}

#[test]
fn original_glb_material_pixels_semantic_picking_and_nested_authority_survive_reopening(){
    let (doc,bin)=geometry(vec![surface(vec![[-1.,-1.,0.],[1.,-1.,0.],[0.,1.,0.]],[0.25,0.5,0.75,1.])],None);
    let bytes=glb(&doc,&bin);let dir=tempfile::tempdir().unwrap();let fx=fixture(dir.path(),&bytes,0,false);
    let before=[hash(&std::fs::read(&fx.asset).unwrap()),hash(&std::fs::read(&fx.knowledge).unwrap()),hash(&std::fs::read(&fx.root).unwrap())];
    let mut s=Session::open(&fx.root,&[],false,false).unwrap();s.yaw=0.;
    let description=ask(&mut s,json!({"method":"sceneDescribe","address":"Meaning/Scene"}));
    assert_eq!(description["binary"]["sha256"],hash(&bytes));assert_eq!(description["binary"]["wholeSpanDigestVerified"],true);
    assert_eq!(description["vertices"],3);assert_eq!(description["triangles"],1);assert_eq!(description["renderSupported"],true);
    assert!(s.env().unwrap().resolve("Study","Geometry/GLB").is_err(),"root cannot bypass the descriptor's direct dependency scope");
    let f=draw(&s,320,240);let pixel=f.pixels.pixel(160,120).unwrap();assert_eq!([pixel.red(),pixel.green(),pixel.blue()],[137,188,225]);
    let selected=pick(&mut s,&f,160,120);assert_eq!(selected["selection"]["indices"],json!([0,1,2]));
    assert_eq!(selected["selection"]["semanticBindings"][0]["target"],"Meaning/Surface");
    assert_eq!(selected["selection"]["semanticBindings"][0]["revision"],fx.knowledge_pin);
    assert_eq!(selected["binary"]["revision"],fx.asset_pin);
    let accessible=f.semantics.iter().find(|n|n.label=="Select Original authored surface").unwrap().action.clone().unwrap();
    assert_eq!(ask(&mut s,accessible)["selection"]["semanticBindings"][0]["target"],"Meaning/Surface");
    let mut stale=f.hits[0].action.clone();stale["x"]=json!(160);stale["y"]=json!(120);s.yaw=0.25;
    assert!(s.request(&stale,&AtomicBool::new(false)).unwrap_err().to_string().contains("E_CONFLICT"));
    drop(s);let mut reopened=Session::open(&fx.root,&[],false,false).unwrap();reopened.yaw=0.;
    assert_eq!(draw(&reopened,320,240).pixels.data(),f.pixels.data());
    let after=[hash(&std::fs::read(&fx.asset).unwrap()),hash(&std::fs::read(&fx.knowledge).unwrap()),hash(&std::fs::read(&fx.root).unwrap())];assert_eq!(before,after);
}

// Independent double-precision ray/triangle oracle. It uses no rasterizer
// helpers; intersecting surfaces must select different triangles per pixel.
type V=[f64;3];
fn minus(a:V,b:V)->V{std::array::from_fn(|i|a[i]-b[i])}
fn cross(a:V,b:V)->V{[a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0]]}
fn dot(a:V,b:V)->f64{(0..3).map(|i|a[i]*b[i]).sum()}
fn normalize(a:V)->V{let d=dot(a,a).sqrt();a.map(|v|v/d)}
fn ray(bounds:[V;2],w:u32,h:u32,x:u32,y:u32)->(V,V){
    let center=std::array::from_fn::<_,3,_>(|i|(bounds[0][i]+bounds[1][i])/2.);
    let delta=minus(bounds[1],bounds[0]);let radius=dot(delta,delta).sqrt()/2.;let distance=3.1*radius;
    let eye=[center[0],center[1]+0.22*distance,center[2]+distance];
    let forward=normalize(minus(center,eye));let right=normalize(cross(forward,[0.,1.,0.]));let up=cross(right,forward);
    let scale=f64::from(w.min(h))/(2.*(std::f64::consts::FRAC_PI_4/2.).tan());
    let sx=(f64::from(x)+0.5-f64::from(w)/2.)/scale;let sy= -(f64::from(y)+0.5-f64::from(h)/2.)/scale;
    (eye,normalize(std::array::from_fn(|i|forward[i]+sx*right[i]+sy*up[i])))
}
fn intersect(eye:V,direction:V,p:[V;3])->Option<(f64,[f64;3])>{
    let e1=minus(p[1],p[0]);let e2=minus(p[2],p[0]);let q=cross(direction,e2);let det=dot(e1,q);
    if det.abs()<1e-10{return None;}let s=minus(eye,p[0]);let u=dot(s,q)/det;let r=cross(s,e1);let v=dot(direction,r)/det;let t=dot(e2,r)/det;
    if u<0.||v<0.||u+v>1.||t<0.{None}else{Some((t,[1.-u-v,u,v]))}
}
#[test]
fn crossing_triangles_match_independent_per_pixel_depth_oracle(){
    let a=[[-1.,-1.,0.8],[1.,-1.,-0.8],[0.,1.,0.]];let b=[[-1.,-1.,-0.8],[1.,-1.,0.8],[0.,1.,0.]];
    let (doc,bin)=geometry(vec![surface(a.to_vec(),[1.,0.,0.,1.]),surface(b.to_vec(),[0.,0.,1.,1.])],None);
    let dir=tempfile::tempdir().unwrap();let fx=fixture(dir.path(),&glb(&doc,&bin),0,false);let mut s=Session::open(&fx.root,&[],false,false).unwrap();s.yaw=0.;
    let f=draw(&s,320,240);let mut counts=[0usize;2];
    for y in (20..220).step_by(7){for x in (20..300).step_by(7){
        let (eye,d)=ray([[-1.,-1.,-0.8],[1.,1.,0.8]],320,240,x,y);
        let hits=[a,b].iter().enumerate().filter_map(|(i,p)|intersect(eye,d,p.map(|v|v.map(f64::from))).map(|(t,b)|(t,i,b))).collect::<Vec<_>>();
        if let Some((_,i,bary))=hits.iter().min_by(|a,b|a.0.total_cmp(&b.0)){
            if bary.iter().any(|b|*b<0.02)||hits.len()>1&&(hits[0].0-hits[1].0).abs()<0.01{continue;}
            let p=f.pixels.pixel(x,y).unwrap();assert_eq!([p.red(),p.green(),p.blue()],if *i==0{[255,0,0]}else{[0,0,255]},"pixel {x},{y}");counts[*i]+=1;
        }
    }}
    assert!(counts.iter().all(|n|*n>30),"{counts:?}");
}

#[test]
fn perspective_texture_coordinates_match_ray_intersection_instead_of_affine_screen_coordinates(){
    let positions=vec![[-1.,-1.,0.9],[1.,-1.,-0.9],[1.,1.,-0.9],[-1.,1.,0.9]];let uvs=vec![[0.,1.],[1.,1.],[1.,0.],[0.,0.]];
    let mut material=unlit([1.;4]);material["pbrMetallicRoughness"]["baseColorTexture"]=json!({"index":0});
    let rgba=[255,0,0,255,0,255,0,255,0,0,255,255,255,255,255,255];
    let (doc,bin)=geometry(vec![Surface{positions:positions.clone(),uvs:Some(uvs.clone()),indices:vec![0,1,2,0,2,3],material}],Some((rgba,2,2)));
    let dir=tempfile::tempdir().unwrap();let fx=fixture(dir.path(),&glb(&doc,&bin),0,false);let mut s=Session::open(&fx.root,&[],false,false).unwrap();s.yaw=0.;let f=draw(&s,360,280);
    let mut counts=[0usize;4];
    for y in (20..260).step_by(6){for x in (20..340).step_by(6){
        let (eye,d)=ray([[-1.,-1.,-0.9],[1.,1.,0.9]],360,280,x,y);
        for indices in [[0,1,2],[0,2,3]]{
            if let Some((_,b))=intersect(eye,d,indices.map(|i|positions[i].map(f64::from))){
                let uv=std::array::from_fn::<_,2,_>(|axis|(0..3).map(|k|b[k]*f64::from(uvs[indices[k]][axis])).sum::<f64>());
                if b.iter().any(|b|*b<0.015)||uv.iter().any(|v|(*v-0.5).abs()<0.015){continue;}
                let quadrant=usize::from(uv[0]>=0.5)+2*usize::from(uv[1]>=0.5);let p=f.pixels.pixel(x,y).unwrap();
                assert_eq!([p.red(),p.green(),p.blue()],rgba[quadrant*4..quadrant*4+3],"UV {uv:?}, pixel {x},{y}");counts[quadrant]+=1;
            }
        }
    }}
    assert!(counts.iter().all(|n|*n>20),"{counts:?}");
}

#[test]
fn unsupported_features_are_explicit_and_hostile_extents_and_budgets_are_bounded(){
    let (doc,bin)=geometry(vec![surface(vec![[-1.,-1.,0.],[1.,-1.,0.],[0.,1.,0.]],[1.;4])],None);
    for name in ["blend","morph","extension"]{
        let mut doc=doc.clone();match name{
            "blend"=>doc["materials"][0]["alphaMode"]=json!("BLEND"),
            "morph"=>doc["meshes"][0]["primitives"][0]["targets"]=json!([{"POSITION":0}]),
            _=>doc["extensionsUsed"].as_array_mut().unwrap().push(json!("KHR_materials_clearcoat")),
        }
        let dir=tempfile::tempdir().unwrap();let fx=fixture(dir.path(),&glb(&doc,&bin),0,false);let mut s=Session::open(&fx.root,&[],false,false).unwrap();
        let d=ask(&mut s,json!({"method":"sceneDescribe","address":"Meaning/Scene"}));assert_eq!(d["renderSupported"],false,"{name}");assert!(!d["unsupported"].as_array().unwrap().is_empty());
        assert!(scene_asset::draw(&s,&mut blank(64,64),"Meaning/Scene",[0.,0.,64.,64.],&AtomicBool::new(false)).unwrap_err().to_string().contains("E_CAPABILITY"));
    }
    for name in ["extent","count","index","digest"]{
        let mut doc=doc.clone();let mut bin=bin.clone();match name{
            "extent"=>doc["accessors"][0]["byteOffset"]=json!(9_007_199_254_740_000u64),
            "count"=>{let mut a=doc["accessors"][0].clone();a["count"]=json!(2_000_000_000u64);a.as_object_mut().unwrap().remove("bufferView");doc["accessors"].as_array_mut().unwrap().push(a);doc["meshes"][0]["primitives"][0]["attributes"]["NORMAL"]=json!(2);},
            "index"=>bin[36..40].copy_from_slice(&99u32.to_le_bytes()),_=>{}
        }
        let dir=tempfile::tempdir().unwrap();let fx=fixture(dir.path(),&glb(&doc,&bin),0,name=="digest");let mut s=Session::open(&fx.root,&[],false,false).unwrap();
        assert!(s.request(&json!({"method":"sceneDescribe","address":"Meaning/Scene"}),&AtomicBool::new(false)).is_err(),"{name}");
    }
    let dir=tempfile::tempdir().unwrap();let fx=fixture(dir.path(),&glb(&doc,&bin),0,false);let mut s=Session::open(&fx.root,&[],false,false).unwrap();
    for budget in [json!({"resourceBytes":1}),json!({"decodedBytes":1}),json!({"vertices":2})]{
        ask(&mut s,json!({"method":"sceneBudget","budget":budget}));assert!(s.request(&json!({"method":"sceneDescribe","address":"Meaning/Scene"}),&AtomicBool::new(false)).is_err());
    }
    ask(&mut s,json!({"method":"sceneBudget","budget":{"fragmentWork":1}}));
    assert!(scene_asset::draw(&s,&mut blank(64,64),"Meaning/Scene",[0.,0.,64.,64.],&AtomicBool::new(false)).unwrap_err().to_string().contains("E_LIMIT"));
    assert!(s.request(&json!({"method":"sceneDescribe","address":"Meaning/Scene"}),&AtomicBool::new(true)).unwrap_err().to_string().contains("E_CANCELLED"));
    assert!(s.request(&json!({"method":"sceneBudget","budget":{"nodes":99999999}}),&AtomicBool::new(false)).is_err());
}

#[test]
fn independently_authored_workspace_uses_native_asset_surface_and_accessible_controls(){
    let (doc,bin)=geometry(vec![surface(vec![[-1.,-1.,0.],[1.,-1.,0.],[0.,1.,0.]],[0.2,0.6,0.4,1.])],None);
    let dir=tempfile::tempdir().unwrap();let fx=fixture(dir.path(),&glb(&doc,&bin),0,false);let mut s=Session::open(&fx.root,&[],false,false).unwrap();s.reading=true;s.reading_home().unwrap();
    for (w,h) in [(1100,820),(390,844)]{
        let f=scene::render(&s,w,h,&AtomicBool::new(false)).unwrap();assert!(f.diagnostic.is_none(),"{:?}",f.diagnostic);
        assert!(f.hits.iter().any(|h|h.action["method"]=="scenePick"));
        assert!(f.semantics.iter().any(|n|n.label=="Rotate right"&&n.action.is_some()));
        let action=f.hits.iter().find(|h|h.action["method"]=="workspaceOrbit").unwrap().action.clone();let old=s.yaw;ask(&mut s,action);assert_ne!(old,s.yaw);
        if let Some(output)=std::env::var_os("ASTERION_PRESENTATION_EVIDENCE"){
            let output=PathBuf::from(output);std::fs::create_dir_all(&output).unwrap();
            f.pixels.save_png(output.join(if w>500{"asset-transport-desktop.png"}else{"asset-transport-phone.png"})).unwrap();
            std::fs::copy(&fx.root,output.join("NativeAssetWorkspace.asterion")).unwrap();
            std::fs::write(output.join("asset-transport-purpose.json"),serde_json::to_vec_pretty(&json!({"fixture":"NativeAssetWorkspace.asterion",
                "purpose":"small synthetic GLB transport, embedded package scope and native device UI regression",
                "artisticQualityEvidence":false,"ownerAccepted":false})).unwrap()).unwrap();
        }
    }
}

#[test]
fn pbr_normal_emissive_channels_and_alpha_mask_change_the_actual_surface(){
    let positions=vec![[-1.,-1.,0.],[1.,-1.,0.],[0.,1.,0.]];let mut colors=vec![];
    for mode in ["base","normal","emissive","metallic"]{
        let mut material=json!({"pbrMetallicRoughness":{"baseColorFactor":[0.5,0.5,0.5,1.],"metallicFactor":0.,"roughnessFactor":0.7}});
        match mode{
            "normal"=>material["normalTexture"]=json!({"index":0}),
            "emissive"=>{material["emissiveFactor"]=json!([1.,0.,0.]);material["emissiveTexture"]=json!({"index":0});},
            "metallic"=>{material["pbrMetallicRoughness"]["metallicFactor"]=json!(1.);material["pbrMetallicRoughness"]["roughnessFactor"]=json!(0.1);},_=>{}
        }
        let s=Surface{positions:positions.clone(),uvs:Some(vec![[0.,0.],[1.,0.],[0.5,1.]]),indices:vec![0,1,2],material};
        let (doc,bin)=geometry(vec![s],Some(([255,128,128,255,255,128,128,255,255,128,128,255,255,128,128,255],2,2)));
        let dir=tempfile::tempdir().unwrap();let fx=fixture(dir.path(),&glb(&doc,&bin),0,false);let mut s=Session::open(&fx.root,&[],false,false).unwrap();s.yaw=0.;
        let f=draw(&s,200,200);let p=f.pixels.pixel(100,100).unwrap();colors.push([p.red(),p.green(),p.blue()]);
    }
    for i in 1..colors.len(){assert!((0..3).map(|c|i32::from(colors[i][c]).abs_diff(i32::from(colors[0][c]))).sum::<u32>()>10,"{colors:?}");}
    assert!(colors[2][0]>colors[2][1]+10,"emissive channel must contribute red: {colors:?}");
    for mode in ["OPAQUE","MASK"]{
        let front=positions.iter().map(|p|[p[0],p[1],0.3]).collect();let mut a=surface(front,[1.,0.,0.,0.25]);a.material["alphaMode"]=json!(mode);
        let (doc,bin)=geometry(vec![a,surface(positions.clone(),[0.,1.,0.,1.])],None);
        let dir=tempfile::tempdir().unwrap();let fx=fixture(dir.path(),&glb(&doc,&bin),0,false);let mut s=Session::open(&fx.root,&[],false,false).unwrap();s.yaw=0.;
        let f=draw(&s,200,200);let p=f.pixels.pixel(100,100).unwrap();assert_eq!([p.red(),p.green(),p.blue()],if mode=="MASK"{[0,255,0]}else{[255,0,0]});
    }
}

#[test]
fn optional_independent_glb_preserves_real_materials_topology_and_provenance(){
    let Some(source)=std::env::var_os("ASTERION_GLTF_REFERENCE") else{return;};
    let source=PathBuf::from(source);let bytes=std::fs::read(&source).unwrap();let dir=tempfile::tempdir().unwrap();
    let provenance=if hash(&bytes)=="a79458c4b02d695187a952f23a63b8bf278e7bc3d316a3c2a314f2d6974181f1"{
        json!({"title":"Lantern","authors":["Microsoft (2017), sbtron","Frank Galligan (2018), Draco version"],"license":"CC0-1.0",
            "source":"https://raw.githubusercontent.com/KhronosGroup/glTF-Sample-Assets/e124e8d8d7330a5372bc2b4d00d39a4a9d7997ea/Models/Lantern/glTF-Binary/Lantern.glb",
            "sourceCommit":"e124e8d8d7330a5372bc2b4d00d39a4a9d7997ea",
            "legal":"https://github.com/KhronosGroup/glTF-Sample-Assets/blob/e124e8d8d7330a5372bc2b4d00d39a4a9d7997ea/Models/Lantern/README.md",
            "sha256":hash(&bytes),"alteration":"Original GLB bytes are unchanged. Native renderer provides a separate projection."})
    }else{json!({"source":"host-supplied local regression asset","sha256":hash(&bytes),"license":"not inferred"})};
    let fx=fixture_with_provenance(dir.path(),&bytes,0,false,provenance.clone());
    let original_hash=hash(&std::fs::read(&fx.asset).unwrap());let mut s=Session::open(&fx.root,&[],false,false).unwrap();
    let d=ask(&mut s,json!({"method":"sceneDescribe","address":"Meaning/Scene"}));assert_eq!(d["renderSupported"],true,"{d}");
    assert!(d["vertices"].as_u64().unwrap()>1000);assert!(d["triangles"].as_u64().unwrap()>1000);assert!(d["textures"].as_array().unwrap().len()>=3);
    let f=draw(&s,760,760);let colors=f.pixels.data().chunks_exact(4).map(|c|[c[0],c[1],c[2]]).collect::<std::collections::BTreeSet<_>>();assert!(colors.len()>2000);
    let mut selection=Value::Null;
    'pixels:for y in (16..744).step_by(16){for x in (16..744).step_by(16){let p=pick(&mut s,&f,x,y);
        if p["selection"]["semanticBindings"].as_array().is_some_and(|b|!b.is_empty()){selection=p;break 'pixels;}
    }}
    assert_eq!(selection["selection"]["semanticBindings"][0]["target"],"Meaning/Surface");
    if let Some(output)=std::env::var_os("ASTERION_PRESENTATION_EVIDENCE"){
        let output=PathBuf::from(output);std::fs::create_dir_all(&output).unwrap();let stem=source.file_stem().unwrap().to_string_lossy();
        f.pixels.save_png(output.join(format!("{stem}-native-asset.png"))).unwrap();
        s.reading=true;s.reading_home().unwrap();let workspace=scene::render(&s,1200,900,&AtomicBool::new(false)).unwrap();assert!(workspace.diagnostic.is_none(),"{:?}",workspace.diagnostic);
        workspace.pixels.save_png(output.join(format!("{stem}-native-workspace.png"))).unwrap();
        let phone=scene::render(&s,390,844,&AtomicBool::new(false)).unwrap();assert!(phone.diagnostic.is_none(),"{:?}",phone.diagnostic);
        phone.pixels.save_png(output.join(format!("{stem}-native-phone.png"))).unwrap();
        let expected=s.revision.clone();ask(&mut s,json!({"method":"workspaceOrbit","node":"view","direction":1,"expected":expected}));
        let rotated=draw(&s,760,760);assert_ne!(f.pixels.data(),rotated.pixels.data());
        rotated.pixels.save_png(output.join(format!("{stem}-native-orbit.png"))).unwrap();
        std::fs::copy(&fx.root,output.join(format!("{stem}Workspace.asterion"))).unwrap();
        let mut receipt=d.clone();receipt["frameSha256"]=json!(hash(f.pixels.data()));receipt["colorCount"]=json!(colors.len());
        receipt["sourceFile"]=json!(source.file_name().unwrap().to_string_lossy());receipt["sourceBytes"]=json!(bytes.len());receipt["sourceSha256"]=json!(hash(&bytes));
        receipt["originalAssetPackageUnchanged"]=json!(hash(&std::fs::read(&fx.asset).unwrap())==original_hash);
        receipt["provenance"]=provenance;receipt["actualSelection"]=selection;
        receipt["orbitFrameSha256"]=json!(hash(rotated.pixels.data()));receipt["phoneFrameSha256"]=json!(hash(phone.pixels.data()));
        receipt["qualification"]=json!({"storage":"verified exact source bytes","materialization":"rendered actual topology and texture/material channels","artisticIntelligence":"not established","ownerAcceptance":"not claimed"});
        std::fs::write(output.join(format!("{stem}-asset-receipt.json")),serde_json::to_vec_pretty(&receipt).unwrap()).unwrap();
    }
    assert_eq!(hash(&std::fs::read(&fx.asset).unwrap()),original_hash);
}
