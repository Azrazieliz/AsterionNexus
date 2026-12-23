//! An exact original 16-bit registered axial first-hit depth raster is an
//! operational geometric witness. Invalid or no-return codes stay unknown;
//! neither a depth map nor its retrieval alone asserts an occupied solid.
use super::{count,positive,scalar};
use crate::{owned_inference::Budget,Result};
use image::{DynamicImage,ImageFormat,ImageReader};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{io::Cursor,sync::atomic::{AtomicBool,Ordering}};

pub(super) struct Observation{pub(super) raster:DepthRaster,pub(super) receipt:Value}
type Bounds=Option<[f64;2]>;
const CODE_COUNT:usize=1<<16;

pub(super) struct DepthRaster{codes:Vec<u16>,calibration:Calibration}
enum Calibration{
    Direct{scale:f64,offset:f64,error:f64,no_return:Vec<u16>},
    Cached(Vec<Bounds>),
}
impl DepthRaster{
    pub(super) fn len(&self)->usize{self.codes.len()}
    #[cfg(test)]
    pub(super) fn fixture(codes:Vec<u16>,scale:f64,offset:f64,error:f64,no_return:Vec<u16>)->Self{
        Self{codes,calibration:Calibration::Direct{scale,offset,error,no_return}}
    }
    pub(super) fn interval(&self,index:usize)->Bounds{
        let code=*self.codes.get(index)?;
        match &self.calibration{
            Calibration::Cached(rows)=>rows[usize::from(code)],
            Calibration::Direct{scale,offset,error,no_return}=>{
                if no_return.binary_search(&code).is_ok(){None}
                else{metric(code,*scale,*offset,*error)}
            }
        }
    }
    pub(super) fn interval_work(&self)->u64{
        match &self.calibration{
            Calibration::Cached(_)=>8,
            Calibration::Direct{no_return,..}=>48+u64::from(no_return.len().checked_ilog2().unwrap_or(0))*8,
        }
    }
    fn retained_bytes(&self)->Result<u64>{
        let calibrations=match &self.calibration{
            Calibration::Cached(rows)=>u64::try_from(rows.capacity())?.checked_mul(u64::try_from(std::mem::size_of::<Bounds>())?),
            Calibration::Direct{no_return,..}=>u64::try_from(no_return.capacity())?.checked_mul(2),
        }.ok_or("E_LIMIT: compact original depth calibration residency")?;
        u64::try_from(self.codes.capacity())?.checked_mul(2).and_then(|v|v.checked_add(calibrations))
            .ok_or_else(||"E_LIMIT: actual compact registered original depth raster".into())
    }
}

fn outward(v:f64,up:bool)->f64{
    if !v.is_finite(){return v;}
    if v==0.{return if up{f64::from_bits(1)}else{-f64::from_bits(1)};}
    f64::from_bits(if (v>0.)==up{v.to_bits()+1}else{v.to_bits()-1})
}
fn metric(code:u16,scale:f64,offset:f64,error:f64)->Option<[f64;2]>{
    // Each floating operation independently expands its own bound. The
    // stored scale and offset are the exact registered binary64 calibration;
    // error separately covers the original instrument and code quantization.
    let product=f64::from(code)*scale;
    let lo=outward(outward(outward(product,false)+offset,false)-error,false);
    let hi=outward(outward(outward(product,true)+offset,true)+error,true);
    (lo.is_finite()&&hi.is_finite()&&lo>0.&&hi>=lo).then_some([lo,hi])
}
pub(super) struct CancelReader<'a>{bytes:Cursor<&'a[u8]>,cancel:&'a AtomicBool}
impl<'a> CancelReader<'a>{
    pub(super) fn new(bytes:&'a [u8],cancel:&'a AtomicBool)->Self{Self{bytes:Cursor::new(bytes),cancel}}
}
impl std::io::Read for CancelReader<'_>{
    fn read(&mut self,out:&mut[u8])->std::io::Result<usize>{
        if self.cancel.load(Ordering::Relaxed){return Err(std::io::Error::other("E_CANCELLED: registered depth decode"));}
        let n=out.len().min(4096);
        std::io::Read::read(&mut self.bytes,&mut out[..n])
    }
}
impl std::io::BufRead for CancelReader<'_>{
    fn fill_buf(&mut self)->std::io::Result<&[u8]>{
        if self.cancel.load(Ordering::Relaxed){return Err(std::io::Error::other("E_CANCELLED: registered depth decode"));}
        let data=std::io::BufRead::fill_buf(&mut self.bytes)?;
        Ok(&data[..data.len().min(4096)])
    }
    fn consume(&mut self,amount:usize){std::io::BufRead::consume(&mut self.bytes,amount);}
}
impl std::io::Seek for CancelReader<'_>{
    fn seek(&mut self,position:std::io::SeekFrom)->std::io::Result<u64>{
        if self.cancel.load(Ordering::Relaxed){return Err(std::io::Error::other("E_CANCELLED: registered depth decode"));}
        std::io::Seek::seek(&mut self.bytes,position)
    }
}
pub(super) fn acquire(view:&Value,policy:&Value,width:usize,height:usize,aggregate:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<Observation>{
    let source=&view["nativeDepth"];
    if source["schema"]!="asterion.character-calibrated-original-depth/1"||source["captureRoot"]!=view["evidenceRoot"]||
        source["frame"]!=view["frame"]||source["component"]!=view["component"]||source["extent"]!=view["extent"]||
        source["pixelConvention"]!="top-left-pixel-cell"||source["mime"]!="image/png"||
        source["kind"]!="first-visible-axial-depth-rounded"||source["units"]!="m"||
        source["sourceRoot"].as_str().is_none_or(|v|v.is_empty()||v.len()>256)||!view["frontDepth"].is_null(){
        return Err("E_EVIDENCE: exact registered native first-hit depth, not a second or rescaled camera".into());
    }
    let scale=positive(&source["metresPerCode"])?;let offset=scalar(&source["offsetMetres"])?;
    let error=positive(&source["maximumAbsoluteErrorMetres"])?;
    if error<0.5*scale{return Err("E_EVIDENCE: depth uncertainty must include the signed rounded-code quantization".into());}
    let invalid=source["invalidCodes"].as_array().ok_or("E_EVIDENCE: actual registered no-return code set")?;
    if invalid.len()>u16::MAX as usize+1{return Err("E_LIMIT: actual registered no-return code set".into());}
    let expected=source["sha256"].as_str().filter(|v|v.len()==64&&v.bytes().all(|v|matches!(v,b'a'..=b'f'|b'0'..=b'9')))
        .ok_or("E_EVIDENCE: exact signed original depth byte hash")?;
    let encoded=&view["nativeDepthInput"];
    let rows=encoded.get("nativeBytes").unwrap_or(encoded).as_array().ok_or("E_EVIDENCE: complete authorized native depth bytes")?;
    if rows.is_empty()||rows.len()!=count(&source["encodedBytes"])?||rows.len()>count(&policy["maximumEncodedBytesPerDepth"])?{
        return Err("E_LIMIT: actual encoded registered depth size".into());
    }
    *aggregate=aggregate.checked_sub(rows.len()).ok_or("E_LIMIT: actual aggregate registered depth byte allowance")?;
    let pixels=width.checked_mul(height).ok_or("E_LIMIT: registered native depth pixel extent")?;
    let result=b.with_live_scope(|b|->Result<Observation>{
    let baseline=b.live_bytes;
    let compressed=u64::try_from(rows.len())?;
    let decoding=u64::try_from(pixels)?.checked_mul(16).and_then(|n|n.checked_add(compressed.checked_mul(4)?))
        .and_then(|n|n.checked_add(196608)).ok_or("E_LIMIT: registered depth decoder workspace")?;
    b.reserve(decoding)?;
    let mut raw=Vec::with_capacity(rows.len());let mut digest=Sha256::new();
    for chunk in rows.chunks(4096){
        b.charge(u64::try_from(chunk.len())?.checked_mul(8).ok_or("E_LIMIT: registered native depth source authentication")?,c)?;
        let at=raw.len();for item in chunk{raw.push(u8::try_from(count(item)?)?);}
        digest.update(&raw[at..]);
    }
    if format!("{:x}",digest.finalize())!=expected{return Err("E_EVIDENCE: registered native depth SHA-256 differs from signed original".into());}
    super::mask::admitted_png(&raw,16,&[0],b,c)?;
    let w=u32::try_from(width)?;let h=u32::try_from(height)?;
    // Read the actual IHDR extent before allowing decoder allocation, then
    // preserve 16-bit native samples. RGBA8 or gamma/display conversion
    // would silently destroy the metric depth code domain.
    let original_w=u32::from_be_bytes(raw[16..20].try_into()?);let original_h=u32::from_be_bytes(raw[20..24].try_into()?);
    if (original_w,original_h)!=(w,h){return Err("E_INTEGRITY: registered native depth raster differs from calibrated extent".into());}
    b.charge(u64::try_from(pixels)?.checked_mul(512).and_then(|n|n.checked_add(compressed.checked_mul(16)?))
        .ok_or("E_LIMIT: actual registered depth codec work")?,c)?;
    let mut reader=ImageReader::with_format(CancelReader::new(&raw,c),ImageFormat::Png);
    let mut limits=image::Limits::default();limits.max_image_width=Some(w);limits.max_image_height=Some(h);limits.max_alloc=Some(decoding);
    reader.limits(limits);
    let decoded=reader.decode()?;b.charge(0,c)?;
    let DynamicImage::ImageLuma16(decoded)=decoded else{return Err("E_INTEGRITY: actual PNG codec did not preserve the unsigned 16-bit depth code domain".into());};
    if decoded.dimensions()!=(w,h){return Err("E_INTEGRITY: decoded registered depth differs from calibrated extent".into());}
    let codes=decoded.into_raw();
    drop(raw);
    if codes.len()!=pixels{return Err("E_INTEGRITY: exact decoded registered pixel count".into());}
    // Decoder scratch is no longer live. Protect only actual retained
    // packed original pixels and the calibration representation below.
    let code_bytes=u64::try_from(codes.capacity())?.checked_mul(2).ok_or("E_LIMIT: compact original depth codes")?;
    b.live_bytes=baseline;b.reserve(code_bytes)?;
    let no_return_bytes=u64::try_from(invalid.len())?.checked_mul(2).ok_or("E_LIMIT: original no-return code roster")?;
    b.reserve(no_return_bytes)?;
    let mut no_return=Vec::new();no_return.try_reserve_exact(invalid.len())?;
    for row in invalid{
        b.charge(4,c)?;
        no_return.push(u16::try_from(count(row)?)?);
    }
    let comparison_work=u64::try_from(no_return.len())?.checked_mul(8+8*u64::from(no_return.len().checked_ilog2().unwrap_or(0)))
        .ok_or("E_LIMIT: original no-return roster verification")?;
    b.charge(comparison_work,c)?;
    no_return.sort_unstable();
    if no_return.windows(2).any(|p|p[0]==p[1]){return Err("E_EVIDENCE: duplicate registered no-return depth pixel code".into());}
    let table_bytes=u64::try_from(CODE_COUNT)?.checked_mul(std::mem::size_of::<Bounds>() as u64)
        .ok_or("E_LIMIT: compact original depth calibration table")?;
    // The full 16-bit code table is cheaper than an expanded coordinate
    // raster for larger acquisitions, preserving fast random metric access.
    // Small views evaluate the same bound only when a consumer asks for it.
    let calibration=if pixels>=2*CODE_COUNT&&b.max_bytes.saturating_sub(b.live_bytes)/8>=table_bytes{
        b.reserve(table_bytes)?;
        let mut table=Vec::new();table.try_reserve_exact(CODE_COUNT)?;
        let mut invalid=no_return.iter().copied().peekable();
        for n in 0..=u16::MAX{
            if n%1024==0{b.charge(1024*32,c)?;}
            let bounds=if invalid.next_if_eq(&n).is_some(){None}else{metric(n,scale,offset,error)};
            table.push(bounds);
        }
        drop(no_return);b.release(no_return_bytes);
        Calibration::Cached(table)
    }else{
        Calibration::Direct{scale,offset,error,no_return}
    };
    let raster=DepthRaster{codes,calibration};
    let mut observed=0usize;
    for start in (0..pixels).step_by(4096){
        let end=start.saturating_add(4096).min(pixels);
        b.charge(u64::try_from(end-start)?.checked_mul(raster.interval_work()).ok_or("E_LIMIT: actual original registered depth count")?,c)?;
        for i in start..end{observed+=usize::from(raster.interval(i).is_some());}
    }
    if observed==0{return Err("E_EVIDENCE: registered native depth has no admissible finite first hit".into());}
    b.reserve(2048)?;
    Ok(Observation{raster,receipt:json!({"state":"decoded-exact-registered-first-hit-depth","sourceRoot":source["sourceRoot"],
        "sha256":expected,"observedDepthPixels":observed,"unknownDepthPixels":pixels-observed,"encodedBytes":rows.len(),
        "kind":"outward metric axial first-hit bounds; no-return pixels do not carve an occupied solid"})})
    })?;
    let retained=result.raster.retained_bytes()?.checked_add(2048).ok_or("E_LIMIT: retained compact depth and signed receipt")?;
    b.reserve(retained)?;
    Ok(result)
}

#[cfg(test)]
mod future_compact_registered_depth_fixtures{
    use super::*;
    use image::ImageEncoder;
    fn capture()->Value{
        let (w,h)=(512u32,256u32);
        let bytes=(0..w*h).flat_map(|i|[0u16,1500,2000,u16::MAX][i as usize%4].to_ne_bytes()).collect::<Vec<_>>();
        let mut png=Vec::new();
        image::codecs::png::PngEncoder::new(&mut png).write_image(&bytes,w,h,image::ExtendedColorType::L16).unwrap();
        json!({"evidenceRoot":"original-fixture","frame":"world","component":"actual-body","extent":[w,h],
            "nativeDepth":{"schema":"asterion.character-calibrated-original-depth/1","captureRoot":"original-fixture",
                "frame":"world","component":"actual-body","extent":[w,h],"pixelConvention":"top-left-pixel-cell",
                "mime":"image/png","kind":"first-visible-axial-depth-rounded","units":"m","sourceRoot":"original-16-bit",
                "metresPerCode":0.001,"offsetMetres":0.25,"maximumAbsoluteErrorMetres":0.001,
                "invalidCodes":[u16::MAX,0u16],"encodedBytes":png.len(),"sha256":format!("{:x}",Sha256::digest(&png))},
            "nativeDepthInput":{"nativeBytes":png}})
    }

    #[test]
    fn both_live_representations_observe_exact_same_original_intervals_and_no_returns()->Result<()>{
        let c=AtomicBool::new(false);
        let view=capture();
        let size=count(&view["nativeDepth"]["encodedBytes"])?;
        let policy=json!({"maximumEncodedBytesPerDepth":size});
        let mut small=Budget::new(5<<20,500_000_000);
        let mut large=Budget::new(32<<20,500_000_000);
        let mut input=size;
        let direct=acquire(&view,&policy,512,256,&mut input,&mut small,&c)?;
        assert_eq!(input,0);
        input=size;
        let table=acquire(&view,&policy,512,256,&mut input,&mut large,&c)?;
        assert!(matches!(&direct.raster.calibration,Calibration::Direct{..}));
        assert!(matches!(&table.raster.calibration,Calibration::Cached(_)));
        assert_eq!(direct.receipt,table.receipt);
        assert!(small.live_bytes<300_000);
        assert!(large.live_bytes<2_000_000);
        for i in [0,1,2,3,15505,CODE_COUNT-1,2*CODE_COUNT-2,2*CODE_COUNT-1]{
            let bounds=direct.raster.interval(i);
            assert_eq!(bounds,table.raster.interval(i));
            match i%4{
                0|3=>assert_eq!(bounds,None),
                which=>{
                    let actual=if which==1{1.75}else{2.25};
                    let [lo,hi]=bounds.unwrap();
                    assert!(lo<=actual-0.001&&hi>=actual+0.001);
                    assert!(hi-lo<0.00200000000002);
                }
            }
        }
        let mut corrupt=view.clone();
        corrupt["nativeDepth"]["sha256"]=json!("0".repeat(64));
        let before=small.live_bytes;
        input=size;
        assert!(acquire(&corrupt,&policy,512,256,&mut input,&mut small,&c).is_err());
        assert_eq!(small.live_bytes,before,"failed allocation must not retain depth memory");
        assert_eq!(input,0,"actual already admitted input bytes are not silently restored");
        Ok(())
    }
}
