//! Direct Character silhouette acquisition from an exact signed, registered
//! PNG mask resource. Unclassified alpha/gray values remain unknown; they
//! never become background space or a heldout positive observation.
use super::{count,values};
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::sync::atomic::AtomicBool;

pub(super) struct Observation{pub(super) foreground:Vec<bool>,pub(super) unknown:Vec<bool>,pub(super) receipt:Value}

fn bytes<'a>(value:&'a Value)->Result<&'a [Value]>{
    value.get("nativeBytes").unwrap_or(value).as_array().map(Vec::as_slice).ok_or_else(||"E_EVIDENCE: exact verified Character mask resource bytes".into())
}
fn positive_size(v:&Value)->Result<usize>{let n=count(v)?;if n==0{Err("E_LIMIT: actual positive Character mask source extent".into())}else{Ok(n)}}

pub(super) fn admitted_png(raw:&[u8],bit_depth:u8,allowed_color_types:&[u8],b:&mut Budget,c:&AtomicBool)->Result<()>{
    if !raw.starts_with(b"\x89PNG\r\n\x1a\n"){return Err("E_TYPE: signed Character masks use an actual native PNG resource".into());}
    let mut at=8usize;let mut admitted_header=false;let mut ended=false;let mut image_data=false;
    while at<raw.len(){
        b.charge(32,c)?;
        let end=at.checked_add(8).filter(|n|*n<=raw.len()).ok_or("E_INTEGRITY: actual PNG mask chunk header")?;
        let n=usize::try_from(u32::from_be_bytes(raw[at..at+4].try_into()?))?;
        let stop=end.checked_add(n).and_then(|v|v.checked_add(4)).filter(|n|*n<=raw.len())
            .ok_or("E_INTEGRITY: actual PNG mask chunk extent")?;
        let chunk=&raw[at+4..end];
        if !admitted_header&&chunk!=b"IHDR"{return Err("E_INTEGRITY: PNG mask missing initial IHDR".into());}
        match chunk{
            b"IHDR"=>{
                let data=&raw[end..end+n];
                if admitted_header||data.len()!=13||data[8]!=bit_depth||!allowed_color_types.contains(&data[9]){
                    return Err("E_TYPE: signed Character raster sample encoding does not match the actual PNG".into());}
                admitted_header=true;
            }
            b"IDAT"=>image_data=true,
            b"IEND"=>{
                if n!=0||stop!=raw.len()||!image_data{return Err("E_INTEGRITY: exact bounded PNG mask termination".into());}
                ended=true;break;
            }
            b"acTL"|b"fcTL"|b"fdAT"|b"eXIf"=>return Err("E_SCOPE: registered mask may not switch time, orientation or calibrated pixel axes".into()),
            _=>{},
        }
        at=stop;
    }
    if !ended{return Err("E_INTEGRITY: PNG mask missing exact end".into());}
    Ok(())
}

pub(super) fn acquire(view:&Value,policy:&Value,width:usize,height:usize,aggregate:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<Observation>{
    let source=&view["nativeMask"];
    if source["schema"]!="asterion.character-calibrated-original-mask/1"||source["captureRoot"]!=view["evidenceRoot"]||
        source["frame"]!=view["frame"]||source["component"]!=view["component"]||source["extent"]!=view["extent"]||
        source["pixelConvention"]!="top-left-pixel-cell"||source["mime"]!="image/png"||
        source["sourceRoot"].as_str().is_none_or(|v|v.is_empty()||v.len()>256)||!view["spans"].is_null(){
        return Err("E_EVIDENCE: exact signed mask must match actual Character scope and cannot override preauthored spans".into());
    }
    let layout=source["layout"].as_str().filter(|v|matches!(*v,"rgba-alpha"|"opaque-luma"))
        .ok_or("E_SCOPE: calibrated encoded alpha or grayscale mask layout")?;
    let boundary=values(&source["classification"],2)?;
    let outside=u8::try_from(count(&boundary[0])?)?;let inside=u8::try_from(count(&boundary[1])?)?;
    if outside>=inside{return Err("E_EVIDENCE: disjoint measured background, unclassified and foreground bands".into());}
    let expected=source["sha256"].as_str().filter(|hash|hash.len()==64&&hash.bytes().all(|v|matches!(v,b'a'..=b'f'|b'0'..=b'9')))
        .ok_or("E_EVIDENCE: exact signed SHA-256 pin of the original mask")?;
    let encoded=bytes(&view["nativeMaskInput"])?;
    if encoded.len()!=positive_size(&source["encodedBytes"])?||encoded.len()>positive_size(&policy["maximumEncodedBytesPerMask"])?{
        return Err("E_LIMIT: actual encoded Character mask source extent".into());
    }
    *aggregate=aggregate.checked_sub(encoded.len()).ok_or("E_LIMIT: admitted aggregate encoded Character mask sources")?;
    let pixels=width.checked_mul(height).ok_or("E_LIMIT: decoded Character mask coverage")?;
    let baseline=b.live_bytes;
    b.reserve(u64::try_from(encoded.len())?)?;
    let mut input=Vec::with_capacity(encoded.len());let mut digest=Sha256::new();
    for chunk in encoded.chunks(4096){
        b.charge(u64::try_from(chunk.len())?.checked_mul(8).ok_or("E_LIMIT: actual Character mask authentication")?,c)?;
        let at=input.len();
        for row in chunk{input.push(u8::try_from(count(row)?)?);}
        digest.update(&input[at..]);
    }
    if format!("{:x}",digest.finalize())!=expected{return Err("E_EVIDENCE: signed Character original mask bytes differ from their exact hash".into());}
    let allowed:&[u8]=if layout=="rgba-alpha"{&[4,6]}else{&[0,2,4,6]};
    admitted_png(&input,8,allowed,b,c)?;
    let image=crate::owned_video::decode_image(&input,image::ImageFormat::Png,pixels,pixels,
        Some((u32::try_from(width)?,u32::try_from(height)?)),b,c)?;
    let memory=u64::try_from(pixels)?.checked_mul(2).and_then(|n|n.checked_add(1536))
        .ok_or("E_LIMIT: native actual decoded Character mask state")?;
    b.reserve(memory)?;let mut foreground=Vec::with_capacity(pixels);let mut unknown=Vec::with_capacity(pixels);
    let mut positive=0usize;let mut unresolved=0usize;
    for y in 0..height{
        b.charge(u64::try_from(width)?.checked_mul(6).ok_or("E_LIMIT: raster Character silhouette qualification")?,c)?;
        for x in 0..width{
            let [r,g,z,a]=image.get_pixel(x as u32,y as u32).0;
            let sample=if layout=="rgba-alpha"{a}else{
                if a!=255||r!=g||r!=z{return Err("E_EVIDENCE: signed opaque grayscale mask contains unregistered color or transparency".into());}
                r
            };
            let fg=sample>=inside;let uncertain=!fg&&sample>outside;
            foreground.push(fg);unknown.push(uncertain);
            positive+=usize::from(fg);unresolved+=usize::from(uncertain);
        }
    }
    if positive==0{return Err("E_EVIDENCE: actual mask has no admitted known foreground".into());}
    drop(image);drop(input);b.live_bytes=baseline.checked_add(memory).ok_or("E_LIMIT: actual retained Character mask ledger")?;
    Ok(Observation{foreground,unknown,receipt:json!({"state":"decoded-exact-registered-mask-original",
        "sha256":expected,"sourceRoot":source["sourceRoot"],"knownForegroundPixels":positive,
        "unknownPixels":unresolved,"knownBackgroundPixels":pixels-positive-unresolved,"encodedBytes":encoded.len(),
        "unknownCarvesGeometry":false})})
}
