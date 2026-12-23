//! Streaming, checked PNG conditioning for E01/E02. The source remains an
//! immutable compressed resource. Supports all legal still PNG sample formats
//! and Adam7; presentation orientation is applied before window sampling.
//! Source code values are conditioned to the existing 8-bit RGBA input
//! semantics, not falsely interpreted as calibrated scene radiance.
use super::amount;
use sha2::{Digest,Sha256};
use crate::{owned_inference::Budget,Result};
use image::RgbaImage;
use std::sync::atomic::AtomicBool;

const SCRATCH:usize=512*1024;
const ADAM7:[(usize,usize,usize,usize);7]=[
    (0,0,8,8),(4,0,8,8),(0,4,4,8),(2,0,4,4),
    (0,2,2,4),(1,0,2,2),(0,1,1,2)];

fn checked_add(a:usize,z:usize)->Result<usize>{a.checked_add(z).ok_or_else(||"E_LIMIT: PNG conditioning allocation".into())}
fn checked_product(values:&[usize])->Result<usize>{values.iter().try_fold(1,|a,n|amount(a,*n))}
fn filled<T:Clone>(count:usize,value:T)->Result<Vec<T>>{
    let mut out=Vec::new();out.try_reserve_exact(count)?;out.resize(count,value);Ok(out)
}
fn pass_count(size:usize,start:usize,stride:usize)->usize{
    if size<=start{0}else{(size-start-1)/stride+1}
}
fn row_bytes(width:usize,samples:usize,depth:usize)->Result<usize>{
    Ok(checked_add(checked_product(&[width,samples,depth])?,7)?/8)
}
/// A read-only native byte source. Implementations must return exactly the
/// requested bounded bytes or a typed failure; no host paths are accepted.
pub(crate) trait ImageByteSource{
    fn len(&self)->usize;
    fn read_at(&mut self,offset:usize,out:&mut[u8])->Result<()>;
}
pub(crate) struct SliceSource<'a>(pub(crate) &'a[u8]);
impl ImageByteSource for SliceSource<'_>{
    fn len(&self)->usize{self.0.len()}
    fn read_at(&mut self,offset:usize,out:&mut[u8])->Result<()>{
        let end=checked_add(offset,out.len())?;
        out.copy_from_slice(self.0.get(offset..end).ok_or("E_TRUNCATED: bounded original range")?);Ok(())
    }
}
fn read_at(source:&mut impl ImageByteSource,offset:usize,out:&mut[u8],b:&mut Budget,c:&AtomicBool)->Result<()>{
    if checked_add(offset,out.len())?>source.len(){return Err("E_TRUNCATED: bounded PNG range".into());}
    b.charge(u64::try_from(out.len())?.div_ceil(16)+1,c)?;
    source.read_at(offset,out)
}
fn crc_update(crc:&mut u32,bytes:&[u8]){
    for &byte in bytes{*crc^=u32::from(byte);for _ in 0..8{*crc=(*crc>>1)^(0xedb88320u32&0u32.wrapping_sub(*crc&1));}}
}

/// TIFF IFD0 and ExifIFD presentation metadata, read by bounded offsets.
/// Only declared orientation and standard sRGB authority are interpreted;
/// unsupported or conflicting colorimetric fields remain explicit blockers.
pub(super) fn exif_presentation_details(source:&mut impl ImageByteSource,start:usize,length:usize,b:&mut Budget,c:&AtomicBool)->Result<(u16,Option<u8>,bool,bool)>{
    let mut prefix=[0u8;6];
    if length<8{return Err("E_TRUNCATED: EXIF TIFF header".into());}
    read_at(source,start,&mut prefix,b,c)?;
    let skip=if &prefix==b"Exif\0\0"{6}else{0};
    let base=checked_add(start,skip)?;let extent=length-skip;
    let mut head=[0u8;8];
    if extent<8{return Err("E_TRUNCATED: EXIF TIFF header".into());}
    read_at(source,base,&mut head,b,c)?;
    let little=match &head[..2]{b"II"=>true,b"MM"=>false,_=>return Err("E_TYPE: actual EXIF byte order".into())};
    let short=|a:&[u8]|->Result<u16>{let a:[u8;2]=a.try_into()?;Ok(if little{u16::from_le_bytes(a)}else{u16::from_be_bytes(a)})};
    let long=|a:&[u8]|->Result<u32>{let a:[u8;4]=a.try_into()?;Ok(if little{u32::from_le_bytes(a)}else{u32::from_be_bytes(a)})};
    if short(&head[2..4])?!=42{return Err("E_TYPE: actual EXIF TIFF identity".into());}
    let mut offset=usize::try_from(long(&head[4..8])?)?;
    let mut orientation=None;let mut exif_ifd=None;let mut color=None;let mut unsupported=false;
    for directory in 0..2{
        if offset<8||checked_add(offset,2)?>extent{return Err("E_TRUNCATED: actual EXIF directory offset".into());}
        let mut count=[0u8;2];read_at(source,checked_add(base,offset)?,&mut count,b,c)?;
        let count=usize::from(short(&count)?);let first=checked_add(offset,2)?;
        if checked_add(checked_add(first,amount(count,12)?)?,4)?>extent{return Err("E_TRUNCATED: EXIF entries".into());}
        for i in 0..count{
            let mut row=[0u8;12];read_at(source,checked_add(base,checked_add(first,amount(i,12)?)?)?,&mut row,b,c)?;
            let tag=short(&row[..2])?;
            if directory==0&&tag==0x112{
                if orientation.is_some()||short(&row[2..4])?!=3||long(&row[4..8])?!=1{return Err("E_TYPE: unique actual EXIF orientation".into());}
                let value=short(&row[8..10])?;
                if !(1..=8).contains(&value){return Err("E_TYPE: actual EXIF orientation domain".into());}
                orientation=Some(value);
            }else if directory==0&&tag==0x8769{
                if exif_ifd.is_some()||short(&row[2..4])?!=4||long(&row[4..8])?!=1{return Err("E_TYPE: unique actual ExifIFD pointer".into());}
                exif_ifd=Some(usize::try_from(long(&row[8..12])?)?);
            }else if tag==0xa001{
                if color.is_some()||short(&row[2..4])?!=3||long(&row[4..8])?!=1{return Err("E_TYPE: unique actual EXIF color space".into());}
                color=Some(short(&row[8..10])?);
            }else if matches!(tag,0x12d|0x13e|0x13f|0x211|0x214|0x8773|0xa500){
                // Transfer function, white point, primaries, YCbCr coefficients,
                // reference levels, embedded ICC or a nonstandard gamma.
                unsupported=true;
            }
        }
        if directory==0{if let Some(next)=exif_ifd{if next==offset{return Err("E_TYPE: cyclic EXIF directory".into());}offset=next;}else{break;}}
    }
    let intent=if color==Some(1){Some(0)}else{None};
    // 0xffff explicitly says EXIF has no calibrated color-space claim.
    // It is not a contradictory transform when the container supplies a
    // separately authenticated complete ICC or PNG color declaration.
    let uncalibrated=color==Some(65535);
    unsupported|=color.is_some_and(|v|v!=1&&v!=65535);
    Ok((orientation.unwrap_or(1),intent,unsupported,uncalibrated))
}

pub(super) fn exif_presentation(source:&mut impl ImageByteSource,start:usize,length:usize,b:&mut Budget,c:&AtomicBool)->Result<(u16,Option<u8>,bool)>{
    let(orientation,intent,unsupported,uncalibrated)=exif_presentation_details(source,start,length,b,c)?;
    Ok((orientation,intent,unsupported||uncalibrated))
}

pub(super) fn exif_orientation(source:&mut impl ImageByteSource,start:usize,length:usize,b:&mut Budget,c:&AtomicBool)->Result<u16>{
    Ok(exif_presentation(source,start,length,b,c)?.0)
}

use super::image_color::{ColorTransform,PngColor};

struct Header{width:usize,height:usize,depth:usize,color:u8,samples:usize,
    interlaced:bool,orientation:u16,palette:Option<Vec<u8>>,transparency:Option<Vec<u8>>,
    compressed:u64,digest:String,srgb_intent:Option<u8>,icc_present:bool,png_color:Option<PngColor>,other_color_metadata:bool}
impl Header{
    fn parse(source:&mut impl ImageByteSource,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let mut signature=[0u8;8];read_at(source,0,&mut signature,b,c)?;
        if &signature!=b"\x89PNG\r\n\x1a\n"{return Err("E_TYPE: actual PNG signature".into());}
        let mut hash=Sha256::new();hash.update(signature);
        let(mut palette,mut transparency):(Option<Vec<u8>>,Option<Vec<u8>>)=(None,None);
        let(mut idat,mut closed,mut ended)=(false,false,false);
        let mut exif=None;let mut exif_intent=None;let mut exif_uncalibrated=false;let mut srgb_intent=None;let mut other_color_metadata=false;
        let mut gamma=None;let mut chromaticities=None;let mut icc_present=false;
        let mut compressed=0u64;let mut pos=8usize;
        let mut dimensions=None;
        // The entire compressed source is authenticated, but only one
        // bounded payload block and small relevant metadata remain live.
        let mut scratch=filled(65536,0u8)?;
        while pos<source.len(){
            let mut chunk=[0u8;8];read_at(source,pos,&mut chunk,b,c)?;
            hash.update(chunk);
            let n=usize::try_from(u32::from_be_bytes(chunk[..4].try_into()?))?;
            let k:[u8;4]=chunk[4..].try_into()?;
            if n>0x7fff_ffff||!k.iter().all(u8::is_ascii_alphabetic)||!k[2].is_ascii_uppercase(){
                return Err("E_TYPE: actual PNG chunk identifier/extent".into());
            }
            let start=checked_add(pos,8)?;let end=checked_add(start,n)?;
            let next=checked_add(end,4)?;
            if next>source.len(){return Err("E_TRUNCATED: PNG chunk extent".into());}
            if dimensions.is_none()&&(&k!=b"IHDR"||pos!=8){return Err("E_TYPE: first PNG header required".into());}
            if idat && &k!=b"IDAT"{closed=true;}
            let keep=match &k{
                b"IHDR"=>{if n!=13||dimensions.is_some(){return Err("E_TYPE: unique PNG image header".into());}true},
                b"PLTE"=>{if n==0||n>768||n%3!=0{return Err("E_TYPE: PNG palette extent".into());}true},
                b"tRNS"=>{if n==0||n>256{return Err("E_TYPE: PNG transparency extent".into());}true},
                b"sRGB"=>{if n!=1||idat||palette.is_some()||srgb_intent.is_some(){return Err("E_TYPE: unique PNG sRGB intent".into());}true},
                b"gAMA"=>{if n!=4||idat||palette.is_some()||gamma.is_some(){return Err("E_TYPE: unique PNG gamma".into());}true},
                b"cHRM"=>{if n!=32||idat||palette.is_some()||chromaticities.is_some(){return Err("E_TYPE: unique PNG chromaticities".into());}true},
                _=>false,
            };
            let mut retained=if keep{Vec::with_capacity(n)}else{Vec::new()};
            let mut crc=!0u32;crc_update(&mut crc,&k);
            let mut at=start;
            while at<end{
                let size=(end-at).min(scratch.len());
                let bytes=&mut scratch[..size];
                read_at(source,at,bytes,b,c)?;
                b.charge(u64::try_from(size)?.checked_mul(9).ok_or("E_LIMIT: PNG checksum/hash work")?,c)?;
                crc_update(&mut crc,bytes);hash.update(&*bytes);
                if keep{retained.extend_from_slice(bytes);}
                at=checked_add(at,size)?;
            }
            let mut expected=[0u8;4];read_at(source,end,&mut expected,b,c)?;hash.update(expected);
            if !crc!=u32::from_be_bytes(expected){return Err("E_INTEGRITY: actual PNG source checksum".into());}
            match &k{
                b"IHDR"=>{
                    let width=usize::try_from(u32::from_be_bytes(retained[..4].try_into()?))?;
                    let height=usize::try_from(u32::from_be_bytes(retained[4..8].try_into()?))?;
                    if width==0||height==0||width>0x7fff_ffff||height>0x7fff_ffff||amount(width,height)?>maximum{
                        return Err("E_BUDGET: actual original PNG pixel extent".into());
                    }
                    let depth=usize::from(retained[8]);let color=retained[9];
                    let samples=match(color,depth){
                        (0,1|2|4|8|16)=>1,(2,8|16)=>3,(3,1|2|4|8)=>1,
                        (4,8|16)=>2,(6,8|16)=>4,
                        _=>return Err("E_TYPE: actual PNG color/depth combination".into()),
                    };
                    if retained[10]!=0||retained[11]!=0||retained[12]>1{return Err("E_TYPE: PNG compression/filter/interlace method".into());}
                    dimensions=Some((width,height,depth,color,samples,retained[12]==1));
                },
                b"PLTE"=>{
                    let(_,_,depth,color,_,_)=dimensions.ok_or("E_TYPE: PNG header required")?;
                    if idat||palette.is_some()||transparency.is_some()||matches!(color,0|4)||(color==3&&n/3>1usize<<depth){
                        return Err("E_TYPE: actual PNG palette extent/order".into());
                    }
                    palette=Some(retained);
                },
                b"tRNS"=>{
                    let(_,_,depth,color,_,_)=dimensions.ok_or("E_TYPE: PNG header required")?;
                    let valid=match color{
                        0=>n==2,2=>n==6,3=>palette.as_ref().is_some_and(|p|n<=p.len()/3),_=>false,
                    };
                    if idat||transparency.is_some()||!valid{return Err("E_TYPE: actual PNG transparency extent/order".into());}
                    if color!=3{
                        let max=(1u32<<depth)-1;
                        if retained.chunks_exact(2).any(|p|u32::from(u16::from_be_bytes([p[0],p[1]]))>max){
                            return Err("E_TYPE: PNG transparent sample exceeds source depth".into());
                        }
                    }
                    transparency=Some(retained);
                },
                b"sRGB"=>{if retained[0]>3{return Err("E_TYPE: PNG sRGB rendering intent".into());}srgb_intent=Some(retained[0]);},
                b"gAMA"=>{let v=u32::from_be_bytes(retained[..].try_into()?);if v==0{return Err("E_TYPE: positive PNG gamma".into());}gamma=Some(v);},
                b"cHRM"=>{let mut v=[0u32;8];for(i,word)in retained.chunks_exact(4).enumerate(){v[i]=u32::from_be_bytes(word.try_into()?);}chromaticities=Some(v);},
                b"iCCP"=>{if idat||palette.is_some()||icc_present||srgb_intent.is_some()||n<4{return Err("E_CONFLICT: actual PNG ICC order/authority".into());}icc_present=true;},
                b"cICP"|b"sBIT"|b"mDCv"|b"cLLi"=>{other_color_metadata=true;},
                b"eXIf"=>{
                    if exif.is_some(){return Err("E_CONFLICT: actual PNG orientation sources".into());}
                    let(orientation,intent,unsupported,uncalibrated)=exif_presentation_details(source,start,n,b,c)?;
                    exif_intent=intent;exif_uncalibrated=uncalibrated;
                    exif=Some(orientation);other_color_metadata|=unsupported;
                },
                b"IDAT"=>{
                    let(_,_,_,color,_,_)=dimensions.ok_or("E_TYPE: PNG header required")?;
                    if closed||(color==3&&palette.is_none()){
                        return Err("E_TYPE: noncontiguous PNG data or missing indexed palette".into());
                    }
                    idat=true;compressed=compressed.checked_add(u64::try_from(n)?).ok_or("E_LIMIT: PNG compressed extent")?;
                },
                b"acTL"|b"fcTL"|b"fdAT"=>return Err("E_CAPABILITY: still PNG cannot hide a separate animation timeline".into()),
                b"IEND"=>{
                    if n!=0||next!=source.len(){return Err("E_TYPE: complete PNG terminal extent".into());}
                    ended=true;break;
                },
                _ if k[0].is_ascii_uppercase()=>return Err("E_UNSUPPORTED: unknown critical PNG chunk".into()),
                _=>{},
            }
            pos=next;
        }
        if !ended||!idat||compressed==0{return Err("E_TRUNCATED: PNG has no complete compressed image stream".into());}
        let(width,height,depth,color,samples,interlaced)=dimensions.ok_or("E_TYPE: PNG header required")?;
        // The PNG standard sRGB chunk is authoritative. Redundant standard
        // gAMA/cHRM values do not make a compatible sRGB source unsupported.
        const SRGB_CHRM:[u32;8]=[31270,32900,64000,33000,30000,60000,15000,6000];
        if icc_present&&!matches!(color,2|3|6){return Err("E_CAPABILITY: RGB ICC requires an actual RGB or indexed PNG source".into());}
        if icc_present&&srgb_intent.is_some(){return Err("E_CONFLICT: actual PNG ICC and sRGB authority".into());}
        let png_color=if !icc_present&&srgb_intent.is_none()&&exif_intent.is_none()&&matches!(color,0|2|3|4|6){
            gamma.zip(chromaticities).map(|(gamma,chromaticities)|PngColor{gamma,chromaticities})
        }else{None};
        if srgb_intent.is_none()&&!icc_present&&png_color.is_none(){srgb_intent=exif_intent;}
        if !icc_present&&png_color.is_none(){other_color_metadata|=gamma.is_some_and(|v|srgb_intent.is_none()||v!=45455)||
            chromaticities.is_some_and(|v|srgb_intent.is_none()||v!=SRGB_CHRM);}
        if icc_present&&exif_intent.is_some(){other_color_metadata=true;}
        if exif_uncalibrated&&!icc_present&&png_color.is_none()&&srgb_intent.is_none(){other_color_metadata=true;}
        Ok(Self{width,height,depth,color,samples,interlaced,orientation:exif.unwrap_or(1),palette,transparency,compressed,digest:format!("{:x}",hash.finalize()),srgb_intent,icc_present,png_color,other_color_metadata})
    }
    fn display_extent(&self)->(usize,usize){
        if self.orientation>=5{(self.height,self.width)}else{(self.width,self.height)}
    }
    fn sample(&self,row:&[u8],index:usize)->u16{
        match self.depth{
            16=>u16::from_be_bytes([row[index*2],row[index*2+1]]),
            8=>u16::from(row[index]),
            n=>{let bit=index*n;u16::from((row[bit/8]>>(8-n-bit%8))&((1u8<<n)-1))}
        }
    }
    /// Expanded unsigned RGBA code values. The supported source bit depths
    /// divide 65535 exactly, so no original sample precision is discarded.
    fn rgba16(&self,row:&[u8],pixel:usize)->Result<[u16;4]>{
        let at=pixel*self.samples;let sample=|i|self.sample(row,at+i);
        let max=(1u32<<self.depth)-1;
        let expand=|n:u16|(u32::from(n)*65535/max)as u16;
        let transparent=|i:usize|self.transparency.as_deref().map(|p|u16::from_be_bytes([p[i*2],p[i*2+1]]));
        Ok(match self.color{
            0=>{let n=sample(0);let v=expand(n);[v,v,v,if transparent(0)==Some(n){0}else{65535}]},
            2=>{let rgb=[sample(0),sample(1),sample(2)];[expand(rgb[0]),expand(rgb[1]),expand(rgb[2]),
                if (0..3).all(|i|transparent(i)==Some(rgb[i])){0}else{65535}]},
            3=>{let i=usize::from(sample(0));let p=self.palette.as_deref().ok_or("E_TYPE: missing PNG palette")?;
                let rgb=p.get(i*3..i*3+3).ok_or("E_INTEGRITY: PNG palette index outside actual entries")?;
                [u16::from(rgb[0])*257,u16::from(rgb[1])*257,u16::from(rgb[2])*257,
                    u16::from(self.transparency.as_deref().and_then(|t|t.get(i)).copied().unwrap_or(255))*257]},
            4=>{let v=expand(sample(0));[v,v,v,expand(sample(1))]},
            6=>[expand(sample(0)),expand(sample(1)),expand(sample(2)),expand(sample(3))],
            _=>return Err("E_TYPE: unsupported PNG sample layout".into()),
        })
    }
    fn rgba(&self,row:&[u8],pixel:usize)->Result<[u8;4]>{
        Ok(self.rgba16(row,pixel)?.map(|v|((u32::from(v)+128)/257)as u8))
    }
}

/// A single zlib stream spanning adjacent IDAT chunks. No concatenated
/// compressed allocation or expanded canvas. StreamEnd and exact compressed
/// consumption are required, not merely a successful number of output rows.
struct Inflate<'a,S:ImageByteSource>{
    source:&'a mut S,next:usize,at:usize,end:usize,buffer:Vec<u8>,used:usize,filled:usize,ended:bool,z:flate2::Decompress
}
impl<'a,S:ImageByteSource> Inflate<'a,S>{
    fn new(source:&'a mut S)->Result<Self>{Ok(Self{source,next:8,at:0,end:0,buffer:filled(65536,0)?,used:0,filled:0,ended:false,z:flate2::Decompress::new(true)})}
    fn refill(&mut self,b:&mut Budget,c:&AtomicBool)->Result<()>{
        if self.used<self.filled{return Ok(());}
        self.used=0;self.filled=0;
        while self.at==self.end&&self.next<self.source.len(){
            let mut chunk=[0u8;8];read_at(self.source,self.next,&mut chunk,b,c)?;
            let n=usize::try_from(u32::from_be_bytes(chunk[..4].try_into()?))?;
            let start=checked_add(self.next,8)?;let end=checked_add(start,n)?;
            self.next=checked_add(end,4)?;
            if self.next>self.source.len(){return Err("E_TRUNCATED: PNG second-pass chunk extent".into());}
            if &chunk[4..]==b"IDAT"{self.at=start;self.end=end;}
        }
        let take=(self.end-self.at).min(self.buffer.len());
        if take!=0{
            read_at(self.source,self.at,&mut self.buffer[..take],b,c)?;
            self.at=checked_add(self.at,take)?;self.filled=take;
        }
        Ok(())
    }
    fn read(&mut self,out:&mut[u8],b:&mut Budget,c:&AtomicBool)->Result<usize>{
        if self.ended||out.is_empty(){return Ok(0);}
        loop{
            b.charge(0,c)?;self.refill(b,c)?;
            // Bound both sides of each native inflate call, including an
            // exceptionally wide row or a chunk with negligible expansion.
            const QUANTUM:usize=8192;
            let input_end=self.used+(self.filled-self.used).min(QUANTUM);
            let input=&self.buffer[self.used..input_end];
            let out_len=out.len().min(QUANTUM);
            let admitted=u64::try_from(input.len())?.checked_mul(16)
                .and_then(|n|n.checked_add((out_len as u64)*4+1)).ok_or("E_LIMIT: bounded PNG inflate work")?;
            b.charge(admitted,c)?;
            let a=self.z.total_in();let z=self.z.total_out();
            // The input/output budget remains charged if the codec fails.
            let status=self.z.decompress(input,&mut out[..out_len],if input.is_empty(){flate2::FlushDecompress::Finish}else{flate2::FlushDecompress::None})?;
            let consumed=usize::try_from(self.z.total_in()-a)?;
            let produced=usize::try_from(self.z.total_out()-z)?;
            if consumed>input.len()||produced>out_len{return Err("E_INTEGRITY: PNG inflate exceeded admitted span".into());}
            b.settle_admitted_work(admitted,u64::try_from(consumed)?*16+u64::try_from(produced)?*4+1)?;
            self.used=checked_add(self.used,consumed)?;
            if status==flate2::Status::StreamEnd{self.ended=true;}
            b.charge(0,c)?;
            if produced!=0||self.ended{return Ok(produced);}
            if consumed==0{return Err("E_TRUNCATED: PNG deflate did not reach a complete stream".into());}
        }
    }
    fn exact(&mut self,mut out:&mut[u8],b:&mut Budget,c:&AtomicBool)->Result<()>{
        while !out.is_empty(){
            let n=self.read(out,b,c)?;
            if n==0{return Err("E_TRUNCATED: PNG scanline data".into());}
            out=&mut out[n..];
        }
        Ok(())
    }
    fn finish(&mut self,total:u64,b:&mut Budget,c:&AtomicBool)->Result<()>{
        let mut extra=[0u8;1];
        if self.read(&mut extra,b,c)?!=0||!self.ended||self.z.total_in()!=total{
            return Err("E_INTEGRITY: PNG expanded or compressed stream exceeds the exact source image".into());
        }
        Ok(())
    }
}

fn paeth(a:u8,b:u8,c:u8)->u8{
    let(a,b,c)=(i32::from(a),i32::from(b),i32::from(c));let p=a+b-c;
    let(pa,pb,pc)=((p-a).abs(),(p-b).abs(),(p-c).abs());
    if pa<=pb&&pa<=pc{a as u8}else if pb<=pc{b as u8}else{c as u8}
}
fn unfilter(filter:u8,current:&mut[u8],previous:&[u8],step:usize)->Result<()>{
    if filter>4{return Err("E_TYPE: invalid PNG scanline filter".into());}
    for i in 0..current.len(){
        let a=if i>=step{current[i-step]}else{0};
        let z=previous[i];let d=if i>=step{previous[i-step]}else{0};
        let prediction=match filter{
            0=>0,1=>a,2=>z,3=>((u16::from(a)+u16::from(z))/2)as u8,4=>paeth(a,z,d),_=>unreachable!(),
        };
        current[i]=current[i].wrapping_add(prediction);
    }
    Ok(())
}

fn sinc(x:f64)->f64{
    if x==0.{1.}else if x.fract()==0.{0.}else{let p=std::f64::consts::PI*x;p.sin()/p}
}
fn lanczos(x:f64)->f64{if x.abs()>=3.{0.}else{sinc(x)*sinc(x/3.)}}

/// Separable source-pixel-center Lanczos3 on the explicitly selected
/// oriented window. Only destination-axis normalization and one row/column
/// of contributions are retained. The final destination is the sole raster.
struct Axis{
    begin:usize,end:usize,output:usize,origin:usize,ratio:f64,scale:f64,normal:Vec<f64>
}
impl Axis{
    fn new(begin:usize,length:usize,canvas:usize,origin:usize,output:usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if length==0||canvas==0||output==0||checked_add(origin,output)?>canvas{return Err("E_TYPE: empty PNG conditioning axis".into());}
        let end=checked_add(begin,length)?;
        let ratio=length as f64/canvas as f64;let scale=ratio.max(1.);
        let mut axis=Self{begin,end,output,origin,ratio,scale,normal:filled(output,0.)?};
        for dest in 0..output{
            let center=axis.center(dest);let support=3.*scale;
            let first=((center-support).ceil().max(begin as f64))as usize;
            let last=((center+support).floor().min((end-1)as f64))as usize;
            if first>last{return Err("E_INTEGRITY: empty PNG filter support".into());}
            b.charge(u64::try_from(last-first+1)?.checked_mul(32).ok_or("E_LIMIT: PNG filter normalization work")?,c)?;
            let mut norm=0.;for x in first..=last{norm+=lanczos((x as f64-center)/scale);}
            if !norm.is_finite()||norm.abs()<1e-12{return Err("E_INTEGRITY: degenerate PNG filter normalization".into());}
            axis.normal[dest]=norm;
        }
        Ok(axis)
    }
    fn center(&self,dest:usize)->f64{self.begin as f64+((self.origin+dest)as f64+0.5)*self.ratio-0.5}
    fn destinations(&self,source:usize)->std::ops::Range<usize>{
        if source<self.begin||source>=self.end{return 0..0;}
        if self.ratio==1.{let index=source-self.begin;if index<self.origin||index-self.origin>=self.output{return 0..0;}let index=index-self.origin;return index..index+1;}
        let s=source as f64+0.5-self.begin as f64;let support=3.*self.scale;
        // A conservative one-index margin avoids excluding a nonzero tap
        // due to floating-point rounding; weight() discards zero support.
        let first=(((s-support)/self.ratio-0.5-self.origin as f64).floor().max(0.))as usize;
        let end=(((s+support)/self.ratio-0.5-self.origin as f64).ceil()+1.).max(0.)as usize;
        first.min(self.output)..end.min(self.output)
    }
    fn source_support(&self)->std::ops::Range<usize>{
        if self.ratio==1.{
            let first=self.begin+self.origin;
            return first..first+self.output;
        }
        // Every destination centre is between these two centres. Keep an
        // extra source-pixel guard around the extreme Lanczos support so
        // projection and block admission cannot disagree at a rounded edge.
        let support=3.*self.scale;
        let first=((self.center(0)-support).floor() as usize).saturating_sub(1).max(self.begin);
        let stop=((self.center(self.output-1)+support).ceil() as usize).saturating_add(2).min(self.end);
        first..stop
    }
    fn weight(&self,source:usize,dest:usize)->f64{
        if self.ratio==1.{return if source==self.begin+self.origin+dest{1.}else{0.};}
        lanczos((source as f64-self.center(dest))/self.scale)/self.normal[dest]
    }
}
pub(super) fn oriented_xy(width:usize,height:usize,orientation:u16,x:usize,y:usize)->(usize,usize){
    match orientation{
        1=>(x,y),2=>(width-1-x,y),3=>(width-1-x,height-1-y),
        4=>(x,height-1-y),5=>(y,x),6=>(height-1-y,x),
        7=>(height-1-y,width-1-x),8=>(y,width-1-x),
        _=>unreachable!(),
    }
}
fn oriented(header:&Header,x:usize,y:usize)->(usize,usize){
    oriented_xy(header.width,header.height,header.orientation,x,y)
}

/// Shared streaming projection for independent compressed still-image
/// decoders. Each raw source scanline contributes once (or once per Adam7
/// pass). A caller reserves the bounded scratch and output before creation.
#[derive(Clone,Copy)]
pub(crate) struct ProjectionGrid{pub canvas:[u32;2],pub origin:[u32;2]}
pub(super) struct ScanlineProjection<'a>{
    ax:Axis,ay:Axis,accum:Vec<[f64;4]>,mixed:Vec<[f64;4]>,output:[usize;2],valid:[usize;2],
    source:[usize;2],orientation:u16,color:Option<&'a ColorTransform>,
}
impl<'a> ScanlineProjection<'a>{
    pub(super) fn allocation(output:[usize;2])->Result<usize>{
        let[ow,oh]=output;
        [amount(amount(ow,oh)?,36)?,amount(ow.max(oh),32)?,amount(checked_add(ow,oh)?,8)?]
            .into_iter().try_fold(0usize,checked_add)
    }
    pub(super) fn new(source:[usize;2],orientation:u16,window:[usize;4],output:[usize;2],grid:Option<ProjectionGrid>,color:Option<&'a ColorTransform>,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let[x,y,w,h]=window;let[ow,oh]=output;
        let[dw,dh]=if orientation>=5{[source[1],source[0]]}else{source};
        if !(1..=8).contains(&orientation)||w==0||h==0||ow==0||oh==0||
            checked_add(x,w)?>dw||checked_add(y,h)?>dh{return Err("E_TYPE: actual oriented conditioning window".into());}
        let(canvas,origin)=if let Some(grid)=grid{
            if [x,y,w,h]!=[0,0,dw,dh]{return Err("E_TYPE: global reference grid requires the complete oriented source frame".into());}
            (grid.canvas.map(|n|n as usize),grid.origin.map(|n|n as usize))
        }else{(output,[0,0])};
        if canvas.contains(&0)||origin[0]>=canvas[0]||origin[1]>=canvas[1]{return Err("E_SCOPE: global reference tile origin".into());}
        let valid=[ow.min(canvas[0]-origin[0]),oh.min(canvas[1]-origin[1])];
        Ok(Self{ax:Axis::new(x,w,canvas[0],origin[0],valid[0],b,c)?,ay:Axis::new(y,h,canvas[1],origin[1],valid[1],b,c)?,
            accum:filled(amount(valid[0],valid[1])?,[0.;4])?,mixed:filled(valid[0].max(valid[1]),[0.;4])?,
            output,valid,source,orientation,color})
    }
    pub(super) fn source_footprint(&self)->[std::ops::Range<usize>;2]{
        [self.ax.source_support(),self.ay.source_support()]
    }
    pub(super) fn row(&mut self,raw_y:usize,sx:usize,dx:usize,pw:usize,
        mut pixel:impl FnMut(usize)->Result<[u8;4]>,b:&mut Budget,c:&AtomicBool)->Result<()>{
        self.row_codes(raw_y,sx,dx,pw,|i|Ok(pixel(i)?.map(|v|u16::from(v)*257)),b,c)
    }
    pub(super) fn row_codes(&mut self,raw_y:usize,sx:usize,dx:usize,pw:usize,
        pixel:impl FnMut(usize)->Result<[u16;4]>,b:&mut Budget,c:&AtomicBool)->Result<()>{
        self.row_code_precision(raw_y,sx,dx,pw,false,pixel,b,c)
    }
    fn row_code_precision(&mut self,raw_y:usize,sx:usize,dx:usize,pw:usize,preserve:bool,
        mut pixel:impl FnMut(usize)->Result<[u16;4]>,b:&mut Budget,c:&AtomicBool)->Result<()>{
        if pw==0||dx==0||raw_y>=self.source[1]||checked_add(sx,amount(pw-1,dx)?)?>=self.source[0]{
            return Err("E_INTEGRITY: actual raw scanline incidence".into());}
        let transposed=self.orientation>=5;
        let(tx,ty)=oriented_xy(self.source[0],self.source[1],self.orientation,sx,raw_y);
        let(along,fixed,fixed_coord)=if transposed{(&self.ay,&self.ax,tx)}else{(&self.ax,&self.ay,ty)};
        let fixed_dest=fixed.destinations(fixed_coord);
        self.mixed[..along.output].fill([0.;4]);
        for px in 0..pw{
            let rgba=pixel(px)?;
            if fixed_dest.is_empty(){continue;}
            let(tx,ty)=oriented_xy(self.source[0],self.source[1],self.orientation,sx+px*dx,raw_y);
            let coord=if transposed{ty}else{tx};
            let dests=along.destinations(coord);
            if dests.is_empty(){continue;}
            let rgba=if let Some(transform)=self.color{
                b.charge(1024,c)?;
                let a=f64::from(rgba[3])/65535.;
                let v=transform.linear([f64::from(rgba[0])/65535.,f64::from(rgba[1])/65535.,f64::from(rgba[2])/65535.])?;
                [v[0]*a,v[1]*a,v[2]*a,a]
            }else if preserve{rgba.map(|v|f64::from(v)/257.)}
            else{rgba.map(|v|f64::from(((u32::from(v)+128)/257)as u8))};
            b.charge(u64::try_from(dests.len())?.checked_mul(40).ok_or("E_LIMIT: horizontal sample work")?,c)?;
            for dest in dests{
                let weight=along.weight(coord,dest);
                for k in 0..4{self.mixed[dest][k]+=weight*rgba[k];}
            }
        }
        if !fixed_dest.is_empty(){
            b.charge(u64::try_from(checked_product(&[fixed_dest.len(),along.output,12])?)?,c)?;
            for dest in fixed_dest{
                let weight=fixed.weight(fixed_coord,dest);
                for i in 0..along.output{
                    let index=if transposed{i*self.valid[0]+dest}else{dest*self.valid[0]+i};
                    for k in 0..4{self.accum[index][k]+=weight*self.mixed[i][k];}
                }
            }
        }
        Ok(())
    }
    fn projected_codes(&self,x:usize,y:usize,b:&mut Budget,c:&AtomicBool)->Result<[f64;4]>{
        let mut pixel=self.accum[y.min(self.valid[1]-1)*self.valid[0]+x.min(self.valid[0]-1)];
        if pixel.iter().any(|v|!v.is_finite()){return Err("E_INTEGRITY: nonfinite conditioning sample".into());}
        if self.color.is_some(){
            b.charge(32,c)?;
            let a=pixel[3];
            for v in &mut pixel[..3]{*v=if a>0.{255.*super::image_color::srgb(*v/a)}else{0.};}
            pixel[3]=255.*a.clamp(0.,1.0);
        }
        if pixel.iter().any(|v|!v.is_finite()){return Err("E_INTEGRITY: nonfinite calibrated source projection".into());}
        Ok(pixel)
    }
    pub(super) fn finish(self,b:&mut Budget,c:&AtomicBool)->Result<RgbaImage>{
        let[ow,oh]=self.output;let count=amount(ow,oh)?;
        let mut bytes=Vec::new();bytes.try_reserve_exact(amount(count,4)?)?;
        b.charge(u64::try_from(count)?.checked_mul(8).ok_or("E_LIMIT: output quantization work")?,c)?;
        for y in 0..oh{for x in 0..ow{
            for value in self.projected_codes(x,y,b,c)?{bytes.push(value.round().clamp(0.,255.)as u8);}
        }}
        RgbaImage::from_raw(u32::try_from(ow)?,u32::try_from(oh)?,bytes).ok_or_else(||"E_INTEGRITY: actual conditioned extent".into())
    }
    fn finish_precise(self,channels:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<f32>>{
        let[ow,oh]=self.output;let count=amount(ow,oh)?;
        let mut values=filled(amount(count,channels)?,0f32)?;
        b.charge(u64::try_from(count)?.checked_mul(12).ok_or("E_LIMIT: full-precision conditioning work")?,c)?;
        for y in 0..oh{for x in 0..ow{
            let i=y*ow+x;if i%4096==0{b.charge(0,c)?;}
            let pixel=self.projected_codes(x,y,b,c)?;
            for k in 0..channels{values[k*count+i]=(pixel[k].clamp(0.,255.)/127.5-1.)as f32;}
        }}
        Ok(values)
    }
}
fn construct<'a,T>(source:&mut impl ImageByteSource,header:&Header,window:[usize;4],output:[usize;2],grid:Option<ProjectionGrid>,
    color:Option<&'a ColorTransform>,preserve:bool,finish:impl FnOnce(ScanlineProjection<'a>,&mut Budget,&AtomicBool)->Result<T>,
    b:&mut Budget,c:&AtomicBool)->Result<T>{
    let mut projection=ScanlineProjection::new([header.width,header.height],header.orientation,window,output,grid,color,b,c)?;
    let max_row=row_bytes(header.width,header.samples,header.depth)?;
    let mut current=filled(max_row,0u8)?;let mut previous=filled(max_row,0u8)?;
    let bpp=checked_add(amount(header.samples,header.depth)?,7)?/8;
    let mut stream=Inflate::new(source)?;
    let plain=[(0usize,0usize,1usize,1usize)];
    let passes=if header.interlaced{ADAM7.as_slice()}else{plain.as_slice()};
    for &(sx,sy,dx,dy) in passes{
        let pw=pass_count(header.width,sx,dx);let ph=pass_count(header.height,sy,dy);
        if pw==0||ph==0{continue;}
        let len=row_bytes(pw,header.samples,header.depth)?;
        previous[..len].fill(0);
        for py in 0..ph{
            let charge=u64::try_from(len)?.checked_mul(24).and_then(|n|n.checked_add(u64::try_from(pw).ok()?.checked_mul(12)?)).ok_or("E_LIMIT: PNG scanline work")?;
            b.charge(charge,c)?;
            let mut filter=[0u8;1];stream.exact(&mut filter,b,c)?;
            stream.exact(&mut current[..len],b,c)?;
            unfilter(filter[0],&mut current[..len],&previous[..len],bpp)?;
            projection.row_code_precision(sy+py*dy,sx,dx,pw,preserve,|px|header.rgba16(&current[..len],px),b,c)?;
            std::mem::swap(&mut current,&mut previous);
        }
    }
    stream.finish(header.compressed,b,c)?;
    finish(projection,b,c)
}

/// Decode a checked APNG frame's virtual still PNG view directly into its
/// compositor. Adam7 visits each sample at its actual frame-local location.
pub(super) fn visit_apng_frame_codes(source:&mut impl ImageByteSource,maximum:usize,extent:[u32;2],
    b:&mut Budget,c:&AtomicBool,
    mut emit:impl FnMut(usize,usize,[u8;4],&mut Budget,&AtomicBool)->Result<()>)->Result<()>{
    b.with_live_scope(|b|{
        b.reserve(128<<10)?;
        let header=Header::parse(source,maximum,b,c)?;
        if header.orientation!=1||[header.width,header.height]!=extent.map(|v|v as usize){
            return Err("E_INTEGRITY: APNG frame PNG view differs from its verified rectangle".into());
        }
        let max_row=row_bytes(header.width,header.samples,header.depth)?;
        b.reserve(u64::try_from(amount(max_row,2)?)?.checked_add(512<<10).ok_or("E_LIMIT: APNG PNG scanline workspace")?)?;
        let mut current=filled(max_row,0u8)?;let mut previous=filled(max_row,0u8)?;
        let bpp=checked_add(amount(header.samples,header.depth)?,7)?/8;
        let mut stream=Inflate::new(source)?;
        let plain=[(0usize,0usize,1usize,1usize)];
        let passes=if header.interlaced{ADAM7.as_slice()}else{plain.as_slice()};
        let mut covered=0usize;
        for &(sx,sy,dx,dy) in passes{
            let pw=pass_count(header.width,sx,dx);let ph=pass_count(header.height,sy,dy);
            if pw==0||ph==0{continue;}
            let len=row_bytes(pw,header.samples,header.depth)?;previous[..len].fill(0);
            let work=u64::try_from(len)?.checked_mul(24)
                .and_then(|v|v.checked_add(u64::try_from(pw).ok()?.checked_mul(16)?)).ok_or("E_LIMIT: APNG scanline work")?;
            for py in 0..ph{
                b.charge(work,c)?;
                let mut filter=[0u8;1];stream.exact(&mut filter,b,c)?;stream.exact(&mut current[..len],b,c)?;
                unfilter(filter[0],&mut current[..len],&previous[..len],bpp)?;
                for px in 0..pw{
                    if px%2048==0{b.charge(0,c)?;}
                    let codes=header.rgba16(&current[..len],px)?.map(|v|((u32::from(v)+128)/257)as u8);
                    emit(sx+px*dx,sy+py*dy,codes,b,c)?;
                }
                std::mem::swap(&mut current,&mut previous);
            }
            covered=checked_add(covered,amount(pw,ph)?)?;
        }
        stream.finish(header.compressed,b,c)?;
        if covered!=amount(header.width,header.height)?{return Err("E_INTEGRITY: complete APNG frame coverage".into());}
        Ok(())
    })
}

/// Visit actual exact RGBA codes in native row-major presentation order.
/// Adam7 and nonidentity EXIF may not feed ordered support runs directly;
/// those sources keep their separately bounded exact tile route.
pub(crate) fn visit_ordered_png_codes(source:&mut impl ImageByteSource,maximum:usize,extent:[u64;2],sha:&str,
    b:&mut Budget,c:&AtomicBool,
    mut visit:impl FnMut(usize,usize,[u16;4],&mut Budget,&AtomicBool)->Result<()>)->Result<bool>{
    b.with_live_scope(|b|{
        b.reserve(128<<10)?;
        let header=Header::parse(source,maximum,b,c)?;
        if header.interlaced||header.orientation!=1{return Ok(false);}
        if extent!=[header.width as u64,header.height as u64]||header.digest!=sha{
            return Err("E_INTEGRITY: ordered PNG observation requires the same authenticated original".into());
        }
        let len=row_bytes(header.width,header.samples,header.depth)?;
        let scratch=u64::try_from(amount(len,2)?)?.checked_add(512<<10).ok_or("E_LIMIT: ordered PNG scanline workspace")?;
        b.reserve(scratch)?;
        // Each bounded deflate call accounts for its admitted input and output.
        let mut current=filled(len,0u8)?;let mut previous=filled(len,0u8)?;
        let bpp=checked_add(amount(header.samples,header.depth)?,7)?/8;
        let mut stream=Inflate::new(source)?;
        let row_work=u64::try_from(len)?.checked_mul(24).and_then(|v|
            v.checked_add(u64::try_from(header.width).ok()?.checked_mul(16)?)).ok_or("E_LIMIT: ordered PNG scanline work")?;
        for y in 0..header.height{
            b.charge(row_work,c)?;
            let mut filter=[0u8;1];stream.exact(&mut filter,b,c)?;
            stream.exact(&mut current,b,c)?;
            unfilter(filter[0],&mut current,&previous,bpp)?;
            for x in 0..header.width{
                visit(x,y,header.rgba16(&current,x)?,b,c)?;
            }
            std::mem::swap(&mut current,&mut previous);
        }
        stream.finish(header.compressed,b,c)?;
        Ok(true)
    })
}

/// Presentation extent and source commitments only, not decoded entropy or
/// a sample/raster verification. The existing pixel route must still admit
/// the actual codec payload before returning training observations.
pub(crate) struct RasterExtent{
    pub extent:[u32;2],pub depth:u8,pub digest:String,pub srgb_intent:Option<u8>,
    pub icc_present:bool,pub png_color:Option<PngColor>,pub other_color_metadata:bool,
}
pub(crate) fn probe_png_extent(source:&mut impl ImageByteSource,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<RasterExtent>{
    b.with_live_scope(|b|{
        b.reserve(128<<10)?;
        let header=Header::parse(source,maximum,b,c)?;
        let(width,height)=header.display_extent();
        Ok(RasterExtent{extent:[u32::try_from(width)?,u32::try_from(height)?],depth:header.depth as u8,
            digest:header.digest,srgb_intent:header.srgb_intent,icc_present:header.icc_present,
            png_color:header.png_color,other_color_metadata:header.other_color_metadata})
    })
}

/// A bounded, exact unsigned RGBA tile, in presentation-oriented coordinates.
/// Right/bottom model padding is replicated from the actual source boundary;
/// the published canvas excludes padding. Source bit depth and color tagging
/// are returned separately from the tensor so export cannot silently claim
/// colorimetric equivalence for unhandled profiles.
pub(crate) struct ExactPngTile{
    pub pixels:Vec<[u16;4]>,pub extent:[u32;2],pub depth:u8,
    pub digest:String,pub srgb_intent:Option<u8>,pub icc_present:bool,pub png_color:Option<PngColor>,pub other_color_metadata:bool,
}
pub(crate) fn decode_png_exact_tile(source:&mut impl ImageByteSource,maximum:usize,origin:[u32;2],output:[u32;2],b:&mut Budget,c:&AtomicBool)->Result<ExactPngTile>{
    const PARSE_MEMORY:u64=128<<10;
    b.reserve(PARSE_MEMORY)?;
    let result=(||->Result<_>{
        let header=Header::parse(source,maximum,b,c)?;
        let(dw,dh)=header.display_extent();let[x,y]=origin.map(|v|v as usize);let[w,h]=output.map(|v|v as usize);
        if w==0||h==0||x>=dw||y>=dh{return Err("E_TYPE: exact PNG source tile origin/extent".into());}
        let count=amount(w,h)?;if count>maximum{return Err("E_BUDGET: exact PNG source tile extent".into());}
        let retained=u64::try_from(amount(count,8)?)?;
        let max_row=row_bytes(header.width,header.samples,header.depth)?;
        let scratch=u64::try_from(amount(max_row,2)?)?.checked_add(512<<10).ok_or("E_LIMIT: exact PNG scanline workspace")?;
        let reserved=retained.checked_add(scratch).ok_or("E_LIMIT: exact PNG tile workspace")?;
        // Each bounded deflate call accounts for its admitted input and output.
        b.reserve(reserved)?;
        let decoded=(||->Result<Vec<[u16;4]>>{
            let mut tile=filled(count,[0u16;4])?;
            let mut current=filled(max_row,0u8)?;let mut previous=filled(max_row,0u8)?;
            let bpp=checked_add(amount(header.samples,header.depth)?,7)?/8;
            let mut stream=Inflate::new(source)?;
            let plain=[(0usize,0usize,1usize,1usize)];
            let passes=if header.interlaced{ADAM7.as_slice()}else{plain.as_slice()};
            let valid_w=w.min(dw-x);let valid_h=h.min(dh-y);let mut covered=0usize;
            for &(sx,sy,dx,dy) in passes{
                let pw=pass_count(header.width,sx,dx);let ph=pass_count(header.height,sy,dy);
                if pw==0||ph==0{continue;}
                let len=row_bytes(pw,header.samples,header.depth)?;previous[..len].fill(0);
                for py in 0..ph{
                    b.charge(u64::try_from(len)?.checked_mul(24).and_then(|v|v.checked_add(u64::try_from(pw).ok()?.checked_mul(16)?)).ok_or("E_LIMIT: exact PNG scanline work")?,c)?;
                    let mut filter=[0u8;1];stream.exact(&mut filter,b,c)?;stream.exact(&mut current[..len],b,c)?;
                    unfilter(filter[0],&mut current[..len],&previous[..len],bpp)?;
                    for px in 0..pw{
                        let pixel=header.rgba16(&current[..len],px)?;
                        let(tx,ty)=oriented(&header,sx+px*dx,sy+py*dy);
                        if tx>=x&&tx-x<valid_w&&ty>=y&&ty-y<valid_h{
                            tile[(ty-y)*w+tx-x]=pixel;covered+=1;
                        }
                    }
                    std::mem::swap(&mut current,&mut previous);
                }
            }
            stream.finish(header.compressed,b,c)?;
            if covered!=amount(valid_w,valid_h)?{return Err("E_INTEGRITY: exact PNG tile source coverage".into());}
            b.charge(u64::try_from(count)?.checked_mul(4).ok_or("E_LIMIT: exact PNG tile padding work")?,c)?;
            for ty in 0..h{for tx in 0..w{
                if tx>=valid_w||ty>=valid_h{tile[ty*w+tx]=tile[ty.min(valid_h-1)*w+tx.min(valid_w-1)];}
            }}
            Ok(tile)
        })();
        b.release(if decoded.is_ok(){scratch}else{reserved});
        Ok(ExactPngTile{pixels:decoded?,extent:[u32::try_from(dw)?,u32::try_from(dh)?],depth:header.depth as u8,
            digest:header.digest,srgb_intent:header.srgb_intent,icc_present:header.icc_present,png_color:header.png_color,other_color_metadata:header.other_color_metadata})
    })();
    b.release(PARSE_MEMORY);result
}

/// Window = [oriented x, oriented y, width, height]. Output extent is [w,h].
/// Caller owns the returned RGBA8 allocation and releases 4*w*h bytes.
pub(crate) fn decode_png_conditioning(raw:&[u8],maximum:usize,window:Option<[u32;4]>,output:[u32;2],b:&mut Budget,c:&AtomicBool)->Result<(RgbaImage,(u32,u32),[u32;4])>{
    let(image,extent,selected,_)=decode_png_conditioning_source(&mut SliceSource(raw),maximum,window,output,b,c)?;
    Ok((image,extent,selected))
}

/// Same native implementation for memory slices and capability-mediated
/// range reads. The SHA-256 covers the complete original byte sequence.
pub(crate) fn decode_png_conditioning_source(source:&mut impl ImageByteSource,maximum:usize,window:Option<[u32;4]>,output:[u32;2],b:&mut Budget,c:&AtomicBool)->Result<(RgbaImage,(u32,u32),[u32;4],String)>{
    decode_png_projection(source,maximum,window,output,None,b,c)
}
pub(crate) fn decode_png_projection(source:&mut impl ImageByteSource,maximum:usize,window:Option<[u32;4]>,output:[u32;2],grid:Option<ProjectionGrid>,b:&mut Budget,c:&AtomicBool)->Result<(RgbaImage,(u32,u32),[u32;4],String)>{
    decode_png_managed_projection(source,maximum,window,output,grid,None,false,b,c)
}
pub(crate) fn decode_png_managed_projection(source:&mut impl ImageByteSource,maximum:usize,window:Option<[u32;4]>,output:[u32;2],grid:Option<ProjectionGrid>,color:Option<&ColorTransform>,require_color_authority:bool,b:&mut Budget,c:&AtomicBool)->Result<(RgbaImage,(u32,u32),[u32;4],String)>{
    decode_png_managed_projected(source,maximum,window,output,grid,color,require_color_authority,4,false,|p,b,c|p.finish(b,c),b,c)
}
/// The owned visual conditioner receives the actual resampling values in
/// signed-unit NCHW, not an intermediate display/export RGBA8 raster.
pub(crate) fn decode_png_precise_projection(source:&mut impl ImageByteSource,maximum:usize,window:Option<[u32;4]>,output:[u32;2],
    grid:Option<ProjectionGrid>,color:Option<&ColorTransform>,channels:usize,b:&mut Budget,c:&AtomicBool)->Result<(Vec<f32>,(u32,u32),[u32;4],String)>{
    if !matches!(channels,3|4){return Err("E_TYPE: full-precision visual conditioning channels".into());}
    decode_png_managed_projected(source,maximum,window,output,grid,color,true,amount(channels,4)?,true,
        |p,b,c|p.finish_precise(channels,b,c),b,c)
}
fn decode_png_managed_projected<'a,T>(source:&mut impl ImageByteSource,maximum:usize,window:Option<[u32;4]>,output:[u32;2],
    grid:Option<ProjectionGrid>,color:Option<&'a ColorTransform>,require_color_authority:bool,pixel_storage:usize,preserve:bool,
    finish:impl FnOnce(ScanlineProjection<'a>,&mut Budget,&AtomicBool)->Result<T>,b:&mut Budget,c:&AtomicBool)->Result<(T,(u32,u32),[u32;4],String)>{
    const PARSE_MEMORY:u64=128<<10;
    b.reserve(PARSE_MEMORY)?;
    let result=(||->Result<_>{
        let header=Header::parse(source,maximum,b,c)?;
        if let Some(transform)=color{if header.other_color_metadata||(if transform.is_png(){header.png_color.is_none()}else{!header.icc_present}){return Err("E_CONFLICT: actual PNG color management authority".into());}}
        // A raw conventional-code projection remains available to exact-code
        // observers. Production conditioning cannot silently ignore an explicit
        // but conflicting, incomplete or unadmitted color declaration.
        if require_color_authority&&(header.other_color_metadata||color.is_none()&&(header.icc_present||header.png_color.is_some())){
            return Err("E_CAPABILITY: production PNG conditioning requires admitted original color authority".into());
        }
        let(dw,dh)=header.display_extent();
        let selected=window.unwrap_or([0,0,u32::try_from(dw)?,u32::try_from(dh)?]);
        let[x,y,w,h]=selected.map(|v|v as usize);
        let[ow,oh]=output.map(|v|v as usize);
        if w==0||h==0||ow==0||oh==0||checked_add(x,w)?>dw||checked_add(y,h)?>dh{
            return Err("E_TYPE: PNG conditioning window or output outside admitted extent".into());
        }
        let pixels=amount(ow,oh)?;
        if pixels>maximum{return Err("E_BUDGET: actual PNG conditioning output extent".into());}
        let retained=amount(pixels,pixel_storage)?;
        let row=amount(row_bytes(header.width,header.samples,header.depth)?,2)?;
        let scratch=[SCRATCH,65536,row,ScanlineProjection::allocation([ow,oh])?.checked_sub(amount(pixels,4)?).ok_or("E_LIMIT: PNG projection scratch")?]
            .into_iter().try_fold(0usize,checked_add)?;
        let reservation=u64::try_from(checked_add(retained,scratch)?)?;
        // Each bounded deflate call accounts for its admitted input and output.
        b.reserve(reservation)?;
        let image=construct(source,&header,[x,y,w,h],[ow,oh],grid,color,preserve,finish,b,c);
        b.release(if image.is_ok(){u64::try_from(scratch)?}else{reservation});
        Ok((image?,(u32::try_from(dw)?,u32::try_from(dh)?),selected,header.digest))
    })();
    b.release(PARSE_MEMORY);result
}

#[cfg(test)]
mod future_tests{
    use super::*;
    use std::io::Write;
    fn png(width:u32,height:u32,depth:u8,color:u8,interlace:u8,extra:&[(&[u8;4],&[u8])],rows:&[u8])->Vec<u8>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<30);
        let mut bytes=Vec::with_capacity(rows.len()*2+4096);bytes.extend_from_slice(b"\x89PNG\r\n\x1a\n");
        let mut header=Vec::new();header.extend_from_slice(&width.to_be_bytes());header.extend_from_slice(&height.to_be_bytes());header.extend_from_slice(&[depth,color,0,0,interlace]);
        super::super::png_chunk(&mut bytes,b"IHDR",&header,&mut b,&c).unwrap();
        for &(kind,data) in extra{super::super::png_chunk(&mut bytes,kind,data,&mut b,&c).unwrap();}
        let mut encoder=flate2::write::ZlibEncoder::new(Vec::new(),flate2::Compression::fast());encoder.write_all(rows).unwrap();
        let compressed=encoder.finish().unwrap();
        for part in compressed.chunks(7){super::super::png_chunk(&mut bytes,b"IDAT",part,&mut b,&c).unwrap();}
        super::super::png_chunk(&mut bytes,b"IEND",&[],&mut b,&c).unwrap();bytes
    }
    #[test]
    fn native_window_preserves_original_code_values_and_palette_alpha(){
        let raw=png(4,1,2,3,0,&[(b"PLTE",&[255,0,0,0,255,0,0,0,255,255,255,255]),(b"tRNS",&[0,64,128,255])],&[0,0b00011011]);
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<30);
        let(image,extent,window)=decode_png_conditioning(&raw,100,Some([1,0,2,1]),[2,1],&mut b,&c).unwrap();
        assert_eq!(extent,(4,1));assert_eq!(window,[1,0,2,1]);
        assert_eq!(image.into_raw(),vec![0,255,0,64,0,0,255,128]);assert_eq!(b.live_bytes,8);
    }
    #[test]
    fn adam7_reassembles_pass_pixels_without_full_source_canvas(){
        let mut rows=Vec::new();
        for(sx,sy,dx,dy)in ADAM7{
            let pw=pass_count(9,sx,dx);let ph=pass_count(9,sy,dy);
            if pw==0||ph==0{continue;}
            for y in 0..ph{rows.push(0);for x in 0..pw{
                rows.extend_from_slice(&[(sx+x*dx)as u8,(sy+y*dy)as u8,91,255]);
            }}
        }
        let raw=png(9,9,8,6,1,&[],&rows);
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<30);
        let(image,_,_)=decode_png_conditioning(&raw,100,Some([3,5,4,3]),[4,3],&mut b,&c).unwrap();
        for(y,row)in image.rows().enumerate(){for(x,pixel)in row.enumerate(){assert_eq!(pixel.0,[(x+3)as u8,(y+5)as u8,91,255]);}}
    }
    #[test]
    fn exact_rgba16_tile_retains_transparent_rgb_orientation_and_edge_padding(){
        let samples=[[11u16,2222,33333,0],[65535,1234,222,49123],[112,3344,55,7],[43210,98,9876,65535]];
        let mut rows=Vec::new();
        for row in samples.chunks(2){rows.push(0);for pixel in row{for value in pixel{rows.extend_from_slice(&value.to_be_bytes());}}}
        let mut exif=b"II".to_vec();exif.extend_from_slice(&42u16.to_le_bytes());exif.extend_from_slice(&8u32.to_le_bytes());
        exif.extend_from_slice(&1u16.to_le_bytes());exif.extend_from_slice(&0x112u16.to_le_bytes());exif.extend_from_slice(&3u16.to_le_bytes());
        exif.extend_from_slice(&1u32.to_le_bytes());exif.extend_from_slice(&6u16.to_le_bytes());exif.extend_from_slice(&0u16.to_le_bytes());
        exif.extend_from_slice(&0u32.to_le_bytes());
        let raw=png(2,2,16,6,0,&[(b"sRGB",&[2]),(b"eXIf",&exif)],&rows);
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<30);
        let tile=decode_png_exact_tile(&mut SliceSource(&raw),100,[1,0],[2,3],&mut b,&c).unwrap();
        assert_eq!(tile.extent,[2,2]);assert_eq!(tile.depth,16);assert_eq!(tile.srgb_intent,Some(2));
        assert!(!tile.other_color_metadata);
        assert_eq!(tile.pixels,vec![samples[0],samples[0],samples[1],samples[1],samples[1],samples[1]]);
        assert_eq!(b.live_bytes,48);
    }
    #[test]
    fn exact_color_metadata_admits_redundant_srgb_and_rejects_conflicting_gamma(){
        let chromaticities=[31270u32,32900,64000,33000,30000,60000,15000,6000]
            .iter().flat_map(|v|v.to_be_bytes()).collect::<Vec<_>>();
        let gamma=45455u32.to_be_bytes();
        let other_gamma=100000u32.to_be_bytes();
        let c=AtomicBool::new(false);
        for(value,unsupported)in [(&gamma,false),(&other_gamma,true)]{
            let raw=png(1,1,8,6,0,&[(b"sRGB",&[1]),(b"gAMA",value),(b"cHRM",&chromaticities)],&[0,12,34,56,255]);
            let mut b=Budget::new(1<<20,1<<30);
            let tile=decode_png_exact_tile(&mut SliceSource(&raw),100,[0,0],[1,1],&mut b,&c).unwrap();
            assert_eq!(tile.srgb_intent,Some(1));
            assert_eq!(tile.other_color_metadata,unsupported);
            assert_eq!(tile.pixels,vec![[3084,8738,14392,65535]]);
            let mut production=Budget::new(1<<24,1<<30);
            let result=super::super::image_color::condition_slice(&raw,"png",10,None,[1,1],&mut production,&c);
            assert_eq!(result.is_err(),unsupported);
            // Raw code observations remain available, including conflicting
            // metadata; that is not permission to interpret them as sRGB.
            let mut raw_budget=Budget::new(1<<20,1<<30);
            assert!(decode_png_conditioning(&raw,10,None,[1,1],&mut raw_budget,&c).is_ok());
        }
    }
    #[test]
    fn explicit_gamma_chromaticities_are_admitted_without_inventing_an_icc_profile(){
        let color=PngColor{gamma:50000,chromaticities:[31270,32900,68000,32000,26500,69000,15000,6000]};
        let(gamma,chrm)=color.chunks();
        let raw=png(2,1,16,6,0,&[(b"gAMA",&gamma),(b"cHRM",&chrm)],&[0,0,1,0,2,0,3,0,0,255,255,128,0,64,0,255,255]);
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<30);
        assert_eq!(super::super::image_color::read_png_color(&mut SliceSource(&raw),&mut b,&cancel).unwrap(),Some(color));
        let tile=decode_png_exact_tile(&mut SliceSource(&raw),10,[0,0],[2,1],&mut b,&cancel).unwrap();
        assert_eq!(tile.png_color,Some(color));assert!(!tile.icc_present);assert!(!tile.other_color_metadata);
        assert_eq!(tile.pixels,vec![[1,2,3,0],[65535,32768,16384,65535]]);
        let mut b=Budget::new(1<<24,1<<30);
        let result=super::super::image_color::condition_slice(&raw,"png",10,None,[2,1],&mut b,&cancel).unwrap();
        assert_eq!(result.4,None);assert_eq!(result.5,Some(color.digest()));assert_eq!(result.0.dimensions(),(2,1));
    }
    #[test]
    fn actual_exif_subdirectory_distinguishes_srgb_from_uncalibrated_color(){
        let c=AtomicBool::new(false);
        for(space,expected)in [(1u16,(6,Some(0),false)),(65535,(6,None,true))]{
            let mut exif=b"II".to_vec();exif.extend_from_slice(&42u16.to_le_bytes());exif.extend_from_slice(&8u32.to_le_bytes());
            exif.extend_from_slice(&2u16.to_le_bytes());
            for(tag,kind,value)in [(0x112u16,3u16,6u32),(0x8769,4,38)]{
                exif.extend_from_slice(&tag.to_le_bytes());exif.extend_from_slice(&kind.to_le_bytes());
                exif.extend_from_slice(&1u32.to_le_bytes());exif.extend_from_slice(&value.to_le_bytes());
            }
            exif.extend_from_slice(&0u32.to_le_bytes());
            exif.extend_from_slice(&1u16.to_le_bytes());exif.extend_from_slice(&0xa001u16.to_le_bytes());
            exif.extend_from_slice(&3u16.to_le_bytes());exif.extend_from_slice(&1u32.to_le_bytes());
            exif.extend_from_slice(&space.to_le_bytes());exif.extend_from_slice(&0u16.to_le_bytes());
            exif.extend_from_slice(&0u32.to_le_bytes());
            let mut b=Budget::new(1<<20,1<<30);
            assert_eq!(exif_presentation(&mut SliceSource(&exif),0,exif.len(),&mut b,&c).unwrap(),expected);
            let details=exif_presentation_details(&mut SliceSource(&exif),0,exif.len(),&mut b,&c).unwrap();
            assert_eq!(details,(6,if space==1{Some(0)}else{None},false,space==65535));
            let gamma=45455u32.to_be_bytes();
            let chromaticities=[31270u32,32900,64000,33000,30000,60000,15000,6000].iter().flat_map(|v|v.to_be_bytes()).collect::<Vec<_>>();
            let raw=png(1,1,8,6,0,&[(b"eXIf",&exif),(b"gAMA",&gamma),(b"cHRM",&chromaticities)],&[0,12,34,56,255]);
            let mut production=Budget::new(1<<24,1<<30);
            let managed=super::super::image_color::condition_slice(&raw,"png",10,None,[1,1],&mut production,&c).unwrap();
            assert_eq!(managed.5.is_some(),space==65535);
        }
    }
    #[test]
    fn conditioning_rejects_excess_expansion_and_preserves_failed_work(){
        let raw=png(1,1,8,6,0,&[],&[0,1,2,3,4,5]);
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<30);
        assert!(decode_png_conditioning(&raw,100,None,[1,1],&mut b,&c).is_err());
        assert!(b.work>0);assert_eq!(b.live_bytes,0);
    }
    #[test]
    fn wide_subfiltered_row_keeps_predictor_and_original_codes_across_inflate_quanta()->Result<()>{
        let width=4099usize;
        let mut row=vec![1u8];
        row.extend_from_slice(&[11,22,33,255]);
        for _ in 1..width{row.extend_from_slice(&[1,2,3,0]);}
        let raw=png(width as u32,1,8,6,0,&[],&row);
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<30);
        let sha=format!("{:x}",Sha256::digest(&raw));let mut count=0usize;
        assert!(visit_ordered_png_codes(&mut SliceSource(&raw),width,[width as u64,1],&sha,&mut b,&c,
            |x,y,rgba,_,_|{
                assert_eq!((x,y),(count,0));count+=1;
                let expected=[(11+x)as u8,(22+2*x)as u8,(33+3*x)as u8,255];
                assert_eq!(rgba,expected.map(|v|u16::from(v)*257));
                Ok(())
            })?);
        assert_eq!(count,width);assert_eq!(b.live_bytes,0);
        Ok(())
    }
    #[test]
    fn large_constant_source_fits_small_decode_budget(){
        let(w,h)=(2048usize,1024usize);
        let mut rows=vec![0;(w*4+1)*h];
        for row in rows.chunks_exact_mut(w*4+1){for p in row[1..].chunks_exact_mut(4){p.copy_from_slice(&[19,70,133,255]);}}
        let raw=png(w as u32,h as u32,8,6,0,&[],&rows);
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,10_000_000_000);
        let(image,_,_)=decode_png_conditioning(&raw,w*h,None,[17,11],&mut b,&c).unwrap();
        assert!(image.pixels().all(|p|p.0==[19,70,133,255]));
        assert!(b.peak_bytes<(w*h*4)as u64);
    }
}
