//! Projection of E04's learned scene plates. A deliberately declared
//! focal plane (in half-image-height units), not inferred 3D geometry.
//! Unsupported sight lines have transparent coverage, never invented pixels.
use super::*;
#[path="native_animation_joints.rs"]mod joints;
#[path="native_animation_hold.rs"]mod hold;
#[path="native_animation_pulse.rs"]mod pulse;
#[path="native_animation_optics.rs"]pub(super) mod motion;
#[path="native_animation_staging.rs"]pub(super) mod staging;
#[path="native_animation_surface.rs"]pub(super) mod surface;

fn unit(v:[f64;3])->Result<[f64;3]>{
    let norm=libm::sqrt(v[0]*v[0]+v[1]*v[1]+v[2]*v[2]);
    if !norm.is_finite()||norm<=0.{return Err("E_GEOMETRY: camera axis".into())}
    Ok(v.map(|n|n/norm))
}
fn cross(a:[f64;3],b:[f64;3])->[f64;3]{
    [a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0]]
}
fn pose(v:&Value)->Result<[f64;7]>{
    let row=v.as_array().filter(|v|v.len()==7).ok_or("E_SHAPE: Animation camera eye, depth, aim, roll and lens")?;
    let mut p=[0.;7];
    for (n,item) in p.iter_mut().zip(row){*n=finite(item)?}
    if p[2]<=0.||p[6]<=0.||p[6]>=180.{return Err("E_RANGE: perspective distance or vertical field".into())}
    Ok(p)
}
fn pixel(plate:&[u8],w:usize,h:usize,x:f64,y:f64)->[u8;4]{
    let a=x.floor()as usize;let c=y.floor()as usize;
    let dx=x-a as f64;let dy=y-c as f64;
    let mut sample=[0.;4];
    for (px,u) in [(a,1.-dx),((a+1).min(w-1),dx)]{
        for (py,v) in [(c,1.-dy),((c+1).min(h-1),dy)]{
            let i=(py*w+px)*4;let weight=u*v*plate[i+3]as f64;
            for k in 0..3{sample[k]+=weight*plate[i+k]as f64}
            sample[3]+=weight;
        }
    }
    let mut result=[0;4];
    if sample[3]>0.{
        for k in 0..3{result[k]=(sample[k]/sample[3]).round()as u8}
        result[3]=sample[3].round()as u8;
    }
    result
}
fn project(plate:&[u8],w:usize,h:usize,p:[f64;7],stage:&mut staging::Stage,
        mesh:Option<&[u8]>,coverage:&mut [u64;2],b:&mut Budget<'_>)->Result<(Vec<u8>,usize)>{
    if w==0||h==0||plate.len()!=product(&[w,h,4])?{return Err("E_SHAPE: camera plate".into())}
    let neutral=p==[0.,0.,1.,0.,0.,0.,90.];
    if neutral&&stage.len()==0&&mesh.is_none(){
        b.charge(plate.len()as u64,0)?;
        return Ok((plate.to_vec(),0))
    }
    let [x,y,depth,ax,ay,roll,field]=p;
    let forward=unit([ax-x,ay-y,depth])?;
    let right=unit(cross([0.,1.,0.],forward))?;
    let down=cross(forward,right);
    let tangent=libm::tan(field.to_radians()*0.5);
    let c=libm::cos(roll.to_radians());let s=libm::sin(roll.to_radians());
    let aspect=w as f64/h as f64;
    let mut out=Vec::new();out.try_reserve_exact(plate.len())?;let mut outside=0usize;
    let row_cost=u64::try_from(product(&[w,stage.len().checked_add(1).ok_or("E_LIMIT: E04 tracks")?,384])?)?;
    for row in 0..h{
        b.charge(if stage.len()==0&&mesh.is_none(){w as u64*256}else{row_cost},0)?;b.check()?;
        let dv=((row as f64+0.5)*2./h as f64-1.)*tangent;
        for col in 0..w{
            let du=((col as f64+0.5)*2./w as f64-1.)*tangent*aspect;
            let ray=|i:usize|forward[i]+right[i]*(du*c-dv*s)+down[i]*(du*s+dv*c);
            let rz=ray(2);
            let u=((x+depth*ray(0)/rz)/aspect+1.)*0.5;
            let v=(y+depth*ray(1)/rz+1.)*0.5;
            if rz<=0.{outside+=1;out.extend_from_slice(&[0;4]);continue}
            let beyond=!(0.0..1.0).contains(&u)||!(0.0..1.0).contains(&v);
            let mut color=if beyond{[0;4]}else if neutral{
                let start=(row*w+col)*4;
                plate[start..start+4].try_into()?
            }else{
                let sx=(u*w as f64-0.5).clamp(0.,(w-1)as f64);
                let sy=(v*h as f64-0.5).clamp(0.,(h-1)as f64);
                pixel(plate,w,h,sx,sy)
            };
            let mut surface=None;
            if let Some(data)=mesh{
                let start=(row*w+col)*8;
                if data[start+7]==255{
                    let z=f32::from_le_bytes(data[start..start+4].try_into()?)as f64;
                    if z<=-depth{return Err("E_GEOMETRY: E03 depth behind camera".into())}
                    surface=Some(z);
                    color.copy_from_slice(&data[start+4..start+8]);
                    coverage[0]+=1;
                }
            }
            let unblocked=if stage.len()!=0{
                let (visible,clear)=stage.compose([x,y,depth],[ray(0)/rz,ray(1)/rz],w,h,color,surface);
                color=visible;clear
            }else{true};
            if surface.is_some()&&unblocked{coverage[1]+=1;}
            outside+=usize::from(beyond&&color[3]==0);
            out.extend_from_slice(&color);
        }
    }
    if outside==w*h{return Err("E_GEOMETRY: Animation camera misses the entire source plate".into())}
    Ok((out,outside))
}
/// Sample the exact same authored optical law for a full native 3D
/// source as the learned focal-plane projection. No duplicated host lens.
pub(super) fn general_rig_poses(q:&Value,w:usize,h:usize,first:usize,count:usize,b:&mut Budget<'_>)->Result<Vec<[f64;7]>>{
    let a=pose(&q["from"])?;let z=pose(&q["to"])?;let total=positive(&q["duration"])?;
    if q["focus"].is_object()||q["offset"].as_u64()!=Some(first as u64)||q["count"].as_u64()!=Some(count as u64)||first.checked_add(count).is_none_or(|v|v>total)||(total==1&&a!=z){return Err("E_CLOCK: exact shared general-rig camera window".into());}
    let mut path=motion::Path::read(q,total,a,z,w as f64/h as f64,b)?;
    let mut samples=Vec::new();samples.try_reserve_exact(count)?;
    for i in first..first+count{b.charge(2048,0)?;samples.push(path.at(i,b)?);}Ok(samples)
}
pub(super) fn window(q:&Value,w:usize,h:usize,frames:usize,mut result:Value,b:&mut Budget<'_>)->Result<Value>{
    let a=pose(&q["from"])?;let z=pose(&q["to"])?;
    let total=positive(&q["duration"])?;
    let offset=usize::try_from(q["offset"].as_u64().ok_or("E_CLOCK: shot offset")?)?;
    let count=positive(&q["count"])?;
    if count>frames||offset.checked_add(count).is_none_or(|n|n>total)||total>u32::MAX as usize||
        (total==1&&a!=z){
        return Err("E_CLOCK: E04 camera interval".into())
    }
    let stride=product(&[w,h,4])?;
    let aspect=w as f64/h as f64;
    let mut optics=motion::Path::read(q,total,a,z,aspect,b)?;
    if optics.custom(){result["cameraMotion"]=json!("keyed-staged/1");}
    if q["mode"]=="surface"{return surface::page(q,w,h,total,offset,count,&mut optics,result,b)}
    let depth=surface::depth(q,product(&[stride,count,2])?,b)?;
    let track=surface::watch::Recorded::open(q,count,b)?;
    let mut coverage=[0;2];
    let planes=super::super::canvas::bytes(operative::field(q,"plates")?,product(&[stride,count])?)?;
    let mut stage=staging::Stage::read(q,stride,total,optics.nearest,b)?;
    let mut pixels=Vec::new();pixels.try_reserve_exact(planes.len())?;
    let mut holes=Vec::new();holes.try_reserve_exact(count)?;
    for (i,frame) in planes.chunks_exact(stride).enumerate(){
        if optics.custom(){b.charge(2048,0)?;}
        let mut camera=optics.at(offset+i,b)?;
        if let Some(target)=&track{camera=target.adjust(i,camera,b)?;}
        stage.frame(offset+i,aspect,b)?;
        let mesh=depth.as_ref().map(|v|&v[i*stride*2..(i+1)*stride*2]);
        let (rgba,unseen)=project(frame,w,h,camera,&mut stage,mesh,&mut coverage,b)?;
        pixels.extend_from_slice(&rgba);holes.push(unseen);
    }
    optics.verify(&stage)?;
    b.charge(pixels.len()as u64*12,0)?;b.check()?;
    if stage.len()>0{
        result["projection"]=json!("perspective-staged-planes/1");
        result["stageEvidence"]=stage.evidence();
    }else{
        result["projection"]=json!("perspective-z0-plane/1");
    }
    if depth.is_some(){
        result["projection"]=json!("perspective-rigid-surface/1");
        result["surfaceEvidence"]=json!({"sha256":q["surface"]["sha256"],
            "sampled":coverage[0],"unblocked":coverage[1]});
        if let Some(pose)=q["surface"].get("skinPose"){
            result["projection"]=json!("perspective-pivot-skin/1");
            result["surfaceEvidence"]["skinPose"]=pose.clone();
            if let Some(digest)=q["surface"].get("weightDigest"){result["surfaceEvidence"]["weightDigest"]=digest.clone();}
            if let Some(digests)=q["surface"].get("additionalWeightDigests"){result["surfaceEvidence"]["additionalWeightDigests"]=digests.clone();}
            if track.is_some(){
                result["surfaceEvidence"]["watch"]=q["watch"].clone();
                result["surfaceEvidence"]["trackSha256"]=q["surface"]["tracking"]["sha256"].clone();
            }
        }
        if q["surface"].get("anchorWorld").is_some(){
            // depth() already checked the final page was complete and its
            // anchor is witnessed by the real projected position stream.
            result["surfaceEvidence"]["anchorObserved"]=q["surface"]["anchorObserved"].clone();
            result["surfaceEvidence"]["anchorWorld"]=q["surface"]["anchorWorld"].clone();
            if q["surface"].get("supportPlaneChecked").is_some(){
                result["surfaceEvidence"]["supportPlaneChecked"]=q["surface"]["supportPlaneChecked"].clone();
            }
        }
    }
    result["unobservedPixels"]=json!(holes);
    result["orderedRgba"]=json!(encode(&pixels));
    result["sha256"]=json!(format!("{:x}",Sha256::digest(&pixels)));
    b.output(&result)?;Ok(result)
}
