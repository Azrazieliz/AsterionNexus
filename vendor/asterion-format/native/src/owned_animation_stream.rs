//! APNG materialization over already authenticated, independently readable
//! journal PNG pictures. No whole-animation raster or encoded byte array.
use crate::{operative::{field,Budget,tasks::{TaskReadBinding,TaskOutputWriter}},Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
#[path="owned_animation_ugoira_stream.rs"]mod ugoira;
#[path="owned_animation_playback_paint.rs"]mod playback_paint;
use playback_paint::PlaybackPaint;

fn count(value:&Value)->Result<usize>{Ok(usize::try_from(value.as_u64().ok_or("E_TYPE: animation stream extent")?)?)}
fn frame_source<'a>(frames:Option<&[(&'a str,&'a crate::operative::tasks::Artifact)]>,
    index:usize,row:&'a Value,binding:&'a TaskReadBinding)->Result<(&'a str,&'a crate::operative::tasks::Artifact)>{
    if let Some(frames)=frames{return frames.get(index).copied().ok_or_else(||"E_EVIDENCE: exact indexed frame absent".into());}
    let handle=&row["retained"];
    Ok((field(handle,"artifact")?,binding.actual_handle(handle)?))
}

fn chunk(writer:&mut TaskOutputWriter,kind:&[u8;4],prefix:&[u8],data:&[u8],b:&mut Budget<'_>)->Result<()>{
    let size=prefix.len().checked_add(data.len()).ok_or("E_LIMIT: streamed APNG chunk")?;
    b.charge(u64::try_from(size)?.checked_mul(8).and_then(|n|n.checked_add(32)).ok_or("E_LIMIT: APNG CRC work")?,0)?;
    let mut crc=0xffff_ffffu32;
    for octet in kind.iter().chain(prefix).chain(data){
        crc^=u32::from(*octet);
        for _ in 0..8{crc=(crc>>1)^(0xedb8_8320&0u32.wrapping_sub(crc&1));}
    }
    writer.write(&u32::try_from(size)?.to_be_bytes(),b)?;
    writer.write(kind,b)?;
    if !prefix.is_empty(){writer.write(prefix,b)?;}
    if !data.is_empty(){writer.write(data,b)?;}
    writer.write(&(!crc).to_be_bytes(),b)
}
fn take_sequence(sequence:&mut u32)->Result<[u8;4]>{
    let number=sequence.to_be_bytes();
    *sequence=sequence.checked_add(1).ok_or("E_LIMIT: exact APNG sequence")?;
    Ok(number)
}
fn png_span(bytes:&[u8],offset:usize)->Result<(&[u8],&[u8],usize)>{
    let head=offset.checked_add(8).ok_or("E_LIMIT: retained PNG offset")?;
    let header=bytes.get(offset..head).ok_or("E_TRUNCATED: retained PNG header")?;
    let extent=usize::try_from(u32::from_be_bytes(header[..4].try_into()?))?;
    let end=head.checked_add(extent).ok_or("E_LIMIT: retained PNG extent")?;
    let next=end.checked_add(4).filter(|n|*n<=bytes.len()).ok_or("E_TRUNCATED: retained PNG data")?;
    Ok((&header[4..8],&bytes[head..end],next))
}

// Release an operation-local grant on every Result path, without
// refunding shared work/reads already consumed by that operation.
fn with_decode_reservation<'a,T>(b:&mut Budget<'a>,bytes:u64,minimum:u64,
    f:impl FnOnce(&mut Budget<'a>)->Result<T>)->Result<T>{
    let prior=b.limits.memory_bytes;
    b.limits.memory_bytes=prior.checked_sub(bytes).filter(|left|*left>=minimum)
        .ok_or("E_RESOURCE_EXHAUSTED: simultaneously retained APNG workspace")?;
    let result=f(b);
    b.limits.memory_bytes=prior;
    result
}

fn encode_movie(program:&Value,inputs:&Value,binding:&TaskReadBinding,namespace:&str,revision:&str,b:&mut Budget<'_>)->Result<Value>{
    let media=&inputs["media"];
    if media["schema"]!="asterion.native-animation-frames/1"||media["plays"]!=1{
        return Err("E_TYPE: conventional retained MOV has one pass, not an embedded repeat count".into());
    }
    let max_frames=count(&program["maximumFrames"])?;
    let max_pixels=count(&program["maximumFramePixels"])?;
    let frames=media["frames"].as_array().filter(|v|!v.is_empty()&&v.len()<=max_frames)
        .ok_or("E_LIMIT: actual MOV frame records")?;
    let width=count(&media["width"])?;let height=count(&media["height"])?;
    let pixels=width.checked_mul(height).filter(|n|*n>0&&*n<=max_pixels)
        .ok_or("E_LIMIT: actual MOV raster geometry")?;
    let cap=count(&program["maximumEncodedFrameBytes"])?;
    let metadata_grant=frames.len().checked_mul(64).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: MOV index extent")?;
    let memory=b.limits.memory_bytes;
    let per_frame=if frames.iter().any(|row|!row["journal"].is_null()){768}else{512};
    let live=u64::try_from(frames.len().checked_mul(per_frame).and_then(|n|n.checked_add(metadata_grant.checked_mul(3)?))
        .ok_or("E_LIMIT: coexistence of MOV table and authenticated frame rows")?)?;
    let live=live.checked_add(PlaybackPaint::workspace(&media["temporalPaintComparison"])?)
        .ok_or("E_LIMIT: MOV and independent paint cohort workspace")?;
    b.limits.memory_bytes=memory.checked_sub(live).filter(|n|*n>=16<<20)
        .ok_or("E_RESOURCE_EXHAUSTED: actual MOV writer and observation workspace")?;
    let result=(||->Result<Value>{
        b.charge(u64::try_from(frames.len())?.checked_mul(128).ok_or("E_LIMIT: exact MOV sample table work")?,0)?;
        let sources=binding.indexed_frame_sources(frames,b)?;
        let canvas=(u32::try_from(width)?,u32::try_from(height)?);
        let mut paint=PlaybackPaint::read(&media["temporalPaintComparison"],canvas,frames.len(),b)?;
        let schedule=Value::Array(frames.iter().map(|frame|->Result<Value>{
            let(n,d)=crate::owned_codec::rational(&frame["duration"])?;
            Ok(json!({"numerator":n,"denominator":d}))
        }).collect::<Result<Vec<_>>>()?);
        let (scale,ticks,duration)=crate::owned_codec::movie_clock(frames.len(),&schedule)?;
        let ftyp=crate::owned_codec::movie_header()?;
        let mut writer=binding.output_writer(namespace,revision,b)?;
        writer.write(&ftyp,b)?;
        let start=writer.written_extent();
        writer.write(&[0,0,0,1,b'm',b'd',b'a',b't',0,0,0,0,0,0,0,0],b)?;
        let mut offsets=Vec::new();let mut sizes=Vec::new();let mut digests=Vec::new();
        for (index,frame) in frames.iter().enumerate(){
            if count(&frame["index"])?!=index{return Err("E_INTEGRITY: ordered nonduplicated MOV frames".into());}
            let(id,actual)=frame_source(sources.as_deref(),index,frame,binding)?;
            if actual.media_type!="image/png"||actual.bytes==0||actual.bytes>u64::try_from(cap)?||
                actual.bytes>b.limits.memory_bytes/2{
                return Err("E_LIMIT: actual bounded MOV source picture".into());
            }
            let bytes=binding.read(id,0,actual.bytes,b)?;
            b.charge(u64::try_from(bytes.len())?.div_ceil(16)+1,0)?;
            let digest=Sha256::digest(&bytes);
            if format!("{:x}",digest)!=actual.sha256{return Err("E_INTEGRITY: actual recovered MOV source frame hash".into());}
            b.charge(64,0)?;
            if let Some(paint)=paint.as_mut().filter(|p|p.wants(index)){
                let memory=b.limits.memory_bytes.checked_sub(u64::try_from(bytes.capacity())?)
                    .ok_or("E_RESOURCE_EXHAUSTED: actual retained MOV paint and source bytes")?;
                let mut decoder=crate::owned_inference::Budget::new(memory,b.limits.work.saturating_sub(b.work));
                let raster=crate::owned_video::decode_image(&bytes,image::ImageFormat::Png,pixels,pixels,
                    Some(canvas),&mut decoder,b.cancellation());
                b.record_observed(decoder.work,0,true)?;
                paint.visit(index,&raster?,b)?;
            }
            offsets.push(writer.written_extent());sizes.push(u32::try_from(bytes.len())?);
            digests.push(<[u8;32]>::from(digest));
            writer.write(&bytes,b)?;
        }
        let media_size=writer.written_extent().checked_sub(start).ok_or("E_LIMIT: actual 64-bit MOV media extent")?;
        let table=crate::owned_codec::movie_table(width,height,scale,&ticks,duration,&offsets,&sizes)?;
        if table.len()>metadata_grant{return Err("E_LIMIT: owned MOV sample table extent".into());}
        writer.write(&table,b)?;
        writer.write_at(start.checked_add(8).ok_or("E_LIMIT: actual MOV media size field")?,&media_size.to_be_bytes(),b)?;
        drop(table);drop(sizes);drop(offsets);drop(ticks);
        let mut receipt=crate::owned_video::observe_private_movie(&mut writer,&digests,&schedule,
            canvas,cap,metadata_grant,b)?;
        if let Some(paint)=paint{
            receipt["temporalPaint"]=paint.finish(
                "decoded retained PNG RGBA bound to independently parsed private MOV with exact canvas, sample clock and PNG bytes",b)?;
        }
        let reference=writer.finish(b)?;
        Ok(json!({"bytes":reference,"sha256":reference["sha256"],"mime":"video/quicktime","format":"mov",
            "metadata":{"extent":[width,height],"frameCount":frames.len(),"plays":1,"exactRationalDelays":true,
                "sourceFramesReopened":true,"losslessPngSamples":true,"byteObservation":receipt,
                "admittedFramePixels":pixels,"artisticAcceptance":"pending"}}))
    })();
    b.limits.memory_bytes=memory;result
}

pub(crate) fn encode(program:&Value,inputs:&Value,binding:&TaskReadBinding,namespace:&str,revision:&str,b:&mut Budget<'_>)->Result<Value>{
    b.charge(0,0)?;
    if program["format"]=="mov"{return encode_movie(program,inputs,binding,namespace,revision,b);}
    if program["format"]=="ugoira"{return ugoira::encode(program,inputs,binding,namespace,revision,b);}
    let media=&inputs["media"];
    if media["schema"]!="asterion.native-animation-frames/1"||program["format"]!="apng"{
        return Err("E_TYPE: retained-frame APNG operation".into());
    }
    let frames=media["frames"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: complete frame manifest")?;
    if frames.len()>count(&program["maximumFrames"])?{return Err("E_LIMIT: actual APNG frame manifest".into());}
    let width=count(&media["width"])?;let height=count(&media["height"])?;
    let maximum_pixels=count(&program["maximumFramePixels"])?;
    let pixels=width.checked_mul(height).filter(|n|*n>0&&*n<=maximum_pixels).ok_or("E_LIMIT: actual APNG canvas")?;
    let canvas=(u32::try_from(width)?,u32::try_from(height)?);
    let frame_cap=count(&program["maximumEncodedFrameBytes"])?;
    let play_count=u32::try_from(count(&media["plays"])?)?;
    let mut header=[0u8;13];
    header[..4].copy_from_slice(&canvas.0.to_be_bytes());header[4..8].copy_from_slice(&canvas.1.to_be_bytes());
    header[8]=8;header[9]=6;
    let mut writer=binding.output_writer(namespace,revision,b)?;
    writer.write(b"\x89PNG\r\n\x1a\n",b)?;
    chunk(&mut writer,b"IHDR",&[],&header,b)?;
    chunk(&mut writer,b"sRGB",&[],&[0],b)?;
    let mut control=[0u8;8];control[..4].copy_from_slice(&u32::try_from(frames.len())?.to_be_bytes());
    control[4..].copy_from_slice(&play_count.to_be_bytes());chunk(&mut writer,b"acTL",&[],&control,b)?;
    let mut sequence=0;
    let per_frame=if frames.iter().any(|row|!row["journal"].is_null()){320}else{64};
    let reference_resident=u64::try_from(frames.len().checked_mul(per_frame).ok_or("E_LIMIT: APNG frame proofs and exact journal index")?)?;
    let reference_resident=reference_resident.checked_add(PlaybackPaint::workspace(&media["temporalPaintComparison"])?)
        .ok_or("E_LIMIT: APNG and independent paint cohort workspace")?;
    let receipt=with_decode_reservation(b,reference_resident,16<<20,|b|{
        let sources=binding.indexed_frame_sources(frames,b)?;
        let mut paint=PlaybackPaint::read(&media["temporalPaintComparison"],canvas,frames.len(),b)?;
        let mut reference_digests=Vec::new();reference_digests.try_reserve_exact(frames.len())?;
        for(index,row)in frames.iter().enumerate(){
            if count(&row["index"])?!=index{return Err("E_INTEGRITY: ordered nonduplicated animation frames".into());}
            let(id,actual)=frame_source(sources.as_deref(),index,row,binding)?;
            if actual.media_type!="image/png"||actual.bytes==0||actual.bytes>u64::try_from(frame_cap)?{
                return Err("E_TYPE: bounded retained still PNG required".into());
            }
            let bytes=binding.read(id,0,actual.bytes,b)?;
            b.charge(u64::try_from(bytes.len())?.div_ceil(16)+1,0)?;
            if format!("{:x}",Sha256::digest(&bytes))!=actual.sha256{return Err("E_INTEGRITY: actual recovered frame content hash".into());}
            if !bytes.starts_with(b"\x89PNG\r\n\x1a\n"){return Err("E_TYPE: retained frame PNG signature".into());}
            let(kind,raw,mut cursor)=png_span(&bytes,8)?;
            if kind!=b"IHDR"||raw!=header.as_slice(){return Err("E_TYPE: expected complete noninterlaced native RGBA8 frame".into());}
            let memory=b.limits.memory_bytes.checked_sub(u64::try_from(bytes.capacity())?)
                .filter(|n|*n>=16<<20).ok_or("E_RESOURCE_EXHAUSTED: simultaneous PNG and task stream working set")?;
            let mut decoder=crate::owned_inference::Budget::new(memory,b.limits.work.saturating_sub(b.work));
            let decoded=(||->Result<_>{
                let c=b.cancellation();
                crate::owned_animation_phase_replay::admit_authored_png(&bytes,canvas.0,canvas.1,&mut decoder,c)?;
                crate::owned_video::decode_image(&bytes,image::ImageFormat::Png,pixels,pixels,Some(canvas),&mut decoder,c)
            })();
            b.record_observed(decoder.work,0,true)?;
            let decoded=decoded?;
            if decoded.dimensions()!=canvas{return Err("E_INTEGRITY: retained presented frame extent".into());}
            if let Some(paint)=paint.as_mut(){paint.visit(index,&decoded,b)?;}
            drop(decoded);
            let(n,d)=crate::owned_codec::rational(&row["duration"])?;
            let mut timing=[0u8;26];
            timing[..4].copy_from_slice(&take_sequence(&mut sequence)?);
            timing[4..12].copy_from_slice(&header[..8]);
            timing[20..22].copy_from_slice(&u16::try_from(n).map_err(|_|"E_RANGE: exact APNG delay numerator")?.to_be_bytes());
            timing[22..24].copy_from_slice(&u16::try_from(d).map_err(|_|"E_RANGE: exact APNG delay denominator")?.to_be_bytes());
            chunk(&mut writer,b"fcTL",&[],&timing,b)?;
            let mut saw_data=false;
            let mut saw_color=false;
            let mut source_compressed=Sha256::new();
            loop{
                b.charge(1,0)?;
                let(kind,data,next)=png_span(&bytes,cursor)?;cursor=next;
                match kind{
                    b"sRGB" if !saw_data&&!saw_color&&data==&[0]=>{saw_color=true;}
                    b"IDAT" if saw_color=>{
                        saw_data=true;source_compressed.update(data);
                        if index==0{chunk(&mut writer,b"IDAT",&[],data,b)?;}
                        else{chunk(&mut writer,b"fdAT",&take_sequence(&mut sequence)?,data,b)?;}
                    }
                    b"IEND" if saw_data&&data.is_empty()&&cursor==bytes.len()=>break,
                    _=>return Err("E_TYPE: unexpected retained frame chunks; refused to change image interpretation".into()),
                }
            }
            reference_digests.push(<[u8;32]>::from(source_compressed.finalize()));
        }
        chunk(&mut writer,b"IEND",&[],&[],b)?;
        let mut receipt=observe_assembly(&mut writer,canvas,play_count,frames,&reference_digests,b)?;
        if let Some(paint)=paint{
            receipt["temporalPaint"]=paint.finish(
                "decoded retained PNG RGBA bound to independently parsed APNG with exact IDAT, RGBA8 canvas, color, frame clock and source blending",b)?;
        }
        Ok(receipt)
    })?;
    let reference=writer.finish(b)?;
    Ok(json!({"bytes":reference,"sha256":reference["sha256"],"mime":"image/apng","format":"apng",
        "metadata":{"extent":[width,height],"frameCount":frames.len(),"plays":play_count,"exactRationalDelays":true,
            "sourceFramesReopened":true,"sourcePngChunkChecksumsVerified":true,
            "byteObservation":receipt,"artisticAcceptance":"pending"}}))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn retained_png_spans_cannot_escape_their_authenticated_buffer(){
        let bytes=b"\x00\x00\x00\x01sRGB\x00\x00\x00\x00\x00\x00\x00\x00\x00IEND\x00\x00\x00\x00";
        let(kind,data,next)=png_span(bytes,0).unwrap();
        assert_eq!(kind,b"sRGB");assert_eq!(data,&[0]);
        assert_eq!(png_span(bytes,next).unwrap().0,b"IEND");
        assert!(png_span(&bytes[..bytes.len()-1],next).is_err());
        let mut sequence=u32::MAX;
        assert!(take_sequence(&mut sequence).is_err());
    }
}

/// Independently parse bytes back from the task spool. The reader does not use
/// encoder chunk offsets or the encoder's sequence counter. Every decoded
/// source has the same ordinary RGBA8 interpretation; exact compressed raster
/// agreement, reconstructed frame order, full-source blending, zero disposal,
/// and exact canvas/color contract therefore bind all displayed RGBA samples.
fn observe_assembly(writer:&mut TaskOutputWriter,canvas:(u32,u32),plays:u32,rows:&[Value],expected:&[[u8;32]],b:&mut Budget<'_>)->Result<Value>{
    observe_apng(writer.written_extent(),|offset,buffer,b|writer.observe_range(offset,buffer,b),canvas,plays,rows,expected,b)
}
fn observe_apng(length:u64,mut read:impl FnMut(u64,&mut[u8],&mut Budget<'_>)->Result<()>,canvas:(u32,u32),plays:u32,
    rows:&[Value],expected:&[[u8;32]],b:&mut Budget<'_>)->Result<Value>{
    with_decode_reservation(b,1<<16,0,|b|{
        let mut marker=[0u8;8];
        read(0,&mut marker,b)?;
        if marker!=*b"\x89PNG\r\n\x1a\n"{return Err("E_EXPORT: readback APNG signature".into());}
        let mut offset=8u64;
        let mut raster=Sha256::new();
        let mut buffer=vec![0u8;1<<16];
        let mut sequence=0u32;
        let mut frame=None::<usize>;
        let mut data_bytes=0u64;
        let mut header=false;let mut srgb=false;let mut animation=false;let mut ended=false;
        let check_frame=|frame:usize,hash:&mut Sha256,count:u64|->Result<()>{
            if count==0||expected.get(frame)!=Some(&<[u8;32]>::from(hash.finalize_reset())){
                return Err("E_EXPORT: actual assembled APNG raster differs from independently decoded retained frame".into());
            }Ok(())
        };
        while offset<length{
            read(offset,&mut marker,b)?;
            let n=u64::from(u32::from_be_bytes(marker[..4].try_into()?));
            let kind=&marker[4..8];
            let finish=offset.checked_add(12).and_then(|v|v.checked_add(n)).filter(|n|*n<=length).ok_or("E_TRUNCATED: readback APNG frame chunk")?;
            let data_start=offset+8;
            let mut crc=0xffff_ffffu32;
            let mut accumulate=|bytes:&[u8]|for value in bytes{
                crc^=u32::from(*value);
                for _ in 0..8{crc=if crc&1==1{(crc>>1)^0xedb8_8320}else{crc>>1};}
            };
            accumulate(kind);
            let take_u32=|value:&[u8]|->Result<u32>{Ok(u32::from_be_bytes(value.try_into()?))};
            if kind==b"IDAT"||kind==b"fdAT"{
                let index=frame.ok_or("E_EXPORT: readback APNG data without presentation control")?;
                let prefix=if index==0&&kind==b"IDAT"{0}else if index>0&&kind==b"fdAT"&&n>=4{
                    let mut tag=[0u8;4];read(data_start,&mut tag,b)?;
                    if take_u32(&tag)?!=sequence{return Err("E_EXPORT: actual APNG data ordering".into());}
                    sequence=sequence.checked_add(1).ok_or("E_LIMIT: APNG observed sequence")?;
                    accumulate(&tag);4
                }else{return Err("E_EXPORT: incorrect APNG frame-data role".into());};
                let mut consumed=prefix;
                while consumed<n{
                    let count=usize::try_from((n-consumed).min(buffer.len()as u64))?;
                    read(data_start+consumed,&mut buffer[..count],b)?;
                    b.charge(count as u64*10,0)?;
                    accumulate(&buffer[..count]);raster.update(&buffer[..count]);consumed+=count as u64;
                }
                data_bytes=data_bytes.checked_add(n-prefix).ok_or("E_LIMIT: actual APNG compressed coverage")?;
            }else{
                let small=usize::try_from(n).ok().filter(|n|*n<=26).ok_or("E_EXPORT: unexpected APNG control extent")?;
                read(data_start,&mut buffer[..small],b)?;
                b.charge(small as u64*8+32,0)?;
                let payload=&buffer[..small];accumulate(payload);
                match kind{
                    b"IHDR" if !header&&offset==8&&small==13=>{
                        if take_u32(&payload[..4])?!=canvas.0||take_u32(&payload[4..8])?!=canvas.1||payload[8..]!=[8,6,0,0,0]{
                            return Err("E_EXPORT: APNG readback canvas/source predictor".into());}
                        header=true;
                    }
                    b"sRGB" if header&&!srgb&&!animation&&payload==&[0]=>{srgb=true;}
                    b"acTL" if srgb&&!animation&&small==8=>{
                        if usize::try_from(take_u32(&payload[..4])?)?!=rows.len()||take_u32(&payload[4..8])?!=plays{
                            return Err("E_EXPORT: APNG readback play count and frame count".into());}
                        animation=true;
                    }
                    b"fcTL" if animation&&small==26=>{
                        let next=if let Some(index)=frame{check_frame(index,&mut raster,data_bytes)?;index+1}else{0};
                        let clock=&rows.get(next).ok_or("E_EXPORT: readback APNG extra frame")?["duration"];
                        let(numerator,denominator)=crate::owned_codec::rational(clock)?;
                        if take_u32(&payload[..4])?!=sequence||take_u32(&payload[4..8])?!=canvas.0||take_u32(&payload[8..12])?!=canvas.1
                            ||payload[12..20]!=[0;8]||u64::from(u16::from_be_bytes(payload[20..22].try_into()?))!=numerator
                            ||u64::from(u16::from_be_bytes(payload[22..24].try_into()?))!=denominator||payload[24..26]!=[0,0]{
                            return Err("E_EXPORT: APNG readback presentation clock, order, blend or disposal".into());}
                        sequence=sequence.checked_add(1).ok_or("E_LIMIT: readback APNG sequence")?;
                        frame=Some(next);data_bytes=0;
                    }
                    b"IEND" if small==0&&finish==length=>{
                        let index=frame.filter(|i|i+1==rows.len()).ok_or("E_EXPORT: final APNG frame coverage")?;
                        check_frame(index,&mut raster,data_bytes)?;ended=true;
                    }
                    _=>return Err("E_EXPORT: unexpected APNG readback control event".into()),
                }
            }
            let mut crc_bytes=[0u8;4];read(finish-4,&mut crc_bytes,b)?;
            if take_u32(&crc_bytes)?!=!crc{return Err("E_EXPORT: actual APNG readback chunk CRC".into());}
            offset=finish;
        }
        if !ended{return Err("E_TRUNCATED: actual APNG readback trailer".into());}
        Ok(json!({"complete":true,"frames":rows.len(),"loopCount":plays,"clock":"exact-rational",
            "rgba":"equivalent to independently reopened retained PNGs; identical IDAT stream, color, full source layer and no disposal"}))
    })
}

#[cfg(test)]
mod readback_tests{
    use super::*;
    use std::{io::Write,sync::atomic::AtomicBool};
    fn independent_fixture(durations:[u16;2])->(Vec<u8>,Vec<[u8;32]>){
        let mut bytes=b"\x89PNG\r\n\x1a\n".to_vec();
        let mut append=|kind:&[u8;4],value:&[u8]|{
            bytes.extend_from_slice(&(value.len()as u32).to_be_bytes());
            bytes.extend_from_slice(kind);bytes.extend_from_slice(value);
            let mut crc=0xffff_ffffu32;
            for x in kind.iter().chain(value){crc^=u32::from(*x);
                for _ in 0..8{crc=if crc&1==1{crc>>1^0xedb8_8320}else{crc>>1};}}
            bytes.extend_from_slice(&(!crc).to_be_bytes());
        };
        let canvas=[0,0,0,1,0,0,0,1];
        let mut header=canvas.to_vec();header.extend([8,6,0,0,0]);
        append(b"IHDR",&header);append(b"sRGB",&[0]);append(b"acTL",&[0,0,0,2,0,0,0,1]);
        let mut hashes=Vec::new();
        for (frame,delay) in durations.into_iter().enumerate(){
            let mut control=(frame as u32).to_be_bytes().to_vec();
            control.extend(canvas);control.extend([0;8]);control.extend(delay.to_be_bytes());control.extend([0,100,0,0]);append(b"fcTL",&control);
            let mut deflate=flate2::write::ZlibEncoder::new(Vec::new(),flate2::Compression::fast());
            deflate.write_all(&[0,frame as u8*255,0,0,255]).unwrap();
            let raster=deflate.finish().unwrap();
            hashes.push(<[u8;32]>::from(Sha256::digest(&raster)));
            if frame==0{append(b"IDAT",&raster);}else{let mut body=2u32.to_be_bytes().to_vec();body.extend(raster);append(b"fdAT",&body);}
        }
        append(b"IEND",&[]);(bytes,hashes)
    }
    #[test]
    fn cancelled_nested_readback_releases_only_live_apng_storage(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<22,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&cancel);
        let result=with_decode_reservation(&mut b,8192,16<<20,|outer|{
            assert_eq!(outer.limits.memory_bytes,(32<<20)-8192);
            let interrupted=with_decode_reservation(outer,1<<16,0,|inner|{
                assert_eq!(inner.limits.memory_bytes,(32<<20)-8192-(1<<16));
                inner.charge(137,4)?;
                cancel.store(true,std::sync::atomic::Ordering::Release);
                // A decoder that stops at its next cancellation boundary
                // must still record work it finished before observing it.
                inner.record_observed(9,0,true)?;
                inner.check()
            });
            assert_eq!(outer.limits.memory_bytes,(32<<20)-8192);
            interrupted
        });
        assert!(result.unwrap_err().to_string().contains("E_CANCELLED"));
        assert_eq!(b.limits.memory_bytes,32<<20);
        assert_eq!(b.work,146);
        assert_eq!(b.read_bytes,4);
    }

    #[test]
    fn actual_stream_readback_rejects_retimed_frames_even_with_valid_chunk_checksums(){
        let cancel=AtomicBool::new(false);
        let rows=[json!({"duration":{"numerator":7,"denominator":100}}),json!({"duration":{"numerator":9,"denominator":100}})];
        let observe=|clock:[u16;2],plays:u32|{
            let (bytes,hashes)=independent_fixture(clock);
            let mut b=Budget::new(crate::operative::Limits{work:1<<22,read_bytes:1<<20,output_bytes:1<<20,
                memory_bytes:32<<20,depth:64,branches:10_000},&cancel);
            observe_apng(bytes.len()as u64,|offset,buffer,_|{
                let start=usize::try_from(offset)?;let end=start.checked_add(buffer.len()).ok_or("test range")?;
                buffer.copy_from_slice(bytes.get(start..end).ok_or("test extent")?);Ok(())
            },(1,1),plays,&rows,&hashes,&mut b)
        };
        assert_eq!(observe([7,9],1).unwrap()["frames"],2);
        assert!(observe([8,9],1).is_err());
        assert!(observe([7,9],0).is_err());
    }
}
