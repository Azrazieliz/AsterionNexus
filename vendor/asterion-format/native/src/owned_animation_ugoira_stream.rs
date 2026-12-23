//! Classic stored ZIP of authenticated native PNG pictures and exact Ugoira
//! timing, with bounded readback through a conventional archive reader.
use super::{count,frame_source,PlaybackPaint,TaskOutputWriter};
use crate::{operative::{Budget,tasks::TaskReadBinding},Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{cell::RefCell,io::{self,Read,Seek,SeekFrom}};

const MAX_OBSERVE:usize=64<<10;

trait Spool{
    fn extent(&self)->u64;
    fn append(&mut self,bytes:&[u8],b:&mut Budget<'_>)->Result<()>;
    fn read_at(&mut self,at:u64,bytes:&mut[u8],b:&mut Budget<'_>)->Result<()>;
}
impl Spool for TaskOutputWriter{
    fn extent(&self)->u64{self.written_extent()}
    fn append(&mut self,bytes:&[u8],b:&mut Budget<'_>)->Result<()>{self.write(bytes,b)}
    fn read_at(&mut self,at:u64,bytes:&mut[u8],b:&mut Budget<'_>)->Result<()>{self.observe_range(at,bytes,b)}
}
struct Entry{name:String,crc:u32,size:u32,local:u32}
fn u16part(dst:&mut [u8],offset:usize,value:u16){dst[offset..offset+2].copy_from_slice(&value.to_le_bytes());}
fn u32part(dst:&mut [u8],offset:usize,value:u32){dst[offset..offset+4].copy_from_slice(&value.to_le_bytes());}
fn crc32(bytes:&[u8])->u32{
    let mut reg=0xffff_ffffu32;
    for &byte in bytes{
        reg^=u32::from(byte);
        for _ in 0..8{reg=(reg>>1)^(0xedb8_8320&0u32.wrapping_sub(reg&1));}
    }
    !reg
}
fn member(writer:&mut dyn Spool,name:String,data:&[u8],b:&mut Budget<'_>)->Result<Entry>{
    let length=u16::try_from(name.len())?;
    let size=u32::try_from(data.len()).map_err(|_|"E_RANGE: classic Ugoira member size")?;
    let local=u32::try_from(writer.extent()).map_err(|_|"E_RANGE: classic Ugoira offset")?;
    if data.is_empty()||u64::from(local)+30+u64::from(length)+u64::from(size)>=u64::from(u32::MAX){
        return Err("E_RANGE: bounded classic Ugoira archive; no overflowing ZIP offsets".into());
    }
    b.charge(u64::from(size).checked_mul(8).ok_or("E_LIMIT: streamed Ugoira CRC")?,0)?;
    let crc=crc32(data);
    let mut header=[0;30];
    u32part(&mut header,0,0x0403_4b50);u16part(&mut header,4,20);u16part(&mut header,12,33);
    u32part(&mut header,14,crc);u32part(&mut header,18,size);u32part(&mut header,22,size);u16part(&mut header,26,length);
    writer.append(&header,b)?;writer.append(name.as_bytes(),b)?;writer.append(data,b)?;
    Ok(Entry{name,crc,size,local})
}
fn central(writer:&mut dyn Spool,entries:&[Entry],b:&mut Budget<'_>)->Result<()>{
    let start=u32::try_from(writer.extent()).map_err(|_|"E_RANGE: classic Ugoira directory location")?;
    let count=u16::try_from(entries.len()).map_err(|_|"E_RANGE: classic Ugoira directory entries")?;
    if count==u16::MAX{return Err("E_RANGE: classic Ugoira directory distinct entry ceiling".into());}
    for e in entries{
        let mut line=[0;46];
        u32part(&mut line,0,0x0201_4b50);u16part(&mut line,4,20);u16part(&mut line,6,20);
        u16part(&mut line,14,33);u32part(&mut line,16,e.crc);u32part(&mut line,20,e.size);u32part(&mut line,24,e.size);
        u16part(&mut line,28,u16::try_from(e.name.len())?);u32part(&mut line,42,e.local);
        writer.append(&line,b)?;writer.append(e.name.as_bytes(),b)?;
    }
    let end=writer.extent();
    if end.checked_add(22).is_none_or(|v|v>=u64::from(u32::MAX)){return Err("E_RANGE: classic Ugoira archive extent".into());}
    let mut footer=[0;22];
    u32part(&mut footer,0,0x0605_4b50);u16part(&mut footer,8,count);u16part(&mut footer,10,count);
    u32part(&mut footer,12,u32::try_from(end-u64::from(start))?);u32part(&mut footer,16,start);
    writer.append(&footer,b)
}

struct ArchiveRead<'w,'b,'a,'c>{writer:&'w mut dyn Spool,budget:&'b RefCell<&'a mut Budget<'c>>,offset:u64}
impl Read for ArchiveRead<'_,'_,'_,'_>{
    fn read(&mut self,buffer:&mut [u8])->io::Result<usize>{
        let available=self.writer.extent().saturating_sub(self.offset);
        let size=buffer.len().min(MAX_OBSERVE).min(usize::try_from(available).unwrap_or(usize::MAX));
        if size==0{return Ok(0);}
        self.writer.read_at(self.offset,&mut buffer[..size],&mut self.budget.borrow_mut())
            .map_err(|error|io::Error::other(error.to_string()))?;
        self.offset=self.offset.checked_add(size as u64)
            .ok_or_else(||io::Error::other("bounded private Ugoira range extent"))?;Ok(size)
    }
}
impl Seek for ArchiveRead<'_,'_,'_,'_>{
    fn seek(&mut self,from:SeekFrom)->io::Result<u64>{
        let extent=self.writer.extent();
        let next=match from{
            SeekFrom::Start(value)=>Some(value),
            SeekFrom::Current(delta)=>self.offset.checked_add_signed(delta),
            SeekFrom::End(delta)=>extent.checked_add_signed(delta),
        };
        let next=next.filter(|n|*n<=extent).ok_or_else(||io::Error::new(io::ErrorKind::InvalidInput,"bounded private Ugoira seek"))?;
        self.offset=next;Ok(next)
    }
}
fn read_member<T:Read>(source:&mut T,length:usize,budget:&RefCell<&mut Budget<'_>>)->Result<Vec<u8>>{
    if length==0||u64::try_from(length)?>budget.borrow().limits.memory_bytes/4{
        return Err("E_RESOURCE_EXHAUSTED: bounded Ugoira readback member".into());
    }
    let mut bytes=Vec::new();bytes.try_reserve_exact(length)?;
    bytes.resize(length,0);
    source.read_exact(&mut bytes)?;
    let mut tail=[0u8;1];
    if source.read(&mut tail)?!=0{return Err("E_INTEGRITY: actual archive member exceeds the declared extent".into());}
    Ok(bytes)
}
fn observe(writer:&mut dyn Spool,expected:&[([u8;32],u64)],canvas:(u32,u32),pixels:usize,cap:usize,
    schedule_cap:usize,mut paint:Option<PlaybackPaint<'_>>,b:&mut Budget<'_>)->Result<Value>{
    let resources=RefCell::new(b);
    let mut archive=zip::ZipArchive::new(ArchiveRead{writer,budget:&resources,offset:0})?;
    if archive.len()!=expected.len()+1{return Err("E_EXPORT: readback Ugoira membership count".into());}
    {
        let mut timing=archive.by_index(expected.len())?;
        if timing.name()!="animation.json"||timing.compression()!=zip::CompressionMethod::Stored||
            timing.size()>u64::try_from(schedule_cap)?{
            return Err("E_EXPORT: actual Ugoira archive timing record identity or extent".into());
        }
        let length=usize::try_from(timing.size())?;
        let raw=read_member(&mut timing,length,&resources)?;
        resources.borrow_mut().charge(u64::try_from(length)?,0)?;
        let schedule:Value=serde_json::from_slice(&raw)?;
        let frames=schedule["frames"].as_array().filter(|v|v.len()==expected.len()).ok_or("E_EXPORT: complete actual Ugoira clock")?;
        for (index,(row,(_,delay))) in frames.iter().zip(expected).enumerate(){
            resources.borrow_mut().charge(32,0)?;
            if row["file"]!=format!("{index:08}.png")||row["delay"].as_u64()!=Some(*delay){
                return Err("E_EXPORT: decoded Ugoira order or exact delay differs".into());
            }
        }
    }
    for (index,(digest,_)) in expected.iter().enumerate(){
        let mut member=archive.by_index(index)?;
        if member.name()!=format!("{index:08}.png")||member.compression()!=zip::CompressionMethod::Stored||
            member.size()==0||member.size()>u64::try_from(cap)?{
            return Err("E_EXPORT: exact actual Ugoira PNG member".into());
        }
        let length=usize::try_from(member.size())?;
        let raw=read_member(&mut member,length,&resources)?;
        let mut b=resources.borrow_mut();
        b.charge(u64::try_from(length)?.div_ceil(16)+1,0)?;
        if <[u8;32]>::from(Sha256::digest(&raw))!=*digest{return Err("E_INTEGRITY: decoded Ugoira frame differs from authenticated source bytes".into());}
        let memory=b.limits.memory_bytes.checked_sub(u64::try_from(raw.capacity())?)
            .ok_or("E_RESOURCE_EXHAUSTED: actual retained Ugoira RGB and source bytes")?;
        let mut decoder=crate::owned_inference::Budget::new(memory,b.limits.work.saturating_sub(b.work));
        let raster=crate::owned_video::decode_image(&raw,image::ImageFormat::Png,pixels,pixels,Some(canvas),&mut decoder,b.cancellation());
        b.record_observed(decoder.work,0,true)?;
        let raster=raster?;
        if raster.dimensions()!=canvas{return Err("E_EXPORT: actual Ugoira presented canvas differs".into());}
        if let Some(paint)=paint.as_mut(){paint.visit(index,&raster,&mut b)?;}
    }
    let mut result=json!({"frames":expected.len(),"exactClock":true,"decodedPngAndSourceDigestCompared":true,
        "reading":"independent ordinary ZIP reader and native PNG decoder over bounded private ranges"});
    if let Some(paint)=paint{
        result["temporalPaint"]=paint.finish("actual independently reopened Ugoira archive member RGBA and exact frame schedule",
            &mut resources.borrow_mut())?;
    }
    Ok(result)
}

pub(super) fn encode(program:&Value,inputs:&Value,binding:&TaskReadBinding,namespace:&str,revision:&str,b:&mut Budget<'_>)->Result<Value>{
    let media=&inputs["media"];
    if media["schema"]!="asterion.native-animation-frames/1"||media["plays"]!=1{
        return Err("E_TYPE: conventional retained Ugoira has frame delays, not an embedded repeat contract".into());
    }
    let max_frames=count(&program["maximumFrames"])?.min(usize::from(u16::MAX)-2);
    let frame_limit=count(&program["maximumFramePixels"])?;
    let frames=media["frames"].as_array().filter(|v|!v.is_empty()&&v.len()<=max_frames)
        .ok_or("E_LIMIT: actual classic Ugoira frame records")?;
    let width=count(&media["width"])?;let height=count(&media["height"])?;
    let pixels=width.checked_mul(height).filter(|n|*n>0&&*n<=frame_limit).ok_or("E_LIMIT: actual Ugoira raster extent")?;
    let canvas=(u32::try_from(width)?,u32::try_from(height)?);
    let cap=count(&program["maximumEncodedFrameBytes"])?;
    let schedule_cap=frames.len().checked_mul(128).and_then(|v|v.checked_add(256)).ok_or("E_LIMIT: Ugoira timing archive maximum")?;
    let per_frame=if frames.iter().any(|row|!row["journal"].is_null()){4864}else{4096};
    let live=u64::try_from(frames.len().checked_mul(per_frame).and_then(|v|v.checked_add(1<<20)).ok_or("E_LIMIT: retained Ugoira writer, reader and journal index metadata")?)?;
    let live=live.checked_add(PlaybackPaint::workspace(&media["temporalPaintComparison"])?)
        .ok_or("E_LIMIT: Ugoira and independent paint cohort workspace")?;
    let memory=b.limits.memory_bytes;
    b.limits.memory_bytes=memory.checked_sub(live).filter(|n|*n>=16<<20)
        .ok_or("E_RESOURCE_EXHAUSTED: actual Ugoira archive and observation workspace")?;
    let result=(||->Result<Value>{
        b.charge(u64::try_from(frames.len())?.checked_mul(256).ok_or("E_LIMIT: complete Ugoira clock bookkeeping")?,0)?;
        let sources=binding.indexed_frame_sources(frames,b)?;
        let mut clock=crate::owned_ugoira_clock::Clock::new(program)?;
        let mut delays=Vec::new();delays.try_reserve_exact(frames.len())?;
        for (index,frame) in frames.iter().enumerate(){
            b.charge(1024,0)?;
            if count(&frame["index"])?!=index{return Err("E_INTEGRITY: complete authenticated Ugoira frame order".into());}
            delays.push(clock.delay(&frame["duration"])?);
        }
        let source_clock=clock.finish()?;
        let mut directory=Vec::new();directory.try_reserve_exact(frames.len()+1)?;
        let mut expected=Vec::new();expected.try_reserve_exact(frames.len())?;
        let mut timing=Vec::new();timing.try_reserve_exact(schedule_cap)?;
        let mut writer=binding.output_writer(namespace,revision,b)?;
        timing.extend_from_slice(b"{\"frames\":[");
        for (index,(frame,delay)) in frames.iter().zip(delays).enumerate(){
            let(id,actual)=frame_source(sources.as_deref(),index,frame,binding)?;
            if actual.media_type!="image/png"||actual.bytes==0||actual.bytes>u64::try_from(cap)?||
                actual.bytes>b.limits.memory_bytes/4{
                return Err("E_LIMIT: bounded authenticated Ugoira source picture".into());
            }
            let bytes=binding.read(id,0,actual.bytes,b)?;
            b.charge(u64::try_from(bytes.len())?.div_ceil(16)+1,0)?;
            let digest=Sha256::digest(&bytes);
            if format!("{:x}",digest)!=actual.sha256{return Err("E_INTEGRITY: actual Ugoira source image digest".into());}
            let name=format!("{index:08}.png");
            if index>0{timing.push(b',');}
            serde_json::to_writer(&mut timing,&json!({"file":name,"delay":delay}))?;
            if timing.len().checked_add(2).is_none_or(|v|v>schedule_cap){return Err("E_LIMIT: bounded actual Ugoira timing record".into());}
            directory.push(member(&mut writer,name,&bytes,b)?);
            expected.push((<[u8;32]>::from(digest),delay));
        }
        timing.extend_from_slice(b"]}");
        directory.push(member(&mut writer,"animation.json".into(),&timing,b)?);
        central(&mut writer,&directory,b)?;
        drop((directory,timing));
        let paint=PlaybackPaint::read(&media["temporalPaintComparison"],canvas,frames.len(),b)?;
        let mut receipt=observe(&mut writer,&expected,canvas,pixels,cap,schedule_cap,paint,b)?;
        receipt["exactConventionalClock"]=json!(true);
        receipt["exactClock"]=json!(clock.exact_per_frame());
        let reference=writer.finish(b)?;
        Ok(json!({"bytes":reference,"sha256":reference["sha256"],"mime":"application/zip","format":"ugoira",
            "metadata":{"extent":[width,height],"frameCount":frames.len(),"exactRationalDelays":clock.exact_per_frame(),
                "sourcePlaybackClock":source_clock,"embeddedRepeat":false,"sourceFramesReopened":true,"byteObservation":receipt,"artisticAcceptance":"pending"}}))
    })();
    b.limits.memory_bytes=memory;result
}

#[cfg(test)]
mod tests{
    use super::*;
    use image::ImageEncoder;
    use std::sync::atomic::AtomicBool;

    impl Spool for Vec<u8>{
        fn extent(&self)->u64{self.len()as u64}
        fn append(&mut self,bytes:&[u8],b:&mut Budget<'_>)->Result<()>{
            b.charge(bytes.len()as u64,0)?;self.extend_from_slice(bytes);Ok(())
        }
        fn read_at(&mut self,at:u64,bytes:&mut[u8],b:&mut Budget<'_>)->Result<()>{
            let at=usize::try_from(at)?;let end=at.checked_add(bytes.len()).ok_or("E_LIMIT: test spool range")?;
            b.charge(1,bytes.len()as u64)?;
            bytes.copy_from_slice(self.get(at..end).ok_or("E_RANGE: test spool range")?);Ok(())
        }
    }

    #[test]
    fn actual_stream_schedule_and_png_frames_reopen_independently(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&c);
        let mut data=Vec::new();let mut directory=Vec::new();let mut expected=Vec::new();
        for (index,color) in [[255,0,0,255],[0,255,0,255]].into_iter().enumerate(){
            let mut png=Vec::new();
            image::codecs::png::PngEncoder::new(&mut png).write_image(&color,1,1,image::ExtendedColorType::Rgba8).unwrap();
            directory.push(member(&mut data,format!("{index:08}.png"),&png,&mut b).unwrap());
            expected.push((<[u8;32]>::from(Sha256::digest(&png)),if index==0{40}else{60}));
        }
        directory.push(member(&mut data,"animation.json".into(),
            br#"{"frames":[{"file":"00000000.png","delay":40},{"file":"00000001.png","delay":60}]}"#,&mut b).unwrap());
        central(&mut data,&directory,&mut b).unwrap();
        assert_eq!(observe(&mut data,&expected,(1,1),1,4096,4096,None,&mut b).unwrap()["frames"],2);
        let row=|id,frame,rgba|json!({"id":id,"frame":frame,"pixelIndex":0,"region":"mark",
            "actualRestPixel":[0,0],"temporalRestMaterial":true,"maximumAllowedRgbaError":0,
            "independentVisibleRgba":rgba,"actualRgba":rgba});
        let mut temporal=json!({"schema":"asterion.native-playback-temporal-paint/1","witnessId":"capture",
            "materialRegion":"mark","restPixel":[0,0],"minimumOriginalColorChange":64,
            "independentSourceSha256":"a".repeat(64),"earlier":row("first",0,[255,0,0,255]),
            "later":row("last",1,[0,255,0,255])});
        let paint=PlaybackPaint::read(&temporal,(1,1),2,&mut b).unwrap();
        let observation=observe(&mut data,&expected,(1,1),1,4096,4096,paint,&mut b).unwrap();
        assert_eq!(observation["temporalPaint"]["actualPaintProbes"][1]["reopenedRgba"],json!([0,255,0,255]));
        let mut single=row("return-at-last-frame",1,[0,255,0,255]);
        single["originalOccluder"]=json!("cover");
        single["unseenMaterialRecovered"]=json!(false);single["canonicalAuthorityCreated"]=json!(false);
        let mut envelope=json!({"schema":"asterion.native-playback-paint-envelope/1","temporalPaint":temporal.clone(),
            "originalReappearances":{"schema":"asterion.native-playback-original-reappearances/1","witnessId":"capture",
                "independentSourceSha256":"a".repeat(64),"probes":[single]}});
        let painted=PlaybackPaint::read(&envelope,(1,1),2,&mut b).unwrap();
        let scoped=observe(&mut data,&expected,(1,1),1,4096,4096,painted,&mut b).unwrap();
        assert_eq!(scoped["temporalPaint"]["schema"],"asterion.native-conventional-playback-paint-observation/1");
        assert_eq!(scoped["temporalPaint"]["originalReappearances"]["actualPaintProbes"][0]["reopenedRgba"],json!([0,255,0,255]));
        let sparse=&mut envelope["originalReappearances"]["probes"][0];
        sparse["independentVisibleRgba"]=json!([0,0,255,255]);sparse["actualRgba"]=json!([0,0,255,255]);
        let altered=PlaybackPaint::read(&envelope,(1,1),2,&mut b).unwrap();
        assert!(observe(&mut data,&expected,(1,1),1,4096,4096,altered,&mut b).is_err());
        temporal["later"]=row("last",1,[0,0,255,255]);
        let wrong_pigment=PlaybackPaint::read(&temporal,(1,1),2,&mut b).unwrap();
        assert!(observe(&mut data,&expected,(1,1),1,4096,4096,wrong_pigment,&mut b).is_err());
        expected[1].1=61;
        assert!(observe(&mut data,&expected,(1,1),1,4096,4096,None,&mut b).is_err());
        expected[1].1=60;
        expected[0].0=[0;32];
        assert!(observe(&mut data,&expected,(1,1),1,4096,4096,None,&mut b).is_err());
    }
}
