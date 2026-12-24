//! Range-backed composited animation and scheduled image archives. The
//! original is authenticated by the existing resource reader; every actual
//! displayed frame is observed before the next raster is composed.
use super::*;

type Visited=(Vec<(Time,Option<Time>)>,Value,usize,(u32,u32));
fn exact<const N:usize>(source:&mut impl ImageByteSource,at:usize,b:&mut Budget,c:&AtomicBool)->Result<[u8;N]>{
    if at.checked_add(N).is_none_or(|end|end>source.len()){return Err("E_TRUNCATED: original animation range".into());}
    b.charge((N as u64).div_ceil(16)+1,c)?;let mut result=[0u8;N];source.read_at(at,&mut result)?;Ok(result)
}
fn read_vec(source:&mut impl ImageByteSource,start:usize,length:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<u8>>{
    if start.checked_add(length).is_none_or(|end|end>source.len()){return Err("E_TRUNCATED: original animation range".into());}
    b.reserve(length as u64)?;b.charge((length as u64).div_ceil(16)+1,c)?;
    let mut result=vec![0u8;length];source.read_at(start,&mut result)?;Ok(result)
}
fn crc_update(crc:&mut u32,bytes:&[u8]){
    for &byte in bytes{*crc^=u32::from(byte);for _ in 0..8{*crc=(*crc>>1)^(0xedb8_8320u32.wrapping_mul(*crc&1));}}
}
fn original_crc(source:&mut impl ImageByteSource,kind:&[u8;4],start:usize,len:usize,scratch:&mut [u8],b:&mut Budget,c:&AtomicBool)->Result<(u32,Option<u32>)>{
    let end=start.checked_add(len).filter(|end|*end<=source.len()).ok_or("E_TRUNCATED: original animation chunk")?;
    let mut crc=0xffff_ffff;crc_update(&mut crc,kind);
    // fdAT contributes the same compressed bytes as an IDAT except for its
    // four-byte sequence prefix. Hash both forms during the authenticated
    // source read, not from a second traversal of those compressed ranges.
    let mut projected=if kind==b"fdAT"{
        if len<4{return Err("E_TYPE: actual APNG data sequence prefix".into());}
        let mut crc=0xffff_ffff;crc_update(&mut crc,b"IDAT");Some(crc)
    }else{None};
    let mut at=start;
    if scratch.is_empty(){return Err("E_INVARIANT: original PNG checksum scratch".into());}
    while at<end{
        let n=scratch.len().min(end-at);
        let prefix=4usize.saturating_sub(at-start).min(n);
        b.charge((n as u64).checked_mul(8).ok_or("E_LIMIT: original PNG checksum work")?,c)?;
        if projected.is_some(){b.charge(((n-prefix)as u64).checked_mul(8).ok_or("E_LIMIT: projected PNG checksum work")?,c)?;}
        source.read_at(at,&mut scratch[..n])?;
        crc_update(&mut crc,&scratch[..n]);
        if let Some(projected)=projected.as_mut(){crc_update(projected,&scratch[prefix..n]);}
        at+=n;
    }
    Ok((!crc,projected.map(|value|!value)))
}
// APNG chunks have already passed the original container's CRC and
// sequence checks. Expose a temporary regular PNG view over the exact
// original payload ranges, without materializing its compressed bytes.
struct ProjectedChunk{kind:[u8;4],source:usize,len:usize,crc:[u8;4]}
struct FrameChunk{at:usize,source:usize,len:usize,head:[u8;8],crc:[u8;4]}
struct FramePng<'a,S>{source:&'a mut S,prefix:[u8;33],ranges:Vec<FrameChunk>,terminal:usize,length:usize}
impl<'a,S:ImageByteSource> FramePng<'a,S>{
    fn new(source:&'a mut S,ihdr:&[u8;13],global:&[ProjectedChunk],data:&[ProjectedChunk],
        metadata_limit:usize,encoded_limit:usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let count=global.len().checked_add(data.len()).ok_or("E_LIMIT: virtual APNG range count")?;
        if amount(count,std::mem::size_of::<FrameChunk>())?>metadata_limit{
            return Err("E_BUDGET: virtual APNG frame index".into());
        }
        let mut length=45usize;
        for row in global.iter().chain(data){
            b.charge(1,c)?;
            length=length.checked_add(row.len).and_then(|n|n.checked_add(12)).ok_or("E_LIMIT: virtual APNG frame extent")?;
        }
        if length>encoded_limit{return Err("E_BUDGET: complete reconstructed APNG encoded frame".into());}
        let mut prefix=[0u8;33];prefix[..8].copy_from_slice(b"\x89PNG\r\n\x1a\n");
        prefix[8..12].copy_from_slice(&13u32.to_be_bytes());prefix[12..16].copy_from_slice(b"IHDR");
        prefix[16..29].copy_from_slice(ihdr);prefix[29..].copy_from_slice(&checksum(b"IHDR",ihdr,b,c)?.to_be_bytes());
        let mut at=prefix.len();let mut ranges=vector(count,b)?;
        for row in global.iter().chain(data){
            b.charge(1,c)?;
            let mut head=[0u8;8];head[..4].copy_from_slice(&u32::try_from(row.len)?.to_be_bytes());head[4..].copy_from_slice(&row.kind);
            ranges.push(FrameChunk{at,source:row.source,len:row.len,head,crc:row.crc});
            at=at.checked_add(row.len).and_then(|n|n.checked_add(12)).ok_or("E_LIMIT: virtual APNG range")?;
        }
        if at.checked_add(12)!=Some(length){return Err("E_INTEGRITY: virtual APNG range coverage".into());}
        Ok(Self{source,prefix,ranges,terminal:at,length})
    }
}
impl<S:ImageByteSource> ImageByteSource for FramePng<'_,S>{
    fn len(&self)->usize{self.length}
    fn read_at(&mut self,mut at:usize,mut out:&mut[u8])->Result<()>{
        if at.checked_add(out.len()).is_none_or(|end|end>self.length){
            return Err("E_RANGE: virtual APNG frame bytes".into());
        }
        const IEND:[u8;12]=[0,0,0,0,b'I',b'E',b'N',b'D',0xae,0x42,0x60,0x82];
        while !out.is_empty(){
            let take=if at<self.prefix.len(){
                let bytes=&self.prefix[at..];let n=out.len().min(bytes.len());out[..n].copy_from_slice(&bytes[..n]);n
            }else if at>=self.terminal{
                let bytes=&IEND[at-self.terminal..];let n=out.len().min(bytes.len());out[..n].copy_from_slice(&bytes[..n]);n
            }else{
                let i=self.ranges.partition_point(|entry|entry.at<=at).checked_sub(1).ok_or("E_INTEGRITY: virtual APNG index")?;
                let entry=&self.ranges[i];let within=at-entry.at;
                if within<8{
                    let bytes=&entry.head[within..];let n=out.len().min(bytes.len());out[..n].copy_from_slice(&bytes[..n]);n
                }else if within-8<entry.len{
                    let body=within-8;let n=out.len().min(entry.len-body);
                    self.source.read_at(entry.source.checked_add(body).ok_or("E_LIMIT: virtual APNG payload")?,&mut out[..n])?;n
                }else{
                    let bytes=&entry.crc[within-8-entry.len..];let n=out.len().min(bytes.len());out[..n].copy_from_slice(&bytes[..n]);n
                }
            };
            if take==0{return Err("E_INTEGRITY: virtual APNG byte coverage".into());}
            at+=take;out=&mut out[take..];
        }
        Ok(())
    }
}

fn copy_display_canvas(canvas:&RgbaImage,b:&mut Budget,c:&AtomicBool)->Result<RgbaImage>{
    let baseline=b.live_bytes;
    let result=(||->Result<_>{
        let mut bytes=vector(canvas.as_raw().len(),b)?;
        for chunk in canvas.as_raw().chunks(8192){
            b.charge(u64::try_from(chunk.len())?,c)?;
            bytes.extend_from_slice(chunk);
        }
        RgbaImage::from_raw(canvas.width(),canvas.height(),bytes)
            .ok_or_else(||"E_INVARIANT: retained display canvas byte extent".into())
    })();
    if result.is_err(){b.live_bytes=baseline;}
    result
}

struct OriginalGif<'a,S>{source:&'a mut S,at:usize}
impl<S:ImageByteSource> OriginalGif<'_,S>{
    // Only fixed headers, at most 768 palette bytes and 255-byte subblocks
    // use this temporary allocation, covered by the fixed GIF workspace.
    fn take(&mut self,n:usize)->Result<Vec<u8>>{
        if n>768||self.at.checked_add(n).is_none_or(|end|end>self.source.len()){return Err("E_TRUNCATED: bounded original GIF header/subblock".into());}
        let mut data=vec![0u8;n];self.source.read_at(self.at,&mut data)?;self.at+=n;Ok(data)
    }
    fn byte(&mut self)->Result<u8>{Ok(self.take(1)?[0])}
    fn sub_blocks(&mut self,maximum:usize,retain:bool,b:&mut Budget,c:&AtomicBool)->Result<Vec<u8>>{
        let mut out=Vec::new();let mut total=0usize;
        loop{
            b.charge(1,c)?;let n=usize::from(self.byte()?);if n==0{break;}
            total=total.checked_add(n).filter(|n|*n<=maximum).ok_or("E_BUDGET: GIF sub-block extent")?;
            b.charge(n as u64,c)?;let block=self.take(n)?;
            if retain{
                let needed=out.len().checked_add(n).ok_or("E_LIMIT: GIF sub-block extent")?;
                if needed>out.capacity(){let new=needed.max(out.capacity().saturating_mul(2)).min(maximum);
                    let old=out.capacity();b.reserve(new as u64)?;out.try_reserve_exact(new-out.len())?;b.release(old as u64);}
                out.extend_from_slice(&block);
            }
        }Ok(out)
    }
}
fn palette(source:&mut OriginalGif<'_,impl ImageByteSource>,packed:u8,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<u8>>>{
    if packed&0x80==0{return Ok(None);}
    let extent=amount(1usize<<(usize::from(packed&7)+1),3)?;b.charge(extent as u64,c)?;Ok(Some(source.take(extent)?))
}

pub(super) fn indexed_gif_clock(source:&mut impl ImageByteSource,b:&mut Budget,c:&AtomicBool)->Result<GifClock>{
    b.reserve(4096)?;
    let length=source.len();let mut source=OriginalGif{source,at:0};
    let signature=source.take(6)?;
    if signature.as_slice()!=b"GIF87a"&&signature.as_slice()!=b"GIF89a"{return Err("E_MEDIA: GIF signature".into());}
    let descriptor=source.take(7)?;
    let width=le16(&descriptor,0)?;let height=le16(&descriptor,2)?;
    if width==0||height==0{return Err("E_RANGE: actual GIF canvas".into());}
    let global=palette(&mut source,descriptor[4],b,c)?;
    let mut pending=None;let mut repeat=None;let mut ended=false;
    let mut delays=Vec::new();let mut duration_centiseconds=0u64;
    while source.at<length{
        b.charge(32,c)?;
        match source.byte()?{
            0x3b=>{ended=true;break;}
            0x21=>match source.byte()?{
                0xf9=>{
                    if pending.is_some()||source.byte()?!=4{return Err("E_INTEGRITY: actual GIF frame control".into());}
                    let control=source.take(4)?;
                    if control[0]&0xe2!=0||(control[0]>>2)&7>3||source.byte()?!=0{
                        return Err("E_CAPABILITY: unsupported GIF automatic playback control".into());}
                    pending=Some(le16(&control,1)?);
                }
                0xff=>{
                    if source.byte()?!=11{return Err("E_ENCODING: actual GIF application header".into());}
                    let name=source.take(11)?;
                    if name.as_slice()==b"NETSCAPE2.0"||name.as_slice()==b"ANIMEXTS1.0"{
                        if repeat.is_some()||source.byte()?!=3||source.byte()?!=1{return Err("E_INTEGRITY: actual GIF play count extension".into());}
                        repeat=Some(le16(&source.take(2)?,0)?);
                        if source.byte()?!=0{return Err("E_ENCODING: GIF play count terminator".into());}
                    }else{source.sub_blocks(length,false,b,c)?;}
                }
                0xfe=>{source.sub_blocks(length,false,b,c)?;}
                _=>return Err("E_CAPABILITY: unsupported GIF rendered extension".into()),
            },
            0x2c=>{
                let header=source.take(9)?;let x=u32::from(le16(&header,0)?);let y=u32::from(le16(&header,2)?);
                let w=u32::from(le16(&header,4)?);let h=u32::from(le16(&header,6)?);
                if w==0||h==0||x+w>u32::from(width)||y+h>u32::from(height)||header[8]&0x18!=0
                    ||(palette(&mut source,header[8],b,c)?.is_none()&&global.is_none()){
                    return Err("E_ENCODING: actual GIF frame extent and palette".into());
                }
                if !(2..=8).contains(&source.byte()?){return Err("E_ENCODING: GIF actual raster code size".into());}
                let at=source.at;source.sub_blocks(length,false,b,c)?;
                if source.at<=at+1{return Err("E_TRUNCATED: GIF has no source raster".into());}
                if delays.len()>=100_000{return Err("E_LIMIT: actual GIF frame clock".into());}
                if delays.len()==delays.capacity(){
                    let new=delays.capacity().saturating_mul(2).max(16).min(100_000);
                    b.reserve(u64::try_from(amount(new,2)?)?)?;let old=delays.capacity();
                    delays.try_reserve_exact(new-delays.len())?;b.release(u64::try_from(amount(old,2)?)?);
                }
                let delay=pending.take().unwrap_or(0);
                duration_centiseconds=duration_centiseconds.checked_add(u64::from(delay)).ok_or("E_LIMIT: actual GIF cycle time")?;
                delays.push(delay);
            }
            _=>return Err("E_ENCODING: actual GIF block header".into()),
        }
    }
    if !ended||source.at!=length||pending.is_some()||delays.is_empty(){
        return Err("E_TRUNCATED: actual GIF clock trailer and complete frame controls".into());
    }
    let plays=match repeat{None=>1,Some(0)=>0,Some(repeat)=>u64::from(repeat)+1};
    Ok(GifClock{delays,duration_centiseconds,plays,width,height})
}

#[derive(Clone,Copy)]
pub(super) enum GifView{Full,Describe,Window([usize;4],[usize;4]),Overview([usize;4],[usize;4]),Playback(usize)}

pub(super) fn gif(source:&mut impl ImageByteSource,program:&Value,view:GifView,b:&mut Budget,c:&AtomicBool,
    mut observe:impl FnMut(RgbaImage,usize,&mut Budget,&AtomicBool)->Result<()>)->Result<Visited>{
    let maximum=required(program,"maximumFrames")?;let maximum_pixels=required(program,"maximumPixels")?;
    let maximum_frame=required(program,"maximumFramePixels")?;let metadata_limit=required(program,"maximumMetadataBytes")?;
    let encoded_limit=required(program,"maximumEncodedFrameBytes")?;
    // Admit the fixed source headers and simultaneously live palettes
    // before allocating them, separately from any frame/display buffer.
    let mut metadata_used=4096usize;
    if metadata_used>metadata_limit{return Err("E_BUDGET: GIF metadata".into());}
    b.reserve(metadata_used as u64)?;
    let length=source.len();let mut source=OriginalGif{source,at:0};let signature=source.take(6)?;
    if signature.as_slice()!=b"GIF87a"&&signature.as_slice()!=b"GIF89a"{return Err("E_MEDIA: GIF signature".into());}
    let descriptor=source.take(7)?;
    let width=u32::from(le16(&descriptor,0)?);let height=u32::from(le16(&descriptor,2)?);
    let pixels=usize::try_from(u64::from(width)*u64::from(height))?;
    if pixels==0||pixels>maximum_frame||pixels>maximum_pixels{return Err("E_BUDGET: GIF logical canvas".into());}
    let global=palette(&mut source,descriptor[4],b,c)?;
    let background=descriptor[5];
    let opaque_background=global.as_deref().map(|palette|gif_color(palette,background)).transpose()?;
    let transparent=image::Rgba([0,0,0,0]);
    // GIF composition and disposal are pixel-local. Keep the requested
    // rectangle through the complete timeline, or no pixels for a clock
    // description. Source canvas limits still apply to the real original.
    let(cx,cy,cw,ch)=match view{
        GifView::Full|GifView::Overview(_,_)|GifView::Playback(_)=>(0,0,width,height),
        GifView::Describe=>(0,0,0,0),
        GifView::Window(origin,extent)=>{
            let x=u32::try_from(origin[3])?;let y=u32::try_from(origin[2])?;
            if x>=width||y>=height{return Err("E_SCOPE: GIF window outside actual logical canvas".into());}
            let w=u32::try_from(extent[3])?.min(width-x);let h=u32::try_from(extent[2])?.min(height-y);
            (x,y,w,h)
        },
    };
    let canvas_pixels=amount(usize::try_from(cw)?,usize::try_from(ch)?)?;
    let canvas_bytes=amount(canvas_pixels,4)?;b.reserve(canvas_bytes as u64)?;
    let mut canvas=RgbaImage::new(cw,ch);
    let mut clocks=Vec::new();let mut controls=Vec::<Value>::new();
    let mut time=Time::new(0,1)?;let mut pending=None::<GifControl>;let mut loop_count=None::<u16>;
    let mut ended=false;
    while source.at<length{
        b.charge(1,c)?;
        match source.byte()?{
            0x3b=>{ended=true;break;}
            0x21=>{
                let label=source.byte()?;
                if label==0xf9{
                    if pending.is_some()||source.byte()?!=4{return Err("E_MEDIA: GIF graphic control extent or repetition".into());}
                    let control=source.take(4)?;let disposal=(control[0]>>2)&7;
                    // User-interactive playback and undefined disposal cannot
                    // truthfully be represented as a fixed automatic timeline.
                    if control[0]&0xe2!=0||disposal>3||source.byte()?!=0{return Err("E_CAPABILITY: GIF unsupported graphic control".into());}
                    pending=Some(GifControl{delay:le16(&control,1)?,disposal,transparent:if control[0]&1!=0{Some(control[3])}else{None}});
                }else if label==0xff{
                    if source.byte()?!=11{return Err("E_MEDIA: GIF application identifier extent".into());}
                    let app=source.take(11)?;let is_loop=app.as_slice()==b"NETSCAPE2.0"||app.as_slice()==b"ANIMEXTS1.0";
                    let available=metadata_limit.checked_sub(metadata_used).ok_or("E_BUDGET: GIF metadata")?;
                    let start=source.at;let data=source.sub_blocks(available,is_loop,b,c)?;
                    metadata_used=metadata_used.checked_add(source.at-start+13).filter(|n|*n<=metadata_limit).ok_or("E_BUDGET: GIF application metadata")?;
                    if is_loop{
                        if data.len()!=3||data[0]!=1||loop_count.is_some(){return Err("E_MEDIA: GIF loop extension".into());}
                        loop_count=Some(le16(&data,1)?);
                    }
                    let capacity=data.capacity();drop(data);b.release(capacity as u64);
                }else if label==0xfe{
                    let start=source.at;let available=metadata_limit.checked_sub(metadata_used).ok_or("E_BUDGET: GIF comment")?;
                    source.sub_blocks(available,false,b,c)?;
                    metadata_used=metadata_used.checked_add(source.at-start+2).filter(|n|*n<=metadata_limit).ok_or("E_BUDGET: GIF comment extent")?;
                }else{
                    // Plain text is a graphic rendering block; skipping it
                    // would falsely claim complete visual evidence.
                    return Err("E_CAPABILITY: unsupported GIF rendering/extension block".into());
                }
            }
            0x2c=>{
                if clocks.len()>=maximum||clocks.len().checked_add(1).and_then(|n|n.checked_mul(pixels)).is_none_or(|n|n>maximum_pixels){
                    return Err("E_BUDGET: complete GIF canvas frames".into());
                }
                let image=source.take(9)?;
                let x=u32::from(le16(&image,0)?);let y=u32::from(le16(&image,2)?);
                let w=u32::from(le16(&image,4)?);let h=u32::from(le16(&image,6)?);let packed=image[8];
                if w==0||h==0||x.checked_add(w).is_none_or(|n|n>width)||y.checked_add(h).is_none_or(|n|n>height)||packed&0x18!=0{
                    return Err("E_MEDIA: GIF actual raster rectangle or reserved bits".into());
                }
                let local=palette(&mut source,packed,b,c)?;
                let palette=local.as_deref().or(global.as_deref()).ok_or("E_MEDIA: GIF raster lacks actual color table")?;
                let control=pending.take().unwrap_or_default();
                if let Some(index)=control.transparent{gif_color(palette,index)?;}
                let minimum=source.byte()?;
                let rw=usize::try_from(w)?;let rh=usize::try_from(h)?;
                let raster_pixels=amount(rw,rh)?;
                if clocks.is_empty(){
                    let fill=if control.transparent.is_some(){transparent}else{opaque_background.unwrap_or(transparent)};
                    b.charge(canvas_pixels as u64,c)?;for pixel in canvas.pixels_mut(){*pixel=fill;}
                }
                let xs=x.max(cx)..(x+w).min(cx+cw);
                let ys=y.max(cy)..(y+h).min(cy+ch);
                let retained_width=xs.end.saturating_sub(xs.start);
                let retained_height=ys.end.saturating_sub(ys.start);
                let clipped=amount(usize::try_from(retained_width)?,usize::try_from(retained_height)?)?;
                // Restore-to-previous needs only the overlapping part of
                // the actual frame rectangle, never the source canvas.
                let previous=if control.disposal==3&&clipped!=0{
                    let mut saved=vector(clipped,b)?;
                    for row in ys.clone(){
                        b.charge(u64::from(retained_width),c)?;
                        for column in xs.clone(){saved.push(*canvas.get_pixel(column-cx,row-cy));}
                    }
                    Some(saved)
                }else{None};
                let interlaced=packed&0x40!=0;
                let mut position=0usize;let mut target_row=0u32;
                super::gif_conditioning::visit_range_gif_indices(&mut *source.source,&mut source.at,
                    minimum,raster_pixels,encoded_limit,b,c,|index,b,c|{
                        let column=position%rw;
                        if column==0{
                            b.charge(u64::from(w)*4,c)?;
                            target_row=u32::try_from(super::gif_conditioning::interlace_y(position/rw,rh,interlaced)?)?;
                        }
                        if control.transparent!=Some(index){
                            // Invalid off-window palette indices are still
                            // rejected; the retained viewport is not a
                            // looser original-syntax or clock admission.
                            let color=gif_color(palette,index)?;
                            let column=x+u32::try_from(column)?;let row=y+target_row;
                            if xs.contains(&column)&&ys.contains(&row){canvas.put_pixel(column-cx,row-cy,color);}
                        }
                        position+=1;Ok(())
                    })?;
                if position!=raster_pixels{return Err("E_INTEGRITY: GIF interlace coverage".into());}
                reserve_items(&mut clocks,1,b)?;reserve_items(&mut controls,1,b)?;
                metadata_used=metadata_used.checked_add(1024).filter(|n|*n<=metadata_limit).ok_or("E_BUDGET: GIF frame metadata")?;
                b.reserve(1024)?;
                let retain=match view{
                    GifView::Full=>true,GifView::Describe=>false,GifView::Playback(target)=>clocks.len()==target,
                    GifView::Window(origin,extent)|GifView::Overview(origin,extent)=>clocks.len().checked_sub(origin[1]).is_some_and(|offset|offset<extent[1]),
                };
                if retain{let frame=copy_display_canvas(&canvas,b,c)?;observe(frame,clocks.len(),b,c)?;}
                let delay=Time::new(i128::from(control.delay),100)?;
                clocks.push((time,Some(delay)));time=time.add(delay)?;
                controls.push(json!({"rectangle":[x,y,w,h],"delayCentiseconds":control.delay,"disposal":control.disposal,
                    "transparentIndex":control.transparent,"interlaced":interlaced,"localPalette":packed&0x80!=0}));
                if control.disposal==2{
                    let fill=if control.transparent.is_some(){transparent}else{opaque_background.unwrap_or(transparent)};
                    for row in ys.clone(){
                        b.charge(u64::from(retained_width),c)?;
                        for column in xs.clone(){canvas.put_pixel(column-cx,row-cy,fill);}
                    }
                }else if let Some(previous)=previous{
                    let mut at=0usize;
                    for row in ys{
                        b.charge(u64::from(retained_width),c)?;
                        for column in xs.clone(){canvas.put_pixel(column-cx,row-cy,previous[at]);at+=1;}
                    }
                    let bytes=held(&previous)?;drop(previous);b.release(bytes);
                }
            }
            _=>return Err("E_MEDIA: invalid GIF block introducer".into()),
        }
    }
    if !ended||source.at!=length||pending.is_some()||clocks.is_empty(){
        return Err("E_TRUNCATED: complete GIF rendering blocks and trailer".into());
    }
    let total=pixels.checked_mul(clocks.len()).ok_or("E_LIMIT: complete GIF pixel extent")?;
    drop(canvas);b.release(canvas_bytes as u64);
    Ok((clocks,json!({"container":"gif","codec":"gif-lzw","sourceVersion":std::str::from_utf8(&signature)?,
        "sourceCanvas":[width,height],"backgroundIndex":background,"pixelAspectByte":descriptor[6],
        "loopRepeatCount":loop_count,"frameControls":controls,"zeroDelayMeaning":"source-declared; playback may apply a display policy",
        "backgroundPolicy":"transparent-if-frame-declares-transparency-otherwise-global-background",
        "originalResourcePreserved":true,"colorProfiles":"original-resource-retained; no colorimetric calibration asserted"}),total,(width,height)))
}

#[derive(Clone,Copy)]
pub(super) enum ApngView{Full,Describe,Window([usize;4],[usize;4]),Overview([usize;4],[usize;4])}
struct ApngViewport{image:RgbaImage,origin:[u32;2],raw:[u32;2],display:[u32;2],orientation:u16}
impl ApngViewport{
    fn new(raw:[u32;2],orientation:u16,view:ApngView,b:&mut Budget)->Result<Self>{
        let display=if orientation>=5{[raw[1],raw[0]]}else{raw};
        let(origin,extent)=match view{
            ApngView::Full|ApngView::Overview(_,_) =>([0,0],display),
            ApngView::Describe=>([0,0],[0,0]),
            ApngView::Window(origin,extent)=>{
                let x=u32::try_from(origin[3])?;let y=u32::try_from(origin[2])?;
                if x>=display[0]||y>=display[1]{return Err("E_SCOPE: APNG window outside actual display canvas".into());}
                ([x,y],[u32::try_from(extent[3])?.min(display[0]-x),u32::try_from(extent[2])?.min(display[1]-y)])
            },
        };
        let bytes=amount(amount(usize::try_from(extent[0])?,usize::try_from(extent[1])?)?,4)?;
        b.reserve(u64::try_from(bytes)?)?;
        Ok(Self{image:RgbaImage::new(extent[0],extent[1]),origin,raw,display,orientation})
    }
    fn presented(&self,x:u32,y:u32)->Result<(u32,u32)>{
        let(x,y)=super::png_conditioning::oriented_xy(
            self.raw[0]as usize,self.raw[1]as usize,self.orientation,x as usize,y as usize);
        Ok((u32::try_from(x)?,u32::try_from(y)?))
    }
}
fn apng_logical_extent(header:&[u8;13])->Result<[u32;2]>{Ok([be32(header,0)?,be32(header,4)?])}

pub(super) fn apng(source:&mut impl ImageByteSource,program:&Value,view:ApngView,b:&mut Budget,c:&AtomicBool,
    mut observe:impl FnMut(RgbaImage,usize,&mut Budget,&AtomicBool)->Result<()>)->Result<Visited>{
    let maximum=required(program,"maximumFrames")?;
    let maximum_pixels=required(program,"maximumPixels")?;
    let maximum_frame=required(program,"maximumFramePixels")?;
    let metadata_limit=required(program,"maximumMetadataBytes")?;
    let encoded_limit=required(program,"maximumEncodedFrameBytes")?;
    if exact::<8>(source,0,b,c)?!=*b"\x89PNG\r\n\x1a\n"{return Err("E_MEDIA: original APNG signature".into());}
    b.reserve(65536)?;let mut scratch=vec![0u8;65536];
    let length=source.len();let mut at=8usize;
    let mut header=None::<[u8;13]>;
    let mut canvas=None::<ApngViewport>;
    let mut global=Vec::<ProjectedChunk>::new();
    
    let mut controls=Vec::<Control>::new();
    let mut current=None::<Control>;
    let mut data=Vec::<ProjectedChunk>::new();
    let(mut expected_sequence,mut declared,mut plays,mut ended)=(0u32,None::<usize>,0u32,false);
    let(mut idat,mut idat_closed,mut default_excluded)=(false,false,false);
    let mut source_orientation=None;
    let mut metadata_used=8192usize;
    if metadata_used>metadata_limit{return Err("E_BUDGET: actual APNG metadata grant".into());}
    b.reserve(metadata_used as u64)?;
    let mut finish=|source:&mut _,control:Control,data:&mut Vec<ProjectedChunk>,canvas:&mut Option<ApngViewport>,header:&[u8;13],
        global:&[ProjectedChunk],controls:&mut Vec<Control>,orientation:u16,b:&mut Budget|->Result<()>{
        if data.is_empty()||controls.len()>=maximum{return Err("E_TYPE: actual APNG frame data/count".into());}
        let raw=apng_logical_extent(header)?;
        let pixels=usize::try_from(u64::from(raw[0])*u64::from(raw[1]))?;
        if controls.len().checked_add(1).and_then(|n|n.checked_mul(pixels)).is_none_or(|value|value>maximum_pixels){
            return Err("E_BUDGET: complete APNG canvas pixels".into());
        }
        if control.width==0||control.height==0||control.x.checked_add(control.width).is_none_or(|n|n>raw[0])
            ||control.y.checked_add(control.height).is_none_or(|n|n>raw[1])||control.dispose>2||control.blend>1{
            return Err("E_TYPE: actual APNG frame rectangle/control".into());
        }
        if canvas.is_none(){*canvas=Some(ApngViewport::new(raw,orientation,view,b)?);}
        let canvas=canvas.as_mut().ok_or("E_INVARIANT: APNG presentation viewport")?;
        if canvas.raw!=raw||canvas.orientation!=orientation{return Err("E_CAPABILITY: changing animation display extent".into());}
        let [cx,cy]=canvas.origin;
        // The orientation is an exact axis permutation/reflection.
        // Per-pixel Source/Over/disposal can be applied directly in the
        // requested presentation rectangle without rotating a full canvas.
        let (ax,ay)=canvas.presented(control.x,control.y)?;
        let (zx,zy)=canvas.presented(control.x+control.width-1,control.y+control.height-1)?;
        let xs=ax.min(zx).max(cx)..(ax.max(zx)+1).min(cx+canvas.image.width());
        let ys=ay.min(zy).max(cy)..(ay.max(zy)+1).min(cy+canvas.image.height());
        let w=xs.end.saturating_sub(xs.start);let h=ys.end.saturating_sub(ys.start);
        let clipped=amount(usize::try_from(w)?,usize::try_from(h)?)?;
        let mut ihdr=*header;ihdr[..4].copy_from_slice(&control.width.to_be_bytes());ihdr[4..8].copy_from_slice(&control.height.to_be_bytes());
        let previous=if control.dispose==2&&clipped!=0{
            let mut saved=vector(clipped,b)?;
            for y in ys.clone(){
                b.charge(u64::from(w),c)?;
                for x in xs.clone(){saved.push(*canvas.image.get_pixel(x-cx,y-cy));}
            }
            Some(saved)
        }else{None};
        b.with_live_scope(|b|{
            let mut frame=FramePng::new(source,&ihdr,global,data,metadata_limit,encoded_limit,b,c)?;
            // Decode all actual frame pixels and entropy (including off
            // window and unreturned times). Only composition is clipped.
            super::png_conditioning::visit_apng_frame_codes(&mut frame,maximum_frame,[control.width,control.height],b,c,|x,y,source,b,c|{
                if clipped==0{return Ok(());}
                b.charge(4,c)?;
                let(tx,ty)=canvas.presented(control.x+u32::try_from(x)?,control.y+u32::try_from(y)?)?;
                if !xs.contains(&tx)||!ys.contains(&ty){return Ok(());}
                b.charge(12,c)?;
                let target=canvas.image.get_pixel_mut(tx-cx,ty-cy);
                if control.blend==0{target.0=source;}
                else{
                    let sa=u32::from(source[3]);let da=u32::from(target[3]);let alpha=sa*255+da*(255-sa);
                    for channel in 0..3{target[channel]=if alpha==0{0}else{
                        ((u32::from(source[channel])*sa*255+u32::from(target[channel])*da*(255-sa)+alpha/2)/alpha)as u8
                    };}
                    target[3]=((alpha+127)/255)as u8;
                }
                Ok(())
            })
        })?;
        reserve_items(controls,1,b)?;
        let retain=match view{
            ApngView::Full=>true,ApngView::Describe=>false,
            ApngView::Window(origin,extent)|ApngView::Overview(origin,extent)=>controls.len().checked_sub(origin[1]).is_some_and(|offset|offset<extent[1]),
        };
        if retain{let frame=copy_display_canvas(&canvas.image,b,c)?;observe(frame,controls.len(),b,c)?;}
        controls.push(control);
        if control.dispose==1{
            for y in ys.clone(){b.charge(u64::from(w),c)?;for x in xs.clone(){
                canvas.image.put_pixel(x-cx,y-cy,image::Rgba([0,0,0,0]));
            }}
        }else if let Some(previous)=previous{
            let mut at=0usize;
            for y in ys{
                b.charge(u64::from(w),c)?;
                for x in xs.clone(){canvas.image.put_pixel(x-cx,y-cy,previous[at]);at+=1;}
            }
            let bytes=held(&previous)?;drop(previous);b.release(bytes);
        }
        data.clear();Ok(())
    };
    while at<length{
        b.charge(1,c)?;
        let raw=exact::<8>(source,at,b,c)?;
        let body_len=usize::try_from(be32(&raw,0)?)?;let kind:[u8;4]=raw[4..].try_into()?;
        let body_start=at.checked_add(8).ok_or("E_LIMIT: APNG chunk body")?;
        let end=body_start.checked_add(body_len).ok_or("E_LIMIT: APNG chunk payload")?;
        let expected=u32::from_be_bytes(exact::<4>(source,end,b,c)?);
        let(actual,projected)=original_crc(source,&kind,body_start,body_len,&mut scratch,b,c)?;
        if actual!=expected{return Err("E_INTEGRITY: actual PNG/APNG chunk checksum".into());}
        at=end.checked_add(4).ok_or("E_LIMIT: PNG source offset")?;
        if header.is_none()&&kind!=*b"IHDR"{return Err("E_TYPE: actual APNG begins with its image header".into());}
        if idat&&kind!=*b"IDAT"{idat_closed=true;}
        match &kind{
            b"IHDR"=>{
                if header.is_some()||body_len!=13||body_start!=16{return Err("E_TYPE: actual PNG header".into());}
                let body=exact::<13>(source,body_start,b,c)?;let width=be32(&body,0)?;let height=be32(&body,4)?;
                let pixels=usize::try_from(u64::from(width)*u64::from(height))?;
                if pixels==0||pixels>maximum_frame||pixels>maximum_pixels{return Err("E_BUDGET: actual APNG canvas extent".into());}
                header=Some(body);
            },
            b"acTL"=>{
                if declared.is_some()||idat||body_len!=8{return Err("E_TYPE: actual APNG animation control".into());}
                let body=exact::<8>(source,body_start,b,c)?;let count=usize::try_from(be32(&body,0)?)?;
                if count==0||count>maximum{return Err("E_BUDGET: actual APNG declared frames".into());}
                let [width,height]=apng_logical_extent(header.as_ref().ok_or("E_TYPE: actual APNG canvas")?)?;
                let pixels=usize::try_from(u64::from(width)*u64::from(height))?;
                if count.checked_mul(pixels).is_none_or(|n|n>maximum_pixels){return Err("E_BUDGET: complete actual APNG pixel extent".into());}
                let collection_bytes=amount(count,std::mem::size_of::<Control>())?;
                metadata_used=metadata_used.checked_add(collection_bytes).filter(|n|*n<=metadata_limit).ok_or("E_BUDGET: actual APNG frame metadata")?;
                reserve_items(&mut controls,count,b)?;
                declared=Some(count);plays=be32(&body,4)?;
            },
            b"fcTL"=>{
                if declared.is_none()||body_len!=26{return Err("E_TYPE: actual APNG frame sequence".into());}
                let body=exact::<26>(source,body_start,b,c)?;
                if be32(&body,0)?!=expected_sequence{return Err("E_TYPE: actual APNG frame sequence".into());}
                expected_sequence=expected_sequence.checked_add(1).ok_or("E_LIMIT: APNG sequence")?;
                if let Some(control)=current{
                    finish(source,control,&mut data,&mut canvas,header.as_ref().ok_or("E_TYPE: APNG header")?,
                        &global,&mut controls,source_orientation.unwrap_or(1),b)?;
                }else{default_excluded=idat;}
                if controls.len()>=declared.ok_or("E_TYPE: APNG declared schedule")?{return Err("E_TYPE: excess actual APNG frame controls".into());}
                let numerator=u16::from_be_bytes(body[20..22].try_into()?);let denominator=u16::from_be_bytes(body[22..24].try_into()?);
                current=Some(Control{width:be32(&body,4)?,height:be32(&body,8)?,x:be32(&body,12)?,y:be32(&body,16)?,
                    delay:Time::new(i128::from(numerator),u128::from(if denominator==0{100}else{denominator}))?,dispose:body[24],blend:body[25]});
            },
            b"IDAT"=>{
                if idat_closed{return Err("E_TYPE: actual contiguous PNG default-image data".into());}idat=true;
                if let Some(control)=current{
                    let raw=apng_logical_extent(header.as_ref().ok_or("E_TYPE: actual APNG source canvas")?)?;
                    if !controls.is_empty()||control.x!=0||control.y!=0||[control.width,control.height]!=raw{
                        return Err("E_TYPE: actual APNG default frame covers its PNG canvas".into());
                    }
                    if data.len()==data.capacity(){metadata_used=metadata_used.checked_add(std::mem::size_of::<ProjectedChunk>()).filter(|n|*n<=metadata_limit).ok_or("E_BUDGET: APNG data fragments")?;}
                    reserve_items(&mut data,1,b)?;data.push(ProjectedChunk{kind,source:body_start,len:body_len,crc:expected.to_be_bytes()});
                }
            },
            b"fdAT"=>{
                if !idat||current.is_none()||body_len<4||u32::from_be_bytes(exact::<4>(source,body_start,b,c)?)!=expected_sequence||controls.is_empty()&&!default_excluded{
                    return Err("E_TYPE: actual APNG data sequence".into());
                }
                expected_sequence=expected_sequence.checked_add(1).ok_or("E_LIMIT: APNG sequence")?;
                if data.len()==data.capacity(){metadata_used=metadata_used.checked_add(std::mem::size_of::<ProjectedChunk>()).filter(|n|*n<=metadata_limit).ok_or("E_BUDGET: APNG data fragments")?;}
                reserve_items(&mut data,1,b)?;
                data.push(ProjectedChunk{kind:*b"IDAT",source:body_start+4,len:body_len-4,
                    crc:projected.ok_or("E_INVARIANT: verified projected APNG data checksum")?.to_be_bytes()});
            },
            b"IEND"=>{
                if body_len!=0{return Err("E_TYPE: PNG terminal chunk".into());}
                if let Some(control)=current{
                    finish(source,control,&mut data,&mut canvas,header.as_ref().ok_or("E_TYPE: APNG header")?,
                        &global,&mut controls,source_orientation.unwrap_or(1),b)?;
                }
                ended=true;break;
            },
            b"eXIf"=>{
                if idat||source_orientation.is_some(){return Err("E_TYPE: actual animation orientation must precede its frames".into());}
                if body_len>metadata_limit.saturating_sub(metadata_used){return Err("E_BUDGET: actual original EXIF metadata".into());}
                let body=read_vec(source,body_start,body_len,b,c)?;source_orientation=Some(orientation(&body,b,c)?);
                drop(body);b.release(body_len as u64);
            },
            _=>{
                if !idat&&(kind[0]&32!=0||kind==*b"PLTE"){
                    // Only decoding-relevant fields enter each reconstructed
                    // frame. The complete original resource retains all other
                    // source annotations without making them model inputs.
                    if matches!(&kind,b"PLTE"|b"tRNS"|b"cHRM"|b"gAMA"|b"iCCP"|b"sRGB"|b"sBIT"){
                        metadata_used=metadata_used.checked_add(std::mem::size_of::<ProjectedChunk>()).filter(|n|*n<=metadata_limit).ok_or("E_BUDGET: APNG global metadata")?;
                        reserve_items(&mut global,1,b)?;global.push(ProjectedChunk{kind,source:body_start,len:body_len,crc:expected.to_be_bytes()});
                    }
                }else if kind[0]&32==0{return Err("E_CAPABILITY: unknown or misplaced critical PNG chunk".into());}
            }
        }
    }
    drop(finish);drop(scratch);b.release(65536);
    if !ended||at!=length||declared!=Some(controls.len()){return Err("E_TRUNCATED: complete APNG frame schedule".into());}
    let canvas=canvas.ok_or("E_TYPE: APNG canvas")?;
    let [width,height]=canvas.raw;let pixels=usize::try_from(u64::from(width)*u64::from(height))?;
    let total=pixels.checked_mul(controls.len()).ok_or("E_LIMIT: APNG total pixels")?;
    let [dw,dh]=canvas.display;
    let live=u64::try_from(canvas.image.as_raw().len())?;
    drop(canvas);b.release(live);
    let mut time=Time::new(0,1)?;let mut clocks=vector(controls.len(),b)?;
    for control in &controls{b.charge(1,c)?;clocks.push((time,Some(control.delay)));time=time.add(control.delay)?;}
    let allocations=held(&controls)?.checked_add(held(&global)?).and_then(|n|n.checked_add(held(&data).ok()?)).ok_or("E_LIMIT: APNG metadata release")?;
    drop(controls);drop(global);drop(data);b.release(allocations);
    Ok((clocks,json!({"container":"apng","codec":"png","plays":plays,"sourceCanvas":[width,height],"sourceOrientation":source_orientation,
        "orientationApplied":source_orientation.is_some_and(|value|value!=1),"defaultImageExcludedFromTimeline":default_excluded,
        "pixelSpace":"source-codec-raster-with-explicit-orientation","colorProfiles":"retained-in-original-resource; no colorimetric calibration asserted",
        "zeroDelayMeaning":"source-declared-as-fast-as-possible"}),total,(dw,dh)))
}

// ZipArchive receives a seekable authenticated byte source, not a copied
// compressed archive. Preflight validates central and local bindings before
// allowing the generic inflater to allocate its index.
struct OriginalArchive<'a,S>{source:&'a mut S,position:usize,cancel:&'a AtomicBool}
impl<S:ImageByteSource> Read for OriginalArchive<'_,S>{
    fn read(&mut self,out:&mut[u8])->std::io::Result<usize>{
        if self.cancel.load(Ordering::Relaxed){return Err(std::io::Error::other("E_CANCELLED"));}
        let n=out.len().min(65536).min(self.source.len().saturating_sub(self.position));
        if n==0{return Ok(0);}
        self.source.read_at(self.position,&mut out[..n]).map_err(|error|std::io::Error::other(error.to_string()))?;
        self.position+=n;Ok(n)
    }
}
impl<S:ImageByteSource> Seek for OriginalArchive<'_,S>{
    fn seek(&mut self,to:SeekFrom)->std::io::Result<u64>{
        if self.cancel.load(Ordering::Relaxed){return Err(std::io::Error::other("E_CANCELLED"));}
        let value=match to{SeekFrom::Start(n)=>i128::from(n),SeekFrom::Current(n)=>self.position as i128+i128::from(n),SeekFrom::End(n)=>self.source.len()as i128+i128::from(n)};
        if value<0||value>self.source.len()as i128{return Err(std::io::Error::other("E_RANGE: original archive seek"));}
        self.position=value as usize;Ok(self.position as u64)
    }
}
fn zip_index(source:&mut impl ImageByteSource,maximum:usize,metadata_limit:usize,member_limit:usize,b:&mut Budget,c:&AtomicBool)->Result<u64>{
    let length=source.len();let tail_start=length.saturating_sub(65557);let tail_len=length-tail_start;
    let tail=read_vec(source,tail_start,tail_len,b,c)?;let mut terminal=None;
    for at in (0..tail.len().saturating_sub(21)).rev(){b.charge(1,c)?;if span(&tail,at,4)?==b"PK\x05\x06"{
        let comment=usize::from(le16(&tail,at+20)?);if at.checked_add(22).and_then(|v|v.checked_add(comment))==Some(tail.len()){terminal=Some(at);break;}
    }}
    let end=terminal.ok_or("E_TRUNCATED: actual original ZIP end directory")?;
    if le16(&tail,end+4)?!=0||le16(&tail,end+6)?!=0{return Err("E_CAPABILITY: multi-disk ZIP source".into());}
    let mut count=u64::from(le16(&tail,end+10)?);let mut size=u64::from(le32(&tail,end+12)?);let mut start=u64::from(le32(&tail,end+16)?);
    let end_abs=tail_start.checked_add(end).ok_or("E_LIMIT: ZIP end offset")?;
    if count==65535||size==u64::from(u32::MAX)||start==u64::from(u32::MAX){
        let locator=end_abs.checked_sub(20).ok_or("E_TRUNCATED: original ZIP64 locator")?;
        let raw=exact::<20>(source,locator,b,c)?;
        if &raw[..4]!=b"PK\x06\x07"||le32(&raw,4)?!=0||le32(&raw,16)?!=1{return Err("E_TYPE: original ZIP64 single-disk locator".into());}
        let record=usize::try_from(le64(&raw,8)?)?;let raw=exact::<56>(source,record,b,c)?;let extent=le64(&raw,4)?;
        if &raw[..4]!=b"PK\x06\x06"||extent<44||record.checked_add(12).and_then(|v|v.checked_add(usize::try_from(extent).ok()?)).is_none_or(|v|v>locator){return Err("E_TRUNCATED: original ZIP64 end record".into());}
        if le32(&raw,16)?!=0||le32(&raw,20)?!=0{return Err("E_CAPABILITY: multi-disk ZIP64 source".into());}
        count=le64(&raw,32)?;if le64(&raw,24)?!=count{return Err("E_TYPE: ZIP64 disk entry coverage".into());}
        size=le64(&raw,40)?;start=le64(&raw,48)?;
    }else if u64::from(le16(&tail,end+8)?)!=count{return Err("E_TYPE: ZIP disk entry coverage".into());}
    drop(tail);b.release(tail_len as u64);
    let count=usize::try_from(count)?;let start=usize::try_from(start)?;let size=usize::try_from(size)?;
    if count==0||count>maximum||size>metadata_limit||start.checked_add(size).is_none_or(|v|v>end_abs){return Err("E_BUDGET: original ZIP central-directory extent".into());}
    let bytes=read_vec(source,start,size,b,c)?;
    let directory_end=bytes.len();let mut at=0usize;let mut names=vector::<&[u8]>(count,b)?;
    for _ in 0..count{b.charge(1,c)?;
        if at.checked_add(46).is_none_or(|v|v>directory_end)||span(&bytes,at,4)?!=b"PK\x01\x02"{return Err("E_TRUNCATED: actual ZIP central entry".into());}
        let flags=le16(&bytes,at+8)?;let compression=le16(&bytes,at+10)?;
        if flags&0x41!=0||!matches!(compression,0|8){return Err("E_CAPABILITY: unsupported encrypted/compressed archive member".into());}
        let name=usize::from(le16(&bytes,at+28)?);let extra=usize::from(le16(&bytes,at+30)?);let comment=usize::from(le16(&bytes,at+32)?);
        let next=at.checked_add(46).and_then(|v|v.checked_add(name)).and_then(|v|v.checked_add(extra)).and_then(|v|v.checked_add(comment)).filter(|v|*v<=directory_end).ok_or("E_TRUNCATED: ZIP entry fields")?;
        if name==0||le16(&bytes,at+34)?!=0{return Err("E_SCOPE: actual direct ZIP member name/disk".into());}
        let mut uncompressed=u64::from(le32(&bytes,at+24)?);let mut compressed=u64::from(le32(&bytes,at+20)?);let mut local=u64::from(le32(&bytes,at+42)?);
        if [uncompressed,compressed,local].contains(&u64::from(u32::MAX)){
            let mut field=at+46+name;let limit=field+extra;let mut found=false;
            while field<limit{if limit-field<4{return Err("E_TRUNCATED: ZIP extra field".into());}
                let tag=le16(&bytes,field)?;let n=usize::from(le16(&bytes,field+2)?);field+=4;
                if field.checked_add(n).is_none_or(|v|v>limit){return Err("E_TRUNCATED: ZIP extra extent".into());}
                if tag==1{if found{return Err("E_TYPE: unique ZIP64 actual sizes".into());}let mut used=0usize;
                    for target in [&mut uncompressed,&mut compressed,&mut local]{if *target==u64::from(u32::MAX){
                        if used.checked_add(8).is_none_or(|v|v>n){return Err("E_TRUNCATED: ZIP64 member size/offset".into());}*target=le64(&bytes,field+used)?;used+=8;}}found=true;}
                field+=n;
            }if !found{return Err("E_TRUNCATED: ZIP64 member size".into());}
        }
        if uncompressed>member_limit as u64||compressed>length as u64||local>=start as u64{return Err("E_BUDGET: actual ZIP member extent".into());}
        let filename=span(&bytes,at+46,name)?;
        if flags&0x800!=0{std::str::from_utf8(filename)?;}else if !filename.is_ascii(){return Err("E_CAPABILITY: actual ZIP member encoding".into());}
        let local=usize::try_from(local)?;let header=exact::<30>(source,local,b,c)?;
        if local.checked_add(30).is_none_or(|v|v>start)||&header[..4]!=b"PK\x03\x04"{return Err("E_TRUNCATED: original ZIP local header".into());}
        let local_name=usize::from(le16(&header,26)?);let local_extra=usize::from(le16(&header,28)?);
        let payload=local.checked_add(30).and_then(|n|n.checked_add(local_name)).and_then(|n|n.checked_add(local_extra)).ok_or("E_LIMIT: ZIP local payload")?;
        if local_name!=name||payload.checked_add(usize::try_from(compressed)?).is_none_or(|v|v>start)||le16(&header,6)?!=flags||le16(&header,8)?!=compression{return Err("E_INTEGRITY: ZIP local/central member binding".into());}
        let local_filename=read_vec(source,local+30,local_name,b,c)?;
        if local_filename.as_slice()!=filename{return Err("E_INTEGRITY: ZIP local/central member name".into());}
        drop(local_filename);b.release(local_name as u64);
        names.push(filename);at=next;
    }
    if at!=directory_end{return Err("E_TYPE: complete actual ZIP directory coverage".into());}
    b.charge((size as u64).checked_mul(u64::from(usize::BITS-count.max(1).leading_zeros())).ok_or("E_LIMIT: ZIP name-order work")?,c)?;
    names.sort_unstable();if names.windows(2).any(|p|p[0]==p[1]){return Err("E_CONFLICT: duplicate original ZIP name".into());}
    let allocated=held(&names)?;drop(names);drop(bytes);b.release(allocated+size as u64);
    let storage=(size as u64).checked_mul(16).and_then(|v|(count as u64).checked_mul(2048).and_then(|rows|v.checked_add(rows))).ok_or("E_LIMIT: original ZIP index admission")?;
    if storage>metadata_limit as u64{return Err("E_BUDGET: actual ZIP metadata/index storage".into());}
    b.reserve(storage)?;b.charge((size as u64).checked_mul(64).ok_or("E_LIMIT: ZIP directory parsing work")?,c)?;Ok(storage)
}

#[derive(Clone,Copy)]
pub(super) enum ArchiveView<'a>{Full,Window(&'a std::ops::Range<usize>),Sparse(&'a[usize])}
impl ArchiveView<'_>{
    fn admit(self,count:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
        match self{
            Self::Full=>{},
            Self::Window(span)=>{
                if span.is_empty()||span.end>count{return Err("E_CLOCK: selected original archive range beyond the acquired schedule".into());}
            },
            Self::Sparse(frames)=>{
                if frames.is_empty(){return Err("E_CLOCK: empty selected original archive observations".into());}
                let mut previous=None;
                for &frame in frames{
                    b.charge(1,c)?;
                    if frame>=count||previous.is_some_and(|prior|prior>=frame){
                        return Err("E_CLOCK: selected original archive observations must be distinct ordered source frames".into());
                    }
                    previous=Some(frame);
                }
            },
        }
        Ok(())
    }
    fn contains(self,frame:usize)->bool{
        match self{Self::Full=>true,Self::Window(span)=>span.contains(&frame),
            Self::Sparse(frames)=>frames.binary_search(&frame).is_ok()}
    }
}
pub(super) fn ugoira(source:&mut impl ImageByteSource,inputs:&Value,program:&Value,retained:Option<&std::ops::Range<usize>>,b:&mut Budget,c:&AtomicBool,observe:impl FnMut(RgbaImage,usize,&mut Budget,&AtomicBool)->Result<()>)->Result<Visited>{
    ugoira_view(source,inputs,program,retained.map_or(ArchiveView::Full,ArchiveView::Window),b,c,observe)
}
pub(super) fn ugoira_view(source:&mut impl ImageByteSource,inputs:&Value,program:&Value,view:ArchiveView<'_>,b:&mut Budget,c:&AtomicBool,mut observe:impl FnMut(RgbaImage,usize,&mut Budget,&AtomicBool)->Result<()>)->Result<Visited>{
    let maximum=required(program,"maximumFrames")?;
    let maximum_frame=required(program,"maximumFramePixels")?;
    let maximum_pixels=required(program,"maximumPixels")?;
    let metadata_limit=required(program,"maximumMetadataBytes")?;
    let encoded_limit=required(program,"maximumEncodedFrameBytes")?;
    let index=zip_index(source,maximum.checked_add(1).ok_or("E_LIMIT: Ugoira entries")?,metadata_limit,encoded_limit.max(metadata_limit),b,c)?;
    let mut archive=zip::ZipArchive::new(OriginalArchive{source,position:0,cancel:c})?;
    b.charge(0,c)?;
    let embedded=archive.file_names().any(|name|name=="animation.json");
    let supplied=inputs.get("schedule").filter(|value|!value.is_null());
    let schedule=if embedded{
        b.reserve(131072)?;
        let mut source=archive.by_name("animation.json")?;
        let extent=usize::try_from(source.size())?;
        if extent==0||extent>metadata_limit{return Err("E_BUDGET: actual Ugoira timing metadata".into());}
        let raw=read_member(&mut source,extent,b,c)?;
        drop(source);b.release(131072);
        let parsed=schedule_json(&raw,metadata_limit,b,c)?;
        let allocation=raw.capacity();drop(raw);b.release(allocation as u64);
        if supplied.is_some_and(|value|value!=&parsed){return Err("E_CONFLICT: supplied Ugoira timing differs from its actual source schedule".into());}
        parsed
    }else{
        let supplied=supplied.ok_or("E_CLOCK: source Ugoira archive has no acquired frame schedule")?;
        let extent=crate::native_program::value_bytes(supplied,metadata_limit as u64,0)?;
        b.reserve(extent)?;b.charge(extent.div_ceil(std::mem::size_of::<Value>()as u64),c)?;supplied.clone()
    };
    let rows=schedule["frames"].as_array().filter(|rows|!rows.is_empty()&&rows.len()<=maximum).ok_or("E_TYPE: actual Ugoira frame schedule")?;
    if archive.len()!=rows.len().checked_add(usize::from(embedded)).ok_or("E_LIMIT: exact Ugoira entry coverage")?{
        return Err("E_TYPE: complete Ugoira schedule must identify every actual frame member".into());
    }
    view.admit(rows.len(),b,c)?;
    let mut dimensions=None;
    let mut clocks=vector(rows.len(),b)?;
    let mut source_pixels=0usize;let mut decoded_pixels=0usize;let mut time=Time::new(0,1)?;
    let mut seen=std::collections::BTreeSet::new();
    let seen_memory=amount(rows.len(),128)?;
    b.reserve(seen_memory as u64)?;
    for row in rows{
        b.charge(1,c)?;
        let name=row["file"].as_str().filter(|name|!name.is_empty()).ok_or("E_TYPE: Ugoira frame member")?;
        if name=="animation.json"||name.contains('/')||name.contains('\\')||name.contains('\0')||!seen.insert(name){
            return Err("E_SCOPE: distinct direct Ugoira frame members".into());
        }
        let delay=row["delay"].as_u64().ok_or("E_CLOCK: exact Ugoira millisecond delay")?;
        let duration=Time::new(i128::from(delay),1000)?;
        b.reserve(131072)?;
        let mut source=archive.by_name(name)?;
        let extent=usize::try_from(source.size())?;
        if extent==0||extent>encoded_limit{return Err("E_BUDGET: encoded Ugoira frame".into());}
        let raw=read_member(&mut source,extent,b,c)?;
        drop(source);b.release(131072);
        let format=image::guess_format(&raw)?;
        if !matches!(format,image::ImageFormat::Png|image::ImageFormat::Jpeg|image::ImageFormat::WebP){
            return Err("E_CAPABILITY: actual Ugoira image codec".into());
        }
        // Every member remains bound to its authenticated ZIP entry, exact
        // bytes, declared schedule and oriented coded canvas. For an
        // selected raster consumer only the enrolled source ordinals need
        // to be reconstructed; other members keep their exact header and
        // clock authority without a claim about their decoded pixels.
        let (actual,image)=if view.contains(clocks.len()){
            let image=decode_image(&raw,format,maximum_frame,maximum_pixels.saturating_sub(source_pixels),None,b,c)?;
            (image.dimensions(),Some(image))
        }else{
            let(width,height,orientation)=image_header(&raw,format,b,c)?;
            (if orientation>=5{(height,width)}else{(width,height)},None)
        };
        if dimensions.is_some_and(|first|first!=actual){
            return Err("E_CAPABILITY: changing Ugoira display extent needs independent native segments".into());
        }
        let pixels=usize::try_from(u64::from(actual.0)*u64::from(actual.1))?;
        if pixels>maximum_frame{return Err("E_BUDGET: actual original Ugoira frame canvas".into());}
        source_pixels=source_pixels.checked_add(pixels).filter(|n|*n<=maximum_pixels).ok_or("E_BUDGET: complete actual Ugoira pixels")?;
        dimensions=Some(actual);
        if let Some(image)=image{
            decoded_pixels=decoded_pixels.checked_add(pixels).ok_or("E_LIMIT: decoded original Ugoira frame pixels")?;
            observe(image,clocks.len(),b,c)?;
        }
        clocks.push((time,Some(duration)));time=time.add(duration)?;
        let allocation=raw.capacity();drop(raw);b.release(allocation as u64);
    }
    drop(archive);drop(seen);b.release(index+seen_memory as u64);
    b.reserve(8192)?;
    Ok((clocks,json!({"container":"ugoira","codec":"independent-images","schedule":schedule,
        "pixelSpace":"source-codec-raster-with-explicit-orientation","sourceOrientationsApplied":true,
        "colorProfiles":"retained-in-original-resource; no colorimetric calibration asserted",
        "zeroDelayMeaning":"source-declared-as-fast-as-possible"}),decoded_pixels,dimensions.ok_or("E_MEDIA: no actual archive display frames")?))
}

#[cfg(test)]
mod projected_png_tests{
    use super::*;
    use std::cell::Cell;

    struct Counted<'a>{bytes:&'a[u8],observed:&'a Cell<usize>}
    impl ImageByteSource for Counted<'_>{
        fn len(&self)->usize{self.bytes.len()}
        fn read_at(&mut self,at:usize,out:&mut[u8])->Result<()>{
            out.copy_from_slice(span(self.bytes,at,out.len())?);
            self.observed.set(self.observed.get()+out.len());Ok(())
        }
    }

    #[test]
    fn original_fdat_checksum_and_virtual_idat_are_bound_by_one_original_scan()->Result<()>{
        let bytes=b"\x00\x00\x00\x05compressed";
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let observed=Cell::new(0);
        let mut source=Counted{bytes,observed:&observed};
        // Three-byte reads split the source prefix across two blocks.
        let (original,projected)=original_crc(&mut source,b"fdAT",0,bytes.len(),&mut[0;3],&mut b,&c)?;
        assert_eq!(observed.get(),bytes.len());
        assert_eq!(original,checksum(b"fdAT",bytes,&mut b,&c)?);
        let expected=checksum(b"IDAT",&bytes[4..],&mut b,&c)?.to_be_bytes();
        let data=[ProjectedChunk{kind:*b"IDAT",source:4,len:bytes.len()-4,crc:projected.unwrap().to_be_bytes()}];
        let mut frame=FramePng::new(&mut source,&[0;13],&[],&data,65536,65536,&mut b,&c)?;
        assert_eq!(observed.get(),bytes.len());
        let mut virtual_bytes=vec![0u8;frame.len()];frame.read_at(0,&mut virtual_bytes)?;
        assert_eq!(&virtual_bytes[37..41],b"IDAT");
        assert_eq!(&virtual_bytes[41..41+data[0].len],&bytes[4..]);
        assert_eq!(&virtual_bytes[41+data[0].len..45+data[0].len],&expected);
        assert_eq!(observed.get(),bytes.len()+data[0].len);
        Ok(())
    }
}

#[cfg(test)]
mod streamed_gif_tests{
    use super::*;
    #[test]
    fn bounded_frame_lzw_restores_only_previous_rectangle_and_checks_trailing_extent()->Result<()>{
        let mut raw=b"GIF89a\x02\x00\x01\x00\x80\x00\x00\xff\x00\x00\x00\x00\xff".to_vec();
        raw.extend([0x2c,0,0,0,0,2,0,1,0,0,2,2,4,10,0]);
        raw.extend([0x21,0xf9,4,12,1,0,0,0,0x2c,1,0,0,0,1,0,1,0,0,2,2,0x4c,1,1,0,0]);
        raw.extend([0x2c,0,0,0,0,1,0,1,0,0,2,2,0x4c,1,0,0x3b]);
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let mut program=json!({"maximumFrames":3,"maximumPixels":6,"maximumFramePixels":2,
            "maximumMetadataBytes":65536,"maximumEncodedFrameBytes":3});
        let mut observed=Vec::new();
        let (clock,_,total,extent)=gif(&mut SliceSource(&raw),&program,GifView::Full,&mut b,&c,|image,at,b,_|{
            assert_eq!(at,observed.len());
            observed.push([image.get_pixel(0,0).0,image.get_pixel(1,0).0]);
            b.release(8);Ok(())
        })?;
        let red=[255,0,0,255];let blue=[0,0,255,255];
        assert_eq!(observed,vec![[red,red],[red,blue],[blue,red]]);
        assert_eq!((clock.len(),total,extent),(3,6,(2,1)));
        program["maximumEncodedFrameBytes"]=json!(2);
        let mut b=Budget::new(1<<20,1<<20);let mut observed=0;
        assert!(gif(&mut SliceSource(&raw),&program,GifView::Full,&mut b,&c,|_,_,b,_|{
            observed+=1;b.release(8);Ok(())
        }).is_err());
        assert_eq!(observed,1);
        Ok(())
    }
}
