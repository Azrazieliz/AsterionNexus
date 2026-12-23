//! Actual standard glTF cameras selected by their active scene-node identity.
//! A camera's local -Z looks forward, with +Y up. The pose comes from the
//! very same evaluated hierarchy as the rendered geometry, never from a
//! fitted orbit or an Asterion-specific naming convention.
use super::{M4,NativeCamera};
use crate::Result;
use serde_json::{json,Value};

pub(super) fn catalogue(node:&gltf::Node<'_>,camera:gltf::Camera<'_>,world:M4)->Value{
    let lens=match camera.projection(){
        gltf::camera::Projection::Perspective(p)=>json!({"projection":"perspective","yfovRadians":p.yfov(),
            "near":p.znear(),"far":p.zfar(),"aspectRatio":p.aspect_ratio()}),
        gltf::camera::Projection::Orthographic(p)=>json!({"projection":"orthographic","xMagnitude":p.xmag(),
            "yMagnitude":p.ymag(),"near":p.znear(),"far":p.zfar()}),
    };
    json!({"node":node.index(),"index":camera.index(),"name":node.name().or_else(||camera.name()),"originalLens":lens,"restWorld":world})
}

fn dot(a:[f64;3],b:[f64;3])->f64{a.into_iter().zip(b).map(|(x,y)|x*y).sum()}
fn cross(a:[f64;3],b:[f64;3])->[f64;3]{
    [a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0]]
}
pub(super) fn axes(world:M4)->Result<[[f32;3];3]>{
    // A scaled glTF node does not scale its camera optics. For a finite
    // orientation-preserving affine hierarchy the polar factor is the
    // actual global orientation with symmetric scale/shear removed.
    let mut m:[[f64;3];3]=std::array::from_fn(|i|std::array::from_fn(|j|f64::from(world[i][j])));
    let magnitude=m.iter().flatten().map(|n|n.abs()).fold(0.,f64::max);
    if magnitude==0.||!magnitude.is_finite(){return Err("E_RANGE: original camera basis".into());}
    for v in m.iter_mut().flatten(){*v/=magnitude;}
    for _ in 0..64{
        let [a,b,z]=m;
        let adj=[cross(b,z),cross(z,a),cross(a,b)];
        let determinant=dot(a,adj[0]);
        if !determinant.is_finite()||determinant<=0.{
            return Err("E_RANGE: original camera global transform is singular or orientation-reversing".into());
        }
        let converged=(0..3).all(|i|(0..3).all(|j|
            (dot(m[i],m[j])-f64::from(u8::from(i==j))).abs()<=3e-13));
        if converged{return Ok([a.map(|n|n as f32),b.map(|n|n as f32),z.map(|n|-n as f32)]);}
        m=std::array::from_fn(|i|std::array::from_fn(|j|0.5*(m[i][j]+adj[i][j]/determinant)));
    }
    Err("E_NUMERIC: original camera scale-free orientation conditioning".into())
}
pub(super) fn sampled(row:&Value,world:M4,animated_yfov:Option<f32>)->Result<NativeCamera>{
    let lens=&row["originalLens"];
    let [right,up,forward]=axes(world)?;
    let position:[f32;3]=std::array::from_fn(|i|world[3][i]);
    let camera=match lens["projection"].as_str(){
        Some("perspective")=>{
            let yfov=animated_yfov.map(f64::from).or_else(||lens["yfovRadians"].as_f64()).filter(|v|*v>0.&&*v<std::f64::consts::PI)
                .ok_or("E_RANGE: actual conventional perspective vertical FOV")?;
            json!({"position":position,"target":position,"up":up,"fixedLookDirection":forward,"sampledCameraRight":right,
                "projection":"perspective","verticalFovDegrees":yfov.to_degrees(),"near":lens["near"],"far":lens["far"],
                "infiniteFar":lens["far"].is_null(),"authoredAspectRatio":lens["aspectRatio"],"ordinaryAuthoredCamera":true})
        },
        Some("orthographic")=>{
            let x=lens["xMagnitude"].as_f64().filter(|n|*n>0.).ok_or("E_RANGE: actual conventional orthographic X magnitude")?;
            let y=lens["yMagnitude"].as_f64().filter(|n|*n>0.).ok_or("E_RANGE: actual conventional orthographic Y magnitude")?;
            json!({"position":position,"target":position,"up":up,"fixedLookDirection":forward,"sampledCameraRight":right,
                "projection":"orthographic","height":2.*y,"near":lens["near"],"far":lens["far"],
                "authoredAspectRatio":x/y,"ordinaryAuthoredCamera":true})
        },
        _=>return Err("E_TYPE: actual original conventional optical projection".into()),
    };
    NativeCamera::from_value(&camera)
}

#[cfg(test)]
mod tests{
    use super::*;
    use crate::scene_asset::{NativeAsset,NativeView,RenderBudget};
    use std::sync::atomic::AtomicBool;

    fn original_scene()->Vec<u8>{
        let mut bin=Vec::<u8>::new();
        // Thin near plane-crossing distractions are omitted: the giant
        // source triangle fills the optics, allowing exact aperture checks.
        for value in [-10f32,-10.,0.,10.,-10.,0.,0.,10.,0.,0.,1.,0.,0.,0.,1.,0.,0.,0.5,1.]{
            bin.extend_from_slice(&value.to_le_bytes());
        }
        let doc=json!({"asset":{"version":"2.0"},"extensionsUsed":["KHR_animation_pointer"],"scene":0,"scenes":[{"nodes":[0,1,3]},{"nodes":[0,4]}],
            "nodes":[{"mesh":0},{"name":"Original optical arm","children":[2]},
                {"name":"Portrait camera","camera":0,"translation":[0,0,3]},
                {"name":"Square orthographic camera","camera":1,"translation":[0,0,4]},
                {"name":"Different scene camera","camera":0,"translation":[0,0,9]}],
            "meshes":[{"primitives":[{"attributes":{"POSITION":0},"material":0}]}],
            "materials":[{"doubleSided":true}],
            "cameras":[{"type":"perspective","perspective":{"yfov":0.75,"aspectRatio":0.5,"znear":0.125}},
                {"type":"orthographic","orthographic":{"xmag":1,"ymag":1,"znear":0,"zfar":20}}],
            "animations":[{"samplers":[{"input":1,"output":2,"interpolation":"LINEAR"},{"input":1,"output":3,"interpolation":"LINEAR"}],
                "channels":[{"sampler":0,"target":{"node":1,"path":"translation"}},
                    {"sampler":1,"target":{"path":"pointer","extensions":{"KHR_animation_pointer":{"pointer":"/cameras/0/perspective/yfov"}}}}]}],
            "buffers":[{"byteLength":76}],"bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":36,"target":34962},
                {"buffer":0,"byteOffset":36,"byteLength":8},{"buffer":0,"byteOffset":44,"byteLength":24},
                {"buffer":0,"byteOffset":68,"byteLength":8}],
            "accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3","min":[-10,-10,0],"max":[10,10,0]},
                {"bufferView":1,"componentType":5126,"count":2,"type":"SCALAR","min":[0],"max":[1]},
                {"bufferView":2,"componentType":5126,"count":2,"type":"VEC3"},
                {"bufferView":3,"componentType":5126,"count":2,"type":"SCALAR"}]});
        let mut document=serde_json::to_vec(&doc).unwrap();
        while document.len()%4!=0{document.push(b' ');}
        let mut raw=Vec::new();raw.extend_from_slice(b"glTF");
        for value in [2,(28+document.len()+bin.len())as u32,document.len()as u32,0x4e4f534a]{
            raw.extend_from_slice(&value.to_le_bytes());
        }
        raw.extend(document);for value in [bin.len()as u32,0x004e4942]{raw.extend_from_slice(&value.to_le_bytes());}
        raw.extend(bin);raw
    }

    #[test]
    fn actual_selected_glb_camera_follows_original_animation_and_retains_authored_aperture(){
        let cancel=AtomicBool::new(false);let budget=RenderBudget::default();
        let asset=NativeAsset::load(&original_scene(),&Value::Null,json!({}),&budget,&cancel).unwrap();
        assert_eq!(asset.describe()["authoredCameraNodes"].as_array().unwrap().len(),2);
        let selected=|node,time|NativeView::from_value(&json!({"authoredCameraNode":node,"animation":0,
            "time":time,"loopAnimation":false,"background":[0,0,0,0]})).unwrap();
        let portrait=asset.render(80,40,&selected(2,0.25),&budget,&cancel).unwrap();
        assert_eq!(portrait.view()["camera"]["position"],json!([0.25,0.,3.]));
        assert!((portrait.view()["camera"]["verticalFovDegrees"].as_f64().unwrap()-0.625f64.to_degrees()).abs()<1e-4);
        assert_eq!(asset.describe()["animation"]["clips"][0]["conventionalCameraLensChannels"],1);
        assert_eq!(portrait.view()["camera"]["infiniteFar"],true);
        assert_eq!(portrait.view()["resolvedAuthoredCameraNode"],2);
        let pixels=portrait.face_ids();
        assert_eq!(pixels[(20*80)+20],u32::MAX);
        assert_ne!(pixels[(20*80)+40],u32::MAX);
        assert_eq!(pixels[(20*80)+65],u32::MAX);
        let square=asset.render(80,40,&selected(3,0.),&budget,&cancel).unwrap();
        assert_eq!(square.view()["camera"]["projection"],"orthographic");
        assert_ne!(square.face_ids()[(20*80)+25],u32::MAX);
        assert!(asset.render(80,40,&selected(4,0.),&budget,&cancel).err().unwrap().to_string().contains("selected source scene"));
    }

    #[test]
    fn source_edit_reopens_the_exact_optical_lane_before_native_replay(){
        use sha2::{Digest,Sha256};
        let raw=original_scene();let digest=json!(format!("{:x}",Sha256::digest(&raw)));let bytes=json!({"nativeBytes":raw});
        let c=AtomicBool::new(false);let mut b=crate::owned_inference::Budget::new(1<<27,1<<29);
        let policy=json!({"schema":"asterion.e03-editable-original-glb-policy/1","maximumSourceBytes":65536,
            "maximumSceneNodes":64,"maximumEdits":16,"maximumAccessorValues":1024,"maximumChangedGeometryPairs":128});
        let edit=json!({"schema":"asterion.e03-edit-original-glb/1","scene":0,"edits":[
            {"action":"set-key-value","clip":0,"channel":1,"key":0,"expected":[0.5],"value":[0.75],"allowSharedSceneNode":true}]});
        let result=crate::owned_codec::edit_original_glb(&bytes,&digest,&edit,&policy,&mut b,&c).unwrap();
        assert_eq!(result["reopenedNativeOpticalTracks"]["materialPointerClips"][0]["cameraTracks"][0]["samples"],
            json!([[0.75],[1.0]]));
        let bytes=result["artifact"]["bytes"]["nativeBytes"].as_array().unwrap().iter().map(|v|v.as_u64().unwrap()as u8).collect::<Vec<_>>();
        let budget=RenderBudget::default();let asset=NativeAsset::load(&bytes,&Value::Null,json!({}),&budget,&c).unwrap();
        let view=NativeView::from_value(&json!({"authoredCameraNode":2,"animation":0,"time":0.5,"loopAnimation":false})).unwrap();
        let frame=asset.render(80,40,&view,&budget,&c).unwrap();
        assert!((frame.view()["camera"]["verticalFovDegrees"].as_f64().unwrap()-0.875f64.to_degrees()).abs()<1e-4);
    }
}
