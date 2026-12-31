//! A portable sample-and-hold projection of the completed E04 joint curves.
//! No world placement, inferred character labels, camera, scene or audio track
//! is smuggled into this local rig. Page boundaries never change timestamps.
use super::*;
use std::sync::atomic::AtomicBool;

fn clock(i:usize,fps:usize)->Result<f32>{
    let t=i as f64/fps as f64;
    let mut stored=t as f32;
    // STEP at frame i must select i, not i-1 if binary32 rounded upward.
    // The upper bound keeps adjacent frame windows disjoint.
    if (stored as f64)*fps as f64>i as f64{stored=f32::from_bits(stored.to_bits()-1)}
    let product=(stored as f64)*fps as f64;
    if !product.is_finite()||product>i as f64||i as f64-product>=0.5{
        return Err("E_CLOCK: binary32 cannot preserve this Animation sample grid".into())
    }
    Ok(stored)
}

fn rotation(angles:Vec3)->Result<[f32;4]>{
    let [x,y,z]=angles;
    let [cx,sx]=turn(x/2.);let [cy,sy]=turn(y/2.);let [cz,sz]=turn(z/2.);
    let q=[sx*cy*cz-cx*sy*sz,cx*sy*cz+sx*cy*sz,cx*cy*sz-sx*sy*cz,cx*cy*cz+sx*sy*sz].map(|v|v as f32);
    // Reconstruct the projected basis from the actual four stored floats.
    // Typical engine readers normalize; also require the raw unit product.
    let [x,y,z,w]=q.map(f64::from);
    let out=[[1.-2.*(y*y+z*z),2.*(x*y+z*w),2.*(x*z-y*w)],
        [2.*(x*y-z*w),1.-2.*(x*x+z*z),2.*(y*z+x*w)],
        [2.*(x*z+y*w),2.*(y*z-x*w),1.-2.*(x*x+y*y)]];
    let actual=Matrix{axes:ID,origin:ZERO}.compose(ZERO,angles);
    need((x*x+y*y+z*z+w*w-1.).abs()<=1e-6&&
        out.iter().flatten().zip(actual.axes.iter().flatten()).all(|(a,b)|(a-b).abs()<=1e-6))?;
    Ok(q)
}

fn vector(src:&[u8],i:usize)->Result<Vec3>{
    let mut out=ZERO;
    for d in 0..3{
        let k=i*12+4*d;
        out[d]=f64::from(f32::from_le_bytes(src[k..k+4].try_into()?));
    }
    need(out.iter().all(|v|v.is_finite()))?;
    Ok(out)
}

pub(crate) fn emit(q:&Value,mut result:Value,memory:u64,b:&mut Budget<'_>,cancel:&AtomicBool)->Result<Value>{
    let frames=positive(&q["duration"])?;
    let fps=positive(&q["fps"])?;
    let original=positive(&q["binaryBytes"])?;
    need((2..i32::MAX as usize).contains(&frames)&&fps<=65535&&original<=u32::MAX as usize&&original%4==0)?;
    let samples=frames+1;
    let (_,extra)=layout(q)?;
    let scratch=memory.checked_sub(extra as u64+65536).ok_or("E_RESOURCE_EXHAUSTED: E04 local rig workspace")?;
    let rig=Rig::read(&q["skin"],frames,b)?;
    let shapes=rig.morph.iter().chain(&rig.additional).collect::<Vec<_>>();
    let multi=!rig.additional.is_empty();
    let geometry=shapes.iter().map(|s|(s.brush.vertices,s.brush.push)).collect::<Vec<_>>();
    let targets=rig.bones.iter().enumerate().filter_map(|(i,j)|(!j.keys.is_empty()).then_some(i)).collect::<Vec<_>>();
    let driven=q["skin"]["morph"].get("response").is_some();
    if !driven&&!shapes.iter().any(|s|s.changes(rig.smooth))&&!rig.bones.iter().any(|joint|{
        let base=joint.sample(0,rig.smooth);
        joint.keys.iter().any(|key|key.angles!=base)
    }){return Err("E_UNAVAILABLE: add a changing pivot pose or shape before exporting a rig clip".into())}
    let mut tail=product(&[samples,4+targets.len()*16+4*shapes.len()])?;
    let mut descriptors=Vec::new();
    for &(vertices,push) in &geometry{
        let pair=product(&[vertices,24])?;
        need(pair<=original)?;
        tail=tail.checked_add(pair).ok_or("E_LIMIT: E04 shape streams")?;
        descriptors.push(json!({"vertices":vertices,"delta":push,"type":"POSITION+NORMAL","interpolation":"STEP"}));
    }
    if multi{result["morphs"]=json!(descriptors);}
    else if let Some(descriptor)=descriptors.first(){result["morph"]=descriptor.clone();}
    let bin=original.checked_add(tail).filter(|v|*v<=u32::MAX as usize).ok_or("E_LIMIT: GLB clip length")?;
    for field in ["sourceSha256","plan","cutEvidence"]{
        let id=operative::field(q,field)?;
        need(id.len()==64&&id.bytes().all(|ch|ch.is_ascii_hexdigit()))?;
    }
    let schema=if multi{"e04.pivot-clip/3"}else if shapes.is_empty(){"e04.pivot-clip/1"}else{"e04.pivot-clip/2"};
    let scope=digest(&serde_json::to_vec(&json!([schema,q["expected"],q["plan"],q["sourceSha256"],
        q["cutEvidence"],q["skin"],frames,fps,original]))?);
    result["scope"]=json!(scope);
    result["samples"]=json!(samples);
    result["mime"]=json!("model/gltf-binary");
    result["tailBytes"]=json!(tail);
    result["sourceSha256"]=q["sourceSha256"].clone();
    if q["mode"]=="pivot-header"{
        let n=positive(&q["json"]["bytes"])?;
        if n%4!=0||n as u64>scratch/4{return Err("E_RESOURCE_EXHAUSTED: direct GLB JSON".into())}
        let source=unpack(&q["json"],n,b)?;
        let mut wk=crate::owned_inference::Budget::new(scratch/2,b.limits.work.saturating_sub(b.work));
        let prefix=crate::owned_codec::pivot_glb::header_multiple(&source,original,rig.bones.len(),&targets,samples,
            clock(frames,fps)?,tail,&geometry,&mut wk,cancel);
        b.record_observed(wk.work,0,false)?;
        let prefix=prefix?;
        if prefix.len()as u64>scratch/12{return Err("E_RESOURCE_EXHAUSTED: signed GLB header".into())}
        b.charge(prefix.len()as u64*32,0)?;
        result["binaryBytes"]=json!(bin);
        result["bytes"]=json!(bin+prefix.len());
        result["targets"]=json!(targets);
        result["prefixBytes"]=json!(prefix.len());
        result["sha256"]=json!(digest(&prefix));
        result["data"]=json!(encode(&prefix));
    }else{
        need(q["scope"]==scope&&q["mode"]=="pivot-page")?;
        let lane=usize::try_from(q["lane"].as_u64().ok_or("E_TYPE: pivot lane")?)?;
        let start=usize::try_from(q["start"].as_u64().ok_or("E_TYPE: pivot sample")?)?;
        let count=positive(&q["count"])?;
        let extra=lane.saturating_sub(targets.len());
        need(extra==0||(!shapes.is_empty()&&extra<=1+2*shapes.len()))?;
        let index=extra.saturating_sub(2)/2;
        let normal=extra>=2&&extra%2==1;
        let rows=if extra<=1{samples}else{shapes.get(index).ok_or("E_BINDING: missing target")?.brush.vertices};
        need(start<rows&&count<=rows-start)?;
        let width=if extra>=2{12}else if extra==1{4*shapes.len()}else if lane==0{4}else{16};
        let extent=product(&[count,width])?;
        let reserved=if extra>=2{32}else{12};
        if extent as u64>scratch/reserved{return Err("E_RESOURCE_EXHAUSTED: rig clip page".into())}
        let drive=if extra==1{
            let begin=start.min(frames-1);
            shape_clock::Window::read(q,&q["skin"],begin,(start+count).min(frames)-begin,frames,b)?
        }else{need(q.get("shapeWindow").is_none())?;None};
        let positions=if extra>=2{unpack(&q["positions"],extent,b)?}else{Vec::new()};
        let normals=if normal{unpack(&q["normals"],extent,b)?}else{Vec::new()};
        let mut block=Vec::new();block.try_reserve_exact(extent)?;
        for i in start..start+count{
            if i%128==0{b.check()?;}
            b.charge(if lane==0{512}else{3072},0)?;
            if lane==0{block.extend_from_slice(&clock(i,fps)?.to_le_bytes())}
            else if extra!=0{
                if extra==1{
                    let frame=i.min(frames-1);
                    for (ordinal,shape) in shapes.iter().enumerate(){
                        let mut weight=shape.sample(frame,rig.smooth);
                        if ordinal==0{if let Some(window)=&drive{weight=window.apply(frame,weight)?;}}
                        need((0.0..=1.0).contains(&weight))?;
                        block.extend_from_slice(&weight.to_le_bytes());
                    }
                }else{
                    let point=vector(&positions,i-start)?;
                    let brush=&shapes.get(index).ok_or("E_BINDING: missing E04 pose target")?.brush;
                    if i==brush.index{need(point==brush.center)?;}
                    let v=if !normal{
                        let delta=brush.delta(point);
                        need(point.iter().zip(delta).all(|(x,d)|((*x+f64::from(d))as f32).is_finite()))?;
                        delta
                    }else{brush.normal_delta(point,vector(&normals,i-start)?)?};
                    for scalar in v{block.extend_from_slice(&scalar.to_le_bytes());}
                }
            }else{
                let track=&rig.bones[targets[lane-1]];
                let angles=track.sample(i.min(frames-1),rig.smooth);
                for scalar in rotation(angles)?{block.extend_from_slice(&scalar.to_le_bytes());}
            }
        }
        result["lane"]=json!(lane);
        if lane!=0&&extra==0{result["pivot"]=json!(targets[lane-1]);}
        if extra!=0{result["track"]=json!(if extra==1{"weight"}else if normal{"normal"}else{"position"});
            if multi&&extra>=2{result["shape"]=json!(index);}}
        result["start"]=json!(start);result["count"]=json!(count);
        result["sha256"]=json!(digest(&block));result["data"]=json!(encode(&block));
    }
    b.output(&result)?;
    Ok(result)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn real_frame_rates_never_round_a_step_into_the_next_sample(){
        for fps in [23,24,25,30,60,120,65535]{
            let mut before=-1.;
            for i in 0..=45*fps{
                let time=clock(i,fps).unwrap();
                assert!(time>before&&(time as f64)*(fps as f64)<=i as f64);
                before=time;
            }
        }
        assert!(clock(16_777_217,1).is_err());
    }
    #[test]fn rotations_reopen_in_gl_tf_xyzw_order(){
        let [x,y,z,w]=rotation([0.,0.,90.]).unwrap();
        assert_eq!([x,y],[0.,0.]);
        assert!((z-std::f32::consts::FRAC_1_SQRT_2).abs()<1e-6&&z==w);
        rotation([-60.,80.,20.]).unwrap();
    }
}
