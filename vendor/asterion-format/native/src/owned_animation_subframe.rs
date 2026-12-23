//! Bounded E04 learned subframe frame extraction and independent reference
//! observation. Both anchors are reopened as actual signed conventional PNGs.
//! This observes a numerical interior sample, not all intervening points.
use crate::{owned_inference::Budget,Result};
use image::RgbaImage;
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::sync::atomic::AtomicBool;

fn extent(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_SHAPE: actual subframe extent")?)?)}
fn finite(v:&Value)->Result<f64>{v.as_f64().filter(|n|n.is_finite()).ok_or_else(||"E_NUMERIC: finite learned subframe raster sample".into())}
fn count(a:usize,z:usize)->Result<usize>{a.checked_mul(z).ok_or_else(||"E_LIMIT: actual subframe raster extent".into())}
fn scaled(n:usize,k:usize)->Result<u64>{Ok(u64::try_from(count(n,k)?)?)}
fn encoded(v:f64)->u8{((v.clamp(-1.,1.)+1.)*127.5).round_ties_even() as u8}
fn dims(p:&Value)->Result<(usize,usize,usize,usize)>{
    let s=p["mediaShape"].as_array().filter(|r|r.len()==5&&r[0]==1).ok_or("E_SHAPE: owned phase window media topology")?;
    let (ch,n,h,w)=(extent(&s[1])?,extent(&s[2])?,extent(&s[3])?,extent(&s[4])?);
    if !matches!(ch,1|3|4)||n<2||h==0||w==0{return Err("E_SHAPE: bounded learned native subframe dimensions".into());}
    Ok((ch,n,h,w))
}
fn digest(bytes:&[u8],b:&mut Budget,c:&AtomicBool)->Result<String>{
    let mut sha=Sha256::new();
    for piece in bytes.chunks(65536){b.charge((piece.len()as u64).div_ceil(4)+1,c)?;sha.update(piece);}
    Ok(format!("{:x}",sha.finalize()))
}
pub(crate) fn interpolate_noise(p:&Value,input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(1,c)?;
    let shape=p["latentShape"].as_array().filter(|v|v.len()==5&&v[0]==1).ok_or("E_SHAPE: owned subframe noise topology")?;
    let size=shape.iter().try_fold(1,|size,axis|count(size,extent(axis)?))?;
    let left=&input["left"];let right=&input["right"];
    if size==0||left["shape"]!=p["latentShape"]||right["shape"]!=p["latentShape"]{
        return Err("E_SHAPE: identical original phase-addressed noise topology".into());
    }
    let a=left["values"].as_array().filter(|v|v.len()==size).ok_or("E_SHAPE: full left phase noise")?;
    let z=right["values"].as_array().filter(|v|v.len()==size).ok_or("E_SHAPE: full next phase noise")?;
    let n=extent(&input["offset"]["numerator"])?;let d=extent(&input["offset"]["denominator"])?;
    let stride=extent(&p["codecFactor"])?;
    if d==0||d>extent(&p["maximumSubframeDenominator"])?||n>d||stride==0{
        return Err("E_CLOCK: subframe shift must stay within its admitted latent noise cell".into());
    }
    let u=n as f64/(d as f64*stride as f64);
    let v=1.-u;
    let toward=u*u*(3.-2.*u);let from=v*v*(3.-2.*v);
    b.reserve(scaled(size,64)?.checked_add(8192).ok_or("E_LIMIT: actual interpolated native noise")?)?;
    let mut values=Vec::new();values.try_reserve_exact(size)?;
    for (i,(a,z)) in a.iter().zip(z).enumerate(){
        if i%4096==0{b.charge(scaled((size-i).min(4096),16)?,c)?;}
        let a=finite(a)?;let z=finite(z)?;
        let v=if n==0{a}else if n==d&&stride==1{z}else{(a*from+z*toward).clamp(a.min(z),a.max(z))};
        if !v.is_finite(){return Err("E_NUMERIC: unresolved native phase-addressed noise interpolation".into());}
        values.push(json!(v));
    }
    let mut result=json!({"noise":{"shape":p["latentShape"],"values":null}});
    result["noise"]["values"]=Value::Array(values);
    Ok(result)
}
pub(crate) fn render_frame(p:&Value,input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(1,c)?;
    let (ch,n,h,w)=dims(p)?;
    let id=extent(&input["localFrame"])?;
    if id>=n||input["media"]["shape"]!=p["mediaShape"]{return Err("E_SCOPE: selected sample is outside the actual learned codec window".into());}
    let area=count(w,h)?;let available=count(count(ch,n)?,area)?;
    let values=input["media"]["values"].as_array().filter(|v|v.len()==available).ok_or("E_SHAPE: actual full learned decoder media")?;
    let raw=count(area,4)?;
    b.reserve(scaled(raw,24)?.checked_add(1<<20).ok_or("E_LIMIT: subframe PNG rendering workspace")?)?;
    let mut pixels=Vec::new();pixels.try_reserve_exact(raw)?;
    for pixel in 0..area{
        if pixel%4096==0{b.charge(scaled((area-pixel).min(4096),64)?,c)?;}
        for k in 0..4{
            let value=if k==3&&ch<4{255}else{
                let use_channel=if ch==1{0}else{k};
                encoded(finite(&values[(use_channel*n+id)*area+pixel])?)
            };
            pixels.push(value);
        }
    }
    b.charge(scaled(area,512)?,c)?;
    let png=crate::owned_codec::png(&pixels,w,h)?;
    let cap=extent(&p["maximumEncodedFrameBytes"])?;
    if png.len()>cap{return Err("E_RESOURCE_EXHAUSTED: actual learned subframe exceeds admitted PNG byte cap".into());}
    let sha256=digest(&png,b,c)?;
    b.reserve(scaled(png.len(),64)?.checked_add(8192).ok_or("E_LIMIT: learned subframe exact PNG projection")?)?;
    Ok(json!({"raster":{"bytes":{"nativeBytes":png},"mime":"image/png","sha256":sha256},"localFrame":id}))
}
pub(crate) fn spool(p:&Value,input:&Value,binding:&crate::operative::tasks::TaskReadBinding,namespace:&str,revision:&str,
    budget:&mut crate::operative::Budget<'_>)->Result<Value>{
    let raster=&input["raster"];
    let cap=extent(&p["maximumEncodedFrameBytes"])?;
    let octets=raster["bytes"]["nativeBytes"].as_array().filter(|v|v.len()>=8&&v.len()<=cap)
        .ok_or("E_LIMIT: bounded retained learned-rate PNG octets")?;
    let expected=raster["sha256"].as_str().filter(|v|v.len()==64).ok_or("E_TYPE: actual learned-rate PNG sha256")?;
    if !octets.iter().take(8).zip(b"\x89PNG\r\n\x1a\n").all(|(byte,sig)|byte.as_u64()==Some(u64::from(*sig))){
        return Err("E_TYPE: task spool needs actual independently observed PNG bytes".into());
    }
    let mut buffer=[0u8;4096];
    if budget.limits.memory_bytes<8192{return Err("E_RESOURCE_EXHAUSTED: bounded learned-rate PNG spool buffer".into());}
    let mut writer=binding.output_writer(namespace,revision,budget)?;
    for chunk in octets.chunks(buffer.len()){
        budget.charge(scaled(chunk.len(),4)?,0)?;
        for (byte,target) in chunk.iter().zip(&mut buffer){
            *target=u8::try_from(byte.as_u64().ok_or("E_TYPE: retained learned-rate octet")?)?;
        }
        writer.write(&buffer[..chunk.len()],budget)?;
    }
    let result=writer.finish(budget)?;
    if result["sha256"].as_str()!=Some(expected){return Err("E_INTEGRITY: retained learned-rate PNG does not match the observed bytes".into());}
    Ok(json!({"bytes":result,"sha256":expected,"mime":"image/png"}))
}
fn reopen(value:&Value,w:usize,h:usize,cap:usize,b:&mut Budget,c:&AtomicBool)->Result<RgbaImage>{
    let before=b.live_bytes;
    let result=(||->Result<RgbaImage>{
        let octets=value["bytes"]["nativeBytes"].as_array().filter(|v|!v.is_empty()&&v.len()<=cap)
            .ok_or("E_TYPE: actual bounded retained or learned PNG bytes")?;
        b.reserve((octets.len()as u64).checked_add(256).ok_or("E_LIMIT: source subframe byte workspace")?)?;
        let mut bytes=Vec::new();bytes.try_reserve_exact(octets.len())?;
        for piece in octets.chunks(4096){
            b.charge(scaled(piece.len(),3)?,c)?;
            for byte in piece{bytes.push(u8::try_from(byte.as_u64().ok_or("E_TYPE: native subframe PNG octet")?)?);}
        }
        let sha=digest(&bytes,b,c)?;
        if value["sha256"].as_str()!=Some(sha.as_str())||!bytes.starts_with(b"\x89PNG\r\n\x1a\n"){
            return Err("E_INTEGRITY: independently observed actual learned or retained PNG bytes hash/layout mismatch".into());
        }
        let area=count(w,h)?;
        let dimensions=(u32::try_from(w)?,u32::try_from(h)?);
        crate::owned_animation_phase_replay::admit_authored_png(&bytes,dimensions.0,dimensions.1,b,c)?;
        let decoded=crate::owned_video::decode_image(&bytes,image::ImageFormat::Png,area,area,Some(dimensions),b,c)?;
        if decoded.dimensions()!=dimensions||decoded.as_raw().len()!=count(area,4)?{
            return Err("E_SHAPE: actual PNG dimensions differ from pinned phase canvas".into());
        }
        Ok(decoded)
    })();
    b.live_bytes=before;
    if let Ok(frame)=&result{
        b.reserve(u64::try_from(frame.as_raw().capacity())?.checked_add(256).ok_or("E_LIMIT: independent subframe PNG retention")?)?;
    }
    result
}
fn premultiplied(bytes:&[u8],at:usize)->[f64;4]{
    let a=f64::from(bytes[at+3])/255.;
    std::array::from_fn(|i|if i==3{a}else{f64::from(bytes[at+i])/255.*a})
}
#[derive(Default)]
struct Error {sum:f64,maximum:f64}
impl Error{
    fn observe(&mut self,a:[f64;4],z:[f64;4]){
        for k in 0..4{let delta=(a[k]-z[k]).abs();self.sum+=delta*delta;self.maximum=self.maximum.max(delta);}
    }
    fn value(&self,total:f64)->Value{json!({"rms":(self.sum/total).sqrt(),"maximum":self.maximum})}
    fn within(&self,total:f64,rms:f64,max:f64)->bool{(self.sum/total).sqrt()<=rms&&self.maximum<=max}
}
fn linear_premultiplied(bytes:&[u8],at:usize,linear:&[f64;256])->[f64;4]{
    let a=f64::from(bytes[at+3])/255.;
    std::array::from_fn(|i|if i==3{a}else{a*linear[usize::from(bytes[at+i])]})
}
fn exact_time(value:&Value)->Result<(u128,u128)>{
    let n=u128::from(value["numerator"].as_u64().ok_or("E_CLOCK: exact unsigned observation numerator")?);
    let d=u128::from(value["denominator"].as_u64().ok_or("E_CLOCK: exact unsigned observation denominator")?);
    if d==0||value.as_object().is_none_or(|v|v.len()!=2){return Err("E_CLOCK: exact native retained rate witness time".into());}
    Ok((n,d))
}
fn stencils(witness:&[RgbaImage;5],h:f64,b:&mut Budget,c:&AtomicBool)->Result<(Error,Error,Error,Error)>{
    if !h.is_finite()||h<=0.{return Err("E_CLOCK: positive retained animation interval seconds".into());}
    b.reserve(4096)?;b.charge(32768,c)?;
    let linear=std::array::from_fn(|i|{let s=i as f64/255.;if s<=0.04045{s/12.92}else{((s+0.055)/1.055).powf(2.4)}});
    let mut cross=Error::default();let mut scale=Error::default();
    let mut left_speed=Error::default();let mut right_speed=Error::default();
    let area=witness[2].as_raw().len()/4;
    for i in 0..area{
        if i%1024==0{b.charge(scaled((area-i).min(1024),512)?,c)?;}
        let [aa,a,m,z,zz]=witness.each_ref().map(|pixels|linear_premultiplied(pixels.as_raw(),i*4,&linear));
        let left=std::array::from_fn(|k|(m[k]-a[k])/h);let right=std::array::from_fn(|k|(z[k]-m[k])/h);
        let left_wide=std::array::from_fn(|k|(m[k]-aa[k])/(2.*h));
        let right_wide=std::array::from_fn(|k|(zz[k]-m[k])/(2.*h));
        let left_quadratic=std::array::from_fn(|k|2.*left[k]-left_wide[k]);
        let right_quadratic=std::array::from_fn(|k|2.*right[k]-right_wide[k]);
        cross.observe(left,right);cross.observe(left_quadratic,right_quadratic);
        scale.observe(left,left_wide);scale.observe(right,right_wide);
        left_speed.observe(left,[0.;4]);right_speed.observe(right,[0.;4]);
    }
    b.release(4096);Ok((cross,scale,left_speed,right_speed))
}

/// Read the exact five artifacts already retained for assembly, not newly
/// synthesized seam samples. Observed slopes are visible linear-light rates
/// of the discrete playback candidate, not velocities of physical objects.
pub(crate) fn observe_repeat(p:&Value,input:&Value,binding:&crate::operative::tasks::TaskReadBinding,
    b:&mut Budget,host:&mut crate::operative::Budget<'_>,c:&AtomicBool)->Result<Value>{
    let before=b.live_bytes;
    let old_host=host.limits.memory_bytes;
    let old_work=host.limits.work;
    let result=(||->Result<Value>{
        b.charge(1,c)?;
        let (_,_,h,w)=dims(p)?;
        let policy=&p["repeatPolicy"];
        let max_rms=finite(&policy["maximumCrossCutRateRms"])?;let max_abs=finite(&policy["maximumCrossCutRateAbsolute"])?;
        let scale_rms=finite(&policy["maximumScaleRateRms"])?;let scale_abs=finite(&policy["maximumScaleRateAbsolute"])?;
        let activity=finite(&policy["minimumInwardActivityRms"])?;
        if max_rms<0.||max_rms>max_abs||scale_rms<0.||scale_rms>scale_abs||activity<=0.{
            return Err("E_RANGE: independently enrolled cross-cut linear-light rate bounds".into());
        }
        let manifest=input["frames"].as_array().filter(|v|v.len()==5).ok_or("E_SHAPE: five existing retained phase-cut PNGs")?;
        let total=extent(&input["frameCount"])?;let subdivisions=extent(&input["subdivisions"])?;
        if subdivisions<3||subdivisions>extent(&p["maximumSubframeDenominator"])?
            ||total<subdivisions.checked_mul(3).ok_or("E_LIMIT: retained denser phase clock")?
            ||total%subdivisions!=0||total>extent(&p["maximumFrames"])?{
            return Err("E_CLOCK: distinct inward subframes on both sides of the actual cut".into());
        }
        let [left_far,left_near,center,right_near,right_far]=[total-2,total-1,0,1,2];
        let indexes=[left_far,left_near,center,right_near,right_far];
        let (dn,dd)=exact_time(&input["delay"])?;
        if dn==0{return Err("E_CLOCK: observed denser phase delay is positive".into());}
        let cap=extent(&p["maximumEncodedFrameBytes"])?;
        let dimensions=(u32::try_from(w)?,u32::try_from(h)?);
        let area=count(w,h)?;
        b.reserve(8192)?;
        let mut frames=Vec::new();frames.try_reserve_exact(5)?;
        let mut fingerprints=Vec::new();fingerprints.try_reserve_exact(5)?;
        for (row,index) in manifest.iter().zip(indexes){
            let (n,d)=exact_time(&row["time"])?;let (width_n,width_d)=exact_time(&row["duration"])?;
            let time_left=dd.checked_mul(n).ok_or("E_CLOCK: actual retained frame time cross-product")?;
            let time_right=dn.checked_mul(d).and_then(|v|v.checked_mul(index as u128)).ok_or("E_CLOCK: actual retained frame index time")?;
            if extent(&row["index"])?!=index||time_left!=time_right||width_n*dd!=dn*width_d{
                return Err("E_CLOCK: actual cut frame index and equal rational delays are not the emitted lattice".into());
            }
            let handle=&row["retained"];let captured=binding.actual_handle(handle)?;
            if captured.media_type!="image/png"||captured.bytes==0||captured.bytes>u64::try_from(cap)?||row["sha256"]!=captured.sha256{
                return Err("E_BINDING: cut witness hash and media type must name its actual captured output".into());
            }
            // Journal read scratch and earlier decoded PNGs overlap in RAM.
            host.limits.memory_bytes=b.max_bytes.checked_sub(b.live_bytes).ok_or("E_RESOURCE_EXHAUSTED: phase-cut retained PNGs")?;
            host.limits.work=old_work.checked_sub(b.work).ok_or("E_RESOURCE_EXHAUSTED: already observed phase-cut work")?;
            let raw=binding.read(handle["artifact"].as_str().ok_or("E_TYPE: captured phase-cut artifact")?,
                0,captured.bytes,host)?;
            host.limits.work=old_work;
            b.max_work=old_work.saturating_sub(host.work);
            let compressed=u64::try_from(raw.capacity())?.checked_add(128).ok_or("E_LIMIT: retained phase-cut PNG allocation")?;
            b.reserve(compressed)?;
            if raw.len()as u64!=captured.bytes||digest(&raw,b,c)?!=captured.sha256{
                return Err("E_INTEGRITY: actual task spool cut witness PNG changed".into());
            }
            crate::owned_animation_phase_replay::admit_authored_png(&raw,dimensions.0,dimensions.1,b,c)?;
            let frame=crate::owned_video::decode_image(&raw,image::ImageFormat::Png,area,area,Some(dimensions),b,c)?;
            if frame.dimensions()!=dimensions||frame.as_raw().len()!=count(area,4)?{
                return Err("E_SHAPE: actual phase-cut PNG does not cover the expected canvas".into());
            }
            // The decoder keeps the decoded logical pixel extent charged.
            // Reserve capacity slack and each retained vector header too.
            drop(raw);b.release(compressed);
            b.reserve(u64::try_from(frame.as_raw().capacity().saturating_sub(frame.as_raw().len()))?
                .checked_add(256).ok_or("E_LIMIT: retained phase-cut decoded PNG memory")?)?;
            frames.push(frame);fingerprints.push(row["sha256"].clone());
        }
        if input["anchorSha256"]!=fingerprints[2]||input["incomingEndpointSha256"]!=fingerprints[2]
            ||input["outgoingEndpointSha256"]!=fingerprints[2]{
            return Err("E_BINDING: exact independently replayed incoming, outgoing and retained cut anchor PNGs must agree".into());
        }
        let images=<&[RgbaImage;5]>::try_from(frames.as_slice()).map_err(|_|"E_SHAPE: five decoded phase-cut observations")?;
        let step=dn as f64/dd as f64;
        let (cross,scale,left,right)=stencils(images,step,b,c)?;
        let size=count(area,4)? as f64;
        let active=(left.sum/size).sqrt()>=activity&&(right.sum/size).sqrt()>=activity;
        let agrees=cross.within(size*2.,max_rms,max_abs)&&scale.within(size*2.,scale_rms,scale_abs);
        Ok(json!({"schema":"asterion.planar-learned-sampled-cut/1","passed":active&&agrees,
            "state":if !active{"unresolved-inward-visible-motion"}else if !agrees{"unresolved-sampled-cut-rates"}else{"bounded-sampled-visible-cut-rates"},
            "indexes":indexes,"frameDigests":fingerprints,"exactStep":input["delay"],"twoInwardScales":true,
            "linearLightUnit":"premultiplied-linear-RGBA-per-second","cutRateDisagreement":cross.value(size*2.),
            "scaleRateDisagreement":scale.value(size*2.),"leftInwardRate":left.value(size),"rightInwardRate":right.value(size),
            "exactDecodedAnchorAgreement":true,"continuousLearnedTrajectoryProved":false}))
    })();
    b.live_bytes=before;host.limits.memory_bytes=old_host;host.limits.work=old_work;
    if result.is_ok(){b.reserve(8192)?;}result
}
pub(crate) fn observe_boundary(p:&Value,input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let before=b.live_bytes;
    let result=(||->Result<Value>{
        let (_,_,h,w)=dims(p)?;let cap=extent(&p["maximumEncodedFrameBytes"])?;
        let rms=finite(&p["maximumRightEndpointRms"])?;let maximum=finite(&p["maximumRightEndpointAbsolute"])?;
        if !(0.0..=1.0).contains(&maximum)||rms<0.||rms>maximum{return Err("E_RANGE: native learned-subframe anchor thresholds".into());}
        let a=reopen(&input["left"],w,h,cap,b,c)?;let z=reopen(&input["right"],w,h,cap,b,c)?;
        let ra=reopen(&input["replayLeft"],w,h,cap,b,c)?;let rz=reopen(&input["replayRight"],w,h,cap,b,c)?;
        let area=count(w,h)?;let mut error=Error::default();
        let left_exact=a.as_raw()==ra.as_raw();
        for i in 0..area{
            if i%4096==0{b.charge(scaled((area-i).min(4096),64)?,c)?;}
            error.observe(premultiplied(z.as_raw(),i*4),premultiplied(rz.as_raw(),i*4));
        }
        let size=count(area,4)? as f64;
        let right_agrees=error.within(size,rms,maximum);
        b.reserve(8192)?;
        Ok(json!({"schema":"asterion.planar-learned-subframe-anchors/1","passed":left_exact&&right_agrees,
            "state":if !left_exact{"unresolved-original-left-reproduction"}else if !right_agrees{"unresolved-learned-right-anchor"}else{"bounded-learned-endpoints"},
            "leftDecodedPixelsExact":left_exact,"rightDecodedEndpointWithinPolicy":right_agrees,"rightDecodedEndpoint":error.value(size),
            "originalLeftSha256":input["left"]["sha256"],"originalRightSha256":input["right"]["sha256"],
            "learnedLeftSha256":input["replayLeft"]["sha256"],"learnedRightSha256":input["replayRight"]["sha256"],
            "continuousTrajectoryProved":false}))
    })();
    b.live_bytes=before;
    if result.is_ok(){b.reserve(8192)?;}result
}
pub(crate) fn observe_interior(p:&Value,input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let before=b.live_bytes;
    let result=(||->Result<Value>{
        let (_,_,h,w)=dims(p)?;let cap=extent(&p["maximumEncodedFrameBytes"])?;
        let fraction=&input["fraction"];
        let n=extent(&fraction["numerator"])?;let d=extent(&fraction["denominator"])?;
        if n==0||n>=d||d>extent(&p["maximumSubframeDenominator"])?{return Err("E_CLOCK: proper retained learned-interior fraction".into());}
        let u=n as f64/d as f64;
        let rms=finite(&p["maximumInteriorDeviationRms"])?;let maximum=finite(&p["maximumInteriorDeviationAbsolute"])?;
        if !(0.0..=1.0).contains(&maximum)||rms<0.||rms>maximum{return Err("E_RANGE: native learned-subframe interior thresholds".into());}
        let a=reopen(&input["left"],w,h,cap,b,c)?;let z=reopen(&input["right"],w,h,cap,b,c)?;
        let sample=reopen(&input["sample"],w,h,cap,b,c)?;
        let area=count(w,h)?;let mut error=Error::default();
        for i in 0..area{
            if i%4096==0{b.charge(scaled((area-i).min(4096),128)?,c)?;}
            let first=premultiplied(a.as_raw(),i*4);let last=premultiplied(z.as_raw(),i*4);
            error.observe(premultiplied(sample.as_raw(),i*4),std::array::from_fn(|k|(1.-u)*first[k]+u*last[k]));
        }
        let size=count(area,4)? as f64;
        let within=error.within(size,rms,maximum);
        b.reserve(8192)?;
        Ok(json!({"schema":"asterion.planar-learned-subframe-interior-observation/1","passed":within,
            "state":if within{"bounded-observed-learned-sample"}else{"unresolved-learned-interior-envelope"},
            "sampleSha256":input["sample"]["sha256"],"originalLeftSha256":input["left"]["sha256"],
            "originalRightSha256":input["right"]["sha256"],"interiorDifferenceFromLinearReference":error.value(size),
            "fraction":fraction,"scope":"actual-reopened-learned-interior-png-versus-retained-visible-anchors",
            "learnedEndpointCorrespondenceTestedHere":false,"continuousTrajectoryProved":false}))
    })();
    b.live_bytes=before;
    if result.is_ok(){b.reserve(8192)?;}result
}
pub(crate) fn observe(p:&Value,input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let before=b.live_bytes;
    let result=observe_scoped(p,input,b,c);
    b.live_bytes=before;
    if let Ok(measured)=&result{
        let n=crate::native_program::value_bytes(measured,b.max_bytes.saturating_sub(before),0)?;
        b.charge(n.div_ceil(8)+1,c)?;b.reserve(n)?;
    }
    result
}
fn observe_scoped(p:&Value,input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(1,c)?;
    let (_,_,h,w)=dims(p)?;
    let cap=extent(&p["maximumEncodedFrameBytes"])?;
    let fraction=&input["fraction"];
    let n=extent(&fraction["numerator"])?;let d=extent(&fraction["denominator"])?;
    let den_cap=extent(&p["maximumSubframeDenominator"])?;
    if n==0||n>=d||d>den_cap{return Err("E_CLOCK: proper independently checked subframe fraction".into());}
    let u=n as f64/d as f64;
    let a_end=finite(&p["maximumRightEndpointRms"])?;let z_end=finite(&p["maximumRightEndpointAbsolute"])?;
    let a_inner=finite(&p["maximumInteriorDeviationRms"])?;let z_inner=finite(&p["maximumInteriorDeviationAbsolute"])?;
    if [a_end,z_end,a_inner,z_inner].iter().any(|v|!(0.0..=1.0).contains(v))||a_end>z_end||a_inner>z_inner{
        return Err("E_RANGE: explicit independently enrolled subframe comparison bounds".into());
    }
    let left=reopen(&input["left"],w,h,cap,b,c)?;
    let right=reopen(&input["right"],w,h,cap,b,c)?;
    let replay_zero=reopen(&input["replayLeft"],w,h,cap,b,c)?;
    // Exact bytes are not needed to compare two lossless equivalent
    // integer anchors; their independently decoded world of pixels is.
    let left_exact=left.as_raw()==replay_zero.as_raw();
    let allocated=u64::try_from(replay_zero.as_raw().capacity())?.checked_add(256).ok_or("E_LIMIT: replay left release")?;
    drop(replay_zero);b.release(allocated);
    let replay_one=reopen(&input["replayRight"],w,h,cap,b,c)?;
    let sample=reopen(&input["sample"],w,h,cap,b,c)?;
    let mut right_error=Error::default();
    let mut actual_change=Error::default();
    let mut contrast_left=Error::default();let mut contrast_right=Error::default();
    let area=count(w,h)?;
    for i in 0..area{
        if i%4096==0{b.charge(scaled((area-i).min(4096),192)?,c)?;}
        let at=i*4;
        let l=premultiplied(left.as_raw(),at);let r=premultiplied(right.as_raw(),at);
        let fresh_r=premultiplied(replay_one.as_raw(),at);let actual=premultiplied(sample.as_raw(),at);
        right_error.observe(fresh_r,r);
        actual_change.observe(actual,std::array::from_fn(|k|(1.-u)*l[k]+u*r[k]));
        contrast_left.observe(actual,l);contrast_right.observe(actual,r);
    }
    let total=count(area,4)? as f64;
    let right_agrees=right_error.within(total,a_end,z_end);
    let within=actual_change.within(total,a_inner,z_inner);
    let passed=left_exact&&right_agrees&&within;
    b.reserve(8192)?;
    Ok(json!({"state":if passed{"sampled-learned-interior-bound-to-retained-anchors"}else if !left_exact{
        "unresolved-original-left-reproduction"}else if !right_agrees{"unresolved-learned-right-anchor"}else{"unresolved-learned-interior-envelope"},
        "passed":passed,"leftDecodedPixelsExact":left_exact,"rightDecodedEndpoint":right_error.value(total),
        "rightDecodedEndpointWithinPolicy":right_agrees,"interiorDifferenceFromLinearReference":actual_change.value(total),
        "interiorWithinPolicy":within,"interiorDifferenceFromLeft":contrast_left.value(total),"interiorDifferenceFromRight":contrast_right.value(total),
        "scope":"independently-reopened-retained-png-anchors-and-actual-phase-shifted-learned-output",
        "sampleSha256":input["sample"]["sha256"],"fraction":fraction,"learnedContinuousTrajectoryProved":false,
        "conventionalRepeatAuthorized":false}))
}

#[cfg(test)]
mod tests{
    use super::*;
    fn configuration()->Value{json!({"mediaShape":[1,4,2,1,1],"latentShape":[1,1,2,1,1],"codecFactor":1,
        "maximumEncodedFrameBytes":65536,"maximumSubframeDenominator":16,
        "maximumRightEndpointRms":0.0,"maximumRightEndpointAbsolute":0.0,
        "maximumInteriorDeviationRms":0.7,"maximumInteriorDeviationAbsolute":1.0})}
    fn time(n:usize,d:usize)->Value{json!({"numerator":n,"denominator":d})}
    fn raster(rgba:[u8;4],b:&mut Budget,c:&AtomicBool)->Result<Value>{
        let bytes=crate::owned_codec::png(&rgba,1,1)?;
        let hash=digest(&bytes,b,c)?;
        Ok(json!({"sha256":hash,"mime":"image/png","bytes":{"nativeBytes":bytes}}))
    }
    #[test]
    fn cut_rates_use_two_inward_scales_and_refuse_reversal_or_static_padding()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let pictures=|alpha:[u8;5]|alpha.map(|a|RgbaImage::from_pixel(1,1,image::Rgba([255,255,255,a])));
        // Premultiplied white is the encoded alpha level after linearization.
        // Manually calculated physical rate is 16 alpha codes per 0.1 s.
        let expected=16./255./0.1;
        let (cross,scale,left,right)=stencils(&pictures([64,80,96,112,128]),0.1,&mut b,&c)?;
        assert!(cross.within(8.,1e-12,1e-12)&&scale.within(8.,1e-12,1e-12));
        assert!(((left.sum/4.).sqrt()-expected).abs()<1e-12&&((right.sum/4.).sqrt()-expected).abs()<1e-12);
        let (cross,_,_,_)=stencils(&pictures([64,80,96,80,64]),0.1,&mut b,&c)?;
        assert!(!cross.within(8.,0.1,0.2));
        let (cross,scale,left,right)=stencils(&pictures([96;5]),0.1,&mut b,&c)?;
        assert!(cross.within(8.,0.,0.)&&scale.within(8.,0.,0.)&&left.sum==0.&&right.sum==0.);
        let (_,scale,_,_)=stencils(&pictures([60,80,96,112,150]),0.1,&mut b,&c)?;
        assert!(!scale.within(8.,0.05,0.1));
        assert!(exact_time(&json!({"numerator":1,"denominator":0})).is_err());
        Ok(())
    }
    #[test]
    fn exact_noise_anchors_and_frozen_pair_produce_a_real_intermediate_state()->Result<()>{
        let p=configuration();let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let a=json!({"shape":[1,1,2,1,1],"values":[-1.,2.]});
        let z=json!({"shape":[1,1,2,1,1],"values":[1.,4.]});
        let request=|t|json!({"left":a,"right":z,"offset":t});
        assert_eq!(interpolate_noise(&p,&request(time(0,1)),&mut b,&c)?["noise"],a);
        assert_eq!(interpolate_noise(&p,&request(time(1,1)),&mut b,&c)?["noise"],z);
        assert_eq!(interpolate_noise(&p,&request(time(1,2)),&mut b,&c)?["noise"]["values"],json!([0.,3.]));
        assert!(interpolate_noise(&p,&request(time(3,2)),&mut b,&c).is_err());
        Ok(())
    }
    #[test]
    fn extracts_the_actual_fractional_model_rgba_not_an_endpoint_blend()->Result<()>{
        let p=configuration();let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let frame=render_frame(&p,&json!({"media":{"shape":[1,4,2,1,1],
            "values":[-1.,1.,-1.,-1.,-1.,1.,1.,1.]},"localFrame":1}),&mut b,&c)?;
        let purple=raster([255,0,255,255],&mut b,&c)?;
        assert_eq!(frame["raster"],purple);
        let left=raster([255,0,0,255],&mut b,&c)?;
        let right=raster([0,255,0,255],&mut b,&c)?;
        let accepted=observe(&p,&json!({"left":left,"right":right,"replayLeft":left,"replayRight":right,
            "sample":purple,"fraction":time(1,2)}),&mut b,&c)?;
        assert_eq!(accepted["passed"],true);
        assert_eq!(accepted["leftDecodedPixelsExact"],true);
        assert_eq!(accepted["rightDecodedEndpoint"]["rms"],0.);
        assert_eq!(accepted["interiorDifferenceFromLinearReference"]["maximum"],1.);
        assert_eq!(accepted["learnedContinuousTrajectoryProved"],false);
        let failed=observe(&p,&json!({"left":left,"right":right,"replayLeft":left,"replayRight":purple,
            "sample":purple,"fraction":time(1,2)}),&mut b,&c)?;
        assert_eq!(failed["passed"],false);
        assert_eq!(failed["state"],"unresolved-learned-right-anchor");
        let mut forged=left.clone();forged["sha256"]=json!("0".repeat(64));
        assert!(observe(&p,&json!({"left":forged,"right":right,"replayLeft":left,"replayRight":right,
            "sample":purple,"fraction":time(1,2)}),&mut b,&c).is_err());
        Ok(())
    }
    #[test]
    fn a_reused_anchor_receipt_is_distinct_from_each_runtime_interior_observation()->Result<()>{
        let p=configuration();let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let left=raster([255,0,0,255],&mut b,&c)?;
        let right=raster([0,255,0,255],&mut b,&c)?;
        let two=raster([0,0,128,255],&mut b,&c)?;
        let a=observe_boundary(&p,&json!({"left":left,"right":right,"replayLeft":left,"replayRight":right}),&mut b,&c)?;
        assert_eq!(a["leftDecodedPixelsExact"],true);
        assert_eq!(a["passed"],true);
        let r=observe_interior(&p,&json!({"left":left,"right":right,"sample":two,"fraction":time(2,3)}),&mut b,&c)?;
        assert_eq!(r["learnedEndpointCorrespondenceTestedHere"],false);
        assert_eq!(r["originalRightSha256"],a["originalRightSha256"]);
        assert_eq!(r["sampleSha256"],two["sha256"]);
        assert_eq!(r["fraction"],time(2,3));
        assert_eq!(r["continuousTrajectoryProved"],false);
        Ok(())
    }
}
