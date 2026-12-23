//! An explicit still camera is carried by ordinary glTF 2.0 scene incidence.
//! Byte reopening compares the actual camera basis and projection, not extras.
use super::{direct_light_glb::{document,section},number,padded,Budget,Result,Value};
use serde_json::json;
use std::sync::atomic::{AtomicBool,Ordering};

#[path="owned_codec_view_camera_path.rs"]mod path;

pub(crate) const NAME:&str="Asterion authored production camera";
pub(crate) const DOLLY_ROOT:&str="Asterion authored production camera dolly root";
type Vec3=[f64;3];
fn tuple<const N:usize>(v:&Value)->Result<[f64;N]>{
    let values=v.as_array().filter(|v|v.len()==N).ok_or("E_TYPE: conventional camera tuple")?;
    let mut out=[0.;N];for (n,v) in out.iter_mut().zip(values){*n=number(v)?;}Ok(out)
}
fn sub(a:Vec3,b:Vec3)->Vec3{std::array::from_fn(|i|a[i]-b[i])}
fn dot(a:Vec3,b:Vec3)->f64{(0..3).map(|i|a[i]*b[i]).sum()}
fn cross(a:Vec3,b:Vec3)->Vec3{[a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0]]}
fn length(v:Vec3)->f64{v[0].hypot(v[1]).hypot(v[2])}
fn unit(v:Vec3)->Result<Vec3>{
    let d=length(v);if !d.is_finite()||d<1e-10{return Err("E_TYPE: explicit production camera has a degenerate basis".into());}Ok(v.map(|n|n/d))
}
fn relative(a:f64,b:f64)->f64{(a-b).abs()/a.abs().max(b.abs()).max(f64::MIN_POSITIVE)}
fn index(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: actual glTF camera incidence")?)?)}
fn row(v:&Value)->Result<&Vec<Value>>{v.as_array().ok_or_else(||"E_TYPE: actual glTF camera array".into())}
fn perspective(radians:f64)->bool{radians.is_finite()&&(0.01f64.to_radians()..179f64.to_radians()).contains(&radians)}
fn float(v:f64)->f64{f64::from(v as f32)}
struct View{eye:Vec3,axes:[Vec3;3],near:f64,far:f64,extent:f64,aspect:f64,ortho:bool}
impl View{
    fn from_source(v:&Value)->Result<Self>{
        let camera=&v["camera"];
        let eye=tuple::<3>(&camera["position"])?.map(float);
        let target=tuple::<3>(&camera["target"])?.map(float);
        let up=tuple::<3>(&camera["up"])?.map(float);
        let backward=if camera["fixedLookDirection"].is_null(){unit(sub(eye,target))?}
            else{unit(tuple::<3>(&camera["fixedLookDirection"])?.map(float).map(|v|-v))?};
        let right=unit(cross(up,backward))?;
        let up=cross(backward,right);
        let w=index(&v["width"])?;let h=index(&v["height"])?;
        if !(1..=4096).contains(&w)||!(1..=4096).contains(&h){return Err("E_TYPE: original production viewport extent".into());}
        let (ortho,extent)=match camera["projection"].as_str(){
            Some("perspective")=>(false,float(number(&camera["verticalFovDegrees"])?).to_radians()),
            Some("orthographic")=>(true,float(number(&camera["height"])?)),
            _=>return Err("E_TYPE: exact production camera projection".into()),
        };
        let near=float(number(&camera["near"])?);let far=float(number(&camera["far"])?);
        if !near.is_finite()||!far.is_finite()||near<=0.||far<=near
            ||(if ortho{!extent.is_finite()||extent<=0.}else{!perspective(extent)}){
            return Err("E_TYPE: bounded original production camera frustum".into());
        }
        Ok(Self{eye,axes:[right,up,backward],near,far,extent,aspect:w as f64/h as f64,ortho})
    }
    fn from_glb(node:&Value,camera:&Value)->Result<Self>{
        let m=tuple::<16>(&node["matrix"])?.map(float);
        if [m[3],m[7],m[11],m[15]]!=[0.,0.,0.,1.]{return Err("E_EXPORT: conventional camera world transform".into());}
        let axes=[[m[0],m[1],m[2]],[m[4],m[5],m[6]],[m[8],m[9],m[10]]];
        if axes.iter().any(|a|(length(*a)-1.).abs()>1e-6)||length(sub(cross(axes[0],axes[1]),axes[2]))>1e-6{
            return Err("E_EXPORT: conventional camera is not an orthonormal right-handed basis".into());
        }
        let eye=[m[12],m[13],m[14]];
        if eye.iter().any(|v|!v.is_finite()){return Err("E_EXPORT: conventional camera eye extent".into());}
        let (ortho,extent,aspect,spec)=match camera["type"].as_str(){
            Some("perspective")=>{
                let p=&camera["perspective"];let fov=float(number(&p["yfov"])?);
                if !perspective(fov)||!camera["orthographic"].is_null(){return Err("E_EXPORT: actual perspective field of view".into());}
                (false,fov,float(number(&p["aspectRatio"])?),p)
            },
            Some("orthographic")=>{
                let o=&camera["orthographic"];let (x,y)=(float(number(&o["xmag"])?),float(number(&o["ymag"])?));
                if !x.is_finite()||!y.is_finite()||x<=0.||y<=0.||!camera["perspective"].is_null(){return Err("E_EXPORT: actual orthographic magnification".into());}
                (true,y*2.,x/y,o)
            },
            _=>return Err("E_EXPORT: actual conventional camera projection".into()),
        };
        let near=float(number(&spec["znear"])?);let far=float(number(&spec["zfar"])?);
        if !near.is_finite()||!far.is_finite()||!((1./4096.)..=4096.).contains(&aspect)||near<=0.||far<=near{
            return Err("E_EXPORT: actual conventional camera frustum".into());
        }
        Ok(Self{eye,axes,near,far,extent,aspect,ortho})
    }
    fn native(&self)->Result<Value>{
        Ok(json!({"position":self.eye,"target":self.eye,"up":self.axes[1],"near":self.near,"far":self.far,
            "fixedLookDirection":self.axes[2].map(|v|-v),
            "projection":if self.ortho{"orthographic"}else{"perspective"},
            "height":if self.ortho{Some(self.extent)}else{None},
            "verticalFovDegrees":if self.ortho{None}else{Some(self.extent.to_degrees())}}))
    }
}
fn read(doc:&Value,scene:usize,c:&AtomicBool)->Result<Option<(usize,usize,View)>>{
    let Some(nodes)=doc["nodes"].as_array()else{return Ok(None);};
    let mut camera=None;
    for (n,node) in nodes.iter().enumerate(){
        if c.load(Ordering::Relaxed){return Err("E_CANCELLED: production camera incidence walk".into());}
        if node["name"]!=NAME{continue;}
        if camera.is_some()||node.as_object().is_none_or(|fields|fields.len()!=3){
            return Err("E_EXPORT: expected one independent production camera node".into());
        }
        let at=index(&node["camera"])?;
        let projection=row(&doc["cameras"])?.get(at).ok_or("E_EXPORT: production camera projection index")?;
        let selected=row(&doc["scenes"])?.get(scene).ok_or("E_EXPORT: conventional production camera scene index")?;
        if row(&selected["nodes"])?.iter().filter(|v|v.as_u64()==Some(n as u64)).count()!=1{continue;}
        camera=Some((n,at,View::from_glb(node,projection)?));
    }
    if let Some((n,_,_))=&camera{
        let targets=doc["animations"].as_array().into_iter().flatten()
            .flat_map(|animation|animation["channels"].as_array().into_iter().flatten());
        for target in targets{
            if c.load(Ordering::Relaxed){return Err("E_CANCELLED: production camera animation incidence walk".into());}
            if target["target"]["node"].as_u64()==Some(*n as u64){
                return Err("E_EXPORT: unsupported animation of static production framing".into());
            }
        }
        for node in nodes{
            if c.load(Ordering::Relaxed){return Err("E_CANCELLED: production camera parent incidence walk".into());}
            if node["children"].as_array().is_some_and(|v|v.iter().any(|x|x.as_u64()==Some(*n as u64))){
                return Err("E_EXPORT: production camera root is also parented".into());
            }
        }
    }
    Ok(camera)
}
pub(crate) fn read_scene_camera(doc:&Value,raw:&[u8],scene:usize,c:&AtomicBool)->Result<Option<Value>>{
    if let Some(camera)=path::read_scene(doc,raw,scene,c)?{return Ok(Some(camera));}
    read(doc,scene,c)?.map(|(_,_,view)|Ok(json!({"camera":view.native()?,"aspectRatio":view.aspect}))).transpose()
}
fn verify(source:&Value,expected:&View,original:&Value,raw:&[u8],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut actual=document(raw,b,c)?;
    let scene=index(&actual["scene"])?;
    let (n,i,view)=read(&actual,scene,c)?.ok_or("E_EXPORT: production camera not reachable from alternate")?;
    let count=row(&original["nodes"])?.len();let roots=row(&original["scenes"][scene]["nodes"])?.len();
    if n!=count||i!=0||row(&actual["nodes"])?.len()!=count+1||row(&actual["scenes"][scene]["nodes"])?.len()!=roots+1
        ||row(&actual["cameras"])?.len()!=1{
        return Err("E_EXPORT: added standard camera changed original scene incidence".into());
    }
    let basis=expected.axes.into_iter().zip(view.axes).map(|(a,b)|length(sub(a,b))).fold(0.,f64::max);
    let extent=relative(view.extent,expected.extent).max(relative(view.aspect,expected.aspect));
    if expected.eye!=view.eye||expected.near!=view.near||expected.far!=view.far||expected.ortho!=view.ortho||basis>2e-6||extent>2e-6{
        return Err("E_EXPORT: conventional camera changed the source eye, basis, or projection".into());
    }
    let native=crate::scene_asset::production_camera_basis(&view.native()?)?;
    let source=crate::scene_asset::production_camera_basis(&source["camera"])?;
    let native_basis=native.into_iter().zip(source)
        .map(|(a,b)|length(sub(a.map(f64::from),b.map(f64::from)))).fold(0.,f64::max);
    if native_basis>3e-6{return Err("E_EXPORT: independent native camera replay changed the source viewing axes".into());}
    actual["nodes"].as_array_mut().ok_or("E_EXPORT: camera node array")?.pop();
    actual["scenes"][scene]["nodes"].as_array_mut().ok_or("E_EXPORT: camera scene roots")?.pop();
    actual.as_object_mut().ok_or("E_EXPORT: GLB camera document")?.remove("cameras");
    if actual!=*original{return Err("E_EXPORT: portable camera rewrote another authored GLB field".into());}
    Ok(json!({"state":"independently-reopened-static-production-camera","maximumDecodedBasisVectorError":basis,
        "maximumNativeViewingAxisError":native_basis,"maximumRelativeFrustumError":extent,"sourceAspectRatio":expected.aspect,"exactDecodedEyeAndClipPlanes":true,
        "pixelEquivalence":false,"viewerAutomaticallySelectsCamera":false}))
}
pub(super) fn extend(source:&Value,timeline:&Value,base:&[u8],b:&mut Budget,c:&AtomicBool)->Result<(Vec<u8>,Value)>{
    if !source["dolly"].is_null(){return path::extend(source,timeline,base,b,c);}

    let baseline=b.live_bytes;
    let result=(||->Result<_>{
        b.charge(4096,c)?;b.reserve(8192)?;
        let view=View::from_source(source)?;
        let original=document(base,b,c)?;
        if original.get("cameras").is_some(){return Err("E_BINDING: an existing conventional camera authority cannot be overwritten".into());}
        b.reserve(crate::native_program::value_bytes(&original,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
        let mut next=original.clone();
        let scene=index(&next["scene"])?;
        let n=row(&next["nodes"])?.len();
        let [a,u,z]=view.axes;let p=view.eye;
        let matrix=[a[0],a[1],a[2],0.,u[0],u[1],u[2],0.,z[0],z[1],z[2],0.,p[0],p[1],p[2],1.];
        next["nodes"].as_array_mut().ok_or("E_EXPORT: actual camera node catalog")?
            .push(json!({"name":NAME,"matrix":matrix,"camera":0}));
        next["scenes"][scene]["nodes"].as_array_mut().ok_or("E_EXPORT: actual camera scene root")?.push(json!(n));
        next["cameras"]=json!([if view.ortho{
            json!({"type":"orthographic","orthographic":{"xmag":view.extent*view.aspect*0.5,"ymag":view.extent*0.5,"znear":view.near,"zfar":view.far}})
        }else{
            json!({"type":"perspective","perspective":{"yfov":view.extent,"aspectRatio":view.aspect,"znear":view.near,"zfar":view.far}})
        }]);
        let binary=section(base)?.1;
        let (_,extent)=crate::native_program::canonical_extent(&next,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        let size=u64::try_from(binary.len())?;
        b.reserve(extent.checked_mul(3).and_then(|v|v.checked_add(size)).ok_or("E_LIMIT: conventional camera and original binary retention")?)?;
        b.charge(extent.checked_mul(2).and_then(|v|v.checked_add(size)).ok_or("E_LIMIT: conventional camera serialization")?,c)?;
        let mut text=serde_json::to_vec(&next)?;padded(&mut text,b' ');
        let len=20usize.checked_add(text.len()).and_then(|v|v.checked_add(binary.len())).ok_or("E_LIMIT: conventional camera GLB length")?;
        let mut out=Vec::new();out.try_reserve_exact(len)?;
        out.extend_from_slice(b"glTF");out.extend_from_slice(&2u32.to_le_bytes());out.extend_from_slice(&u32::try_from(len)?.to_le_bytes());
        out.extend_from_slice(&u32::try_from(text.len())?.to_le_bytes());out.extend_from_slice(b"JSON");
        out.extend(text);out.extend_from_slice(binary);
        if section(&out)?.1!=binary{return Err("E_EXPORT: conventional camera rewrote original binary accessors".into());}
        let proof=verify(source,&view,&original,&out,b,c)?;Ok((out,proof))
    })();
    b.live_bytes=baseline;
    if let Ok((out,proof))=&result{
        b.reserve(u64::try_from(out.capacity())?.checked_add(crate::native_program::value_bytes(proof,b.max_bytes,0)?)
            .ok_or("E_LIMIT: retained portable camera witness")?)?;
    }
    result
}

#[cfg(test)]
mod fixtures{
    use super::*;
    fn bytes(doc:&Value)->Vec<u8>{
        let mut text=serde_json::to_vec(doc).unwrap();padded(&mut text,b' ');
        let mut raw=b"glTF".to_vec();raw.extend_from_slice(&2u32.to_le_bytes());
        raw.extend_from_slice(&u32::try_from(20+text.len()).unwrap().to_le_bytes());
        raw.extend_from_slice(&u32::try_from(text.len()).unwrap().to_le_bytes());
        raw.extend_from_slice(b"JSON");raw.extend(text);raw
    }
    #[test]
    fn production_projection_reopens_from_core_nodes_and_rejects_an_animated_or_detached_camera(){
        let c=AtomicBool::new(false);
        let base=json!({"asset":{"version":"2.0"},"scene":0,"scenes":[{"nodes":[0]}],
            "nodes":[{"name":"Original scene root"}]});
        for projection in ["perspective","orthographic"]{
            let source=json!({"width":1920,"height":1080,"camera":{"projection":projection,
                "position":[1.25,4.2,2.0],"target":[0.0,0.1,0.2],"up":[0.0,1.0,0.0],
                "near":0.1,"far":1000.0,"verticalFovDegrees":52.0,"height":3.0}});
            let mut b=Budget::new(4_000_000,1_000_000);
            let (raw,proof)=extend(&source,&Value::Null,&bytes(&base),&mut b,&c).unwrap();
            assert_eq!(proof["state"],"independently-reopened-static-production-camera");
            let mut actual:Value=serde_json::from_slice(section(&raw).unwrap().0).unwrap();
            let portable=read_scene_camera(&actual,&raw,0,&c).unwrap().unwrap();
            assert_eq!(portable["camera"]["projection"],projection);
            assert!((portable["aspectRatio"].as_f64().unwrap()-16./9.).abs()<1e-6);
            let mut different=actual.clone();
            different["cameras"][0][projection]["zfar"]=json!(200.0);
            let plan=View::from_source(&source).unwrap();
            assert!(verify(&source,&plan,&base,&bytes(&different),&mut b,&c).is_err());
            actual["animations"]=json!([{"channels":[{"target":{"node":1,"path":"translation"}}]}]);
            assert!(read_scene_camera(&actual,&raw,0,&c).is_err());
            actual["animations"]=Value::Null;
            actual["scenes"][0]["nodes"]=json!([0]);
            assert!(read_scene_camera(&actual,&raw,0,&c).unwrap().is_none());
        }
    }
}
