//! Frame-scoped physical perception on authenticated native video pixels.
//! No PNG/JPEG surrogate, claimed input tensor, image identity, or sequence
//! semantics enter this interface. The sibling Android decoder has already
//! verified the complete original and exact displayed packet clock.
use crate::{operative::Budget,Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};

fn positive(v:&Value,key:&str)->Result<u64>{
    v[key].as_u64().filter(|v|*v>0).ok_or_else(||format!("E_TYPE: exact video frame {key}").into())
}
fn extent(v:&Value)->Result<(u64,u64)>{
    let a=v.as_array().filter(|v|v.len()==2).ok_or("E_TYPE: frame extent [height,width]")?;
    let h=a[0].as_u64().filter(|v|*v>0).ok_or("E_TYPE: frame height")?;
    let w=a[1].as_u64().filter(|v|*v>0).ok_or("E_TYPE: frame width")?;
    Ok((h,w))
}
fn rational(v:&Value)->Result<(i128,u128)>{
    let n=i128::from(v["numerator"].as_i64().ok_or("E_CLOCK: exact signed frame presentation numerator")?);
    let d=u128::from(v["denominator"].as_u64().filter(|v|*v>0).ok_or("E_CLOCK: positive frame presentation denominator")?);
    Ok((n,d))
}
fn same_time(a:&Value,b:&Value)->Result<bool>{
    let (n,d)=rational(a)?;let (nn,dd)=rational(b)?;
    Ok(n.checked_mul(i128::try_from(dd)?).ok_or("E_CLOCK: exact frame time multiplication")?==
        nn.checked_mul(i128::try_from(d)?).ok_or("E_CLOCK: exact frame time multiplication")?)
}

/// Exactly one declared presented frame; no overview, crop, synthesized
/// raster, mutable clock or caller-supplied media bytes can enter.
pub(crate) fn decode_request(q:&Value,info:&Value)->Result<Value>{
    let selector=&q["frame"];
    if selector["originalSha256"]!=info["sha256"]||selector["originalBytes"]!=info["size"]||
        selector.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),
            "originalSha256"|"originalBytes"|"track"|"ordinal"|"frameCount"|"frameClockDigest"|"presentationTime"|"extent")))||
        selector["frameClockDigest"].as_str().is_none_or(|v|v.len()!=64||!v.bytes().all(|c|c.is_ascii_hexdigit())){
        return Err("E_BINDING: exact authenticated original frame and retained complete clock required".into());
    }
    let track=selector["track"].as_u64().ok_or("E_TYPE: exact original video track")?;
    let ordinal=selector["ordinal"].as_u64().ok_or("E_TYPE: exact displayed frame ordinal")?;
    let count=positive(selector,"frameCount")?;
    let (h,w)=extent(&selector["extent"])?;
    rational(&selector["presentationTime"])?;
    let pixels=h.checked_mul(w).ok_or("E_LIMIT: decoded frame extent")?;
    if ordinal>=count||count>positive(q,"maximumFrames")?||
        pixels>positive(q,"maximumFramePixels")?||
        pixels.checked_mul(count).is_none_or(|n|n>positive(q,"maximumPixels").unwrap_or(0)){
        return Err("E_RESOURCE_EXHAUSTED: exact original clock and selected frame grant".into());
    }
    for n in [track,ordinal,h,w,count]{i32::try_from(n)?;}
    Ok(json!({"mode":"window","track":track,"origin":[0,ordinal,0,0],"conditioningExtent":[4,1,h,w],
        "clockWindowOnly":true,"observedWindowSource":{"sourceSha256":info["sha256"],"frameCount":count,
            "frameClockDigest":selector["frameClockDigest"]},
        "maximumSourceBytes":positive(q,"maximumSourceBytes")?,
        "maximumFrames":positive(q,"maximumFrames")?,"maximumPixels":positive(q,"maximumPixels")?,
        "maximumFramePixels":positive(q,"maximumFramePixels")?,"maximumMetadataBytes":positive(q,"maximumMetadataBytes")?,
        "maximumEncodedFrameBytes":positive(q,"maximumEncodedFrameBytes")?}))
}

/// Exact physical observation of the full actual selected SDR frame.
/// Encoded luma and observable pixel transitions are not semantic content,
/// quality, sound, a Junk decision, or the coverage of other frames.
fn physical_frame(rgba:&[u8],w:u64,h:u64,digest:&str,b:&mut Budget<'_>)->Result<Value>{
    let width=usize::try_from(w)?;let height=usize::try_from(h)?;
    let pixels=w.checked_mul(h).ok_or("E_LIMIT: physical frame pixels")?;
    if rgba.len()as u64!=pixels.checked_mul(4).ok_or("E_LIMIT: physical frame bytes")?||pixels==0{
        return Err("E_INTEGRITY: actual selected physical frame extent".into());
    }
    let y8=|p:&[u8]|->u32{(54*u32::from(p[0])+183*u32::from(p[1])+19*u32::from(p[2])+128)>>8};
    let(mut sum,mut square,mut gradient)=(0u128,0u128,0u128);
    let(mut minimum,mut maximum,mut alpha_min,mut alpha_max)=(255u32,0u32,255u8,0u8);
    let(mut near_black,mut opaque,mut first_matches)=(0u64,0u64,0u64);
    let first=&rgba[..4];
    for y in 0..height{
        b.check()?;b.charge(w.checked_mul(24).ok_or("E_LIMIT: physical frame observation work")?,0)?;
        for x in 0..width{
            let at=(y*width+x)*4;let p=&rgba[at..at+4];let lum=y8(p);
            sum+=u128::from(lum);square+=u128::from(lum)*u128::from(lum);
            minimum=minimum.min(lum);maximum=maximum.max(lum);alpha_min=alpha_min.min(p[3]);alpha_max=alpha_max.max(p[3]);
            if p[..3].iter().all(|v|*v<=2){near_black+=1;}
            if p[3]==255{opaque+=1;}
            if p==first{first_matches+=1;}
            if x>0{gradient+=u128::from(lum.abs_diff(y8(&rgba[at-4..at])));}
            if y>0{let above=at-width*4;gradient+=u128::from(lum.abs_diff(y8(&rgba[above..above+4])));}
        }
    }
    let edges=u128::from(w-1)*u128::from(h)+u128::from(h-1)*u128::from(w);
    let mean=sum as f64/pixels as f64;let variance=(square as f64/pixels as f64-mean*mean).max(0.);
    Ok(json!({"schema":"asterion.presented-frame-physical-observation/1","frameRasterSha256":digest,"pixelCount":pixels,
        "encodedLumaCoefficients":[54,183,19,256],"encodedLumaMean":mean,"encodedLumaVariance":variance,
        "encodedLumaMinimum":minimum,"encodedLumaMaximum":maximum,"adjacentLumaMeanAbsoluteDifference":if edges>0{json!(gradient as f64/edges as f64)}else{Value::Null},
        "nearBlackRgbThreshold":2,"nearBlackRgbPixels":near_black,"opaquePixels":opaque,"alphaMinimum":alpha_min,"alphaMaximum":alpha_max,
        "uniformRgba":first_matches==pixels,"matchingFirstRgbaPixels":first_matches,
        "fullSelectedFrameObserved":true,"wholeVideoCoverage":false,"audioObserved":false,"junkClassification":false,"deletionAuthority":false}))
}

/// Called only by the platform parser, *after* verifying its compact reply,
/// actual track, complete clock and unpadded frame extent. The borrowed RGBA
/// bytes are a single actual decoder presentation, not an imported image.
pub(crate) fn observe(q:&Value,sha:&str,mime:&str,original_bytes:u64,native:&Value,ordinal:usize,
        position:&Value,duration:&Value,rgba:&[u8],b:&mut Budget<'_>)->Result<Value>{
    let selector=&q["frame"];
    let h=positive(native,"height")?;let w=positive(native,"width")?;
    let pixels=h.checked_mul(w).ok_or("E_LIMIT: selected raster extent")?;
    if pixels.checked_mul(4)!=Some(rgba.len()as u64)||
        selector["originalSha256"].as_str()!=Some(sha)||selector["originalBytes"].as_u64()!=Some(original_bytes)||
        selector["track"]!=native["source"]["track"]||selector["ordinal"].as_u64()!=Some(ordinal as u64)||
        selector["frameCount"]!=native["frameCount"]||selector["frameClockDigest"]!=native["frameClockDigest"]||
        selector["extent"]!=json!([h,w])||!same_time(&selector["presentationTime"],position)?{
        return Err("E_BINDING: actual selected presentation frame differs from the original-frame selection".into());
    }
    b.charge(pixels.checked_mul(8).ok_or("E_LIMIT: actual decoded frame hash work")?,0)?;
    let mut digest=Sha256::new();
    digest.update(b"asterion.presented-rgba8-frame/1\0");digest.update(w.to_be_bytes());digest.update(h.to_be_bytes());
    for block in rgba.chunks(65536){b.check()?;digest.update(block);}
    let raster_digest=format!("{:x}",digest.finalize());
    let physical_cost=pixels.checked_mul(24).ok_or("E_LIMIT: physical frame observation work")?;
    let physical_requested=if q["operation"]=="measureVideoFrameRegions"{
        q["expectedFrameWitness"].get("physicalObservations").is_some()
    }else{
        // Reserve actual remaining work for the ordinary projection as
        // well. No partial physical statistics are ever reported.
        let (ph,pw)=extent(&q["projectionExtent"])?;
        let projection_work=ph.checked_mul(pw).and_then(|n|n.checked_mul(16)).ok_or("E_LIMIT: frame projection work")?;
        physical_cost.checked_add(projection_work).is_some_and(|cost|cost<=b.limits.work.saturating_sub(b.work))
    };
    let physical=if physical_requested{Some(physical_frame(rgba,w,h,&raster_digest,b)?)}else{None};
    let mut witness=json!({"schema":"asterion.authenticated-video-frame/1","originalSha256":sha,"originalBytes":original_bytes,"originalMime":mime,
        "track":native["source"]["track"],"ordinal":ordinal,"presentationTime":position,"displayDuration":duration,
        "frameCount":native["frameCount"],"frameClockDigest":native["frameClockDigest"],"extent":[h,w],
        "frameRasterSha256":raster_digest,"pixelSpace":native["source"]["pixelSpace"],"conversion":native["conversion"],
        "sourceOrientation":native["source"]["sourceOrientation"],"decoder":native["implementation"],
        "completeSelectedFrameCoverage":true,"completeOriginalClockObserved":true,"wholeVideoCoverage":false,
        "identityClaim":false,"deletionAuthority":false,"canonicalWrite":false});
    if let Some(physical)=physical{witness["physicalObservations"]=physical;}
    let body=match q["operation"].as_str(){
        Some("conditionVideoFrame")=>{
            // Explicit full-canvas center sampling, separate video-domain
            // projection. It is not the signed still-image calibration.
            let (oh,ow)=extent(&q["projectionExtent"])?;
            let n=oh.checked_mul(ow).ok_or("E_LIMIT: frame projection extent")?;
            if n>positive(q,"maximumFramePixels")?||n.checked_mul(4*96).is_none_or(|cost|cost>b.limits.memory_bytes/2){
                return Err("E_RESOURCE_EXHAUSTED: frame projection result workspace".into());
            }
            let (fw,fh)=if u128::from(w)*u128::from(oh)>=u128::from(h)*u128::from(ow){
                (ow,u64::try_from((u128::from(h)*u128::from(ow)/u128::from(w)).max(1))?)
            }else{
                (u64::try_from((u128::from(w)*u128::from(oh)/u128::from(h)).max(1))?,oh)
            };
            let n=usize::try_from(n)?;let mut values=Vec::<f32>::new();
            values.try_reserve_exact(n.checked_mul(4).ok_or("E_LIMIT: frame projection samples")?)?;
            values.resize(n*4,0.);
            for y in 0..fh{
                b.check()?;b.charge(fw.checked_mul(16).ok_or("E_LIMIT: frame projection work")?,0)?;
                let sy=u64::try_from(((u128::from(y)*2+1)*u128::from(h))/(u128::from(fh)*2))?;
                for x in 0..fw{
                    let sx=u64::try_from(((u128::from(x)*2+1)*u128::from(w))/(u128::from(fw)*2))?;
                    let offset=usize::try_from((sy*w+sx)*4)?;
                    let index=usize::try_from(y*ow+x)?;
                    for channel in 0..4{values[channel*n+index]=f32::from(rgba[offset+channel])/127.5-1.;}
                }
            }
            json!({"projection":{"shape":[1,4,oh,ow],"dtype":"f32","values":values},
                "projectionCoordinates":{"origin":[0,0],"validExtent":[fh,fw],"canvasExtent":[oh,ow],
                    "coordinateSystem":"full-presented-video-frame-center-sampled","paddingIsObserved":false},
                "calibration":"unqualified-video-frame-domain"})
        },
        Some("measureVideoFrameRegions")=>{
            if q["expectedFrameWitness"]!=witness{
                return Err("E_BINDING: same-frame measurement must reproduce its actual prior native frame witness".into());
            }
            let mut policy=q["regionMeasurement"].clone();
            if !policy.is_object()||policy["coordinateSystem"]!="normalized-full-presented-frame-mask-grid"{
                return Err("E_TYPE: selected frame regions require explicit full-frame normalized mask coordinates; projection padding is not a region".into());
            }
            if policy.get("sourceExtent").is_some_and(|v|v!=&json!([h,w])){
                return Err("E_BINDING: region policy has another presented frame extent".into());
            }
            policy["sourceExtent"]=json!([h,w]);
            policy["frameRasterSha256"]=json!(raster_digest);
            let input=crate::native_session::DecodedVideoFrame{width:w,height:h,rgba,raster_digest:&raster_digest};
            let measured=crate::native_session::measure_decoded_video_frame(&policy,&input,b)?;
            json!({"measurements":measured,"calibration":"physical-region-statistics-only"})
        },
        _=>return Err("E_OPERATION: actual video frame observation".into()),
    };
    Ok(json!({"schema":"asterion.video-frame-observation/1","frameWitness":witness,"observation":body,
        "ordinaryImageOriginal":false,"semanticSceneAcceptance":false,"wholeVideoClassification":false}))
}
