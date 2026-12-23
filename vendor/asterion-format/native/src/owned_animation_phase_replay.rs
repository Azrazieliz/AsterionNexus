//! Authored interpolation of retained phase PNGs, not an analytical claim
//! about learned between-frame motion. Operative positions and jets are exact
//! in premultiplied encoded-sRGB/alpha; final RGBA8 presentation is discrete.
use crate::{owned_inference::Budget,Result};
use num_bigint::BigUint;
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{collections::BTreeMap,sync::atomic::AtomicBool};

const DOMAIN:i32=65025;

fn extent(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: actual phase playback extent")?)?)}
fn clock(v:&Value)->Result<crate::operative::contracts::Rational>{
    let c:crate::operative::contracts::Rational=serde_json::from_value(v.clone())?;
    c.validate()?;Ok(c)
}
fn gcd(mut a:u128,mut z:u128)->u128{while z!=0{let r=a%z;a=z;z=r;}a.max(1)}

struct Seek{frame:usize,numerator:u128,denominator:u128}
fn cyclic_seek(time:&Value,delay:&Value,period:&Value,n:usize)->Result<Seek>{
    if n<3{return Err("E_CLOCK: native cyclic replay requires distinct actual motion keys".into());}
    let d=clock(delay)?;let t=clock(time)?;let p=clock(period)?;
    if d.numerator<=0||p.numerator<=0{return Err("E_CLOCK: positive exact retained phase playback timing".into());}
    let left=i128::from(d.numerator).checked_mul(i128::try_from(n)?).and_then(|v|v.checked_mul(i128::from(p.denominator)))
        .ok_or("E_LIMIT: exact retained cyclic clock span")?;
    let right=i128::from(p.numerator).checked_mul(i128::from(d.denominator)).ok_or("E_LIMIT: retained cyclic duration")?;
    if left!=right{return Err("E_CLOCK: actual source key coverage does not match the retained period".into());}
    let scaled=i128::from(t.numerator).checked_mul(i128::from(d.denominator)).ok_or("E_LIMIT: cyclic seek clock numerator")?;
    let unit=i128::from(t.denominator).checked_mul(i128::from(d.numerator)).ok_or("E_LIMIT: exact cyclic seek clock denominator")?;
    let frame=usize::try_from(scaled.div_euclid(unit).rem_euclid(i128::try_from(n)?))?;
    let remainder=u128::try_from(scaled.rem_euclid(unit))?;let denominator=u128::try_from(unit)?;
    let factor=gcd(remainder,denominator);
    Ok(Seek{frame,numerator:remainder/factor,denominator:denominator/factor})
}
fn adjacent(n:usize,i:usize)->[usize;4]{
    [if i==0{n-1}else{i-1},i,(i+1)%n,(i+2)%n]
}
fn distinct(indices:impl IntoIterator<Item=usize>)->Vec<usize>{
    let mut result=Vec::new();for index in indices{if !result.contains(&index){result.push(index);}}result
}
fn key_selection(request:&Value,n:usize)->Result<(Option<Seek>,Vec<usize>)>{
    match request["seekKind"].as_str(){
        Some("render")=>{
            let seek=cyclic_seek(&request["time"],&request["delay"],&request["period"],n)?;
            let keys=if seek.numerator==0{vec![seek.frame]}else{distinct(adjacent(n,seek.frame))};
            Ok((Some(seek),keys))
        },
        Some("observe-cut")=>{
            // Validate actual exact period coverage independently of any
            // render seek. The incoming/outgoing contexts are distinct.
            cyclic_seek(&json!({"numerator":0,"denominator":1}),&request["delay"],&request["period"],n)?;
            Ok((None,distinct(adjacent(n,n-1).into_iter().chain(adjacent(n,0)))))
        },
        _=>Err("E_TYPE: actual native phase replay seek kind".into()),
    }
}
fn seek_receipt(seek:&Seek,n:usize)->Value{
    json!({"leftFrame":seek.frame,"rightFrame":(seek.frame+1)%n,"atExactKey":seek.numerator==0,
        "segmentPhase":{"numerator":seek.numerator.to_string(),"denominator":seek.denominator.to_string()},
        "clock":"exact-rational-modulo-retained-period"})
}

type Pixel=[i32;4];
fn premultiply(rgba:&[u8])->Pixel{
    let a=i32::from(rgba[3]);
    [i32::from(rgba[0])*a,i32::from(rgba[1])*a,i32::from(rgba[2])*a,a*255]
}
fn legal(p:Pixel)->bool{
    (0..=DOMAIN).contains(&p[3])&&p[..3].iter().all(|v|(0..=p[3]).contains(v))
}
fn shift(p:Pixel,h:Pixel,sign:i32)->Pixel{
    std::array::from_fn(|i|p[i]+sign*h[i])
}
fn tangent(previous:Pixel,key:Pixel,next:Pixel)->Pixel{
    let mut h=std::array::from_fn(|axis|{
        let a=key[axis]-previous[axis];let z=next[axis]-key[axis];
        if a==0||z==0||a.signum()!=z.signum(){return 0;}
        ((a+z)/6).clamp(-a.abs().min(z.abs())/3,a.abs().min(z.abs())/3)
    });
    // Both mirrored controls must satisfy the alpha gamut. Integer halving
    // reaches zero, which is always legal for a real source key.
    while !legal(shift(key,h,1))||!legal(shift(key,h,-1)){h=h.map(|v|v/2);}
    h
}
fn segment(previous:Pixel,a:Pixel,z:Pixel,next:Pixel)->[Pixel;4]{
    [a,shift(a,tangent(previous,a,z),1),shift(z,tangent(a,z,next),-1),z]
}
fn jet(a:Pixel,z:Pixel)->Pixel{
    // Both independent cells have the admitted exact delay. Equal integer
    // unit-segment derivative numerators give equal physical derivatives.
    std::array::from_fn(|i|3*(z[i]-a[i]))
}
// All pixels share one exact rational phase. A conservative fast-path
// bound covers the weighted sample sum, RGB multiplication by 255, and
// the doubled remainder used for rounding. Large legal clocks keep their
// exact phase instead of moving the output across an octet boundary.
enum RasterPhase{Small{weights:[u128;4],scale:u128},Large{weights:[BigUint;4],scale:BigUint}}
impl RasterPhase{
    fn new(n:u128,d:u128)->Self{
        debug_assert!(d!=0&&n<=d);
        let q=d-n;
        if let Some(scale)=d.checked_pow(3).filter(|scale|*scale<=u128::MAX/(512*DOMAIN as u128)){
            return Self::Small{weights:[q*q*q,3*q*q*n,3*q*n*n,n*n*n],scale};
        }
        let (n,q,d)=(BigUint::from(n),BigUint::from(q),BigUint::from(d));
        let (nn,qq)=(&n*&n,&q*&q);
        Self::Large{weights:[&qq*&q,(&qq*&n)*3u32,(&nn*&q)*3u32,&nn*&n],scale:d.pow(3)}
    }
    fn work_per_pixel(&self)->u64{match self{Self::Small{..}=>768,Self::Large{..}=>32768}}
    fn pixel(&self,controls:[Pixel;4])->[u8;4]{
        let small_octet=|n:u128,d:u128|{
            let (q,r)=(n/d,n%d);
            (q+(r*2>d||r*2==d&&q&1!=0)as u128)as u8
        };
        let big_octet=|n:BigUint,d:&BigUint|{
            let q=&n/d;
            let r=(n-&q*d)*2u32;
            let digit=q.iter_u32_digits().next().unwrap_or_default();
            (digit+(&r>d||&r==d&&digit&1!=0)as u32)as u8
        };
        match self{
            Self::Small{weights,scale}=>{
                let values=std::array::from_fn::<_,4,_>(|channel|
                    controls.iter().zip(weights).map(|(p,w)|p[channel]as u128*w).sum::<u128>());
                let a=values[3];
                if a==0{return [0;4];}
                [small_octet(255*values[0],a),small_octet(255*values[1],a),
                    small_octet(255*values[2],a),small_octet(a,255*scale)]
            },
            Self::Large{weights,scale}=>{
                let values=std::array::from_fn::<_,4,_>(|channel|
                    controls.iter().zip(weights).map(|(p,w)|w*(p[channel]as u32)).sum::<BigUint>());
                let a=&values[3];
                if a.bits()==0{return [0;4];}
                [big_octet(&values[0]*255u32,a),big_octet(&values[1]*255u32,a),
                    big_octet(&values[2]*255u32,a),big_octet(a.clone(),&(scale*255u32))]
            }
        }
    }
}

fn resource_bytes(frame:&Value,cap:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<u8>>{
    let encoded=frame["bytes"].get("nativeBytes").unwrap_or(&frame["bytes"]);
    let encoded=encoded.as_array().filter(|v|!v.is_empty()&&v.len()<=cap).ok_or("E_TYPE: actual bounded retained phase PNG bytes")?;
    b.reserve(u64::try_from(encoded.len())?)?;let mut data=Vec::new();data.try_reserve_exact(encoded.len())?;
    let mut hash=Sha256::new();
    for row in encoded.chunks(4096){
        b.charge(u64::try_from(row.len())?.checked_mul(12).ok_or("E_LIMIT: native phase PNG pin work")?,c)?;
        let before=data.len();
        for value in row{data.push(u8::try_from(value.as_u64().ok_or("E_TYPE: actual phase PNG byte")?)?);}
        hash.update(&data[before..]);
    }
    if frame["sha256"].as_str()!=Some(format!("{:x}",hash.finalize()).as_str())||
        data.get(..8)!=Some(b"\x89PNG\r\n\x1a\n"){
        return Err("E_INTEGRITY: retained exact phase PNG bytes disagree".into());
    }
    Ok(data)
}
const fn png_crc_table()->[u32;256]{
    let mut table=[0;256];let mut byte=0;
    while byte<table.len(){
        let mut value=byte as u32;let mut bit=0;
        while bit<8{value=if value&1!=0{(value>>1)^0xedb8_8320}else{value>>1};bit+=1;}
        table[byte]=value;byte+=1;
    }
    table
}
const PNG_CRC:[u32;256]=png_crc_table();

pub(crate) fn admit_authored_png(raw:&[u8],width:u32,height:u32,b:&mut Budget,c:&AtomicBool)->Result<()>{
    if !raw.starts_with(b"\x89PNG\r\n\x1a\n"){return Err("E_TYPE: retained phase PNG signature".into());}
    let mut at=8usize;
    let mut stage=0;
    while at<raw.len(){
        b.charge(32,c)?;
        let head=at.checked_add(8).filter(|n|*n<=raw.len()).ok_or("E_TRUNCATED: actual phase PNG chunk header")?;
        let length=usize::try_from(u32::from_be_bytes(raw[at..at+4].try_into()?))?;
        let end=head.checked_add(length).filter(|n|*n<=raw.len()).ok_or("E_TRUNCATED: actual phase PNG chunk payload")?;
        let next=end.checked_add(4).filter(|n|*n<=raw.len()).ok_or("E_TRUNCATED: actual phase PNG chunk checksum")?;
        let mut crc=!0u32;
        for band in raw[at+4..end].chunks(1<<16){
            b.charge(u64::try_from(band.len())?.checked_mul(3).ok_or("E_LIMIT: retained PNG integrity work")?,c)?;
            for &byte in band{crc=PNG_CRC[((crc as u8)^byte)as usize]^(crc>>8);}
        }
        if !crc!=u32::from_be_bytes(raw[end..next].try_into()?){
            return Err("E_INTEGRITY: actual retained authored PNG chunk CRC".into());
        }
        let value=&raw[head..end];
        match (&raw[at+4..head],stage){
            (b"IHDR",0)if value.len()==13&&value[..4]==width.to_be_bytes()&&value[4..8]==height.to_be_bytes()
                &&value[8..]==[8,6,0,0,0]=>stage=1,
            (b"sRGB",1)if value==[0]=>stage=2,
            (b"IDAT",2|3)if !value.is_empty()=>stage=3,
            (b"IEND",3)if value.is_empty()&&next==raw.len()=>return Ok(()),
            _=>return Err("E_TYPE: authored retained phase PNG must be noninterlaced RGBA8 with its explicit native sRGB interpretation".into()),
        }
        at=next;
    }
    Err("E_TRUNCATED: complete rendered phase PNG required".into())
}
fn image_digest(bytes:&[u8],b:&mut Budget,c:&AtomicBool)->Result<String>{
    let mut hash=Sha256::new();
    for row in bytes.chunks(65536){b.charge(u64::try_from(row.len())?.div_ceil(4)+1,c)?;hash.update(row);}
    Ok(format!("{:x}",hash.finalize()))
}
fn raster_output(bytes:Vec<u8>,metadata:Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let sha256=image_digest(&bytes,b,c)?;
    b.reserve(u64::try_from(bytes.len())?.checked_mul(64).and_then(|n|n.checked_add(8192))
        .ok_or("E_LIMIT: actual phase PNG byte projection")?)?;
    Ok(json!({"raster":{"bytes":{"nativeBytes":bytes},"mime":"image/png","sha256":sha256},"observation":metadata,"selection":null}))
}
pub(crate) fn execute(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if program["schema"]!="asterion.planar-phase-replay-kernel/1"{return Err("E_TYPE: authored native phase replay program".into());}
    let request=&inputs["request"];
    let n=extent(&request["frameCount"])?;let width=extent(&request["width"])?;let height=extent(&request["height"])?;
    let max_pixels=extent(&program["maximumFramePixels"])?;
    let pixels=width.checked_mul(height).filter(|n|*n>0&&*n<=max_pixels).ok_or("E_LIMIT: actual native phase replay canvas")?;
    if n>extent(&program["maximumFrames"])?{return Err("E_LIMIT: total retained native phase keys".into());}
    let rgba_extent=pixels.checked_mul(4).ok_or("E_LIMIT: exact retained phase canvas bytes")?;
    let (seek,keys)=key_selection(request,n)?;
    let action=inputs["action"].as_str().ok_or("E_TYPE: native phase replay action")?;
    if action=="select"{
        b.charge(32,c)?;b.reserve(8192)?;
        return Ok(json!({"raster":null,"observation":null,"selection":{"keys":keys,"seek":seek.as_ref().map(|s|seek_receipt(s,n))}}));
    }
    if action!="materialize"{return Err("E_TYPE: owned phase selection or materialization".into());}
    let protection=if request["protected"].is_null(){None}else{
        let values=request["protected"].as_array().filter(|v|v.len()==pixels).ok_or("E_SCOPE: exact signed protected phase pixel domain")?;
        for batch in values.chunks(4096){
            b.charge(u64::try_from(batch.len())?,c)?;
            if batch.iter().any(|v|!v.is_boolean()){return Err("E_TYPE: boolean authored phase-pixel protection".into());}
        }
        Some(values)
    };
    let frames=inputs["frames"].as_array().filter(|v|v.len()==keys.len()).ok_or("E_TYPE: complete exact phase seek/observation key inputs")?;
    let (w,h)=(u32::try_from(width)?,u32::try_from(height)?);let cap=extent(&program["maximumEncodedFrameBytes"])?;
    let mut images=BTreeMap::new();b.reserve(8192)?;
    for (&index,frame) in keys.iter().zip(frames){
        if frame["index"].as_u64()!=Some(u64::try_from(index)?){
            return Err("E_INTEGRITY: actual phase neighbor key mismatch".into());
        }
        let bytes=resource_bytes(frame,cap,b,c)?;
        let size=u64::try_from(bytes.len())?;
        admit_authored_png(&bytes,w,h,b,c)?;
        let image=crate::owned_video::decode_image(&bytes,image::ImageFormat::Png,pixels,pixels,Some((w,h)),b,c)?;
        if image.dimensions()!=(w,h)||image.as_raw().len()!=rgba_extent{return Err("E_INTEGRITY: exact decoded phase key pixels".into());}
        if let Some(exact)=seek.as_ref().filter(|value|value.numerator==0){
            return raster_output(bytes,json!({"seek":seek_receipt(exact,n),"sourcePngByteExact":true,
                "quantization":"exact-rational-ties-to-even","interpolationAuthoritativeLearnedMotion":false}),b,c);
        }
        drop(bytes);b.release(size);
        images.insert(index,image);
    }
    let rows=|for_frame:usize,pixel:usize|->Result<[[u8;4];4]>{
        let mut p=[[0u8;4];4];
        for (i,key) in adjacent(n,for_frame).into_iter().enumerate(){
            let raster=images.get(&key).ok_or("E_INTEGRITY: retained exact neighboring phase image")?.as_raw();
            p[i].copy_from_slice(&raster[pixel*4..pixel*4+4]);
        }
        if protection.is_some_and(|mask|mask[pixel]==true)&&p.iter().any(|&v|v!=p[1]){
            return Err("E_SCOPE: authored phase replay cannot interpolate changing protected original bytes".into());
        }
        Ok(p)
    };
    let controls=|rgba:[[u8;4];4]|-> [Pixel;4]{
        let [q,a,z,r]=rgba.map(|p|premultiply(&p));
        segment(q,a,z,r)
    };
    if let Some(seek)=seek{
        b.charge(4096,c)?;b.reserve(8192)?;
        let phase=RasterPhase::new(seek.numerator,seek.denominator);
        // The conventional encoder's pixel/raw/filtered/writer scratch all
        // overlap the retained decoded neighbors. Reserve before allocating.
        b.reserve(u64::try_from(rgba_extent)?.checked_mul(64).and_then(|n|n.checked_add(1<<20)).ok_or("E_LIMIT: actual phase render and PNG workspace")?)?;
        let mut rgba=Vec::new();rgba.try_reserve_exact(rgba_extent)?;
        for pixel in 0..pixels{
            if pixel%4096==0{b.charge(u64::try_from((pixels-pixel).min(4096))?.checked_mul(phase.work_per_pixel())
                .ok_or("E_LIMIT: actual phase curve work")?,c)?;}
            let raw=rows(seek.frame,pixel)?;
            let sample=if protection.is_some_and(|mask|mask[pixel]==true){raw[1]}
                else{phase.pixel(controls(raw))};
            rgba.extend_from_slice(&sample);
        }
        let bytes=crate::owned_codec::png(&rgba,width,height)?;
        if bytes.len()>cap{return Err("E_RESOURCE_EXHAUSTED: exact phase render PNG result extent".into());}
        raster_output(bytes,json!({"seek":seek_receipt(&seek,n),"sourcePngByteExact":false,
            "interpolation":"bounded-cubic-in-premultiplied-encoded-srgb-and-alpha",
            "quantization":"exact-rational-ties-to-even","interpolationAuthoritativeLearnedMotion":false}),b,c)
    }else{
        let mut position_mismatch=0usize;let mut velocity_mismatch=0usize;let mut proof=Sha256::new();
        proof.update(b"asterion:actual-planar-phase-bernstein-seam-integer-jets:v1\0");
        for pixel in 0..pixels{
            if pixel%4096==0{b.charge(u64::try_from((pixels-pixel).min(4096))?.checked_mul(384)
                .ok_or("E_LIMIT: actual independent phase jet observation work")?,c)?;}
            let incoming=controls(rows(n-1,pixel)?);
            let outgoing=controls(rows(0,pixel)?);
            let (left,right)=(jet(incoming[2],incoming[3]),jet(outgoing[0],outgoing[1]));
            position_mismatch+=usize::from(incoming[3]!=outgoing[0]);velocity_mismatch+=usize::from(left!=right);
            for value in incoming[3].into_iter().chain(outgoing[0]).chain(left).chain(right){proof.update(value.to_le_bytes());}
        }
        Ok(json!({"raster":null,"selection":null,"observation":{
            "schema":"asterion.planar-authored-replay-seam/1","pixels":pixels,
            "positionMismatches":position_mismatch,"firstDerivativeMismatches":velocity_mismatch,
            "independentlyMaterializedCells":[[n-1,0],[0,1]],"allComparedPremultipliedVisibleJetsExact":position_mismatch==0&&velocity_mismatch==0,
            "jetDigest":format!("{:x}",proof.finalize()),
            "scope":"authored-continuous-premultiplied-visible-state-before-output-quantization",
            "protectedPixels":"exact-frozen-bytes-or-fail-closed",
            "learnedTemporalSemanticEquivalence":false,"conventionalRepeatAuthorized":false}}))
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    fn rational(n:i64,d:u64)->Value{json!({"numerator":n,"denominator":d})}
    #[test]
    fn negative_exact_seeks_wrap_before_numerical_interpolation(){
        let delay=rational(1,2);let period=rational(5,2);
        let a=cyclic_seek(&rational(-1,4),&delay,&period,5).unwrap();
        let z=cyclic_seek(&rational(9,4),&delay,&period,5).unwrap();
        assert_eq!((a.frame,a.numerator,a.denominator),(4,1,2));
        assert_eq!((a.frame,a.numerator,a.denominator),(z.frame,z.numerator,z.denominator));
        assert_eq!(cyclic_seek(&period,&delay,&period,5).unwrap().frame,0);
        assert!(cyclic_seek(&period,&delay,&rational(3,1),5).is_err());
    }

    #[test]
    fn independent_render_cells_share_a_nonzero_visible_velocity_and_preserve_transparency(){
        let key=|v|premultiply(&[v,v,v,255]);
        let incoming=segment(key(30),key(50),key(100),key(150));
        let outgoing=segment(key(50),key(100),key(150),key(180));
        assert_ne!(jet(incoming[2],incoming[3]),[0;4]);
        assert_eq!(incoming[3],outgoing[0]);
        assert_eq!(jet(incoming[2],incoming[3]),jet(outgoing[0],outgoing[1]));
        let hidden=premultiply(&[255,0,0,0]);let opaque=premultiply(&[0,0,255,255]);
        let alpha=segment(hidden,hidden,opaque,opaque);
        assert!(alpha.into_iter().all(legal));
        let visible=RasterPhase::new(1,2).pixel(alpha);
        assert_eq!(visible,[0,0,255,128]); // hidden red is never blended into visible blue
    }

    #[test]
    fn legal_large_phase_clocks_do_not_collapse_rounding_boundaries(){
        let a=premultiply(&[0,1,3,255]);let z=premultiply(&[1,2,4,255]);
        let controls=segment(a,a,z,z);
        assert_eq!(RasterPhase::new(1,2).pixel(controls),[0,2,4,255]);
        let half=1u128<<100;
        assert_eq!(RasterPhase::new(half,2*half).pixel(controls),[0,2,4,255]);
        assert_eq!(RasterPhase::new(half-1,2*half).pixel(controls),[0,1,3,255]);
        assert_eq!(RasterPhase::new(half+1,2*half).pixel(controls),[1,2,4,255]);
    }

    #[test]
    fn pinned_retained_source_needs_valid_png_chunk_checksums_including_the_trailer(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let authentic=crate::owned_codec::png(&[1,2,3,255],1,1).unwrap();
        assert!(admit_authored_png(&authentic,1,1,&mut b,&c).is_ok());
        for off in [41,authentic.len()-1]{
            let mut changed=authentic.clone();changed[off]^=1;
            assert!(admit_authored_png(&changed,1,1,&mut b,&c).unwrap_err().to_string().contains("chunk CRC"));
        }
    }

    #[test]
    fn actual_retained_pngs_bind_wrapped_seek_interpolation_and_cut_witness(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<24);
        let program=json!({"schema":"asterion.planar-phase-replay-kernel/1",
            "maximumFramePixels":1,"maximumFrames":12,"maximumEncodedFrameBytes":1024});
        let bytes=[100,150,180,30,50].map(|v|crate::owned_codec::png(&[v,v,v,255],1,1).unwrap());
        let request=json!({"frameCount":5,"period":rational(5,2),"delay":rational(1,2),
            "seekKind":"render","width":1,"height":1,"time":rational(5,2),"protected":null});
        let input=|request:Value|{
            let (_,keys)=key_selection(&request,5).unwrap();
            let frames=keys.into_iter().map(|index|json!({"index":index,"sha256":format!("{:x}",Sha256::digest(&bytes[index])),
                "bytes":{"nativeBytes":bytes[index]}})).collect::<Vec<_>>();
            json!({"request":request,"action":"materialize","frames":frames})
        };
        let exact=execute(&program,&input(request.clone()),&mut b,&c).unwrap();
        assert_eq!(exact["raster"]["bytes"]["nativeBytes"],json!(bytes[0]));
        assert_eq!(exact["observation"]["sourcePngByteExact"],true);
        let mut between=request.clone();between["time"]=rational(-1,4);
        let alternative=execute(&program,&input(between.clone()),&mut b,&c).unwrap();
        assert_ne!(alternative["raster"]["bytes"]["nativeBytes"],json!(bytes[0]));
        assert_ne!(alternative["raster"]["bytes"]["nativeBytes"],json!(bytes[4]));
        between["protected"]=json!([true]);
        assert!(execute(&program,&input(between),&mut b,&c).unwrap_err().to_string().contains("protected"));
        let mut seam=request;seam["seekKind"]=json!("observe-cut");
        let mut proof_inputs=input(seam);
        let proof=execute(&program,&proof_inputs,&mut b,&c).unwrap();
        assert_eq!(proof["observation"]["allComparedPremultipliedVisibleJetsExact"],true);
        assert_eq!(proof["observation"]["conventionalRepeatAuthorized"],false);
        proof_inputs["frames"][0]["sha256"]=json!("sha-replaced");
        assert!(execute(&program,&proof_inputs,&mut b,&c).is_err());
    }
}
