//! Generic portable conventional-media codecs used by file-owned programs.
//! Domain construction, source roles, sampling and learned state remain owned
//! by the invoking file. This module cannot open a host path or acquire data.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{io::{Cursor,Write},sync::atomic::AtomicBool};
#[path="owned_document_codec.rs"]mod document;
#[path="owned_codec_mechanical_glb.rs"]mod mechanical_glb;
#[path="owned_codec_material_glb.rs"]mod material_glb;
#[path="owned_codec_pivot_glb.rs"]pub(crate) mod pivot_glb;
#[path="owned_codec_stereo_roles.rs"]pub(crate) mod stereo_roles;
#[path="owned_codec_character_diffuse.rs"]pub(crate) mod character_diffuse;
#[path="owned_codec_primary_glb_clip.rs"]mod primary_glb_clip;
#[path="owned_codec_view_camera_glb.rs"]pub(crate) mod view_camera_glb;

#[path="owned_codec_glb_edit.rs"]mod imported_glb_edit;
pub(crate) use imported_glb_edit::revise_native_bytes;
pub(crate) fn pack_glb(doc:&Value,bin:&[u8],b:&mut Budget,c:&AtomicBool)->Result<Vec<u8>>{
    if bin.len()%4!=0{return Err("E_ALIGNMENT: unpadded GLB binary".into());}
    material_glb::serialize(doc,bin,&[],b,c)
}
pub(crate) fn edit_original_glb(raw:&Value,digest:&Value,request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    imported_glb_edit::revise(raw,digest,request,policy,b,c)
}

fn integer(v:&Value,key:&str)->Result<usize>{Ok(usize::try_from(v[key].as_u64().ok_or_else(||format!("E_TYPE: codec {key}"))?)?)}
fn number(v:&Value)->Result<f64>{v.as_f64().filter(|n|n.is_finite()).ok_or_else(||"E_TYPE: finite media sample".into())}
fn byte_extent(values:&[usize])->Result<usize>{values.iter().try_fold(1usize,|a,n|a.checked_mul(*n).ok_or_else(||"E_LIMIT: media extent".into()))}
fn shape(v:&Value)->Result<Vec<usize>>{v["shape"].as_array().ok_or("E_TYPE: tensor shape")?.iter().map(|n|Ok(usize::try_from(n.as_u64().ok_or("E_TYPE: tensor axis")?)?)).collect()}
fn crc32(bytes:&[u8])->u32{let mut crc=!0u32;for &byte in bytes{crc^=u32::from(byte);for _ in 0..8{crc=(crc>>1)^(0xedb8_8320u32.wrapping_mul(crc&1));}}!crc}
fn png_chunk(out:&mut Vec<u8>,name:&[u8;4],body:&[u8])->Result<()>{out.extend_from_slice(&u32::try_from(body.len())?.to_be_bytes());out.extend_from_slice(name);out.extend_from_slice(body);let start=out.len()-body.len()-4;let checksum=crc32(&out[start..]);out.extend_from_slice(&checksum.to_be_bytes());Ok(())}
fn compressed_rows(rgba:&[u8],width:usize,height:usize)->Result<Vec<u8>>{
    let mut z=flate2::write::ZlibEncoder::new(Vec::new(),flate2::Compression::new(6));
    let row=width.checked_mul(4).ok_or("E_LIMIT: PNG row")?;
    if rgba.len()!=byte_extent(&[row,height])?{return Err("E_TYPE: RGBA extent".into());}
    for pixels in rgba.chunks_exact(row){z.write_all(&[0])?;z.write_all(pixels)?;}Ok(z.finish()?)
}
fn png_header(width:usize,height:usize)->Result<Vec<u8>>{if width==0||height==0{return Err("E_TYPE: positive image extent".into());}let mut h=Vec::new();h.extend_from_slice(&u32::try_from(width)?.to_be_bytes());h.extend_from_slice(&u32::try_from(height)?.to_be_bytes());h.extend_from_slice(&[8,6,0,0,0]);Ok(h)}
pub(crate) fn png(rgba:&[u8],width:usize,height:usize)->Result<Vec<u8>>{let mut out=b"\x89PNG\r\n\x1a\n".to_vec();png_chunk(&mut out,b"IHDR",&png_header(width,height)?)?;png_chunk(&mut out,b"sRGB",&[0])?;png_chunk(&mut out,b"IDAT",&compressed_rows(rgba,width,height)?)?;png_chunk(&mut out,b"IEND",&[])?;Ok(out)}

#[path="owned_motion_study.rs"]mod motion_study;
pub(crate) fn pixels(program:&Value,value:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Vec<Vec<u8>>,usize,usize)>{
    if program["layout"]=="independently-registered-planar-rotation-study"{
        return motion_study::raster(program,value,b,c);
    }
    if program["layout"]=="RGBA8"{
        let(width,height)=(integer(value,"width")?,integer(value,"height")?);
        let frames=value["frames"].as_array().filter(|rows|!rows.is_empty()).ok_or("E_TYPE: actual RGBA byte frames")?;
        let count=byte_extent(&[width,height,4])?;
        if width==0||height==0{return Err("E_TYPE: positive RGBA frame extent".into());}
        b.reserve(u64::try_from(byte_extent(&[frames.len(),count])?)?)?;
        let mut output=Vec::with_capacity(frames.len());
        for frame in frames{let bytes=frame.get("nativeBytes").unwrap_or(frame).as_array().filter(|row|row.len()==count).ok_or("E_TYPE: actual RGBA frame byte extent")?;
            let mut raw=Vec::with_capacity(count);for chunk in bytes.chunks(65536){b.charge(chunk.len()as u64,c)?;
                for value in chunk{raw.push(u8::try_from(value.as_u64().ok_or("E_TYPE: actual RGBA octet")?)?);}}
            output.push(raw);
        }return Ok((output,width,height));
    }
    let dimensions=shape(value)?;let values=value["values"].as_array().ok_or("E_TYPE: actual pixel values")?;
    if byte_extent(&dimensions)?!=values.len(){return Err("E_TYPE: pixel tensor extent".into());}
    let(layout,domain)=(program["layout"].as_str().ok_or("E_TYPE: image layout")?,program["sampleDomain"].as_str().ok_or("E_TYPE: sample domain")?);
    let(frames,channels,height,width)=match(layout,dimensions.as_slice()){
        ("NCHW",[n,ch,h,w])=>(*n,*ch,*h,*w),("NCTHW",[1,ch,t,h,w])=>(*t,*ch,*h,*w),
        ("NHWC",[n,h,w,ch])=>(*n,*ch,*h,*w),("HWC",[h,w,ch])=>(1,*ch,*h,*w),
        _=>return Err("E_TYPE: native image tensor layout".into()),
    };
    if !matches!(channels,1|3|4)||frames==0||width==0||height==0{return Err("E_TYPE: native pixel channels/extent".into());}
    let bytes=byte_extent(&[frames,width,height,4])?;b.reserve(u64::try_from(bytes)?)?;b.charge(u64::try_from(bytes)?,c)?;
    let mut result=Vec::with_capacity(frames);
    for frame in 0..frames{let mut rgba=vec![0u8;width*height*4];for y in 0..height{if y%64==0{b.charge(0,c)?;}for x in 0..width{for channel in 0..4{
        let output=(y*width+x)*4+channel;
        if channel==3&&channels<4{rgba[output]=255;continue;}
        let selected=if channels==1{0}else{channel};
        let index=match layout{"NCHW"=>((frame*channels+selected)*height+y)*width+x,
            "NCTHW"=>((selected*frames+frame)*height+y)*width+x,"NHWC"=>((frame*height+y)*width+x)*channels+selected,
            "HWC"=>(y*width+x)*channels+selected,_=>unreachable!()};
        let value=number(&values[index])?;let scaled=match domain{"signed-unit"=>(value.clamp(-1.0,1.0)+1.0)*127.5,"unit"=>value.clamp(0.0,1.0)*255.0,
            "byte"=>{if value<0.0||value>255.0||value.fract()!=0.0{return Err("E_TYPE: exact byte pixel".into());}value},_=>return Err("E_TYPE: declared pixel domain".into())};
        // Ties-to-even is shared with the acquired torch reference quantizer.
        let floor=libm::floor(scaled);let fraction=scaled-floor;let rounded=if fraction>0.5||(fraction==0.5&&(floor as u64)&1==1){floor+1.0}else{floor};rgba[output]=rounded as u8;
    }}}result.push(rgba);}Ok((result,width,height))
}
pub(crate) fn rational(value:&Value)->Result<(u64,u64)>{
    let numerator=value["numerator"].as_u64().ok_or("E_TYPE: positive frame duration numerator")?;
    let denominator=value["denominator"].as_u64().filter(|n|*n>0).ok_or("E_TYPE: positive frame duration denominator")?;
    if numerator==0{return Err("E_TYPE: positive frame duration".into());}let(mut a,mut d)=(numerator,denominator);while d!=0{let r=a%d;a=d;d=r;}Ok((numerator/a,denominator/a))
}
#[path="owned_codec_apng.rs"]pub(crate) mod apng;
pub(crate) fn animation(frames:&[Vec<u8>],width:usize,height:usize,durations:&Value,plays:u32)->Result<Vec<u8>>{
    animation_borrowed(frames.iter().map(Vec::as_slice),width,height,durations,plays,||Ok(()))
}
pub(crate) fn animation_borrowed<'a>(frames:impl ExactSizeIterator<Item=&'a[u8]>,width:usize,height:usize,
    durations:&Value,plays:u32,mut check:impl FnMut()->Result<()>)->Result<Vec<u8>>{
    let count=frames.len();
    let durations=durations.as_array().filter(|d|d.len()==count).ok_or("E_TYPE: exact frame schedule")?;
    check()?;
    let mut out=apng::begin(width,height,count,plays,true)?;
    for (index,frame) in frames.enumerate(){
        check()?;
        let(n,d)=rational(&durations[index])?;
        let n=u16::try_from(n).map_err(|_|"E_RANGE: exact APNG numerator")?;
        let d=u16::try_from(d).map_err(|_|"E_RANGE: exact APNG denominator")?;
        apng::frame(&mut out,index,frame,width,height,[n,d])?;
    }
    check()?;
    apng::end(&mut out)?;
    check()?;
    Ok(out)
}

fn ugoira(frames:&[Vec<u8>],width:usize,height:usize,delays:&[u64])->Result<Vec<u8>>{
    if delays.len()!=frames.len(){return Err("E_TYPE: exact conventional Ugoira schedule".into());}
    let mut archive=zip::ZipWriter::new(Cursor::new(Vec::new()));let options=zip::write::SimpleFileOptions::default().compression_method(zip::CompressionMethod::Stored);
    let mut schedule=Vec::new();
    for(index,(frame,delay))in frames.iter().zip(delays).enumerate(){let filename=format!("{index:08}.png");
        archive.start_file(&filename,options)?;archive.write_all(&png(frame,width,height)?)?;schedule.push(json!({"file":filename,"delay":delay}));
    }archive.start_file("animation.json",options)?;archive.write_all(&serde_json::to_vec(&json!({"frames":schedule}))?)?;Ok(archive.finish()?.into_inner())
}

fn atom(kind:&[u8;4],body:&[u8])->Result<Vec<u8>>{
    let length=body.len().checked_add(8).ok_or("E_LIMIT: movie atom extent")?;
    let mut output=Vec::new();
    if let Ok(length)=u32::try_from(length){output.extend_from_slice(&length.to_be_bytes());output.extend_from_slice(kind);}
    else{output.extend_from_slice(&1u32.to_be_bytes());output.extend_from_slice(kind);output.extend_from_slice(&u64::try_from(body.len().checked_add(16).ok_or("E_LIMIT: large movie atom")?)?.to_be_bytes());}
    output.extend_from_slice(body);Ok(output)
}
fn full_atom(kind:&[u8;4],version:u8,flags:u32,body:&[u8])->Result<Vec<u8>>{
    if flags>0x00ff_ffff{return Err("E_TYPE: movie atom flags".into());}
    let mut value=vec![version];value.extend_from_slice(&flags.to_be_bytes()[1..]);value.extend_from_slice(body);atom(kind,&value)
}
fn movie_matrix()->Vec<u8>{[0x0001_0000u32,0,0,0,0x0001_0000,0,0,0,0x4000_0000].iter().flat_map(|x|x.to_be_bytes()).collect()}
fn gcd(mut a:u64,mut b:u64)->u64{while b!=0{let r=a%b;a=b;b=r;}a}

pub(crate) fn movie_clock(count:usize,durations:&Value)->Result<(u64,Vec<u32>,u64)>{
    let schedule=durations.as_array().filter(|v|!v.is_empty()&&v.len()==count).ok_or("E_TYPE: exact video frame schedule")?;
    let times=schedule.iter().map(rational).collect::<Result<Vec<_>>>()?;
    let scale=times.iter().try_fold(1u64,|scale,(_,den)|scale.checked_div(gcd(scale,*den)).and_then(|n|n.checked_mul(*den)).filter(|n|*n<=u64::from(u32::MAX)).ok_or("E_RANGE: exact video time scale"))?;
    let ticks=times.iter().map(|(n,d)|n.checked_mul(scale/d).and_then(|n|u32::try_from(n).ok()).ok_or_else(||"E_RANGE: exact video sample duration".into())).collect::<Result<Vec<_>>>()?;
    let duration=ticks.iter().try_fold(0u64,|a,n|a.checked_add(u64::from(*n)).ok_or("E_LIMIT: movie duration"))?;
    Ok((scale,ticks,duration))
}
pub(crate) fn movie_header()->Result<Vec<u8>>{
    let mut ftyp=b"qt  ".to_vec();ftyp.extend_from_slice(&0u32.to_be_bytes());ftyp.extend_from_slice(b"qt  ");
    atom(b"ftyp",&ftyp)
}
pub(crate) fn movie_table(width:usize,height:usize,scale:u64,ticks:&[u32],duration:u64,offsets:&[u64],sizes:&[u32])->Result<Vec<u8>>{
    movie_table_with_mix(width,height,scale,ticks,duration,offsets,sizes,None)
}

// One already mixed stereo S16LE sample stream, not a second timing
// authority. Keep the original video-only table byte-identical.
pub(crate) struct MovieMix{pub offset:u64,pub frames:u32,pub rate:u32}
fn sound_track(audio:&MovieMix,duration:u64,scale:u64)->Result<Vec<u8>>{
    if audio.rate==0||audio.rate>65535||audio.frames==0||scale==0||
        (u128::from(duration)*u128::from(audio.rate)).div_ceil(u128::from(scale))!=u128::from(audio.frames){
        return Err("E_CLOCK: PCM must cover the exact movie interval rounded up by less than one sample".into())
    }
    let word=|values:&[u32]|values.iter().flat_map(|x|x.to_be_bytes()).collect::<Vec<_>>();
    let mut tkhd=word(&[0,0,0,0,2,0]);
    tkhd.extend_from_slice(&duration.to_be_bytes());
    tkhd.extend(word(&[0,0,0,0x01000000])); // 8.8 volume = one
    tkhd.extend(movie_matrix());tkhd.extend(word(&[0,0]));
    let mut mdhd=word(&[0,0,0,0,audio.rate]);
    mdhd.extend_from_slice(&u64::from(audio.frames).to_be_bytes());mdhd.extend(word(&[0]));
    let mut handler=b"mhlrsoun".to_vec();handler.extend_from_slice(&[0;12]);
    let name=b"Asterion audio";handler.push(u8::try_from(name.len())?);handler.extend_from_slice(name);
    // Version-zero QuickTime signed 16-bit little-endian PCM. One chunk
    // contains N sample frames, each exactly two interleaved channel words.
    let sample=word(&[0,1,0,0,0x00020010,0,audio.rate<<16]);
    let mut description=word(&[1]);description.extend(atom(b"sowt",&sample)?);
    let mut offsets=word(&[1]);offsets.extend_from_slice(&audio.offset.to_be_bytes());
    let mut table=full_atom(b"stsd",0,0,&description)?;
    table.extend(full_atom(b"stts",0,0,&word(&[1,audio.frames,1]))?);
    table.extend(full_atom(b"stsc",0,0,&word(&[1,1,audio.frames,1]))?);
    table.extend(full_atom(b"stsz",0,0,&word(&[4,audio.frames]))?);
    table.extend(full_atom(b"co64",0,0,&offsets)?);
    let mut dref=word(&[1]);dref.extend(full_atom(b"url ",0,1,&[])?);
    let mut media=full_atom(b"smhd",0,0,&[0;4])?;
    media.extend(atom(b"dinf",&full_atom(b"dref",0,0,&dref)?)?);media.extend(atom(b"stbl",&table)?);
    let mut mdia=full_atom(b"mdhd",1,0,&mdhd)?;
    mdia.extend(full_atom(b"hdlr",0,0,&handler)?);mdia.extend(atom(b"minf",&media)?);
    let mut track=full_atom(b"tkhd",1,7,&tkhd)?;track.extend(atom(b"mdia",&mdia)?);
    atom(b"trak",&track)
}
pub(crate) fn movie_table_with_mix(width:usize,height:usize,scale:u64,ticks:&[u32],duration:u64,offsets:&[u64],sizes:&[u32],audio:Option<MovieMix>)->Result<Vec<u8>>{
    let sample_count=u32::try_from(ticks.len())?;
    if offsets.len()!=ticks.len()||sizes.len()!=ticks.len(){return Err("E_TYPE: complete movie tables".into());}
    let w=u16::try_from(width).map_err(|_|"E_RANGE: QuickTime video width")?;
    let h=u16::try_from(height).map_err(|_|"E_RANGE: QuickTime video height")?;
    let mut mvhd=Vec::new();mvhd.extend_from_slice(&[0;16]);mvhd.extend_from_slice(&(scale as u32).to_be_bytes());mvhd.extend_from_slice(&duration.to_be_bytes());
    mvhd.extend_from_slice(&0x0001_0000u32.to_be_bytes());mvhd.extend_from_slice(&0x0100u16.to_be_bytes());mvhd.extend_from_slice(&[0;10]);mvhd.extend(movie_matrix());mvhd.extend_from_slice(&[0;24]);mvhd.extend_from_slice(&(if audio.is_some(){3u32}else{2u32}).to_be_bytes());
    let mut tkhd=Vec::new();tkhd.extend_from_slice(&[0;16]);tkhd.extend_from_slice(&1u32.to_be_bytes());tkhd.extend_from_slice(&[0;4]);tkhd.extend_from_slice(&duration.to_be_bytes());tkhd.extend_from_slice(&[0;16]);tkhd.extend(movie_matrix());tkhd.extend_from_slice(&(u32::from(w)<<16).to_be_bytes());tkhd.extend_from_slice(&(u32::from(h)<<16).to_be_bytes());
    let mut mdhd=Vec::new();mdhd.extend_from_slice(&[0;16]);mdhd.extend_from_slice(&(scale as u32).to_be_bytes());mdhd.extend_from_slice(&duration.to_be_bytes());mdhd.extend_from_slice(&[0;4]);
    let mut handler=b"mhlrvide".to_vec();handler.extend_from_slice(&[0;12]);let name=b"Asterion video";handler.push(u8::try_from(name.len())?);handler.extend_from_slice(name);
    let mut sample=vec![0;6];sample.extend_from_slice(&1u16.to_be_bytes());sample.extend_from_slice(&[0;16]);sample.extend_from_slice(&w.to_be_bytes());sample.extend_from_slice(&h.to_be_bytes());
    sample.extend_from_slice(&0x0048_0000u32.to_be_bytes());sample.extend_from_slice(&0x0048_0000u32.to_be_bytes());sample.extend_from_slice(&[0;4]);sample.extend_from_slice(&1u16.to_be_bytes());
    let mut compressor=[0u8;32];compressor[0]=3;compressor[1..4].copy_from_slice(b"PNG");sample.extend_from_slice(&compressor);sample.extend_from_slice(&32u16.to_be_bytes());sample.extend_from_slice(&(-1i16).to_be_bytes());
    let mut stsd=1u32.to_be_bytes().to_vec();stsd.extend(atom(b"png ",&sample)?);
    let mut runs=Vec::<(u32,u32)>::new();for &delta in ticks{if let Some((count,last))=runs.last_mut(){if *last==delta&&*count<u32::MAX{*count+=1;continue;}}runs.push((1,delta));}
    let mut stts=u32::try_from(runs.len())?.to_be_bytes().to_vec();for(count,delta)in runs{stts.extend_from_slice(&count.to_be_bytes());stts.extend_from_slice(&delta.to_be_bytes());}
    let stsc=[1u32,1,1,1].iter().flat_map(|v|v.to_be_bytes()).collect::<Vec<_>>();
    let mut stsz=0u32.to_be_bytes().to_vec();stsz.extend_from_slice(&sample_count.to_be_bytes());for size in sizes{stsz.extend_from_slice(&size.to_be_bytes());}
    let mut co64=sample_count.to_be_bytes().to_vec();for offset in offsets{co64.extend_from_slice(&offset.to_be_bytes());}
    let mut table=full_atom(b"stsd",0,0,&stsd)?;table.extend(full_atom(b"stts",0,0,&stts)?);table.extend(full_atom(b"stsc",0,0,&stsc)?);table.extend(full_atom(b"stsz",0,0,&stsz)?);table.extend(full_atom(b"co64",0,0,&co64)?);
    let mut dref=1u32.to_be_bytes().to_vec();dref.extend(full_atom(b"url ",0,1,&[])?);
    let mut minf=full_atom(b"vmhd",0,1,&[0;8])?;minf.extend(atom(b"dinf",&full_atom(b"dref",0,0,&dref)?)?);minf.extend(atom(b"stbl",&table)?);
    let mut mdia=full_atom(b"mdhd",1,0,&mdhd)?;mdia.extend(full_atom(b"hdlr",0,0,&handler)?);mdia.extend(atom(b"minf",&minf)?);
    let mut track=full_atom(b"tkhd",1,7,&tkhd)?;track.extend(atom(b"mdia",&mdia)?);let mut moov=full_atom(b"mvhd",1,0,&mvhd)?;moov.extend(atom(b"trak",&track)?);
    if let Some(mix)=audio{moov.extend(sound_track(&mix,duration,scale)?);}
    atom(b"moov",&moov)
}
/// Conventional PNG-in-MOV with exact native sample timing.
fn movie(frames:&[Vec<u8>],width:usize,height:usize,durations:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<u8>>{
    let (scale,ticks,duration)=movie_clock(frames.len(),durations)?;
    let ftyp=movie_header()?;
    // The media data atom uses its 64-bit size form, so large outputs retain
    // their correct offsets without a second encoding or a 4-GiB wraparound.
    let mut mdat=Vec::new();let mut offsets=Vec::new();let mut sizes=Vec::new();
    for frame in frames{b.charge(u64::try_from(frame.len())?,c)?;let sample=png(frame,width,height)?;b.reserve(u64::try_from(sample.len())?)?;
        offsets.push(u64::try_from(ftyp.len())?.checked_add(16).and_then(|n|n.checked_add(mdat.len()as u64)).ok_or("E_LIMIT: movie sample offset")?);
        sizes.push(u32::try_from(sample.len()).map_err(|_|"E_RANGE: video sample byte count")?);mdat.extend_from_slice(&sample);
    }
    let table=movie_table(width,height,scale,&ticks,duration,&offsets,&sizes)?;
    let mut output=ftyp;output.extend_from_slice(&1u32.to_be_bytes());output.extend_from_slice(b"mdat");
    output.extend_from_slice(&u64::try_from(mdat.len().checked_add(16).ok_or("E_LIMIT: video data extent")?)?.to_be_bytes());
    output.extend_from_slice(&mdat);output.extend(table);
    b.release(u64::try_from(mdat.len())?);Ok(output)
}
/// Standard FLAC/WAVE speaker ordering for file-owned conventional profiles.
pub(crate) fn conventional_wave_mask(channels:usize)->Result<u32>{
    const MASKS:[u32;8]=[0x4,0x3,0x7,0x33,0x37,0x3f,0x70f,0x63f];
    channels.checked_sub(1).and_then(|i|MASKS.get(i)).copied().ok_or_else(||"E_CAPABILITY: conventional audio channel layout".into())
}
fn wav(program:&Value,value:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<u8>>{
    if program["sampleFormat"]=="float64"{return crate::owned_signal::blocks::float_wav(program,value,b,c);}
    let dimensions=shape(value)?;let values=value["values"].as_array().ok_or("E_TYPE: waveform samples")?;
    if byte_extent(&dimensions)?!=values.len(){return Err("E_TYPE: waveform extent".into());}
    let(channels,frames,planar)=match(program["layout"].as_str(),dimensions.as_slice()){
        (Some("NCT"),[1,ch,n])=>(*ch,*n,true),(Some("TC"),[n,ch])=>(*ch,*n,false),_=>return Err("E_TYPE: waveform layout".into()),
    };
    let rate=u32::try_from(integer(program,"sampleRate")?)?;let depth=u16::try_from(integer(program,"bitDepth")?)?;
    if rate==0||!(1..=8).contains(&channels)||!matches!(depth,16|24|32){return Err("E_TYPE: PCM sample profile".into());}
    b.charge(u64::try_from(values.len())?,c)?;let mut output=Cursor::new(Vec::new());
    let spec=hound::WavSpec{channels:u16::try_from(channels)?,sample_rate:rate,bits_per_sample:depth,sample_format:hound::SampleFormat::Int};
    {let mut writer=hound::WavWriter::new(&mut output,spec)?;let scale=(1u64<<(depth-1))as f64;
        for frame in 0..frames{for channel in 0..channels{let index=if planar{channel*frames+frame}else{frame*channels+channel};let value=number(&values[index])?;
            if !(-1.0..=1.0).contains(&value){return Err("E_PREDICATE: waveform sample ceiling".into());}
            let scaled=value*scale;let lower=libm::floor(scaled);let delta=scaled-lower;
            let rounded=if delta>0.5||(delta==0.5&&(lower as i64)&1!=0){lower+1.0}else{lower};
            writer.write_sample(rounded.clamp(-scale,scale-1.0)as i32)?;
        }}writer.finalize()?;}
    let mut bytes=output.into_inner();
    if channels>2{
        // Set the actual conventional speaker mask before hashing/publication.
        if bytes.len()<60||&bytes[..4]!=b"RIFF"||&bytes[8..16]!=b"WAVEfmt "||
            u32::from_le_bytes(bytes[16..20].try_into()?)<40||u16::from_le_bytes(bytes[20..22].try_into()?)!=0xfffe{
            return Err("E_INTEGRITY: multichannel WAV must retain an extensible format header".into());
        }
        bytes[40..44].copy_from_slice(&conventional_wave_mask(channels)?.to_le_bytes());
    }
    Ok(bytes)
}

/// Quantization is explicit in the owned export profile. The PCM values fed
/// to the FLAC encoder, its STREAMINFO MD5 and a subsequent decoder are the
/// same values; floating input is never mislabeled as losslessly preserved.
fn flac(program:&Value,value:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<u8>>{
    use flacenc::{component::BitRepr,error::Verify,source::Fill};
    let dimensions=shape(value)?;
    let samples=value["values"].as_array().ok_or("E_TYPE: actual FLAC waveform")?;
    let(channels,frames,planar)=match(program["layout"].as_str(),dimensions.as_slice()){
        (Some("NCT"),[1,ch,n])=>(*ch,*n,true),
        (Some("TC"),[n,ch])=>(*ch,*n,false),
        _=>return Err("E_TYPE: FLAC waveform layout".into()),
    };
    let rate=integer(program,"sampleRate")?;
    let depth=integer(program,"bitDepth")?;
    let block=integer(program,"blockSize")?;
    if frames==0||channels==0||channels>8||!matches!(depth,16|24)||
        !(16..=65535).contains(&block)||samples.len()!=byte_extent(&[channels,frames])?{
        return Err("E_TYPE: FLAC owned PCM profile or sample extent".into());
    }
    let mut config=flacenc::config::Encoder::default();
    // The encoder allocates a minimum 32-sample working frame, while
    // FLAC's valid fixed block size starts at 16. Fill only the requested
    // actual samples; the frame clock and STREAMINFO continue to use block.
    let workspace_block=block.max(32);
    config.block_size=workspace_block;config.multithread=false;
    // The acquired export profile fixes the estimator order. It is not a
    // learned checkpoint, and does not change the decoded PCM information.
    let order=integer(program,"predictorOrder")?;
    if !(1..=32).contains(&order){return Err("E_TYPE: FLAC predictor order".into());}
    config.subframe_coding.qlpc.lpc_order=order;
    let config=config.into_verified().map_err(|error|format!("E_TYPE: FLAC encoder profile {error:?}"))?;
    let scratch=byte_extent(&[channels,workspace_block,128])?;
    b.reserve(u64::try_from(scratch)?)?;
    let mut framebuf=flacenc::source::FrameBuf::with_size(channels,workspace_block)?;
    let mut context=flacenc::source::Context::new(depth,channels);
    let mut stream=flacenc::component::Stream::new(rate,channels,depth)?;
    stream.stream_info_mut().set_block_sizes(block,block)?;
    let mut frame_memory=0u64;
    let scale=(1u64<<(depth-1))as f64;
    for(frame_number,start)in(0..frames).step_by(block).enumerate(){
        let count=(frames-start).min(block);
        let work=byte_extent(&[channels,count,order.checked_mul(order).and_then(|n|n.checked_add(128)).ok_or("E_LIMIT: FLAC coding work")?])?;
        b.charge(u64::try_from(work)?,c)?;
        let mut interleaved=Vec::with_capacity(channels*count);
        for sample in start..start+count{for channel in 0..channels{
            let index=if planar{channel*frames+sample}else{sample*channels+channel};
            let amplitude=number(&samples[index])?;
            if !(-1.0..=1.0).contains(&amplitude){return Err("E_PREDICATE: FLAC sample ceiling".into());}
            let scaled=amplitude*scale;let lower=libm::floor(scaled);let delta=scaled-lower;
            let rounded=if delta>0.5||(delta==0.5&&(lower as i64)&1!=0){lower+1.0}else{lower};
            interleaved.push(rounded.clamp(-scale,scale-1.0)as i32);
        }}
        framebuf.fill_interleaved(&interleaved)?;
        context.fill_interleaved(&interleaved)?;
        // Keep the frame's predictor/residual storage admitted before the
        // generic encoder allocates it; cancellation is checked per frame.
        let retained=u64::try_from(byte_extent(&[channels,count,32])?.checked_add(channels*1024).ok_or("E_LIMIT: FLAC retained frame")?)?;
        b.reserve(retained)?;frame_memory=frame_memory.checked_add(retained).ok_or("E_LIMIT: FLAC frame admission")?;
        let frame=flacenc::encode_fixed_size_frame(&config,&framebuf,frame_number,stream.stream_info())?;
        stream.add_frame(frame);
    }
    if context.total_samples()!=frames{return Err("E_INVARIANT: encoded PCM clock changed".into());}
    stream.stream_info_mut().set_total_samples(frames);
    stream.stream_info_mut().set_md5_digest(&context.md5_digest());
    let bits=stream.count_bits();
    let size=bits.checked_add(7).ok_or("E_LIMIT: FLAC output size")?/8;
    b.reserve(u64::try_from(size)?)?;b.charge(u64::try_from(bits)?,c)?;
    let mut sink=flacenc::bitsink::ByteSink::with_capacity(bits);
    stream.write(&mut sink)?;
    let output=sink.into_inner();
    drop(stream);drop(framebuf);b.release(frame_memory);b.release(u64::try_from(scratch)?);
    Ok(output)
}

/// Actual local compressed-audio decoding. A file-owned resource profile
/// admits the number of decoded samples and packet scratch before decoding;
/// selecting one track is an explicit input when the container has several.
fn audio_decode(program:&Value,inputs:&Value,bytes:Vec<u8>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let original_extent=u64::try_from(bytes.len())?;
    let result=b.with_live_scope(move |b|audio_decode_scoped(program,inputs,bytes,b,c));
    // The demuxer's owning stream is gone on either success or failure.
    b.release(original_extent);
    let (output,retained)=result?;
    b.reserve(retained)?;
    Ok(output)
}

fn audio_decode_scoped(program:&Value,inputs:&Value,bytes:Vec<u8>,b:&mut Budget,c:&AtomicBool)->Result<(Value,u64)>{
    use symphonia::core::{audio::SampleBuffer,codecs::{DecoderOptions,CODEC_TYPE_NULL},
        errors::Error,formats::FormatOptions,io::{MediaSourceStream,MediaSourceStreamOptions},meta::MetadataOptions,probe::Hint};
    let maximum=integer(program,"maximumFrames")?;
    let maximum_channels=integer(program,"maximumChannels")?;
    let maximum_packet=integer(program,"maximumPacketFrames")?;
    if maximum==0||maximum_channels==0||maximum_packet==0{
        return Err("E_TYPE: explicit decoded audio resource profile".into());
    }
    let mut source_digest=Sha256::new();
    for block in bytes.chunks(64*1024){b.charge(u64::try_from(block.len())?,c)?;source_digest.update(block);}
    let source_hash=format!("{:x}",source_digest.finalize());
    let stream_options=MediaSourceStreamOptions::default();
    let scratch=byte_extent(&[maximum_packet,maximum_channels,32])?
        .checked_add(stream_options.buffer_len).ok_or("E_LIMIT: decoded audio scratch")?;
    b.reserve(u64::try_from(scratch)?)?;
    let stream=MediaSourceStream::new(Box::new(Cursor::new(bytes)),stream_options);
    let options=FormatOptions{enable_gapless:true,..Default::default()};
    let mut format=symphonia::default::get_probe().format(&Hint::new(),stream,&options,&MetadataOptions::default())?.format;
    b.charge(u64::try_from(format.tracks().len())?,c)?;
    let mut audio_tracks=format.tracks().iter().filter(|track|track.codec_params.codec!=CODEC_TYPE_NULL);
    let selected=if let Some(id)=inputs.get("track").filter(|value|!value.is_null()){
        let id=u32::try_from(id.as_u64().ok_or("E_TYPE: explicit audio track")?)?;
        audio_tracks.find(|track|track.id==id).ok_or("E_NOT_FOUND: selected audio track")?
    }else{
        let first=audio_tracks.next().ok_or("E_AMBIGUOUS: select the actual source audio track")?;
        if audio_tracks.next().is_some(){return Err("E_AMBIGUOUS: select the actual source audio track".into());}
        first
    };
    let track_id=selected.id;
    if selected.codec_params.channels.is_some_and(|channels|channels.count()>maximum_channels){
        return Err("E_BUDGET: declared audio channel layout exceeds admitted profile".into());
    }
    let params=&selected.codec_params;
    if params.max_frames_per_packet.is_some_and(|count|count>maximum_packet as u64){return Err("E_BUDGET: source audio packet exceeds admitted profile".into());}
    let declared_frames=params.n_frames;
    let time_base=params.time_base;
    let start_timestamp=params.start_ts;
    let channel_mask=params.channels.map(|channels|channels.bits());
    let encoder_delay=params.delay;
    let encoder_padding=params.padding;
    let mut decoder_options=DecoderOptions::default();decoder_options.verify=true;
    let mut decoder=symphonia::default::get_codecs().make(params,&decoder_options)?;
    let mut channels=0usize;let mut rate=0u32;let mut frame_count=0usize;
    let mut samples_by_packet:Vec<Vec<f32>>=Vec::new();
    let mut packet_clock=Vec::new();
    // Two roster slots (including amortized spare capacity) and a six-field
    // JSON object. Packets may decode no samples but still consume clock bytes.
    const PACKET_RECORD_BYTES:u64=4096;
    const ENVELOPE_BYTES:u64=8192;
    loop{
        b.charge(1,c)?;
        let packet=match format.next_packet(){
            Ok(packet)=>packet,
            Err(Error::IoError(error))if error.kind()==std::io::ErrorKind::UnexpectedEof=>break,
            Err(error)=>return Err(format!("E_MEDIA: source audio packet {error}").into()),
        };
        if packet.track_id()!=track_id{continue;}
        b.charge(u64::try_from(packet.buf().len())?,c)?;
        // Packet duration is in its declared time base, not unconditionally
        // PCM samples. The decoder's actual sample capacity is checked too.
        let decoded=decoder.decode(&packet)?;let spec=*decoded.spec();
        let count=decoded.frames();let capacity=decoded.capacity();let channel_count=spec.channels.count();
        if capacity>maximum_packet||channel_count==0||channel_count>maximum_channels||spec.rate==0{
            return Err("E_BUDGET: actual source audio packet resource extent".into());
        }
        if channels==0{channels=channel_count;rate=spec.rate;}
        if channels!=channel_count||rate!=spec.rate{return Err("E_TYPE: changing audio clock/channels require distinct native segments".into());}
        let total=frame_count.checked_add(count).filter(|n|*n<=maximum).ok_or("E_BUDGET: decoded audio exceeds admitted sample clock")?;
        let sample_count=byte_extent(&[count,channels])?;
        let sample_bytes=u64::try_from(byte_extent(&[sample_count,std::mem::size_of::<f32>()])?)?;
        b.reserve(sample_bytes.checked_add(PACKET_RECORD_BYTES).ok_or("E_LIMIT: decoded audio packet storage")?)?;
        b.charge(u64::try_from(sample_count)?.checked_add(64).ok_or("E_LIMIT: decoded audio packet copy")?,c)?;
        let mut interleaved=SampleBuffer::<f32>::new(capacity as u64,spec);
        interleaved.copy_interleaved_ref(decoded);
        if interleaved.samples().len()!=sample_count{return Err("E_INVARIANT: decoded audio channel extent".into());}
        let mut retained=Vec::new();
        retained.try_reserve_exact(sample_count)?;
        for block in interleaved.samples().chunks(4096){
            b.charge(u64::try_from(block.len())?,c)?;
            if block.iter().any(|sample|!sample.is_finite()){return Err("E_TYPE: nonfinite decoded audio sample".into());}
            retained.extend_from_slice(block);
        }
        samples_by_packet.try_reserve(1)?;
        samples_by_packet.push(retained);
        packet_clock.try_reserve(1)?;
        packet_clock.push(json!({"timestamp":packet.ts(),"duration":packet.dur(),"trimStart":packet.trim_start(),
            "trimEnd":packet.trim_end(),"firstSample":frame_count,"decodedSamples":count}));
        frame_count=total;
    }
    let verified=decoder.finalize().verify_ok;
    if verified==Some(false){return Err("E_HASH: decoded audio checksum mismatch".into());}
    if frame_count==0{return Err("E_TYPE: source has no actual audio samples".into());}
    if let(Some(expected),Some(clock))=(declared_frames,time_base){
        // Compare only a genuinely sample-valued declared clock. Other
        // container clocks remain explicit in the returned native metadata.
        if u64::from(clock.numer)*u64::from(rate)==u64::from(clock.denom)&&expected!=frame_count as u64{
            return Err("E_TRUNCATED: source audio does not cover its declared clock".into());
        }
    }
    drop(decoder);drop(format);
    b.release(u64::try_from(scratch)?);
    let value_count=byte_extent(&[frame_count,channels])?;
    let output_bytes=u64::try_from(byte_extent(&[value_count,std::mem::size_of::<Value>()])?)?
        .checked_add(ENVELOPE_BYTES).ok_or("E_LIMIT: decoded audio value tree")?;
    b.reserve(output_bytes)?;
    b.charge(u64::try_from(value_count)?,c)?;
    let mut values=Vec::new();
    values.try_reserve_exact(value_count)?;
    values.resize(value_count,Value::Null);
    let mut first=0usize;
    for packet in samples_by_packet{
        for block in packet.chunks(4096){
            b.charge(u64::try_from(block.len())?,c)?;
            for sample in block{
                values[(first%channels)*frame_count+first/channels]=Value::from(*sample);
                first+=1;
            }
        }
        let bytes=u64::try_from(byte_extent(&[packet.len(),std::mem::size_of::<f32>()])?)?;
        drop(packet);b.release(bytes);
    }
    if first!=value_count{return Err("E_INVARIANT: decoded audio value extent".into());}
    let mut output=json!({"audio":{"shape":[1,channels,frame_count]},"sampleRate":rate,"sourceSha256":source_hash,
        "native":{"track":track_id,"channelMask":channel_mask,
            "timeBase":time_base.map(|clock|json!({"numerator":clock.numer,"denominator":clock.denom})),
            "startTimestamp":start_timestamp,"checksumVerified":verified,
            "declaredFrames":declared_frames,"encoderDelay":encoder_delay,"encoderPadding":encoder_padding}});
    output["audio"]["values"]=Value::Array(values);
    let retained=u64::try_from(packet_clock.len())?.checked_mul(PACKET_RECORD_BYTES)
        .and_then(|n|n.checked_add(output_bytes)).ok_or("E_LIMIT: retained decoded audio output")?;
    output["native"]["packets"]=Value::Array(packet_clock);
    Ok((output,retained))
}
fn padded(value:&mut Vec<u8>,byte:u8){while value.len()%4!=0{value.push(byte);}}
fn native_array(v:&Value,columns:usize)->Result<Vec<f32>>{
    let rows=v.as_array().ok_or("E_TYPE: native mesh field")?;let mut result=Vec::new();
    for row in rows{let row=row.as_array().filter(|r|r.len()==columns).ok_or("E_TYPE: native mesh row")?;for value in row{let value=number(value)?;if value.abs()>f32::MAX as f64{return Err("E_RANGE: native mesh f32".into());}result.push(value as f32);}}Ok(result)
}
fn glb_times(value:&Value)->Result<Vec<f32>>{
    let rows=value.as_array().filter(|rows|!rows.is_empty()).ok_or("E_TYPE: actual animation clock")?;
    let mut result=Vec::with_capacity(rows.len());
    for row in rows{
        let time=if row.is_object(){let numerator=row["numerator"].as_u64().ok_or("E_TYPE: nonnegative exact animation time")?;
            let denominator=row["denominator"].as_u64().filter(|n|*n>0).ok_or("E_TYPE: positive animation denominator")?;numerator as f64/denominator as f64}else{number(row)?};
        let sample=time as f32;
        if time<0.||!sample.is_finite()||result.last().is_some_and(|last|*last>=sample){
            return Err("E_RANGE: native clock loses ordering in the conventional GLB float clock".into());
        }result.push(sample);
    }Ok(result)
}
fn mesh_normals(vertices:&[f32],faces:&Value)->Result<Vec<f32>>{
    let mut normals=vec![0f64;vertices.len()];
    for face in faces.as_array().ok_or("E_TYPE: actual deformation triangles")?{
        let row=face.as_array().filter(|row|row.len()==3).ok_or("E_TYPE: actual deformation triangle")?;
        let ids=row.iter().map(|value|usize::try_from(value.as_u64().ok_or("E_TYPE: deformation index")?).map_err(Into::into)).collect::<Result<Vec<_>>>()?;
        if ids.iter().any(|id|*id>=vertices.len()/3){return Err("E_TYPE: deformation vertex index".into());}
        let point=|id:usize|[f64::from(vertices[id*3]),f64::from(vertices[id*3+1]),f64::from(vertices[id*3+2])];
        let(a,d,e)=(point(ids[0]),point(ids[1]),point(ids[2]));
        let u=[d[0]-a[0],d[1]-a[1],d[2]-a[2]];let v=[e[0]-a[0],e[1]-a[1],e[2]-a[2]];
        let normal=[u[1]*v[2]-u[2]*v[1],u[2]*v[0]-u[0]*v[2],u[0]*v[1]-u[1]*v[0]];
        if normal.iter().map(|x|x*x).sum::<f64>()<=f64::MIN_POSITIVE{return Err("E_TYPE: degenerate actual deformation triangle".into());}
        for id in ids{for axis in 0..3{normals[id*3+axis]+=normal[axis];}}
    }
    for normal in normals.chunks_exact_mut(3){let norm=libm::sqrt(normal.iter().map(|value|value*value).sum::<f64>());
        if norm<=f64::MIN_POSITIVE{return Err("E_TYPE: no defined geometric normal at actual vertex".into());}
        for value in normal{*value/=norm;}}
    Ok(normals.into_iter().map(|value|value as f32).collect())
}
fn world_outgoing_rates(part:&Value,frames:usize)->Result<Option<&[Value]>>{
    let Some(value)=part.pointer("/finalWorldDeformation/outgoingVelocities") else{return Ok(None)};
    let rates=value.as_array().filter(|v|v.len()==frames&&v.last().is_some_and(Value::is_null))
        .ok_or("E_SHAPE: sparse outgoing world rates on the exact frame clock")?;
    Ok(Some(rates))
}

fn mesh_normal_rates(positions:&[f32],velocities:&[f32],faces:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<f32>>{
    if positions.len()!=velocities.len()||positions.len()%3!=0{return Err("E_TYPE: exact world normal-rate vector domain".into());}
    let count=positions.len()/3;
    let scratch=u64::try_from(count)?.checked_mul(96).ok_or("E_LIMIT: actual world normal rates")?;
    b.reserve(scratch)?;
    let result=(||->Result<Vec<f32>>{
        let mut area=vec![[0.;3];count];let mut derivative=vec![[0.;3];count];
        let cross=|a:[f64;3],z:[f64;3]|std::array::from_fn::<_,3,_>(|k|a[(k+1)%3]*z[(k+2)%3]-a[(k+2)%3]*z[(k+1)%3]);
        let edge=|values:&[f32],a:usize,z:usize|std::array::from_fn::<_,3,_>(|k|f64::from(values[z*3+k])-f64::from(values[a*3+k]));
        for row in faces.as_array().ok_or("E_TYPE: actual world normal-rate triangle set")?{
            b.charge(96,c)?;
            let indices=row.as_array().filter(|v|v.len()==3).ok_or("E_TYPE: exact world normal-rate triangle")?;
            let at=|i:usize|->Result<usize>{Ok(usize::try_from(indices[i].as_u64().ok_or("E_TYPE: actual world rate face index")?)?)};
            let ids=[at(0)?,at(1)?,at(2)?];
            if ids.iter().any(|i|*i>=count){return Err("E_RANGE: world normal-rate position incidence".into());}
            let [a,z,q]=ids;let x=edge(positions,a,z);let y=edge(positions,a,q);
            let d0=cross(edge(velocities,a,z),y);let d1=cross(x,edge(velocities,a,q));
            let n=cross(x,y);
            for i in ids{for k in 0..3{area[i][k]+=n[k];derivative[i][k]+=d0[k]+d1[k];}}
        }
        let mut rates=Vec::with_capacity(positions.len());
        for (sum,d) in area.iter().zip(&derivative){
            b.charge(32,c)?;
            let norm=sum[0].hypot(sum[1]).hypot(sum[2]);
            if !norm.is_finite()||norm<=0.{return Err("E_NUMERIC: unresolved native world normal rate".into());}
            let unit=sum.map(|v|v/norm);let radial=(0..3).map(|k|unit[k]*d[k]).sum::<f64>();
            for k in 0..3{
                let rate=(d[k]-unit[k]*radial)/norm;
                if !rate.is_finite()||rate.abs()>f64::from(f32::MAX){return Err("E_NUMERIC: unrepresentable world normal rate".into());}
                rates.push(rate as f32);
            }
        }
        Ok(rates)
    })();
    b.release(scratch);result
}
// A Knowledge representation may be a single independently owned surface,
// not an E03 scene or a legacy array of GLB parts. Lower its modern schema
// without touching the retained object or transferring a source scene.
fn flat_matrix(value:&Value,convention:&Value)->Result<Vec<f32>>{
    let matrix=native_array(value,4)?;
    if matrix.len()!=16{return Err("E_SHAPE: actual flat native 4-by-4 matrix".into());}
    match convention.as_str(){
        Some("column-major")=>Ok(matrix),
        Some("row-major")|None=>{
            let mut column_major=Vec::with_capacity(16);
            for column in 0..4{for row in 0..4{column_major.push(matrix[row*4+column]);}}
            Ok(column_major)
        },
        _=>Err("E_TYPE: actual native matrix convention".into()),
    }
}
const INDEPENDENT_NATIVE_MAPS:[(&str,&str);4]=[
    ("normalTexture",""),("occlusionTexture",""),("emissiveTexture",""),("metallicRoughnessTexture","/pbrMetallicRoughness"),
];
pub(crate) fn require_independent_native_maps(value:&Value)->Result<()>{
    let imported=value.get("gltf").unwrap_or(value);
    let imported_material=value.get("gltf").is_some()||value.get("pbrMetallicRoughness").is_some();
    for (field,_) in INDEPENDENT_NATIVE_MAPS{
        if imported_material&&(value.get(field).is_some()||imported.get(field).is_some()||
            imported["pbrMetallicRoughness"].get(field).is_some()){
            return Err("E_DEPENDENCY: an original indexed map cannot enter a stand-alone material without its own native closure".into());
        }
        if let Some(map)=value.get(field){
            // Deliberately admit only the same owned inline HWC map that
            // the actual native renderer supports. A raw original texture
            // index or external resource cannot acquire the element's grant.
            if map.get("index").is_some()||map.get("resource").is_some()||
                map["shape"].as_array().is_none_or(|v|v.len()!=3)||!map["values"].is_array(){
                return Err("E_DEPENDENCY: independent material map needs its exact owned HWC pixels".into());
            }
        }
    }
    Ok(())
}
fn flat_material(value:&Value)->Result<Value>{
    let source=value.get("gltf").unwrap_or(value);
    if !source.is_object(){return Err("E_TYPE: actual independent material".into());}
    let mut result=if value.get("gltf").is_some()||source.get("pbrMetallicRoughness").is_some(){source.clone()}
        else{let mut result=json!({"pbrMetallicRoughness":{}});for key in ["name","alphaMode","alphaCutoff","doubleSided"]{
            if let Some(v)=source.get(key){result[key]=v.clone();}
        } result};
    if let Some(id)=value["id"].as_str(){result["name"]=json!(id);}
    let has_gltf_material=value.get("gltf").is_some()||value.get("pbrMetallicRoughness").is_some();
    for (field,key) in [("base_color","baseColorFactor"),("metallic","metallicFactor"),("roughness","roughnessFactor")]{
        if let Some(v)=value.get(field).or_else(|| if field=="base_color"{value.get("baseColor")}else{None}){
            result["pbrMetallicRoughness"][key]=v.clone();
        }
    }
    if !has_gltf_material&&result.pointer("/pbrMetallicRoughness/metallicFactor").is_none(){result["pbrMetallicRoughness"]["metallicFactor"]=json!(0.);}
    if let Some(emissive)=value.get("emissive"){result["emissiveFactor"]=emissive.clone();}
    if !has_gltf_material&&result.get("alphaMode").is_none()
        &&result.pointer("/pbrMetallicRoughness/baseColorFactor/3").and_then(Value::as_f64).is_some_and(|v|v<1.){
        result["alphaMode"]=json!("BLEND");
    }
    require_independent_native_maps(value)?;
    for (field,parent) in INDEPENDENT_NATIVE_MAPS{
        if let Some(texture)=value.get(field){
            let target=result.pointer_mut(parent).ok_or("E_INVARIANT: independent native material map destination")?;
            target[field]=texture.clone();
        }
    }
    if let Some(extensions)=source.get("extensions"){
        let extensions=extensions.as_object().ok_or("E_TYPE: actual independent material extension catalog")?;
        if extensions.iter().any(|(key,value)|!matches!(key.as_str(),"KHR_materials_unlit"|"KHR_materials_emissive_strength"|"KHR_materials_ior"|"KHR_materials_specular"|"KHR_materials_clearcoat")||!value.is_object()){
            return Err("E_CAPABILITY: independent material has an unsupported conventional extension".into());
        }
        if let Some(specular)=extensions.get("KHR_materials_specular"){
            for map in ["specularTexture","specularColorTexture"]{
                if specular[map]["index"].is_u64(){return Err("E_DEPENDENCY: independent specular map requires locally owned texture pixels".into());}
            }
        }
        if let Some(coat)=extensions.get("KHR_materials_clearcoat"){
            for map in ["clearcoatTexture","clearcoatRoughnessTexture","clearcoatNormalTexture"]{
                if coat[map]["index"].is_u64(){return Err("E_DEPENDENCY: independent clearcoat map requires locally owned texture pixels".into());}
            }
        }
        result["extensions"]=json!(extensions);
    }
    if value["unlit"]==true{result["extensions"]["KHR_materials_unlit"]=json!({});}
    if let Some(ior)=value.get("ior"){result["extensions"]["KHR_materials_ior"]=json!({"ior":crate::scene_asset::ordinary_ior(ior)?});}
    if let Some(texture)=value.get("texture_rgba").or_else(||value.get("baseTexture")).or_else(||value.get("nativeTexture")){
        if !texture.get("shape").is_some_and(Value::is_array)||!texture.get("values").is_some_and(Value::is_array)
            ||["sampler","texCoord","uvSet","offset","scale","rotation"].into_iter().any(|key|texture.get(key).is_some()){
            return Err("E_CAPABILITY: independent base texture needs owned HWC bytes and the default sampler mapping".into());
        }
        result["nativeTexture"]=texture.clone();
    }else if result.pointer("/pbrMetallicRoughness/baseColorTexture").is_some(){
        return Err("E_DEPENDENCY: actual independent material lacks its original base-image closure".into());
    }
    Ok(result)
}
fn flat_surface(mesh:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    use std::collections::{BTreeMap,BTreeSet};
    if mesh.get("parts").is_some()||mesh.get("components").is_some()||mesh.get("timeline").is_some(){
        return Err("E_CONFLICT: independent flat surface has competing geometry or timeline".into());
    }
    let faces=mesh.get("faces").or_else(||mesh.get("triangles")).ok_or("E_TYPE: actual independent triangle incidence")?;
    if mesh.get("faces").zip(mesh.get("triangles")).is_some_and(|(a,t)|a!=t){
        return Err("E_CONFLICT: flat native face aliases".into());
    }
    let name=mesh.get("name").or_else(||mesh.get("id")).and_then(Value::as_str).filter(|v|!v.is_empty()).unwrap_or("Surface");
    let mut part=json!({"name":name,"vertices":mesh["vertices"],"faces":faces});
    for key in ["normals","tangents","uv","material","faceMaterials","weights","morphTargets","morph_targets","morphWeights","morph_weights"]{
        if let Some(value)=mesh.get(key){part[key]=value.clone();}
    }
    if let Some(texcoords)=mesh.get("texcoords").or_else(||mesh.get("uvSets")){
        if mesh.get("uvSets").zip(mesh.get("texcoords")).is_some_and(|(a,t)|a!=t){return Err("E_CONFLICT: flat native UV catalog aliases".into());}
        part["texcoords"]=texcoords.clone();
    }
    if let Some(colors)=mesh.get("colors"){
        part["colors"]=if colors.is_array(){json!({"0":colors})}else{colors.clone()};
    }
    if let Some(transform)=mesh.get("transform"){
        part["flatNodeMatrix"]=json!(flat_matrix(transform,&mesh["matrixConvention"])?);
    }
    let mut materials=Vec::new();
    if let Some(rows)=mesh.get("materials"){
        let rows=rows.as_array().ok_or("E_TYPE: actual flat native material catalog")?;
        for material in rows{b.charge(32,c)?;materials.push(flat_material(material)?);}
    }
    if mesh["material"].is_object(){
        let index=materials.len();materials.push(flat_material(&mesh["material"])?);part["material"]=json!(index);
    }else if mesh["material"].is_null()&&mesh["faceMaterials"].is_null(){
        let index=materials.len();materials.push(flat_material(&json!({}))?);part["material"]=json!(index);
    }
    let authored=mesh.get("joints").map(|v|v.as_array().ok_or("E_TYPE: actual flat joint array")).transpose()?;
    let modern=authored.and_then(|rows|rows.first()).is_some_and(Value::is_object);
    let mut skeleton=Vec::new();
    if modern{
        let joints=authored.ok_or("E_TYPE: native joint records")?;
        let matrices=mesh["inverse_bind_matrices"].as_array().filter(|v|v.len()==joints.len()).ok_or("E_SHAPE: actual inverse bind catalog")?;
        if !matches!(mesh["matrixConvention"].as_str(),Some("row-major"|"column-major")){return Err("E_TYPE: actual inverse bind matrix convention".into());}
        let mut names=BTreeMap::new();
        for (i,joint) in joints.iter().enumerate(){
            b.charge(32,c)?;
            let id=joint["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual immutable joint identity")?;
            if names.insert(id,i).is_some(){return Err("E_CONFLICT: repeated flat native joint identity".into());}
        }
        let mut parents=Vec::new();let mut children=vec![Vec::<usize>::new();joints.len()];let mut available=BTreeSet::new();
        for (i,joint) in joints.iter().enumerate(){
            b.charge(32,c)?;
            let parent=match joint.get("parent").filter(|p|!p.is_null()){
                None=>None,
                Some(p)=>Some(if let Some(name)=p.as_str(){*names.get(name).ok_or("E_SCOPE: actual flat joint parent identity")?}
                    else{p.as_u64().map(usize::try_from).transpose()?.filter(|n|*n<joints.len()).ok_or("E_SCOPE: actual flat joint parent index")?}),
            };
            if let Some(parent)=parent{children[parent].push(i);}else{available.insert(i);}
            parents.push(parent);
        }
        let mut order=Vec::new();let mut remap=vec![usize::MAX;joints.len()];
        while let Some(i)=available.pop_first(){
            b.charge(64,c)?;remap[i]=order.len();order.push(i);
            available.extend(children[i].iter().copied());
        }
        if order.len()!=joints.len(){return Err("E_TOPOLOGY: actual flat rig cycle".into());}
        for source in order{
            b.charge(64,c)?;
            let joint=&joints[source];
            let rotation=native_joint_rest_rotation(joint)?;
            skeleton.push(json!({"name":joint["id"],"parent":parents[source].map(|p|remap[p]),
                "translation":joint.get("translation").cloned().unwrap_or_else(||json!([0.,0.,0.])),
                "scale":joint.get("scale").cloned().unwrap_or_else(||json!([1.,1.,1.])),
                "rotation":rotation,"inverse_bind":flat_matrix(&matrices[source],&mesh["matrixConvention"])?}));
        }
        let indices=mesh["joint_indices"].as_array().filter(|v|!v.is_empty()).ok_or("E_SHAPE: actual flat skin indices")?;
        let mut lowered=Vec::new();
        for row in indices{
            let row=row.as_array().ok_or("E_TYPE: actual flat joint palette row")?;let mut result=Vec::new();
            for index in row{b.charge(1,c)?;result.push(*remap.get(usize::try_from(index.as_u64().ok_or("E_TYPE: actual flat joint index")?)?)
                .ok_or("E_SCOPE: actual flat joint index")?);}
            lowered.push(result);
        }
        part["joints"]=json!(lowered);
    }else{
        if mesh["joint_indices"].as_array().is_some_and(|v|!v.is_empty()){return Err("E_INCOMPLETE: actual flat modern joint records".into());}
        if let Some(joints)=authored.filter(|v|!v.is_empty()){
            part["joints"]=json!(joints);
            skeleton=mesh["skeleton"].as_array().filter(|v|!v.is_empty()).ok_or("E_INCOMPLETE: actual flat legacy joints")?.clone();
        }else if let Some(record)=part.as_object_mut(){
            if part_weights_are_not_empty(record.get("weights")){return Err("E_CONFLICT: flat weight channels without joints".into());}
            record.remove("weights");
        }
    }
    if mesh["space"]=="world"&&mesh["deformation"]=="final"&&part.get("joints").is_some(){
        return Err("E_CONFLICT: independent final world coordinates cannot be skinned twice".into());
    }
    Ok(json!({"parts":[part],"skeleton":skeleton,"materials":materials}))
}
fn part_weights_are_not_empty(value:Option<&Value>)->bool{
    value.is_some_and(|v|!v.is_null()&&v.as_array().is_none_or(|v|!v.is_empty()))
}
#[path="owned_codec_direct_light_glb.rs"]pub(crate) mod direct_light_glb;
#[path="owned_codec_timed_light_glb.rs"]pub(crate) mod timed_light_glb;
#[path="owned_codec_render_parity.rs"]mod render_parity;
#[path="owned_codec_rotor_glb.rs"]mod rotor_glb;
pub(crate) use render_parity::observe_surface as observe_protected_surface_raster;
fn scene_material(material:&Value)->Result<Value>{
    let imported=material.get("gltf");
    if imported.is_some_and(|value|!value.is_object()){return Err("E_TYPE: actual retained ordinary material record".into());}
    let mut result=imported.cloned().unwrap_or_else(||json!({"name":material["id"],"pbrMetallicRoughness":{}}));
    for (field,key) in [("base_color","baseColorFactor"),("metallic","metallicFactor"),("roughness","roughnessFactor")]{
        if let Some(value)=material.get(field).or_else(||if imported.is_none()&&field=="base_color"{material.get("baseColor")}else{None}){
            result["pbrMetallicRoughness"][key]=value.clone();
        }
    }
    if imported.is_none(){
        if result["pbrMetallicRoughness"]["metallicFactor"].is_null(){
            result["pbrMetallicRoughness"]["metallicFactor"]=json!(0.);
        }
        for key in ["alphaMode","alphaCutoff","doubleSided","normalTexture","occlusionTexture","emissiveTexture"]{
            if let Some(value)=material.get(key){result[key]=value.clone();}
        }
        if result["alphaMode"].is_null()&&result["pbrMetallicRoughness"]["baseColorFactor"][3].as_f64().is_some_and(|v|v<1.){
            result["alphaMode"]=json!("BLEND");
        }
        if material["unlit"]==true{result["extensions"]["KHR_materials_unlit"]=json!({});}
        if let Some(clearcoat)=material.pointer("/extensions/KHR_materials_clearcoat"){
            if !clearcoat.is_object(){return Err("E_TYPE: authored standard clearcoat material extension".into());}
            result["extensions"]["KHR_materials_clearcoat"]=clearcoat.clone();
        }
        if let Some(specular)=material.pointer("/extensions/KHR_materials_specular"){
            if !specular.is_object(){return Err("E_TYPE: authored standard specular material extension".into());}
            result["extensions"]["KHR_materials_specular"]=specular.clone();
        }
        if let Some(values)=material.get("emissive"){
            let channels=values.as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual native emissive spectrum")?;
            let rgb=[number(&channels[0])?,number(&channels[1])?,number(&channels[2])?];
            if rgb.iter().any(|v|*v<0.||*v>f64::from(f32::MAX)){return Err("E_TYPE: finite nonnegative native material radiance".into());}
            let strength=rgb.into_iter().fold(1f64,f64::max);
            result["emissiveFactor"]=json!(rgb.map(|v|v/strength));
            if strength>1.{result["extensions"]["KHR_materials_emissive_strength"]=json!({"emissiveStrength":strength});}
        }
        if let Some(texture)=material.get("metallicRoughnessTexture"){result["pbrMetallicRoughness"]["metallicRoughnessTexture"]=texture.clone();}
        if let Some(texture)=material.get("baseTexture").or_else(||material.get("texture_rgba")){
            result["pbrMetallicRoughness"]["baseColorTexture"]=texture.clone();
        }
    }else if let Some(texture)=material.get("texture_rgba"){
        result["pbrMetallicRoughness"]["baseColorTexture"]=texture.clone();
    }
    if let Some(ior)=material.get("ior"){
        result["extensions"]["KHR_materials_ior"]=json!({"ior":crate::scene_asset::ordinary_ior(ior)?});
    }
    Ok(result)
}
fn owned_material_texture(texture:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Vec<u8>,usize,usize)>{
    if texture.get("shape").is_some(){
        let (mut frames,width,height)=pixels(&json!({"layout":"HWC","sampleDomain":"byte"}),texture,b,c)?;
        let frame=frames.pop().ok_or("E_TYPE: actual material texture pixels")?;
        if !frames.is_empty(){return Err("E_TYPE: actual material textures are still images".into());}
        return Ok((frame,width,height));
    }
    let rows=texture.get("rgba").unwrap_or(texture).as_array().filter(|rows|!rows.is_empty())
        .ok_or("E_TYPE: complete native rectangular RGBA texture")?;
    let width=rows[0].as_array().map(Vec::len).filter(|n|*n>0).ok_or("E_SHAPE: actual native RGBA texture width")?;
    let height=rows.len();let bytes=byte_extent(&[width,height,4])?;
    b.reserve(u64::try_from(bytes)?)?;let mut image=Vec::new();image.try_reserve_exact(bytes)?;
    let scale=if texture["dtype"]=="u8"{255.}else{1.};
    for row in rows{
        for pixel in row.as_array().filter(|row|row.len()==width).ok_or("E_SHAPE: native rectangular RGBA texture rows")?{
            b.charge(4,c)?;
            for value in pixel.as_array().filter(|p|p.len()==4).ok_or("E_SHAPE: RGBA texture pixels")?{
                let value=number(value)?;
                if !(0. ..=scale).contains(&value){return Err("E_RANGE: native RGBA texture channel".into());}
                image.push((value*if scale==255.{1.}else{255.}).round()as u8);
            }
        }
    }
    Ok((image,width,height))
}

// Preserve the renderer's explicit rest orientation, including native angle/axis.
fn native_joint_rest_rotation(joint:&Value)->Result<Value>{
    Ok(if let Some(source)=joint.get("rotation"){
        let mut q=native_array(&json!([source]),4)?;
        let length=q.iter().map(|x|x*x).sum::<f32>().sqrt();
        if !length.is_finite()||length<1e-12{return Err("E_RANGE: actual native joint rotation".into());}
        for value in &mut q{*value/=length;}json!(q)
    }else if let Some(angle)=joint["angle"].as_f64(){
        let axis=native_array(&json!([joint["axis"]]),3)?;let length=axis.iter().map(|x|x*x).sum::<f32>().sqrt();
        if !angle.is_finite()||angle.abs()>f32::MAX as f64||!length.is_finite()||length<1e-12{return Err("E_RANGE: actual native joint angle/axis".into());}
        if let Some(limits)=joint["limits"].as_array(){
            if limits.len()!=2||limits[0].as_f64().is_none_or(|v|angle<v)||limits[1].as_f64().is_none_or(|v|angle>v){
        return Err("E_CONSTRAINT: actual native joint limit".into());
            }
        }
        let half=angle as f32*0.5;let component=half.sin()/length;
        json!([axis[0]*component,axis[1]*component,axis[2]*component,half.cos()])
    }else{json!([0.,0.,0.,1.])})
}

/// The typed native renderer admits a component-owned material record
/// without a shared catalog entry. Give those exact records conventional
/// ordinals after the entire original palette, then use that source-derived
/// association for independent checks (never infer it from decoded GLB).
fn bind_inline_component_materials(mesh:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let Some(components)=mesh["components"].as_array()else{return Ok(None);};
    let mut additions=0usize;
    for part in components{
        b.charge(1,c)?;
        if part["material"].is_object(){additions+=1;}
    }
    if additions==0{return Ok(None);}
    let catalog=match mesh.get("materials"){
        Some(value)=>value.as_array().ok_or("E_TYPE: actual material array")?.as_slice(),
        None=>&[],
    };
    let original_count=catalog.len();
    let belongs_to_original=|value:&Value|value.as_u64().and_then(|i|usize::try_from(i).ok()).is_some_and(|i|i<original_count);
    // The animation verifier sees the bound conventional view later; its
    // original numeric selectors must not acquire newly allocated slots.
    let material_timeline=&mesh["timeline"]["materialChannels"];
    if !material_timeline.is_null(){
        for track in material_timeline["channels"].as_array().ok_or("E_TYPE: actual material animation channels")?{
            b.charge(4,c)?;
            if !belongs_to_original(&track["material"]){
                return Err("E_SCOPE: native material animation index belongs to the original catalog".into());
            }
        }
    }
    for part in components{
        b.charge(8,c)?;
        let material=&part["material"];
        if let Some(name)=material.as_str(){
            // The existing conventional name lookup is restricted to the
            // pre-existing catalog. It must not acquire a new inline match.
            b.charge(u64::try_from(catalog.len())?.checked_mul(u64::try_from(name.len())?.saturating_add(8))
                .ok_or("E_LIMIT: retained material identity work")?,c)?;
            if !catalog.iter().any(|entry|entry.get("gltf").map_or(&entry["id"],|v|&v["name"]).as_str()==Some(name)){
                return Err("E_NOT_FOUND: native component material belongs to the original catalog".into());
            }
        }else if !material.is_null()&&!material.is_object()&&!belongs_to_original(material){
            return Err("E_SCOPE: native component material index belongs to the original catalog".into());
        }
        if let Some(assignments)=part.get("faceMaterials").filter(|v|!v.is_null()){
            for reference in assignments.as_array().ok_or("E_TYPE: complete native face material incidence")?{
                b.charge(2,c)?;
                if !belongs_to_original(reference){return Err("E_SCOPE: native face material index belongs to the original catalog".into());}
            }
        }
    }
    let bytes=crate::native_program::value_bytes(mesh,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    let retained=bytes.checked_add(u64::try_from(additions)?.checked_mul(192).ok_or("E_LIMIT: inline material slot extent")?)
        .and_then(|v|v.checked_add(2048)).ok_or("E_LIMIT: simultaneous inline material source and bound palette")?;
    b.reserve(retained)?;
    b.charge(bytes.div_ceil(8)+1,c)?;
    let mut bound=mesh.clone();
    let mut palette=match bound.get_mut("materials").map(std::mem::take){
        Some(Value::Array(rows))=>rows,None=>Vec::new(),_=>return Err("E_INVARIANT: validated original material palette".into()),
    };
    palette.try_reserve_exact(additions)?;
    for part in bound["components"].as_array_mut().ok_or("E_INVARIANT: retained material components")?{
        b.charge(8,c)?;
        if part["material"].is_object(){
            let index=palette.len();
            palette.push(std::mem::replace(&mut part["material"],json!(index)));
        }
    }
    bound["materials"]=Value::Array(palette);
    Ok(Some(bound))
}

pub(crate) fn glb(mesh:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Vec<u8>,Value)>{
    glb_with_material_policy(mesh,&Value::Null,b,c)
}
fn glb_with_material_policy(mesh:&Value,harmonic_policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Vec<u8>,Value)>{
    if !mesh["timeline"]["retainedExpressionPoseGeometry"].is_null()||
        !mesh["timeline"]["coordinateProofBinding"]["expressionPoseComponents"].is_null(){
        b.charge(32,c)?;
        return Err(mechanical_glb::Unavailable("ordinary GLB cannot preserve this verified native world-expression surface trajectory").into());
    }
    // Ordinary KHR punctual lights have no measured ambient field. Do not
    // emit a different GLB scene as an equivalent of this captured appearance.
    let measured_lights=&mesh["explicitNativeViewLighting"];
    if measured_lights["measuredLightObservation"]["schema"]=="asterion.e04-measured-clip-light/1"&&
        (measured_lights.get("ambientTrack").is_some()||measured_lights["ambient"].as_array().into_iter().flatten().any(|v|v.as_f64()!=Some(0.))){
        return Err(mechanical_glb::Unavailable("measured ambient field has no equivalent standard GLB light channel; retained native and video remain actual").into());
    }

    let unrestricted=mesh.get("material").into_iter().chain(mesh["materials"].as_array().into_iter().flatten())
        .chain(["components","parts"].into_iter().flat_map(|key|mesh[key].as_array().into_iter().flatten())
            .filter_map(|row|row.get("material")));
    for material in unrestricted{
        b.charge(16,c)?;
        if !material["nativeDielectricSlabTransmission"].is_null(){
            return Err(mechanical_glb::Unavailable("ordinary GLB has no verified equivalent for two-interface spectral angular slab transmission").into());
        }
        if material["nativeVolumeAbsorption"]["schema"]=="asterion.native-homogeneous-participating-medium/1"{
            return Err(mechanical_glb::Unavailable("ordinary GLB has no verified equivalent for the native participating medium source radiance").into());
        }
    }
    if !mesh["extras"]["asterionMeasuredIdealMirror"].is_null(){
        return Err(mechanical_glb::Unavailable("actual measured delta reflection and reflected environment have no verified standard GLB equivalent").into());
    }
    if !mesh["extras"]["asterionMeasuredDirectionalConductor"].is_null(){
        return Err(mechanical_glb::Unavailable("the fitted native world-UV conductor and independent optical measure have no verified standard GLB equivalent").into());
    }
    if !mesh["extras"]["asterionMeasuredAffineAbsorption"].is_null(){
        return Err(mechanical_glb::Unavailable("measured spatially affine attenuation across real world chords has no verified standard GLB equivalent").into());
    }
    if !mesh["extras"]["asterionMeasuredAbsorption"].is_null(){
        return Err(mechanical_glb::Unavailable("measured native optical paths have no exact ordinary GLB alternate; preserve the native absorbing material").into());
    }
    b.charge(1,c)?;
    if !mesh["timeline"]["materialChannels"].is_null(){material_glb::check_profile(mesh,harmonic_policy,b,c)?;}
    if mesh.get("vertices").is_some()&&mesh.get("parts").is_none()&&mesh.get("components").is_none(){
        if !mesh["timeline"]["materialChannels"].is_null(){return Err("E_UNSUPPORTED: flat surface has no independently bound animated component".into());}
        let native=crate::native_program::value_bytes(mesh,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        let scratch=native.checked_mul(8).and_then(|v|v.checked_add(32768)).ok_or("E_LIMIT: flat GLB normalization workspace")?;
        let baseline=b.live_bytes;
        b.reserve(scratch)?;
        let result=flat_surface(mesh,b,c).and_then(|lowered|glb(&lowered,b,c));
        if result.is_ok(){b.release(scratch);}else{b.live_bytes=baseline;}
        return result;
    }
    let character_diffuse=character_diffuse::project(mesh,b,c)?;
    let mesh=character_diffuse.as_ref().unwrap_or(mesh);
    let inline_materials=bind_inline_component_materials(mesh,b,c)?;
    let mesh=inline_materials.as_ref().unwrap_or(mesh);
    let original=mesh;
    let mechanical_channels=mechanical_glb::lower(mesh,b,c)?;
    let mechanical=mechanical_channels.is_some();
    let mut normalized=mesh.clone();
    if let Some(mut lowered)=mechanical_channels{
        normalized["timeline"]["channels"]=lowered["channels"].take();
        normalized["timeline"]["cloth"]=lowered["cloth"].take();
    }
    if let Some(components)=mesh["components"].as_array(){
        normalized["parts"]=json!(components.iter().map(|component|->Result<Value>{
            let mut part=component.clone();part["name"]=component["id"].clone();part["faces"]=component["triangles"].clone();
            if part["texcoords"].is_null()&&part["uvSets"].is_object(){part["texcoords"]=part["uvSets"].clone();}
            if part["colors"].is_array(){part["colors"]=json!({"0":part["colors"]});}
            if let Some(joints)=component.get("joint_indices").filter(|value|value.as_array().is_some_and(|rows|!rows.is_empty())){part["joints"]=joints.clone();}
            else if let Some(record)=part.as_object_mut(){record.remove("joint_indices");record.remove("joints");record.remove("weights");}
            if let Some(matrix)=component.get("transform").filter(|v|!v.is_null()){
                if !component["flatNodeMatrix"].is_null(){return Err("E_CONFLICT: multiple conventional static object matrices".into());}
                part["flatNodeMatrix"]=json!(flat_matrix(matrix,&component["matrixConvention"])?);
            }
            Ok(part)
        }).collect::<Result<Vec<_>>>()?);
        if let Some(joints)=mesh["joints"].as_array().filter(|joints|!joints.is_empty()){
            use std::collections::BTreeMap;
            b.reserve(u64::try_from(byte_extent(&[joints.len(),1024])?)?)?;
            let mut names=BTreeMap::new();
            for (i,joint) in joints.iter().enumerate(){
                b.charge(96,c)?;
                let id=joint["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_IDENTITY: actual retained joint name")?;
                if names.insert(id,i).is_some(){return Err("E_CONFLICT: repeated native joint identity in conventional pose".into());}
            }
            let matrices=mesh["inverse_bind_matrices"].as_array().filter(|v|v.len()==joints.len())
                .ok_or("E_SHAPE: actual conventional inverse bind catalog")?;
            let mut skeleton=Vec::with_capacity(joints.len());
            for (joint,matrix) in joints.iter().zip(matrices){
                b.charge(512,c)?;
                let parent=match joint.get("parent").filter(|p|!p.is_null()){
                    None=>None,
                    Some(p)=>Some(if let Some(id)=p.as_str(){*names.get(id).ok_or("E_SCOPE: actual retained joint parent identity")?}
                        else{p.as_u64().map(usize::try_from).transpose()?.filter(|n|*n<joints.len()).ok_or("E_SCOPE: actual retained joint parent index")?}),
                };
                skeleton.push(json!({"name":joint["id"],"parent":parent,
                    "rotation":native_joint_rest_rotation(joint)?,"inverse_bind":flat_matrix(matrix,&mesh["matrixConvention"])?,
                    "translation":joint.get("translation").cloned().unwrap_or_else(||json!([0.,0.,0.])),
                    "scale":joint.get("scale").cloned().unwrap_or_else(||json!([1.,1.,1.]))}));
            }
            // Keep the original palette ordinals, even when parents follow their children.
            normalized["skeleton"]=json!(skeleton);
        }
        // A geometry-only component assembly has no material authority to
        // normalize. Treat omission as an empty catalog, never invent a
        // material or accept an explicit malformed catalog. The primitive
        // exporter below still rejects all references outside this catalog.
        let materials=match mesh.get("materials"){
            Some(value)=>value.as_array().ok_or("E_TYPE: actual material array")?.as_slice(),
            None=>&[],
        };
        normalized["materials"]=json!(materials.iter().map(scene_material).collect::<Result<Vec<_>>>()?);
    }
    if let Some(cloth)=normalized.pointer_mut("/timeline/cloth").and_then(|value|match value.take(){
        Value::Array(rows)=>Some(rows),_=>None,
    }){
        let parts=normalized["parts"].as_array_mut().ok_or("E_TYPE: actual cloth components")?;
        let mut selected=std::collections::BTreeSet::new();
        let authored_times=if !mechanical&&cloth.iter().any(|row|row["interpolation"]=="CUBICSPLINE"){
            let keys=mesh["timeline"]["times"].as_array().ok_or("E_CLOCK: original authored cubic surface times")?;
            if keys.len()<2||keys.last()!=Some(&mesh["timeline"]["duration"]){
                return Err("E_CLOCK: authored cubic conventional duration must equal its exact last key".into());
            }
            b.reserve(u64::try_from(byte_extent(&[keys.len(),16])?)?)?;
            b.charge(u64::try_from(keys.len())?,c)?;
            Some(glb_times(&mesh["timeline"]["times"])?)
        }else{None};
        for mut field in cloth{
            if !mechanical&&field["interpolation"]!="CUBICSPLINE"&&
                (field.get("velocities").is_some()||field.get("outgoingVelocities").is_some()){
                return Err("E_SCOPE: authored surface tangents need an explicit native cubic track".into());
            }
            let component=field["component"].as_str().ok_or("E_TYPE: native cloth component identity")?;
            if !selected.insert(component.to_owned())||field["space"]!="world"||field["deformation"]!="final"{
                return Err("E_TYPE: cloth export requires one final world-space deformation per actual component".into());
            }
            let part=parts.iter_mut().find(|part|part["name"].as_str()==Some(component)).ok_or("E_NOT_FOUND: actual cloth component")?;
            let frames=field["positions"].as_array().filter(|rows|!rows.is_empty()).ok_or("E_TYPE: actual cloth frames")?;
            let original=native_array(&part["vertices"],3)?;
            let first=native_array(&frames[0],3)?;
            if first.len()!=original.len(){return Err("E_TYPE: cloth preserves actual component topology".into());}
            let normals=mesh_normals(&first,&part["faces"])?;
            part["vertices"]=frames[0].clone();part["normals"]=json!(normals.chunks_exact(3).collect::<Vec<_>>());
            if let Some(times)=authored_times.as_ref().filter(|_|field["interpolation"]=="CUBICSPLINE"){
                let keys=mesh["timeline"]["times"].as_array().ok_or("E_CLOCK: original authored cubic surface times")?;
                mechanical_glb::prepare_authored_cubic_surface(&mut field,original.len()/3,keys,times,b,c)?;
            }
            part["finalWorldDeformation"]=field;
            // These are already posed world vertices, so applying the skin
            // again would deform twice. The original independent skin stays
            // in the retained native construction, not in this baked node.
            let record=part.as_object_mut().ok_or("E_TYPE: actual cloth part")?;
            record.remove("joints");record.remove("weights");record.remove("joint_indices");
            // Native posed world surfaces derive tangent basis from the
            // actual deformed surface and UVs, not rest-pose tangent fields.
            record.remove("tangents");
        }
    }
    let mesh=&normalized;
    let parts=mesh["parts"].as_array().ok_or("E_TYPE: editable native parts")?;
    let(mut binary,mut views,mut accessors,mut meshes,mut nodes)=(Vec::<u8>::new(),Vec::new(),Vec::new(),Vec::new(),Vec::new());
    let mut append=|data:&[u8],component:u32,kind:&str,count:usize,min:Option<Value>,max:Option<Value>|->Result<usize>{
        padded(&mut binary,0);let offset=binary.len();binary.extend_from_slice(data);let view=views.len();views.push(json!({"buffer":0,"byteOffset":offset,"byteLength":data.len()}));
        let id=accessors.len();let mut accessor=json!({"bufferView":view,"componentType":component,"count":count,"type":kind});if let Some(value)=min{accessor["min"]=value;}if let Some(value)=max{accessor["max"]=value;}accessors.push(accessor);Ok(id)
    };
    for part in parts{
        part["name"].as_str().ok_or("E_TYPE: stable actual component name")?;
        let vertices=native_array(&part["vertices"],3)?;if vertices.is_empty(){return Err("E_TYPE: nonempty actual mesh".into());}
        b.charge(u64::try_from(vertices.len())?,c)?;let count=vertices.len()/3;
        let minimum=(0..3).map(|axis|vertices.chunks_exact(3).map(|v|v[axis]).fold(f32::INFINITY,f32::min)).collect::<Vec<_>>();
        let maximum=(0..3).map(|axis|vertices.chunks_exact(3).map(|v|v[axis]).fold(f32::NEG_INFINITY,f32::max)).collect::<Vec<_>>();
        let bytes=vertices.iter().flat_map(|v|v.to_le_bytes()).collect::<Vec<_>>();
        let position=append(&bytes,5126,"VEC3",count,Some(json!(minimum)),Some(json!(maximum)))?;
        let mut attributes=json!({"POSITION":position});
        if part.get("normals").is_none_or(|value|value.is_null()){
            let normals=mesh_normals(&vertices,&part["faces"])?;
            attributes["NORMAL"]=json!(append(&normals.iter().flat_map(|value|value.to_le_bytes()).collect::<Vec<_>>(),5126,"VEC3",count,None,None)?);
        }
        for(key,name,columns,kind)in [("normals","NORMAL",3,"VEC3"),("uv","TEXCOORD_0",2,"VEC2"),("tangents","TANGENT",4,"VEC4")]{
            if part.get(key).is_some_and(|value|value.as_array().is_some_and(|rows|!rows.is_empty())){let data=native_array(&part[key],columns)?;if data.len()!=count*columns{return Err("E_TYPE: mesh attribute vertex count".into());}
                if key=="normals"&&data.chunks_exact(3).any(|row|(row.iter().map(|x|f64::from(*x).powi(2)).sum::<f64>()-1.).abs()>1e-4){return Err("E_TYPE: actual GLB normals must be normalized".into());}
                let raw=data.iter().flat_map(|v|v.to_le_bytes()).collect::<Vec<_>>();attributes[name]=json!(append(&raw,5126,kind,count,None,None)?);
            }
        }
        for (field,prefix,columns,kind) in [("texcoords","TEXCOORD",2usize,"VEC2"),("colors","COLOR",4usize,"VEC4")]{
            if let Some(sets)=part[field].as_object(){for(set,values)in sets{
                let index=set.parse::<usize>().map_err(|_|"E_TYPE: explicit glTF attribute set")?;
                if index.to_string()!=*set{return Err("E_TYPE: canonical glTF attribute set".into());}
                let data=native_array(values,columns)?;
                if data.len()!=count.checked_mul(columns).ok_or("E_LIMIT: actual attribute extent")?{return Err("E_TYPE: complete native color/UV vertex rows".into());}
                if field=="colors"&&data.iter().any(|value|*value<0.||*value>1.){return Err("E_TYPE: glTF color domain".into());}
                let key=format!("{prefix}_{index}");
                if attributes.get(&key).is_some(){
                    // The direct UV alias is a view of the same original set.
                    // Inconsistent duplicate authorities cannot be exported.
                    if field!="texcoords"||index!=0||native_array(&part["uv"],2)?!=data{return Err("E_TYPE: native attribute aliases disagree".into());}
                    continue;
                }
                attributes[key]=json!(append(&data.iter().flat_map(|value|value.to_le_bytes()).collect::<Vec<_>>(),5126,kind,count,None,None)?);
            }}
        }
        if let Some(joints)=part["joints"].as_array().filter(|rows|!rows.is_empty()){
            let skeleton=mesh["skeleton"].as_array().filter(|rows|!rows.is_empty()).ok_or("E_TYPE: skin requires actual joints and bind transforms")?;
            let weights=part["weights"].as_array().filter(|rows|rows.len()==count).ok_or("E_TYPE: actual skin weight vertex count")?;
            if joints.len()!=count{return Err("E_TYPE: actual skin joint vertex count".into());}
            let mut maximum=0usize;
            for(row,weight)in joints.iter().zip(weights){let row=row.as_array().filter(|r|!r.is_empty()).ok_or("E_TYPE: actual native skin influences")?;
                let weight=weight.as_array().filter(|r|r.len()==row.len()).ok_or("E_TYPE: paired skin influence weights")?;maximum=maximum.max(row.len());let mut sum=0.;
                for(index,value)in row.iter().zip(weight){let index=usize::try_from(index.as_u64().ok_or("E_TYPE: skin joint index")?)?;if index>=skeleton.len()||index>u16::MAX as usize{return Err("E_RANGE: actual joint palette exceeds this conventional GLB representation".into());}
                    let value=number(value)?;if value<0.{return Err("E_TYPE: nonnegative actual skin weights".into());}sum+=value;}
                if (sum-1.).abs()>1e-5{return Err("E_TYPE: complete native skin weights must sum to one".into());}
            }
            let sets=maximum.checked_add(3).ok_or("E_LIMIT: skin influence sets")?/4;
            for set in 0..sets{let size=count.checked_mul(4).ok_or("E_LIMIT: skin export extent")?;b.reserve(u64::try_from(size.checked_mul(6).ok_or("E_LIMIT: skin export bytes")?)?)?;b.charge(u64::try_from(size)?,c)?;
                let mut joint_bytes=Vec::with_capacity(size*2);let mut weight_bytes=Vec::with_capacity(size*4);
                for(row,weight)in joints.iter().zip(weights){let row=row.as_array().ok_or("E_TYPE: skin joint row")?;let weight=weight.as_array().ok_or("E_TYPE: skin weight row")?;
                    for column in 0..4{let index=set*4+column;let joint=if index<row.len(){u16::try_from(row[index].as_u64().ok_or("E_TYPE: actual joint index")?)?}else{0};
                        let value=if index<weight.len(){number(&weight[index])? as f32}else{0.};joint_bytes.extend_from_slice(&joint.to_le_bytes());weight_bytes.extend_from_slice(&value.to_le_bytes());}}
                attributes[format!("JOINTS_{set}")]=json!(append(&joint_bytes,5123,"VEC4",count,None,None)?);
                attributes[format!("WEIGHTS_{set}")]=json!(append(&weight_bytes,5126,"VEC4",count,None,None)?);
            }
        }else if part["weights"].as_array().is_some_and(|rows|!rows.is_empty()){return Err("E_TYPE: actual skin weights have no joint identities".into());}
        let faces=part["faces"].as_array().filter(|rows|!rows.is_empty()).ok_or("E_TYPE: nonempty editable triangle indices")?;
        let catalog_len=mesh["materials"].as_array().map_or(0,Vec::len);
        let default_material=if let Some(material)=part.get("material").filter(|value|!value.is_null()){
            let index=if let Some(name)=material.as_str(){mesh["materials"].as_array().ok_or("E_TYPE: actual material array")?.iter().position(|row|row["name"].as_str()==Some(name)).ok_or("E_NOT_FOUND: native component material")?}
                else{usize::try_from(material.as_u64().ok_or("E_TYPE: native material index")?)?};
            if index>=catalog_len{return Err("E_TYPE: native material index range".into());}Some(index)
        }else{None};
        let assignments=if part["faceMaterials"].is_null(){None}else{
            Some(part["faceMaterials"].as_array().filter(|r|r.len()==faces.len()).ok_or("E_TYPE: complete native face material incidence")?)
        };
        let mut groups=std::collections::BTreeMap::<Option<usize>,Vec<u8>>::new();
        // Keep one geometry/skin accessor domain per component. Only the
        // actual oriented triangle index buffers split by material.
        let mut scratch=0u64;
        for (face_index,face) in faces.iter().enumerate(){
            b.charge(16,c)?;
            let material=if let Some(rows)=assignments{
                let index=usize::try_from(rows[face_index].as_u64().ok_or("E_TYPE: exact face material index")?)?;
                if index>=catalog_len{return Err("E_TYPE: native face material index range".into());}Some(index)
            }else{default_material};
            let triangle=face.as_array().filter(|r|r.len()==3).ok_or("E_TYPE: triangle topology")?;
            let mut ids=[0u32;3];
            for (i,value) in triangle.iter().enumerate(){
                let index=usize::try_from(value.as_u64().ok_or("E_TYPE: triangle index")?)?;
                if index>=count{return Err("E_TYPE: invalid triangle vertices".into());}ids[i]=u32::try_from(index)?;
            }
            if ids[0]==ids[1]||ids[0]==ids[2]||ids[1]==ids[2]{return Err("E_TYPE: invalid triangle vertices".into());}
            let extra=if groups.contains_key(&material){32}else{1024};
            b.reserve(extra)?;scratch=scratch.checked_add(extra).ok_or("E_LIMIT: material partition index buffers")?;
            groups.entry(material).or_default().extend(ids.into_iter().flat_map(u32::to_le_bytes));
        }
        let mut primitive=json!({"attributes":attributes,"mode":4});
        let mut geometry_morph_weights=None;
        if let Some(morphs)=part.get("morphTargets").or_else(||part.get("morph_targets")){
            if part.get("morphTargets").zip(part.get("morph_targets")).is_some_and(|(a,b)|a!=b)
                ||part.get("morphWeights").zip(part.get("morph_weights")).is_some_and(|(a,b)|a!=b)
                ||part.get("finalWorldDeformation").is_some(){
                return Err("E_CONFLICT: incompatible conventional native morph authorities".into());
            }
            let morphs=morphs.as_array().ok_or("E_TYPE: actual native morph target roster")?;
            if !morphs.is_empty(){
                let roster=u64::try_from(morphs.len())?.checked_mul(256).ok_or("E_LIMIT: portable morph roster memory")?;
                b.reserve(roster)?;b.charge(u64::try_from(morphs.len())?.checked_mul(32).ok_or("E_LIMIT: portable morph roster work")?,c)?;
                let mut targets=Vec::new();targets.try_reserve_exact(morphs.len())?;
                for target in morphs{
                    let mut access=serde_json::Map::new();
                    for (field,semantic) in [("positions","POSITION"),("normals","NORMAL"),("tangents","TANGENT")]{
                        if let Some(value)=target.get(field){
                            if attributes.get(semantic).is_none()||(field!="positions"&&part.get(field).is_none()){
                                return Err("E_CONFLICT: native morph lacks its corresponding authored base attribute".into());
                            }
                            let workspace=u64::try_from(byte_extent(&[count,3,8])?)?;
                            b.reserve(workspace)?;
                            let retained=u64::try_from(byte_extent(&[count,3,4])?)?.checked_add(256).ok_or("E_LIMIT: retained native morph storage")?;
                            b.reserve(retained)?;
                            let emitted=(||->Result<usize>{
                                b.charge(workspace,c)?;let deltas=native_array(value,3)?;
                                if deltas.len()!=count.checked_mul(3).ok_or("E_LIMIT: native morph output extent")?{return Err("E_SHAPE: actual native morph vertex incidence".into());}
                                let raw=deltas.iter().flat_map(|v|v.to_le_bytes()).collect::<Vec<_>>();
                                let bounds=(field=="positions").then(||{
                                    let min=(0..3).map(|axis|deltas.chunks_exact(3).map(|v|v[axis]).fold(f32::INFINITY,f32::min)).collect::<Vec<_>>();
                                    let max=(0..3).map(|axis|deltas.chunks_exact(3).map(|v|v[axis]).fold(f32::NEG_INFINITY,f32::max)).collect::<Vec<_>>();
                                    (json!(min),json!(max))
                                });
                                let (min,max)=bounds.map(|(min,max)|(Some(min),Some(max))).unwrap_or((None,None));
                                append(&raw,5126,"VEC3",count,min,max)
                            })();b.release(workspace);
                            access.insert(semantic.into(),json!(emitted?));
                        }
                    }
                    if access.is_empty(){return Err("E_EMPTY: native morph has no actual delta field".into());}targets.push(Value::Object(access));
                }
                let weights=part.get("morphWeights").or_else(||part.get("morph_weights"));
                geometry_morph_weights=Some(if let Some(weights)=weights{
                    let weights=weights.as_array().filter(|weights|weights.len()==morphs.len()).ok_or("E_SHAPE: actual native morph weights")?;
                    let mut controls=Vec::new();controls.try_reserve_exact(weights.len())?;
                    for value in weights{b.charge(4,c)?;let v=number(value)?;
                        if v.abs()>f32::MAX as f64{return Err("E_RANGE: native morph control f32".into());}
                        controls.push(v as f32);}
                    json!(controls)
                }else{json!(vec![0.0;morphs.len()])});
                primitive["targets"]=Value::Array(targets);
            }else if part.get("morphWeights").or_else(||part.get("morph_weights")).is_some_and(|v|v.as_array().is_none_or(|v|!v.is_empty())){
                return Err("E_SHAPE: native morph weights do not name actual targets".into());
            }
        }else if part.get("morphWeights").or_else(||part.get("morph_weights")).is_some_and(|v|v.as_array().is_none_or(|v|!v.is_empty())){
            return Err("E_SHAPE: native morph weights without actual native targets".into());
        }
        if let Some(frames)=part.pointer("/finalWorldDeformation/positions").and_then(Value::as_array){
            let baseline=mesh_normals(&vertices,&part["faces"])?;let mut targets=Vec::new();
            for frame in frames{b.charge(u64::try_from(vertices.len())?,c)?;let positions=native_array(frame,3)?;
                if positions.len()!=vertices.len(){return Err("E_TYPE: retained cloth frame vertex count".into());}
                let normals=mesh_normals(&positions,&part["faces"])?;
                let position_delta=positions.iter().zip(&vertices).flat_map(|(a,b)|(a-b).to_le_bytes()).collect::<Vec<_>>();
                let normal_delta=normals.iter().zip(&baseline).flat_map(|(a,b)|(a-b).to_le_bytes()).collect::<Vec<_>>();
                targets.push(json!({"POSITION":append(&position_delta,5126,"VEC3",count,None,None)?,"NORMAL":append(&normal_delta,5126,"VEC3",count,None,None)?}));
            }
            if let Some(derivatives)=part.pointer("/finalWorldDeformation/velocities").and_then(Value::as_array){
                if derivatives.len()!=frames.len(){return Err("E_TYPE: final world derivative clock extent".into());}
                let bytes=vertices.len().checked_mul(4).ok_or("E_LIMIT: decoded surface derivative extent")?;
                b.reserve(u64::try_from(bytes.checked_mul(6).ok_or("E_LIMIT: derivative codec scratch")?)?)?;
                let after=world_outgoing_rates(part,frames.len())?;
                for (frame,derivative) in frames.iter().zip(derivatives).chain(
                    frames.iter().zip(after.into_iter().flatten()).filter(|(_,rate)|!rate.is_null())){
                    b.charge(u64::try_from(bytes)?,c)?;
                    let vectors=native_array(derivative,3)?;let positions=native_array(frame,3)?;
                    if vectors.len()!=vertices.len()||positions.len()!=vertices.len(){return Err("E_TYPE: complete final world vertex derivative".into());}
                    let rates=mesh_normal_rates(&positions,&vectors,&part["faces"],b,c)?;
                    let raw=vectors.iter().flat_map(|x|x.to_le_bytes()).collect::<Vec<_>>();
                    let normals=rates.iter().flat_map(|x|x.to_le_bytes()).collect::<Vec<_>>();
                    targets.push(json!({"POSITION":append(&raw,5126,"VEC3",count,None,None)?,
                        "NORMAL":append(&normals,5126,"VEC3",count,None,None)?}));
                }
                b.release(u64::try_from(bytes*6)?);
            }
            primitive["targets"]=json!(targets);
        }
        let mut primitives=Vec::new();
        for (material,raw) in groups{
            // The retained JSON and binary surcharges outlive the private group buffers.
            let extent=crate::native_program::value_bytes(&primitive,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(extent.checked_add(u64::try_from(raw.len())?.checked_mul(2).ok_or("E_LIMIT: GLB index storage")?)
                .and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: GLB partition storage")?)?;
            let mut actual=primitive.clone();
            actual["indices"]=json!(append(&raw,5125,"SCALAR",raw.len()/4,None,None)?);
            if let Some(index)=material{actual["material"]=json!(index);}
            primitives.push(actual);
        }
        b.release(scratch);
        let mesh_index=meshes.len();let mut definition=json!({"name":part["name"],"primitives":primitives});
        if let Some(weights)=geometry_morph_weights{definition["weights"]=weights;}
        meshes.push(definition);
        let mut node=json!({"mesh":mesh_index,"name":part["name"]});
        if let Some(rest)=crate::scene_asset::component_pose::Trs::rest(part)?{
            if part["joints"].as_array().is_some_and(|v|!v.is_empty()){
                return Err("E_CONFLICT: independent object-local rest pose may not compete with owned skinning".into());
            }
            node["translation"]=json!(rest.translation);node["rotation"]=json!(rest.rotation);node["scale"]=json!(rest.scale);
        }
        if let Some(matrix)=part.get("flatNodeMatrix").filter(|v|!v.is_null()){
            let values=native_array(&json!([matrix]),16)?;
            if [values[3],values[7],values[11],values[15]]!=[0.,0.,0.,1.]{return Err("E_TYPE: conventional object node needs an affine matrix".into());}
            node["matrix"]=json!(values);
        }
        if part["joints"].as_array().is_some_and(|rows|!rows.is_empty()){node["skin"]=json!(0);}
        nodes.push(node);
    }
    let mesh_nodes=nodes.len();
    let mut scene=Vec::new();
    if parts.iter().any(|part|!part["parentComponent"].is_null()){
        let scratch=u64::try_from(byte_extent(&[mesh_nodes,512])?)?;
        b.reserve(scratch)?;
        let refs=parts.iter().collect::<Vec<_>>();
        let graph=crate::scene_asset::component_pose::Hierarchy::read(&refs,|n|b.charge(n,c))?
            .ok_or("E_INTERNAL: requested ordinary object hierarchy")?;
        let mut children=vec![Vec::<usize>::new();mesh_nodes];
        for (index,parent) in graph.parents.into_iter().enumerate(){
            b.charge(96,c)?;
            if let Some(parent)=parent{children[parent].push(index);}else{scene.push(index);}
        }
        for (i,descendants) in children.into_iter().enumerate(){
            if !descendants.is_empty(){nodes[i]["children"]=json!(descendants);}
        }
        for (i,part) in parts.iter().enumerate(){
            if (!part["parentComponent"].is_null()||!nodes[i]["children"].is_null())
                && (!nodes[i]["skin"].is_null()||!part["finalWorldDeformation"].is_null()){
                return Err("E_CONFLICT: explicit object hierarchy cannot mix with skin or final-world surface ownership".into());
            }
        }
        b.release(scratch);
    }else{scene.extend(0..mesh_nodes);}
    let mut skins=Vec::new();
    if let Some(skeleton)=mesh["skeleton"].as_array().filter(|rows|!rows.is_empty()){
        let scratch=u64::try_from(byte_extent(&[skeleton.len(),256])?)?;
        b.reserve(scratch)?;
        let mut inverse=Vec::new();
        let mut children=vec![Vec::<usize>::new();skeleton.len()];
        let mut roots=std::collections::VecDeque::new();
        for (index,joint) in skeleton.iter().enumerate(){
            b.charge(96,c)?;
            let matrix=native_array(&json!([joint["inverse_bind"].clone()]),16)?;
            inverse.extend(matrix.iter().flat_map(|v|v.to_le_bytes()));
            if joint["parent"].is_null(){roots.push_back(index);}
            else{
                let parent=joint["parent"].as_u64().map(usize::try_from).transpose()?.filter(|p|*p<skeleton.len()&&*p!=index)
                    .ok_or("E_SCOPE: actual GLB parent palette incidence")?;
                children[parent].push(index);
            }
        }
        let mut reached=0usize;
        while let Some(node)=roots.pop_front(){b.charge(32,c)?;reached+=1;roots.extend(children[node].iter().copied());}
        if reached!=skeleton.len(){return Err("E_TOPOLOGY: actual native rig cycle cannot export".into());}
        let inverse_id=append(&inverse,5126,"MAT4",skeleton.len(),None,None)?;
        for (index,joint)in skeleton.iter().enumerate(){
            let rotation=native_array(&json!([joint["rotation"].clone()]),4)?;let scale=native_array(&json!([joint["scale"].clone()]),3)?;
            native_array(&json!([joint["translation"].clone()]),3)?;
            if (rotation.iter().map(|x|f64::from(*x).powi(2)).sum::<f64>()-1.).abs()>1e-5||scale.iter().any(|x|*x<=0.)||
                (!joint["parent"].is_null()&&!joint["parent"].as_u64().is_some_and(|parent|parent<skeleton.len() as u64&&parent!=index as u64)){
                return Err("E_TYPE: actual rig quaternion/scale/topological hierarchy".into());
            }
            let mut node=json!({"name":joint["name"],"translation":joint["translation"],"rotation":joint["rotation"],"scale":joint["scale"]});
            if !children[index].is_empty(){node["children"]=json!(children[index].iter().map(|i|mesh_nodes+i).collect::<Vec<_>>());}
            nodes.push(node);
        }
        drop((inverse,children,roots));
        b.release(scratch);
        skins.push(json!({"joints":(mesh_nodes..mesh_nodes+skeleton.len()).collect::<Vec<_>>(),"inverseBindMatrices":inverse_id}));
    }
    let mut animations=Vec::new();
    if let Some(timeline)=mesh.get("timeline"){
        let mut samplers=Vec::new();let mut channels=Vec::new();let mut targets=std::collections::BTreeSet::new();
        let ordinary_channels=timeline.get("channels").map(|v|v.as_array().map(Vec::as_slice)
            .ok_or("E_TYPE: retained native animation channels")).transpose()?.unwrap_or(&[]);
        for channel in ordinary_channels{
            let target=channel["target"]["id"].as_str().ok_or("E_TYPE: actual animation target")?;
            let path=channel["path"].as_str().ok_or("E_TYPE: animation target path")?;
            let(node,columns,kind)=match channel["target"]["kind"].as_str(){
                Some("joint")=>{
                    let joints=mesh["skeleton"].as_array().ok_or("E_TYPE: actual animated rig")?;
                    b.charge(u64::try_from(joints.len())?,c)?;
                    let joint=joints.iter().position(|joint|joint["name"].as_str()==Some(target)).ok_or("E_NOT_FOUND: animated joint")?;
                    let(columns,kind)=match path{"rotation"=>(4,"VEC4"),"translation"|"scale"=>(3,"VEC3"),_=>return Err("E_TYPE: native animated joint property".into())};
                    (mesh_nodes+joint,columns,kind)
                },
                Some("component") if crate::scene_asset::component_pose::direct_channel(channel)=>{
                    b.charge(u64::try_from(parts.len())?,c)?;
                    let mut matches=parts.iter().enumerate().filter(|(_,part)|part["name"].as_str()==Some(target));
                    let(index,part)=matches.next().ok_or("E_NOT_FOUND: actual direct animated component")?;
                    if matches.next().is_some()||!part["finalWorldDeformation"].is_null()||!part["flatNodeMatrix"].is_null()||
                        part["joints"].as_array().is_some_and(|v|!v.is_empty()){
                        return Err("E_CONFLICT: direct conventional TRS owns exactly one unskinned ordinary component without a competing matrix or final-world path".into());
                    }
                    if path=="rotation"{(index,4,"VEC4")}else{(index,3,"VEC3")}
                },
                Some("component") if path=="weights"=>{
                    b.charge(u64::try_from(parts.len())?,c)?;
                    let mut matches=parts.iter().enumerate().filter(|(_,part)|part["name"].as_str()==Some(target));
                    let(index,part)=matches.next().ok_or("E_NOT_FOUND: actual animated morph component")?;
                    if matches.next().is_some()||!part["finalWorldDeformation"].is_null(){return Err("E_CONFLICT: explicit morph track must own one actual non-final component".into());}
                    let width=part.get("morphTargets").or_else(||part.get("morph_targets")).and_then(Value::as_array).map(Vec::len)
                        .filter(|n|*n>0).ok_or("E_SCOPE: explicit morph track needs an actual morph basis")?;
                    if meshes[index]["weights"].as_array().is_none_or(|v|v.len()!=width){return Err("E_BINDING: encoded morph target width".into());}
                    (index,width,"SCALAR")
                },
                _=>return Err("E_TYPE: explicit native animation target kind/property".into()),
            };
            b.reserve(96)?;
            if !targets.insert((node,path)){return Err("E_CONFLICT: duplicate native animation target".into());}
            let raw_clock=channel.get("times").unwrap_or(&timeline["times"]);
            let clock_count=raw_clock.as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual animation clock")?.len();
            let interpolation=channel["interpolation"].as_str().ok_or("E_TYPE: explicit native interpolation")?;
            let factor=match interpolation{"LINEAR"|"STEP"=>1,"CUBICSPLINE"=>3,_=>return Err("E_TYPE: GLB interpolation mode".into())};
            let source=channel["samples"].as_array().filter(|v|v.len()==clock_count).ok_or("E_TYPE: actual animation sample clock extent")?;
            let scalars=byte_extent(&[clock_count,columns,factor])?;
            let scratch=u64::try_from(scalars.checked_add(clock_count).and_then(|n|n.checked_mul(8)).ok_or("E_LIMIT: actual animation scalar workset")?)?;
            let binary_bytes=scratch/2;
            b.reserve(scratch.checked_add(binary_bytes).and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: actual timeline retention")?)?;
            let times=glb_times(raw_clock)?;let mut values=Vec::new();values.try_reserve_exact(scalars)?;
            for key in source{b.charge(u64::try_from(columns)?.checked_mul(factor as u64).ok_or("E_LIMIT: actual channel decode work")?,c)?;
                let vectors=if factor==3{key.as_array().filter(|triplet|triplet.len()==3).ok_or("E_TYPE: native cubic in/value/out triplet")?.as_slice()}
                    else{std::slice::from_ref(key)};
                for vector in vectors{let row=vector.as_array().filter(|r|r.len()==columns).ok_or("E_TYPE: native animation row")?;
                    for scalar in row{let value=number(scalar)?;if value.abs()>f32::MAX as f64{return Err("E_RANGE: native animation f32".into());}values.push(value as f32);}}
            }
            if values.len()!=scalars{return Err("E_TYPE: actual animation sample clock extent".into());}
            for key in values.chunks_exact(columns*factor){let row=&key[if factor==3{columns}else{0}..if factor==3{columns*2}else{columns}];
                if path=="rotation"&&(row.iter().map(|x|f64::from(*x).powi(2)).sum::<f64>()-1.).abs()>1e-5{return Err("E_TYPE: actual animated unit quaternion".into());}
                if path=="scale"&&channel["target"]["kind"]=="joint"&&row.iter().any(|x|*x<=0.){
                    return Err("E_TYPE: actual animated positive joint scale".into());}}
            if path=="scale"&&channel["target"]["kind"]=="component"{
                let time_memory=u64::try_from(times.len())?.checked_mul(8).ok_or("E_LIMIT: exact conventional scale clock workspace")?;
                b.reserve(time_memory)?;
                let numeric=times.iter().copied().map(f64::from).collect::<Vec<_>>();
                let scale_work=std::cell::Cell::new(0u64);let scale_limit=b.max_work.saturating_sub(b.work);
                let admission=crate::scene_asset::component_pose::admit_scale(&numeric,&values,interpolation,&|work|{
                    if c.load(std::sync::atomic::Ordering::Relaxed){return Err("E_CANCELLED: conventional object scale proof".into());}
                    // Arithmetic admission is charged once below using the same proven budget units.
                    let previous=scale_work.get();
                    let next=previous.checked_add(work).filter(|n|*n<=scale_limit).ok_or("E_RESOURCE_EXHAUSTED: conventional object scale proof work")?;
                    scale_work.set(next);Ok(())
                });
                drop(numeric);b.release(time_memory);
                b.charge(scale_work.get(),c)?;admission?;
            }
            b.charge(u64::try_from(values.len())?,c)?;
            let clock=append(&times.iter().flat_map(|value|value.to_le_bytes()).collect::<Vec<_>>(),5126,"SCALAR",times.len(),Some(json!([times[0]])),Some(json!([times[times.len()-1]])))?;
            let output_count=if path=="weights"{values.len()}else{times.len()*factor};
            let samples=append(&values.iter().flat_map(|value|value.to_le_bytes()).collect::<Vec<_>>(),5126,kind,output_count,None,None)?;
            let sampler=samplers.len();samplers.push(json!({"input":clock,"output":samples,"interpolation":interpolation}));channels.push(json!({"sampler":sampler,"target":{"node":node,"path":path}}));
            drop(values);drop(times);b.release(scratch);
        }
        for(index,part)in parts.iter().enumerate(){if let Some(frames)=part.pointer("/finalWorldDeformation/positions").and_then(Value::as_array){
            let times=glb_times(&timeline["times"])?;if times.len()!=frames.len(){return Err("E_TYPE: cloth exact clock/frame extent".into());}
            let cubic=part.pointer("/finalWorldDeformation/velocities").is_some();
            let gltf_interpolation=match (cubic,part.pointer("/finalWorldDeformation/interpolation").and_then(Value::as_str)){
                (true,None|Some("CUBICSPLINE"))=>"CUBICSPLINE",
                (false,None|Some("LINEAR"))=>"LINEAR",
                (false,Some("STEP"))=>"STEP",
                _=>return Err("E_BINDING: final world morph interpolation does not match the retained derivatives".into()),
            };
            let after=world_outgoing_rates(part,frames.len())?;
            if after.is_some()&&!cubic{return Err("E_TYPE: outgoing surface morph rates require cubic interpolation".into());}
            let core_basis=frames.len().checked_mul(if cubic{2}else{1}).ok_or("E_LIMIT: morph basis width")?;
            let basis=core_basis.checked_add(after.into_iter().flatten().filter(|v|!v.is_null()).count())
                .ok_or("E_LIMIT: separate outgoing morph basis width")?;
            let mut next_extra=core_basis;
            let slots=if cubic{3}else{1};
            let derivative_scales=if cubic{part.pointer("/finalWorldDeformation/derivativeClockScales")
                .and_then(Value::as_array).filter(|v|v.len()+1==frames.len())}else{None};
            if cubic&&derivative_scales.is_none(){return Err("E_TYPE: actual native-to-GLB derivative clock scales".into());}
            let weight_count=byte_extent(&[frames.len(),basis,slots])?;
            let bytes=byte_extent(&[weight_count,8])?;
            b.reserve(u64::try_from(bytes)?)?;b.charge(u64::try_from(weight_count)?,c)?;
            let mut weights=Vec::<u8>::new();weights.try_reserve_exact(weight_count.checked_mul(4).ok_or("E_LIMIT: morph sample bytes")?)?;
            for frame in 0..frames.len(){for slot in 0..slots{
                b.charge(u64::try_from(basis)?,c)?;
                let derivative=cubic&&slot!=1;
                let coefficient=if derivative&&slot==2&&after.is_some_and(|v|!v[frame].is_null()){
                    let extra=next_extra;next_extra+=1;extra
                }else if derivative{frames.len()+frame}else{frame};
                let scale_index=if derivative&&slot==0&&frame>0{Some(frame-1)}
                    else if derivative&&slot==2&&frame+1<frames.len(){Some(frame)}else{None};
                let amplitude=if let Some(index)=scale_index{number(&derivative_scales.ok_or("E_CLOCK: known derivative frame clock")?[index])? as f32}else{1.};
                if !amplitude.is_finite()||amplitude<=0.{return Err("E_CLOCK: positive projected surface derivative clock".into());}
                for target in 0..basis{weights.extend_from_slice(&(if target==coefficient{amplitude}else{0.}).to_le_bytes());}
            }}
            let clock=append(&times.iter().flat_map(|value|value.to_le_bytes()).collect::<Vec<_>>(),5126,"SCALAR",times.len(),Some(json!([times[0]])),Some(json!([times[times.len()-1]])))?;
            let samples=append(&weights,5126,"SCALAR",weight_count,None,None)?;
            drop(weights);b.release(u64::try_from(bytes/2)?);
            meshes[index]["weights"]=json!((0..basis).map(|i|if i==0{1.}else{0.}).collect::<Vec<_>>());
            let sampler=samplers.len();samplers.push(json!({"input":clock,"output":samples,"interpolation":gltf_interpolation}));channels.push(json!({"sampler":sampler,"target":{"node":index,"path":"weights"}}));
        }}
        if !channels.is_empty(){animations.push(json!({"name":"Native construction","samplers":samplers,"channels":channels,
            "extras":{"nativeClock":timeline["times"],"duration":timeline["duration"],"sourcePins":timeline["sourcePins"]}}));}
    }
    drop(append);
    let mut materials=mesh.get("materials").cloned().unwrap_or(json!([]));let mut images=Vec::new();
    let mut textures=mesh.pointer("/sourceGltf/document/textures").and_then(Value::as_array).cloned().unwrap_or_default();
    let mut conventional_samplers=mesh.pointer("/sourceGltf/document/samplers").and_then(Value::as_array).cloned().unwrap_or_default();
    let mut authored_texture_transform=false;
    if let Some(source_images)=mesh.pointer("/sourceGltf/images").and_then(Value::as_array){
        for(index,image)in source_images.iter().enumerate(){
            if image["index"].as_u64()!=Some(index as u64)||image["state"]!="materialized"{return Err("E_UNAVAILABLE: original material image is not independently materialized".into());}
            let values=image.pointer("/bytes/nativeBytes").and_then(Value::as_array).ok_or("E_TYPE: true original embedded image bytes")?;
            b.reserve(u64::try_from(values.len())?)?;b.charge(u64::try_from(values.len())?,c)?;
            let encoded=values.iter().map(|value|u8::try_from(value.as_u64().ok_or("E_TYPE: original image octet")?).map_err(Into::into)).collect::<Result<Vec<_>>>()?;
            if image["sha256"].as_str()!=Some(format!("{:x}",Sha256::digest(&encoded)).as_str()){return Err("E_HASH: actual original embedded material image".into());}
            let mime=image["mime"].as_str().ok_or("E_TYPE: actual material image MIME")?;
            if !matches!(mime,"image/png"|"image/jpeg"|"image/webp"|"image/ktx2"){return Err("E_TYPE: material image requires its actual conventional extension declaration".into());}
            padded(&mut binary,0);let view=views.len();views.push(json!({"buffer":0,"byteOffset":binary.len(),"byteLength":encoded.len()}));binary.extend(encoded);
            images.push(json!({"bufferView":view,"mimeType":mime}));
        }
    }
    for material in materials.as_array_mut().ok_or("E_TYPE: actual material array")?{
        let flat_native=material.as_object_mut().ok_or("E_TYPE: actual material record")?.remove("nativeTexture");
        if let Some(texture)=flat_native{material["pbrMetallicRoughness"]["baseColorTexture"]=texture;}
        for (field,parent,strength_key) in [("normalTexture","",Some("scale")),("occlusionTexture","",Some("strength")),
            ("metallicRoughnessTexture","/pbrMetallicRoughness",None),("emissiveTexture","",None),
            ("baseColorTexture","/pbrMetallicRoughness",None),
            ("specularTexture","/extensions/KHR_materials_specular",None),
            ("specularColorTexture","/extensions/KHR_materials_specular",None),
            ("clearcoatTexture","/extensions/KHR_materials_clearcoat",None),
            ("clearcoatRoughnessTexture","/extensions/KHR_materials_clearcoat",None),
            ("clearcoatNormalTexture","/extensions/KHR_materials_clearcoat",Some("scale"))]{
            let Some(target)=material.pointer_mut(parent)else{continue;};
            let Some(texture)=target.get(field).filter(|v|v["index"].is_null())else{continue;};
            if !texture["shape"].is_array()&&!texture["rgba"].is_array()&&!texture.is_array(){
                return Err(mechanical_glb::Unavailable("an authored native material texture has no admitted inline pixels for the portable asset").into());
            }
            let (mut info,sampler)=crate::scene_asset::portable_native_texture_parameters(texture)?;
            authored_texture_transform|=info.get("extensions").is_some();
            if let Some(key)=strength_key{
                let strength=if let Some(strength)=texture.get("strength"){number(strength)?}
                    else if matches!(field,"normalTexture"|"clearcoatNormalTexture")&&texture["scale"].is_number(){number(&texture["scale"])?}else{1.};
                if strength.abs()>f64::from(f32::MAX)||field=="occlusionTexture"&&!(0.0..=1.0).contains(&strength){
                    return Err("E_TYPE: actual portable signed normal gain or bounded occlusion strength".into());
                }
                info[key]=json!(strength);
            }
            let sampler_index=conventional_samplers.len();
            conventional_samplers.push(sampler);
            let baseline=b.live_bytes;
            let encoded=b.with_live_scope(|b|->Result<_>{
                let (rgba,width,height)=owned_material_texture(texture,b,c)?;
                let count=u64::try_from(rgba.len())?;
                let estimate=count.checked_mul(8).and_then(|v|v.checked_add(65536)).ok_or("E_LIMIT: actual authored PNG codec workspace")?;
                b.reserve(estimate)?;b.charge(count.checked_mul(12).ok_or("E_LIMIT: native portable map encoding work")?,c)?;
                let encoded=png(&rgba,width,height)?;
                let observation=image::load_from_memory_with_format(&encoded,image::ImageFormat::Png)?.to_rgba8();
                if observation.dimensions()!=(u32::try_from(width)?,u32::try_from(height)?)||observation.as_raw()!=&rgba{
                    return Err("E_EXPORT: independently reopened native map pixels changed".into());
                }
                Ok(encoded)
            })?;
            let capacity_before=binary.capacity();
            let append=encoded.len().checked_add(3).ok_or("E_LIMIT: authored embedded map extent")?;
            let possible_reallocation=if capacity_before.saturating_sub(binary.len())<append{
                binary.len().checked_add(append).ok_or("E_LIMIT: actual appended GLB buffer capacity")?
            }else{0};
            let amount=u64::try_from(encoded.capacity().checked_add(possible_reallocation).ok_or("E_LIMIT: authored embedded map encoded owners")?)?
                .checked_add(8192).ok_or("E_LIMIT: actual portable material map retention")?;
            b.reserve(amount)?;
            binary.try_reserve_exact(append)?;padded(&mut binary,0);let view=views.len();
            let offset=binary.len();
            views.push(json!({"buffer":0,"byteOffset":offset,"byteLength":encoded.len()}));
            binary.extend_from_slice(&encoded);
            if binary.get(offset..)!=Some(encoded.as_slice()){
                return Err("E_EXPORT: independently inspected encoded texture range changed".into());
            }
            let image=images.len();images.push(json!({"bufferView":view,"mimeType":"image/png"}));
            let index=textures.len();textures.push(json!({"source":image,"sampler":sampler_index}));
            info["index"]=json!(index);
            target[field]=info;
            let retained=u64::try_from(binary.capacity().saturating_sub(capacity_before))?.checked_add(8192)
                .ok_or("E_LIMIT: appended authored map extent")?;
            drop(encoded);b.live_bytes=baseline.checked_add(retained).ok_or("E_LIMIT: appended authored map accounting")?;
        }
    }padded(&mut binary,0);
    if let Some(skeleton)=mesh["skeleton"].as_array(){scene.extend(skeleton.iter().enumerate().filter(|(_,joint)|joint["parent"].is_null()).map(|(i,_)|mesh_nodes+i));}
    let mut document=json!({"asset":{"version":"2.0","generator":"Asterion native owned output"},"scene":0,"scenes":[{"nodes":scene}],
        "nodes":nodes,"meshes":meshes,"skins":skins,"materials":materials,"images":images,"textures":textures,"animations":animations,
        "buffers":[{"byteLength":binary.len()}],"bufferViews":views,"accessors":accessors});
    for key in ["samplers","extensionsUsed","extensionsRequired"]{
        if let Some(value)=mesh.pointer(&format!("/sourceGltf/document/{key}")){document[key]=value.clone();}
    }
    if !conventional_samplers.is_empty(){document["samplers"]=Value::Array(conventional_samplers);}
    let mut extensions=document["extensionsUsed"].as_array().cloned().unwrap_or_default();
    if authored_texture_transform&&!extensions.iter().any(|v|v=="KHR_texture_transform"){extensions.push(json!("KHR_texture_transform"));}
    for material in document["materials"].as_array().into_iter().flatten(){
        if let Some(map)=material["extensions"].as_object(){
            for name in map.keys(){if !extensions.iter().any(|v|v.as_str()==Some(name.as_str())){extensions.push(json!(name));}}
        }
    }
    if !extensions.is_empty(){document["extensionsUsed"]=Value::Array(extensions);}
    // Original extension/native data is retained as explicit editable extras;
    // normative glTF material/rig arrays remain ordinary independent data.
    if let Some(extras)=mesh.get("extras"){document["extras"]=extras.clone();}
    stereo_roles::stamp(&mut document,&binary,b,c)?;
    for key in ["skins","materials","images","textures","animations"]{if document[key].as_array().is_some_and(|values|values.is_empty()){document.as_object_mut().ok_or("E_TYPE: GLB document")?.remove(key);}}
    let mut text=serde_json::to_vec(&document)?;padded(&mut text,b' ');
    let length=12usize.checked_add(8+text.len()).and_then(|n|n.checked_add(8+binary.len())).ok_or("E_LIMIT: GLB extent")?;
    let mut out=b"glTF".to_vec();out.extend_from_slice(&2u32.to_le_bytes());out.extend_from_slice(&u32::try_from(length)?.to_le_bytes());
    out.extend_from_slice(&u32::try_from(text.len())?.to_le_bytes());out.extend_from_slice(&0x4e4f534au32.to_le_bytes());out.extend(text);
    out.extend_from_slice(&u32::try_from(binary.len())?.to_le_bytes());out.extend_from_slice(&0x004e4942u32.to_le_bytes());out.extend(binary);
    let timeline=&original["timeline"];
    let lights=&original["explicitNativeViewLighting"];
    let camera=&original["explicitNativeViewCamera"];
    let material_track=!timeline["materialChannels"].is_null();
    let timed_lights=timed_light_glb::requested(lights);
    let moving_camera=!camera["dolly"].is_null();
    let core_curves=timeline["channels"].as_array().is_some_and(|v|!v.is_empty())||
        timeline["cloth"].as_array().is_some_and(|v|!v.is_empty());
    let ordinary_clock=timeline["times"].as_array().is_some_and(|keys|keys.len()>=2&&keys.iter().all(|v|v.is_object()));
    let ordinary=original["components"].is_array()&&!mechanical&&
        if core_curves{ordinary_clock}else{material_track||!camera["camera"].is_null()||!lights.is_null()||
            original["components"].as_array().is_some_and(|v|v.iter().any(|p|!p["parentComponent"].is_null()))};
    let mut observation=if mechanical{mechanical_glb::verify_binary(original,&out,b,c)?}
        else if ordinary{mechanical_glb::observe_ordinary_scene_bytes(original,&out,b,c)?}
        else{mechanical_glb::observe_authored_cubic_bytes(original,&out,b,c)?};
    let actual_animated_core=mechanical||observation["actualCoreAnimationObserved"]==true;
    let verified_appearance_only=ordinary&&!core_curves&&ordinary_clock&&observation["materialRecordObservation"].is_object();
    if (material_track||timed_lights||moving_camera)&&!actual_animated_core&&!verified_appearance_only{
        return Err(mechanical_glb::Unavailable("timed view/material extensions need an independently reopened base and exact native primary clock").into());
    }
    if verified_appearance_only&&(material_track||timed_lights||moving_camera){
        observation["appearanceOnlyTimeline"]=json!(true);
    }
    if material_track{
        let base_bytes=u64::try_from(out.capacity())?;b.reserve(base_bytes)?;
        let next=material_glb::extend(original,&out,harmonic_policy,b,c);
        drop(out);b.release(base_bytes);
        let (bytes,material)=next?;out=bytes;
        observation["materialFactorCurveObservation"]=material;
    }
    if !lights.is_null(){
        let held=u64::try_from(out.capacity())?;b.reserve(held)?;
        let result=direct_light_glb::extend(lights,&out,b,c);
        drop(out);b.release(held);
        let (bytes,lighting)=result?;out=bytes;
        observation["directLightFieldObservation"]=lighting;
        if timed_lights{
            let held=u64::try_from(out.capacity())?;b.reserve(held)?;
            let result=timed_light_glb::extend(lights,timeline,&out,b,c);
            drop(out);b.release(held);
            let (bytes,proof)=result?;out=bytes;
            observation["directLightCurveObservation"]=proof;
        }
    }
    if !camera["camera"].is_null(){
        let held=u64::try_from(out.capacity())?;b.reserve(held)?;
        let result=view_camera_glb::extend(camera,timeline,&out,b,c);
        drop(out);b.release(held);
        let (bytes,camera)=result?;out=bytes;
        observation["productionCameraObservation"]=camera;
    }
    Ok((out,observation))
}

/// Fixed-extent native 2D correction. The source is an exact oriented
/// projection of the original, not the resampled/8-bit inference tensor.
/// The ordinary operation and retained-tile operation share the conventional
/// ICC transform; unprotected candidate paint is interpreted in sRGB when a
/// source profile is present, and encoded back into that original profile.
fn exact_still_correction(program:&Value,input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    use crate::owned_video::image_color;
    let base=&input["sourcePixels"];
    let sh=shape(base)?;
    if sh.len()!=4||sh[0]!=1||sh[1]!=4||base["sampleFormat"]!="uint16-expanded-rgba"{
        return Err("E_TYPE: actual exact oriented original RGBA samples".into());
    }
    let(h,w)=(sh[2],sh[3]);let n=byte_extent(&[h,w])?;
    if n==0||n>integer(program,"maximumPixels")?{return Err("E_RESOURCE_EXHAUSTED: exact fixed-extent correction pixels".into());}
    let metadata=&input["sourceMetadata"];
    if metadata["width"].as_u64()!=Some(w as u64)||metadata["height"].as_u64()!=Some(h as u64)||
        metadata["presentationOrientationApplied"]!=true||metadata["otherColorMetadata"]!=false{
        return Err("E_CAPABILITY: exact correction requires admitted complete oriented source and color authority".into());
    }
    let source_depth=integer(metadata,"sourceBitDepth")?;
    if !matches!(source_depth,1|2|4|8|16){return Err("E_TYPE: actual source code precision".into());}
    let depth=if source_depth==16{16usize}else{8usize};
    let source_count=byte_extent(&[4,n])?;
    let codes=base["values"].as_array().filter(|v|v.len()==source_count).ok_or("E_TYPE: complete exact original codes")?;
    let paint=&input["pixels"];let ps=shape(paint)?;
    if ps.len()!=4||ps[0]!=1||!matches!(ps[1],3|4)||ps[2]!=h||ps[3]!=w{return Err("E_TYPE: actual correction candidate extent".into());}
    let paint_count=byte_extent(&[ps[1],n])?;
    let values=paint["values"].as_array().filter(|v|v.len()==paint_count).ok_or("E_TYPE: complete correction candidate")?;
    let mask=input["editable"].as_array().filter(|v|v.len()==n).ok_or("E_TYPE: exact native binary edit mask")?;
    let preserve_alpha=match input.get("preserveSourceAlpha"){
        None=>false,Some(value)=>value.as_bool().ok_or("E_TYPE: fixed correction preserveSourceAlpha must be boolean")?,
    };
    let fixes_alpha=preserve_alpha||ps[1]==3;
    let digest=input["sourceSha256"].as_str().filter(|v|v.len()==64&&v.bytes().all(|v|v.is_ascii_hexdigit())).ok_or("E_TYPE: actual source digest")?;
    let intent=if metadata["srgbIntent"].is_null(){None}else{
        let v=u8::try_from(integer(metadata,"srgbIntent")?)?;if v>3{return Err("E_TYPE: actual sRGB intent".into());}Some(v)
    };
    let before=b.live_bytes;
    let result=(||->Result<Value>{
        let profile=if metadata["iccProfile"].is_null(){None}else{
            if intent.is_some(){return Err("E_CONFLICT: actual source profile and sRGB authority".into());}
            b.reserve(image_color::PROFILE_WORKSPACE)?;
            let raw=image_color::descriptor_bytes(&metadata["iccProfile"])?;
            if metadata["iccProfileSha256"]!=metadata["iccProfile"]["sha256"]{return Err("E_INTEGRITY: exact correction source profile digest".into());}
            b.charge((raw.len()as u64).checked_mul(64).and_then(|v|v.checked_add(1<<20)).ok_or("E_LIMIT: correction ICC initialization")?,c)?;
            let transform=image_color::ColorTransform::new(&raw)?;
            Some((raw,transform))
        };
        let png_color=if metadata["pngColor"].is_null(){None}else{
            if profile.is_some()||intent.is_some(){return Err("E_CONFLICT: explicit original PNG color authority".into());}
            let color=image_color::PngColor::from_descriptor(&metadata["pngColor"])?;
            if metadata["pngColorSha256"]!=color.digest(){return Err("E_INTEGRITY: original PNG color digest".into());}
            b.charge(4096,c)?;Some((color,image_color::ColorTransform::new_png(color)?))
        };
        let row=byte_extent(&[w,4,depth/8])?;
        let uncompressed=byte_extent(&[row.checked_add(1).ok_or("E_LIMIT: fixed correction scanline")?,h])?;
        // Reserve conventional compression, row, encoded bytes, and the
        // portable result's native byte projection before writing any output.
        let compressed_cap=uncompressed.checked_add(uncompressed/8).and_then(|v|v.checked_add(65536)).ok_or("E_LIMIT: fixed correction PNG bound")?;
        let profile_cap=profile.as_ref().map_or(0,|(raw,_)|raw.len()+65536);
        let output_cap=compressed_cap.checked_add(profile_cap).and_then(|v|v.checked_add(4096)).ok_or("E_LIMIT: fixed correction PNG extent")?;
        let grant=u64::try_from(output_cap)?.checked_mul(72).and_then(|v|v.checked_add(row as u64)).and_then(|v|v.checked_add(1<<20)).ok_or("E_LIMIT: fixed correction serialization")?;
        b.reserve(grant)?;
        let mut compressor=flate2::write::ZlibEncoder::new(Vec::new(),flate2::Compression::new(6));
        let mut scanline=Vec::new();scanline.try_reserve_exact(row+1)?;
        let mut preserved=0usize;let mut selected=0usize;let mut alpha_changed=0usize;
        for y in 0..h{
            scanline.clear();scanline.push(0);
            for x in 0..w{
                let p=y*w+x;b.charge(40,c)?;
                let requested=mask[p].as_bool().ok_or("E_TYPE: exact Boolean edit mask")?;
                let source_code=|channel:usize|->Result<u16>{
                    Ok(u16::try_from(codes[channel*n+p].as_u64().ok_or("E_TYPE: exact original unsigned sample")?)?)
                };
                // RGB cannot invent opacity. RGBA also preserves the exact
                // original alpha and hidden RGB under the signed choice.
                let original_alpha=source_code(3)?;
                let editable=requested&&(!fixes_alpha||original_alpha!=0);
                let mut out=[0u16;4];
                if editable{
                    selected+=1;
                    let mut rgba=[1.;4];
                    for k in 0..ps[1]{let v=number(&values[k*n+p])?;if !(-1.0..=1.0).contains(&v){return Err("E_RANGE: signed-unit candidate paint".into());}rgba[k]=(v+1.)*0.5;}
                    if let Some(transform)=profile.as_ref().map(|(_,t)|t).or_else(||png_color.as_ref().map(|(_,t)|t)){
                        b.charge(1024,c)?;
                        let rgb=transform.source([image_color::linear_srgb(rgba[0]),image_color::linear_srgb(rgba[1]),image_color::linear_srgb(rgba[2])])?;
                        rgba[..3].copy_from_slice(&rgb);
                    }
                    out=rgba.map(|v|(v.clamp(0.,1.)*65535.).round()as u16);
                    if fixes_alpha{out[3]=original_alpha;}
                }else{
                    preserved+=1;
                    for k in 0..4{out[k]=source_code(k)?;}
                }
                if out[3]!=original_alpha{alpha_changed+=1;}
                for (channel,v) in out.into_iter().enumerate(){
                    if depth==8{
                        if (!editable||channel==3&&fixes_alpha)&&v%257!=0{return Err("E_PRECISION: source sample is not exactly representable in PNG8".into());}
                        scanline.push(((u32::from(v)+128)/257)as u8);
                    }else{scanline.extend_from_slice(&v.to_be_bytes());}
                }
            }
            b.charge(u64::try_from(scanline.len())?.checked_mul(16).ok_or("E_LIMIT: correction compression work")?,c)?;
            compressor.write_all(&scanline)?;
        }
        if selected==0{return Err("E_SCOPE: actual correction has no editable pixels".into());}
        let compressed=compressor.finish()?;
        if compressed.len()>compressed_cap{return Err("E_RESOURCE_EXHAUSTED: actual fixed correction compressed extent".into());}
        let mut bytes=Vec::new();bytes.try_reserve_exact(output_cap)?;
        bytes.extend_from_slice(b"\x89PNG\r\n\x1a\n");
        let mut header=png_header(w,h)?;header[8]=depth as u8;png_chunk(&mut bytes,b"IHDR",&header)?;
        if let Some((raw,_))=&profile{
            b.charge((raw.len()as u64).checked_mul(32).ok_or("E_LIMIT: ICC output work")?,c)?;
            png_chunk(&mut bytes,b"iCCP",&image_color::png_chunk_data(raw)?)?;
        }else if let Some((color,_))=&png_color{let(gamma,chrm)=color.chunks();png_chunk(&mut bytes,b"gAMA",&gamma)?;png_chunk(&mut bytes,b"cHRM",&chrm)?;}
        else if let Some(intent)=intent{png_chunk(&mut bytes,b"sRGB",&[intent])?;}
        for block in compressed.chunks(65536){b.charge((block.len()as u64)*9+32,c)?;png_chunk(&mut bytes,b"IDAT",block)?;}
        png_chunk(&mut bytes,b"IEND",&[])?;
        if bytes.len()>output_cap{return Err("E_RESOURCE_EXHAUSTED: actual fixed correction output extent".into());}
        let hash=format!("{:x}",Sha256::digest(&bytes));
        let mut result=json!({"bytes":{"nativeBytes":bytes},"mime":"image/png","sha256":hash,"format":"png",
            "metadata":{"sourceSha256":digest,"extent":[w,h],"bitDepth":depth,"sourceBitDepth":source_depth,
                "srgbIntent":intent,"iccProfileSha256":metadata["iccProfileSha256"],"pngColorSha256":metadata["pngColorSha256"],"protectedSourceCodesWrittenDirectly":true,
                "protectedOrUnaffectedPixels":preserved,"selectedPixels":selected,"candidateChannels":ps[1],
                "sourceAlphaPreservedForRgbOnlyCandidate":ps[1]==3,"independentOriginalComparison":"pending"}});
        if input.get("preserveSourceAlpha").is_some(){
            result["metadata"]["preserveSourceAlphaRequested"]=json!(preserve_alpha);
            result["metadata"]["preservesSourceAlpha"]=json!(alpha_changed==0);
            result["metadata"]["changedAlphaPixels"]=json!(alpha_changed);
        }
        Ok(result)
    })();
    // The returned portable output remains admitted by the enclosing kernel.
    if result.is_err(){b.release(b.live_bytes.checked_sub(before).ok_or("E_INVARIANT: fixed correction budget")?);}
    result
}

fn native_optical_export_limit(input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let material_rows=input["materials"].as_array().into_iter().flatten();
    let named_components=input["components"].as_array().into_iter().flatten().map(|p|&p["material"]);
    let parts=input["parts"].as_array().into_iter().flatten().map(|p|&p["material"]);
    let mut transmits=false;let mut reflects=false;let mut mirror=false;let mut rough_conductor=false;let mut absorbs_volume=false;let mut dielectric_slabs=false;let mut scatters=false;
    for material in material_rows.chain(named_components).chain(parts).chain(std::iter::once(&input["material"])){
        b.charge(48,c)?;
        transmits|=!material["nativeRayTransmission"].is_null();
        reflects|=!material["nativeDiffuseReflectance"].is_null();
        mirror|=!material["nativeMirrorReflectance"].is_null();
        rough_conductor|=!material["nativeRoughConductorReflectance"].is_null();
        absorbs_volume|=!material["nativeVolumeAbsorption"].is_null();
        scatters|=material["nativeVolumeAbsorption"]["schema"]=="asterion.native-homogeneous-participating-medium/1";
        dielectric_slabs|=!material["nativeDielectricSlabTransmission"].is_null();
    }
    let view=&input["explicitNativeViewLighting"]["directionalShadow"];
    let sampled_environment=!view["diffuseEnvironment"].is_null();
    let area=view["includeEmissiveSurfaces"]==true;
    let bounce=view["diffuseReflectionSamples"].as_u64().is_some_and(|v|v>0);
    if !transmits&&!reflects&&!mirror&&!rough_conductor&&!absorbs_volume&&!dielectric_slabs&&view.is_null(){return Ok(Value::Null);}
    b.reserve(2048)?;
    Ok(json!({"nativeRGBInterfaceLawDeclared":transmits,"nativeDiffuseReflectorDeclared":reflects,
        "nativeRoughConductorDeclared":rough_conductor,"nativeVolumeAbsorptionDeclared":absorbs_volume,
        "nativeParticipatingMediumDeclared":scatters,"nativeSingleScatteringSamplesPerChord":view["volumeAbsorption"]["singleScatteringSamplesPerChord"],
        "nativeParallelDielectricSlabDeclared":dielectric_slabs,"nativeRoughReflectionSamples":view["roughReflectionSamples"],
        "nativeIdealMirrorDeclared":mirror,"nativeIdealMirrorTransportRequested":view["allowIdealMirrorTransport"]==true,
        "nativeMaximumMirrorBounces":(view["allowIdealMirrorTransport"]==true).then_some(view["maximumMirrorBounces"].as_u64().unwrap_or(1)),
        "nativeDirectionalVisibilityRequested":!view.is_null(),"nativeDiffuseEnvironmentRequested":sampled_environment,
        "nativeAreaEmissionTransportRequested":area,"nativeReflectedLightRequested":bounce,
        "nativeMaximumDiffuseBounces":bounce.then_some(view["maximumDiffuseBounces"].as_u64().unwrap_or(1)),
        "representedByOrdinaryGlb":false,"scope":"native light-transport declarations only; conventional geometry can remain independently editable"}))
}
/// A codec program is immutable owned content: schema, exact format profile,
/// input port names, tensor layouts, time units and quantization policy.
pub fn encode(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if program["schema"]!="asterion.codec/1"{return Err("E_TYPE: owned codec declaration".into());}
    let format=program["format"].as_str().ok_or("E_TYPE: codec format")?;let port=program["input"].as_str().ok_or("E_TYPE: codec input port")?;
    let input=inputs.get(port).ok_or("E_TYPE: codec actual input")?;
    if format=="png"&&program["layout"]=="native-exact-correction"{return exact_still_correction(program,input,b,c);}
    let plays=if let Some(role)=program.get("playCountInput"){
        if !matches!(format,"apng"|"gif"){return Err("E_TYPE: conventional format has no native loop-count control".into());}
        let role=role.as_str().ok_or("E_TYPE: actual playback count role")?;
        inputs[role].as_u64().ok_or("E_TYPE: actual nonnegative animation play count")?
    }else{program["plays"].as_u64().unwrap_or(0)};
    if format=="gif"{
        let(frames,width,height)=pixels(program,input,b,c)?;
        let (bytes,mut metadata)=if program.get("playCountInput").is_some(){
            let temporary=crate::native_program::value_bytes(program,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(temporary)?;
            let mut effective=program.clone();effective["plays"]=json!(plays);
            let result=crate::owned_gif::encode(&frames,width,height,&inputs["durations"],&effective,b,c);
            drop(effective);b.release(temporary);result?
        }else{crate::owned_gif::encode(&frames,width,height,&inputs["durations"],program,b,c)?};
        metadata["independentObservation"]=crate::owned_video::verify_gif_export(&bytes,&frames,width,height,
            &inputs["durations"],&program["gifPolicy"],plays,b,c)?;
        metadata["independentAppearanceAndClockAcceptance"]=json!("decoded-policy-bounds-observed; artistic-acceptance-deferred");
        b.release(u64::try_from(byte_extent(&[frames.len(),width,height,4])?)?);
        b.charge(u64::try_from(bytes.len())?,c)?;
        let hash=format!("{:x}",Sha256::digest(&bytes));
        return Ok(json!({"bytes":{"nativeBytes":bytes},"mime":"image/gif","sha256":hash,"format":"gif","metadata":metadata}));
    }
    let finite_glb=program["optionalObservedFiniteExport"]==true;
    if format=="glb"&&(program["optionalMechanicalExport"]==true||finite_glb){
        let timeline=&input["timeline"];
        if finite_glb{
            let channels=timeline["channels"].as_array().filter(|rows|!rows.is_empty())
                .ok_or("E_TYPE: finite GLB needs original native rotation, translation or component scale lanes")?;
            if !timeline["coordinatePath"].is_null()||timeline["periodic"]!=false||
                !timeline["cloth"].as_array().is_some_and(Vec::is_empty)||
                timeline["sourcePins"].as_array().is_none_or(|pins|pins.len()!=channels.len()){
                return Err("E_TYPE: finite GLB requires its own one-shot observed native source and no substituted dynamics".into());
            }
            for channel in channels{
                b.charge(128,c)?;
                if channel["interpolation"]!="LINEAR"||!matches!((channel["target"]["kind"].as_str(),channel["path"].as_str()),
                    (Some("joint"),Some("rotation"))|(Some("component"),Some("rotation"|"translation"|"scale"))){
                    return Err("E_TYPE: actual finite observed GLB target kind or interpolation".into());
                }
            }
        }else if !timeline["coordinatePath"].is_object(){
            return Err("E_TYPE: optional mechanical GLB requires its native coordinate trajectory".into());
        }
        let result=b.with_live_scope(|b|->Result<Value>{
            if finite_glb{
                // An ordinary glTF key is binary32. Check the original
                // rational source BEFORE producing a candidate, not by
                // forgiving a changed decoded clock in the observer.
                // Exact native motion remains available when this optional
                // alternate cannot honestly represent its timing.
                for channel in timeline["channels"].as_array().ok_or("E_TYPE: finite channels")?{
                    let own=channel.get("times");
                    if own.is_some()&&(channel["clock"]["timeUnit"]!="s"||channel["clock"]["encoding"]!="rational"){
                        return Err("E_CLOCK: finite source clock override needs rational seconds".into());
                    }
                    let source=own.unwrap_or(&timeline["times"]);
                    let keys=source.as_array().filter(|rows|!rows.is_empty()).ok_or("E_CLOCK: actual finite source keys")?;
                    let exact=b.with_live_scope(|b|->Result<bool>{
                        b.reserve(u64::try_from(byte_extent(&[keys.len(),4])?)?)?;
                        let times=match glb_times(source){
                            Ok(times)=>times,
                            Err(error) if error.to_string().contains("native clock loses ordering in the conventional GLB float clock")=>return Ok(false),
                            Err(error)=>return Err(error),
                        };
                        for (key,time) in keys.iter().zip(times){
                            if !mechanical_glb::exact_clock_key(key,time,b,c)?{return Ok(false);}
                        }
                        Ok(true)
                    })?;
                    if !exact{
                        return Ok(json!({"state":"unavailable","status":{"reason":"finite observed source clock is not exactly representable in ordinary binary32 GLB keys","nativeRationalSourceRetained":true},"artifact":null}));
                    }
                }
            }
            // Independently verifying a staged alternate must not charge
            // discarded GLB buffers as live after a failed observation or
            // cancellation. Re-admit the actual survivors of production.
            let (bytes,shading)=match b.with_live_scope(|b|
                if rotor_glb::has_spatial(input){
                    rotor_glb::encode_spatial(input,&program["harmonicMaterialApproximation"],
                        &program["conventionalSpatialRigidApproximation"],b,c)
                }else if rotor_glb::has_rotor(input){
                    rotor_glb::encode(input,&program["harmonicMaterialApproximation"],
                        &program["conventionalRotorApproximation"],b,c)
                }else{glb_with_material_policy(input,&program["harmonicMaterialApproximation"],b,c)}){
                Ok(x)=>x,
                Err(error)=>{
                    b.charge(1,c)?;
                    if error.is::<mechanical_glb::Unavailable>()||
                        finite_glb&&error.to_string().contains("native clock loses ordering in the conventional GLB float clock"){
                        return Ok(json!({"state":"unavailable","status":{"reason":error.to_string()},"artifact":null}));
                    }
                    return Err(error);
                }
            };
            let capacity=u64::try_from(bytes.capacity())?;
            let proof=crate::native_program::value_bytes(&shading,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(capacity.checked_add(proof).ok_or("E_LIMIT: retained staged GLB and decoded observation")?)?;
            let parity=if let Some(policy)=program.get("conventionalSampleParity").filter(|v|!v.is_null()){
                render_parity::observe(input,&bytes,policy,b,c)?
            }else{Value::Null};
            if parity["requiredForAlternate"]==true&&parity["state"]!="sampled-native-and-reopened-conventional-raster-parity"{
                drop((bytes,shading));
                return Ok(json!({"state":"unavailable","status":{"reason":"signed-native-and-reopened-raster-parity-not-established",
                    "sampledRasterParity":parity},"artifact":null}));
            }
            b.charge(u64::try_from(bytes.len())?,c)?;
            let hash=format!("{:x}",Sha256::digest(&bytes));
            let clock=mechanical_glb::clock_observation(input,b,c)?;
            let native_optics=native_optical_export_limit(input,b,c)?;
            // The public codec value is a JSON octet array. Its Value slots
            // can coexist with the original binary while serialization runs.
            let output=u64::try_from(bytes.len())?.checked_mul(std::mem::size_of::<Value>() as u64)
                .and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: simultaneously live optional GLB bytes and result")?;
            b.reserve(output)?;
            Ok(json!({"state":"available","status":{ "motion":if shading["spatialRigidConventionalObservation"]["glbBytesVerified"]==true{
                    "decoded-full-scene-with-signed-bounded-six-axis-rigid-approximation"
                }else if shading["rotorConventionalObservation"]["glbBytesVerified"]==true{
                    "decoded-full-scene-with-signed-bounded-rotor-approximation"
                }else{"decoded-joint-curves-and-world-surface-positions-where-applicable"},"clock":clock,
                "morphShading":shading,"sampledRasterParity":parity,"unrepresentedNativeOpticalLaws":native_optics},
                "artifact":{"bytes":{"nativeBytes":bytes},"mime":"model/gltf-binary","sha256":hash,"format":"glb"}}))
        })?;
        let retained=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.charge(retained.div_ceil(16)+1,c)?;b.reserve(retained)?;
        return Ok(result);
    }
    let mut observation=None;
    let(bytes,mime)=match format{
        "png"|"apng"|"ugoira"|"mov"=>{let(frames,w,h)=pixels(program,input,b,c)?;let bytes=match format{
            "png"=>{
                if frames.len()!=1{return Err("E_TYPE: still image frame count".into());}
                if program["nativeRasterObservation"]==true{
                    // Bind the actual pre-encoding RGBA8 raster without retaining a second image.
                    // Independent qualification decodes the final artifact and checks every sample.
                    let mut digest=Sha256::new();
                    for block in frames[0].chunks(65536){
                        b.charge(u64::try_from(block.len())?,c)?;
                        digest.update(block);
                    }
                    b.reserve(1024)?;
                    observation=Some(json!({"schema":"asterion.owned-native-rgba8-raster/1",
                        "width":w,"height":h,"rgbaSha256":format!("{:x}",digest.finalize())}));
                }
                png(&frames[0],w,h)?
            },
            "apng"=>animation(&frames,w,h,&inputs["durations"],u32::try_from(plays)?)?,
            "ugoira"=>{
                let durations=inputs["durations"].as_array().filter(|rows|rows.len()==frames.len())
                    .ok_or("E_CLOCK: complete exact original Ugoira frame durations")?;
                let extent=u64::try_from(durations.len())?.checked_mul(768).ok_or("E_LIMIT: Ugoira clock plan workspace")?;
                b.reserve(extent)?;
                let encoded=(||->Result<(Vec<u8>,Value)>{
                    let mut clock=crate::owned_ugoira_clock::Clock::new(program)?;
                    let mut delays=Vec::new();delays.try_reserve_exact(durations.len())?;
                    for row in durations{b.charge(1024,c)?;delays.push(clock.delay(row)?);}
                    let timing=clock.finish()?;
                    let conventional=json!(delays.iter().map(|millis|json!({"numerator":millis,"denominator":1000})).collect::<Vec<_>>());
                    let artifact=ugoira(&frames,w,h,&delays)?;
                    let mut proof=crate::owned_video::verify_lossless_export(format,&artifact,&frames,w,h,&conventional,
                        u32::try_from(plays)?,b,c)?;
                    proof["sourcePlaybackClock"]=timing;
                    proof["exactRationalDelays"]=json!(clock.exact_per_frame());
                    Ok((artifact,proof))
                })();
                b.release(extent);
                let (artifact,proof)=encoded?;
                observation=Some(proof);
                artifact
            },
            _=>movie(&frames,w,h,&inputs["durations"],b,c)?};
            if matches!(format,"apng"|"mov"){
                observation=Some(crate::owned_video::verify_lossless_export(format,&bytes,&frames,w,h,&inputs["durations"],
                    u32::try_from(plays)?,b,c)?);
            }
            b.release(u64::try_from(byte_extent(&[frames.len(),w,h,4])?)?);
            if program["layout"]=="independently-registered-planar-rotation-study"{
                b.release(u64::try_from(frames.len())?.checked_mul(48).ok_or("E_LIMIT: generated study frame owner retirement")?);
            }
            (bytes,if format=="png"{"image/png"}else if format=="apng"{"image/apng"}else if format=="mov"{"video/quicktime"}else{"application/zip"})},
        "wav"=>(if program["layout"]=="audio-blocks"{crate::owned_signal::blocks::encode(program,input,b,c)?}else{wav(program,input,b,c)?},"audio/wav"),
        "flac"=>(if program["layout"]=="audio-blocks"{crate::owned_signal::blocks::encode(program,input,b,c)?}else{flac(program,input,b,c)?},"audio/flac"),
        "glb"=>{
            let (artifact,mut proof)=b.with_live_scope(|b|glb_with_material_policy(input,&program["harmonicMaterialApproximation"],b,c))?;
            let held=u64::try_from(artifact.capacity())?.checked_add(crate::native_program::value_bytes(&proof,b.max_bytes.saturating_sub(b.live_bytes),0)?)
                .ok_or("E_LIMIT: retained ordinary GLB artifact and evidence")?;
            b.reserve(held)?;
            if let Some(policy)=program.get("conventionalSampleParity").filter(|v|!v.is_null()){
                let parity=render_parity::observe(input,&artifact,policy,b,c)?;
                if parity["requiredForAlternate"]==true&&parity["state"]!="sampled-native-and-reopened-conventional-raster-parity"{
                    return Err("E_EVIDENCE: required ordinary native and independently reopened GLB raster parity not established".into());
                }
                proof["sampledRasterParity"]=parity;
            }
            if !proof.is_null(){observation=Some(proof);}
            (artifact,"model/gltf-binary")
        },
        "json"=>{
            let maximum=program["maximumBytes"].as_u64().ok_or("E_TYPE: exact owned JSON output byte grant")?;
            let(native,encoded)=crate::native_program::canonical_extent(input,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            if encoded>maximum{return Err("E_RESOURCE_EXHAUSTED: actual native field document extent".into());}
            b.reserve(native.checked_add(encoded.checked_mul(2).ok_or("E_LIMIT: actual native field serialization")?).ok_or("E_LIMIT: actual native field serialization")?)?;
            b.charge(encoded,c)?;(crate::operative::canonical(input)?,"application/json")},
        "txt"|"markdown"=>(input.as_str().ok_or("E_TYPE: authored native text")?.as_bytes().to_vec(),if format=="txt"{"text/plain"}else{"text/markdown"}),
        "docx"=>(document::encode(program,input,b,c)?,"application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
        _=>return Err("E_UNSUPPORTED: portable media encoder format".into()),
    };
    b.charge(u64::try_from(bytes.len())?,c)?;if bytes.len()as u64>b.max_bytes{return Err("E_BUDGET: encoded media extent".into());}
    let hash=format!("{:x}",Sha256::digest(&bytes));
    let mut result=json!({"bytes":{"nativeBytes":bytes},"mime":mime,"sha256":hash,"format":format});
    if let Some(value)=observation{result["metadata"]=value;}
    Ok(result)
}

#[path="owned_stereo_surface.rs"]
mod stereo_surface;
pub(crate) use stereo_surface::rectified as rectified_window;
pub(crate) use stereo_surface::motion_hinge::observe as observe_stereo_hinge;

pub(crate) fn checked_source_bytes(inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<u8>>{
    let encoded=&inputs["bytes"];
    let encoded=encoded.get("nativeBytes").unwrap_or(encoded).as_array().ok_or("E_TYPE: native encoded byte string")?;
    let extent=u64::try_from(encoded.len())?;
    b.reserve(extent)?;
    let result=(||->Result<Vec<u8>>{
        b.charge(0,c)?;
        let mut bytes=Vec::new();
        bytes.try_reserve_exact(encoded.len())?;
        for block in encoded.chunks(4096){
            b.charge(u64::try_from(block.len())?.checked_mul(2).ok_or("E_LIMIT: source byte work")?,c)?;
            for item in block{bytes.push(u8::try_from(item.as_u64().ok_or("E_TYPE: encoded byte")?)?);}
        }
        Ok(bytes)
    })();
    if result.is_err(){b.release(extent);}
    result
}
/// Read conventional PCM/float32 directly into the retained planar values.
fn decode_conventional_wav(bytes:&[u8],b:&mut Budget,c:&AtomicBool)->Result<(Value,u64)>{
    let mut reader=hound::WavReader::new(Cursor::new(bytes))?;
    let spec=reader.spec();
    let channels=usize::from(spec.channels);
    let count=usize::try_from(reader.len())?;
    if channels==0||count%channels!=0{return Err("E_TYPE: actual finite waveform extent".into());}
    let frames=count/channels;
    let retained=u64::try_from(count)?
        .checked_mul(u64::try_from(std::mem::size_of::<Value>())?)
        .and_then(|n|n.checked_add(4096))
        .ok_or("E_LIMIT: decoded WAV value tree")?;
    b.reserve(retained)?;
    b.charge(u64::try_from(count)?,c)?;
    let mut values=Vec::new();
    values.try_reserve_exact(count)?;
    values.resize(count,Value::Null);
    fn project(
        samples:impl Iterator<Item=Result<f32>>,values:&mut [Value],channels:usize,frames:usize,
        b:&mut Budget,c:&AtomicBool,
    )->Result<()>{
        let mut samples=samples;
        for i in 0..values.len(){
            if i%4096==0{b.charge(u64::try_from((values.len()-i).min(4096))?,c)?;}
            let sample=samples.next().ok_or("E_TRUNCATED: actual declared waveform extent")??;
            if !sample.is_finite(){return Err("E_TYPE: actual finite waveform extent".into());}
            values[(i%channels)*frames+i/channels]=Value::from(sample);
        }
        if samples.next().is_some(){return Err("E_TYPE: actual finite waveform extent".into());}
        Ok(())
    }
    if spec.sample_format==hound::SampleFormat::Float{
        project(reader.samples::<f32>().map(|x|Ok(x?)),&mut values,channels,frames,b,c)?;
    }else{
        let divisor=(1u64.checked_shl(u32::from(spec.bits_per_sample.saturating_sub(1)))
            .ok_or("E_RANGE: PCM depth")?)as f32;
        project(reader.samples::<i32>().map(|x|Ok((x? as f32)/divisor)),&mut values,channels,frames,b,c)?;
    }
    let mut digest=Sha256::new();
    for block in bytes.chunks(64*1024){b.charge(u64::try_from(block.len())?,c)?;digest.update(block);}
    let mut output=json!({"audio":{"shape":[1,channels,frames]},"sampleRate":spec.sample_rate,
        "sourceSha256":format!("{:x}",digest.finalize())});
    output["audio"]["values"]=Value::Array(values);
    Ok((output,retained))
}

// GLB buffer/accessor storage may be shared, but every projected skin,
// channel, image and source-octet roster occupies a separate value tree.
fn admit_glb_projection(scalars:usize,rows:usize,b:&mut Budget,c:&AtomicBool)->Result<()> {
    let count=u64::try_from(scalars)?;let rows=u64::try_from(rows)?;
    let bytes=count.checked_mul(144).and_then(|n|n.checked_add(rows.checked_mul(64)?))
        .and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: decoded GLB source projection extent")?;
    let work=count.checked_mul(8).and_then(|n|n.checked_add(rows)).and_then(|n|n.checked_add(16))
        .ok_or("E_LIMIT: decoded GLB source projection work")?;
    b.charge(work,c)?;
    b.reserve(bytes).map_err(|error|format!("{error}: retained GLB source projection"))?;
    Ok(())
}

fn collect_glb_projection<T>(mut values:impl Iterator<Item=T>,count:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<T>>{
    b.charge(0,c)?;
    let mut out=Vec::new();out.try_reserve_exact(count)?;
    for index in 0..count{
        if index%1024==0{b.charge(0,c)?;}
        out.push(values.next().ok_or("E_TRUNCATED: declared GLB projection extent")?);
    }
    if values.next().is_some(){return Err("E_TYPE: actual GLB projection exceeded declared extent".into());}
    Ok(out)
}

fn glb_original_octets(raw:&[u8],b:&mut Budget,c:&AtomicBool)->Result<(Value,String)> {
    b.charge(0,c)?;
    let count=u64::try_from(raw.len())?;
    let retained=count.checked_mul(u64::try_from(std::mem::size_of::<Value>())?)
        .and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: decoded GLB original octet roster")?;
    b.reserve(retained).map_err(|error|format!("{error}: retained GLB original octets"))?;
    let mut values=Vec::new();values.try_reserve_exact(raw.len())?;
    let mut digest=Sha256::new();
    for block in raw.chunks(4096){
        b.charge(u64::try_from(block.len())?.checked_mul(2).ok_or("E_LIMIT: GLB original octet work")?,c)?;
        digest.update(block);values.extend(block.iter().map(|value|Value::from(*value)));
    }
    let mut object=serde_json::Map::new();object.insert("nativeBytes".into(),Value::Array(values));
    Ok((Value::Object(object),format!("{:x}",digest.finalize())))
}

pub fn decode(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if program["schema"]!="asterion.codec/1"{return Err("E_TYPE: owned codec declaration".into());}
    if program["format"]=="stereo-surface"{return stereo_surface::reconstruct(inputs,&program["stereo"],b,c);}
    if program["format"]=="stereo-depth-reopen"{return stereo_surface::observe_export(inputs,&program["stereo"],b,c);}
    let bytes=checked_source_bytes(inputs,b,c)?;
    match program["format"].as_str().ok_or("E_TYPE: source codec")?{
        "png-pixels"=>{
            let maximum=usize::try_from(program["maximumPixels"].as_u64().filter(|n|*n>0)
                .ok_or("E_LIMIT: explicit captured PNG pixel bound")?)?;
            let points=inputs["points"].as_array().ok_or("E_TYPE: exact nominated PNG coordinates")?;
            let samples=usize::try_from(program["maximumPointSamples"].as_u64().filter(|n|*n>0)
                .ok_or("E_LIMIT: explicit PNG sample count")?)?;
            if points.is_empty()||points.len()>samples||image::guess_format(&bytes)?!=image::ImageFormat::Png{
                return Err("E_TYPE: bounded nominated coordinates in actual PNG bytes".into());
            }
            let image=crate::owned_video::decode_image(&bytes,image::ImageFormat::Png,maximum,maximum,None,b,c)?;
            let (width,height)=image.dimensions();
            b.reserve(u64::try_from(points.len())?.checked_mul(384).ok_or("E_LIMIT: PNG sample readback state")?)?;
            let mut observed=Vec::with_capacity(points.len());
            for point in points{
                b.charge(32,c)?;
                let xy=point.as_array().filter(|v|v.len()==2).ok_or("E_TYPE: exact PNG sample coordinates")?;
                let x=u32::try_from(xy[0].as_u64().ok_or("E_TYPE: actual PNG column")?)?;
                let y=u32::try_from(xy[1].as_u64().ok_or("E_TYPE: actual PNG row")?)?;
                if x>=width||y>=height{return Err("E_SCOPE: PNG sample lies outside the actual retained picture".into());}
                observed.push(json!({"point":[x,y],"rgba":image.get_pixel(x,y).0}));
            }
            b.charge(u64::try_from(bytes.len())?,c)?;
            Ok(json!({"width":width,"height":height,"samples":observed,"sourceSha256":format!("{:x}",Sha256::digest(&bytes))}))
        },
        "image"=>{
            let format=if bytes.starts_with(b"II\x2b\x00")||bytes.starts_with(b"MM\x00\x2b"){image::ImageFormat::Tiff}else{image::guess_format(&bytes)?};if !matches!(format,image::ImageFormat::Png|image::ImageFormat::Jpeg|image::ImageFormat::WebP|image::ImageFormat::Gif|image::ImageFormat::Bmp|image::ImageFormat::Tiff){return Err("E_UNSUPPORTED: actual admitted image codec".into());}
            let maximum=usize::try_from(program["maximumPixels"].as_u64().unwrap_or(b.max_bytes/64))?;
            let conditioning=if let Some(value)=program.get("conditioningExtent"){
                let values=value.as_array().filter(|v|v.len()==2).ok_or("E_TYPE: explicit inference image extent")?;
                let w=u32::try_from(values[0].as_u64().filter(|v|*v>0).ok_or("E_TYPE: inference image width")?)?;
                let h=u32::try_from(values[1].as_u64().filter(|v|*v>0).ok_or("E_TYPE: inference image height")?)?;Some((w,h))
            }else if format==image::ImageFormat::Gif{
                let size=bytes.get(6..10).ok_or("E_TRUNCATED: GIF logical screen")?;
                Some((u32::from(u16::from_le_bytes([size[0],size[1]])),u32::from(u16::from_le_bytes([size[2],size[3]]))))
            }else if format==image::ImageFormat::Tiff{
                let [w,h]=crate::owned_video::tiff_conditioning::dimensions(&mut crate::owned_video::SliceSource(&bytes),b,c)?;Some((w,h))
            }else if format==image::ImageFormat::Bmp{
                let [w,h]=crate::owned_video::bmp_slice_dimensions(&bytes)?;Some((w,h))
            }else{None};
            let channels=program["conditioningChannels"].as_u64().unwrap_or(4);
            if !matches!(channels,3|4){return Err("E_TYPE: explicit image-conditioning color channels".into());}
            // A conditioned original must not allocate a second complete
            // decoded canvas merely to obtain the requested inference extent.
            // PNG uses scanline/Adam7 decoding and JPEG uses MCU strips
            // or bounded coefficient replay. WebP uses bounded VP8L entropy
            // history or rolling VP8 color/alpha reconstruction.
            if let Some((w,h))=conditioning{
                if matches!(format,image::ImageFormat::Png|image::ImageFormat::Jpeg|image::ImageFormat::WebP|image::ImageFormat::Gif|image::ImageFormat::Bmp|image::ImageFormat::Tiff){
                    let rgba_bytes=u64::from(w).checked_mul(u64::from(h)).and_then(|n|n.checked_mul(4)).ok_or("E_LIMIT: source conditioning RGBA extent")?;
                    let output_extent=u64::from(w).checked_mul(u64::from(h)).and_then(|n|n.checked_mul(channels)).ok_or("E_LIMIT: image-conditioning extent")?;
                    let window=match program.get("conditioningWindowInput"){
                        None=>None,
                        Some(name)=>{
                            let key=name.as_str().ok_or("E_TYPE: declared source window input")?;
                            let value=inputs.get(key).ok_or("E_TYPE: missing declared source window")?;
                            if value.is_null(){None}else{
                                let values=value.as_array().filter(|v|v.len()==4).ok_or("E_TYPE: oriented source window [x,y,width,height]")?;
                                let mut window=[0u32;4];for(i,v)in values.iter().enumerate(){window[i]=u32::try_from(v.as_u64().ok_or("E_TYPE: integer source window")?)?;}
                                Some(window)
                            }
                        },
                    };
                    let retained=output_extent.checked_mul(64).ok_or("E_LIMIT: native image value tree")?;
                    b.reserve(retained)?;
                    let result=(||->Result<Value>{
                        let(codec,mime,implementation)=if format==image::ImageFormat::Png{("png","image/png","bounded-png-scanline-adam7")}
                            else if format==image::ImageFormat::Jpeg{("jpeg","image/jpeg","bounded-jpeg-mcu-strips")}
                            else if format==image::ImageFormat::WebP{("webp","image/webp","bounded-webp-rolling-scanlines")}
                            else if format==image::ImageFormat::Gif{("gif","image/gif","bounded-gif-lzw-scanlines")}
                            else if format==image::ImageFormat::Bmp{("bmp","image/bmp","bounded-bmp-native-rle-scanlines")}
                            else{("tiff","image/tiff","bounded-tiff-strips-tiles")};
                        let(image,(width,height),selected,digest,profile_digest,png_color_digest)=crate::owned_video::image_color::condition_slice(&bytes,codec,maximum,window,[w,h],b,c)?;
                        let conversion=(||->Result<Vec<f32>>{
                            b.charge(output_extent,c)?;
                            let mut values=Vec::new();values.try_reserve_exact(usize::try_from(output_extent)?)?;
                            for channel in 0..channels as usize{for pixel in image.pixels(){values.push(f32::from(pixel[channel])/127.5-1.0);}}
                            Ok(values)
                        })();
                        drop(image);b.release(rgba_bytes);
                        let values=conversion?;
                        Ok(json!({"pixels":{"shape":[1,channels,h,w],"values":values},"sourceSha256":digest,
                            "native":{"mime":mime,"width":width,"height":height,"originalResourcePreserved":true,"presentationOrientationApplied":true,
                                "colorSpace":if profile_digest.is_some()||png_color_digest.is_some(){"sRGB from authenticated original complete color authority; linear-light premultiplied filtering"}else{"actual decoded source code values; original color-profile bytes retained"},
                                "iccProfileSha256":profile_digest,"pngColorSha256":png_color_digest,
                                "conditioning":{"width":w,"height":h,"channels":channels,"filter":"lanczos3",
                                    "sourceWindow":selected,"sourceWindowFrame":"EXIF-oriented-pixel-coordinates",
                                    "implementation":implementation,"fullOriginalDecodedCanvasRetained":false,
                                    "canonicalRepresentationReplaced":false}}}))
                    })();
                    if result.is_err(){b.release(retained);}
                    b.release(u64::try_from(bytes.len())?);return result;
                }
            }
            if program.get("conditioningWindowInput").is_some(){
                return Err("E_UNSUPPORTED: bounded source windows are not yet implemented for this compressed image codec".into());
            }
            let image=crate::owned_video::decode_image(&bytes,format,maximum,maximum,None,b,c)?;
            let(width,height)=image.dimensions();
            let extent=u64::from(width).checked_mul(u64::from(height)).and_then(|n|n.checked_mul(4)).ok_or("E_LIMIT: decoded image extent")?;
            let(out_width,out_height)=conditioning.unwrap_or((width,height));
            let output_extent=u64::from(out_width).checked_mul(u64::from(out_height)).and_then(|n|n.checked_mul(channels)).ok_or("E_LIMIT: image-conditioning extent")?;
            b.reserve(output_extent.checked_mul(64).ok_or("E_LIMIT: native image value tree")?)?;
            let filtered_bytes=if conditioning.is_some(){u64::from(out_width).checked_mul(u64::from(out_height)).and_then(|n|n.checked_mul(32)).ok_or("E_LIMIT: image-filter scratch")?}else{0};
            b.reserve(filtered_bytes)?;
            let image=if let Some((w,h))=conditioning{b.charge(u64::from(width)*u64::from(height)+output_extent.checked_mul(64).ok_or("E_LIMIT: image-filter work")?,c)?;
                image::imageops::resize(&image,w,h,image::imageops::FilterType::Lanczos3)}else{image};
            let mut values=Vec::with_capacity(usize::try_from(output_extent)?);
            for channel in 0..channels as usize{for pixel in image.pixels(){values.push(f32::from(pixel[channel])/127.5-1.0);}}
            b.charge(u64::try_from(values.len())?,c)?;drop(image);b.release(extent+filtered_bytes);
            let mime=match format{image::ImageFormat::Png=>"image/png",image::ImageFormat::Jpeg=>"image/jpeg",image::ImageFormat::WebP=>"image/webp",_=>unreachable!()};
            Ok(json!({"pixels":{"shape":[1,channels,out_height,out_width],"values":values},"sourceSha256":format!("{:x}",Sha256::digest(&bytes)),
                "native":{"mime":mime,"width":width,"height":height,"originalResourcePreserved":true,"presentationOrientationApplied":true,
                    "colorSpace":"actual decoded source code values; original color-profile bytes retained",
                    "conditioning":{"width":out_width,"height":out_height,"channels":channels,"filter":if conditioning.is_some(){"lanczos3"}else{"identity"},"canonicalRepresentationReplaced":false}}}))
        },
        "audio"=>audio_decode(program,inputs,bytes,b,c),
        "video"=>if let Some(policy)=program.get("phaseAcquisition"){
            let baseline=b.live_bytes;
            let byte_storage=u64::try_from(bytes.len())?;
            let result=(||->Result<Value>{
                if bytes.starts_with(b"GIF")||bytes.starts_with(b"\x89PNG\r\n\x1a\n")||bytes.starts_with(b"PK"){
                    return Err("E_TYPE: actual packet-timed video is required for original phase acquisition".into());
                }
                let mut decoded=crate::owned_video::decode(program,inputs,&bytes,b,c)?;
                crate::owned_animation_phase_acquisition::project_window(&mut decoded,&inputs["alignment"],policy,b,c)
            })();
            drop(bytes);b.live_bytes=baseline;b.release(byte_storage);
            let output=result?;
            let retained=crate::native_program::value_bytes(&output,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.charge(retained.div_ceil(16)+1,c)?;b.reserve(retained)?;Ok(output)
        }else if let Some(policy)=program.get("loopObservation"){
            let baseline=b.live_bytes;
            let byte_storage=u64::try_from(bytes.len())?;
            let result=(||->Result<Value>{
                if bytes.starts_with(b"GIF")||bytes.starts_with(b"\x89PNG\r\n\x1a\n")||bytes.starts_with(b"PK"){
                    return Err("E_TYPE: packet-timed original capture, not scheduled animation media".into());
                }
                let decoded=crate::owned_video::decode(program,inputs,&bytes,b,c)?;
                crate::owned_animation_windows::observe_original_loop(&decoded,inputs,policy,b,c)
            })();
            drop(bytes);b.live_bytes=baseline;b.release(byte_storage);
            let output=json!({"observation":result?});
            let retained=crate::native_program::value_bytes(&output,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.charge(retained.div_ceil(16)+1,c)?;b.reserve(retained)?;Ok(output)
        }else{crate::owned_video::decode(program,inputs,&bytes,b,c)},
        "wav"=>{
            if program["sampleFormat"]=="float64"{return crate::owned_signal::blocks::decode_float_wav(bytes,b,c);}
            // The input bytes and single final output are admitted together.
            // Truncation, nonfinite samples and revocation relinquish only
            // this decode's memory, leaving already-consumed work charged.
            let decoded=b.with_live_scope(|b|decode_conventional_wav(&bytes,b,c));
            let original_extent=u64::try_from(bytes.len())?;
            drop(bytes);b.release(original_extent);
            let (output,retained)=decoded?;
            b.reserve(retained)?;
            Ok(output)
        },
        "text-original"=>{
            let mime=inputs["sourceMime"].as_str().filter(|value|!value.is_empty()).ok_or("E_TYPE: actual original text MIME")?;
            if mime==document::DOCX_MIME{return document::decode_main_text(program,&bytes,b,c);}
            b.charge(u64::try_from(bytes.len())?,c)?;
            let digest=format!("{:x}",Sha256::digest(&bytes));
            Ok(json!({"text":String::from_utf8(bytes)?,"sourceSha256":digest,"native":{"sourceFormat":"utf-8"}}))
        },
        "text"=>Ok(json!({"text":String::from_utf8(bytes)?})),
        "json"=>{
            let maximum=program["maximumBytes"].as_u64().filter(|v|*v>0).ok_or("E_TYPE: explicit source JSON byte bound")?;
            if bytes.len()as u64>maximum{return Err("E_LIMIT: actual calibration document extent".into());}
            // A one-byte scalar cannot allocate more than this conservative
            // tree allowance. Duplicate source keys are rejected by the same
            // lossless reader used by native acquisition and owned grammars.
            b.reserve((bytes.len()as u64).checked_mul(192).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: source JSON tree")?)?;
            struct Reader<'a,'b>{bytes:&'a [u8],offset:usize,budget:&'b mut Budget,cancel:&'b AtomicBool}
            impl std::io::Read for Reader<'_,'_>{fn read(&mut self,out:&mut[u8])->std::io::Result<usize>{
                let count=out.len().min(4096).min(self.bytes.len().saturating_sub(self.offset));
                self.budget.charge(count as u64+1,self.cancel).map_err(|error|std::io::Error::other(error.to_string()))?;
                out[..count].copy_from_slice(&self.bytes[self.offset..self.offset+count]);self.offset+=count;Ok(count)
            }}
            let value:crate::owned_json::StrictValue=serde_json::from_reader(Reader{bytes:&bytes,offset:0,budget:b,cancel:c})?;
            b.charge(bytes.len()as u64,c)?;Ok(json!({"value":value.0,"sourceSha256":format!("{:x}",Sha256::digest(&bytes))}))
        },
        "glb"=>{
            let envelope=gltf::binary::Glb::from_slice(&bytes)?;
            let binary=envelope.bin.as_deref().ok_or("E_TYPE: actual GLB binary")?;
            let (parsed,document,appearance)=crate::scene_asset::reopen_editable_glb_document(&bytes,&envelope.json,binary,program.get("scene").filter(|v|!v.is_null()),b,c)?;
            let mut parts=Vec::new();
            for mesh in parsed.meshes(){for primitive in mesh.primitives(){let reader=primitive.reader(|buffer|if buffer.index()==0{Some(binary)}else{None});
                // A shared accessor can be referenced by many primitives.
                // Admit every actual retained decoded copy, not just file bytes.
                let mut accessor_rows=0u64;
                let mut charge_accessor=|accessor:gltf::Accessor<'_>|->Result<()>{
                    accessor_rows=accessor_rows.checked_add(u64::try_from(accessor.count())?.checked_mul(u64::try_from(accessor.dimensions().multiplicity())?)
                        .ok_or("E_LIMIT: decoded GLB accessor extent")?).ok_or("E_LIMIT: decoded GLB primitive extent")?;
                    Ok(())
                };
                for (_,accessor) in primitive.attributes(){charge_accessor(accessor)?;}
                if let Some(accessor)=primitive.indices(){charge_accessor(accessor)?;}
                for target in primitive.morph_targets(){
                    for accessor in [target.positions(),target.normals(),target.tangents()].into_iter().flatten(){charge_accessor(accessor)?;}
                }
                b.charge(accessor_rows.checked_add(128).ok_or("E_LIMIT: decoded GLB primitive work")?,c)?;
                b.reserve(accessor_rows.checked_mul(144).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: decoded GLB repeated accessor copies")?)?;
                let vertices=reader.read_positions().ok_or("E_TYPE: actual GLB positions")?.collect::<Vec<_>>();b.charge(u64::try_from(vertices.len())?,c)?;
                let indices=reader.read_indices().map(|v|v.into_u32().collect::<Vec<_>>());let normals=reader.read_normals().map(|v|v.collect::<Vec<_>>());
                let uv=reader.read_tex_coords(0).map(|v|v.into_f32().collect::<Vec<_>>());let joints=reader.read_joints(0).map(|v|v.into_u16().collect::<Vec<_>>());let weights=reader.read_weights(0).map(|v|v.into_f32().collect::<Vec<_>>());
                let tangents=reader.read_tangents().map(|values|values.collect::<Vec<_>>());
                let morphs=reader.read_morph_targets().map(|(positions,normals,tangents)|json!({
                    "positions":positions.map(|v|v.collect::<Vec<_>>()),"normals":normals.map(|v|v.collect::<Vec<_>>()),"tangents":tangents.map(|v|v.collect::<Vec<_>>())})).collect::<Vec<_>>();
                let mut texcoords=serde_json::Map::new();let mut colors=serde_json::Map::new();let mut joint_sets=serde_json::Map::new();let mut weight_sets=serde_json::Map::new();
                for(semantic,accessor)in primitive.attributes(){
                    b.charge(u64::try_from(accessor.count())?,c)?;
                    match semantic{
                        gltf::Semantic::TexCoords(set)=>{texcoords.insert(set.to_string(),json!(reader.read_tex_coords(set).ok_or("E_TYPE: actual texture-coordinate accessor")?.into_f32().collect::<Vec<_>>()));},
                        gltf::Semantic::Colors(set)=>{colors.insert(set.to_string(),json!(reader.read_colors(set).ok_or("E_TYPE: actual vertex-color accessor")?.into_rgba_f32().collect::<Vec<_>>()));},
                        gltf::Semantic::Joints(set)=>{joint_sets.insert(set.to_string(),json!(reader.read_joints(set).ok_or("E_TYPE: actual joint-index accessor")?.into_u16().collect::<Vec<_>>()));},
                        gltf::Semantic::Weights(set)=>{weight_sets.insert(set.to_string(),json!(reader.read_weights(set).ok_or("E_TYPE: actual joint-weight accessor")?.into_f32().collect::<Vec<_>>()));},
                        _=>{},
                    }
                }
                let roles=stereo_roles::reopen(&document,mesh.index(),primitive.index(),&vertices,indices.as_deref(),b,c)?;
                let mut part=json!({"mesh":mesh.index(),"primitive":primitive.index(),"vertices":vertices,"indices":indices,"normals":normals,"tangents":tangents,
                    "uv":uv,"texcoords":texcoords,"colors":colors,"joints":joints,"weights":weights,"jointSets":joint_sets,"weightSets":weight_sets,
                    "morphTargets":morphs,"morphWeights":mesh.weights(),"mode":format!("{:?}",primitive.mode()),"material":primitive.material().index()});
                if let Some(roles)=roles{part["stereoSemanticAttachment"]=roles;}
                parts.push(part);
            }}
            let nodes=parsed.nodes().map(|node|{let(translation,rotation,scale)=node.transform().decomposed();json!({
                "index":node.index(),"name":node.name(),"matrix":node.transform().matrix(),"matrixLayout":"column-major",
                "translation":translation,"rotation":rotation,"scale":scale,"children":node.children().map(|child|child.index()).collect::<Vec<_>>(),
                "mesh":node.mesh().map(|mesh|mesh.index()),"skin":node.skin().map(|skin|skin.index()),"weights":node.weights(),"camera":node.camera().map(|camera|camera.index())})}).collect::<Vec<_>>();
            let mut skins=Vec::new();for skin in parsed.skins(){
                let joint_count=skin.joints().len();
                let matrix_count=if let Some(accessor)=skin.inverse_bind_matrices(){
                    if accessor.count()!=joint_count{return Err("E_TYPE: actual skin inverse-bind extent".into());}
                    joint_count
                }else{0};
                let scalars=matrix_count.checked_mul(16).and_then(|n|n.checked_add(joint_count)).ok_or("E_LIMIT: decoded GLB joint projection")?;
                admit_glb_projection(scalars,matrix_count,b,c)?;
                let joints=collect_glb_projection(skin.joints().map(|joint|joint.index()),joint_count,b,c)?;
                let matrices=skin.reader(|buffer|if buffer.index()==0{Some(binary)}else{None}).read_inverse_bind_matrices()
                    .map(|values|collect_glb_projection(values.map(|matrix|{
                        let mut flat=[0.;16];
                        for (column,values) in matrix.iter().enumerate(){flat[column*4..column*4+4].copy_from_slice(values);}
                        flat
                    }),matrix_count,b,c)).transpose()?;
                if matrices.is_none()&&skin.inverse_bind_matrices().is_some(){return Err("E_TYPE: actual skin inverse-bind extent".into());}
                skins.push(json!({"index":skin.index(),"name":skin.name(),"joints":joints,"skeleton":skin.skeleton().map(|node|node.index()),
                    "inverseBindMatrices":matrices,"matrixLayout":"column-major","inverseBindMatricesImplicitIdentity":skin.inverse_bind_matrices().is_none()}));
            }
            let mut animations=Vec::new();for animation in parsed.animations(){
                let mut channels=Vec::new();for channel in animation.channels(){
                    use gltf::animation::util::ReadOutputs;
                    let sampler=channel.sampler();let input=sampler.input();let output=sampler.output();
                    let key_count=input.count();
                    let scalar_count=output.count().checked_mul(output.dimensions().multiplicity())
                        .ok_or("E_LIMIT: actual GLB animation accessor extent")?;
                    let scalars=key_count.checked_add(scalar_count).ok_or("E_LIMIT: actual GLB animation scalar roster")?;
                    // Each sample has an independent row, including each of
                    // the three CUBICSPLINE rows for a given input key.
                    let row_count=key_count.checked_mul(3).ok_or("E_LIMIT: actual GLB animation sample roster")?;
                    admit_glb_projection(scalars,row_count,b,c)?;
                    let reader=channel.reader(|buffer|if buffer.index()==0{Some(binary)}else{None});
                    let times=collect_glb_projection(reader.read_inputs().ok_or("E_TYPE: actual animation clock")?,key_count,b,c)?;
                    if times.is_empty()||times.iter().any(|time|!time.is_finite()||*time<0.)||times.windows(2).any(|pair|pair[0]>=pair[1]){return Err("E_TYPE: strictly increasing finite animation clock".into());}
                    let (path,width,values)=match reader.read_outputs().ok_or("E_TYPE: actual animation samples")?{
                        ReadOutputs::Translations(values)=>("translation",3,collect_glb_projection(values.flatten(),scalar_count,b,c)?),
                        ReadOutputs::Rotations(values)=>("rotation",4,collect_glb_projection(values.into_f32().flatten(),scalar_count,b,c)?),
                        ReadOutputs::Scales(values)=>("scale",3,collect_glb_projection(values.flatten(),scalar_count,b,c)?),
                        ReadOutputs::MorphTargetWeights(values)=>{
                            let width=channel.target().node().mesh().and_then(|mesh|mesh.primitives().next().map(|primitive|primitive.morph_targets().count())).ok_or("E_TYPE: actual morph animation target")?;
                            if width==0{return Err("E_TYPE: morph animation has no actual targets".into());}
                            ("weights",width,collect_glb_projection(values.into_f32(),scalar_count,b,c)?)
                        },
                    };
                    let interpolation=match channel.sampler().interpolation(){gltf::animation::Interpolation::Linear=>"LINEAR",gltf::animation::Interpolation::Step=>"STEP",gltf::animation::Interpolation::CubicSpline=>"CUBICSPLINE"};
                    let factor=if interpolation=="CUBICSPLINE"{3}else{1};
                    let expected=times.len().checked_mul(width).and_then(|n|n.checked_mul(factor)).ok_or("E_LIMIT: animation sample extent")?;
                    if values.len()!=expected||values.iter().any(|value|!value.is_finite()){return Err("E_TYPE: actual animation sample extent/numerical domain".into());}
                    channels.push(json!({"target":{"node":channel.target().node().index(),"path":path},"times":times,
                        "interpolation":interpolation,"sampleWidth":width,"samples":values.chunks_exact(width).map(|row|row.to_vec()).collect::<Vec<_>>(),
                        "cubicTripletOrder":if factor==3{Some(["inTangent","value","outTangent"])}else{None}}));
                }animations.push(json!({"index":animation.index(),"name":animation.name(),"channels":channels}));
            }
            if let Some(pointer_clips)=appearance["materialPointerClips"].as_array(){
                let mut reordered=Vec::new();reordered.try_reserve_exact(pointer_clips.len())?;
                for clip in pointer_clips{
                    b.charge(128,c)?;
                    let mut row=if let Some(i)=clip["coreIndex"].as_u64(){
                        let previous=animations.get_mut(usize::try_from(i)?).ok_or("E_BINDING: actual original GLB core clip incidence")?;
                        if !previous.is_object(){return Err("E_BINDING: duplicate ordinary GLB primary core clip association".into());}
                        std::mem::take(previous)
                    }else{json!({"channels":[]})};
                    let bytes=crate::native_program::value_bytes(clip,b.max_bytes.saturating_sub(b.live_bytes),0)?;
                    b.reserve(bytes.checked_add(512).ok_or("E_LIMIT: ordinary editable clip appearance merge")?)?;
                    row["index"]=clip["index"].clone();row["name"]=clip["name"].clone();
                    row["nativeClock"]=clip["nativeClock"].clone();row["materialTracks"]=clip["materialTracks"].clone();
                    reordered.push(row);
                }
                if animations.iter().any(|core|!core.is_null()){return Err("E_BINDING: an actual GLB core clip lost its original authored association".into());}
                animations=reordered;
            }
            let mut images=Vec::new();for image in parsed.images(){b.charge(1,c)?;match image.source(){
                gltf::image::Source::View{view,mime_type}=>{if view.buffer().index()!=0{return Err("E_UNAVAILABLE: embedded image depends on an external buffer".into());}
                    let start=view.offset();let end=start.checked_add(view.length()).filter(|end|*end<=binary.len()).ok_or("E_TYPE: actual embedded image byte range")?;
                    let (encoded,hash)=glb_original_octets(&binary[start..end],b,c)?;
                    let mut image=json!({"index":image.index(),"mime":mime_type,"sha256":hash,"state":"materialized"});
                    image["bytes"]=encoded;images.push(image);},
                gltf::image::Source::Uri{uri,mime_type}=>{images.push(json!({"index":image.index(),"mime":mime_type,"uri":uri,"state":"external-dependency-not-acquired"}));},
            }}
            // Input bytes were admitted as a compact Vec<u8>. Account for
            // the independent retained JSON octets before constructing them.
            let (original,source_hash)=glb_original_octets(&bytes,b,c)?;
            let mut result=json!({"sourceSha256":source_hash});
            for (key,value) in [("parts",parts),("nodes",nodes),("skins",skins),("animations",animations),("images",images)]{
                result[key]=Value::Array(value);
            }
            result["document"]=document;result["nativeBytes"]=original;
            if !appearance.is_null(){result["appearanceAnimation"]=appearance;}
            Ok(result)
        },
        _=>Err("E_UNSUPPORTED: portable media decoder format".into()),
    }
}

#[cfg(test)]
mod future_exact_still_correction_tests{
    use super::*;
    #[test]
    fn rgb_only_fixed_correction_does_not_invent_transparency_authority()->Result<()>{
        let input=json!({"sourcePixels":{"shape":[1,4,1,3],"sampleFormat":"uint16-expanded-rgba",
                "values":[1001,5000,514,43210,1200,771,42,65535,1028,0,32001,32896]},
            "pixels":{"shape":[1,3,1,3],"values":[1.,1.,1.,-1.,-1.,-1.,0.,0.,0.]},
            "sourceMetadata":{"width":3,"height":1,"presentationOrientationApplied":true,"otherColorMetadata":false,
                "sourceBitDepth":16,"srgbIntent":null},
            "sourceSha256":"a".repeat(64),"editable":[true,true,false]});
        let cancel=AtomicBool::new(false);let mut b=Budget::new(64<<20,1<<30);
        let result=exact_still_correction(&json!({"maximumPixels":3}),&input,&mut b,&cancel)?;
        let bytes=result["bytes"]["nativeBytes"].as_array().unwrap().iter().map(|v|v.as_u64().unwrap()as u8).collect::<Vec<_>>();
        let output=image::load_from_memory_with_format(&bytes,image::ImageFormat::Png)?.to_rgba16();
        assert_eq!(output.get_pixel(0,0).0,[1001,43210,42,0]);
        assert_eq!(output.get_pixel(1,0).0,[65535,0,32768,32001]);
        assert_eq!(output.get_pixel(2,0).0,[514,771,1028,32896]);
        assert_eq!(result["metadata"]["sourceAlphaPreservedForRgbOnlyCandidate"],true);
        assert_eq!(result["metadata"]["selectedPixels"],1);
        Ok(())
    }
    #[test]
    fn fixed_rgba_correction_enforces_the_requested_exact_source_alpha()->Result<()>{
        let mut input=json!({"sourcePixels":{"shape":[1,4,1,3],"sampleFormat":"uint16-expanded-rgba",
                "values":[1001,5000,514,43210,1200,771,42,65535,1028,0,32001,32896]},
            "pixels":{"shape":[1,4,1,3],"values":[1.,1.,1.,-1.,-1.,-1.,0.,0.,0.,1.,-1.,-1.]},
            "sourceMetadata":{"width":3,"height":1,"presentationOrientationApplied":true,"otherColorMetadata":false,
                "sourceBitDepth":16,"srgbIntent":null},
            "sourceSha256":"a".repeat(64),"editable":[true,true,false],"preserveSourceAlpha":true});
        let cancel=AtomicBool::new(false);
        let codec=|value:&Value|->Result<_>{
            let mut budget=Budget::new(64<<20,1<<30);
            let result=exact_still_correction(&json!({"maximumPixels":3}),value,&mut budget,&cancel)?;
            let bytes=result["bytes"]["nativeBytes"].as_array().unwrap().iter().map(|v|v.as_u64().unwrap()as u8).collect::<Vec<_>>();
            let decoded=image::load_from_memory_with_format(&bytes,image::ImageFormat::Png)?.to_rgba16();
            Ok((result,decoded))
        };
        let (retained,image)=codec(&input)?;
        assert_eq!(image.get_pixel(0,0).0,[1001,43210,42,0]);
        assert_eq!(image.get_pixel(1,0).0,[65535,0,32768,32001]);
        assert_eq!(image.get_pixel(2,0).0,[514,771,1028,32896]);
        assert_eq!(retained["metadata"]["changedAlphaPixels"],0);
        assert_eq!(retained["metadata"]["preservesSourceAlpha"],true);
        assert_eq!(retained["metadata"]["preserveSourceAlphaRequested"],true);
        input["preserveSourceAlpha"]=json!(false);
        let (free,image)=codec(&input)?;
        assert_eq!(image.get_pixel(0,0).0[3],65535);
        assert_eq!(image.get_pixel(1,0).0[3],0);
        assert_eq!(image.get_pixel(2,0).0,[514,771,1028,32896]);
        assert_eq!(free["metadata"]["changedAlphaPixels"],2);
        input.as_object_mut().unwrap().remove("preserveSourceAlpha");
        let (legacy,_)=codec(&input)?;
        assert_eq!(legacy["sha256"],free["sha256"]);
        assert!(legacy["metadata"].get("preserveSourceAlphaRequested").is_none());
        input["preserveSourceAlpha"]=json!("true");
        assert!(codec(&input).is_err());
        Ok(())
    }

    #[test]
    fn fixed_extent_correction_preserves_sixteen_bit_protected_transparent_codes_and_color()->Result<()>{
        let color=crate::owned_video::image_color::PngColor{gamma:50000,chromaticities:[31270,32900,68000,32000,26500,69000,15000,6000]};
        let input=json!({"sourcePixels":{"shape":[1,4,1,2],"sampleFormat":"uint16-expanded-rgba","values":[1001,5000,43210,1200,42,65535,0,32768]},
            "pixels":{"shape":[1,4,1,2],"values":[-1.,1.,-1.,0.,-1.,-1.,1.,1.]},
            "sourceMetadata":{"width":2,"height":1,"presentationOrientationApplied":true,"otherColorMetadata":false,
                "sourceBitDepth":16,"srgbIntent":null,"pngColor":color.descriptor(),"pngColorSha256":color.digest()},
            "sourceSha256":"a".repeat(64),"editable":[false,true]});
        let cancel=AtomicBool::new(false);let mut b=Budget::new(64<<20,1<<30);
        let result=exact_still_correction(&json!({"maximumPixels":2}),&input,&mut b,&cancel)?;
        let bytes=result["bytes"]["nativeBytes"].as_array().unwrap().iter().map(|v|v.as_u64().unwrap()as u8).collect::<Vec<_>>();
        let output=image::load_from_memory_with_format(&bytes,image::ImageFormat::Png)?.to_rgba16();
        assert_eq!(output.dimensions(),(2,1));assert_eq!(output.get_pixel(0,0).0,[1001,43210,42,0]);
        assert_eq!(output.get_pixel(1,0).0[3],65535);assert_eq!(result["metadata"]["protectedOrUnaffectedPixels"],1);
        let mut source=crate::owned_video::SliceSource(&bytes);
        let mut b=Budget::new(64<<20,1<<30);
        assert_eq!(crate::owned_video::image_color::read_png_color(&mut source,&mut b,&cancel)?,Some(color));
        Ok(())
    }
}

#[cfg(test)]
mod wp04_glb_source_tests {
    use super::*;
    #[test]
    fn ordinary_glb_does_not_silently_drop_actual_angular_dielectric_slab(){
        let scene=json!({"materials":[{"nativeDielectricSlabTransmission":{
            "schema":"asterion.native-parallel-dielectric-slab-transmission/1",
            "relativeRefractiveIndexLinearRGB":[1.5,1.6,1.7],"inverseMetresLinearRGB":[0.,0.7,1.3],
            "normalThicknessMetres":0.4}}]});
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let failure=glb(&scene,&mut b,&c).err().expect("native parallel slab is not a standard GLB BRDF");
        assert!(failure.downcast_ref::<mechanical_glb::Unavailable>().is_some());
    }

    #[test]
    fn exact_dielectric_index_reopens_as_a_consumed_standard_material_lobe(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let source=json!({"materials":[{"id":"polished","base_color":[0.,0.,0.,1.],"metallic":0.,"roughness":0.5,"ior":2.}],
            "components":[{"id":"body","vertices":[[-1.,-1.,0.],[1.,-1.,0.],[0.,1.,0.]],"triangles":[[0,1,2]],
                "normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],"material":0}]});
        let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"actual"});
        let encoded=encode(&codec,&json!({"actual":source}),&mut b,&c).unwrap();
        let mut imported=decode(&codec,&json!({"bytes":encoded["bytes"]}),&mut b,&c).unwrap();
        let extension="KHR_materials_ior";
        assert!(imported["document"]["extensionsUsed"].as_array().unwrap().iter().any(|v|v==extension));
        assert_eq!(imported["document"]["materials"][0]["extensions"][extension]["ior"],2.);
        assert!(crate::owned_surface::verify_export_materials(&source,&imported,&mut b,&c).is_ok());
        imported["document"]["materials"][0]["extensions"][extension]["ior"]=json!(1.5);
        assert!(crate::owned_surface::verify_export_materials(&source,&imported,&mut b,&c).is_err());
        let bytes=encoded["bytes"]["nativeBytes"].as_array().unwrap().iter().map(|n|n.as_u64().unwrap()as u8).collect::<Vec<_>>();
        let render_budget=crate::scene_asset::RenderBudget::default();
        let native=crate::scene_asset::NativeAsset::from_mesh(&source,json!({}),&render_budget,&c).unwrap();
        let reopened=crate::scene_asset::NativeAsset::load(&bytes,&Value::Null,json!({}),&render_budget,&c).unwrap();
        let view=crate::scene_asset::NativeView::from_value(&json!({"background":[0,0,0,0],
            "camera":{"projection":"perspective","position":[0.,0.,3.],"target":[0.,0.,0.],"up":[0.,1.,0.],
                "near":0.01,"far":10.,"verticalFovDegrees":55.},
            "lighting":{"ambient":[0.,0.,0.],"hemisphere":[0.,0.,0.],"directional":[{"direction":[0.,0.,1.],"radiance":[1.,1.,1.]}],
                "exposure":1.,"toneMap":"linear"}})).unwrap();
        let frame=native.render(32,32,&view,&render_budget,&c).unwrap();
        let portable=reopened.render(32,32,&view,&render_budget,&c).unwrap();
        assert_eq!(frame.rgba(),portable.rgba());
        let mut previous=source;
        previous["materials"][0]["ior"]=json!(1.5);
        let old=crate::scene_asset::NativeAsset::from_mesh(&previous,json!({}),&render_budget,&c).unwrap()
            .render(32,32,&view,&render_budget,&c).unwrap();
        assert!(frame.rgba().chunks_exact(4).zip(old.rgba().chunks_exact(4)).any(|(new,old)|new[3]==255&&new[0]>old[0]));
        previous["materials"][0]["ior"]=json!(0.5);
        assert!(encode(&codec,&json!({"actual":previous}),&mut b,&c).is_err());
    }

    #[test]
    fn actual_dielectric_factor_animation_is_consumed_on_the_retained_clock(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let start=json!({"numerator":0,"denominator":1});let end=json!({"numerator":1,"denominator":1});
        let source=json!({"materials":[{"id":"polished","base_color":[0.,0.,0.,1.],"metallic":0.,"roughness":0.5}],
            "components":[{"id":"body","vertices":[[-1.,-1.,0.],[1.,-1.,0.],[0.,1.,0.]],"triangles":[[0,1,2]],
                "normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],"material":0}],
            "timeline":{"units":{"position":"m","time":"s","rotation":"unit-quaternion-xyzw"},"times":[start,end],"duration":end,
                "materialChannels":{"schema":"asterion.native-material-timeline/1","times":[start,end],"channels":[{
                    "component":"body","material":0,"property":"dielectric-ior","interpolation":"smooth-c1","values":[[1.5],[2.]]}]}}});
        let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"actual"});
        let artifact=encode(&codec,&json!({"actual":source}),&mut b,&c).unwrap();
        assert_eq!(artifact["metadata"]["materialFactorCurveObservation"]["actualChannels"],1);
        let edited=decode(&codec,&json!({"bytes":artifact["bytes"]}),&mut b,&c).unwrap();
        assert_eq!(edited["animations"][0]["materialTracks"][0]["path"],"/materials/0/extensions/KHR_materials_ior/ior");
        assert_eq!(edited["document"]["materials"][0]["extensions"]["KHR_materials_ior"]["ior"],1.5);
        assert!(edited["document"]["extensionsRequired"].as_array().unwrap().iter().any(|v|v=="KHR_materials_ior"));
        let rgba_bytes=artifact["bytes"]["nativeBytes"].as_array().unwrap().iter().map(|n|n.as_u64().unwrap()as u8).collect::<Vec<_>>();
        let render_budget=crate::scene_asset::RenderBudget::default();
        let native=crate::scene_asset::NativeAsset::from_mesh(&source,json!({}),&render_budget,&c).unwrap();
        let reopened=crate::scene_asset::NativeAsset::load(&rgba_bytes,&Value::Null,json!({}),&render_budget,&c).unwrap();
        let frame=|time|crate::scene_asset::NativeView::from_value(&json!({"time":time,"animation":0,"loopAnimation":false,"background":[0,0,0,0],
            "camera":{"projection":"perspective","position":[0.,0.,3.],"target":[0.,0.,0.],"up":[0.,1.,0.],
                "near":0.01,"far":10.,"verticalFovDegrees":55.},
            "lighting":{"ambient":[0.,0.,0.],"hemisphere":[0.,0.,0.],"directional":[{"direction":[0.,0.,1.],"radiance":[1.,1.,1.]}],
                "exposure":1.,"toneMap":"linear"}})).unwrap();
        let mut means=Vec::new();
        for time in [0.,0.25,0.5,0.75,1.]{
            let view=frame(time);
            let authored=native.render(32,32,&view,&render_budget,&c).unwrap();
            let conventional=reopened.render(32,32,&view,&render_budget,&c).unwrap();
            assert_eq!(authored.rgba(),conventional.rgba());
            means.push(authored.rgba().chunks_exact(4).map(|p|u64::from(p[0])).sum::<u64>());
        }
        assert!(means.windows(2).all(|p|p[0]<p[1]));
        let mut legacy=source.clone();
        legacy["materials"][0]["ior"]=json!(0.);
        assert!(encode(&codec,&json!({"actual":legacy}),&mut b,&c).is_err());
        let mut wrong=source;
        wrong["timeline"]["materialChannels"]["channels"][0]["values"][1]=json!([0.75]);
        assert!(encode(&codec,&json!({"actual":wrong}),&mut b,&c).is_err());
    }

    #[test]
    fn ordinary_rig_and_corrective_morph_reopen_with_timed_material_camera_and_environment(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<31);
        let t=|n|json!({"numerator":n,"denominator":1});let a=t(0);let z=t(1);
        let source=json!({"lengthUnit":"m","matrixConvention":"row-major","skinConvention":"world-joint-times-inverse-bind",
            "componentCoordinates":"bind-world","components":[{
                "id":"surface","vertices":[[-1.,-1.,0.],[1.,-1.,0.],[0.,1.,0.]],"triangles":[[0,1,2]],
                "normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],"joint_indices":[[0],[0],[0]],"weights":[[1.],[1.],[1.]],
                "morphTargets":[{"positions":[[0.,0.,0.],[0.,0.,0.],[0.,0.125,0.]]}],"morphWeights":[0.],
                "uv":[[0.,0.],[1.,0.],[0.5,1.]],"material":0}],
            "joints":[{"id":"carrier","parent":null,"translation":[0.,0.,0.],"rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.]}],
            "inverse_bind_matrices":[[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]]],
            "materials":[{"id":"paint","base_color":[0.2,0.6,0.4,1.],"roughness":0.8,
                "baseTexture":{"shape":[1,2,4],"values":[200,100,35,255,140,110,220,255],"offset":[0.125,0.],
                    "sampler":{"min":"nearest","mag":"nearest","wrapS":"clamp","wrapT":"clamp"}}}],
            "timeline":{"units":{"position":"m","time":"s","rotation":"unit-quaternion-xyzw"},"times":[a,z],"duration":z,
                "channels":[
                    {"target":{"kind":"joint","id":"carrier"},"path":"translation","interpolation":"LINEAR","samples":[[0.,0.,0.],[0.125,0.,0.]]},
                    {"target":{"kind":"component","id":"surface"},"path":"weights","interpolation":"CUBICSPLINE","samples":[[[0.],[0.],[0.]],[[0.],[1.],[0.]]]}],
                "materialChannels":{"schema":"asterion.native-material-timeline/1","times":[a,z],"channels":[
                    {"component":"surface","material":0,"property":"base-color-uv-offset","interpolation":"linear","values":[[0.125,0.],[0.25,0.]]}]}},
            "explicitNativeViewCamera":{"width":32,"height":32,"background":[0,0,0,0],
                "camera":{"projection":"perspective","position":[0.,0.,3.],"target":[0.,0.,0.],"up":[0.,1.,0.],
                    "near":0.01,"far":10.,"verticalFovDegrees":55.},
                "dolly":{"schema":"asterion.native-fixed-basis-camera-dolly/1","times":[a,z],"positions":[[0.,0.,3.],[0.,0.125,3.]],"interpolation":"linear"}},
            "explicitNativeViewLighting":{"ambient":[0.,0.,0.],"exposure":1.,"toneMap":"linear",
                "directional":[{"direction":[0.,0.,1.],"radiance":[1.,1.,1.],
                    "radianceTrack":{"schema":"asterion.native-directional-radiance-track/1","times":[a,z],
                        "radiances":[[1.,1.,1.],[0.5,0.5,0.5]],"interpolation":"linear"}}]}});
        assert!(source["timeline"]["coordinatePath"].is_null());
        let program=json!({"schema":"asterion.codec/1","format":"glb","input":"scene"});
        let output=encode(&program,&json!({"scene":source}),&mut b,&c).unwrap();
        let receipt=&output["metadata"];
        assert_eq!(receipt["observedIndependentJointChannels"],1);
        assert_eq!(receipt["observedIndependentMorphChannels"],1);
        assert_eq!(receipt["materialFactorCurveObservation"]["actualChannels"],1);
        assert_eq!(receipt["directLightCurveObservation"]["portableChannels"],1);
        let edited_input=decode(&program,&json!({"bytes":output["bytes"]}),&mut b,&c).unwrap();
        assert_eq!(edited_input["sourceSha256"],output["sha256"]);
        assert_eq!(edited_input["animations"][0]["channels"].as_array().unwrap().len(),3);
        assert_eq!(edited_input["animations"][0]["materialTracks"][0]["path"],
            "/materials/0/pbrMetallicRoughness/baseColorTexture/extensions/KHR_texture_transform/offset");
        assert_eq!(edited_input["animations"][0]["materialTracks"][0]["samples"],json!([[0.125,0.],[0.25,0.]]));
        assert_eq!(edited_input["appearanceAnimation"]["directionalLighting"]["portableTimedRadiance"][0]["radiances"][1],
            json!([0.5,0.5,0.5]));
        assert_eq!(edited_input["appearanceAnimation"]["actualStandardAccessorsReopened"],true);
        let bytes=output["bytes"]["nativeBytes"].as_array().unwrap().iter().map(|v|v.as_u64().unwrap()as u8).collect::<Vec<_>>();
        let render_budget=crate::scene_asset::RenderBudget::default();
        let asset=crate::scene_asset::NativeAsset::load_observed(&bytes,&Value::Null,json!({}),&render_budget,&c,&std::cell::Cell::new(0)).unwrap();
        let view=crate::scene_asset::NativeView::from_value(&json!({"time":0.5,"animation":0,"loopAnimation":false,"background":[0,0,0,0]})).unwrap();
        let frame=asset.render(32,32,&view,&render_budget,&c).unwrap();
        assert_eq!(frame.view()["camera"]["position"][1],0.0625);
        assert_eq!(frame.view()["lighting"]["directional"][0]["radiance"][0],0.75);
        assert!(frame.face_ids().iter().any(|id|*id!=u32::MAX));

        let mut core=source;
        core.as_object_mut().unwrap().remove("explicitNativeViewCamera");
        core.as_object_mut().unwrap().remove("explicitNativeViewLighting");
        core["timeline"].as_object_mut().unwrap().remove("materialChannels");
        let (actual,_)=glb(&core,&mut b,&c).unwrap();
        core["timeline"]["channels"][1]["samples"][1][1][0]=json!(0.75);
        assert!(mechanical_glb::observe_ordinary_scene_bytes(&core,&actual,&mut b,&c).is_err());
    }

    #[test]
    fn ordinary_unrigged_object_animates_directly_with_retained_correctives_and_optics(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let a=json!({"numerator":0,"denominator":1});let z=json!({"numerator":1,"denominator":1});
        let rotation=[0.,0.,f64::from(0.38268343f32),f64::from(0.9238795f32)];
        let source=json!({"components":[{
            "id":"moveable-flap","vertices":[[-0.75,-0.75,0.],[0.75,-0.75,0.],[0.,0.75,0.]],"triangles":[[0,1,2]],
            "normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],"material":0,
            "nodeTransform":{"schema":"asterion.native-component-trs/1","translation":[0.125,0.,0.],"scale":[-1.,1.,1.]},
            "morphTargets":[{"positions":[[0.,0.,0.],[0.,0.,0.],[0.,0.25,0.]]}],"morphWeights":[0.]}],
            "joints":[],"materials":[{"id":"paint","base_color":[0.25,0.5,0.75,1.],"doubleSided":true}],
            "timeline":{"units":{"position":"m","time":"s","rotation":"unit-quaternion-xyzw"},"times":[a,z],"duration":z,
                "channels":[
                    {"target":{"kind":"component","id":"moveable-flap"},"path":"translation","interpolation":"LINEAR","samples":[[0.125,0.,0.],[0.5,0.,0.]]},
                    {"target":{"kind":"component","id":"moveable-flap"},"path":"rotation","interpolation":"LINEAR","samples":[[0.,0.,0.,1.],rotation]},
                    {"target":{"kind":"component","id":"moveable-flap"},"path":"scale","interpolation":"CUBICSPLINE",
                        "samples":[[[0.,0.,0.],[-1.,1.,1.],[0.,0.,0.]],[[0.,0.,0.],[-1.25,1.125,1.],[0.,0.,0.]]]},
                    {"target":{"kind":"component","id":"moveable-flap"},"path":"weights","interpolation":"LINEAR","samples":[[0.],[1.]]}]},
            "explicitNativeViewCamera":{"width":32,"height":32,"background":[0,0,0,0],
                "camera":{"projection":"orthographic","position":[0.,0.,3.],"target":[0.,0.,0.],
                    "up":[0.,1.,0.],"near":0.01,"far":10.,"height":3.}},
            "explicitNativeViewLighting":{"ambient":[0.,0.,0.],"exposure":1.,"toneMap":"linear",
                "directional":[{"direction":[0.,0.,1.],"radiance":[1.,1.,1.]}]}});
        let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"scene"});
        let encoded=encode(&codec,&json!({"scene":source}),&mut b,&c).unwrap();
        let geometry=&encoded["metadata"];
        assert_eq!(geometry["observedDirectComponentTrsChannels"],3);
        assert_eq!(geometry["observedIndependentMorphChannels"],1);
        assert_eq!(geometry["observedIndependentJointChannels"],0);
        let decoded=decode(&codec,&json!({"bytes":encoded["bytes"]}),&mut b,&c).unwrap();
        assert!(decoded["skins"].as_array().unwrap().is_empty());
        assert_eq!(decoded["document"]["nodes"][0]["scale"],json!([-1.,1.,1.]));
        assert!(decoded["document"]["nodes"][0]["matrix"].is_null());
        for track in decoded["animations"][0]["channels"].as_array().unwrap(){
            assert_eq!(track["target"]["node"],0);
        }
        let bytes=encoded["bytes"]["nativeBytes"].as_array().unwrap().iter().map(|v|v.as_u64().unwrap()as u8).collect::<Vec<_>>();
        let render_budget=crate::scene_asset::RenderBudget::default();
        let asset=crate::scene_asset::NativeAsset::load_observed(&bytes,&Value::Null,json!({}),&render_budget,&c,&std::cell::Cell::new(0)).unwrap();
        let view=|t:f64|json!({"time":t,"animation":0,"loopAnimation":false,"background":[0,0,0,0]});
        let first=asset.render(32,32,&crate::scene_asset::NativeView::from_value(&view(0.)).unwrap(),&render_budget,&c).unwrap();
        let mid=asset.render(32,32,&crate::scene_asset::NativeView::from_value(&view(0.5)).unwrap(),&render_budget,&c).unwrap();
        assert_ne!(first.face_ids(),mid.face_ids());
        let mut native_view=view(0.5);
        native_view["camera"]=source["explicitNativeViewCamera"]["camera"].clone();
        native_view["lighting"]=source["explicitNativeViewLighting"].clone();
        let native=crate::scene_asset::rasterize_native_scene(&source,&native_view,32,32,&render_budget,
            &|_,_,_|Err("E_DEPENDENCY: unexpected object fixture media read".into()),&c).unwrap();
        assert_eq!(native.face_ids.as_slice(),mid.face_ids());
        // The mechanical body uses a real final-world solved surface.
        // Ordinary TRS and its intrinsic corrective remain independently
        // editable on the other actor in the very same conventional clip.
        let mut hybrid=source.clone();
        let physical=[[-0.75,-1.,-0.25],[0.75,-1.,-0.25],[0.,-0.125,-0.25]];
        hybrid["components"].as_array_mut().unwrap().push(json!({"id":"simulated-panel","vertices":physical,
            "triangles":[[0,1,2]],"normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],"material":0}));
        hybrid["matrixConvention"]=json!("row-major");hybrid["skinConvention"]=json!("world-joint-times-inverse-bind");
        hybrid["componentCoordinates"]=json!("bind-world");
        let bindings=(0..3).flat_map(|vertex|(0..3).map(move|axis|
            json!({"kind":"component","id":"simulated-panel","vertex":vertex,"axis":axis,"frame":"world","unit":"m"}))).collect::<Vec<_>>();
        let first=physical.into_iter().flatten().collect::<Vec<_>>();
        let last=physical.into_iter().flat_map(|[x,y,z]|[x,y,z+0.125]).collect::<Vec<_>>();
        hybrid["timeline"]["coordinatePath"]=json!({"schema":"asterion.mechanical-coordinate-trajectory/1",
            "interpolation":"linear","bindings":bindings,"states":[{"coordinates":first,"velocity":vec![0.;9]},{"coordinates":last,"velocity":vec![0.;9]}],
            "segments":[{"startTime":0.,"dt":1.,"sourceClock":{"start":a,"end":z,"units":"s"}}]});
        let mixed_codec=json!({"schema":"asterion.codec/1","format":"glb","input":"scene","optionalMechanicalExport":true});
        let mixed=encode(&mixed_codec,&json!({"scene":hybrid}),&mut b,&c).unwrap();
        assert_eq!(mixed["state"],"available");
        let mechanical=&mixed["status"]["morphShading"];
        assert_eq!(mechanical["independentlyReopenedAuthoredComponentChannels"],4);
        assert_eq!(mechanical["componentBounds"][0]["component"],"simulated-panel");
        hybrid["timeline"]["channels"][0]["target"]["id"]=json!("simulated-panel");
        assert!(encode(&mixed_codec,&json!({"scene":hybrid}),&mut b,&c).is_err());
        let mut wrong=source;
        wrong["timeline"]["channels"][2]["samples"][1][1][0]=json!(1.25);
        assert!(glb(&wrong,&mut b,&c).unwrap_err().to_string().contains("singularity"));
    }

    #[test]
    fn ordinary_animated_component_reopens_its_inline_material_without_rebinding_the_original_palette(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let a=json!({"numerator":0,"denominator":1});let z=json!({"numerator":1,"denominator":1});
        let source=json!({"lengthUnit":"m","components":[
            {"id":"panel","vertices":[[-1.,-0.5,0.],[-0.125,-0.5,0.],[-0.5,0.5,0.]],"triangles":[[0,1,2]],
                "material":{"id":"local red","unlit":true,"base_color":[1.,0.,0.,1.]}},
            {"id":"fixed","vertices":[[0.125,-0.5,0.],[1.,-0.5,0.],[0.5,0.5,0.]],"triangles":[[0,1,2]],"material":0}],
            "materials":[{"id":"catalog green","unlit":true,"base_color":[0.,1.,0.,1.]}],
            "timeline":{"units":{"position":"m","time":"s","rotation":"unit-quaternion-xyzw"},"times":[a,z],"duration":z,
                "channels":[{"target":{"kind":"component","id":"panel"},"path":"translation","interpolation":"LINEAR",
                    "samples":[[0.,0.,0.],[0.,0.5,0.]]}]}});
        let program=json!({"schema":"asterion.codec/1","format":"glb","input":"scene"});
        let result=encode(&program,&json!({"scene":source}),&mut b,&c).unwrap();
        let geometry=decode(&program,&json!({"bytes":result["bytes"]}),&mut b,&c).unwrap();
        assert_eq!(geometry["document"]["materials"][0]["name"],"catalog green");
        assert_eq!(geometry["document"]["materials"][1]["name"],"local red");
        assert_eq!(geometry["document"]["meshes"][0]["primitives"][0]["material"],1);
        assert_eq!(geometry["document"]["meshes"][1]["primitives"][0]["material"],0);
        let bytes=result["bytes"]["nativeBytes"].as_array().unwrap().iter().map(|v|v.as_u64().unwrap()as u8).collect::<Vec<_>>();
        let render_budget=crate::scene_asset::RenderBudget::default();
        let authored=crate::scene_asset::NativeAsset::from_mesh(&source,json!({}),&render_budget,&c).unwrap();
        let reopened=crate::scene_asset::NativeAsset::load(&bytes,&Value::Null,json!({}),&render_budget,&c).unwrap();
        let frame=|time|crate::scene_asset::NativeView::from_value(&json!({"time":time,"animation":0,"loopAnimation":false,"background":[0,0,0,0],
            "camera":{"projection":"perspective","position":[0.,0.,3.],"target":[0.,0.,0.],"up":[0.,1.,0.],
                "near":0.01,"far":10.,"verticalFovDegrees":55.},
            "lighting":{"ambient":[0.,0.,0.],"exposure":1.,"toneMap":"linear","directional":[]}})).unwrap();
        let measure=|time|{
            let view=frame(time);
            let native=authored.render(64,64,&view,&render_budget,&c).unwrap();
            let portable=reopened.render(64,64,&view,&render_budget,&c).unwrap();
            assert_eq!(native.rgba(),portable.rgba());
            assert!(portable.rgba().chunks_exact(4).any(|p|p[0]>p[1]&&p[3]==255));
            assert!(portable.rgba().chunks_exact(4).any(|p|p[1]>p[0]&&p[3]==255));
            portable.rgba().to_vec()
        };
        assert_ne!(measure(0.),measure(0.5));
        let mut forged=source;
        forged["components"][1]["material"]=json!(1);
        assert!(encode(&program,&json!({"scene":forged}),&mut b,&c).is_err());
        forged["components"][1]["material"]=json!(0);
        forged["components"][1]["faceMaterials"]=json!([1]);
        assert!(encode(&program,&json!({"scene":forged}),&mut b,&c).is_err());
        forged["components"][1].as_object_mut().unwrap().remove("faceMaterials");
        forged["timeline"]["materialChannels"]=json!({"schema":"asterion.native-material-timeline/1",
            "times":[a,z],"channels":[{"component":"panel","material":1,
                "property":"base-color-linear-rgb","interpolation":"linear",
                "values":[[1.,0.,0.],[0.,0.,1.]]}]});
        let error=encode(&program,&json!({"scene":forged}),&mut b,&c).unwrap_err();
        assert!(error.to_string().contains("native material animation index belongs to the original catalog"));
    }

    #[test]
    fn original_glb_counts_each_retained_animation_using_shared_binary_accessors()->Result<()>{
        fn fixture(clips:usize)->Result<Vec<u8>> {
            let keys=2048usize;let clock_bytes=keys*4;
            let mut bin=Vec::new();
            for key in 0..keys{bin.extend_from_slice(&(key as f32).to_le_bytes());}
            for key in 0..keys{for value in [key as f32,0.,0.]{bin.extend_from_slice(&value.to_le_bytes());}}
            let animations=(0..clips).map(|id|json!({"name":format!("clip-{id}"),
                "channels":[{"sampler":0,"target":{"node":0,"path":"translation"}}],
                "samplers":[{"input":0,"output":1,"interpolation":"LINEAR"}]})).collect::<Vec<_>>();
            let mut doc=serde_json::to_vec(&json!({"asset":{"version":"2.0"},"scene":0,"scenes":[{"nodes":[0]}],
                "nodes":[{}],"animations":animations,"buffers":[{"byteLength":bin.len()}],
                "bufferViews":[{"buffer":0,"byteLength":clock_bytes},
                    {"buffer":0,"byteOffset":clock_bytes,"byteLength":bin.len()-clock_bytes}],
                "accessors":[{"bufferView":0,"componentType":5126,"count":keys,"type":"SCALAR","min":[0],"max":[keys-1]},
                    {"bufferView":1,"componentType":5126,"count":keys,"type":"VEC3"}]}))?;
            doc.resize(doc.len().div_ceil(4)*4,b' ');
            let mut out=b"glTF".to_vec();out.extend_from_slice(&2u32.to_le_bytes());
            out.extend_from_slice(&u32::try_from(28+doc.len()+bin.len())?.to_le_bytes());
            out.extend_from_slice(&u32::try_from(doc.len())?.to_le_bytes());
            out.extend_from_slice(&0x4e4f534au32.to_le_bytes());out.extend(doc);
            out.extend_from_slice(&u32::try_from(bin.len())?.to_le_bytes());
            out.extend_from_slice(&0x004e4942u32.to_le_bytes());out.extend(bin);
            Ok(out)
        }
        let cancel=AtomicBool::new(false);let program=json!({"schema":"asterion.codec/1","format":"glb"});
        let single=fixture(1)?;
        let result=decode(&program,&json!({"bytes":{"nativeBytes":single}}),&mut Budget::new(4<<20,1<<28),&cancel)?;
        assert_eq!(result["animations"][0]["channels"][0]["samples"][2047],json!([2047.,0.,0.]));
        assert_eq!(result["nativeBytes"],json!({"nativeBytes":single}));
        let shared=fixture(4)?;
        let error=decode(&program,&json!({"bytes":{"nativeBytes":shared}}),&mut Budget::new(4<<20,1<<28),&cancel).unwrap_err();
        assert!(error.to_string().contains("retained GLB source projection"));
        let admitted=decode(&program,&json!({"bytes":{"nativeBytes":shared}}),&mut Budget::new(12<<20,1<<28),&cancel)?;
        assert_eq!(admitted["animations"].as_array().unwrap().len(),4);
        assert_eq!(admitted["sourceSha256"],json!(format!("{:x}",Sha256::digest(&shared))));
        Ok(())
    }

    #[test]
    fn ordinary_hinged_assembly_reopens_the_rendered_parent_relationship(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let a=json!({"numerator":0,"denominator":1});let z=json!({"numerator":1,"denominator":1});
        let source=json!({"lengthUnit":"m","components":[
            {"id":"handle","parentComponent":"hinge","nodeTransform":{"schema":"asterion.native-component-trs/1","translation":[0.75,0.,0.]},
                "vertices":[[-0.125,-0.125,0.],[0.125,-0.125,0.],[0.,0.125,0.]],"triangles":[[0,1,2]],"material":0},
            {"id":"hinge","vertices":[[-0.25,-0.5,-0.125],[0.25,-0.5,-0.125],[0.,0.,-0.125]],"triangles":[[0,1,2]],"material":0}],
            "materials":[{"id":"paint","base_color":[0.35,0.65,0.55,1.]}],
            "timeline":{"units":{"position":"m","time":"s","rotation":"unit-quaternion-xyzw"},"times":[a,z],"duration":z,
                "channels":[{"target":{"kind":"component","id":"hinge"},"path":"translation","interpolation":"LINEAR",
                    "samples":[[0.,0.,0.],[0.,0.5,0.]]}]}});
        let program=json!({"schema":"asterion.codec/1","format":"glb","input":"scene"});
        let result=encode(&program,&json!({"scene":source}),&mut b,&c).unwrap();
        let geometry=decode(&program,&json!({"bytes":result["bytes"]}),&mut b,&c).unwrap();
        assert_eq!(geometry["document"]["scenes"][0]["nodes"],json!([1]));
        assert_eq!(geometry["document"]["nodes"][1]["children"],json!([0]));
        assert_eq!(geometry["document"]["nodes"][0]["translation"],json!([0.75,0.,0.]));
        let bytes=result["bytes"]["nativeBytes"].as_array().unwrap().iter().map(|v|v.as_u64().unwrap()as u8).collect::<Vec<_>>();
        let render_budget=crate::scene_asset::RenderBudget::default();
        let reopened=crate::scene_asset::NativeAsset::load(&bytes,&Value::Null,json!({}),&render_budget,&c).unwrap();
        let frame=|time|json!({"time":time,"animation":0,"loopAnimation":false,"background":[0,0,0,0],
            "camera":{"projection":"perspective","position":[0.,0.,3.],"target":[0.,0.,0.],"up":[0.,1.,0.],
                "near":0.01,"far":10.,"verticalFovDegrees":55.},
            "lighting":{"ambient":[0.,0.,0.],"exposure":1.,"toneMap":"linear",
                "directional":[{"direction":[0.,0.,1.],"radiance":[1.,1.,1.]}]}});
        let observe=|time| {
            let frame=frame(time);
            let native=crate::scene_asset::rasterize_native_scene(&source,&frame,64,64,&render_budget,
                &|_,_,_|Err("E_DEPENDENCY: unexpected object fixture media read".into()),&c).unwrap();
            let conventional=reopened.render(64,64,&crate::scene_asset::NativeView::from_value(&frame).unwrap(),&render_budget,&c).unwrap();
            // The child appears first in source order but second in active
            // scene traversal. Compare measured occupied pixels, not renderer
            // local face IDs that can legitimately follow traversal order.
            assert!(native.face_ids.iter().zip(conventional.face_ids()).all(|(a,b)|(*a==u32::MAX)==(*b==u32::MAX)));
            native.face_ids
        };
        assert_ne!(observe(0.0),observe(0.5));
        let mut independent=source.clone();
        independent["components"][0].as_object_mut().unwrap().remove("parentComponent");
        assert!(mechanical_glb::observe_ordinary_scene_bytes(&independent,&bytes,&mut b,&c).is_err());
        let mut staged=source.clone();
        staged.as_object_mut().unwrap().remove("timeline");
        let static_export=encode(&program,&json!({"scene":staged}),&mut b,&c).unwrap();
        assert_eq!(static_export["metadata"]["activeNodes"],2);
        assert_eq!(static_export["metadata"]["actualCoreAnimationObserved"],false);
        let mut conflicting=source.clone();
        conflicting["timeline"]["cloth"]=json!([{"component":"handle","space":"world","deformation":"final",
            "positions":[[[-0.125,-0.125,0.],[0.125,-0.125,0.],[0.,0.125,0.]],
                         [[-0.125,-0.125,0.],[0.125,-0.125,0.],[0.,0.125,0.]]]}]);
        assert!(crate::scene_asset::NativeAsset::from_mesh(&conflicting,json!({}),&render_budget,&c).is_err());
        assert!(encode(&program,&json!({"scene":conflicting}),&mut b,&c).is_err());
        let mut cyclic=source;
        cyclic["components"][1]["parentComponent"]=json!("handle");
        assert!(glb(&cyclic,&mut b,&c).unwrap_err().to_string().contains("cyclic"));
    }

    #[test]
    fn ordinary_material_or_optics_alone_roundtrip_without_fabricated_geometry_tracks(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let boundary=|n|json!({"numerator":n,"denominator":1});let a=boundary(0);let z=boundary(1);
        let base=json!({"components":[{
            "id":"surface","vertices":[[-1.,-1.,0.],[1.,-1.,0.],[0.,1.,0.]],"triangles":[[0,1,2]],
            "normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],"material":0}],
            "materials":[{"id":"paint","base_color":[0.25,0.5,0.75,1.],"roughness":0.8}],
            "timeline":{"units":{"position":"m","time":"s","rotation":"unit-quaternion-xyzw"},"times":[a,z],"duration":z},
            "explicitNativeViewCamera":{"width":32,"height":32,"background":[0,0,0,0],
                "camera":{"projection":"orthographic","position":[0.,0.,3.],"target":[0.,0.,0.],
                    "up":[0.,1.,0.],"near":0.01,"far":10.,"height":3.}},
            "explicitNativeViewLighting":{"ambient":[0.,0.,0.],"exposure":1.,"toneMap":"linear",
                "directional":[{"direction":[0.,0.,1.],"radiance":[1.,1.,1.]}]}});
        let render_budget=crate::scene_asset::RenderBudget::default();
        for kind in ["material","light","camera"]{
            let mut source=base.clone();
            match kind{
                "material"=>source["timeline"]["materialChannels"]=json!({"schema":"asterion.native-material-timeline/1",
                    "times":[a,z],"channels":[{"component":"surface","material":0,"property":"base-color-linear-rgb",
                        "interpolation":"linear","values":[[0.25,0.5,0.75],[0.75,0.25,0.5]]}]}),
                "light"=>source["explicitNativeViewLighting"]["directional"][0]["radianceTrack"]=json!({
                    "schema":"asterion.native-directional-radiance-track/1","times":[a,z],
                    "radiances":[[1.,1.,1.],[0.25,0.25,0.25]],"interpolation":"linear"}),
                "camera"=>source["explicitNativeViewCamera"]["dolly"]=json!({"schema":"asterion.native-fixed-basis-camera-dolly/1",
                    "times":[a,z],"positions":[[0.,0.,3.],[0.25,0.,3.]],"interpolation":"linear"}),
                _=>unreachable!(),
            }
            let (bytes,receipt)=glb(&source,&mut b,&c).unwrap();
            assert_eq!(receipt["appearanceOnlyTimeline"],true);
            assert_eq!(receipt["actualCoreAnimationObserved"],false);
            let ordinary_program=json!({"schema":"asterion.codec/1","format":"glb"});
            let reopened_for_edit=decode(&ordinary_program,&json!({"bytes":{"nativeBytes":bytes}}),&mut b,&c).unwrap();
            assert_eq!(reopened_for_edit["appearanceAnimation"]["actualStandardAccessorsReopened"],true);
            match kind{
                "material"=>{
                    assert!(reopened_for_edit["animations"][0]["channels"].as_array().unwrap().is_empty());
                    // The standard baseColorFactor accessor includes the actual
                    // unchanged alpha; do not compare only three of its lanes.
                    assert_eq!(reopened_for_edit["animations"][0]["materialTracks"][0]["samples"][1],json!([0.75,0.25,0.5,1.0]));
                },
                "light"=>assert_eq!(reopened_for_edit["appearanceAnimation"]["directionalLighting"]["portableTimedRadiance"][0]["radiances"][1],
                    json!([0.25,0.25,0.25])),
                "camera"=>assert_eq!(reopened_for_edit["appearanceAnimation"]["productionCamera"]["cameraDolly"]["positions"][1],
                    json!([0.25,0.,3.])),
                _=>unreachable!(),
            }
            let name=match kind{"material"=>"materialFactorCurveObservation","light"=>"directLightCurveObservation",_=>"productionCameraObservation"};
            assert_eq!(receipt[name]["formedActualAppearanceOnlyClip"],true);
            let reopened=crate::scene_asset::NativeAsset::load_observed(&bytes,&Value::Null,json!({}),&render_budget,&c,&std::cell::Cell::new(0)).unwrap();
            assert_eq!(reopened.describe()["animation"]["clips"][0]["end"],1.);
            let render=|time|->Result<crate::scene_asset::NativeRendered>{
                let view=crate::scene_asset::NativeView::from_value(&json!({"time":time,"animation":0,"loopAnimation":false,"background":[0,0,0,0]}))?;
                reopened.render(32,32,&view,&render_budget,&c)
            };
            let first=render(0.).unwrap();let halfway=render(0.5).unwrap();
            match kind{
                "material"=>assert_ne!(first.rgba(),halfway.rgba()),
                "light"=>assert_eq!(halfway.view()["lighting"]["directional"][0]["radiance"][0],0.625),
                "camera"=>assert_eq!(halfway.view()["camera"]["position"][0],0.125),
                _=>unreachable!(),
            }
            assert!(halfway.face_ids().iter().any(|id|*id!=u32::MAX));
            let original=crate::scene_asset::rasterize_native_scene(&source,&json!({
                "time":0.5,"cameraSourceTime":{"numerator":1,"denominator":2},"animation":0,"loopAnimation":false,
                "camera":source["explicitNativeViewCamera"]["camera"],"cameraDolly":source["explicitNativeViewCamera"]["dolly"],
                "background":[0,0,0,0],"lighting":source["explicitNativeViewLighting"]}),32,32,&render_budget,
                &|_,_,_|Err("E_EVIDENCE: unexpected exterior asset read for ordinary appearance-only fixture".into()),&c).unwrap();
            assert_eq!(original.face_ids.as_slice(),halfway.face_ids());
        }
    }

    #[test]
    fn optional_conventional_geometry_cannot_masquerade_as_native_reflected_lighting(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let scene=json!({"components":[{"material":{"nativeDiffuseReflectance":{
            "schema":"asterion.native-lambertian-reflectance/1","linearRGB":[0.5,0.5,0.5]}}}],
            "explicitNativeViewLighting":{"directionalShadow":{"includeEmissiveSurfaces":true,"diffuseReflectionSamples":4}}});
        let scope=native_optical_export_limit(&scene,&mut b,&c).unwrap();
        assert_eq!(scope["nativeDiffuseReflectorDeclared"],true);
        assert_eq!(scope["nativeReflectedLightRequested"],true);
        assert_eq!(scope["representedByOrdinaryGlb"],false);
        assert!(native_optical_export_limit(&json!({"components":[{"material":0}]}),&mut b,&c).unwrap().is_null());
    }
    #[test]
    fn phase_decoder_projects_only_selected_original_movie_pixels_but_observes_later_exact_keys(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<25,1<<26);
        let t=|n,d|json!({"numerator":n,"denominator":d});
        let frames=vec![vec![0,0,0,255],vec![32,0,0,255],vec![200,0,0,255],vec![255,0,0,255]];
        let bytes=movie(&frames,1,1,&json!([t(1,4),t(1,4),t(1,4),t(1,4)]),&mut b,&c).unwrap();
        let mut program=json!({"schema":"asterion.codec/1","format":"video","maximumFrames":8,"maximumPixels":2,
            "maximumFramePixels":1,"maximumEncodedFrameBytes":4096,"maximumMetadataBytes":1<<20});
        let mut input=json!({"bytes":{"nativeBytes":bytes},"alignment":{"mime":"video/quicktime","startFrame":1,
            "phaseZeroFrame":1,"terminalFrame":3,"periodFrames":2,"cadence":t(1,4),"phaseZeroTime":t(1,4),
            "terminalTime":t(3,4)}});
        // A full decode has four actual pixels and must not silently
        // reinterpret this allowance as two pixels.
        assert!(decode(&program,&input,&mut b,&c).is_err());
        program["phaseAcquisition"]=json!({"width":1,"height":1,"windowFrames":2,"codecFactor":1,"channels":3});
        let admitted=decode(&program,&input,&mut b,&c).unwrap();
        let actual_source=crate::owned_video::decode(&program,&input,&bytes,&mut b,&c).unwrap();
        assert_eq!(actual_source["positions"].as_array().unwrap().len(),4);
        assert_eq!(actual_source["durations"],json!([t(1,4),t(1,4),t(1,4),t(1,4)]));
        assert_eq!(actual_source["native"]["declaredDurations"].as_array().unwrap().len(),4);
        let first=admitted["media"]["values"][0].as_f64().unwrap();
        let second=admitted["media"]["values"][1].as_f64().unwrap();
        assert!((first-(32./127.5-1.)).abs()<1e-6&&(second-(200./127.5-1.)).abs()<1e-6);
        assert_eq!(admitted["observation"]["materializedSourcePixelFrames"],2);
        assert_eq!(admitted["observation"]["transferredRetainedPixelStorage"],true);
        assert_eq!(admitted["observation"]["terminalFrame"],3);
        assert_eq!(admitted["observation"]["endTime"],t(1,2));
        input["alignment"]["terminalTime"]=t(5,8);
        assert!(decode(&program,&input,&mut b,&c).is_err());
    }
    #[test]
    fn conventional_reader_reopens_the_actually_isolated_modern_rig_and_morph(){
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(1<<24,1<<23);
        let id=json!([[1,0,0,0],[0,1,0,0],[0,0,1,0],[0,0,0,1]]);
        for (convention,bind) in [("row-major",json!([[1,0,0,-2],[0,1,0,-3],[0,0,1,-4],[0,0,0,1]])),
                ("column-major",json!([[1,0,0,0],[0,1,0,0],[0,0,1,0],[-2,-3,-4,1]]))]{
            let original=json!({"name":"jacket","vertices":[[0,0,0],[1,0,0],[0,1,0],[2,0,0],[3,0,0],[2,1,0]],
                "triangles":[[0,1,2],[3,4,5]],"faceOwnership":[["body"],["coat"]],
                "joints":[{"id":"sleeve","parent":"root","translation":[2,3,4]},{"id":"irrelevant","parent":"root"},{"id":"root"}],
                "joint_indices":[[1],[1],[1],[0,1],[0,2],[0]],"weights":[[1],[1],[1],[1,0],[0.75,0.25],[1]],
                "inverse_bind_matrices":[bind,id,id],"matrixConvention":convention,
                "material":{"baseColor":[0.25,0.5,0.75,1.],"metallic":0.0,"roughness":0.6},
                "colors":[[0.,0.,0.,1.],[0.,0.,0.,1.],[0.,0.,0.,1.],[1.,0.,0.,1.],[0.,1.,0.,1.],[0.,0.,1.,1.]],
                "morph_targets":[{"id":"sleeve-tighten","positions":[[0.,0.,0.],[0.,0.,0.],[0.,0.,0.],[0.,0.,0.5],[0.,0.,0.],[0.,0.,0.]]}],
                "morph_weights":[0.4]});
            let isolated=crate::owned_element::isolate(&original,&json!("coat"),&mut budget,&cancel).unwrap();
            let (bytes,_)=glb(&isolated,&mut budget,&cancel).unwrap();
            let opened=gltf::Gltf::from_slice(&bytes).unwrap();
            let blob=opened.blob.as_deref().unwrap();
            let mesh=opened.document.meshes().next().unwrap();
            assert_eq!(opened.document.meshes().len(),1);
            assert_eq!(mesh.weights(),Some([0.4f32].as_slice()));
            let primitive=mesh.primitives().next().unwrap();
            assert_eq!(primitive.material().pbr_metallic_roughness().base_color_factor(),[0.25,0.5,0.75,1.0]);
            let reader=primitive.reader(|_|Some(blob));
            assert_eq!(reader.read_positions().unwrap().collect::<Vec<_>>(),vec![[2.,0.,0.],[3.,0.,0.],[2.,1.,0.]]);
            assert_eq!(reader.read_indices().unwrap().into_u32().collect::<Vec<_>>(),vec![0,1,2]);
            assert_eq!(reader.read_colors(0).unwrap().into_rgba_f32().next(),Some([1.,0.,0.,1.]));
            assert_eq!(reader.read_joints(0).unwrap().into_u16().collect::<Vec<_>>(),vec![[1,0,0,0],[1,0,0,0],[1,0,0,0]]);
            assert_eq!(reader.read_weights(0).unwrap().into_f32().collect::<Vec<_>>(),vec![[1.,0.,0.,0.],[0.75,0.25,0.,0.],[1.,0.,0.,0.]]);
            assert_eq!(reader.read_morph_targets().next().unwrap().0.unwrap().next(),Some([0.,0.,0.5]));
            let skin=opened.document.skins().next().unwrap();
            let joints=skin.joints().collect::<Vec<_>>();
            assert_eq!(joints.iter().map(|j|j.name().unwrap()).collect::<Vec<_>>(),vec!["root","sleeve"]);
            assert_eq!(joints[0].children().next().unwrap().index(),joints[1].index());
            let inverse=skin.reader(|_|Some(blob)).read_inverse_bind_matrices().unwrap().collect::<Vec<_>>();
            assert_eq!(inverse[1][3],[-2.,-3.,-4.,1.]);
        }
    }

    #[test]
    fn portable_morph_roster_uses_actual_resource_grant_not_256_targets(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let width=257usize;
        let targets=(0..width).map(|i|json!({"positions":[[0.,0.,0.],[0.,0.,0.],[0.,(i+1)as f32/1024.,0.]]})).collect::<Vec<_>>();
        let mut final_weights=vec![0f32;width];final_weights[width-1]=0.75;
        let a=json!({"numerator":0,"denominator":1});let z=json!({"numerator":1,"denominator":1});
        let source=json!({"components":[{
            "id":"surface","vertices":[[-0.75,-0.75,0.],[0.75,-0.75,0.],[0.,0.75,0.]],"triangles":[[0,1,2]],
            "normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],"material":0,
            "morphTargets":targets,"morphWeights":vec![0f32;width]}],
            "joints":[],"materials":[{"id":"paint","base_color":[0.25,0.5,0.75,1.],"doubleSided":true}],
            "timeline":{"units":{"position":"m","time":"s","rotation":"unit-quaternion-xyzw"},"times":[a,z],"duration":z,
                "channels":[{"target":{"kind":"component","id":"surface"},"path":"weights","interpolation":"LINEAR","samples":[vec![0f32;width],final_weights]}]}});
        let (bytes,_)=glb(&source,&mut b,&c).unwrap();
        let opened=gltf::Gltf::from_slice(&bytes).unwrap();let blob=opened.blob.as_deref().unwrap();
        let mesh=opened.document.meshes().next().unwrap();
        assert_eq!(mesh.weights().unwrap().len(),width);
        let primitive=mesh.primitives().next().unwrap();let reader=primitive.reader(|_|Some(blob));
        assert_eq!(reader.read_morph_targets().len(),width);
        assert_eq!(reader.read_morph_targets().last().unwrap().0.unwrap().last(),Some([0.,257./1024.,0.]));
        let ch=opened.document.animations().next().unwrap().channels().next().unwrap();
        let weights=match ch.reader(|_|Some(blob)).read_outputs().unwrap(){
            gltf::animation::util::ReadOutputs::MorphTargetWeights(w)=>w.into_f32().collect::<Vec<_>>(),
            _=>panic!("expected complete morph weights")};
        assert_eq!(weights.len(),2*width);assert_eq!(weights[2*width-1],0.75);
    }

    #[test]
    fn observed_finite_glb_retains_later_named_parent_original_axis_and_channel_clock(){
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(1<<24,1<<27);
        let r=|n,d|json!({"numerator":n,"denominator":d});
        let unit=json!([[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]]);
        let rotation=|radians:f64|json!([0.,0.,(radians*0.5).sin(),(radians*0.5).cos()]);
        let mut original=json!({"lengthUnit":"m","matrixConvention":"column-major",
            "joints":[{"id":"forearm","parent":"root","translation":[1.,0.,0.],"axis":[0.,0.,1.],"angle":0.2,"limits":[-1.,1.]},
                {"id":"root"}],"inverse_bind_matrices":[[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[-1.,0.,0.,1.]],unit],
            "components":[{"id":"skin","vertices":[[1.,0.,0.],[2.,0.,0.],[1.,1.,0.]],"triangles":[[0,1,2]],
                "joint_indices":[[0],[0],[0]],"weights":[[1.],[1.],[1.]]}],
            "materials":[],"timeline":{"periodic":false,"cloth":[],"times":[r(0,1),r(1,1)],"duration":r(1,1),
                "sourcePins":[{"namespace":"signed-k06","revision":"verified","operation":"motion.sample-observed-interval","system":"wrist"}],
                "channels":[{"target":{"kind":"joint","id":"forearm"},"path":"rotation","interpolation":"LINEAR",
                    "clock":{"timeUnit":"s","encoding":"rational"},"times":[r(0,1),r(1,3),r(1,1)],
                    "samples":[rotation(0.2),rotation(0.4),rotation(0.6)]}]}});
        let program=json!({"schema":"asterion.codec/1","format":"glb","input":"media","optionalObservedFiniteExport":true});
        let rejected=encode(&program,&json!({"media":original.clone()}),&mut budget,&cancel).unwrap();
        assert_eq!(rejected["state"],"unavailable");
        assert!(rejected["artifact"].is_null());
        assert_eq!(original["timeline"]["channels"][0]["times"][1],r(1,3));
        original["timeline"]["channels"][0]["times"][1]=r(1,4);
        let result=encode(&program,&json!({"media":original.clone()}),&mut budget,&cancel).unwrap();
        assert_eq!(result["state"],"available");
        let bytes=result["artifact"]["bytes"]["nativeBytes"].as_array().unwrap().iter()
            .map(|n|u8::try_from(n.as_u64().unwrap()).unwrap()).collect::<Vec<_>>();
        let opened=gltf::Gltf::from_slice(&bytes).unwrap();
        let nodes=opened.document.nodes().collect::<Vec<_>>();
        assert_eq!(nodes[2].name(),Some("root"));
        assert_eq!(nodes[2].children().next().unwrap().index(),1);
        assert!((f64::from(nodes[1].transform().decomposed().1[2])-0.1f64.sin()).abs()<2e-7);
        let binding=opened.document.skins().next().unwrap();
        assert_eq!(binding.joints().next().unwrap().index(),1);
        assert_eq!(binding.reader(|_|opened.blob.as_deref()).read_inverse_bind_matrices().unwrap().next().unwrap()[3],[-1.,0.,0.,1.]);
        let curve=opened.document.animations().next().unwrap().channels().next().unwrap();
        assert_eq!(curve.reader(|_|opened.blob.as_deref()).read_inputs().unwrap().collect::<Vec<_>>(),[0.,0.25,1.]);

        // The independently observed finite E04 component-scale lane is a
        // standard local TRS lane. Reopen it beside the untouched native rig
        // rather than dropping it at the finite exporter dispatch.
        original["components"].as_array_mut().unwrap().push(json!({"id":"lantern",
            "vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]],"triangles":[[0,1,2]]}));
        original["timeline"]["sourcePins"].as_array_mut().unwrap().push(json!({
            "namespace":"signed-scale-k06","revision":"verified-original","operation":"motion.sample-observed-interval","system":"lantern-scale"}));
        original["timeline"]["channels"].as_array_mut().unwrap().push(json!({
            "target":{"kind":"component","id":"lantern"},"path":"scale","interpolation":"LINEAR",
            "clock":{"timeUnit":"s","encoding":"rational"},"times":[r(0,1),r(1,2),r(1,1)],
            "samples":[[1.,1.,1.],[1.5,0.75,1.25],[1.25,1.,1.5]]}));
        let encoded=encode(&program,&json!({"media":original.clone()}),&mut budget,&cancel).unwrap();
        assert_eq!(encoded["state"],"available");
        let binary=encoded["artifact"]["bytes"]["nativeBytes"].as_array().unwrap().iter()
            .map(|n|u8::try_from(n.as_u64().unwrap()).unwrap()).collect::<Vec<_>>();
        let scene=gltf::Gltf::from_slice(&binary).unwrap();
        let animation=scene.document.animations().next().unwrap();
        assert_eq!(animation.channels().count(),2);
        let scaled=animation.channels().find(|lane|lane.target().node().name()==Some("lantern")).unwrap();
        assert_eq!(scaled.target().property(),gltf::animation::Property::Scale);
        let reader=scaled.reader(|_|scene.blob.as_deref());
        assert_eq!(reader.read_inputs().unwrap().collect::<Vec<_>>(),[0.,0.5,1.]);
        let Some(gltf::animation::util::ReadOutputs::Scales(values))=reader.read_outputs()else{panic!("actual reopened local scale accessor");};
        assert_eq!(values.collect::<Vec<_>>(),[[1.,1.,1.],[1.5,0.75,1.25],[1.25,1.,1.5]]);
        original["timeline"]["channels"][1]["times"][1]=r(1,3);
        let fractional=encode(&program,&json!({"media":original}),&mut budget,&cancel).unwrap();
        assert_eq!(fractional["state"],"unavailable");
        assert!(fractional["artifact"].is_null());
    }

    #[test]
    fn geometry_only_components_export_without_inventing_material_authority(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<24,1<<25);
        let source=json!({"components":[{"id":"surface","vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]],
            "triangles":[[0,1,2]]}]});
        let (bytes,_)=glb(&source,&mut b,&c).unwrap();
        let opened=gltf::Gltf::from_slice(&bytes).unwrap();
        assert_eq!(opened.document.materials().len(),0);
        let primitive=opened.document.meshes().next().unwrap().primitives().next().unwrap();
        assert_eq!(primitive.material().index(),None);
        for (field,invalid) in [("material",json!(0)),("faceMaterials",json!([0])),
            ("material",json!("unavailable"))]{
            let mut candidate=source.clone();
            candidate["components"][0][field]=invalid;
            assert!(glb(&candidate,&mut Budget::new(1<<24,1<<25),&c).is_err());
        }
        let mut malformed=source;
        malformed["materials"]=Value::Null;
        assert!(glb(&malformed,&mut Budget::new(1<<24,1<<25),&c).is_err());
    }

    #[test]
    fn missing_flat_authority_does_not_export_an_invented_rig(){
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(1<<20,1<<20);
        let data=json!({"vertices":[[0,0,0],[1,0,0],[0,1,0]],"faces":[[0,1,2]],"joints":[{"id":"root"}],
            "matrixConvention":"row-major","joint_indices":[[0],[0],[0]],"weights":[[1],[1],[1]]});
        let before=budget.live_bytes;
        assert!(glb(&data,&mut budget,&cancel).is_err());
        assert_eq!(budget.live_bytes,before);
    }

    #[test]
    fn mechanical_timeline_is_not_silently_discarded_even_with_other_channels() {
        let c=AtomicBool::new(false);
        let mut budget=Budget::new(1<<20,1<<20);
        for channels in [json!([]),json!([{"target":{"kind":"joint","id":"wrist"}}])] {
            let source=json!({"timeline":{"channels":channels,"coordinatePath":{
                "schema":"asterion.mechanical-coordinate-trajectory/1",
                "interpolation":"unhandled-source-path",
                "states":[{"coordinates":[0.]},{"coordinates":[1.]}]
            }}});
            let error=glb(&source,&mut budget,&c).unwrap_err();
            assert!(error.to_string().contains("equivalent GLB encoding"));
        }
    }
}

#[cfg(test)]
mod wp04_lossless_source_tests{
    use super::*;
    #[test]
    fn compressed_audio_admits_packet_clock_and_moves_exact_stereo_samples() -> Result<()> {
        let c=AtomicBool::new(false);
        let mut encode_budget=Budget::new(1<<24,1<<27);
        let input_values=(0..32).map(|i|if i<16{-0.5}else{0.25}).collect::<Vec<_>>();
        let original=flac(&json!({"layout":"NCT","bitDepth":16,"sampleRate":8_000,"blockSize":16,"predictorOrder":1}),
            &json!({"shape":[1,2,16],"values":input_values}),&mut encode_budget,&c)?;
        let program=json!({"schema":"asterion.codec/1","format":"audio",
            "maximumFrames":16,"maximumChannels":2,"maximumPacketFrames":4096});
        let input=json!({"bytes":{"nativeBytes":original}});
        let mut b=Budget::new(1<<24,1<<27);
        b.reserve(31)?;
        let result=decode(&program,&input,&mut b,&c)?;
        assert_eq!(result["audio"],json!({"shape":[1,2,16],"values":input_values}));
        assert_eq!(result["sampleRate"],8_000);
        assert_eq!(result["sourceSha256"],format!("{:x}",Sha256::digest(&original)));
        let clocks=result["native"]["packets"].as_array().expect("actual packet clock");
        assert_eq!(clocks.len(),1);
        assert_eq!(clocks[0]["firstSample"],0);
        assert_eq!(clocks[0]["decodedSamples"],16);
        assert_eq!(b.live_bytes,31+8192+4096+32*std::mem::size_of::<Value>()as u64);
        assert!(b.peak_bytes>b.live_bytes);

        let mut tight=Budget::new(b.peak_bytes-1,1<<27);
        tight.reserve(31)?;
        assert!(decode(&program,&input,&mut tight,&c).is_err());
        assert_eq!(tight.live_bytes,31);
        assert!(tight.work>0);

        let mut mismatch=program.clone();
        mismatch["maximumFrames"]=json!(15);
        assert!(decode(&mismatch,&input,&mut tight,&c).is_err());
        assert_eq!(tight.live_bytes,31);
        Ok(())
    }

    #[test]
    fn conventional_wav_admits_exact_planar_output_and_releases_decode_scratch() -> Result<()> {
        let c=AtomicBool::new(false);
        let mut raw=Cursor::new(Vec::new());
        let spec=hound::WavSpec{channels:2,sample_rate:8_000,bits_per_sample:16,sample_format:hound::SampleFormat::Int};
        {
            let mut writer=hound::WavWriter::new(&mut raw,spec)?;
            for sample in [-32_768i16,16_384,8_192,-8_192]{writer.write_sample(sample)?;}
            writer.finalize()?;
        }
        let bytes=raw.into_inner();
        let program=json!({"schema":"asterion.codec/1","format":"wav"});
        let input=json!({"bytes":{"nativeBytes":bytes}});
        let mut b=Budget::new(1<<20,1<<20);
        b.reserve(31)?;
        let decoded=decode(&program,&input,&mut b,&c)?;
        assert_eq!(decoded["audio"],json!({"shape":[1,2,2],"values":[-1.,0.25,0.5,-0.25]}));
        assert_eq!(decoded["sampleRate"],8_000);
        assert_eq!(decoded["sourceSha256"],format!("{:x}",Sha256::digest(&bytes)));
        assert_eq!(b.live_bytes,31+4096+4*std::mem::size_of::<Value>()as u64);
        assert_eq!(b.peak_bytes,b.live_bytes+bytes.len()as u64);

        let mut tight=Budget::new(b.peak_bytes-1,1<<20);
        tight.reserve(31)?;
        assert!(decode(&program,&input,&mut tight,&c).is_err());
        assert_eq!(tight.live_bytes,31);
        assert!(tight.work>0);

        let short=&bytes[..bytes.len()-1];
        let mut truncated=Budget::new(1<<20,1<<20);
        truncated.reserve(31)?;
        assert!(decode(&program,&json!({"bytes":short}),&mut truncated,&c).is_err());
        assert_eq!(truncated.live_bytes,31);
        assert!(truncated.work>0);

        let mut invalid=Budget::new(1<<20,1<<20);
        invalid.reserve(31)?;
        assert!(decode(&program,&json!({"bytes":[82,73,70,256]}),&mut invalid,&c).is_err());
        assert_eq!(invalid.live_bytes,31);
        assert!(invalid.work>0);

        let cancelled=AtomicBool::new(true);
        assert!(decode(&program,&input,&mut invalid,&cancelled).is_err());
        assert_eq!(invalid.live_bytes,31);
        Ok(())
    }

    #[test]
    fn ordinary_png_witness_binds_actual_quantized_rgba_before_encoding(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<24,1<<24);
        let p=json!({"schema":"asterion.codec/1","format":"png","layout":"NCHW","input":"media",
            "sampleDomain":"signed-unit","nativeRasterObservation":true});
        let input=json!({"media":{"shape":[1,3,1,2],"values":[1.,-1.,-1.,0.,-1.,1.]}});
        let result=encode(&p,&input,&mut b,&c).unwrap();
        let pixels=[255u8,0,0,255,0,128,255,255];
        assert_eq!(result["metadata"],json!({"schema":"asterion.owned-native-rgba8-raster/1",
            "width":2,"height":1,"rgbaSha256":format!("{:x}",Sha256::digest(pixels))}));
        assert_ne!(result["sha256"],result["metadata"]["rgbaSha256"]);
    }

    #[test]
    fn finite_spatial_schedule_can_override_the_default_infinite_apng_loop(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<24,1<<24);
        let program=json!({"schema":"asterion.codec/1","format":"apng","layout":"RGBA8","input":"media",
            "plays":0,"playCountInput":"plays"});
        let input=json!({"media":{"width":1,"height":1,"frames":[[0,0,0,255],[255,255,255,255]]},
            "durations":[{"numerator":1,"denominator":20},{"numerator":1,"denominator":20}],"plays":1});
        let result=encode(&program,&input,&mut b,&c).unwrap();
        assert_eq!(result["metadata"]["decodedPlayCount"],1);
    }
    #[test]
    fn d10_ordinary_ugoira_reopens_180_exact_total_balanced_frames()->Result<()>{
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<28,1<<29);
        let frames=(0u8..180).map(|v|vec![v,0,255-v,255]).collect::<Vec<_>>();
        let input=json!({"media":{"width":1,"height":1,"frames":frames},
            "durations":vec![json!({"numerator":1,"denominator":30});180]});
        let mut program=json!({"schema":"asterion.codec/1","format":"ugoira","layout":"RGBA8","input":"media"});
        assert!(encode(&program,&input,&mut b,&c).is_err());
        program["ugoiraClock"]=json!("exact-total-nearest-millisecond");
        let output=encode(&program,&input,&mut b,&c)?;
        let proof=&output["metadata"];
        assert_eq!(proof["decodedFrames"],180);
        assert_eq!(proof["decodedOrderedRgba"],"exact");
        assert_eq!(proof["sourcePlaybackClock"]["exactSourceTotalMilliseconds"],6000);
        assert_eq!(proof["exactRationalDelays"],false);
        let bytes=output["bytes"]["nativeBytes"].as_array().unwrap().iter().map(|v|v.as_u64().unwrap() as u8).collect::<Vec<_>>();
        let mut archive=zip::ZipArchive::new(std::io::Cursor::new(bytes))?;
        let file=archive.by_name("animation.json")?;
        let timetable:Value=serde_json::from_reader(file)?;
        let mut accumulated=0i64;
        for (i,frame) in timetable["frames"].as_array().unwrap().iter().enumerate(){
            assert_eq!(frame["file"],format!("{i:08}.png"));
            accumulated+=frame["delay"].as_i64().unwrap();
            assert!((3*accumulated-(i64::try_from(i)?+1)*100).abs()*2<=3);
        }
        assert_eq!(accumulated,6000);
        Ok(())
    }

    #[test]
    fn decoded_frame_clock_and_pixels_are_checked_for_each_lossless_container(){
        let c=AtomicBool::new(false);
        let durations=json!([{"numerator":1,"denominator":20},{"numerator":3,"denominator":100}]);
        let frames=vec![vec![255,0,0,255],vec![0,255,0,255]];
        let input=json!({"media":{"width":1,"height":1,"frames":frames},"durations":durations});
        for format in ["apng","ugoira","mov"]{
            let mut b=Budget::new(1<<24,1<<24);
            let output=encode(&json!({"schema":"asterion.codec/1","format":format,"layout":"RGBA8","input":"media","plays":2}),&input,&mut b,&c).unwrap();
            assert_eq!(output["metadata"]["decodedOrderedRgba"],"exact");
            assert_eq!(output["metadata"]["decodedOrderedTiming"],"exact-rational");
            let bytes=output["bytes"]["nativeBytes"].as_array().unwrap().iter().map(|value|value.as_u64().unwrap()as u8).collect::<Vec<_>>();
            let incorrect=json!([{"numerator":3,"denominator":100},{"numerator":1,"denominator":20}]);
            assert!(crate::owned_video::verify_lossless_export(format,&bytes,&frames,1,1,&incorrect,2,&mut b,&c).is_err());
            // The second independently presented frame must be checked too.
            let mut altered=frames.clone();altered[1][0]^=1;
            assert!(crate::owned_video::verify_lossless_export(format,&bytes,&altered,1,1,&durations,2,&mut b,&c).is_err());
            assert!(crate::owned_video::verify_lossless_export(format,&bytes[..bytes.len()/2],&frames,1,1,&durations,2,&mut b,&c).is_err());
        }
    }
}

/// Replace a declared space/time intersection without re-quantization or
/// per-sample tensor clones through the interpreter. Generic numeric samples
/// remain in their exact native representation; playback encoding is separate.
pub(crate) fn splice_animation(request:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(0,c)?;
    let previous=&request["previous"];let proposed=&request["proposed"];
    let axes=proposed["shape"].as_array().filter(|v|v.len()==5).ok_or("E_TYPE: NCTHW correction tensor")?;
    if previous["shape"]!=proposed["shape"]{return Err("E_TYPE: animation correction tensor shape differs".into());}
    let mut dimensions=[0usize;5];
    for(index,axis)in axes.iter().enumerate(){
        dimensions[index]=usize::try_from(axis.as_u64().filter(|n|*n>0).ok_or("E_TYPE: positive animation axis")?)?;
    }
    let [batch,channels,frames,height,width]=dimensions;
    if batch!=1{return Err("E_TYPE: correction must identify one complete native animation".into());}
    let plane=byte_extent(&[height,width])?;
    let count=byte_extent(&[channels,frames,plane])?;
    let start=integer(request,"firstFrame")?;let end=integer(request,"lastFrameExclusive")?;
    if start>=end||end>frames{return Err("E_RANGE: animation correction frame window".into());}
    let proposed=proposed["values"].as_array().filter(|a|a.len()==count).ok_or("E_TYPE: proposed native samples")?;
    let previous=previous["values"].as_array().filter(|a|a.len()==count).ok_or("E_TYPE: previous native samples")?;
    let mask=|value:&Value|->Result<()>{
        if value["shape"]!=json!([height,width]){return Err("E_TYPE: animation pixel-mask extent".into());}
        Ok(())
    };
    fn bits(value:&Value,plane:usize)->Result<&[Value]>{
        Ok(value.as_array().filter(|v|v.len()==plane).ok_or("E_TYPE: complete animation pixel mask")?)
    }
    mask(&request["region"])?;
    let region=bits(&request["region"]["values"],plane)?;
    let protection=&request["protection"];
    let protection=if protection.is_null(){None}else{mask(protection)?;Some(bits(&protection["values"],plane)?)};
    let optional=|key:&str|->Result<Option<&[Value]>>{
        let field=&request[key];
        if field.is_null(){Ok(None)}else{Ok(Some(bits(field,plane)?))}
    };
    let earlier=optional("earlierEditable")?;let current=optional("currentEditable")?;
    if request["requirePriorEditable"]==true&&earlier.is_none(){
        return Err("E_SCOPE: short animation correction lacks the signed prior editable domain".into());
    }
    let admitted=count.checked_add(plane.checked_mul(2).ok_or("E_LIMIT: animation correction masks")?)
        .and_then(|n|n.checked_mul(64)).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: animation correction output")?;
    b.reserve(u64::try_from(admitted)?)?;
    let mut editable=Vec::new();editable.try_reserve_exact(plane)?;
    let mut active=Vec::new();active.try_reserve_exact(plane)?;
    let read=|field:Option<&[Value]>,i:usize,default:bool|->Result<bool>{
        match field{Some(mask)=>Ok(mask[i].as_bool().ok_or("E_TYPE: boolean animation mask")?),None=>Ok(default)}
    };
    for base in (0..plane).step_by(4096){
        let stop=plane.min(base.saturating_add(4096));b.charge(u64::try_from(stop-base)?*12,c)?;
        for i in base..stop{
            let writable=read(earlier,i,true)? & read(current,i,true)? & !read(protection,i,false)?;
            active.push(writable & read(Some(region),i,false)?);
            editable.push(Value::Bool(writable));
        }
    }
    let mut values=Vec::new();values.try_reserve_exact(count)?;
    for (index,(old,new)) in previous.iter().zip(proposed).enumerate(){
        if index%4096==0{b.charge(u64::try_from((count-index).min(4096))?*8,c)?;}
        let frame=(index/plane)%frames;
        let writable=frame>=start&&frame<end&&active[index%plane];
        // Motion-bound artwork was already solved and independently verified
        // on the actual proposal. Check rather than modifying that raster
        // after verification, so its native correspondence and receipts
        // continue to describe the actual published result.
        let observe=request["observeOnly"]==true;
        if observe&&!writable&&number(old)?.to_bits()!=number(new)?.to_bits(){
            return Err("E_SCOPE: Motion-bound appearance proposal changes protected or unaffected native pixels".into());
        }
        let sample=if writable||observe{new}else{old};
        number(sample)?;
        values.push(sample.clone());
    }
    let mut result=json!({"media":{"shape":dimensions,"values":null},"editable":null});
    result["media"]["values"]=Value::Array(values);
    result["editable"]=Value::Array(editable);
    Ok(result)
}

#[cfg(test)]
mod native_mov_playback_tests{
    use super::*;
    #[test]
    fn png_in_mov_playback_selects_the_actual_track_clock_and_reads_only_one_picture(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<24,1<<23);
        let bytes=movie(&[vec![255,0,0,255],vec![0,255,0,255]],1,1,
            &json!([{"numerator":1,"denominator":24},{"numerator":1,"denominator":12}]),&mut b,&c).unwrap();
        let picture=|time|crate::owned_video::movie_preview(std::io::Cursor::new(&bytes),bytes.len()as u64,Some(time),&Value::Null,
            1<<20,64,&mut Budget::new(1<<24,1<<23),&c).unwrap();
        assert_eq!(picture(41).1.unwrap().get_pixel(0,0).0,[255,0,0,255]);
        let (info,green)=picture(42);
        assert_eq!(info["durationMs"],125);
        assert_eq!(green.unwrap().get_pixel(0,0).0,[0,255,0,255]);
        assert_eq!(picture(999).1.unwrap().get_pixel(0,0).0,[0,255,0,255]);
    }
}
