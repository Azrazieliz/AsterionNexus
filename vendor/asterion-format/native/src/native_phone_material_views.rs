//! E03: observe the material actually applied by each sealed GLB. The
//! producer receives no camera, texture, joint mapping, or reference image.
//! Use the shipped renderer's unlit material view, not lighting, UV layout
//! similarity or the mere presence of an image. Differently unwrapped
//! meshes can reproduce the same visible surface.
use super::{AtomicBool,Budget,Result,Value,Workspace};
use crate::scene_asset::{NativeAsset,NativeView,RenderBudget};
use serde_json::json;
use std::cell::Cell;

const CAMERAS:[(f64,f64);4]=[(0.25,0.12),(1.8,0.20),(-1.4,-0.15),(3.25,0.10)];
pub(super) struct Views{planes:Vec<Vec<u8>>,detail:bool}

pub(super) fn check_uv(primitive:&gltf::Primitive<'_>,bin:&[u8],count:usize,faces:&[[usize;3]],
                     b:&mut Workspace,c:&AtomicBool)->Result<()>{
    let texture=primitive.material().pbr_metallic_roughness().base_color_texture()
        .ok_or("E_EVIDENCE: material review requires an actual base-color texture")?;
    let mut set=texture.tex_coord();
    if let Some(transform)=texture.texture_transform(){
        if transform.scale().iter().any(|x|!x.is_finite()||*x==0.){
            return Err("E_SHAPE: collapsed material texture transform".into())
        }
        set=transform.tex_coord().unwrap_or(set);
    }
    let reader=primitive.reader(|buffer|if buffer.index()==0{Some(bin)}else{None});
    let coords=reader.read_tex_coords(set).ok_or("E_BINDING: active texture coordinate set")?.into_f32();
    if primitive.get(&gltf::Semantic::TexCoords(set)).map(|a|a.count())!=Some(count){
        return Err("E_SHAPE: incomplete active texture coordinates".into())
    }
    let bytes=u64::try_from(count)?.checked_mul(16).ok_or("E_LIMIT: UV extent")?;
    b.reserve(bytes)?;
    let mut uv=Vec::new();uv.try_reserve_exact(count)?;
    for v in coords{
        b.charge(32,c)?;
        if uv.len()>=count||v.iter().any(|x|!x.is_finite()){return Err("E_RANGE: material UV".into())}
        uv.push(v.map(f64::from));
    }
    if uv.len()!=count{return Err("E_SHAPE: missing material UVs".into())}
    for &[i,j,k] in faces{
        b.charge(64,c)?;
        let (p,q,r)=(uv[i],uv[j],uv[k]);
        if (q[0]-p[0])*(r[1]-p[1])==(q[1]-p[1])*(r[0]-p[0]){
            return Err("E_SHAPE: collapsed face in the active material UV set".into())
        }
    }
    drop(uv);b.release(bytes);
    Ok(())
}

pub(super) fn observe(raw:&[u8],side:u32,b:&mut Workspace,c:&AtomicBool)->Result<Views>{
    let pixels=u64::from(side).checked_mul(u64::from(side)).filter(|n|*n>0&&*n<=u64::from(u32::MAX)/4)
        .ok_or("E_LIMIT: material grid extent")?;
    // One asset, one live pose, one live raster. Keep only the four RGBA
    // planes for comparison. No JPEG/PNG re-encoding or viewer thumbnails.
    b.reserve(pixels*16+4096)?;
    let free=usize::try_from(b.max_bytes.checked_sub(b.live_bytes)
        .ok_or("E_RESOURCE_EXHAUSTED: material working set")?)?;
    let mut budget=RenderBudget{resource_bytes:raw.len(),decoded_bytes:free,vertices:free/12,triangles:free/12,
        texture_pixels:free/4,nodes:free/64,fragment_work:b.max_work.saturating_sub(b.work)};
    let used=Cell::new(0);
    let asset=NativeAsset::load_observed(raw,&json!({"scene":0}),json!({}),&budget,c,&used);
    b.charge(used.get(),c)?;
    let asset=asset?;
    if !asset.describe()["portableProductionCamera"].is_null(){
        return Err("E_SCOPE: the independent material views cannot use an embedded camera".into())
    }
    // A skinned pose can retain the original scene through the draw.
    budget.decoded_bytes=free.checked_sub(usize::try_from(asset.resident_bytes()?)?)
        .ok_or("E_RESOURCE_EXHAUSTED: material scene and independent posed view")?;
    let mut planes=Vec::with_capacity(CAMERAS.len());let mut detail=false;
    for (yaw,pitch) in CAMERAS{
        b.charge(96*pixels,c)?;
        let view=NativeView::from_value(&json!({"mode":"material","yaw":yaw,"pitch":pitch,"zoom":1.0,
            "background":[0,0,0,0]}))?;
        budget.fragment_work=b.max_work.saturating_sub(b.work);
        let mut work=0;
        let result=asset.render_observed(side,side,&view,&budget,c,64,&mut work);
        b.charge(work,c)?;
        let rendered=result?;
        let plane=rendered.rgba();
        if rendered.resident_bytes()? > budget.decoded_bytes as u64||plane.len()as u64!=pixels*4{
            return Err("E_RESOURCE_EXHAUSTED: full material raster".into())
        }
        let mut seen=false;let mut image=Vec::new();image.try_reserve_exact(plane.len())?;
        for (i,p) in plane.chunks_exact(4).enumerate(){
            if i%4096==0{b.charge(0,c)?;}
            image.extend_from_slice(p);
            if p[3]==0{continue}
            seen=true;
            for step in [1,side as usize]{
                if i<step||step==1&&i%side as usize==0{continue}
                let at=(i-step)*4;
                if plane[at+3]!=0&&p[..3]!=plane[at..at+3]{detail=true}
            }
        }
        if !seen{return Err("E_EVIDENCE: no visible material in one required view".into())}
        planes.push(image);
    }
    Ok(Views{planes,detail})
}

pub(super) fn reference(views:&Views)->Result<()>{
    if !views.detail{return Err("E_EVIDENCE: reference shows no interior material variation".into())}
    Ok(())
}

// Independently guard coverage, each channel, opacity, horizontal and
// vertical signed gradients and the worst displayed RGB sample. Never
// dilute them with background pixels or with another camera's results.
fn errors(a:&[u8],z:&[u8],side:usize,b:&mut Budget<'_>)->Result<[f64;8]>{
    if side.checked_mul(side).and_then(|n|n.checked_mul(4))!=Some(a.len())||a.len()!=z.len(){
        return Err("E_SHAPE: complete matched material grids required".into())
    }
    let mut union=0u64;let mut common=0u64;let mut sum=[0u64;4];let mut worst=0u8;
    let mut slopes=[0u64;2];let mut edges=[0u64;2];
    for (i,(p,q)) in a.chunks_exact(4).zip(z.chunks_exact(4)).enumerate(){
        if i%1024==0{b.charge((a.len()/4-i).min(1024)as u64*256,0)?;}
        if p[3]!=0||q[3]!=0{union+=1}
        if p[3]==0||q[3]==0{continue}
        common+=1;
        for k in 0..4{
            let d=p[k].abs_diff(q[k]);sum[k]+=u64::from(d);
            if k<3{worst=worst.max(d);}
        }
        for (axis,step) in [1,side].into_iter().enumerate(){
            if i<step||axis==0&&i%side==0{continue}
            let at=(i-step)*4;
            if a[at+3]==0||z[at+3]==0{continue}
            edges[axis]+=1;
            for k in 0..3{
                let u=i16::from(p[k])-i16::from(a[at+k]);
                let v=i16::from(q[k])-i16::from(z[at+k]);
                slopes[axis]+=u64::from(u.abs_diff(v));
            }
        }
    }
    if common==0||edges.contains(&0){return Err("E_EVIDENCE: no shared material interior on both axes".into())}
    let tone=sum.map(|v|v as f64/(common as f64*255.));
    let gradient=|i:usize|slopes[i]as f64/(edges[i]as f64*3.*510.);
    Ok([1.-common as f64/union as f64,tone[0],tone[1],tone[2],tone[3],gradient(0),gradient(1),f64::from(worst)/255.])
}

pub(super) fn compare(a:&Views,z:&Views,side:usize,target:&Value,artifact:&Value,b:&mut Budget<'_>)->Result<Value>{
    let mut views=Vec::new();
    for (x,y) in a.planes.iter().zip(&z.planes){views.push(errors(x,y,side,b)?);}
    if views.len()!=CAMERAS.len(){return Err("E_INCOMPLETE: material views".into())}
    Ok(json!({"cells":side,"reference":target["glb"],"output":artifact["sha256"],"views":views,"detail":z.detail}))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn changed_uv_presentation_and_alpha_cannot_hide_behind_matching_mesh(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&c);
        let a=[10,20,30,255,90,20,30,255,10,20,30,255,90,20,30,255];
        assert_eq!(errors(&a,&a,2,&mut b).unwrap(),[0.;8]);
        let mut z=a;z[..4].copy_from_slice(&[90,20,30,200]);z[4]=10;
        let v=errors(&a,&z,2,&mut b).unwrap();
        assert_eq!(v[0],0.);assert_eq!(v[2],0.);
        for i in [1,4,5,6,7]{assert!(v[i]>0.);}
        assert!(errors(&a,&[0;16],2,&mut b).is_err());
    }
}
