//! Generic media projection over an already authorized immutable resource.
//! The caller supplies the existing native resource reader and grant. This
//! module cannot resolve a package, source, selector, lease, or host path.
use crate::{owned_inference,owned_video::{ImageByteSource,ProjectionGrid,decode_png_managed_projection,decode_png_precise_projection,decode_png_exact_tile,decode_jpeg_managed_projection,decode_jpeg_exact_tile,decode_webp_managed_projection,decode_webp_exact_tile,decode_gif_projection,decode_gif_exact_tile,decode_bmp_managed_projection,decode_bmp_exact_tile,decode_tiff_projection,decode_tiff_exact_tile,probe_png_extent,probe_jpeg_extent,probe_tiff_extent,probe_bmp_extent,probe_gif_extent,probe_webp_extent,image_color},operative::Budget,Result};
use serde_json::{json,Value};

#[path="owned_image_region_measurements.rs"]mod region_measurements;
pub(super) use region_measurements::measure as measure_regions;
#[cfg(target_os="android")] pub(crate) use region_measurements::{DecodedFrame,measure_decoded_frame};

const MAX_BLOCK:usize=1<<20;
pub(super) struct CachedResource<'a,'b,F>{
    length:usize,block:usize,cache_start:usize,cache:Vec<u8>,
    read_cap:u64,budget:&'a mut Budget<'b>,read:F,
}
impl<'a,'b,F> CachedResource<'a,'b,F>{
    pub(super) fn new(length:usize,block:usize,read_cap:u64,budget:&'a mut Budget<'b>,read:F)->Self{
        Self{length,block,cache_start:0,cache:Vec::new(),read_cap,budget,read}
    }
    pub(super) fn charge_work(&mut self,work:u64)->Result<()>{self.budget.charge(work,0)}
}
impl<'a,'b,F> ImageByteSource for CachedResource<'a,'b,F>
where F:FnMut(u64,u64,&mut Budget<'b>)->Result<Vec<u8>>{
    fn len(&self)->usize{self.length}
    fn read_at(&mut self,mut offset:usize,mut out:&mut[u8])->Result<()>{
        if offset.checked_add(out.len()).is_none_or(|end|end>self.length){
            return Err("E_RANGE: bounded original resource range".into());
        }
        while !out.is_empty(){
            self.budget.check()?;
            if self.cache.is_empty()||offset<self.cache_start||offset-self.cache_start>=self.cache.len(){
                // Discard the old block before admitting a new native read.
                // The resource reader itself charges its authenticated
                // physical chunk, not merely the selected logical slice.
                self.cache=Vec::new();
                let start=offset/self.block*self.block;
                let end=start.saturating_add(self.block).min(self.length);
                let read=&mut self.read;
                let bytes=self.budget.with_memory_cap(self.read_cap,|budget|
                    read(u64::try_from(start)?,u64::try_from(end)?,budget))?;
                if bytes.len()!=end-start{return Err("E_INTEGRITY: exact native source range".into());}
                self.cache_start=start;self.cache=bytes;
            }
            let start=offset-self.cache_start;
            let take=(self.cache.len()-start).min(out.len());
            self.budget.charge(u64::try_from(take)?.div_ceil(16)+1,0)?;
            out[..take].copy_from_slice(&self.cache[start..start+take]);
            offset+=take;out=&mut out[take..];
        }
        Ok(())
    }
}
fn positive(v:&Value,key:&str)->Result<u64>{
    v[key].as_u64().filter(|n|*n>0).ok_or_else(||format!("E_TYPE: explicit bounded source {key}").into())
}
fn extent<const N:usize>(v:&Value,name:&str)->Result<[u32;N]>{
    let array=v.as_array().filter(|a|a.len()==N).ok_or_else(||format!("E_TYPE: {name}"))?;
    let mut result=[0u32;N];
    for(i,x)in array.iter().enumerate(){result[i]=u32::try_from(x.as_u64().ok_or("E_TYPE: integer image coordinate")?)?;}
    Ok(result)
}
pub(crate) fn condition<'b>(q:&Value,info:&Value,b:&mut Budget<'b>,
    read:impl FnMut(u64,u64,&mut Budget<'b>)->Result<Vec<u8>>)->Result<Value>{
    b.check()?;
    let(codec,mime,implementation)=match(q["codec"].as_str(),info["mime"].as_str()){
        (Some("png"),Some("image/png"))=>("png","image/png","authenticated-range-png-scanline-adam7"),
        (Some("jpeg"),Some("image/jpeg"))=>("jpeg","image/jpeg","authenticated-range-jpeg-mcu-strips"),
        (Some("webp"),Some("image/webp"))=>("webp","image/webp","authenticated-range-webp-rolling-scanlines"),
        (Some("gif"),Some("image/gif"))=>("gif","image/gif","authenticated-range-gif-lzw-scanlines"),
        (Some("tiff"),Some("image/tiff"))=>("tiff","image/tiff","authenticated-range-tiff-strips-tiles"),
        (Some("bmp"),Some("image/bmp"|"image/x-ms-bmp"))=>("bmp",info["mime"].as_str().ok_or("E_TYPE: BMP MIME")?,"authenticated-range-bmp-native-rle-scanlines"),
        _=>return Err("E_UNSUPPORTED: bounded authenticated resource codec".into())
    };
    let size=positive(info,"size")?;
    if size>positive(q,"maximumSourceBytes")?{
        return Err("E_RESOURCE_EXHAUSTED: exact original compressed extent".into());
    }
    let expected=info["sha256"].as_str().filter(|s|s.len()==64&&s.bytes().all(|v|v.is_ascii_hexdigit()))
        .ok_or("E_INTEGRITY: immutable original SHA-256 required")?;
    let maximum=usize::try_from(positive(q,"maximumPixels")?)?;
    let output=extent::<2>(&q["conditioningExtent"],"conditioned image [width,height]")?;
    if output.contains(&0){return Err("E_TYPE: positive conditioned image extent".into());}
    let window=if q["window"].is_null(){None}else{Some(extent::<4>(&q["window"],"oriented source window [x,y,width,height]")?)};
    let mode=match q.get("mode"){None=>"conditioning",Some(v)=>v.as_str().ok_or("E_TYPE: actual image source projection mode")?};
    let exact=mode=="exact-source-tile";
    let source_window=mode=="native-source-window";
    let artwork_canvas=mode=="native-artwork-canvas";
    let header_probe=mode=="native-source-extent";
    if header_probe&&(!matches!(codec,"png"|"jpeg"|"tiff"|"bmp"|"gif"|"webp")||output!=[1,1]||window.is_some()||q.get("origin").is_some()||q.get("outputCanvas").is_some()){
        return Err("E_TYPE: authenticated source extent must use an admitted header codec without raster projection".into());
    }
    if artwork_canvas&&(window.is_some()||q.get("origin").is_some()||q.get("outputCanvas").is_some()){
        return Err("E_TYPE: actual artwork canvas is the whole original oriented raster".into());
    }
    // Ordinary E04 previously used unconditioned code values for these
    // formats, not the managed conditioning route used by E01/E02.
    let artwork_codes=artwork_canvas&&matches!(codec,"png"|"jpeg"|"webp");
    let native_tile=exact||source_window;
    let linear_source=q.get("linearSourcePixels").map(|v|v.as_bool().ok_or("E_TYPE: linear source pixel request")).transpose()?.unwrap_or(false);
    if linear_source&&!exact{return Err("E_TYPE: linear source samples require an exact source tile".into());}
    let grid=if mode=="scaled-source-tile"{
        let canvas=extent::<2>(&q["outputCanvas"],"global reference output canvas [width,height]")?;
        let origin=extent::<2>(&q["origin"],"global reference tile origin [x,y]")?;
        let area=u64::from(canvas[0]).checked_mul(u64::from(canvas[1])).ok_or("E_LIMIT: global reference canvas")?;
        if canvas.contains(&0)||area>u64::try_from(maximum)?||origin[0]>=canvas[0]||origin[1]>=canvas[1]||window.is_some(){
            return Err("E_SCOPE: actual global reference output tile and canvas".into());}
        Some(ProjectionGrid{canvas,origin})
    }else if native_tile||artwork_canvas||header_probe||mode=="conditioning"{None}else{return Err("E_TYPE: actual image source projection mode".into());};
    let full_precision=q.get("fullSamplePrecision").map(|v|v.as_bool().ok_or("E_TYPE: full-precision image conditioning request"))
        .transpose()?.unwrap_or(false);
    let admitted_precision=native_tile||codec=="png"&&(mode=="conditioning"||grid.is_some());
    if full_precision&&!admitted_precision{
        return Err("E_SCOPE: full-precision image samples require an enrolled native tile or PNG projection".into());
    }
    let precise_projection=full_precision&&!native_tile;
    let origin=if native_tile{Some(extent::<2>(&q["origin"],"oriented native source tile origin")?)}else{None};
    if native_tile&&window.is_some(){return Err("E_TYPE: native source tiles do not resample a window".into());}
    let channels=positive(q,"conditioningChannels")?;
    if !matches!(channels,3|4){return Err("E_TYPE: native image conditioning channels".into());}
    let pixels=u64::from(output[0]).checked_mul(u64::from(output[1])).ok_or("E_LIMIT: source conditioning pixel extent")?;
    if pixels>u64::try_from(maximum)?{return Err("E_RESOURCE_EXHAUSTED: source conditioning output pixel grant".into());}
    let elements=pixels.checked_mul(channels).ok_or("E_LIMIT: source conditioning tensor extent")?;
    let result_elements=if exact{pixels.checked_mul(channels+4+if linear_source{3}else{0}).ok_or("E_LIMIT: exact source tile result extent")?}else{elements};
    let retained=result_elements.checked_mul(64).ok_or("E_LIMIT: source conditioning result memory")?;
    // Disjoint ceilings for the actual source reader (including its cache)
    // and the live decoder/result. The caller has already accounted the
    // enclosing resource descriptor and query envelope.
    let available=b.limits.memory_bytes;
    let read_cap=available/3;
    let numeric_cap=available.checked_sub(read_cap).ok_or("E_RESOURCE_EXHAUSTED: image source memory partition")?;
    let block=usize::try_from((MAX_BLOCK as u64).min(read_cap/8).min(b.limits.output_bytes))?;
    if block==0||read_cap<131072{return Err("E_RESOURCE_EXHAUSTED: bounded original range cache".into());}
    let work_limit=b.limits.work;
    let remaining=work_limit.checked_sub(b.work).ok_or("E_INVARIANT: remaining source work")?;
    // Keep source-read accounting and numerical work disjoint. Both are
    // reconciled even when an unsupported, corrupt or revoked input fails.
    let read_work=remaining/2;
    let mut numeric=owned_inference::Budget::new(numeric_cap,remaining-read_work);
    let cancel=b.cancellation();
    numeric.reserve(retained)?;
    b.limits.work=b.work.checked_add(read_work).ok_or("E_LIMIT: source read work ceiling")?;
    let outcome=(||->Result<Value>{
        let mut source=CachedResource{length:usize::try_from(size)?,block,cache_start:0,cache:Vec::new(),
            read_cap,budget:b,read};
        let profile=if artwork_codes{None}else{image_color::read_profile(&mut source,codec,&mut numeric,cancel)?};
        let png_color=if !artwork_codes&&codec=="png"&&profile.is_none(){image_color::read_png_color(&mut source,&mut numeric,cancel)?}else{None};
        let profile_digest=profile.as_ref().map(|raw|{
            use sha2::{Digest,Sha256};format!("{:x}",Sha256::digest(raw))
        });
        if header_probe{
            let header=match codec{
                "png"=>probe_png_extent(&mut source,maximum,&mut numeric,cancel)?,
                "jpeg"=>probe_jpeg_extent(&mut source,maximum,&mut numeric,cancel)?,
                "tiff"=>probe_tiff_extent(&mut source,maximum,&mut numeric,cancel)?,
                "bmp"=>probe_bmp_extent(&mut source,maximum,&mut numeric,cancel)?,
                "gif"=>probe_gif_extent(&mut source,maximum,&mut numeric,cancel)?,
                "webp"=>probe_webp_extent(&mut source,maximum,&mut numeric,cancel)?,
                _=>return Err("E_INVARIANT: authenticated source extent codec was not admitted".into()),
            };
            if !header.digest.eq_ignore_ascii_case(expected){return Err("E_INTEGRITY: authenticated image extent digest mismatch".into());}
            if header.icc_present!=profile.is_some()||header.png_color!=png_color{
                return Err("E_CONFLICT: actual source header and admitted color metadata differ".into());
            }
            return Ok(json!({"sourceSha256":header.digest,"native":{"mime":mime,"width":header.extent[0],"height":header.extent[1],
                "sourceBitDepth":header.depth,"srgbIntent":header.srgb_intent,"otherColorMetadata":header.other_color_metadata,
                "iccProfileSha256":profile_digest,"pngColorSha256":png_color.map(|value|value.digest()),
                "originalResourcePreserved":true,"extentPresentationOrientationApplied":true,
                "extentObservation":"authenticated-original-container-header","rasterSamplesDecoded":false}}));
        }
        let transform=if let Some(raw)=&profile{
            numeric.reserve(image_color::PROFILE_WORKSPACE)?;
            numeric.charge(u64::try_from(raw.len())?.checked_mul(64).and_then(|v|v.checked_add(1<<20)).ok_or("E_LIMIT: actual ICC initialization work")?,cancel)?;
            Some(image_color::ColorTransform::new(raw)?)
        }else if let Some(color)=png_color{numeric.charge(4096,cancel)?;Some(image_color::ColorTransform::new_png(color)?)}else{None};
        if let Some(origin)=origin{
            let tile=if codec=="png"{decode_png_exact_tile(&mut source,maximum,origin,output,&mut numeric,cancel)?}
                else if codec=="jpeg"{decode_jpeg_exact_tile(&mut source,maximum,origin,output,&mut numeric,cancel)?}
                else if codec=="webp"{decode_webp_exact_tile(&mut source,maximum,origin,output,&mut numeric,cancel)?}
                else if codec=="gif"{decode_gif_exact_tile(&mut source,maximum,origin,output,&mut numeric,cancel)?}
                else if codec=="bmp"{decode_bmp_exact_tile(&mut source,maximum,origin,output,&mut numeric,cancel)?}
                else{decode_tiff_exact_tile(&mut source,maximum,origin,output,&mut numeric,cancel)?};
            let retained_bytes=pixels.checked_mul(8).ok_or("E_LIMIT: exact source tile allocation")?;
            let result=(||->Result<Value>{
                if !tile.digest.eq_ignore_ascii_case(expected){return Err("E_INTEGRITY: exact source tile digest mismatch".into());}
                if tile.icc_present!=profile.is_some()||tile.png_color!=png_color||transform.is_some()&&(tile.other_color_metadata||tile.srgb_intent.is_some()){
                    return Err("E_CONFLICT: actual source ICC and competing color metadata".into());
                }
                if (source_window||linear_source)&&tile.other_color_metadata{
                    return Err("E_CAPABILITY: interpreted source samples require admitted original color authority".into());
                }
                numeric.charge(result_elements,cancel)?;
                let n=usize::try_from(pixels)?;let mut values=Vec::new();values.try_reserve_exact(usize::try_from(elements)?)?;
                values.resize(usize::try_from(elements)?,0f32);
                let mut codes=Vec::new();
                if exact{codes.try_reserve_exact(usize::try_from(pixels.checked_mul(4).ok_or("E_LIMIT: exact code extent")?)?)?;}
                let mut linear_values=Vec::<f64>::new();
                if linear_source&&transform.is_some(){let count=usize::try_from(pixels.checked_mul(3).ok_or("E_LIMIT: exact linear RGB extent")?)?;linear_values.try_reserve_exact(count)?;linear_values.resize(count,0.);}
                if exact{for channel in 0..4{for pixel in &tile.pixels{codes.push(pixel[channel]);}}}
                let valid=[output[0].min(tile.extent[0].checked_sub(origin[0]).ok_or("E_SCOPE: native window x")?),
                    output[1].min(tile.extent[1].checked_sub(origin[1]).ok_or("E_SCOPE: native window y")?)];
                let ow=usize::try_from(output[0])?;
                for (i,pixel) in tile.pixels.iter().enumerate(){
                    if source_window&&(i%ow>=valid[0]as usize||i/ow>=valid[1]as usize){continue;}
                    // The decoded original is already exact unsigned RGBA16.
                    // Keep its actual distinctions through the f32 conditioner.
                    let mut converted=if full_precision{pixel.map(|v|f64::from(v)/65535.)}
                        else{pixel.map(|v|f64::from(((u32::from(v)+128)/257)as u8)/255.)};
                    if let Some(transform)=&transform{
                        numeric.charge(1024,cancel)?;
                        let rgb=transform.linear([f64::from(pixel[0])/65535.,f64::from(pixel[1])/65535.,f64::from(pixel[2])/65535.])?;
                        for k in 0..3{converted[k]=image_color::srgb(rgb[k]);if linear_source{linear_values[k*n+i]=rgb[k];}}
                    }
                    for channel in 0..channels as usize{values[channel*n+i]=(converted[channel]*2.-1.)as f32;}
                }
                if let Some(raw)=profile.as_ref().filter(|_|exact){
                    // Account the full portable metadata tree separately
                    // from pixels and transform workspace.
                    numeric.reserve(u64::try_from(raw.len())?.checked_mul(64).ok_or("E_LIMIT: original ICC metadata projection")?)?;
                }
                let mut result=json!({"pixels":{"shape":[1,channels,output[1],output[0]],"values":values},
                    "sourcePixels":if exact{json!({"shape":[1,4,output[1],output[0]],"values":codes,"sampleFormat":"uint16-expanded-rgba"})}else{Value::Null},
                    "linearSourcePixels":if linear_source&&transform.is_some(){json!({"shape":[1,3,output[1],output[0]],"values":linear_values,"sampleFormat":"extended-linear-srgb"})}else{Value::Null},
                    "sourceSha256":tile.digest,"native":{"mime":mime,"width":tile.extent[0],"height":tile.extent[1],
                        "sourceBitDepth":tile.depth,"srgbIntent":tile.srgb_intent,"otherColorMetadata":tile.other_color_metadata,
                        "iccProfile":profile.as_ref().filter(|_|exact).map(|raw|image_color::descriptor(raw)),"iccProfileSha256":profile_digest,
                        "pngColor":png_color.filter(|_|exact).map(|v|v.descriptor()),"pngColorSha256":png_color.map(|v|v.digest()),
                        "conditioningColorSpace":if profile.is_some(){"sRGB-from-authenticated-original-ICC"}else if png_color.is_some(){"sRGB-from-authenticated-original-PNG-color"}else{"native-source-code-values"},
                        "originalResourcePreserved":true,"presentationOrientationApplied":true,
                        "conditioning":{"origin":origin,"extent":output,"validExtent":valid,
                            "padding":if source_window{"zero-conditioning-outside-canvas"}else{"replicated-edge-outside-canvas"},
                            "implementation":match codec{"png"=>"authenticated-range-png-exact-tile","jpeg"=>"authenticated-range-jpeg-native-decoded-tile","webp"=>"authenticated-range-webp-native-decoded-tile","gif"=>"authenticated-range-gif-native-decoded-tile","bmp"=>"authenticated-range-bmp-native-decoded-tile",_=>"authenticated-range-tiff-native-decoded-tile"},"fullOriginalDecodedCanvasRetained":false,
                            "fullOriginalCompressedProjectionRetained":false,
                            "compressedSyntaxCoverage":if codec=="tiff"{Some("intersecting-original-blocks; every block range and complete original digest verified")}else{None}}}});
                if full_precision{result["native"]["conditioning"]["sampleEncoding"]=json!("signed-unit-f32-from-original-code-precision");}
                Ok(result)
            })();
            drop(tile);numeric.release(retained_bytes);return result;
        }
        let(image,precise,(width,height),selected,digest)=if precise_projection{
            let(values,extent,selected,digest)=decode_png_precise_projection(&mut source,maximum,window,output,grid,
                transform.as_ref(),usize::try_from(channels)?,&mut numeric,cancel)?;
            (None,Some(values),extent,selected,digest)
        }else{
            let(image,extent,selected,digest)=if codec=="png"{
                decode_png_managed_projection(&mut source,maximum,window,output,grid,transform.as_ref(),!artwork_codes,&mut numeric,cancel)?
            }else if codec=="jpeg"{decode_jpeg_managed_projection(&mut source,maximum,window,output,grid,transform.as_ref(),!artwork_codes,&mut numeric,cancel)?}
            else if codec=="webp"{decode_webp_managed_projection(&mut source,maximum,window,output,grid,transform.as_ref(),!artwork_codes,&mut numeric,cancel)?}
            else if codec=="gif"{decode_gif_projection(&mut source,maximum,window,output,grid,&mut numeric,cancel)?}
            else if codec=="bmp"{decode_bmp_managed_projection(&mut source,maximum,window,output,grid,transform.as_ref(),true,&mut numeric,cancel)?}
            else{decode_tiff_projection(&mut source,maximum,window,output,grid,transform.as_ref(),true,&mut numeric,cancel)?};
            (Some(image),None,extent,selected,digest)
        };
        let raster_bytes=(if precise_projection{elements.checked_mul(4)}else{pixels.checked_mul(4)})
            .ok_or("E_LIMIT: conditioned image allocation")?;
        if artwork_canvas&&[width,height]!=output{
            // The producer has a fixed sample grid. A successful result
            // must not advertise an implicitly resampled original.
            drop(image);drop(precise);numeric.release(raster_bytes);
            return Err("E_SCOPE: exact source artwork dimensions must match the admitted animation canvas".into());
        }
        if !digest.eq_ignore_ascii_case(expected){
            drop(image);drop(precise);numeric.release(raster_bytes);
            return Err("E_INTEGRITY: authenticated original SHA-256 mismatch".into());
        }
        let converted=(||->Result<Vec<Value>>{
            numeric.charge(elements,cancel)?;
            let n=usize::try_from(elements)?;
            let mut values=Vec::new();values.try_reserve_exact(n)?;
            if let Some(tensor)=&precise{
                if tensor.len()!=n{return Err("E_INTEGRITY: full-precision visual conditioning extent".into());}
                for(index,value)in tensor.iter().enumerate(){if index%4096==0{numeric.charge(0,cancel)?;}values.push(Value::from(*value));}
            }else{
                let raster=image.as_ref().ok_or("E_INVARIANT: actual byte conditioning raster")?;
                for channel in 0..channels as usize{for (index,pixel) in raster.pixels().enumerate(){
                    if index%4096==0{numeric.charge(0,cancel)?;}
                    values.push(Value::from(f32::from(pixel[channel])/127.5-1.0));
                }}
            }
            Ok(values)
        })();
        drop(image);drop(precise);numeric.release(raster_bytes);
        let values=converted?;
        let mut result=json!({"pixels":{"shape":[1,channels,output[1],output[0]]},
            "sourceSha256":digest,"native":{"mime":mime,"width":width,"height":height,
                "originalResourcePreserved":true,"presentationOrientationApplied":true,
                "colorSpace":if transform.is_some(){"sRGB from authenticated original complete color authority; linear-light premultiplied filtering"}else{"actual decoded source code values; original color-profile bytes retained"},
                "iccProfileSha256":profile_digest,"pngColorSha256":png_color.map(|v|v.digest()),
                "conditioning":{"width":output[0],"height":output[1],"channels":channels,
                    "filter":if artwork_canvas{"identity"}else{"lanczos3"},
                    "sourceWindow":selected,"sourceWindowFrame":"EXIF-oriented-pixel-coordinates",
                    "globalOutputGrid":grid.map(|g|json!({"canvas":g.canvas,"origin":g.origin,"padding":"replicated-edge-outside-canvas"})),
                    "implementation":implementation,"fullOriginalDecodedCanvasRetained":false,
                    "fullOriginalCompressedProjectionRetained":false,"canonicalRepresentationReplaced":false,
                    "compressedSyntaxCoverage":if codec=="tiff"{Some("intersecting-original-blocks; every block range and complete original digest verified")}else{None}}}});
        result["pixels"]["values"]=Value::Array(values);
        if precise_projection{result["native"]["conditioning"]["sampleEncoding"]=json!("signed-unit-f32-from-original-code-precision");}
        Ok(result)
    })();
    b.limits.work=work_limit;
    b.record_observed(numeric.work,0,true)?;
    let value=outcome?;
    b.check()?;
    Ok(value)
}

#[cfg(test)]
mod future_tests{
    use super::*;
    use crate::operative::Limits;
    use sha2::{Digest,Sha256};
    use std::{cell::Cell,sync::atomic::AtomicBool};
    #[test]
    fn gif_range_consumer_preserves_exact_codes_and_rejects_wrong_authority()->Result<()>{
        // GIF89a, 2x2, two-entry global palette, full frame, clear and
        // four literal codes followed by EOI (independently packed widths).
        let mut bytes=b"GIF89a\x02\x00\x02\x00\x80\x00\x00\x12\x34\x56\xab\xcd\xef\x2c\x00\x00\x00\x00\x02\x00\x02\x00\x00\x02".to_vec();
        let mut packed=0u32;let mut shift=0;
        for (code,width) in [(4u32,3),(0,3),(1,3),(1,3),(0,4),(5,4)]{packed|=code<<shift;shift+=width;}
        bytes.extend([3,packed as u8,(packed>>8)as u8,(packed>>16)as u8,0,0x3b]);
        let sha=format!("{:x}",Sha256::digest(&bytes));
        let info=json!({"size":bytes.len(),"mime":"image/gif","sha256":sha});
        let q=json!({"codec":"gif","mode":"exact-source-tile","origin":[0,0],
            "maximumSourceBytes":65536,"maximumPixels":4,"conditioningExtent":[2,2],"conditioningChannels":4,"window":null});
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:10_000_000,read_bytes:1<<20,output_bytes:1<<20,memory_bytes:8<<20,depth:32,branches:1000},&cancel);
        let read=|a:u64,z:u64,b:&mut Budget<'_>|->Result<Vec<u8>>{
            assert!(z-a<=MAX_BLOCK as u64);
            b.charge(z-a,z-a)?;Ok(bytes[a as usize..z as usize].to_vec())
        };
        let observed=condition(&q,&info,&mut b,read)?;
        assert_eq!(observed["sourceSha256"],info["sha256"]);
        assert_eq!(observed["sourcePixels"]["values"],json!([
            0x1212,0xabab,0xabab,0x1212,0x3434,0xcdcd,0xcdcd,0x3434,
            0x5656,0xefef,0xefef,0x5656,65535,65535,65535,65535]));
        assert_eq!(observed["native"]["conditioning"]["implementation"],"authenticated-range-gif-native-decoded-tile");
        let mut forged=info.clone();forged["sha256"]=json!("0".repeat(64));
        assert!(condition(&q,&forged,&mut b,read).is_err());
        let mut wrong=info;wrong["mime"]=json!("image/png");
        assert!(condition(&q,&wrong,&mut b,read).is_err());
        Ok(())
    }
    #[test]
    fn native_artwork_canvas_keeps_source_codes_alpha_and_fixed_extent()->Result<()>{
        use image::ImageEncoder;
        let mut bytes=Vec::new();
        // Keep the color even in a fully transparent source pixel; unmanaged
        // code preservation is not the premultiplied/ICC conditioning path.
        let pixels=[13,71,200,0,39,113,209,127];
        image::codecs::png::PngEncoder::new(&mut bytes).write_image(&pixels,2,1,image::ExtendedColorType::Rgba8)?;
        let info=json!({"size":bytes.len(),"mime":"image/png","sha256":format!("{:x}",Sha256::digest(&bytes))});
        let mut q=json!({"codec":"png","mode":"native-artwork-canvas","maximumSourceBytes":65536,
            "maximumPixels":2,"conditioningExtent":[2,1],"conditioningChannels":4,"window":null});
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:10_000_000,read_bytes:1<<20,output_bytes:1<<20,memory_bytes:8<<20,
            depth:32,branches:1000},&cancel);
        let read=|a:u64,z:u64,b:&mut Budget<'_>|->Result<Vec<u8>>{
            assert!(z-a<=MAX_BLOCK as u64);
            b.charge(z-a,z-a)?;Ok(bytes[a as usize..z as usize].to_vec())
        };
        let observed=condition(&q,&info,&mut b,read)?;
        let planar=[13u8,39,71,113,200,209,0,127].map(|v|f32::from(v)/127.5-1.);
        assert_eq!(observed["sourceSha256"],info["sha256"]);
        assert_eq!(observed["pixels"]["shape"],json!([1,4,1,2]));
        assert_eq!(observed["pixels"]["values"],json!(planar));
        assert_eq!(observed["native"]["conditioning"]["filter"],"identity");
        assert_eq!(observed["native"]["conditioning"]["fullOriginalCompressedProjectionRetained"],false);
        q["conditioningExtent"]=json!([1,1]);
        assert!(condition(&q,&info,&mut b,read).is_err());
        q["conditioningExtent"]=json!([2,1]);
        let mut wrong=info.clone();wrong["sha256"]=json!("0".repeat(64));
        assert!(condition(&q,&wrong,&mut b,read).is_err());
        Ok(())
    }
    #[test]
    fn authenticated_extent_cannot_substitute_for_raster_observation()->Result<()>{
        use image::ImageEncoder;
        let mut png=crate::owned_codec::png(&[200,30,10,255,1,2,3,200],2,1)?;
        let mut jpeg=Vec::new();
        image::codecs::jpeg::JpegEncoder::new(&mut jpeg)
            .write_image(&[200,30,10,1,2,3],2,1,image::ExtendedColorType::Rgb8)?;
        let cancel=AtomicBool::new(false);
        let budget=||Budget::new(Limits{work:10_000_000,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:8<<20,depth:32,branches:1000},&cancel);
        let mut q=json!({"codec":"png","mode":"native-source-extent","maximumSourceBytes":65536,
            "maximumPixels":2,"conditioningExtent":[1,1],"conditioningChannels":4,"window":null});
        let query=|bytes:&[u8],mime:&str,request:&Value|->Result<Value>{
            let info=json!({"size":bytes.len(),"mime":mime,"sha256":format!("{:x}",Sha256::digest(bytes))});
            condition(request,&info,&mut budget(),|a,z,b|{
                b.charge(z-a,z-a)?;Ok(bytes[a as usize..z as usize].to_vec())
            })
        };
        for (codec,mime,raw) in [("png","image/png",png.as_slice()),("jpeg","image/jpeg",jpeg.as_slice())]{
            q["codec"]=json!(codec);
            let result=query(raw,mime,&q)?;
            assert_eq!(result["native"]["width"],2);assert_eq!(result["native"]["height"],1);
            assert_eq!(result["sourceSha256"],json!(format!("{:x}",Sha256::digest(raw))));
            assert_eq!(result["native"]["rasterSamplesDecoded"],false);assert!(result.get("pixels").is_none());
        }
        // An EXIF quarter turn changes only the presentation extent.
        let exif=b"Exif\0\0II\x2a\0\x08\0\0\0\x01\0\x12\x01\x03\0\x01\0\0\0\x06\0\0\0\0\0\0\0";
        let mut segment=vec![0xff,0xe1];
        segment.extend_from_slice(&u16::try_from(exif.len()+2)?.to_be_bytes());segment.extend_from_slice(exif);
        drop(jpeg.splice(2..2,segment));
        q["codec"]=json!("jpeg");
        let rotated=query(&jpeg,"image/jpeg",&q)?;
        assert_eq!(rotated["native"]["width"],1);assert_eq!(rotated["native"]["height"],2);
        // Keep the original container and CRCs exact but make its compressed
        // image data invalid. A probe must not hand out invented pixels.
        let chunk=png.windows(4).position(|bytes|bytes==b"IDAT").ok_or("E_TEST: encoded PNG IDAT")?;
        let size=u32::from_be_bytes(png[chunk-4..chunk].try_into()?)as usize;
        png[chunk+4..chunk+6].copy_from_slice(&[0,0]);
        let end=chunk+4+size;let mut crc=!0u32;
        q["codec"]=json!("png");
        // Bad container integrity is rejected even by the extent-only
        // path. Repair the checksum before separating container admission
        // from the deliberately invalid compressed image stream.
        assert!(query(&png,"image/png",&q).is_err());
        for &byte in &png[chunk..end]{
            crc^=u32::from(byte);
            for _ in 0..8{crc=(crc>>1)^(0xedb8_8320u32&0u32.wrapping_sub(crc&1));}
        }
        png[end..end+4].copy_from_slice(&(!crc).to_be_bytes());
        assert_eq!(query(&png,"image/png",&q)?["native"]["rasterSamplesDecoded"],false);
        q["mode"]=json!("native-source-window");q["origin"]=json!([0,0]);
        assert!(query(&png,"image/png",&q).is_err());

        // A rotated TIFF directory and all original ranges can be
        // authenticated without presenting an invalid PackBits literal as a raster.
        let mut tiff=b"II\x2a\x00\x08\x00\x00\x00".to_vec();
        let tags=[(256u16,4u16,2u32),(257,4,1),(258,3,8),(259,3,32773),(262,3,1),
            (273,4,134),(274,3,6),(277,3,1),(278,4,1),(279,4,2)];
        tiff.extend((tags.len()as u16).to_le_bytes());
        for(tag,kind,value)in tags{tiff.extend(tag.to_le_bytes());tiff.extend(kind.to_le_bytes());
            tiff.extend(1u32.to_le_bytes());tiff.extend(value.to_le_bytes());}
        tiff.extend(0u32.to_le_bytes());assert_eq!(tiff.len(),134);tiff.extend([1,10]);
        q["codec"]=json!("tiff");q["mode"]=json!("native-source-extent");
        q.as_object_mut().unwrap().remove("origin");
        let probe=query(&tiff,"image/tiff",&q)?;
        assert_eq!(probe["native"]["width"],1);assert_eq!(probe["native"]["height"],2);
        assert_eq!(probe["native"]["rasterSamplesDecoded"],false);assert!(probe.get("pixels").is_none());
        assert_eq!(probe["sourceSha256"],json!(format!("{:x}",Sha256::digest(&tiff))));
        q["mode"]=json!("native-source-window");q["origin"]=json!([0,0]);
        assert!(query(&tiff,"image/tiff",&q).is_err());

        // Top-down indexed BMP with exact physical extent and one palette
        // entry; the second source pixel falsely refers to index one.
        let mut bmp=[0u8;62];
        bmp[..2].copy_from_slice(b"BM");
        bmp[2..6].copy_from_slice(&62u32.to_le_bytes());
        bmp[10..14].copy_from_slice(&58u32.to_le_bytes());
        bmp[14..18].copy_from_slice(&40u32.to_le_bytes());
        bmp[18..22].copy_from_slice(&2i32.to_le_bytes());
        bmp[22..26].copy_from_slice(&(-1i32).to_le_bytes());
        bmp[26..28].copy_from_slice(&1u16.to_le_bytes());
        bmp[28..30].copy_from_slice(&8u16.to_le_bytes());
        bmp[34..38].copy_from_slice(&4u32.to_le_bytes());
        bmp[46..50].copy_from_slice(&1u32.to_le_bytes());
        bmp[59]=1;
        q["codec"]=json!("bmp");q["mode"]=json!("native-source-extent");
        q.as_object_mut().unwrap().remove("origin");
        for mime in ["image/bmp","image/x-ms-bmp"]{
            let probe=query(&bmp,mime,&q)?;
            assert_eq!(probe["native"]["width"],2);assert_eq!(probe["native"]["height"],1);
            assert_eq!(probe["native"]["rasterSamplesDecoded"],false);assert!(probe.get("pixels").is_none());
            assert_eq!(probe["sourceSha256"],json!(format!("{:x}",Sha256::digest(bmp))));
        }
        let mut truncated=bmp[..61].to_vec();
        truncated[2..6].copy_from_slice(&61u32.to_le_bytes());
        assert!(query(&truncated,"image/bmp",&q).is_err());
        q["mode"]=json!("native-source-window");q["origin"]=json!([0,0]);
        assert!(query(&bmp,"image/bmp",&q).is_err());
        bmp[59]=0;
        assert!(query(&bmp,"image/bmp",&q).is_ok());
        Ok(())
    }

    #[test]
    fn gif_and_webp_extent_authenticate_framing_without_claiming_entropy()->Result<()>{
        // GIF logical canvas 2x1, one admitted still, correct sub-block
        // framing, but the first LZW code is not an initial clear.
        let gif=[b"GIF89a".as_slice(),&[2,0,1,0,0x80,0,0],&[0,0,0,255,255,255],
            &[0x2c,0,0,0,0,2,0,1,0,0,2,1,0,0,0x3b]].concat();
        // Simple WebP RIFF, VP8L extent 2x1, empty coded body and exact RIFF
        // pad. This is intentionally not an independently observed raster.
        let webp=b"RIFF\x12\x00\x00\x00WEBPVP8L\x05\x00\x00\x00\x2f\x01\x00\x00\x00\x00";
        let cancel=AtomicBool::new(false);
        let budget=||Budget::new(Limits{work:10_000_000,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:8<<20,depth:32,branches:1000},&cancel);
        let query=|bytes:&[u8],mime:&str,request:&Value|->Result<Value>{
            let info=json!({"size":bytes.len(),"mime":mime,"sha256":format!("{:x}",Sha256::digest(bytes))});
            condition(request,&info,&mut budget(),|a,z,b|{
                b.charge(z-a,z-a)?;Ok(bytes[a as usize..z as usize].to_vec())
            })
        };
        for (codec,mime,raw) in [("gif","image/gif",gif.as_slice()),("webp","image/webp",webp.as_slice())]{
            let mut q=json!({"codec":codec,"mode":"native-source-extent","maximumSourceBytes":65536,
                "maximumPixels":2,"conditioningExtent":[1,1],"conditioningChannels":4,"window":null});
            let probe=query(raw,mime,&q)?;
            assert_eq!(probe["native"]["width"],2);assert_eq!(probe["native"]["height"],1);
            assert_eq!(probe["sourceSha256"],json!(format!("{:x}",Sha256::digest(raw))));
            assert_eq!(probe["native"]["rasterSamplesDecoded"],false);assert!(probe.get("pixels").is_none());
            assert!(query(&raw[..raw.len()-1],mime,&q).is_err());
            if codec=="gif"{
                let mut animated=raw[..raw.len()-1].to_vec();
                animated.extend_from_slice(&raw[19..]);
                assert!(query(&animated,mime,&q).is_err());
            }
            q["mode"]=json!("native-source-window");q["origin"]=json!([0,0]);
            assert!(query(raw,mime,&q).is_err());
        }
        Ok(())
    }

    #[test]
    fn learned_reference_conditioning_does_not_quantize_16_bit_png_to_display_codes()->Result<()>{
        use image::ImageEncoder;
        let rgba=[12345u16,23456,34567,54321];
        let mut pixels=Vec::new();for _ in 0..2{for value in rgba{pixels.extend(value.to_ne_bytes());}}
        let mut bytes=Vec::new();
        image::codecs::png::PngEncoder::new(&mut bytes).write_image(&pixels,2,1,image::ExtendedColorType::Rgba16)?;
        let info=json!({"size":bytes.len(),"mime":"image/png","sha256":format!("{:x}",Sha256::digest(&bytes))});
        let q=json!({"codec":"png","maximumSourceBytes":65536,"maximumPixels":8,
            "conditioningExtent":[2,1],"conditioningChannels":4,"window":null});
        let cancel=AtomicBool::new(false);
        let run=|request:&Value|->Result<Value>{
            let mut budget=Budget::new(Limits{work:10_000_000,read_bytes:1<<20,output_bytes:1<<20,memory_bytes:8<<20,
                depth:32,branches:1000},&cancel);
            condition(request,&info,&mut budget,|a,z,b|{
                b.charge(z-a,z-a)?;Ok(bytes[a as usize..z as usize].to_vec())
            })
        };
        let legacy=run(&q)?;
        let mut overview=q.clone();overview["fullSamplePrecision"]=json!(true);
        let mut scaled=q.clone();scaled["mode"]=json!("scaled-source-tile");scaled["origin"]=json!([2,0]);scaled["outputCanvas"]=json!([4,2]);
        let mut exact=q.clone();exact["mode"]=json!("native-source-window");exact["origin"]=json!([0,0]);
        for historical in [&scaled,&exact]{
            let output=run(historical)?;
            assert!(output["native"]["conditioning"].get("sampleEncoding").is_none());
        }
        scaled["fullSamplePrecision"]=json!(true);exact["fullSamplePrecision"]=json!(true);
        for output in [run(&overview)?,run(&scaled)?,run(&exact)?]{
            assert_eq!(output["sourceSha256"],info["sha256"]);
            assert_eq!(output["pixels"]["shape"],json!([1,4,1,2]));
            assert_eq!(output["native"]["conditioning"]["sampleEncoding"],"signed-unit-f32-from-original-code-precision");
            for (k,code) in rgba.into_iter().enumerate(){
                let v=f64::from(code)/65535.*2.-1.;
                for i in [k*2,k*2+1]{assert!((output["pixels"]["values"][i].as_f64().unwrap()-v).abs()<1e-6);}
                assert!((legacy["pixels"]["values"][k*2].as_f64().unwrap()-v).abs()>1e-6);
            }
        }
        Ok(())
    }

    #[test]
    fn exact_range_only_and_forged_source_digest()->Result<()>{
        use image::ImageEncoder;
        let mut bytes=Vec::new();
        let pixels=vec![71u8;32*16*4];
        image::codecs::png::PngEncoder::new(&mut bytes).write_image(&pixels,32,16,image::ExtendedColorType::Rgba8)?;
        let digest=format!("{:x}",Sha256::digest(&bytes));
        let info=json!({"size":bytes.len(),"mime":"image/png","sha256":digest});
        let q=json!({"codec":"png","maximumSourceBytes":65536,"maximumPixels":512,"conditioningExtent":[7,5],"conditioningChannels":4,"window":null});
        let cancel=AtomicBool::new(false);
        let reads=Cell::new(0);
        let mut budget=Budget::new(Limits{work:100_000_000,read_bytes:1<<20,output_bytes:1<<20,memory_bytes:8<<20,depth:32,branches:1000},&cancel);
        let result=condition(&q,&info,&mut budget,|a,z,b|{
            assert!(z-a<=MAX_BLOCK as u64);reads.set(reads.get()+1);
            b.charge(z-a,z-a)?;Ok(bytes[a as usize..z as usize].to_vec())
        })?;
        assert_eq!(result["sourceSha256"],info["sha256"]);
        assert_eq!(result["pixels"]["shape"],json!([1,4,5,7]));
        assert!(reads.get()>0&&budget.read_bytes>0&&budget.work>0);
        let mut bad=info;bad["sha256"]=json!("0".repeat(64));
        let previous=budget.work;
        assert!(condition(&q,&bad,&mut budget,|a,z,b|{
            b.charge(z-a,z-a)?;Ok(bytes[a as usize..z as usize].to_vec())
        }).is_err());
        assert!(budget.work>previous);
        Ok(())
    }
}
