//! Actual conventional video decoding for file-owned media/perception programs.
//!
//! The decoder owns no learned interpretation. It preserves presentation clocks,
//! actual source packets and resource boundaries. PNG-in-MOV and VP8 IVF/WebM
//! reuse the admitted generic image/VP8 libraries; other codecs fail explicitly.
use crate::{Result,owned_inference::Budget};
use image::RgbaImage;
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{io::{BufRead,Cursor,Read,Seek,SeekFrom},sync::atomic::{AtomicBool,Ordering}};

#[path="owned_video_motion_observation.rs"]
mod motion_observation;

#[derive(Clone,Copy,Debug)]
struct Time {n:i128,d:u128}
fn gcd(mut a:u128,mut b:u128)->u128{while b!=0{let r=a%b;a=b;b=r;}a}
impl Time{
    fn new(n:i128,d:u128)->Result<Self>{if d==0{return Err("E_CLOCK: zero native video denominator".into());}if n==0{return Ok(Self{n:0,d:1});}let g=gcd(n.unsigned_abs(),d);Ok(Self{n:n/i128::try_from(g)?,d:d/g})}
    fn add(self,other:Self)->Result<Self>{let g=gcd(self.d,other.d);let a=other.d/g;let b=self.d/g;Self::new(self.n.checked_mul(i128::try_from(a)?).and_then(|v|other.n.checked_mul(i128::try_from(b).ok()?).and_then(|u|v.checked_add(u))).ok_or("E_LIMIT: exact video clock")?,self.d.checked_mul(a).ok_or("E_LIMIT: exact video clock")?)}
    fn sub(self,other:Self)->Result<Self>{self.add(Self{n:other.n.checked_neg().ok_or("E_LIMIT: video clock")?,d:other.d})}
    fn value(self)->Result<Value>{Ok(json!({"numerator":i64::try_from(self.n)?,"denominator":u64::try_from(self.d)?}))}
}
fn float_time(value:f64)->Result<Time>{
    if !value.is_finite()||value<0.0{return Err("E_CLOCK: native container duration".into());}if value==0.0{return Time::new(0,1);}
    let bits=value.to_bits();let exponent=((bits>>52)&0x7ff)as i32;let mantissa=(bits&((1u64<<52)-1))|if exponent==0{0}else{1u64<<52};let power=if exponent==0{-1074}else{exponent-1023-52};
    if power>=0{let factor=1i128.checked_shl(u32::try_from(power)?).filter(|n|*n>0).ok_or("E_RANGE: exact container duration")?;Time::new(i128::from(mantissa).checked_mul(factor).ok_or("E_RANGE: exact container duration")?,1)}else{Time::new(i128::from(mantissa),1u128.checked_shl(power.unsigned_abs()).ok_or("E_RANGE: exact container duration")?)}
}
#[derive(Clone,Debug)]
struct Packet{start:usize,size:usize,time:Time,duration:Option<Time>}
fn required(v:&Value,key:&str)->Result<usize>{Ok(usize::try_from(v[key].as_u64().filter(|n|*n>0).ok_or_else(||format!("E_TYPE: explicit video {key}"))?)?)}
fn be32(bytes:&[u8],offset:usize)->Result<u32>{Ok(u32::from_be_bytes(bytes.get(offset..offset.checked_add(4).ok_or("E_LIMIT: byte offset")?).ok_or("E_TRUNCATED: video integer")?.try_into()?))}
fn be64(bytes:&[u8],offset:usize)->Result<u64>{Ok(u64::from_be_bytes(bytes.get(offset..offset.checked_add(8).ok_or("E_LIMIT: byte offset")?).ok_or("E_TRUNCATED: video integer")?.try_into()?))}
fn span<'a>(bytes:&'a[u8],start:usize,size:usize)->Result<&'a[u8]>{bytes.get(start..start.checked_add(size).ok_or("E_LIMIT: video span")?).ok_or_else(||"E_TRUNCATED: actual video packet".into())}
fn amount(count:usize,each:usize)->Result<usize>{count.checked_mul(each).ok_or_else(||"E_LIMIT: actual video allocation extent".into())}
fn offset(start:usize,index:usize,stride:usize)->Result<usize>{start.checked_add(amount(index,stride)?).ok_or_else(||"E_LIMIT: actual video table offset".into())}
fn reserve_items<T>(items:&mut Vec<T>,additional:usize,b:&mut Budget)->Result<()>{
    let needed=items.len().checked_add(additional).ok_or("E_LIMIT: actual video vector extent")?;
    if needed>items.capacity(){let before=amount(items.capacity(),std::mem::size_of::<T>())?;let allocation=amount(needed,std::mem::size_of::<T>())?;
        b.reserve(u64::try_from(allocation)?)?;if let Err(error)=items.try_reserve_exact(needed-items.len()){b.release(u64::try_from(allocation)?);return Err(error.into());}
        b.release(u64::try_from(before)?);
    }Ok(())
}
fn vector<T>(count:usize,b:&mut Budget)->Result<Vec<T>>{let mut result=Vec::new();reserve_items(&mut result,count,b)?;Ok(result)}
fn held<T>(items:&Vec<T>)->Result<u64>{Ok(u64::try_from(amount(items.capacity(),std::mem::size_of::<T>())?)?)}
fn le16(bytes:&[u8],start:usize)->Result<u16>{Ok(u16::from_le_bytes(span(bytes,start,2)?.try_into()?))}
fn le32(bytes:&[u8],start:usize)->Result<u32>{Ok(u32::from_le_bytes(span(bytes,start,4)?.try_into()?))}
fn le64(bytes:&[u8],start:usize)->Result<u64>{Ok(u64::from_le_bytes(span(bytes,start,8)?.try_into()?))}
struct CancelReader<'a>{inner:Cursor<&'a[u8]>,cancel:&'a AtomicBool}
impl Read for CancelReader<'_>{fn read(&mut self,out:&mut[u8])->std::io::Result<usize>{
    if self.cancel.load(Ordering::Relaxed){return Err(std::io::Error::other("E_CANCELLED"));}let length=out.len().min(65536);self.inner.read(&mut out[..length])
}}
impl Seek for CancelReader<'_>{fn seek(&mut self,to:SeekFrom)->std::io::Result<u64>{if self.cancel.load(Ordering::Relaxed){return Err(std::io::Error::other("E_CANCELLED"));}self.inner.seek(to)}}
impl BufRead for CancelReader<'_>{
    fn fill_buf(&mut self)->std::io::Result<&[u8]>{
        if self.cancel.load(Ordering::Relaxed){return Err(std::io::Error::other("E_CANCELLED"));}
        let length=self.inner.get_ref().len();let start=usize::try_from(self.inner.position()).unwrap_or(length).min(length);
        Ok(&self.inner.get_ref()[start..start.saturating_add(65536).min(length)])
    }
    fn consume(&mut self,amount:usize){let end=self.inner.position().saturating_add(amount as u64).min(self.inner.get_ref().len()as u64);self.inner.set_position(end);}
}

/// Bound the complete central directory before the general ZIP library creates
/// its index. ZIP64 changes numeric widths, not archive authority or limits.
fn zip_preflight(bytes:&[u8],maximum:usize,metadata_limit:usize,member_limit:usize,b:&mut Budget,c:&AtomicBool)->Result<u64>{
    let tail=bytes.len().saturating_sub(65557);let mut end=None;
    for at in (tail..bytes.len().saturating_sub(21)).rev(){b.charge(1,c)?;if span(bytes,at,4)?==b"PK\x05\x06"{
        let comment=usize::from(le16(bytes,at+20)?);if at.checked_add(22).and_then(|value|value.checked_add(comment))==Some(bytes.len()){end=Some(at);break;}
    }}
    let end=end.ok_or("E_TRUNCATED: actual ZIP end directory")?;
    if le16(bytes,end+4)?!=0||le16(bytes,end+6)?!=0{return Err("E_CAPABILITY: multi-disk ZIP source".into());}
    let mut count=u64::from(le16(bytes,end+10)?);let mut size=u64::from(le32(bytes,end+12)?);let mut start=u64::from(le32(bytes,end+16)?);
    if count==65535||size==u64::from(u32::MAX)||start==u64::from(u32::MAX){
        let locator=end.checked_sub(20).ok_or("E_TRUNCATED: actual ZIP64 locator")?;
        if span(bytes,locator,4)?!=b"PK\x06\x07"||le32(bytes,locator+4)?!=0||le32(bytes,locator+16)?!=1{return Err("E_TYPE: actual single-disk ZIP64 locator".into());}
        let record=usize::try_from(le64(bytes,locator+8)?)?;let record_size=le64(bytes,offset(record,1,4)?)?;
        if span(bytes,record,4)?!=b"PK\x06\x06"||record_size<44||record.checked_add(12).and_then(|value|value.checked_add(usize::try_from(record_size).ok()?)).is_none_or(|value|value>locator){return Err("E_TRUNCATED: actual ZIP64 end record".into());}
        if le32(bytes,offset(record,1,16)?)?!=0||le32(bytes,offset(record,1,20)?)?!=0{return Err("E_CAPABILITY: multi-disk ZIP64 source".into());}
        count=le64(bytes,offset(record,1,32)?)?;if le64(bytes,offset(record,1,24)?)?!=count{return Err("E_TYPE: ZIP64 disk entry coverage".into());}
        size=le64(bytes,offset(record,1,40)?)?;start=le64(bytes,offset(record,1,48)?)?;
    }else if u64::from(le16(bytes,end+8)?)!=count{return Err("E_TYPE: ZIP disk entry coverage".into());}
    let count=usize::try_from(count)?;let start=usize::try_from(start)?;let size=usize::try_from(size)?;
    if count==0||count>maximum||size>metadata_limit||start.checked_add(size).is_none_or(|value|value>end){return Err("E_BUDGET: actual ZIP central-directory extent".into());}
    let directory_end=start+size;let mut at=start;let mut names=vector::<&[u8]>(count,b)?;
    for _ in 0..count{b.charge(1,c)?;
        if at.checked_add(46).is_none_or(|value|value>directory_end)||span(bytes,at,4)?!=b"PK\x01\x02"{return Err("E_TRUNCATED: actual ZIP central entry".into());}
        let flags=le16(bytes,at+8)?;let compression=le16(bytes,at+10)?;
        if flags&0x41!=0||!matches!(compression,0|8){return Err("E_CAPABILITY: Ugoira encrypted or unsupported compressed member".into());}
        let name=usize::from(le16(bytes,at+28)?);let extra=usize::from(le16(bytes,at+30)?);let comment=usize::from(le16(bytes,at+32)?);
        let next=at.checked_add(46).and_then(|value|value.checked_add(name)).and_then(|value|value.checked_add(extra)).and_then(|value|value.checked_add(comment)).filter(|value|*value<=directory_end).ok_or("E_TRUNCATED: ZIP entry fields")?;
        if name==0||le16(bytes,at+34)?!=0{return Err("E_SCOPE: actual direct ZIP member name/disk".into());}
        let mut uncompressed=u64::from(le32(bytes,at+24)?);let mut compressed=u64::from(le32(bytes,at+20)?);let mut local=u64::from(le32(bytes,at+42)?);
        if [uncompressed,compressed,local].contains(&u64::from(u32::MAX)){let mut field=at+46+name;let limit=field+extra;let mut found=false;
            while field<limit{if limit-field<4{return Err("E_TRUNCATED: ZIP extra field".into());}let tag=le16(bytes,field)?;let length=usize::from(le16(bytes,field+2)?);field+=4;
                if field.checked_add(length).is_none_or(|value|value>limit){return Err("E_TRUNCATED: ZIP extra extent".into());}
                if tag==1{if found{return Err("E_TYPE: unique ZIP64 actual sizes".into());}let mut used=0usize;
                    for target in [&mut uncompressed,&mut compressed,&mut local]{if *target==u64::from(u32::MAX){if used.checked_add(8).is_none_or(|n|n>length){return Err("E_TRUNCATED: actual ZIP64 member size/offset".into());}*target=le64(bytes,field+used)?;used+=8;}}found=true;
                }field+=length;
            }if !found{return Err("E_TRUNCATED: actual ZIP64 member size".into());}
        }
        if uncompressed>u64::try_from(member_limit)?||compressed>u64::try_from(bytes.len())?||local>=u64::try_from(start)?{return Err("E_BUDGET: actual ZIP member extent".into());}
        let filename=span(bytes,at+46,name)?;
        if flags&0x800!=0{std::str::from_utf8(filename)?;}else if !filename.is_ascii(){return Err("E_CAPABILITY: non-UTF8 Ugoira member names require their actual declared character encoding".into());}
        let local=usize::try_from(local)?;
        if local.checked_add(30).is_none_or(|n|n>start)||span(bytes,local,4)?!=b"PK\x03\x04"{return Err("E_TRUNCATED: actual ZIP local member header".into());}
        let local_name=usize::from(le16(bytes,local+26)?);let local_extra=usize::from(le16(bytes,local+28)?);
        let payload=local.checked_add(30).and_then(|n|n.checked_add(local_name)).and_then(|n|n.checked_add(local_extra)).ok_or("E_LIMIT: actual ZIP local payload")?;
        if payload.checked_add(usize::try_from(compressed)?).is_none_or(|n|n>start)||span(bytes,local+30,local_name)?!=filename||le16(bytes,local+6)?!=flags||le16(bytes,local+8)?!=compression{return Err("E_INTEGRITY: actual ZIP central/local member binding".into());}
        names.push(filename);at=next;
    }
    if at!=directory_end{return Err("E_TYPE: complete actual ZIP directory coverage".into());}
    b.charge(u64::try_from(size)?.checked_mul(u64::from(usize::BITS-count.max(1).leading_zeros())).ok_or("E_LIMIT: ZIP name-order work")?,c)?;
    names.sort_unstable();if names.windows(2).any(|pair|pair[0]==pair[1]){return Err("E_CONFLICT: duplicate actual ZIP member name".into());}
    let bytes_held=held(&names)?;drop(names);b.release(bytes_held);
    let storage=u64::try_from(size)?.checked_mul(16).and_then(|value|u64::try_from(count).ok()?.checked_mul(2048).and_then(|rows|value.checked_add(rows))).ok_or("E_LIMIT: ZIP library index admission")?;
    if storage>metadata_limit as u64{return Err("E_BUDGET: actual ZIP metadata/index storage".into());}
    b.reserve(storage)?;b.charge(u64::try_from(size)?.checked_mul(64).ok_or("E_LIMIT: ZIP directory parsing work")?,c)?;Ok(storage)
}

fn read_member(reader:&mut impl Read,extent:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<u8>>{
    let capacity=extent.checked_add(1).ok_or("E_LIMIT: exact archive member bound")?;b.reserve(u64::try_from(capacity)?.checked_add(32768).ok_or("E_LIMIT: archive member scratch")?)?;
    let mut output=Vec::with_capacity(capacity);let mut scratch=[0u8;32768];
    loop{b.charge(1,c)?;let available=capacity-output.len();if available==0{return Err("E_TRUNCATED: archive member exceeds actual declared extent".into());}
        let extent=available.min(32768);b.charge(u64::try_from(extent)?.checked_mul(16).ok_or("E_LIMIT: archive inflate work")?,c)?;
        let count=reader.read(&mut scratch[..extent])?;if count==0{break;}output.extend_from_slice(&scratch[..count]);}
    if output.len()!=extent{return Err("E_TRUNCATED: actual archive member length differs".into());}b.release(32768);Ok(output)
}
fn bounded_vint(bytes:&[u8],start:usize,end:usize,id:bool)->Result<(u64,usize,bool)>{
    if start>=end||end>bytes.len(){return Err("E_TRUNCATED: bounded EBML integer".into());}
    let result=vint(&bytes[..end],start,id)?;
    if start.checked_add(result.1).is_none_or(|value|value>end){return Err("E_TRUNCATED: bounded EBML integer width".into());}Ok(result)
}

#[derive(Clone,Copy)]
struct Atom{kind:[u8;4],start:usize,end:usize}
fn atoms(bytes:&[u8],start:usize,end:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<Atom>>{
    if start>end||end>bytes.len(){return Err("E_TRUNCATED: actual atom parent extent".into());}
    let mut at=start;let mut result=Vec::new();
    while at<end{b.charge(1,c)?;if end-at<8{return Err("E_TRUNCATED: atom header within parent".into());}let size=be32(bytes,at)?;let kind=span(bytes,at+4,4)?.try_into()?;
        let(header,length)=if size==1{if end-at<16{return Err("E_TRUNCATED: extended atom header".into());}(16,usize::try_from(be64(bytes,at+8)?)?)}else if size==0{(8,end-at)}else{(8,size as usize)};
        if length<header||at.checked_add(length).is_none_or(|value|value>end){return Err("E_TRUNCATED: video container atom".into());}
        reserve_items(&mut result,1,b)?;result.push(Atom{kind,start:at+header,end:at+length});at+=length;
    }Ok(result)
}
fn child(bytes:&[u8],parent:Atom,kind:&[u8;4],b:&mut Budget,c:&AtomicBool)->Result<Atom>{
    let children=atoms(bytes,parent.start,parent.end,b,c)?;let mut selected=None;
    for value in &children{if &value.kind==kind{if selected.is_some(){return Err(format!("E_TYPE: unique actual video atom {:?}",kind).into());}selected=Some(*value);}}
    let retained=held(&children)?;drop(children);b.release(retained);selected.ok_or_else(||format!("E_TYPE: unique actual video atom {:?}",kind).into())
}
fn full(bytes:&[u8],atom:Atom)->Result<&[u8]>{span(bytes,atom.start,atom.end-atom.start)}

type MovieTable = (Vec<Packet>,Value);

// A successful parse keeps the packet index and presentation metadata, not
// its temporary atom, track, size, timing, or media-extent tables. Work and
// peak admission remain observed even when parsing fails or is cancelled.
fn retain_movie_table(b:&mut Budget,parse:impl FnOnce(&mut Budget)->Result<MovieTable>)->Result<MovieTable>{
    let table=b.with_live_scope(parse)?;
    let bytes=held(&table.0)?.checked_add(crate::native_program::value_bytes(&table.1,b.max_bytes,0)?)
        .ok_or("E_LIMIT: retained movie packet and metadata extent")?;
    b.reserve(bytes)?;
    Ok(table)
}
fn movie_packets(bytes:&[u8],inputs:&Value,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<MovieTable>{
    retain_movie_table(b,|b|{
        let top=atoms(bytes,0,bytes.len(),b,c)?;
        let moov=top.iter().find(|value|&value.kind==b"moov").copied().ok_or("E_TYPE: actual movie metadata")?;
        if top.iter().any(|value|&value.kind==b"moof"){
            return Err("E_CAPABILITY: fragmented movie sample indexing is not available in this decoder".into());
        }
        movie_packet_table(bytes,moov,&top,bytes.len(),inputs,maximum,b,c)
    })
}
// The range reader owns authenticated absolute source offsets and only
// loads the moov payload. Both decode paths validate the same exact sample
// extent and authored movie presentation against genuine mdat boundaries.
fn movie_packet_table(bytes:&[u8],moov:Atom,top:&[Atom],source_len:usize,inputs:&Value,maximum:usize,
    b:&mut Budget,c:&AtomicBool)->Result<MovieTable>{
    retain_movie_table(b,|b|{
        let mut media=vector(top.len(),b)?;
        media.extend(top.iter().filter(|v|&v.kind==b"mdat").map(|v|(v.start,v.end)));
        movie_sample_table(bytes,moov,&media,source_len,inputs,maximum,b,c)
    })
}
fn movie_sample_table(bytes:&[u8],moov:Atom,media:&[(usize,usize)],movie_extent:usize,inputs:&Value,maximum:usize,
    b:&mut Budget,c:&AtomicBool)->Result<MovieTable>{
    retain_movie_table(b,|b|{
        b.reserve(8192)?;
        parse_movie_sample_table(bytes,moov,media,movie_extent,inputs,maximum,b,c)
    })
}
fn parse_movie_sample_table(bytes:&[u8],moov:Atom,media:&[(usize,usize)],movie_extent:usize,inputs:&Value,maximum:usize,
    b:&mut Budget,c:&AtomicBool)->Result<MovieTable>{
    let mut tracks=Vec::new();
    for track in atoms(bytes,moov.start,moov.end,b,c)?.into_iter().filter(|value|&value.kind==b"trak"){
        let mdia=child(bytes,track,b"mdia",b,c)?;let h=full(bytes,child(bytes,mdia,b"hdlr",b,c)?)?;
        if h.get(8..12)!=Some(b"vide"){continue;}
        let tk=full(bytes,child(bytes,track,b"tkhd",b,c)?)?;let id=be32(tk,if tk.first()==Some(&1){20}else{12})?;
        reserve_items(&mut tracks,1,b)?;tracks.push((id,track,mdia));
    }
    let chosen=if let Some(id)=inputs.get("track").filter(|value|!value.is_null()){let id=u32::try_from(id.as_u64().ok_or("E_TYPE: video track")?)?;tracks.into_iter().find(|value|value.0==id).ok_or("E_NOT_FOUND: actual video track")?}
        else{if tracks.len()!=1{return Err("E_AMBIGUOUS: select the actual movie video track".into());}tracks.remove(0)};
    let(id,track,mdia)=chosen;
    let track_header=full(bytes,child(bytes,track,b"tkhd",b,c)?)?;let track_matrix=match track_header.first(){Some(&0)=>40,Some(&1)=>52,_=>return Err("E_TYPE: movie track-header version".into())};
    let identity=[0x0001_0000u32,0,0,0,0x0001_0000,0,0,0,0x4000_0000];let mut actual_track_matrix=[0u32;9];
    for(index,value)in actual_track_matrix.iter_mut().enumerate(){*value=be32(track_header,offset(track_matrix,index,4)?)?;}
    let track_width=be32(track_header,offset(track_matrix,9,4)?)?;let track_height=be32(track_header,offset(track_matrix,10,4)?)?;
    let movie_header=full(bytes,child(bytes,moov,b"mvhd",b,c)?)?;let matrix_offset=match movie_header.first(){Some(&0)=>36,Some(&1)=>48,_=>return Err("E_TYPE: movie-header version".into())};
    let mut actual_movie_matrix=[0u32;9];for(index,value)in actual_movie_matrix.iter_mut().enumerate(){*value=be32(movie_header,offset(matrix_offset,index,4)?)?;}
    if actual_track_matrix!=identity||actual_movie_matrix!=identity{return Err("E_CAPABILITY: authored movie presentation matrix needs its actual geometric transform".into());}
    if atoms(bytes,track.start,track.end,b,c)?.iter().any(|value|&value.kind==b"edts"){return Err("E_CAPABILITY: an authored movie edit list needs its exact timeline decoder".into());}
    let header=full(bytes,child(bytes,mdia,b"mdhd",b,c)?)?;let version=*header.first().ok_or("E_TRUNCATED: media clock")?;
    let(scale,duration)=match version{0=>(be32(header,12)?,u64::from(be32(header,16)?)),1=>(be32(header,20)?,be64(header,24)?),_=>return Err("E_TYPE: movie media clock version".into())};
    if scale==0{return Err("E_CLOCK: actual movie time scale".into());}
    let table=child(bytes,child(bytes,mdia,b"minf",b,c)?,b"stbl",b,c)?;
    let description=full(bytes,child(bytes,table,b"stsd",b,c)?)?;
    if be32(description,4)?!=1||description.get(12..16)!=Some(b"png "){return Err("E_CAPABILITY: movie track needs its actual owned codec; this path decodes PNG samples".into());}
    let description_size=usize::try_from(be32(description,8)?)?;
    if description_size<86||description_size.checked_add(8)!=Some(description.len()){return Err("E_TYPE: actual movie visual sample description extent".into());}
    let sample_width=u16::from_be_bytes(span(description,40,2)?.try_into()?);let sample_height=u16::from_be_bytes(span(description,42,2)?.try_into()?);
    if sample_width==0||sample_height==0||track_width!=(u32::from(sample_width)<<16)||track_height!=(u32::from(sample_height)<<16){return Err("E_CAPABILITY: movie display scaling requires its exact source transform".into());}
    let mut pixel_aspect=None;
    for extension in atoms(description,94,description.len(),b,c)?{match &extension.kind{
        b"pasp"=>{let value=full(description,extension)?;let horizontal=be32(value,0)?;let vertical=be32(value,4)?;
            if value.len()!=8||horizontal==0||horizontal!=vertical||pixel_aspect.is_some(){return Err("E_CAPABILITY: non-square or conflicting movie pixel aspect".into());}pixel_aspect=Some([horizontal,vertical]);},
        b"clap"|b"colr"|b"fiel"=>return Err("E_CAPABILITY: authored clean aperture, color override or field presentation needs its exact decoder".into()),
        b"btrt"=>{},
        _=>return Err("E_CAPABILITY: unrecognized movie visual sample extension".into()),
    }}
    let sizes=full(bytes,child(bytes,table,b"stsz",b,c)?)?;let uniform=be32(sizes,4)? as usize;let count=be32(sizes,8)? as usize;
    if count==0||count>maximum{return Err("E_BUDGET: complete movie frame count".into());}
    let mut actual_sizes=vector(count,b)?;for index in 0..count{b.charge(1,c)?;actual_sizes.push(if uniform!=0{uniform}else{be32(sizes,offset(12,index,4)?)? as usize});}let sizes=actual_sizes;
    let children=atoms(bytes,table.start,table.end,b,c)?;let offsets=children.iter().find(|value|&value.kind==b"co64"||&value.kind==b"stco").copied().ok_or("E_TYPE: actual movie chunk positions")?;
    let raw=full(bytes,offsets)?;let chunk_count=be32(raw,4)? as usize;
    if chunk_count==0||chunk_count>count{return Err("E_TYPE: actual movie chunk count".into());}
    let mut positions=vector(chunk_count,b)?;for index in 0..chunk_count{b.charge(1,c)?;positions.push(if &offsets.kind==b"co64"{usize::try_from(be64(raw,offset(8,index,8)?)?)?}else{be32(raw,offset(8,index,4)?)? as usize});}
    let stsc=full(bytes,child(bytes,table,b"stsc",b,c)?)?;let runs=be32(stsc,4)? as usize;
    if runs==0||runs>chunk_count{return Err("E_TYPE: actual movie sample/chunk runs".into());}
    let mut mappings=vector(runs,b)?;for index in 0..runs{b.charge(1,c)?;let first=be32(stsc,offset(8,index,12)?)? as usize;let samples=be32(stsc,offset(12,index,12)?)? as usize;let description=be32(stsc,offset(16,index,12)?)?;
        if samples==0||description!=1||first==0||first>chunk_count||mappings.last().is_some_and(|(previous,_)|*previous>=first){return Err("E_TYPE: movie sample/chunk mapping".into());}mappings.push((first,samples));}
    if mappings[0].0!=1{return Err("E_TYPE: movie initial chunk mapping".into());}
    let stts=full(bytes,child(bytes,table,b"stts",b,c)?)?;let clock_runs=be32(stts,4)? as usize;if clock_runs>count{return Err("E_TYPE: movie duration run count".into());}let mut durations=vector(count,b)?;
    for index in 0..clock_runs{b.charge(1,c)?;let samples=be32(stts,offset(8,index,8)?)? as usize;let delta=be32(stts,offset(12,index,8)?)?;
        if delta==0||durations.len().checked_add(samples).is_none_or(|n|n>count){return Err("E_CLOCK: actual movie sample durations".into());}durations.extend(std::iter::repeat_n(delta,samples));}
    if durations.len()!=count{return Err("E_CLOCK: movie duration table coverage".into());}
    let mut presentation=vector(count,b)?;presentation.resize(count,0i64);
    if let Some(atom)=children.iter().find(|value|&value.kind==b"ctts"){
        let raw=full(bytes,*atom)?;let version=*raw.first().ok_or("E_TRUNCATED: composition header")?;if version>1{return Err("E_CLOCK: movie composition clock version".into());}let runs=be32(raw,4)? as usize;let mut at=0usize;
        if runs>count{return Err("E_TYPE: movie composition run count".into());}
        for index in 0..runs{b.charge(1,c)?;let samples=be32(raw,offset(8,index,8)?)? as usize;let raw_offset=be32(raw,offset(12,index,8)?)?;let displacement=if version==0{i64::from(raw_offset)}else{i64::from(raw_offset as i32)};
            let end=at.checked_add(samples).filter(|n|*n<=count).ok_or("E_CLOCK: composition table extent")?;presentation[at..end].fill(displacement);at=end;}
        if at!=count{return Err("E_CLOCK: composition table coverage".into());}
    }
    let mut packets=vector(count,b)?;let(mut sample,mut mapping,mut clock)=(0usize,0usize,0u64);
    for (index,position)in positions.iter().enumerate(){while mapping+1<mappings.len()&&mappings[mapping+1].0<=index+1{mapping+=1;}let mut at=*position;
        for _ in 0..mappings[mapping].1{b.charge(1,c)?;if sample>=count{return Err("E_TYPE: excess movie samples".into());}let size=sizes[sample];
            let finish=at.checked_add(size).filter(|n|*n<=movie_extent).ok_or("E_TRUNCATED: actual movie packet range")?;
            b.charge(u64::try_from(media.len())?.checked_mul(4).ok_or("E_LIMIT: actual packet range ownership work")?,c)?;
            if size==0||!media.iter().any(|(start,end)|at>=*start&&finish<=*end){
                return Err("E_SCOPE: movie sample leaves actual media data".into());}
            packets.push(Packet{start:at,size,time:Time::new(i128::from(clock)+i128::from(presentation[sample]),u128::from(scale))?,duration:Some(Time::new(i128::from(durations[sample]),u128::from(scale))?)});
            at=at.checked_add(size).ok_or("E_LIMIT: movie offset")?;clock=clock.checked_add(u64::from(durations[sample])).ok_or("E_LIMIT: movie clock")?;sample+=1;}}
    if sample!=count||clock!=duration{return Err("E_CLOCK: complete actual movie sample coverage differs from its declared duration".into());}
    // Every denominator here divides this actual u32 media time scale. Restore
    // integer presentation ticks for ordering; reduced numerators alone do
    // not preserve rational order.
    b.charge(u64::try_from(count)?.checked_mul(u64::from(usize::BITS-count.max(1).leading_zeros())).ok_or("E_LIMIT: movie presentation sorting work")?,c)?;
    packets.sort_unstable_by_key(|packet|packet.time.n*(u128::from(scale)/packet.time.d)as i128);
    Ok((packets,json!({"container":"quicktime","codec":"png","track":id,"timeScale":scale,"declaredDurationTicks":duration,
        "sampleExtent":[sample_width,sample_height],"trackDisplayExtent16_16":[track_width,track_height],"trackMatrixFixed":actual_track_matrix,"movieMatrixFixed":actual_movie_matrix,
        "pixelAspect":pixel_aspect,"presentationTransforms":"validated-identity","pixelSpace":"presented-square-pixel-raster"})))
}

fn vint(bytes:&[u8],start:usize,id:bool)->Result<(u64,usize,bool)>{
    let first=*bytes.get(start).ok_or("E_TRUNCATED: EBML integer")?;let length=first.leading_zeros()as usize+1;
    if length>8||id&&length>4{return Err("E_TYPE: EBML integer width".into());}let raw=span(bytes,start,length)?;
    let mut value=if id{u64::from(first)}else{u64::from(first&((1u8<<(8-length))-1))};for byte in &raw[1..]{value=(value<<8)|u64::from(*byte);}
    let unknown=!id&&value==((1u64<<(7*length))-1);Ok((value,length,unknown))
}
#[derive(Clone,Copy)]
struct Element{id:u64,start:usize,end:usize,unknown:bool}
fn element(bytes:&[u8],at:usize,end:usize)->Result<Element>{let(id,il,_)=bounded_vint(bytes,at,end,true)?;let(size,sl,unknown)=bounded_vint(bytes,at.checked_add(il).ok_or("E_LIMIT: EBML header")?,end,false)?;
    let start=at.checked_add(il).and_then(|value|value.checked_add(sl)).filter(|value|*value<=end).ok_or("E_TRUNCATED: EBML header within parent")?;
    let stop=if unknown{end}else{start.checked_add(usize::try_from(size)?).filter(|v|*v<=end).ok_or("E_TRUNCATED: EBML extent")?};Ok(Element{id,start,end:stop,unknown})}
fn ebml_children(bytes:&[u8],parent:Element,b:&mut Budget,c:&AtomicBool)->Result<Vec<Element>>{if parent.start>parent.end||parent.end>bytes.len(){return Err("E_TRUNCATED: EBML parent extent".into());}let mut result=Vec::new();let mut at=parent.start;
    while at<parent.end{b.charge(1,c)?;let item=element(bytes,at,parent.end)?;if item.unknown{return Err("E_CAPABILITY: unexpected unknown-sized nested EBML element".into());}reserve_items(&mut result,1,b)?;result.push(item);at=item.end;}Ok(result)}
fn uint(bytes:&[u8],item:Element)->Result<u64>{let raw=span(bytes,item.start,item.end-item.start)?;if raw.is_empty()||raw.len()>8{return Err("E_TYPE: native EBML unsigned integer".into());}Ok(raw.iter().fold(0u64,|value,byte|(value<<8)|u64::from(*byte)))}
fn block(bytes:&[u8],item:Element,cluster:u64,scale:u64,track:u64,duration:Option<Time>,duration_is_block:bool,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<Packet>>{
    let(raw_track,length,unknown)=bounded_vint(bytes,item.start,item.end,false)?;if unknown||raw_track==0{return Err("E_TYPE: actual WebM block track".into());}if raw_track!=track{return Ok(Vec::new());}
    if maximum==0{return Err("E_BUDGET: actual selected WebM packet frontier".into());}
    let header_start=item.start.checked_add(length).ok_or("E_LIMIT: WebM block header")?;
    if header_start.checked_add(3).is_none_or(|value|value>item.end){return Err("E_TRUNCATED: WebM block header within element".into());}
    let header=span(bytes,header_start,3)?;let relative=i16::from_be_bytes(header[..2].try_into()?);let clock=i128::from(cluster)+i128::from(relative);
    let time=Time::new(clock.checked_mul(i128::from(scale)).ok_or("E_LIMIT: WebM clock")?,1_000_000_000)?;
    let lace=(header[2]>>1)&3;let mut at=header_start+3;
    let mut sizes=Vec::new();
    if lace==0{reserve_items(&mut sizes,1,b)?;sizes.push(item.end-at);}else{let count=usize::from(*bytes.get(at).filter(|_|at<item.end).ok_or("E_TRUNCATED: WebM lacing")?)+1;at+=1;if count>maximum{return Err("E_BUDGET: WebM lace extent".into());}reserve_items(&mut sizes,count,b)?;
        match lace{
            1=>{for _ in 0..count-1{let mut size=0usize;loop{b.charge(1,c)?;let byte=*bytes.get(at).filter(|_|at<item.end).ok_or("E_TRUNCATED: Xiph lace")?;at+=1;size=size.checked_add(byte as usize).ok_or("E_LIMIT: lace extent")?;if byte!=255{break;}}sizes.push(size);}},
            2=>{let remaining=item.end-at;if remaining%count!=0{return Err("E_TYPE: fixed WebM lace extent".into());}sizes.resize(count,remaining/count);},
            3=>{if count>1{let(first,length,unknown)=bounded_vint(bytes,at,item.end,false)?;if unknown{return Err("E_TYPE: WebM lace size".into());}at+=length;sizes.push(usize::try_from(first)?);}
                for _ in 1..count-1{b.charge(1,c)?;let(value,length,unknown)=bounded_vint(bytes,at,item.end,false)?;if unknown{return Err("E_TYPE: WebM signed lace".into());}at+=length;let bias=(1i128<<(7*length-1))-1;let size=i128::try_from(*sizes.last().ok_or("E_TYPE: WebM lace predecessor")?)?+i128::from(value)-bias;sizes.push(usize::try_from(size)?);}},_=>unreachable!(),}
        if lace!=2{let used=sizes.iter().try_fold(0usize,|sum,value|sum.checked_add(*value).ok_or("E_LIMIT: lace sum"))?;sizes.push((item.end-at).checked_sub(used).ok_or("E_TRUNCATED: final lace size")?);}
    }
    let count=sizes.len();let duration=if count>1{let duration=duration.ok_or("E_CLOCK: laced video needs its actual block/default duration")?;
        Some(if duration_is_block{Time::new(duration.n,duration.d.checked_mul(count as u128).ok_or("E_LIMIT: lace clock")?)?}else{duration})}else{duration};
    let mut packets=vector(count,b)?;let mut position=time;
    for size in sizes{b.charge(1,c)?;if size==0||at.checked_add(size).is_none_or(|value|value>item.end){return Err("E_TRUNCATED: VP8 video packet exceeds actual block".into());}span(bytes,at,size)?;packets.push(Packet{start:at,size,time:position,duration});at+=size;if let Some(delta)=duration{position=position.add(delta)?;}}
    if at!=item.end{return Err("E_TYPE: complete WebM lace coverage".into());}Ok(packets)
}

fn webm_packets(bytes:&[u8],inputs:&Value,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<(Vec<Packet>,Value)>{
    b.reserve(8192)?;
    let first=element(bytes,0,bytes.len())?;if first.id!=0x1a45dfa3||first.unknown{return Err("E_TYPE: actual WebM EBML header".into());}
    let header=ebml_children(bytes,first,b,c)?;let document_type=header.iter().find(|value|value.id==0x4282).copied().ok_or("E_TYPE: actual EBML document type")?;
    let document_type=span(bytes,document_type.start,document_type.end-document_type.start)?;if document_type!=b"webm"&&document_type!=b"matroska"{return Err("E_TYPE: actual Matroska/WebM document type".into());}
    let segment=element(bytes,first.end,bytes.len())?;if segment.id!=0x18538067{return Err("E_TYPE: actual WebM segment".into());}
    let mut top=Vec::new();let mut at=segment.start;
    while at<segment.end{b.charge(1,c)?;let mut item=element(bytes,at,segment.end)?;
        if item.unknown{if item.id!=0x1f43b675{return Err("E_CAPABILITY: unknown-sized non-cluster WebM element".into());}let mut child=item.start;
            while child<segment.end{b.charge(1,c)?;let selected=element(bytes,child,segment.end)?;if matches!(selected.id,0x1f43b675|0x1549a966|0x1654ae6b|0x1c53bb6b|0x114d9b74|0x1254c367|0x1941a469|0x1043a770){break;}if selected.unknown{return Err("E_TYPE: unknown-sized WebM cluster child".into());}child=selected.end;}item.end=child;}
        reserve_items(&mut top,1,b)?;top.push(item);at=item.end;}
    let info=top.iter().find(|value|value.id==0x1549a966).copied().ok_or("E_CLOCK: actual WebM segment information")?;
    let info=ebml_children(bytes,info,b,c)?;let scale=info.iter().find(|value|value.id==0x2ad7b1).map(|value|uint(bytes,*value)).transpose()?.unwrap_or(1_000_000);
    if scale==0{return Err("E_CLOCK: zero WebM time scale".into());}
    let declared_end=info.iter().find(|value|value.id==0x4489).map(|value|->Result<Time>{let raw=span(bytes,value.start,value.end-value.start)?;let duration=match raw.len(){4=>f32::from_be_bytes(raw.try_into()?)as f64,8=>f64::from_be_bytes(raw.try_into()?),_=>return Err("E_TYPE: actual WebM duration float".into())};
        let exact=float_time(duration)?;Time::new(exact.n.checked_mul(i128::from(scale)).ok_or("E_LIMIT: exact WebM duration")?,exact.d.checked_mul(1_000_000_000).ok_or("E_LIMIT: exact WebM duration")?)}).transpose()?;
    let tracks=top.iter().find(|value|value.id==0x1654ae6b).copied().ok_or("E_TYPE: actual WebM tracks")?;let mut video=Vec::new();
    for track in ebml_children(bytes,tracks,b,c)?.into_iter().filter(|value|value.id==0xae){let fields=ebml_children(bytes,track,b,c)?;
        let kind=fields.iter().find(|value|value.id==0x83).map(|value|uint(bytes,*value)).transpose()?.ok_or("E_TYPE: WebM track type")?;if kind!=1{continue;}
        let number=fields.iter().find(|value|value.id==0xd7).map(|value|uint(bytes,*value)).transpose()?.ok_or("E_TYPE: WebM track number")?;
        if let Some(selected)=inputs.get("track").filter(|value|!value.is_null()){if number!=selected.as_u64().ok_or("E_TYPE: actual WebM selected track")?{continue;}}
        let codec=fields.iter().find(|value|value.id==0x86).ok_or("E_TYPE: WebM codec identity")?;let codec=span(bytes,codec.start,codec.end-codec.start)?;
        let default=fields.iter().find(|value|value.id==0x23e383).map(|value|uint(bytes,*value)).transpose()?;
        if fields.iter().any(|value|matches!(value.id,0x6d80|0x23314f)){return Err("E_CAPABILITY: compressed/encrypted or scaled track needs its actual WebM transform".into());}
        let picture=fields.iter().find(|value|value.id==0xe0).copied().ok_or("E_TYPE: actual WebM video metadata")?;
        let picture_fields=ebml_children(bytes,picture,b,c)?;
        let pixel_width=picture_fields.iter().find(|field|field.id==0xb0).map(|field|uint(bytes,*field)).transpose()?.filter(|value|*value>0).ok_or("E_TYPE: actual WebM coded width")?;
        let pixel_height=picture_fields.iter().find(|field|field.id==0xba).map(|field|uint(bytes,*field)).transpose()?.filter(|value|*value>0).ok_or("E_TYPE: actual WebM coded height")?;
        let mut presentation=serde_json::Map::new();b.reserve(4096)?;
        for field in picture_fields{
            if matches!(field.id,0x7670|0x2eb524|0x2fb523){return Err("E_CAPABILITY: declared WebM projection or color-space transform needs its actual decoder".into());}
            if matches!(field.id,0x54aa|0x54bb|0x54cc|0x54dd|0x54b2|0x53b8|0x53b9)&&uint(bytes,field)?!=0{return Err("E_CAPABILITY: WebM crop, display units or stereoscopic presentation needs its exact transform".into());}
            if field.id==0x54b0&&uint(bytes,field)?!=pixel_width||field.id==0x54ba&&uint(bytes,field)?!=pixel_height{return Err("E_CAPABILITY: authored WebM display scaling needs its exact transform".into());}
            if field.id==0x9a&&!matches!(uint(bytes,field)?,0|2)||field.id==0x9d&&uint(bytes,field)?!=0{return Err("E_CAPABILITY: interlaced WebM fields require actual deinterlacing".into());}
            if field.id==0x53c0&&uint(bytes,field)?!=0{return Err("E_CAPABILITY: WebM alpha plane needs its actual alpha decoder".into());}
            if field.id==0x55b0{for color in ebml_children(bytes,field,b,c)?{let value=uint(bytes,color)?;
                if color.id==0x55b1&&!matches!(value,2|5|6)||color.id==0x55b9&&!matches!(value,0|1)||color.id==0x55b2&&value!=8||matches!(color.id,0x55ba|0x55bb)&&value!=2{
                    return Err("E_CAPABILITY: declared WebM matrix, range, precision, primaries or transfer needs its exact color conversion".into());}
                b.reserve(192)?;presentation.insert(format!("colour:{:x}",color.id),json!(value));
            }}else if matches!(field.id,0xb0|0xba|0x54aa|0x54bb|0x54cc|0x54dd|0x54b0|0x54ba|0x54b2|0x54b3|0x9a|0x9d|0x53b8|0x53b9|0x53c0){b.reserve(192)?;presentation.insert(format!("video:{:x}",field.id),json!(uint(bytes,field)?));}
        }
        reserve_items(&mut video,1,b)?;b.reserve(u64::try_from(codec.len())?)?;video.push((number,codec.to_vec(),default,pixel_width,pixel_height,Value::Object(presentation)));}
    let(number,codec,default,pixel_width,pixel_height,presentation)=if let Some(id)=inputs.get("track").filter(|value|!value.is_null()){let id=id.as_u64().ok_or("E_TYPE: WebM selected track")?;video.into_iter().find(|value|value.0==id).ok_or("E_NOT_FOUND: actual WebM selected track")?}
        else{if video.len()!=1{return Err("E_AMBIGUOUS: select actual WebM video track".into());}video.remove(0)};
    if codec!=b"V_VP8"{return Err("E_CAPABILITY: actual WebM codec is not the admitted VP8 decoder".into());}
    let mut packets=Vec::new();
    for cluster in top.into_iter().filter(|value|value.id==0x1f43b675){let children=ebml_children(bytes,cluster,b,c)?;let clock=children.iter().find(|value|value.id==0xe7).map(|value|uint(bytes,*value)).transpose()?.ok_or("E_CLOCK: WebM cluster timestamp")?;
        for item in children{let selected=if item.id==0xa3{Some((item,None))}else if item.id==0xa0{let group=ebml_children(bytes,item,b,c)?;let selected=group.iter().find(|value|value.id==0xa1).copied().ok_or("E_TYPE: WebM BlockGroup data")?;
            let duration=group.iter().find(|value|value.id==0x9b).map(|value|uint(bytes,*value)).transpose()?.map(|ticks|->Result<Time>{Time::new(i128::from(ticks).checked_mul(i128::from(scale)).ok_or("E_LIMIT: WebM block duration")?,1_000_000_000)}).transpose()?;Some((selected,duration))}else{None};
            if let Some((selected,duration))=selected{let default=default.map(|value|Time::new(i128::from(value),1_000_000_000)).transpose()?;
                let new=block(bytes,selected,clock,scale,number,duration.or(default),duration.is_some(),maximum.saturating_sub(packets.len()),b,c)?;
                if packets.len().checked_add(new.len()).is_none_or(|n|n>maximum){return Err("E_BUDGET: complete WebM frame extent".into());}reserve_items(&mut packets,new.len(),b)?;let allocation=held(&new)?;packets.extend(new);b.release(allocation);}}
    }
    if packets.is_empty(){return Err("E_TYPE: WebM has no actual selected video packets".into());}
    if let Some(last)=packets.last_mut(){if last.duration.is_none(){if let Some(end)=declared_end{last.duration=Some(end.sub(last.time)?);}}}
    Ok((packets,json!({"container":std::str::from_utf8(document_type)?,"codec":"vp8","track":number,"timestampScaleNanoseconds":scale,"defaultDurationNanoseconds":default,
        "declaredEnd":declared_end.map(|value|value.value()).transpose()?,"sampleExtent":[pixel_width,pixel_height],"presentation":presentation,
        "presentationTransforms":"validated-identity","pixelSpace":"source-coded-square-pixel-raster-with-explicit-BT601-limited-conditioning"})))
}

fn ivf_packets(bytes:&[u8],maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<(Vec<Packet>,Value)>{
    b.reserve(4096)?;
    if span(bytes,0,4)?!=b"DKIF"||span(bytes,8,4)?!=b"VP80"{return Err("E_CAPABILITY: actual IVF VP8 header".into());}
    let header=u16::from_le_bytes(span(bytes,6,2)?.try_into()?)as usize;if header<32{return Err("E_TYPE: IVF header extent".into());}
    let rate=u32::from_le_bytes(span(bytes,16,4)?.try_into()?);let scale=u32::from_le_bytes(span(bytes,20,4)?.try_into()?);let declared=u32::from_le_bytes(span(bytes,24,4)?.try_into()?)as usize;
    if rate==0||scale==0||declared==0||declared>maximum{return Err("E_CLOCK: IVF declared clock/frame extent".into());}
    if header>bytes.len(){return Err("E_TRUNCATED: IVF complete header".into());}
    let mut at=header;let mut packets=vector(declared,b)?;while at<bytes.len(){b.charge(1,c)?;if bytes.len()-at<12{return Err("E_TRUNCATED: IVF packet header".into());}let size=u32::from_le_bytes(span(bytes,at,4)?.try_into()?)as usize;let tick=u64::from_le_bytes(span(bytes,at+4,8)?.try_into()?);at+=12;span(bytes,at,size)?;
        if packets.len()>=declared{return Err("E_BUDGET: complete IVF declared frame extent".into());}
        packets.push(Packet{start:at,size,time:Time::new(i128::from(tick)*i128::from(scale),u128::from(rate))?,duration:Some(Time::new(i128::from(scale),u128::from(rate))?)});at+=size;}
    if packets.len()!=declared{return Err("E_TRUNCATED: actual IVF frame count differs".into());}
    let width=u16::from_le_bytes(span(bytes,12,2)?.try_into()?);let height=u16::from_le_bytes(span(bytes,14,2)?.try_into()?);
    Ok((packets,json!({"container":"ivf","codec":"vp8","rate":rate,"scale":scale,"sampleExtent":[width,height],"pixelSpace":"coded-square-pixel-raster"})))
}

fn png_crc_update(crc:&mut u32,bytes:&[u8]){
    for &byte in bytes{*crc^=u32::from(byte);for _ in 0..8{*crc=(*crc>>1)^(0xedb8_8320u32.wrapping_mul(*crc&1));}}
}
fn checksum(kind:&[u8;4],data:&[u8],b:&mut Budget,c:&AtomicBool)->Result<u32>{
    let mut crc=0xffff_ffffu32;
    for section in std::iter::once(kind.as_slice()).chain(data.chunks(65536)){
        b.charge(u64::try_from(section.len())?.checked_mul(8).ok_or("E_LIMIT: actual PNG checksum work")?,c)?;
        png_crc_update(&mut crc,section);
    }Ok(!crc)
}
fn png_chunk(out:&mut Vec<u8>,kind:&[u8;4],data:&[u8],b:&mut Budget,c:&AtomicBool)->Result<()>{
    let required=data.len().checked_add(12).and_then(|n|out.len().checked_add(n)).ok_or("E_LIMIT: reconstructed PNG chunk")?;
    if required>out.capacity(){return Err("E_BUDGET: reconstructed PNG exceeds its admitted exact buffer".into());}
    let crc=checksum(kind,data,b,c)?;out.extend_from_slice(&u32::try_from(data.len())?.to_be_bytes());out.extend_from_slice(kind);out.extend_from_slice(data);out.extend_from_slice(&crc.to_be_bytes());Ok(())
}
fn sha256(bytes:&[u8],b:&mut Budget,c:&AtomicBool)->Result<String>{
    let mut hash=Sha256::new();for chunk in bytes.chunks(65536){b.charge(chunk.len()as u64,c)?;hash.update(chunk);}Ok(format!("{:x}",hash.finalize()))
}

/// Keep each packet and nested metadata region inside its proved source span.
struct VideoByteRange<'a,S>{source:&'a mut S,start:usize,length:usize}
impl<'a,S:ImageByteSource> VideoByteRange<'a,S>{
    fn new(source:&'a mut S,start:usize,length:usize)->Result<Self>{
        if start.checked_add(length).is_none_or(|end|end>source.len()){return Err("E_TRUNCATED: original video subrange".into());}
        Ok(Self{source,start,length})
    }
}
impl<S:ImageByteSource> ImageByteSource for VideoByteRange<'_,S>{
    fn len(&self)->usize{self.length}
    fn read_at(&mut self,at:usize,out:&mut[u8])->Result<()>{
        if at.checked_add(out.len()).is_none_or(|end|end>self.length){return Err("E_TRUNCATED: bounded original video subrange".into());}
        self.source.read_at(self.start+at,out)
    }
}
fn range_orientation(source:&mut impl ImageByteSource,b:&mut Budget,c:&AtomicBool)->Result<u16>{
    let skip=if source.len()>=6&&packet_window::exact::<6>(source,0,b,c)?==*b"Exif\0\0"{6}else{0};
    let header=packet_window::exact::<8>(source,skip,b,c)?;
    let little=match &header[..2]{b"II"=>true,b"MM"=>false,_=>return Err("E_TYPE: actual EXIF byte order".into())};
    let short=|bytes:[u8;2]|if little{u16::from_le_bytes(bytes)}else{u16::from_be_bytes(bytes)};
    let long=|bytes:[u8;4]|if little{u32::from_le_bytes(bytes)}else{u32::from_be_bytes(bytes)};
    if short(header[2..4].try_into()?)!=42{return Err("E_TYPE: actual EXIF TIFF identity".into());}
    let start=skip.checked_add(usize::try_from(long(header[4..8].try_into()?))?).ok_or("E_LIMIT: EXIF entry start")?;
    let count=usize::from(short(packet_window::exact::<2>(source,start,b,c)?));
    let first=start.checked_add(2).ok_or("E_LIMIT: EXIF entry start")?;
    let end=offset(first,count,12)?;
    if end.checked_add(4).is_none_or(|end|end>source.len()){return Err("E_TRUNCATED: EXIF entries".into());}
    let mut result=None;
    for index in 0..count{
        let row=packet_window::exact::<12>(source,offset(first,index,12)?,b,c)?;
        if short(row[..2].try_into()?)==0x112{
            if result.is_some()||short(row[2..4].try_into()?)!=3||long(row[4..8].try_into()?)!=1{return Err("E_TYPE: unique actual EXIF orientation".into());}
            let value=short(row[8..10].try_into()?);
            if !(1..=8).contains(&value){return Err("E_TYPE: actual EXIF orientation domain".into());}
            result=Some(value);
        }
    }
    Ok(result.unwrap_or(1))
}
fn orientation(raw:&[u8],b:&mut Budget,c:&AtomicBool)->Result<u16>{
    range_orientation(&mut SliceSource(raw),b,c)
}
/// Check the same complete PNG container and geometry as full decode, but
/// never materialize compressed packet contents or interpret their entropy.
fn png_frame_header(source:&mut impl ImageByteSource,b:&mut Budget,c:&AtomicBool)->Result<(u32,u32,u16)>{
    b.with_live_scope(|b|{
        const CHECKSUM_BLOCK:usize=8192;
        b.reserve(CHECKSUM_BLOCK as u64)?;
        if packet_window::exact::<8>(source,0,b,c)?!=*b"\x89PNG\r\n\x1a\n"{return Err("E_TYPE: actual PNG signature".into());}
        let mut scratch=[0u8;CHECKSUM_BLOCK];
        let mut at=8usize;let mut actual=None;let mut exif=None;
        while at<source.len(){
            let chunk=packet_window::exact::<8>(source,at,b,c)?;
            let size=usize::try_from(be32(&chunk,0)?)?;let kind:[u8;4]=chunk[4..].try_into()?;
            let start=at.checked_add(8).ok_or("E_LIMIT: PNG header offset")?;
            let end=start.checked_add(size).ok_or("E_LIMIT: PNG payload extent")?;
            at=end.checked_add(4).filter(|end|*end<=source.len()).ok_or("E_TRUNCATED: bounded PNG chunk extent")?;
            let mut crc=0xffff_ffffu32;
            b.charge(32,c)?;png_crc_update(&mut crc,&kind);
            let mut pos=start;
            while pos<end{
                let n=scratch.len().min(end-pos);
                b.charge((n as u64).checked_mul(8).ok_or("E_LIMIT: actual PNG checksum work")?,c)?;
                source.read_at(pos,&mut scratch[..n])?;
                png_crc_update(&mut crc,&scratch[..n]);pos+=n;
            }
            if (!crc)!=u32::from_be_bytes(packet_window::exact::<4>(source,end,b,c)?){return Err("E_INTEGRITY: actual PNG source checksum".into());}
            match &kind{
                b"IHDR"=>{
                    if actual.is_some()||size!=13||start!=16{return Err("E_TYPE: unique first PNG image header".into());}
                    actual=Some((be32(&scratch[..13],0)?,be32(&scratch[..13],4)?));
                },
                b"eXIf"=>{
                    if exif.is_some(){return Err("E_CONFLICT: actual PNG orientation sources".into());}
                    exif=Some(range_orientation(&mut VideoByteRange::new(source,start,size)?,b,c)?);
                },
                b"acTL"=>return Err("E_CAPABILITY: a scheduled frame cannot hide a separate animated PNG timeline".into()),
                b"IEND"=>{
                    if size!=0||at!=source.len(){return Err("E_TYPE: complete PNG terminal extent".into());}
                    let(w,h)=actual.filter(|(w,h)|*w>0&&*h>0).ok_or("E_TYPE: actual coded image dimensions")?;
                    return Ok((w,h,exif.unwrap_or(1)));
                },
                _=>{},
            }
        }
        Err("E_TRUNCATED: complete PNG image".into())
    })
}

/// Read only bounded container fields before a generic codec can allocate its
/// decoded buffers. Color profiles remain actual source metadata; they are not
/// silently interpreted as an independently calibrated color measurement.
fn image_header(raw:&[u8],format:image::ImageFormat,b:&mut Budget,c:&AtomicBool)->Result<(u32,u32,u16)>{
    let mut exif=None;let mut actual=None;
    match format{
        image::ImageFormat::Png=>return png_frame_header(&mut SliceSource(raw),b,c),
        image::ImageFormat::Jpeg=>{
            if span(raw,0,2)?!=b"\xff\xd8"{return Err("E_TYPE: actual JPEG signature".into());}let mut at=2usize;
            while at<raw.len(){b.charge(1,c)?;if *raw.get(at).ok_or("E_TRUNCATED: JPEG marker")?!=0xff{return Err("E_TYPE: actual JPEG header marker".into());}
                while raw.get(at)==Some(&0xff){at=at.checked_add(1).ok_or("E_LIMIT: JPEG marker")?;b.charge(1,c)?;}
                let marker=*raw.get(at).ok_or("E_TRUNCATED: JPEG marker type")?;at+=1;
                if matches!(marker,0xda|0xd9){break;}if marker==0||marker==0xd8||matches!(marker,0xd0..=0xd7){return Err("E_TYPE: JPEG header marker placement".into());}
                if marker==1{continue;}let size=usize::from(u16::from_be_bytes(span(raw,at,2)?.try_into()?));if size<2{return Err("E_TYPE: JPEG segment size".into());}
                let body=span(raw,at+2,size-2)?;at=at.checked_add(size).ok_or("E_LIMIT: JPEG segment offset")?;
                if matches!(marker,0xc0..=0xcf)&&!matches!(marker,0xc4|0xc8|0xcc){
                    if actual.is_some()||body.len()<6||!matches!(marker,0xc0|0xc1|0xc2){return Err("E_CAPABILITY: actual JPEG frame process".into());}
                    actual=Some((u32::from(u16::from_be_bytes(body[3..5].try_into()?)),u32::from(u16::from_be_bytes(body[1..3].try_into()?))));
                }else if marker==0xe1&&body.starts_with(b"Exif\0\0"){
                    if exif.is_some(){return Err("E_CONFLICT: actual JPEG orientation sources".into());}exif=Some(orientation(body,b,c)?);
                }
            }
        },
        image::ImageFormat::WebP=>{
            if span(raw,0,4)?!=b"RIFF"||span(raw,8,4)?!=b"WEBP"||u64::from(le32(raw,4)?).checked_add(8)!=Some(raw.len()as u64){return Err("E_TYPE: complete actual WebP RIFF extent".into());}
            let mut at=12usize;while at<raw.len(){b.charge(1,c)?;let kind=span(raw,at,4)?;let size=usize::try_from(le32(raw,at.checked_add(4).ok_or("E_LIMIT: WebP header")?)?)?;
                let start=at.checked_add(8).ok_or("E_LIMIT: WebP chunk")?;let body=span(raw,start,size)?;at=start.checked_add(size).and_then(|n|n.checked_add(size&1)).filter(|n|*n<=raw.len()).ok_or("E_TRUNCATED: WebP chunk padding")?;
                let dimensions=match kind{
                    b"VP8X"=>{if body.len()!=10||body[0]&2!=0{return Err("E_CAPABILITY: independent WebP image extent/timeline".into());}Some((1+u32::from(body[4])+(u32::from(body[5])<<8)+(u32::from(body[6])<<16),1+u32::from(body[7])+(u32::from(body[8])<<8)+(u32::from(body[9])<<16)))},
                    b"VP8 "=>{if body.len()<10||body[0]&1!=0||body[3..6]!=[0x9d,1,0x2a]{return Err("E_TYPE: actual WebP VP8 keyframe".into());}let w=u16::from_le_bytes(body[6..8].try_into()?);let h=u16::from_le_bytes(body[8..10].try_into()?);if w>>14!=0||h>>14!=0{return Err("E_CAPABILITY: authored VP8 display scale".into());}Some((u32::from(w),u32::from(h)))},
                    b"VP8L"=>{if body.len()<5||body[0]!=0x2f{return Err("E_TYPE: actual lossless WebP header".into());}let word=le32(body,1)?;Some((1+(word&0x3fff),1+((word>>14)&0x3fff)))},
                    b"EXIF"=>{if exif.is_some(){return Err("E_CONFLICT: actual WebP orientation sources".into());}exif=Some(orientation(body,b,c)?);None},
                    b"ANIM"|b"ANMF"=>return Err("E_CAPABILITY: a scheduled frame cannot hide a separate WebP timeline".into()),
                    _=>None,
                };
                if let Some(size)=dimensions{if actual.is_some_and(|previous|previous!=size){return Err("E_CONFLICT: actual WebP coded/canvas extent".into());}actual=Some(size);}
            }
        },
        _=>return Err("E_CAPABILITY: actual admitted independent video image codec".into()),
    }
    let(width,height)=actual.filter(|(w,h)|*w>0&&*h>0).ok_or("E_TYPE: actual coded image dimensions")?;Ok((width,height,exif.unwrap_or(1)))
}

pub(crate) fn decode_image(raw:&[u8],format:image::ImageFormat,maximum_frame:usize,maximum_remaining:usize,expected:Option<(u32,u32)>,b:&mut Budget,c:&AtomicBool)->Result<RgbaImage>{
    let(width,height,orientation)=image_header(raw,format,b,c)?;
    if expected.is_some_and(|size|size!=(width,height)){return Err("E_INTEGRITY: coded picture differs from its actual container extent".into());}
    let pixels=usize::try_from(u64::from(width).checked_mul(u64::from(height)).ok_or("E_LIMIT: image pixels")?)?;
    if pixels>maximum_frame||pixels>maximum_remaining{return Err("E_BUDGET: actual decoded frame pixels".into());}
    let storage=amount(pixels,64)?.checked_add(amount(raw.len(),4)?).and_then(|n|n.checked_add(131072)).ok_or("E_LIMIT: actual generic image decoder scratch")?;
    b.reserve(storage as u64)?;b.charge((pixels as u64).checked_mul(512).and_then(|n|n.checked_add((raw.len()as u64).checked_mul(16)?)).ok_or("E_LIMIT: actual image decoding work")?,c)?;
    let mut reader=image::ImageReader::with_format(CancelReader{inner:Cursor::new(raw),cancel:c},format);let mut limits=image::Limits::default();
    limits.max_image_width=Some(width);limits.max_image_height=Some(height);limits.max_alloc=Some(storage as u64);reader.limits(limits);
    let image=reader.decode()?.into_rgba8();b.charge(0,c)?;
    if image.dimensions()!=(width,height){return Err("E_INTEGRITY: codec output differs from admitted actual dimensions".into());}
    let image=if orientation==1{image}else{
        let(out_width,out_height)=if orientation>=5{(height,width)}else{(width,height)};let mut rotated=RgbaImage::new(out_width,out_height);
        for y in 0..height{b.charge(u64::from(width),c)?;for x in 0..width{let(target_x,target_y)=match orientation{
            2=>(width-1-x,y),3=>(width-1-x,height-1-y),4=>(x,height-1-y),5=>(y,x),6=>(height-1-y,x),7=>(height-1-y,width-1-x),8=>(y,width-1-x),_=>unreachable!()};
            rotated.put_pixel(target_x,target_y,*image.get_pixel(x,y));}}
        rotated
    };
    b.release((storage-amount(pixels,4)?)as u64);Ok(image)
}

// PNG conditioning is a separate bounded scanline route. Unlike the
// general frame decoder above it never allocates the decoded source canvas.
// The requested window is expressed in EXIF-oriented source coordinates.
#[path="owned_image_color.rs"]
pub(crate) mod image_color;
#[path="owned_png_conditioning.rs"]
mod png_conditioning;
pub(crate) use png_conditioning::{ImageByteSource,ProjectionGrid,decode_png_conditioning,decode_png_conditioning_source,decode_png_projection,decode_png_managed_projection,decode_png_precise_projection,decode_png_exact_tile,probe_png_extent,visit_ordered_png_codes,SliceSource};
#[path="owned_jpeg_conditioning.rs"]
mod jpeg_conditioning;
pub(crate) use jpeg_conditioning::{decode_jpeg_conditioning,decode_jpeg_conditioning_source,decode_jpeg_projection,decode_jpeg_managed_projection,decode_jpeg_exact_tile,probe_jpeg_extent,visit_ordered_jpeg_codes};
#[path="owned_webp_conditioning.rs"]
mod webp_conditioning;
pub(crate) use webp_conditioning::{decode_webp_conditioning,decode_webp_conditioning_source,decode_webp_projection,decode_webp_managed_projection,decode_webp_exact_tile,probe_webp_extent,visit_ordered_webp_codes};
#[path="owned_gif_conditioning.rs"]
mod gif_conditioning;
pub(crate) use gif_conditioning::{decode_gif_projection,decode_gif_exact_tile,probe_gif_extent};
#[path="owned_bmp_conditioning.rs"]
mod bmp_conditioning;
pub(crate) use bmp_conditioning::{decode_bmp_managed_projection,decode_bmp_exact_tile,probe_bmp_extent,slice_dimensions as bmp_slice_dimensions};
#[path="owned_tiff_conditioning.rs"]
pub(crate) mod tiff_conditioning;
pub(crate) use tiff_conditioning::{decode_tiff_projection,decode_tiff_exact_tile,probe_tiff_extent,visit_ordered_tiff_codes};
#[path="owned_video_animation_window.rs"]
mod animation_window;
#[path="owned_video_packet_window.rs"]
mod packet_window;
pub(crate) use packet_window::{decode_packet_window,visit_range_packet_raster_prefix};

fn schedule_json(raw:&[u8],limit:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    use serde::Deserialize;
    use crate::owned_json::StrictValue;
    let scratch=amount(raw.len(),2)?;b.reserve(scratch as u64)?;
    let available=b.max_bytes.saturating_sub(b.live_bytes).min(limit as u64);
    let limits=crate::operative::Limits{work:b.max_work.saturating_sub(b.work),read_bytes:raw.len()as u64,output_bytes:available,
        memory_bytes:available.checked_add(scratch as u64).ok_or("E_LIMIT: schedule parser grant")?,depth:128,branches:u64::MAX};
    let mut measure=crate::operative::Budget::new(limits,c);let extent=crate::operative::transactions::json_extent(raw,&mut measure);b.charge(measure.work,c)?;let extent=extent?;
    if extent>available{return Err("E_BUDGET: actual schedule tree".into());}b.reserve(extent)?;b.charge((raw.len()as u64).checked_mul(8).ok_or("E_LIMIT: actual schedule parse work")?,c)?;
    let mut parser=serde_json::Deserializer::from_reader(CancelReader{inner:Cursor::new(raw),cancel:c});let value=StrictValue::deserialize(&mut parser)?.0;parser.end()?;b.charge(0,c)?;
    let actual=crate::native_program::value_bytes(&value,available,0)?;if actual>extent{return Err("E_BUDGET: actual schedule tree exceeded admitted projection".into());}
    b.release(scratch as u64+extent-actual);Ok(value)
}
#[derive(Clone,Copy)]
struct Control{width:u32,height:u32,x:u32,y:u32,delay:Time,dispose:u8,blend:u8}
type FrameObserver<'a>=&'a mut dyn FnMut(usize,&RgbaImage,&mut Budget)->Result<()>;
fn apng(bytes:&[u8],program:&Value,b:&mut Budget,c:&AtomicBool,mut observer:Option<FrameObserver<'_>>)->Result<(Vec<RgbaImage>,Vec<(Time,Option<Time>)>,Value,usize)>{
    let maximum=required(program,"maximumFrames")?;
    let maximum_pixels=required(program,"maximumPixels")?;
    let maximum_frame=required(program,"maximumFramePixels")?;
    let metadata_limit=required(program,"maximumMetadataBytes")?;
    let encoded_limit=required(program,"maximumEncodedFrameBytes")?;
    let mut at=8usize;
    let mut header=None::<[u8;13]>;
    let mut canvas=None::<RgbaImage>;
    let mut global=Vec::<([u8;4],&[u8])>::new();
    let mut frames=Vec::<RgbaImage>::new();
    let mut controls=Vec::<Control>::new();
    let mut current=None::<Control>;
    let mut data=Vec::<&[u8]>::new();
    let(mut expected_sequence,mut declared,mut plays,mut ended)=(0u32,None::<usize>,0u32,false);
    let(mut idat,mut idat_closed,mut default_excluded)=(false,false,false);
    let mut source_orientation=None;
    let mut metadata_used=8192usize;
    if metadata_used>metadata_limit{return Err("E_BUDGET: actual APNG metadata grant".into());}
    b.reserve(metadata_used as u64)?;
    let retain_frames=observer.is_none();
    let mut finish=|control:Control,data:&mut Vec<&[u8]>,canvas:&mut RgbaImage,header:&[u8;13],
        global:&Vec<([u8;4],&[u8])>,frames:&mut Vec<RgbaImage>,controls:&mut Vec<Control>,orientation:u16,b:&mut Budget|->Result<()>{
        if data.is_empty()||controls.len()>=maximum{return Err("E_TYPE: actual APNG frame data/count".into());}
        let pixels=usize::try_from(u64::from(canvas.width())*u64::from(canvas.height()))?;
        if controls.len().checked_add(1).and_then(|n|n.checked_mul(pixels)).is_none_or(|value|value>maximum_pixels){
            return Err("E_BUDGET: complete APNG canvas pixels".into());
        }
        if control.width==0||control.height==0||control.x.checked_add(control.width).is_none_or(|n|n>canvas.width())
            ||control.y.checked_add(control.height).is_none_or(|n|n>canvas.height())||control.dispose>2||control.blend>1{
            return Err("E_TYPE: actual APNG frame rectangle/control".into());
        }
        let mut encoded_size=45usize; // signature, IHDR and IEND
        for (_,value) in global{encoded_size=encoded_size.checked_add(value.len().checked_add(12).ok_or("E_LIMIT: APNG ancillary chunk")?).ok_or("E_LIMIT: reconstructed APNG frame")?;}
        for value in data.iter(){encoded_size=encoded_size.checked_add(value.len().checked_add(12).ok_or("E_LIMIT: APNG data chunk")?).ok_or("E_LIMIT: reconstructed APNG frame")?;}
        if encoded_size>encoded_limit{return Err("E_BUDGET: complete reconstructed APNG encoded frame".into());}
        b.reserve(encoded_size as u64)?;
        let mut encoded=Vec::with_capacity(encoded_size);encoded.extend_from_slice(b"\x89PNG\r\n\x1a\n");
        let mut ihdr=*header;ihdr[..4].copy_from_slice(&control.width.to_be_bytes());ihdr[4..8].copy_from_slice(&control.height.to_be_bytes());
        png_chunk(&mut encoded,b"IHDR",&ihdr,b,c)?;
        for(kind,value)in global{png_chunk(&mut encoded,kind,value,b,c)?;}
        for value in data.iter(){png_chunk(&mut encoded,b"IDAT",value,b,c)?;}
        png_chunk(&mut encoded,b"IEND",&[],b,c)?;
        let image=decode_image(&encoded,image::ImageFormat::Png,maximum_frame,maximum_frame,Some((control.width,control.height)),b,c)?;
        let canvas_bytes=amount(pixels,4)?;
        let previous=if control.dispose==2{b.reserve(canvas_bytes as u64)?;Some(canvas.clone())}else{None};
        for y in 0..control.height{
            b.charge(u64::from(control.width).checked_mul(16).ok_or("E_LIMIT: APNG compositing work")?,c)?;
            for x in 0..control.width{
                let source=image.get_pixel(x,y).0;
                let target=canvas.get_pixel_mut(control.x+x,control.y+y);
                if control.blend==0{target.0=source;}
                else{
                    let sa=u32::from(source[3]);let da=u32::from(target[3]);let alpha=sa*255+da*(255-sa);
                    for channel in 0..3{target[channel]=if alpha==0{0}else{
                        ((u32::from(source[channel])*sa*255+u32::from(target[channel])*da*(255-sa)+alpha/2)/alpha)as u8
                    };}
                    target[3]=((alpha+127)/255)as u8;
                }
            }
        }
        reserve_items(controls,1,b)?;
        if let Some(visit)=observer.as_mut().filter(|_|orientation==1){
            visit(controls.len(),canvas,b)?;
        }else{
        b.reserve(canvas_bytes as u64)?;
        let frame=if orientation==1{canvas.clone()}else{
            let(width,height)=canvas.dimensions();let(w,h)=if orientation>=5{(height,width)}else{(width,height)};
            let mut display=RgbaImage::new(w,h);
            for y in 0..height{b.charge(u64::from(width),c)?;for x in 0..width{
                let(tx,ty)=match orientation{2=>(width-1-x,y),3=>(width-1-x,height-1-y),4=>(x,height-1-y),5=>(y,x),
                    6=>(height-1-y,x),7=>(height-1-y,width-1-x),8=>(y,width-1-x),_=>unreachable!()};
                display.put_pixel(tx,ty,*canvas.get_pixel(x,y));
            }}display
        };
        if let Some(visit)=observer.as_mut(){
            visit(controls.len(),&frame,b)?;
            drop(frame);b.release(canvas_bytes as u64);
        }else{
            reserve_items(frames,1,b)?;frames.push(frame);
        }
        }
        controls.push(control);
        if control.dispose==1{
            for y in 0..control.height{b.charge(u64::from(control.width),c)?;for x in 0..control.width{
                canvas.put_pixel(control.x+x,control.y+y,image::Rgba([0,0,0,0]));
            }}
        }else if let Some(previous)=previous{*canvas=previous;b.release(canvas_bytes as u64);}
        let image_bytes=amount(usize::try_from(u64::from(image.width())*u64::from(image.height()))?,4)?;
        drop(image);drop(encoded);data.clear();b.release(image_bytes as u64+encoded_size as u64);Ok(())
    };
    while at<bytes.len(){
        b.charge(1,c)?;
        let length=usize::try_from(be32(bytes,at)?)?;
        let kind:[u8;4]=span(bytes,at.checked_add(4).ok_or("E_LIMIT: APNG chunk type")?,4)?.try_into()?;
        let body_start=at.checked_add(8).ok_or("E_LIMIT: APNG chunk body")?;
        let end=body_start.checked_add(length).ok_or("E_LIMIT: APNG chunk payload")?;
        let body=span(bytes,body_start,length)?;
        if checksum(&kind,body,b,c)?!=be32(bytes,end)?{return Err("E_INTEGRITY: actual PNG/APNG chunk checksum".into());}
        at=end.checked_add(4).ok_or("E_LIMIT: PNG source offset")?;
        if header.is_none()&&kind!=*b"IHDR"{return Err("E_TYPE: actual APNG begins with its image header".into());}
        if idat&&kind!=*b"IDAT"{idat_closed=true;}
        match &kind{
            b"IHDR"=>{
                if header.is_some()||body.len()!=13||body_start!=16{return Err("E_TYPE: actual PNG header".into());}
                let width=be32(body,0)?;let height=be32(body,4)?;
                let pixels=usize::try_from(u64::from(width)*u64::from(height))?;
                if pixels==0||pixels>maximum_frame||pixels>maximum_pixels{return Err("E_BUDGET: actual APNG canvas extent".into());}
                b.reserve(amount(pixels,4)?as u64)?;canvas=Some(RgbaImage::new(width,height));header=Some(body.try_into()?);
            },
            b"acTL"=>{
                if declared.is_some()||idat||body.len()!=8{return Err("E_TYPE: actual APNG animation control".into());}
                let count=usize::try_from(be32(body,0)?)?;
                if count==0||count>maximum{return Err("E_BUDGET: actual APNG declared frames".into());}
                let canvas=canvas.as_ref().ok_or("E_TYPE: actual APNG canvas")?;
                let pixels=usize::try_from(u64::from(canvas.width())*u64::from(canvas.height()))?;
                if count.checked_mul(pixels).is_none_or(|n|n>maximum_pixels){return Err("E_BUDGET: complete actual APNG pixel extent".into());}
                let collection_bytes=amount(count,std::mem::size_of::<RgbaImage>()+std::mem::size_of::<Control>())?;
                metadata_used=metadata_used.checked_add(collection_bytes).filter(|n|*n<=metadata_limit).ok_or("E_BUDGET: actual APNG frame metadata")?;
                if retain_frames{reserve_items(&mut frames,count,b)?;}reserve_items(&mut controls,count,b)?;
                declared=Some(count);plays=be32(body,4)?;
            },
            b"fcTL"=>{
                if declared.is_none()||body.len()!=26||be32(body,0)?!=expected_sequence{return Err("E_TYPE: actual APNG frame sequence".into());}
                expected_sequence=expected_sequence.checked_add(1).ok_or("E_LIMIT: APNG sequence")?;
                if let Some(control)=current{
                    finish(control,&mut data,canvas.as_mut().ok_or("E_TYPE: APNG canvas")?,header.as_ref().ok_or("E_TYPE: APNG header")?,
                        &global,&mut frames,&mut controls,source_orientation.unwrap_or(1),b)?;
                }else{default_excluded=idat;}
                if controls.len()>=declared.ok_or("E_TYPE: APNG declared schedule")?{return Err("E_TYPE: excess actual APNG frame controls".into());}
                let numerator=u16::from_be_bytes(body[20..22].try_into()?);let denominator=u16::from_be_bytes(body[22..24].try_into()?);
                current=Some(Control{width:be32(body,4)?,height:be32(body,8)?,x:be32(body,12)?,y:be32(body,16)?,
                    delay:Time::new(i128::from(numerator),u128::from(if denominator==0{100}else{denominator}))?,dispose:body[24],blend:body[25]});
            },
            b"IDAT"=>{
                if idat_closed{return Err("E_TYPE: actual contiguous PNG default-image data".into());}idat=true;
                if let Some(control)=current{
                    let canvas=canvas.as_ref().ok_or("E_TYPE: actual APNG source canvas")?;
                    if !controls.is_empty()||control.x!=0||control.y!=0||(control.width,control.height)!=canvas.dimensions(){
                        return Err("E_TYPE: actual APNG default frame covers its PNG canvas".into());
                    }
                    if data.len()==data.capacity(){metadata_used=metadata_used.checked_add(std::mem::size_of::<&[u8]>()).filter(|n|*n<=metadata_limit).ok_or("E_BUDGET: APNG data fragments")?;}
                    reserve_items(&mut data,1,b)?;data.push(body);
                }
            },
            b"fdAT"=>{
                // Completed frame controls, not retained pixel buffers, determine
                // sequence position. Streaming observers deliberately retain no frames.
                if !idat||current.is_none()||body.len()<4||be32(body,0)?!=expected_sequence||controls.is_empty()&&!default_excluded{
                    return Err("E_TYPE: actual APNG data sequence".into());
                }
                expected_sequence=expected_sequence.checked_add(1).ok_or("E_LIMIT: APNG sequence")?;
                if data.len()==data.capacity(){metadata_used=metadata_used.checked_add(std::mem::size_of::<&[u8]>()).filter(|n|*n<=metadata_limit).ok_or("E_BUDGET: APNG data fragments")?;}
                reserve_items(&mut data,1,b)?;data.push(&body[4..]);
            },
            b"IEND"=>{
                if !body.is_empty(){return Err("E_TYPE: PNG terminal chunk".into());}
                if let Some(control)=current{
                    finish(control,&mut data,canvas.as_mut().ok_or("E_TYPE: APNG canvas")?,header.as_ref().ok_or("E_TYPE: APNG header")?,
                        &global,&mut frames,&mut controls,source_orientation.unwrap_or(1),b)?;
                }
                ended=true;break;
            },
            b"eXIf"=>{
                if idat||source_orientation.is_some(){return Err("E_TYPE: actual animation orientation must precede its frames".into());}
                source_orientation=Some(orientation(body,b,c)?);
            },
            _=>{
                if !idat&&(kind[0]&32!=0||kind==*b"PLTE"){
                    // Only decoding-relevant fields enter each reconstructed
                    // frame. The complete original resource retains all other
                    // source annotations without making them model inputs.
                    if matches!(&kind,b"PLTE"|b"tRNS"|b"cHRM"|b"gAMA"|b"iCCP"|b"sRGB"|b"sBIT"){
                        metadata_used=metadata_used.checked_add(std::mem::size_of::<([u8;4],&[u8])>()).filter(|n|*n<=metadata_limit).ok_or("E_BUDGET: APNG global metadata")?;
                        reserve_items(&mut global,1,b)?;global.push((kind,body));
                    }
                }else if kind[0]&32==0{return Err("E_CAPABILITY: unknown or misplaced critical PNG chunk".into());}
            }
        }
    }
    if !ended||at!=bytes.len()||declared!=Some(controls.len()){return Err("E_TRUNCATED: complete APNG frame schedule".into());}
    let canvas=canvas.ok_or("E_TYPE: APNG canvas")?;
    let(width,height)=canvas.dimensions();let pixels=usize::try_from(u64::from(width)*u64::from(height))?;
    let total=pixels.checked_mul(controls.len()).ok_or("E_LIMIT: APNG total pixels")?;
    drop(canvas);b.release(amount(pixels,4)?as u64);
    let mut time=Time::new(0,1)?;let mut clocks=vector(controls.len(),b)?;
    for control in &controls{b.charge(1,c)?;clocks.push((time,Some(control.delay)));time=time.add(control.delay)?;}
    let allocations=held(&controls)?.checked_add(held(&global)?).and_then(|n|n.checked_add(held(&data).ok()?)).ok_or("E_LIMIT: APNG metadata release")?;
    drop(controls);drop(global);drop(data);b.release(allocations);
    Ok((frames,clocks,json!({"container":"apng","codec":"png","plays":plays,"sourceCanvas":[width,height],"sourceOrientation":source_orientation,
        "orientationApplied":source_orientation.is_some_and(|value|value!=1),"defaultImageExcludedFromTimeline":default_excluded,
        "pixelSpace":"source-codec-raster-with-explicit-orientation","colorProfiles":"retained-in-original-resource; no colorimetric calibration asserted",
        "zeroDelayMeaning":"source-declared-as-fast-as-possible"}),total))
}
fn ugoira(bytes:&[u8],inputs:&Value,program:&Value,b:&mut Budget,c:&AtomicBool,mut observer:Option<FrameObserver<'_>>)->Result<(Vec<RgbaImage>,Vec<(Time,Option<Time>)>,Value,usize)>{
    let maximum=required(program,"maximumFrames")?;
    let maximum_frame=required(program,"maximumFramePixels")?;
    let maximum_pixels=required(program,"maximumPixels")?;
    let metadata_limit=required(program,"maximumMetadataBytes")?;
    let encoded_limit=required(program,"maximumEncodedFrameBytes")?;
    let index=zip_preflight(bytes,maximum.checked_add(1).ok_or("E_LIMIT: Ugoira entries")?,metadata_limit,encoded_limit.max(metadata_limit),b,c)?;
    let mut archive=zip::ZipArchive::new(CancelReader{inner:Cursor::new(bytes),cancel:c})?;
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
    let mut frames=vector::<RgbaImage>(if observer.is_some(){0}else{rows.len()},b)?;
    let mut dimensions=None;
    let mut clocks=vector(rows.len(),b)?;
    let mut total=0usize;let mut time=Time::new(0,1)?;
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
        let image=decode_image(&raw,format,maximum_frame,maximum_pixels.saturating_sub(total),None,b,c)?;
        if dimensions.is_some_and(|first|first!=image.dimensions()){
            return Err("E_CAPABILITY: changing Ugoira display extent needs independent native segments".into());
        }
        let pixels=usize::try_from(u64::from(image.width())*u64::from(image.height()))?;
        total=total.checked_add(pixels).filter(|n|*n<=maximum_pixels).ok_or("E_BUDGET: complete actual Ugoira pixels")?;
        dimensions=Some(image.dimensions());
        if let Some(visit)=observer.as_mut(){
            visit(clocks.len(),&image,b)?;
            drop(image);b.release(u64::try_from(amount(pixels,4)?)?);
        }else{frames.push(image);}
        clocks.push((time,Some(duration)));time=time.add(duration)?;
        let allocation=raw.capacity();drop(raw);b.release(allocation as u64);
    }
    drop(archive);drop(seen);b.release(index+seen_memory as u64);
    b.reserve(8192)?;
    Ok((frames,clocks,json!({"container":"ugoira","codec":"independent-images","schedule":schedule,
        "pixelSpace":"source-codec-raster-with-explicit-orientation","sourceOrientationsApplied":true,
        "colorProfiles":"retained-in-original-resource; no colorimetric calibration asserted",
        "zeroDelayMeaning":"source-declared-as-fast-as-possible"}),total))
}
// Native GIF87a/89a acquisition. The decoder preserves actual frame timing,
// color tables, interlace and disposal; it never invents an FPS.
#[derive(Clone,Copy,Default)]
struct GifControl{delay:u16,disposal:u8,transparent:Option<u8>}
struct GifSource<'a>{bytes:&'a[u8],at:usize}
impl<'a> GifSource<'a>{
    fn take(&mut self,n:usize)->Result<&'a[u8]>{
        let data=span(self.bytes,self.at,n)?;
        self.at=self.at.checked_add(n).ok_or("E_LIMIT: GIF source offset")?;Ok(data)
    }
    fn byte(&mut self)->Result<u8>{Ok(self.take(1)?[0])}
    fn sub_blocks(&mut self,maximum:usize,retain:bool,b:&mut Budget,c:&AtomicBool)->Result<Vec<u8>>{
        let mut out=Vec::new();let mut total=0usize;
        loop{
            let n=usize::from(self.byte()?);if n==0{break;}
            total=total.checked_add(n).filter(|n|*n<=maximum).ok_or("E_BUDGET: GIF sub-block extent")?;
            b.charge(n as u64+1,c)?;let block=self.take(n)?;
            if retain{
                let needed=out.len().checked_add(n).ok_or("E_LIMIT: GIF sub-block extent")?;
                if needed>out.capacity(){
                    let new=needed.max(out.capacity().saturating_mul(2)).min(maximum);
                    let old=out.capacity();b.reserve(new as u64)?;
                    out.try_reserve_exact(new-out.len())?;b.release(old as u64);
                }
                out.extend_from_slice(block);
            }
        }Ok(out)
    }
}
fn gif_palette<'a>(source:&mut GifSource<'a>,packed:u8,b:&mut Budget,c:&AtomicBool)->Result<Option<&'a[u8]>>{
    if packed&0x80==0{return Ok(None);}
    let entries=1usize<<(usize::from(packed&7)+1);
    let extent=amount(entries,3)?;b.charge(extent as u64,c)?;Ok(Some(source.take(extent)?))
}
fn gif_color(palette:&[u8],index:u8)->Result<image::Rgba<u8>>{
    let start=usize::from(index)*3;let color=palette.get(start..start+3).ok_or("E_MEDIA: GIF color index outside actual palette")?;
    Ok(image::Rgba([color[0],color[1],color[2],255]))
}
fn gif_lzw(compressed:&[u8],minimum:u8,pixels:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<u8>>{
    if !(2..=8).contains(&minimum)||compressed.is_empty(){return Err("E_MEDIA: GIF LZW code size".into());}
    let clear=1usize<<minimum;let stop=clear+1;let mut next=stop+1;
    let mut width=usize::from(minimum)+1;let mut bit=0usize;
    let mut previous=None::<usize>;let mut initialized=false;let mut ended=false;
    // Fixed 4096-entry dictionary: one prefix and octet per entry, never
    // expand an unbounded allocation for a compressed phrase.
    let scratch=4096usize*4;b.reserve(scratch as u64)?;
    let mut prefix=[0u16;4096];let mut suffix=[0u8;4096];let mut stack=[0u8;4096];
    let mut output=vector::<u8>(pixels,b)?;
    let extent=compressed.len().checked_mul(8).ok_or("E_LIMIT: GIF LZW bit extent")?;
    while bit.checked_add(width).is_some_and(|end|end<=extent){
        b.charge(1,c)?;let mut code=0usize;
        for shift in 0..width{let at=bit+shift;code|=usize::from((compressed[at/8]>>(at%8))&1)<<shift;}
        bit+=width;
        if code==clear{next=stop+1;width=usize::from(minimum)+1;previous=None;initialized=true;continue;}
        if !initialized{return Err("E_MEDIA: GIF LZW initial clear is missing".into());}
        if code==stop{ended=true;break;}
        let special=code==next;
        if code>next||code>=4096||special&&previous.is_none(){return Err("E_MEDIA: invalid GIF LZW dictionary reference".into());}
        let mut current=if special{previous.ok_or("E_MEDIA: GIF LZW previous code")?}else{code};
        let mut length=0usize;
        while current>=clear{
            b.charge(1,c)?;
            if current<=stop||current>=next||length>=stack.len()-1{return Err("E_MEDIA: GIF LZW dictionary chain".into());}
            stack[length]=suffix[current];length+=1;
            let parent=usize::from(prefix[current]);
            if parent>=current{return Err("E_MEDIA: cyclic GIF LZW dictionary".into());}
            current=parent;
        }
        let first=u8::try_from(current)?;stack[length]=first;length+=1;
        let emitted=length+usize::from(special);
        if output.len().checked_add(emitted).is_none_or(|n|n>pixels){return Err("E_INTEGRITY: GIF raster exceeds descriptor extent".into());}
        b.charge(emitted as u64,c)?;
        output.extend(stack[..length].iter().rev().copied());if special{output.push(first);}
        if let Some(old)=previous{
            if next<4096{prefix[next]=u16::try_from(old)?;suffix[next]=first;next+=1;
                if next==(1usize<<width)&&width<12{width+=1;}
            }
        }
        previous=Some(code);
    }
    if !ended||output.len()!=pixels{return Err("E_TRUNCATED: complete GIF LZW raster/end code".into());}
    b.release(scratch as u64);Ok(output)
}
fn gif(bytes:&[u8],program:&Value,b:&mut Budget,c:&AtomicBool,mut observer:Option<FrameObserver<'_>>)->Result<(Vec<RgbaImage>,Vec<(Time,Option<Time>)>,Value,usize)>{
    let maximum=required(program,"maximumFrames")?;let maximum_pixels=required(program,"maximumPixels")?;
    let maximum_frame=required(program,"maximumFramePixels")?;let metadata_limit=required(program,"maximumMetadataBytes")?;
    let encoded_limit=required(program,"maximumEncodedFrameBytes")?;
    let mut source=GifSource{bytes,at:0};let signature=source.take(6)?;
    if signature!=b"GIF87a"&&signature!=b"GIF89a"{return Err("E_MEDIA: GIF signature".into());}
    let descriptor=source.take(7)?;
    let width=u32::from(le16(descriptor,0)?);let height=u32::from(le16(descriptor,2)?);
    let pixels=usize::try_from(u64::from(width)*u64::from(height))?;
    if pixels==0||pixels>maximum_frame||pixels>maximum_pixels{return Err("E_BUDGET: GIF logical canvas".into());}
    let global=gif_palette(&mut source,descriptor[4],b,c)?;
    let background=descriptor[5];
    let opaque_background=global.map(|palette|gif_color(palette,background)).transpose()?;
    let transparent=image::Rgba([0,0,0,0]);
    let canvas_bytes=amount(pixels,4)?;b.reserve(canvas_bytes as u64)?;
    let mut canvas=RgbaImage::new(width,height);
    let mut images=Vec::<RgbaImage>::new();let mut clocks=Vec::new();let mut controls=Vec::<Value>::new();
    let mut time=Time::new(0,1)?;let mut pending=None::<GifControl>;let mut loop_count=None::<u16>;
    let mut metadata_used=4096usize;let mut ended=false;
    if metadata_used>metadata_limit{return Err("E_BUDGET: GIF metadata".into());}b.reserve(metadata_used as u64)?;
    while source.at<bytes.len(){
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
                    pending=Some(GifControl{delay:le16(control,1)?,disposal,transparent:if control[0]&1!=0{Some(control[3])}else{None}});
                }else if label==0xff{
                    if source.byte()?!=11{return Err("E_MEDIA: GIF application identifier extent".into());}
                    let app=source.take(11)?;let is_loop=app==b"NETSCAPE2.0"||app==b"ANIMEXTS1.0";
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
                let index=clocks.len();
                if index>=maximum||index.checked_add(1).and_then(|n|n.checked_mul(pixels)).is_none_or(|n|n>maximum_pixels){
                    return Err("E_BUDGET: complete GIF canvas frames".into());
                }
                let image=source.take(9)?;
                let x=u32::from(le16(image,0)?);let y=u32::from(le16(image,2)?);
                let w=u32::from(le16(image,4)?);let h=u32::from(le16(image,6)?);let packed=image[8];
                if w==0||h==0||x.checked_add(w).is_none_or(|n|n>width)||y.checked_add(h).is_none_or(|n|n>height)||packed&0x18!=0{
                    return Err("E_MEDIA: GIF actual raster rectangle or reserved bits".into());
                }
                let palette=gif_palette(&mut source,packed,b,c)?.or(global).ok_or("E_MEDIA: GIF raster lacks actual color table")?;
                let control=pending.take().unwrap_or_default();
                if let Some(index)=control.transparent{gif_color(palette,index)?;}
                let minimum=source.byte()?;let compressed=source.sub_blocks(encoded_limit,true,b,c)?;
                let raster_pixels=usize::try_from(u64::from(w)*u64::from(h))?;
                let indices=gif_lzw(&compressed,minimum,raster_pixels,b,c)?;
                let allocation=compressed.capacity();drop(compressed);b.release(allocation as u64);
                if index==0{
                    let fill=if control.transparent.is_some(){transparent}else{opaque_background.unwrap_or(transparent)};
                    b.charge(pixels as u64,c)?;for pixel in canvas.pixels_mut(){*pixel=fill;}
                }
                let previous=if control.disposal==3{b.reserve(canvas_bytes as u64)?;Some(canvas.clone())}else{None};
                let interlaced=packed&0x40!=0;
                let passes:&[(u32,u32)]=if interlaced{&[(0,8),(4,8),(2,4),(1,2)]}else{&[(0,1)]};
                let mut position=0usize;
                for &(start,step) in passes{
                    for row in (start..h).step_by(step as usize){
                        b.charge(u64::from(w)*4,c)?;
                        for column in 0..w{
                            let index=indices[position];position+=1;
                            if control.transparent!=Some(index){canvas.put_pixel(x+column,y+row,gif_color(palette,index)?);}
                        }
                    }
                }
                if position!=raster_pixels{return Err("E_INTEGRITY: GIF interlace coverage".into());}
                let capacity=indices.capacity();drop(indices);b.release(capacity as u64);
                reserve_items(&mut clocks,1,b)?;reserve_items(&mut controls,1,b)?;
                metadata_used=metadata_used.checked_add(1024).filter(|n|*n<=metadata_limit).ok_or("E_BUDGET: GIF frame metadata")?;
                b.reserve(1024)?;
                if let Some(observe)=observer.as_mut(){observe(index,&canvas,b)?;}
                else{
                    reserve_items(&mut images,1,b)?;
                    b.reserve(canvas_bytes as u64)?;
                    images.push(canvas.clone());
                }
                let delay=Time::new(i128::from(control.delay),100)?;
                clocks.push((time,Some(delay)));time=time.add(delay)?;
                controls.push(json!({"rectangle":[x,y,w,h],"delayCentiseconds":control.delay,"disposal":control.disposal,
                    "transparentIndex":control.transparent,"interlaced":interlaced,"localPalette":packed&0x80!=0}));
                if control.disposal==2{
                    let fill=if control.transparent.is_some(){transparent}else{opaque_background.unwrap_or(transparent)};
                    for row in y..y+h{b.charge(u64::from(w),c)?;for column in x..x+w{canvas.put_pixel(column,row,fill);}}
                }else if let Some(previous)=previous{canvas=previous;b.release(canvas_bytes as u64);}
            }
            _=>return Err("E_MEDIA: invalid GIF block introducer".into()),
        }
    }
    if !ended||source.at!=bytes.len()||pending.is_some()||clocks.is_empty(){
        return Err("E_TRUNCATED: complete GIF rendering blocks and trailer".into());
    }
    let total=pixels.checked_mul(clocks.len()).ok_or("E_LIMIT: complete GIF pixel extent")?;
    drop(canvas);b.release(canvas_bytes as u64);
    Ok((images,clocks,json!({"container":"gif","codec":"gif-lzw","sourceVersion":std::str::from_utf8(signature)?,
        "sourceCanvas":[width,height],"backgroundIndex":background,"pixelAspectByte":descriptor[6],
        "loopRepeatCount":loop_count,"frameControls":controls,"zeroDelayMeaning":"source-declared; playback may apply a display policy",
        "backgroundPolicy":"transparent-if-frame-declares-transparency-otherwise-global-background",
        "originalResourcePreserved":true,"colorProfiles":"original-resource-retained; no colorimetric calibration asserted"}),total))
}

fn finish(images:Vec<RgbaImage>,clocks:Vec<(Time,Option<Time>)>,metadata:Value,total:usize,bytes:&[u8],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    finish_channels(images,clocks,metadata,total,bytes,4,b,c)
}
fn finish_channels(images:Vec<RgbaImage>,clocks:Vec<(Time,Option<Time>)>,metadata:Value,total:usize,bytes:&[u8],
    channels:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if !matches!(channels,3|4){return Err("E_TYPE: actual native retained video channel selection".into());}
    if images.is_empty()||images.len()!=clocks.len(){return Err("E_MEDIA: actual source has no complete displayed frame clock".into());}
    let zero_allowed=metadata["container"]=="apng"||metadata["container"]=="ugoira"||metadata["container"]=="gif";
    let vp8=metadata["codec"]=="vp8";
    let(width,height)=images[0].dimensions();let frame_count=images.len();
    let expected=usize::try_from(u64::from(width)*u64::from(height))?.checked_mul(frame_count).ok_or("E_LIMIT: actual decoded frame total")?;
    if total!=expected||images.iter().any(|frame|frame.dimensions()!=(width,height)){return Err("E_INTEGRITY: actual complete video pixel coverage".into());}
    let count=amount(total,channels)?;
    // Admit the actual scalar tree, rational maps and final records before
    // constructing them. Original images remain live until projection ends.
    let projection=amount(count,64)?.checked_add(amount(frame_count,8192)?).and_then(|n|n.checked_add(32768)).ok_or("E_LIMIT: actual video projection")?;
    b.reserve(projection as u64)?;
    let mut durations=vector::<Value>(frame_count,b)?;
    let mut positions=vector::<Value>(frame_count,b)?;
    let mut declared=vector::<Value>(frame_count,b)?;
    for(index,(time,duration))in clocks.iter().copied().enumerate(){
        b.charge(1,c)?;
        let actual=if index+1<clocks.len(){
            let next=clocks[index+1].0.sub(time)?;
            if next.n<0||next.n==0&&!zero_allowed{return Err("E_CLOCK: source presentation order".into());}next
        }else{duration.ok_or("E_CLOCK: final source frame has no actual declared duration")?};
        if actual.n<0||actual.n==0&&!zero_allowed{return Err("E_CLOCK: source frame duration".into());}
        positions.push(time.value()?);durations.push(actual.value()?);
        declared.push(duration.map(|value|value.value()).transpose()?.unwrap_or(Value::Null));
    }
    let mut values=Vec::with_capacity(count);
    for channel in 0..channels{
        for image in &images{
            for row in image.as_raw().chunks(65536){
                b.charge((row.len()/4)as u64,c)?;
                for pixel in row.chunks_exact(4){let sample=f32::from(pixel[channel])/127.5-1.0;values.push(json!(sample));}
            }
        }
    }
    let images_allocation=held(&images)?;let clocks_allocation=held(&clocks)?;
    drop(images);drop(clocks);
    b.release((amount(total,4)?as u64).checked_add(images_allocation).and_then(|n|n.checked_add(clocks_allocation)).ok_or("E_LIMIT: actual video input release")?);
    let source_sha256=sha256(bytes,b,c)?;
    let mut tensor=json!({"shape":[1,channels,frame_count,height,width],"values":null,"dtype":"f32"});
    tensor["values"]=Value::Array(values);
    let mut native=json!({"source":null,"width":width,"height":height,"frameCount":frame_count,"declaredDurations":null,
        "pixelRepresentation":if channels==4{"straight-alpha-rgba8-derived-from-actual-codec"}else{"rgb8-window-derived-from-actual-codec"},
        "conversion":if vp8{"codec-yuv420-bt601-limited-to-rgba8"}else{"source-codec-raster-with-explicit-orientation"},
        "originalResourcePreserved":true,"canonicalRepresentationReplaced":false});
    native["source"]=metadata;native["declaredDurations"]=Value::Array(declared);
    let mut result=json!({"frames":null,"positions":null,"durations":null,"sourceSha256":source_sha256,"native":null});
    result["frames"]=tensor;result["positions"]=Value::Array(positions);result["durations"]=Value::Array(durations);result["native"]=native;
    Ok(result)
}

fn observe_video_scope(b:&mut Budget,local:&Budget,baseline:u64,c:&AtomicBool)->Result<()>{
    b.peak_bytes=b.peak_bytes.max(baseline.checked_add(local.peak_bytes).ok_or("E_LIMIT: actual scoped video allocation peak")?);
    let total=b.work.checked_add(local.work).filter(|v|*v<=b.max_work).ok_or("E_LIMIT: actual scoped video work")?;
    b.work=total;
    // Cancellation denies new work, not the receipt for work already
    // consumed by a parser or native decoder.
    b.charge(0,c)
}
fn packet_index(bytes:&[u8],inputs:&Value,program:&Value,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<(Vec<Packet>,Value)>{
    let cap=(required(program,"maximumMetadataBytes")?as u64).min(b.max_bytes.saturating_sub(b.live_bytes));
    let before=b.live_bytes;
    let mut local=Budget::new(cap,b.max_work.saturating_sub(b.work));
    let parsed=if bytes.starts_with(b"DKIF"){ivf_packets(bytes,maximum,&mut local,c)}
        else if bytes.starts_with(&[0x1a,0x45,0xdf,0xa3]){webm_packets(bytes,inputs,maximum,&mut local,c)}
        else{movie_packets(bytes,inputs,maximum,&mut local,c)};
    observe_video_scope(b,&local,before,c)?;
    let(packets,metadata)=parsed?;
    let retained=held(&packets)?.checked_add(crate::native_program::value_bytes(&metadata,cap,0)?).ok_or("E_LIMIT: actual retained packet index")?;
    if retained>cap{return Err("E_BUDGET: actual retained packet metadata".into());}
    b.reserve(retained)?;Ok((packets,metadata))
}

// Phase acquisition retains only the admitted pixel window while the
// actual packet index continues to establish the entire source clock.
fn phase_pixel_window(program:&Value,inputs:&Value)->Result<Option<std::ops::Range<usize>>>{
    let Some(policy)=program.get("phaseAcquisition")else{return Ok(None);};
    let begin=usize::try_from(inputs["alignment"]["startFrame"].as_u64().ok_or("E_CLOCK: actual phase source window start")?)?;
    let frames=required(policy,"windowFrames")?;
    let end=begin.checked_add(frames).ok_or("E_LIMIT: actual selected phase frame extent")?;
    Ok(Some(begin..end))
}
// VP8 interframes depend on the preceding keyframe and intervening
// reference packets, including invisible ones (RFC 6386 §§4–5, 9). The independently bound
// packet table still supplies exact timing outside that decode window.
/// The pinned decoder allocates four I420 frame slots and its macroblock
/// state on the independently padded coding dimensions, not the visible
/// plane rectangle returned to the producer. Keep the existing conservative
/// per-pixel factors, but charge them to the actual decode grid. The separate
/// signed presented-pixel limits still apply to the unpadded dimensions.
pub(crate) fn vp8_decode_budget(width:u32,height:u32)->Result<(u64,u64)>{
    if width==0||height==0||width>0x3fff||height>0x3fff{return Err("E_TYPE: actual VP8 coded extent".into());}
    let columns=u64::from(width).div_ceil(16);
    let rows=u64::from(height).div_ceil(16);
    let coded=columns.checked_mul(rows).and_then(|n|n.checked_mul(256)).ok_or("E_LIMIT: actual VP8 macroblock extent")?;
    let storage=coded.checked_mul(32).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: VP8 reference buffers")?;
    let work=coded.checked_mul(512).ok_or("E_LIMIT: VP8 padded frame work")?;
    Ok((storage,work))
}
fn vp8_tag(raw:&[u8],extent:(u32,u32))->Result<(bool,bool)>{
    vp8_tag_with_size(raw,raw.len(),extent)
}
#[derive(Clone,Copy,Debug,PartialEq,Eq)]
pub(crate) struct Vp8PacketHeader{pub key:bool,pub shown:bool,pub dimensions:Option<(u32,u32)>}
/// Identical header admission for signed packet windows and the ordinary
/// retained viewer. Only 3/10 uncompressed bytes are needed to prove the
/// actual frame type, dimensions and first partition's packet-bound extent.
pub(crate) fn vp8_packet_header(raw:&[u8],packet_size:usize)->Result<Vp8PacketHeader>{
    if raw.len()<3{return Err("E_TRUNCATED: actual VP8 frame tag".into());}
    let tag=u32::from_le_bytes([raw[0],raw[1],raw[2],0]);
    if ((tag>>1)&7)>3{return Err("E_CAPABILITY: actual VP8 bitstream version".into());}
    let key=tag&1==0;
    let shown=tag&0x10!=0;
    let dimensions=if key{
        if raw.len()<10||raw[3..6]!=[0x9d,1,0x2a]{return Err("E_MEDIA: actual VP8 keyframe header".into());}
        let width=u16::from_le_bytes(raw[6..8].try_into()?);let height=u16::from_le_bytes(raw[8..10].try_into()?);
        if width>>14!=0||height>>14!=0{return Err("E_CAPABILITY: authored VP8 display scale needs its actual transform".into());}
        Some((u32::from(width),u32::from(height)))
    }else{None};
    let header=if key{10usize}else{3};
    if header.checked_add(usize::try_from(tag>>5)?).is_none_or(|n|n>packet_size){
        return Err("E_TRUNCATED: actual tagged VP8 first partition".into());
    }
    Ok(Vp8PacketHeader{key,shown,dimensions})
}
fn vp8_tag_with_size(raw:&[u8],packet_size:usize,extent:(u32,u32))->Result<(bool,bool)>{
    let header=vp8_packet_header(raw,packet_size)?;
    if header.dimensions.is_some_and(|size|size!=extent){
        return Err("E_INTEGRITY: actual VP8 keyframe differs from its container picture extent".into());
    }
    Ok((header.key,header.shown))
}
fn vp8_phase_dependencies(packets:&[Packet],bytes:&[u8],selection:&std::ops::Range<usize>,extent:(u32,u32),
    maximum_encoded:usize,b:&mut Budget,c:&AtomicBool)->Result<std::ops::Range<usize>>{
    let mut displayed=0usize;let mut last_key=None;let mut first=None;let mut last=None;
    for (index,packet) in packets.iter().enumerate(){
        b.charge(128,c)?;
        if packet.size==0||packet.size>maximum_encoded{return Err("E_BUDGET: actual VP8 dependency packet extent".into());}
        let (key,shown)=vp8_tag(span(bytes,packet.start,packet.size)?,extent)?;
        if key{last_key=Some(index);}
        if last_key.is_none(){return Err("E_MEDIA: actual VP8 dependency history needs an initial keyframe".into());}
        if shown{
            if displayed==selection.start{first=last_key;}
            displayed=displayed.checked_add(1).ok_or("E_LIMIT: actual displayed VP8 packet count")?;
            if displayed==selection.end{last=Some(index+1);}
        }
    }
    if let (Some(first),Some(last))=(first,last){
        return Ok(first..last);
    }
    Err("E_CLOCK: actual VP8 dependency chain does not contain the full selected displayed window".into())
}

fn finish_phase_window(images:Vec<RgbaImage>,all_clocks:Vec<(Time,Option<Time>)>,metadata:Value,total:usize,bytes:&[u8],
    selection:std::ops::Range<usize>,channels:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let actual=all_clocks.get(selection.clone()).filter(|v|!v.is_empty()&&v.len()==images.len())
        .ok_or("E_CLOCK: actual source packet clock does not cover the selected phase pixels")?;
    let mut kept=vector(selection.len(),b)?;kept.extend_from_slice(actual);
    if let Some(next)=all_clocks.get(selection.end){
        let last=kept.last_mut().ok_or("E_CLOCK: actual selected phase final picture")?;
        last.1=Some(next.0.sub(last.0)?);
    }
    b.reserve(u64::try_from(amount(all_clocks.len(),3072)?)?)?;
    let mut positions=Vec::new();positions.try_reserve_exact(all_clocks.len())?;
    let mut durations=Vec::new();durations.try_reserve_exact(all_clocks.len())?;
    let mut declared=Vec::new();declared.try_reserve_exact(all_clocks.len())?;
    for (i,&(time,duration)) in all_clocks.iter().enumerate(){
        b.charge(64,c)?;
        let resulting_duration=match all_clocks.get(i+1){
            Some((next,_))=>next.sub(time)?,
            None=>duration.ok_or("E_CLOCK: original terminal packet requires a declared duration")?,
        };
        if resulting_duration.n<=0{return Err("E_CLOCK: complete native source presentation order and positive intervals".into());}
        positions.push(time.value()?);
        durations.push(resulting_duration.value()?);
        declared.push(duration.map(Time::value).transpose()?.unwrap_or(Value::Null));
    }
    let count=all_clocks.len();let clocks_storage=held(&all_clocks)?;
    drop(all_clocks);b.release(clocks_storage);
    let mut result=finish_channels(images,kept,metadata,total,bytes,channels,b,c)?;
    result["positions"]=Value::Array(positions);
    result["durations"]=Value::Array(durations);
    result["native"]["declaredDurations"]=Value::Array(declared);
    result["native"]["frameCount"]=json!(count);
    result["native"]["retainedPixelWindow"]=json!({"start":selection.start,"count":selection.len()});
    Ok(result)
}

pub(crate) type FrameVisitor<'a>=dyn FnMut(usize,&RgbaImage,&mut Budget)->Result<()>+'a;
struct StreamPrefix<'a>{
    selection:std::ops::Range<usize>,expected_frames:usize,delay:Time,visit:&'a mut FrameVisitor<'a>,
}
/// Decode each actual selected packet, retaining codec reference state but
/// transferring the displayed raster immediately to its caller. The sink
/// decides whether the frame survives; no complete timeline is required.
fn visit_packet_frames(
    program:&Value,source:&mut impl ImageByteSource,packets:Vec<Packet>,metadata:&mut Value,
    selection:Option<&std::ops::Range<usize>>,wanted:Option<&[usize]>,b:&mut Budget,c:&AtomicBool,
    mut observe:impl FnMut(RgbaImage,usize,&mut Budget,&AtomicBool)->Result<()>,
)->Result<(Vec<(Time,Option<Time>)>,usize,(u32,u32))>{
    let maximum_pixels=required(program,"maximumPixels")?;
    let maximum_frame=required(program,"maximumFramePixels")?;
    let encoded_limit=required(program,"maximumEncodedFrameBytes")?;
    let declared_width=u32::try_from(metadata["sampleExtent"][0].as_u64().filter(|n|*n>0).ok_or("E_TYPE: actual container picture width")?)?;
    let declared_height=u32::try_from(metadata["sampleExtent"][1].as_u64().filter(|n|*n>0).ok_or("E_TYPE: actual container picture height")?)?;
    let declared_pixels=usize::try_from(u64::from(declared_width)*u64::from(declared_height))?;
    if declared_pixels>maximum_frame{return Err("E_BUDGET: actual declared container pixels".into());}
    let vp8=metadata["codec"]=="vp8";
    let decode_budget=if vp8{Some(vp8_decode_budget(declared_width,declared_height)?)}else{None};
    let dependencies=if vp8{selection.map(|span|
        packet_window::range_vp8_dependencies(source,&packets,span,(declared_width,declared_height),encoded_limit,b,c)
    ).transpose()?}else{None};
    if let Some(span)=&dependencies{
        b.reserve(1024)?;
        metadata["phaseDependencyPacketWindow"]=json!({"startPacket":span.start,"endPacketExclusive":span.end,
            "completeOriginalPacketCount":packets.len()});
    }
    b.reserve(8192)?;
    let mut decoder=vp8_decoder::Decoder::new();
    decoder.set_max_pixels(maximum_frame.try_into()?);
    let mut clocks=vector(packets.len(),b)?;
    let mut dimensions=None;let mut decoded_pixels=0usize;let mut independent_extent=None;
    let(mut total,mut decoder_pixels,mut decoder_storage)=(0usize,0usize,0u64);
    for (packet_index,packet) in packets.iter().enumerate(){
        if packet.size==0||packet.size>encoded_limit{return Err("E_BUDGET: actual encoded movie packet".into());}
        let keep=selection.is_none_or(|span|span.contains(&clocks.len()))&&
            wanted.is_none_or(|frames|frames.binary_search(&clocks.len()).is_ok());
        let tag=if vp8{Some(packet_window::range_vp8_packet_tag(source,packet,(declared_width,declared_height),b,c)?)}else{None};
        if dependencies.as_ref().is_some_and(|span|!span.contains(&packet_index)){
            b.charge(32,c)?;
            if tag.ok_or("E_INVARIANT: proved VP8 dependency packet")?.1{
                clocks.push((packet.time,packet.duration));
            }
            continue;
        }
        if !vp8&&!keep{
            let (width,height,orientation)=png_frame_header(&mut VideoByteRange::new(source,packet.start,packet.size)?,b,c)?;
            if (width,height)!=(declared_width,declared_height){
                return Err("E_INTEGRITY: coded picture differs from its actual container extent".into());
            }
            let extent=if orientation>=5{(height,width)}else{(width,height)};
            if independent_extent.replace(extent).is_some_and(|prior|prior!=extent){
                return Err("E_CAPABILITY: changing video display extent requires independent native segments".into());
            }
            clocks.push((packet.time,packet.duration));continue;
        }
        // Reserve workspace and charge the actual coded-grid decode before
        // allocating or asking the range reader for the compressed payload.
        let vp8_preflight=if let Some((key,shown))=tag{
            let (required,work)=decode_budget.ok_or("E_INVARIANT: actual VP8 decode budget")?;
            let mut replacing_storage=None;
            if key{
                decoder_pixels=declared_pixels;
                if required>decoder_storage{b.reserve(required)?;replacing_storage=Some(decoder_storage);decoder_storage=required;}
            }
            if decoder_pixels==0{return Err("E_MEDIA: VP8 source has no actual initial keyframe".into());}
            if shown{
                decoded_pixels=decoded_pixels.checked_add(decoder_pixels).filter(|n|*n<=maximum_pixels)
                    .ok_or("E_BUDGET: complete actual displayed VP8 pixels")?;
            }
            let encoded_work=(packet.size as u64).checked_mul(16).ok_or("E_LIMIT: VP8 encoded frame work")?;
            b.charge(work.checked_add(encoded_work).ok_or("E_LIMIT: VP8 work")?,c)?;
            Some((key,shown,replacing_storage))
        }else{None};
        b.reserve(packet.size as u64)?;
        let mut raw=Vec::new();raw.try_reserve_exact(packet.size)?;raw.resize(packet.size,0u8);
        source.read_at(packet.start,&mut raw)?;
        b.charge(raw.len()as u64,c)?;
        let image=if let Some((key,shown,replacing_storage))=vp8_preflight{
            if vp8_tag(&raw,(declared_width,declared_height))?!=(key,shown){
                return Err("E_INTEGRITY: staged VP8 packet differs from its authenticated range tag".into());
            }
            let picture=decoder.decode(&raw).map_err(|error|format!("E_MEDIA: actual VP8 decoding {error:?}"))?;
            b.charge(0,c)?;
            if let Some(old)=replacing_storage{b.release(old);}
            let Some(pic)=picture else{
                if shown{return Err("E_INTEGRITY: actual displayed VP8 packet returned no picture".into());}
                drop(raw);b.release(packet.size as u64);
                continue
            };
            if !shown||pic.width!=declared_width||pic.height!=declared_height{return Err("E_INTEGRITY: actual VP8 displayed picture declaration".into());}
            let count=usize::try_from(u64::from(pic.width)*u64::from(pic.height))?;
            let stride=pic.y_stride;let chroma_stride=pic.uv_stride;
            let width=usize::try_from(pic.width)?;let height=usize::try_from(pic.height)?;
            let uv_width=width.div_ceil(2);let uv_height=height.div_ceil(2);
            let y_end=(height-1).checked_mul(stride).and_then(|n|n.checked_add(width)).ok_or("E_LIMIT: actual VP8 Y plane")?;
            let uv_end=(uv_height-1).checked_mul(chroma_stride).and_then(|n|n.checked_add(uv_width)).ok_or("E_LIMIT: actual VP8 UV planes")?;
            if stride<width||chroma_stride<uv_width||pic.y.len()<y_end||pic.u.len()<uv_end||pic.v.len()<uv_end{
                return Err("E_INTEGRITY: actual VP8 decoded plane extents".into());
            }
            if !keep{
                clocks.push((packet.time,packet.duration));
                drop(raw);b.release(packet.size as u64);
                continue;
            }
            let rgba_size=amount(count,4)?;
            b.reserve(rgba_size as u64)?;let mut rgba=vec![0u8;rgba_size];
            for row in 0..height{
                b.charge((width as u64).checked_mul(16).ok_or("E_LIMIT: VP8 conversion work")?,c)?;
                for column in 0..width{
                    let pixel=&mut rgba[(row*width+column)*4..(row*width+column+1)*4];
                    let y=298*(i32::from(pic.y[row*stride+column])-16);
                    let chroma=row/2*chroma_stride+column/2;let u=i32::from(pic.u[chroma])-128;let v=i32::from(pic.v[chroma])-128;
                    for(channel,value)in[y+409*v,y-100*u-208*v,y+516*u].iter().enumerate(){pixel[channel]=((value+128)/256).clamp(0,255)as u8;}
                    pixel[3]=255;
                }
            }
            RgbaImage::from_raw(pic.width,pic.height,rgba).ok_or("E_MEDIA: VP8 actual picture extent")?
        }else{
            decode_image(&raw,image::ImageFormat::Png,maximum_frame,maximum_pixels.saturating_sub(total),Some((declared_width,declared_height)),b,c)?
        };
        let count=usize::try_from(u64::from(image.width())*u64::from(image.height()))?;
        total=total.checked_add(count).filter(|n|*n<=maximum_pixels).ok_or("E_BUDGET: complete source video pixels")?;
        if !vp8&&independent_extent.replace(image.dimensions()).is_some_and(|prior|prior!=image.dimensions()){
            return Err("E_CAPABILITY: changing video display extent requires independent native segments".into());
        }
        if dimensions.is_some_and(|first|first!=image.dimensions()){
            return Err("E_CAPABILITY: changing video display extent requires independent native segments".into());
        }
        dimensions=Some(image.dimensions());
        let index=clocks.len();
        observe(image,index,b,c)?;
        clocks.push((packet.time,packet.duration));
        drop(raw);b.release(packet.size as u64);
    }
    // Invisible VP8 reference packets still carry an actual source clock. A
    // held final displayed frame extends to the source end, not a guessed FPS.
    if vp8{
        if let(Some(packet),Some(last))=(packets.last(),clocks.last_mut()){
            if let Some(duration)=packet.duration{last.1=Some(packet.time.add(duration)?.sub(last.0)?);}
        }
    }
    drop(decoder);b.release(decoder_storage+8192);
    let packet_memory=held(&packets)?;drop(packets);b.release(packet_memory);
    Ok((clocks,total,dimensions.ok_or("E_MEDIA: actual selected video has no displayed frames")?))
}

fn decode_inner(program:&Value,inputs:&Value,bytes:&[u8],b:&mut Budget,c:&AtomicBool,stream:Option<StreamPrefix<'_>>)->Result<Value>{
    let mut stream=stream;
    if stream.is_some()&&(program.get("phaseAcquisition").is_some()||program.get("motionObservation").is_some()
        ||bytes.starts_with(b"GIF")||bytes.starts_with(b"\x89PNG\r\n\x1a\n")||bytes.starts_with(b"PK")){
        return Err("E_TYPE: actual independent original packet-timed raster prefix".into());
    }
    let mut observation=program.get("motionObservation")
        .map(|policy|motion_observation::Observation::admit(policy,inputs,b,c)).transpose()?;
    if let Some(probe)=observation.as_mut(){
        let mut visit=|frame,canvas:&RgbaImage,scope:&mut Budget|probe.visit(frame,canvas,scope,c);
        let source=if bytes.starts_with(b"GIF87a")||bytes.starts_with(b"GIF89a"){Some(gif(bytes,program,b,c,Some(&mut visit)))}
            else if bytes.starts_with(b"\x89PNG\r\n\x1a\n"){Some(apng(bytes,program,b,c,Some(&mut visit)))}
            else if bytes.starts_with(b"PK\x03\x04"){Some(ugoira(bytes,inputs,program,b,c,Some(&mut visit)))}
            else{None};
        if let Some(parsed)=source{
            let(_,clocks,metadata,_)=parsed?;
            return observation.take().ok_or("E_INTEGRITY: actual Motion observer")?.finish(clocks,metadata,bytes,b,c);
        }
    }
    if bytes.starts_with(b"GIF87a")||bytes.starts_with(b"GIF89a"){
        let(images,clocks,metadata,total)=gif(bytes,program,b,c,None)?;
        return finish(images,clocks,metadata,total,bytes,b,c);
    }
    if bytes.starts_with(b"\x89PNG\r\n\x1a\n"){
        let(images,clocks,metadata,total)=apng(bytes,program,b,c,None)?;
        return finish(images,clocks,metadata,total,bytes,b,c);
    }
    if bytes.starts_with(b"PK\x03\x04"){
        let(images,clocks,metadata,total)=ugoira(bytes,inputs,program,b,c,None)?;
        return finish(images,clocks,metadata,total,bytes,b,c);
    }
    let selection=if let Some(source)=&stream{Some(source.selection.clone())}
        else if let Some(probe)=&observation{Some(probe.range()?)}else{phase_pixel_window(program,inputs)?};
    let maximum=required(program,"maximumFrames")?;
    let maximum_pixels=required(program,"maximumPixels")?;
    let maximum_frame=required(program,"maximumFramePixels")?;
    let encoded_limit=required(program,"maximumEncodedFrameBytes")?;
    let(packets,metadata)=packet_index(bytes,inputs,program,maximum,b,c)?;
    let declared_width=u32::try_from(metadata["sampleExtent"][0].as_u64().filter(|n|*n>0).ok_or("E_TYPE: actual container picture width")?)?;
    let declared_height=u32::try_from(metadata["sampleExtent"][1].as_u64().filter(|n|*n>0).ok_or("E_TYPE: actual container picture height")?)?;
    let declared_pixels=usize::try_from(u64::from(declared_width)*u64::from(declared_height))?;
    if declared_pixels>maximum_frame{return Err("E_BUDGET: actual declared container pixels".into());}
    let vp8=metadata["codec"]=="vp8";
    let decode_budget=if vp8{Some(vp8_decode_budget(declared_width,declared_height)?)}else{None};
    let dependencies=if vp8{
        selection.as_ref().map(|span|vp8_phase_dependencies(&packets,bytes,span,(declared_width,declared_height),encoded_limit,b,c)).transpose()?
    }else{None};
    let mut metadata=metadata;
    if let Some(span)=&dependencies{
        b.reserve(1024)?;
        metadata["phaseDependencyPacketWindow"]=json!({"startPacket":span.start,"endPacketExclusive":span.end,
            "completeOriginalPacketCount":packets.len()});
    }
    b.reserve(8192)?;
    let mut decoder=vp8_decoder::Decoder::new();
    decoder.set_max_pixels(maximum_frame.try_into()?);
    if selection.as_ref().is_some_and(|span|span.end>packets.len()){return Err("E_CLOCK: actual source cannot contain the requested displayed window".into());}
    let retained_extent=if observation.is_some()||stream.is_some(){0}else{selection.as_ref().map_or(packets.len(),|span|span.len())};
    let mut images=vector::<RgbaImage>(retained_extent,b)?;
    let mut clocks=vector(packets.len(),b)?;
    let(mut total,mut decoded_work_pixels,mut decoder_pixels,mut decoder_storage)=(0usize,0usize,0usize,0u64);
    for (packet_index,packet) in packets.iter().enumerate(){
        if packet.size==0||packet.size>encoded_limit{return Err("E_BUDGET: actual encoded movie packet".into());}
        let raw=span(bytes,packet.start,packet.size)?;
        let keep=observation.as_ref().map_or_else(
            ||selection.as_ref().is_none_or(|span|span.contains(&clocks.len())),|probe|probe.wants(clocks.len()));
        if dependencies.as_ref().is_some_and(|span|!span.contains(&packet_index)){
            b.charge(32,c)?;
            if raw[0]&0x10!=0{clocks.push((packet.time,packet.duration));}
            continue;
        }
        if !vp8&&!keep{
            // PNG movie packets are independent. Check their span and
            // retained header kind, but don't decode unrequested pixels.
            b.charge(64,c)?;
            if !raw.starts_with(b"\x89PNG\r\n\x1a\n"){return Err("E_INTEGRITY: actual independent video packet is not PNG".into());}
            clocks.push((packet.time,packet.duration));continue;
        }
        b.charge(raw.len()as u64,c)?;
        let image=if vp8{
            let (key,shown)=vp8_tag(raw,(declared_width,declared_height))?;
            let mut replacing_storage=None;
            if key{
                decoder_pixels=declared_pixels;
                let required=decode_budget.ok_or("E_INVARIANT: actual VP8 decode budget")?.0;
                if required>decoder_storage{b.reserve(required)?;replacing_storage=Some(decoder_storage);decoder_storage=required;}
            }
            if decoder_pixels==0{return Err("E_MEDIA: VP8 source has no actual initial keyframe".into());}
            if shown{
                decoded_work_pixels=decoded_work_pixels.checked_add(decoder_pixels).filter(|n|*n<=maximum_pixels)
                    .ok_or("E_BUDGET: complete actual displayed VP8 decode work pixels")?;
            }
            let work=decode_budget.ok_or("E_INVARIANT: actual VP8 decode budget")?.1;
            b.charge(work.checked_add((raw.len()as u64).checked_mul(16).ok_or("E_LIMIT: VP8 encoded frame work")?)
                .ok_or("E_LIMIT: VP8 work")?,c)?;
            let picture=decoder.decode(raw).map_err(|error|format!("E_MEDIA: actual VP8 decoding {error:?}"))?;
            b.charge(0,c)?;
            if let Some(old)=replacing_storage{b.release(old);}
            let Some(pic)=picture else{
                if shown{return Err("E_INTEGRITY: actual displayed VP8 packet returned no picture".into());}
                continue
            };
            if !shown||pic.width!=declared_width||pic.height!=declared_height{return Err("E_INTEGRITY: actual VP8 displayed picture declaration".into());}
            let count=usize::try_from(u64::from(pic.width)*u64::from(pic.height))?;
            let stride=pic.y_stride;let chroma_stride=pic.uv_stride;
            let width=usize::try_from(pic.width)?;let height=usize::try_from(pic.height)?;
            let uv_width=width.div_ceil(2);let uv_height=height.div_ceil(2);
            let y_end=(height-1).checked_mul(stride).and_then(|n|n.checked_add(width)).ok_or("E_LIMIT: actual VP8 Y plane")?;
            let uv_end=(uv_height-1).checked_mul(chroma_stride).and_then(|n|n.checked_add(uv_width)).ok_or("E_LIMIT: actual VP8 UV planes")?;
            if stride<width||chroma_stride<uv_width||pic.y.len()<y_end||pic.u.len()<uv_end||pic.v.len()<uv_end{
                return Err("E_INTEGRITY: actual VP8 decoded plane extents".into());
            }
            if !keep{clocks.push((packet.time,packet.duration));continue;}
            let rgba_size=amount(count,4)?;
            b.reserve(rgba_size as u64)?;let mut rgba=vec![0u8;rgba_size];
            for row in 0..height{
                b.charge((width as u64).checked_mul(16).ok_or("E_LIMIT: VP8 conversion work")?,c)?;
                for column in 0..width{
                    let pixel=&mut rgba[(row*width+column)*4..(row*width+column+1)*4];
                    let y=298*(i32::from(pic.y[row*stride+column])-16);
                    let chroma=row/2*chroma_stride+column/2;let u=i32::from(pic.u[chroma])-128;let v=i32::from(pic.v[chroma])-128;
                    for(channel,value)in[y+409*v,y-100*u-208*v,y+516*u].iter().enumerate(){pixel[channel]=((value+128)/256).clamp(0,255)as u8;}
                    pixel[3]=255;
                }
            }
            RgbaImage::from_raw(pic.width,pic.height,rgba).ok_or("E_MEDIA: VP8 actual picture extent")?
        }else{
            decode_image(raw,image::ImageFormat::Png,maximum_frame,maximum_pixels.saturating_sub(total),Some((declared_width,declared_height)),b,c)?
        };
        let count=usize::try_from(u64::from(image.width())*u64::from(image.height()))?;
        total=total.checked_add(count).filter(|n|*n<=maximum_pixels).ok_or("E_BUDGET: complete source video pixels")?;
        if images.first().is_some_and(|first|first.dimensions()!=image.dimensions()){
            return Err("E_CAPABILITY: changing video display extent requires independent native segments".into());
        }
        if let Some(source)=stream.as_mut(){
            (source.visit)(clocks.len(),&image,b)?;
            drop(image);b.release(u64::try_from(amount(count,4)?)?);
        }else if let Some(probe)=observation.as_mut(){
            probe.visit(clocks.len(),&image,b,c)?;
            drop(image);b.release(u64::try_from(amount(count,4)?)?);
        }else{images.push(image);}
        clocks.push((packet.time,packet.duration));
    }
    // Invisible VP8 reference packets still carry an actual source clock. A
    // held final displayed frame extends to the source end, not a guessed FPS.
    if vp8{
        if let(Some(packet),Some(last))=(packets.last(),clocks.last_mut()){
            if let Some(duration)=packet.duration{last.1=Some(packet.time.add(duration)?.sub(last.0)?);}
        }
    }
    drop(decoder);b.release(decoder_storage+8192);
    let packet_memory=held(&packets)?;drop(packets);b.release(packet_memory);
    if let Some(source)=stream{
        if clocks.len()!=source.expected_frames||clocks.first().is_none_or(|timed|timed.0.n!=0)
            ||source.selection.end>clocks.len(){
            return Err("E_CLOCK: complete independent original clock does not match the signed retained-motion domain".into());
        }
        for (i,&(time,declared)) in clocks.iter().enumerate(){
            b.charge(64,c)?;
            let actual=if let Some(next)=clocks.get(i+1){next.0.sub(time)?}
                else{declared.ok_or("E_CLOCK: actual final source raster has no signed-clock duration")?};
            if actual.n!=source.delay.n||actual.d!=source.delay.d{
                return Err("E_CLOCK: actual independent original presentation interval differs from the signed clock".into());
            }
        }
        let source_sha256=sha256(bytes,b,c)?;
        b.reserve(32768)?;
        return Ok(json!({"sourceSha256":source_sha256,"source":{"container":metadata["container"],"track":metadata["track"],
            "codec":metadata["codec"],"dependencyPacketWindow":metadata["phaseDependencyPacketWindow"]},
            "width":declared_width,"height":declared_height,
            "frameCount":clocks.len(),"frameDelay":source.delay.value()?,"streamedPrefixFrames":source.selection.len(),
            "completePacketClockVerified":true,"pixelRepresentation":"straight-alpha-rgba8-derived-from-actual-codec"}));
    }
    if let Some(probe)=observation{
        return probe.finish(clocks,metadata,bytes,b,c);
    }
    if let Some(selection)=selection{
        let channels=required(&program["phaseAcquisition"],"channels")?;
        finish_phase_window(images,clocks,metadata,total,bytes,selection,channels,b,c)
    }else{finish(images,clocks,metadata,total,bytes,b,c)}
}

/// All decoder-local allocations live beneath the caller's remaining grant.
/// The returned native value transfers its exact retained tree to the caller;
/// scratch reservations die with the local operation, including on failure.
pub fn decode(program:&Value,inputs:&Value,bytes:&[u8],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    decode_with_stream(program,inputs,bytes,b,c,None)
}
pub(crate) fn visit_packet_raster_prefix<'a>(program:&Value,inputs:&Value,bytes:&[u8],prefix:usize,expected_frames:usize,
    delay:[u64;2],visit:&'a mut FrameVisitor<'a>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if prefix<2||prefix>expected_frames||delay[0]==0{return Err("E_CLOCK: bounded actual original streaming raster prefix".into());}
    let delay=Time::new(i128::from(delay[0]),u128::from(delay[1]))?;
    decode_with_stream(program,inputs,bytes,b,c,Some(StreamPrefix{selection:0..prefix,expected_frames,delay,visit}))
}
fn decode_with_stream(program:&Value,inputs:&Value,bytes:&[u8],b:&mut Budget,c:&AtomicBool,
    stream:Option<StreamPrefix<'_>>)->Result<Value>{
    let before=b.live_bytes;
    let mut local=Budget::new(b.max_bytes.saturating_sub(before),b.max_work.saturating_sub(b.work));
    let result=decode_inner(program,inputs,bytes,&mut local,c,stream);
    observe_video_scope(b,&local,before,c)?;
    let result=result?;
    let output=crate::native_program::value_bytes(&result,local.max_bytes,0)?;
    if output>local.peak_bytes{return Err("E_BUDGET: actual returned video tree exceeded preflight admission".into());}
    b.reserve(output)?;Ok(result)
}

#[cfg(test)]
mod tests{
    use super::*;

    #[test]
    fn rejected_movie_tables_retire_live_scratch_but_keep_observed_work()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(1<<20,1<<20);
        budget.reserve(31)?;
        let bytes=b"\0\0\0\x08free\0\0\0\x08moov";
        let error=movie_packets(bytes,&json!({}),16,&mut budget,&cancel).unwrap_err();
        assert!(error.to_string().contains("select the actual movie video track"));
        assert_eq!(budget.live_bytes,31);
        assert!(budget.peak_bytes>31 && budget.work>0);
        let work=budget.work;
        cancel.store(true,std::sync::atomic::Ordering::Relaxed);
        assert!(movie_packets(bytes,&json!({}),16,&mut budget,&cancel).is_err());
        assert_eq!(budget.live_bytes,31);
        assert_eq!(budget.work,work);
        Ok(())
    }

    #[test]
    fn revoked_child_decode_keeps_completed_packet_and_pixel_work_on_its_caller(){
        let c=AtomicBool::new(false);let mut outer=Budget::new(4096,1024);let mut child=Budget::new(2048,1024);
        outer.reserve(512).unwrap();child.reserve(128).unwrap();child.charge(47,&c).unwrap();
        c.store(true,Ordering::Release);
        assert!(observe_video_scope(&mut outer,&child,512,&c).is_err());
        assert_eq!(outer.work,47);assert_eq!(outer.live_bytes,512);assert_eq!(outer.peak_bytes,640);
    }

    #[test]
    fn streaming_apng_observation_uses_completed_controls_not_retained_frames()->Result<()>{
        use std::io::Write;
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<24,1<<24);
        let mut bytes=Vec::with_capacity(4096);bytes.extend(b"\x89PNG\r\n\x1a\n");
        let mut header=Vec::new();header.extend(1u32.to_be_bytes());header.extend(1u32.to_be_bytes());
        header.extend([8,6,0,0,0]);
        png_chunk(&mut bytes,b"IHDR",&header,&mut b,&c)?;
        let mut animation=Vec::new();animation.extend(2u32.to_be_bytes());animation.extend(1u32.to_be_bytes());
        png_chunk(&mut bytes,b"acTL",&animation,&mut b,&c)?;
        let frame_control=|seq:u32|{
            let mut raw=Vec::new();raw.extend(seq.to_be_bytes());
            for n in [1u32,1,0,0]{raw.extend(n.to_be_bytes());}
            raw.extend(1u16.to_be_bytes());raw.extend(20u16.to_be_bytes());raw.extend([0,0]);raw
        };
        let compressed=|rgba:[u8;4]|->Result<Vec<u8>>{
            let mut z=flate2::write::ZlibEncoder::new(Vec::new(),flate2::Compression::default());
            z.write_all(&[0])?;z.write_all(&rgba)?;Ok(z.finish()?)
        };
        let red=[255,0,0,255];let green=[0,255,0,255];
        png_chunk(&mut bytes,b"fcTL",&frame_control(0),&mut b,&c)?;
        png_chunk(&mut bytes,b"IDAT",&compressed(red)?,&mut b,&c)?;
        png_chunk(&mut bytes,b"fcTL",&frame_control(1),&mut b,&c)?;
        let mut prefix=Vec::with_capacity(4096);prefix.extend_from_slice(&bytes);
        let compressed_green=compressed(green)?;
        let split=compressed_green.len()/2;
        let mut data=2u32.to_be_bytes().to_vec();data.extend(&compressed_green[..split]);
        png_chunk(&mut bytes,b"fdAT",&data,&mut b,&c)?;
        let mut final_data=3u32.to_be_bytes().to_vec();final_data.extend(&compressed_green[split..]);
        png_chunk(&mut bytes,b"fdAT",&final_data,&mut b,&c)?;
        png_chunk(&mut bytes,b"IEND",&[],&mut b,&c)?;
        let policy=json!({"maximumFrames":2,"maximumPixels":2,"maximumFramePixels":1,
            "maximumMetadataBytes":65536,"maximumEncodedFrameBytes":65536});
        let (retained,clock,metadata,total)=apng(&bytes,&policy,&mut Budget::new(1<<24,1<<24),&c,None)?;
        assert_eq!(total,2);
        assert_eq!(retained.iter().map(|frame|frame.get_pixel(0,0).0).collect::<Vec<_>>(),vec![red,green]);
        let mut observed=Vec::new();
        let mut visit=|index:usize,image:&RgbaImage,_:&mut Budget|->Result<()>{
            observed.push((index,image.get_pixel(0,0).0));Ok(())
        };
        let (streamed,stream_clock,stream_metadata,stream_total)=apng(&bytes,&policy,&mut Budget::new(1<<24,1<<24),&c,Some(&mut visit))?;
        assert!(streamed.is_empty());assert_eq!(stream_total,total);assert_eq!(stream_clock.len(),clock.len());
        for ((a,ad),(z,zd)) in stream_clock.iter().zip(&clock){
            assert_eq!(a.sub(*z)?.n,0);assert_eq!(ad.unwrap().sub(zd.unwrap())?.n,0);
        }
        assert_eq!(stream_metadata,metadata);assert_eq!(observed,vec![(0,red),(1,green)]);
        let mut observed_ranges=Vec::new();
        let (range_clock,range_metadata,range_total,range_extent)=animation_window::apng(
            &mut SliceSource(&bytes),&policy,animation_window::ApngView::Full,&mut Budget::new(1<<20,1<<24),&c,|frame,index,b,_|{
                observed_ranges.push((index,frame.get_pixel(0,0).0));b.release(4);Ok(())
            })?;
        assert_eq!(observed_ranges,observed);assert_eq!(range_extent,(1,1));
        assert_eq!(range_total,total);assert_eq!(range_metadata,metadata);assert_eq!(range_clock.len(),clock.len());
        for ((a,ad),(z,zd)) in range_clock.iter().zip(&clock){
            assert_eq!(a.sub(*z)?.n,0);assert_eq!(ad.unwrap().sub(zd.unwrap())?.n,0);
        }
        // A bad sequence with a correct CRC is still rejected, even after
        // the first frame was delivered to a streaming observer.
        let mut malformed=prefix;data[..4].copy_from_slice(&3u32.to_be_bytes());
        png_chunk(&mut malformed,b"fdAT",&data,&mut b,&c)?;
        png_chunk(&mut malformed,b"IEND",&[],&mut b,&c)?;
        let mut ignore=|_:usize,_:&RgbaImage,_:&mut Budget|->Result<()>{Ok(())};
        assert!(apng(&malformed,&policy,&mut Budget::new(1<<24,1<<24),&c,Some(&mut ignore)).is_err());
        Ok(())
    }

    fn ebml(id:&[u8],body:&[u8])->Vec<u8>{
        let length=body.len()as u64;
        let width=(1..=8).find(|width|length<(1u64<<(7*width))-1).unwrap();
        let encoded=length|(1u64<<(7*width));
        let mut bytes=id.to_vec();bytes.extend_from_slice(&encoded.to_be_bytes()[8-width..]);bytes.extend_from_slice(body);bytes
    }
    #[test]
    fn vp8_workspace_charges_each_macroblock_axis_before_decode()->Result<()>{
        let aligned=vp8_decode_budget(32,32)?;
        assert_eq!(aligned,(32*32*32+65536,32*32*512));
        let narrow=vp8_decode_budget(1,1024)?;
        assert_eq!(narrow,(16*1024*32+65536,16*1024*512));
        assert_eq!(narrow,vp8_decode_budget(1024,1)?);
        assert!(narrow.0>aligned.0&&narrow.1>aligned.1); // Identical displayed area.
        assert_eq!(vp8_decode_budget(17,17)?,aligned);
        assert!(vp8_decode_budget(0,16).is_err());
        assert!(vp8_decode_budget(16384,16).is_err());
        assert!(vp8_tag(&[0x19,0,0],(1,1)).is_err()); // Pinned decoder does not admit version 4.
        assert_eq!(vp8_tag(&[0x17,0,0],(1,1))?,(false,true));
        let mut budget=Budget::new(aligned.0,aligned.1);
        assert!(budget.reserve(narrow.0).is_err());
        Ok(())
    }

    #[test]
    fn vp8_phase_dependency_index_preserves_hidden_references_and_begins_at_actual_keyframes(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<22);
        // Index-only fixture tags. These are not presented as decoded VP8 pictures.
        let rows=[vec![0x10,0,0,0x9d,1,0x2a,2,0,2,0],vec![0x11,0,0],
            vec![0x00,0,0,0x9d,1,0x2a,2,0,2,0],vec![0x01,0,0],vec![0x11,0,0],
            vec![0x11,0,0],vec![0x11,0,0]];
        let mut raw=Vec::new();
        let mut packets=Vec::new();
        for row in rows{
            packets.push(Packet{start:raw.len(),size:row.len(),time:Time::new(packets.len()as i128,1).unwrap(),duration:Some(Time::new(1,1).unwrap())});
            raw.extend(row);
        }
        assert_eq!(vp8_phase_dependencies(&packets,&raw,&(2..4),(2,2),64,&mut b,&c).unwrap(),2..6);
        assert_eq!(vp8_phase_dependencies(&packets,&raw,&(0..1),(2,2),64,&mut b,&c).unwrap(),0..1);
        assert!(vp8_phase_dependencies(&packets,&raw,&(4..6),(2,2),64,&mut b,&c).is_err());
        raw[packets[2].start+3]=0;
        assert!(vp8_phase_dependencies(&packets,&raw,&(2..4),(2,2),64,&mut b,&c).is_err());
    }
    fn fields(rows:&[(&[u8],Vec<u8>)])->Vec<u8>{rows.iter().flat_map(|(id,body)|ebml(id,body)).collect()}
    fn uint_bytes(value:u64)->Vec<u8>{value.to_be_bytes().to_vec()}
    fn source_webm(scale:u64,duration:u64)->Vec<u8>{
        let header=ebml(&[0x1a,0x45,0xdf,0xa3],&ebml(&[0x42,0x82],b"webm"));
        let info=ebml(&[0x15,0x49,0xa9,0x66],&ebml(&[0x2a,0xd7,0xb1],&uint_bytes(scale)));
        let video=ebml(&[0xe0],&fields(&[(&[0xb0],uint_bytes(1)),(&[0xba],uint_bytes(1))]));
        let mut track=fields(&[(&[0xd7],uint_bytes(1)),(&[0x83],uint_bytes(1)),(&[0x86],b"V_VP8".to_vec())]);track.extend(video);
        let tracks=ebml(&[0x16,0x54,0xae,0x6b],&ebml(&[0xae],&track));
        let group=ebml(&[0xa0],&fields(&[(&[0x9b],uint_bytes(duration)),(&[0xa1],vec![0x81,0,0,0,0])]));
        let mut cluster=ebml(&[0xe7],&uint_bytes(0));cluster.extend(group);
        let mut segment=info;segment.extend(tracks);segment.extend(ebml(&[0x1f,0x43,0xb6,0x75],&cluster));
        let mut result=header;result.extend(ebml(&[0x18,0x53,0x80,0x67],&segment));result
    }

    #[test]
    fn ebml_headers_and_laces_cannot_consume_bytes_outside_the_actual_element(){
        let cancel=AtomicBool::new(false);
        assert!(element(&[0xa3,0x01,0,0,0,0,0,0,0],0,2).is_err());
        let mut budget=Budget::new(1<<20,1<<20);
        // Bytes after end cannot complete a truncated in-element track/header.
        assert!(block(&[0x81,0,0,0,0],Element{id:0xa3,start:0,end:2,unknown:false},0,1,1,None,false,8,&mut budget,&cancel).is_err());
        // Xiph lacing declares two packets but its size byte lies outside end.
        assert!(block(&[0x81,0,0,2,1,0,0],Element{id:0xa3,start:0,end:5,unknown:false},0,1,1,Some(Time::new(1,1).unwrap()),false,8,&mut budget,&cancel).is_err());
    }

    #[test]
    fn actual_webm_duration_overflow_is_rejected_before_bitstream_decode(){
        let bytes=source_webm(u64::MAX,u64::MAX);
        let error=webm_packets(&bytes,&json!({}),4,&mut Budget::new(1<<20,1<<20),&AtomicBool::new(false)).unwrap_err();
        assert!(error.to_string().contains("E_LIMIT: WebM block duration"));
    }

    #[test]
    fn archive_entry_and_directory_limits_precede_library_index_allocation(){
        let mut bytes=vec![0u8;22];bytes[..4].copy_from_slice(b"PK\x05\x06");
        bytes[8..10].copy_from_slice(&100u16.to_le_bytes());bytes[10..12].copy_from_slice(&100u16.to_le_bytes());
        let mut budget=Budget::new(1<<20,1<<20);
        assert!(zip_preflight(&bytes,2,65536,65536,&mut budget,&AtomicBool::new(false)).is_err());
        assert_eq!(budget.peak_bytes,0);
    }

    #[test]
    fn schedule_duplicate_keys_and_exact_source_conflicts_are_not_silently_overwritten(){
        let cancel=AtomicBool::new(false);
        assert!(schedule_json(br#"{"frames":[],"frames":[{"file":"0.png","delay":1}]}"#,65536,&mut Budget::new(1<<20,1<<20),&cancel).is_err());
        assert!(schedule_json(br#"{"frames":[{"file":"0.png","delay":1,"delay":2}]}"#,65536,&mut Budget::new(1<<20,1<<20),&cancel).is_err());
        let result=schedule_json(br#"{"frames":[{"file":"0.png","delay":9007199254740993}]}"#,65536,&mut Budget::new(1<<20,1<<20),&cancel).unwrap();
        assert_eq!(result["frames"][0]["delay"].as_u64(),Some(9007199254740993));
    }

    #[test]
    fn image_source_extents_checksums_and_cancellation_precede_codec_allocation(){
        let mut bytes=b"\x89PNG\r\n\x1a\n".to_vec();bytes.extend(u32::MAX.to_be_bytes());bytes.extend(b"IHDR");
        assert!(image_header(&bytes,image::ImageFormat::Png,&mut Budget::new(1024,1024),&AtomicBool::new(false)).is_err());
        let mut budget=Budget::new(1024,1);
        assert!(checksum(b"IDAT",&[0;128],&mut budget,&AtomicBool::new(false)).is_err());
        let mut budget=Budget::new(1024,1<<20);
        assert!(checksum(b"IDAT",&[0;128],&mut budget,&AtomicBool::new(true)).is_err());
        assert_eq!(budget.work,0);
    }
}

#[cfg(test)]
mod gif_source_tests {
    use super::*;
    #[test]
    fn exact_single_pixel_gif_lzw_and_clock(){
        let bytes=b"GIF89a\x01\x00\x01\x00\x80\x00\x00\xff\x00\x00\x00\x00\xff\x21\xf9\x04\x00\x07\x00\x00\x00\x2c\x00\x00\x00\x00\x01\x00\x01\x00\x00\x02\x02\x44\x01\x00\x3b";
        let program=json!({"maximumFrames":4,"maximumPixels":16,"maximumFramePixels":4,"maximumMetadataBytes":65536,"maximumEncodedFrameBytes":1024});
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(1<<20,1<<20);
        let(images,clocks,metadata,total)=gif(bytes,&program,&mut budget,&cancel,None).unwrap();
        assert_eq!(total,1);assert_eq!(images[0].get_pixel(0,0).0,[255,0,0,255]);
        assert_eq!(clocks[0].1.unwrap().value().unwrap(),json!({"numerator":7,"denominator":100}));
        assert_eq!(metadata["container"],"gif");
        let mut budget=Budget::new(1<<20,1<<20);
        assert!(gif(&bytes[..bytes.len()-1],&program,&mut budget,&cancel,None).is_err());
    }
    #[test]
    fn lzw_rejects_missing_end_or_wrong_pixel_extent(){
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(1<<20,1<<20);
        assert!(gif_lzw(&[0x44],2,1,&mut budget,&cancel).is_err());
        let mut budget=Budget::new(1<<20,1<<20);
        assert!(gif_lzw(&[0x44,0x01],2,2,&mut budget,&cancel).is_err());
    }
}

/// Reopen an actual conventional lossless animation and compare all displayed
/// pixels AND its ordered rational presentation clock. This is separate
/// from encoder success and from any acceptance of artistic quality.
pub(crate) fn verify_lossless_export(format:&str,bytes:&[u8],frames:&[Vec<u8>],width:usize,height:usize,
    requested:&Value,plays:u32,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(0,c)?;
    let schedule=requested.as_array().filter(|v|!v.is_empty()&&v.len()==frames.len()).ok_or("E_CLOCK: native export proof schedule")?;
    let pixels=amount(width,height)?;
    // Compressed archive length is not a bound on decoded table/index
    // storage. Tiny Ugoira frame members still require distinct ZIP entries
    // and timing rows. Derive a conservative metadata envelope from expected
    // native frame coverage; actual allocations remain charged to the caller.
    let metadata_bytes=amount(frames.len().checked_add(1).ok_or("E_LIMIT: animation metadata rows")?,4096)?
        .checked_add(65536).ok_or("E_LIMIT: animation metadata extent")?.max(bytes.len());
    let decoded_limits=json!({"maximumFrames":frames.len(),"maximumFramePixels":pixels,"maximumPixels":amount(pixels,frames.len())?,
        "maximumMetadataBytes":metadata_bytes,"maximumEncodedFrameBytes":bytes.len()});
    // The encoder's retained frame planes and final bytes remain live while
    // the reader parses metadata and decodes independent image buffers.
    let baseline=b.live_bytes;
    b.reserve(u64::try_from(bytes.len())?)?;
    let result=(||->Result<Value>{
        let compare=|decoded:&RgbaImage,actual:&Vec<u8>,b:&mut Budget|->Result<()>{
            if (usize::try_from(decoded.width())?,usize::try_from(decoded.height())?)!=(width,height)
                ||decoded.as_raw().len()!=actual.len(){return Err("E_EXPORT: decoded animation frame extent changed".into());}
            for (a,z) in decoded.as_raw().chunks(65536).zip(actual.chunks(65536)){
                b.charge(u64::try_from(a.len())?,c)?;
                if a!=z{return Err("E_EXPORT: decoded lossless animation pixels differ from the native frame".into());}
            }Ok(())
        };
        let empty=json!({});
        let(detected,clocks)=match format{
            "apng"|"ugoira"=>{
                let mut compare_frame=|index:usize,decoded:&RgbaImage,b:&mut Budget|{
                    compare(decoded,frames.get(index).ok_or("E_EXPORT: extra conventional frame")?,b)
                };
                let (images,clocks,metadata,_)=if format=="apng"{
                    if !bytes.starts_with(b"\x89PNG\r\n\x1a\n"){return Err("E_EXPORT: encoded APNG signature".into());}
                    apng(bytes,&decoded_limits,b,c,Some(&mut compare_frame))?
                }else{ugoira(bytes,&empty,&decoded_limits,b,c,Some(&mut compare_frame))?};
                if !images.is_empty(){return Err("E_INVARIANT: streamed export verifier retained decoded frames".into());}
                if format=="apng"&&metadata["plays"].as_u64()!=Some(u64::from(plays)){
                    return Err("E_EXPORT: decoded APNG loop count differs".into());
                }
                (metadata,clocks)
            }
            "mov"=>{
                let(packets,metadata)=movie_packets(bytes,&empty,frames.len(),b,c)?;
                if packets.len()!=frames.len(){return Err("E_EXPORT: decoded video sample count changed".into());}
                let mut clocks=vector(packets.len(),b)?;
                for (packet,actual) in packets.iter().zip(frames){
                    let live=b.live_bytes;
                    let image=decode_image(span(bytes,packet.start,packet.size)?,image::ImageFormat::Png,pixels,pixels,
                        Some((u32::try_from(width)?,u32::try_from(height)?)),b,c)?;
                    compare(&image,actual,b)?;
                    drop(image);b.live_bytes=live;
                    clocks.push((packet.time,packet.duration));
                }
                (metadata,clocks)
            }
            _=>return Err("E_TYPE: independent lossless animation observation format".into()),
        };
        if clocks.len()!=frames.len(){return Err("E_EXPORT: decoded frame clock coverage changed".into());}
        let mut start=Time::new(0,1)?;
        for ((time,elapsed),row) in clocks.into_iter().zip(schedule){
            b.charge(64,c)?;
            let requested=Time::new(i128::from(row["numerator"].as_u64().ok_or("E_CLOCK: native duration numerator")?),
                u128::from(row["denominator"].as_u64().ok_or("E_CLOCK: native duration denominator")?))?;
            let elapsed=elapsed.ok_or("E_EXPORT: decoded animation frame duration is missing")?;
            if time.n!=start.n||time.d!=start.d||elapsed.n!=requested.n||elapsed.d!=requested.d{
                return Err("E_EXPORT: decoded presentation timing differs from the native exact schedule".into());
            }
            start=start.add(requested)?;
        }
        Ok(json!({"container":detected["container"],"decodedFrames":frames.len(),"extent":[width,height],
            "duration":start.value()?,"decodedOrderedRgba":"exact","decodedOrderedTiming":"exact-rational",
            "loopCountChecked":format=="apng","decodedPlayCount":if format=="apng"{Some(plays)}else{None},"artisticAcceptance":false}))
    })();
    b.live_bytes=baseline;
    if let Ok(value)=&result{
        b.reserve(crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
    }
    result
}

/// Check what a normal GIF reader actually presents, without consulting the
/// encoder's palette, selected indices, frame-change counters or clock receipt.
pub(crate) fn verify_gif_export(bytes:&[u8],frames:&[Vec<u8>],width:usize,height:usize,
    requested:&Value,policy:&Value,plays:u64,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(0,c)?;
    let schedule=requested.as_array().filter(|v|!v.is_empty()&&v.len()==frames.len())
        .ok_or("E_CLOCK: native GIF observation schedule")?;
    let pixels=amount(width,height)?;
    // Source GIF bounds are independent of pixel work. Small, highly
    // compressible movies may carry more observer metadata than encoded bytes.
    let metadata_bytes=amount(frames.len(),1024)?.checked_add(8192).ok_or("E_LIMIT: GIF observed metadata")?;
    let limits=json!({"maximumFrames":frames.len(),"maximumFramePixels":pixels,"maximumPixels":amount(pixels,frames.len())?,
        "maximumMetadataBytes":metadata_bytes,"maximumEncodedFrameBytes":bytes.len()});
    // Bytes and source frames are already reserved by the encoder. Keep only a
    // single presented canvas plus the parser's scratch and clock table.
    let before=b.live_bytes;
    let result=(||->Result<Value>{
        let mode=policy["alpha"]["mode"].as_str().ok_or("E_TYPE: observed GIF alpha policy")?;
        let matte=if mode=="matte"{
            let channels=policy["alpha"]["color"].as_array().filter(|x|x.len()==3).ok_or("E_TYPE: observed GIF matte")?;
            let component=|index:usize|->Result<u32>{
                Ok(u32::from(u8::try_from(channels[index].as_u64().ok_or("E_TYPE: observed GIF matte sample")?)?))
            };
            [component(0)?,component(1)?,component(2)?]
        }else{[0;3]};
        let threshold=if mode=="threshold"{
            u8::try_from(policy["alpha"]["threshold"].as_u64().filter(|v|*v>0).ok_or("E_TYPE: observed GIF alpha threshold")?)?
        }else{0};
        let limit=match policy["palette"].as_str(){
            Some("exact")=>0,
            Some("median-cut")=>policy["maximumSquaredColorError"].as_u64().filter(|v|*v<=195075).ok_or("E_TYPE: observed GIF error bound")?,
            _=>return Err("E_TYPE: observed GIF palette policy".into()),
        };
        let mut maximum=0u64;
        let mut alpha_changes=0u64;
        let mut rgb_changes=0u64;
        let mut check_frame=|index:usize,image:&RgbaImage,b:&mut Budget|->Result<()>{
            let original=frames.get(index).ok_or("E_EXPORT: extra decoded GIF frame")?;
            if (usize::try_from(image.width())?,usize::try_from(image.height())?)!=(width,height)
                ||image.as_raw().len()!=original.len(){return Err("E_EXPORT: decoded GIF frame extent".into());}
            for (decoded,source) in image.as_raw().chunks(16384).zip(original.chunks(16384)){
                b.charge(u64::try_from(decoded.len())?.checked_mul(8).ok_or("E_LIMIT: GIF observed pixel work")?,c)?;
                for (out,src) in decoded.chunks_exact(4).zip(source.chunks_exact(4)){
                    let a=src[3];
                    let opaque=match mode{
                        "matte"=>true,
                        "threshold"=>a>=threshold,
                        "binary" if a==0||a==255=>a==255,
                        _=>return Err("E_EXPORT: decoded GIF cannot satisfy the source alpha contract".into()),
                    };
                    if out[3]!=(if opaque{255}else{0}){return Err("E_EXPORT: decoded GIF alpha differs from owned conversion".into());}
                    alpha_changes+=u64::from(a!=out[3]);
                    if !opaque{continue;}
                    let error=(0..3).map(|k|{
                        let target=if mode=="matte"{
                            (u32::from(src[k])*u32::from(a)+matte[k]*u32::from(255-a)+127)/255
                        }else{u32::from(src[k])};
                        let delta=i64::from(target)-i64::from(out[k]);
                        (delta*delta)as u64
                    }).sum::<u64>();
                    if error>limit{return Err("E_EXPORT: decoded GIF exceeds the RGB approximation bound".into());}
                    maximum=maximum.max(error);rgb_changes+=u64::from(error!=0);
                }
            }
            Ok(())
        };
        let(images,clocks,observed,_)=gif(bytes,&limits,b,c,Some(&mut check_frame))?;
        if !images.is_empty()||clocks.len()!=frames.len(){return Err("E_EXPORT: decoded GIF frame coverage".into());}
        let decoded_plays=match observed["loopRepeatCount"].as_u64(){None=>1,Some(0)=>0,Some(n)=>n+1};
        if decoded_plays!=plays{return Err("E_EXPORT: decoded GIF playback count differs".into());}
        let read_time=|value:&Value|->Result<Time>{
            Time::new(i128::from(value["numerator"].as_u64().ok_or("E_CLOCK: GIF observation numerator")?),
                u128::from(value["denominator"].as_u64().ok_or("E_CLOCK: GIF observation denominator")?))
        };
        let allowance=match policy["timing"]["mode"].as_str(){
            Some("exact")=>Time::new(0,1)?,
            Some("cumulative-round")=>read_time(&policy["timing"]["maximumBoundaryError"])?,
            _=>return Err("E_TYPE: GIF observation clock policy".into()),
        };
        let mut source=Time::new(0,1)?;
        let mut expected_start=source;
        let mut maximum_error=0.0f64;
        for ((start,delta),row) in clocks.into_iter().zip(schedule){
            b.charge(256,c)?;
            let requested=read_time(row)?;
            let elapsed=delta.filter(|v|v.n>0).ok_or("E_EXPORT: decoded GIF nonpositive duration")?;
            if requested.n<=0||start.n!=expected_start.n||start.d!=expected_start.d{
                return Err("E_EXPORT: decoded GIF presentation clock is not contiguous".into());
            }
            source=source.add(requested)?;
            expected_start=start.add(elapsed)?;
            let gap=expected_start.sub(source)?;
            let distance=Time::new(i128::try_from(gap.n.unsigned_abs())?,gap.d)?;
            if distance.sub(allowance)?.n>0{return Err("E_EXPORT: decoded GIF clock exceeds the owned error bound".into());}
            // Independently certify the nearest centisecond (ties to even),
            // not merely any timing that happens to lie inside the allowance.
            match distance.sub(Time::new(1,200)?)?.n.cmp(&0){
                std::cmp::Ordering::Greater=>return Err("E_EXPORT: decoded GIF is not the nearest clock boundary".into()),
                std::cmp::Ordering::Equal=>{
                    let ticks=expected_start.n.checked_mul(100).ok_or("E_CLOCK: decoded GIF centiseconds")?/i128::try_from(expected_start.d)?;
                    if ticks%2!=0{return Err("E_EXPORT: decoded GIF did not round its boundary to even".into());}
                }
                std::cmp::Ordering::Less=>{}
            }
            maximum_error=maximum_error.max((distance.n as f64)/(distance.d as f64));
        }
        Ok(json!({"container":"gif","decodedFrames":frames.len(),"extent":[width,height],"decodedPlayCount":decoded_plays,
            "decodedDuration":expected_start.value()?,"maximumBoundaryErrorSeconds":maximum_error,
            "maximumSquaredColorError":maximum,"colorChangedPixels":rgb_changes,"alphaChangedPixels":alpha_changes,
            "colorErrorScope":"visible RGB after the owned alpha policy; no colorimetric or artistic acceptance asserted"}))
    })();
    b.live_bytes=before;
    if let Ok(value)=&result{
        b.reserve(crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
    }
    result
}

#[cfg(test)]
mod gif_export_observation_tests {
    use super::*;
    // Independent one-pixel GIF with no loop extension, one 7 cs frame
    // and a one-bit red/blue palette. Not generated by the publisher.
    const SINGLE:&[u8]=b"GIF89a\x01\x00\x01\x00\x80\x00\x00\xff\x00\x00\x00\x00\xff\x21\xf9\x04\x00\x07\x00\x00\x00\x2c\x00\x00\x00\x00\x01\x00\x01\x00\x00\x02\x02\x44\x01\x00\x3b";

    #[test]
    fn gif_export_checks_the_decoded_pixels_clock_and_loop_not_encoder_claims(){
        let cancel=AtomicBool::new(false);
        let source=[vec![255,0,0,255]];
        let durations=json!([{"numerator":7,"denominator":100}]);
        let policy=json!({"palette":"exact","alpha":{"mode":"binary"},"timing":{"mode":"exact"}});
        let observe=|bytes:&[u8],plays|verify_gif_export(bytes,&source,1,1,&durations,&policy,plays,&mut Budget::new(1<<20,1<<20),&cancel);
        let result=observe(SINGLE,1).unwrap();
        assert_eq!(result["decodedPlayCount"],1);
        assert_eq!(result["maximumSquaredColorError"],0);
        let mut recolored=SINGLE.to_vec();
        recolored[13]=254;
        assert!(observe(&recolored,1).is_err());
        let mut retimed=SINGLE.to_vec();
        retimed[23]=8;
        assert!(observe(&retimed,1).is_err());
        assert!(observe(SINGLE,0).is_err());
    }

    #[test]
    fn gif_export_uses_the_admitted_alpha_policy_and_certifies_half_tick_ties(){
        let cancel=AtomicBool::new(false);
        let source=[vec![255,0,0,173]];
        let durations=json!([{"numerator":3,"denominator":40}]); // 7.5 cs
        let policy=json!({"palette":"median-cut","maximumSquaredColorError":1,"alpha":{"mode":"threshold","threshold":128},
            "timing":{"mode":"cumulative-round","maximumBoundaryError":{"numerator":1,"denominator":100}}});
        let observe=|bytes:&[u8]|verify_gif_export(bytes,&source,1,1,&durations,&policy,1,&mut Budget::new(1<<20,1<<20),&cancel);
        assert!(observe(SINGLE).is_err()); // 7 is odd, even though within tolerance
        let mut bytes=SINGLE.to_vec();
        bytes[23]=8; bytes[13]=254;
        let result=observe(&bytes).unwrap();
        assert_eq!(result["alphaChangedPixels"],1);
        assert_eq!(result["maximumSquaredColorError"],1);
        bytes[13]=253;
        assert!(observe(&bytes).is_err());
    }
}

pub(crate) struct GifClock{
    delays:Vec<u16>, pub duration_centiseconds:u64, pub plays:u64, pub width:u16, pub height:u16,
}
impl GifClock{
    pub(crate) fn frames(&self)->usize{self.delays.len()}
    pub(crate) fn resident_bytes(&self)->u64{(self.delays.capacity()as u64)*2+4096}
    fn frame_at(&self,milliseconds:u64)->Result<usize>{
        if self.duration_centiseconds==0{return Err("E_CLOCK: GIF has no positive presentation interval".into());}
        let elapsed=milliseconds/10;
        if self.plays>0&&self.duration_centiseconds.checked_mul(self.plays).is_some_and(|end|elapsed>=end){
            return Ok(self.delays.len()-1);
        }
        let mut clock=elapsed%self.duration_centiseconds;
        for (index,delay) in self.delays.iter().enumerate(){
            let delay=u64::from(*delay);if clock<delay{return Ok(index);}clock-=delay;
        }
        Err("E_INTEGRITY: exact GIF presentation interval coverage".into())
    }
}
/// Index only actual GIF controls and packet extents; no raster decoding or
/// retained image planes is needed to choose the presentation frame.
pub(crate) fn gif_clock(bytes:&[u8],b:&mut Budget,c:&AtomicBool)->Result<GifClock>{
    gif_clock_range(&mut SliceSource(bytes),b,c)
}
pub(crate) fn gif_clock_range(source:&mut impl ImageByteSource,b:&mut Budget,c:&AtomicBool)->Result<GifClock>{
    animation_window::indexed_gif_clock(source,b,c)
}

#[path="native_phone_apng.rs"]mod phone_apng;
pub(crate) use phone_apng::visit_ordered_apng;

/// Display the same selected timeline frame from a verified range source,
/// without staging all encoded bytes or decoding rasters after selection.
pub(crate) fn gif_preview_range(source:&mut impl ImageByteSource,milliseconds:u64,b:&mut Budget,c:&AtomicBool)->Result<RgbaImage>{
    let image=b.with_live_scope(|b|{
        let clock=gif_clock_range(source,b,c)?;
        b.charge(u64::try_from(clock.frames())?,c)?;
        let target=clock.frame_at(milliseconds)?;
        let pixels=amount(usize::from(clock.width),usize::from(clock.height))?;
        let length=source.len();
        let limits=json!({"maximumFrames":clock.frames(),"maximumFramePixels":pixels,"maximumPixels":amount(pixels,clock.frames())?,
            "maximumMetadataBytes":amount(clock.frames(),1024)?.checked_add(length).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: actual GIF metadata")?,
            "maximumEncodedFrameBytes":length});
        let mut selected=None;
        let result=animation_window::gif(source,&limits,animation_window::GifView::Playback(target),b,c,
            |image,frame,_,_|{
                if frame!=target{return Err("E_INTEGRITY: exact selected GIF presentation frame".into());}
                selected=Some(image);Err(Box::new(GifPreviewSelected))
            });
        match result{
            Err(cause) if cause.is::<GifPreviewSelected>()=>selected.ok_or_else(||"E_INVARIANT: selected native GIF frame missing".into()),
            Err(cause)=>Err(cause),
            Ok(_)=>Err("E_INTEGRITY: actual selected GIF frame was not presented".into()),
        }
    })?;
    b.charge(0,c)?;
    b.reserve(u64::from(image.width())*u64::from(image.height())*4)?;
    Ok(image)
}

#[derive(Debug)]
struct GifPreviewSelected;
impl std::fmt::Display for GifPreviewSelected{
    fn fmt(&self,f:&mut std::fmt::Formatter<'_>)->std::fmt::Result{f.write_str("selected presentation frame decoded")}
}
impl std::error::Error for GifPreviewSelected{}

/// Decode through the selected real presentation frame, keeping only the
/// compositing canvas and the selected output. Later rasters are not decoded.
pub(crate) fn gif_preview(bytes:&[u8],milliseconds:u64,b:&mut Budget,c:&AtomicBool)->Result<RgbaImage>{
    let before=b.live_bytes;
    let clock=gif_clock(bytes,b,c)?;
    b.charge(u64::try_from(clock.frames())?,c)?;
    let target=clock.frame_at(milliseconds)?;
    let pixels=amount(usize::from(clock.width),usize::from(clock.height))?;
    let limits=json!({"maximumFrames":clock.frames(),"maximumFramePixels":pixels,"maximumPixels":amount(pixels,clock.frames())?,
        "maximumMetadataBytes":amount(clock.frames(),1024)?.checked_add(bytes.len()).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: actual GIF metadata")?,
        "maximumEncodedFrameBytes":bytes.len()});
    let mut selected=None;
    let result=gif(bytes,&limits,b,c,Some(&mut |index,image,b|{
        if index==target{
            b.reserve(u64::try_from(amount(pixels,4)?)?)?;
            selected=Some(image.clone());
            return Err(Box::new(GifPreviewSelected));
        }
        Ok(())
    }));
    b.live_bytes=before;
    match result{
        Err(cause) if cause.is::<GifPreviewSelected>()=>{
            b.charge(0,c)?;
            let image=selected.ok_or("E_INTERNAL: selected native GIF frame missing")?;
            b.reserve(u64::try_from(amount(pixels,4)?)?)?;Ok(image)
        }
        Err(cause)=>Err(cause),
        Ok(_)=>Err("E_INTEGRITY: actual selected GIF frame was not presented".into()),
    }
}

#[cfg(test)]
mod native_gif_playback_tests{
    use super::*;
    #[test]
    fn native_gif_stops_on_actual_finite_clock_and_composites_only_through_the_requested_frame(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(1<<20,1<<22);
        let bytes=b"GIF89a\x01\x00\x01\x00\x80\x00\x00\xff\x00\x00\x00\x00\xff\x21\xf9\x04\x00\x07\x00\x00\x00\x2c\x00\x00\x00\x00\x01\x00\x01\x00\x00\x02\x02\x44\x01\x00\x3b";
        let clock=gif_clock(bytes,&mut b,&cancel).unwrap();
        assert_eq!(clock.duration_centiseconds,7);
        assert_eq!(clock.plays,1);
        let legacy=gif_preview(bytes,50_000,&mut b,&cancel).unwrap();
        assert_eq!(legacy.get_pixel(0,0).0,[255,0,0,255]);
        let mut range_budget=Budget::new(1<<24,1<<24);
        assert_eq!(gif_preview_range(&mut SliceSource(bytes),50_000,&mut range_budget,&cancel).unwrap(),legacy);
        assert!(gif_preview_range(&mut SliceSource(&bytes[..bytes.len()-1]),0,&mut range_budget,&cancel).is_err());
        assert!(gif_preview(&bytes[..bytes.len()-1],0,&mut b,&cancel).is_err());
    }
}

/// Bounded native playback of the same PNG-in-MOV track supported by export.
/// Only atom headers, the actual movie index and the chosen PNG sample are
/// read through the caller's authenticated resource reader.
pub(crate) fn movie_preview(mut source:impl Read+Seek,length:u64,requested:Option<u64>,track:&Value,
    max_metadata:usize,max_frame_pixels:usize,b:&mut Budget,c:&AtomicBool)->Result<(Value,Option<RgbaImage>)>{
    b.charge(0,c)?;
    let mut cursor=0u64;let mut header=None;let mut media=Vec::<(usize,usize)>::new();
    while cursor<length{
        b.charge(32,c)?;
        if cursor.checked_add(8).is_none_or(|end|end>length){return Err("E_TRUNCATED: actual movie atom header".into());}
        source.seek(SeekFrom::Start(cursor))?;let mut bytes=[0u8;8];source.read_exact(&mut bytes)?;
        let size=u64::from(u32::from_be_bytes(bytes[..4].try_into()?));
        let (extent,head)=if size==0{(length-cursor,8)}else if size==1{
            if length-cursor<16{return Err("E_TRUNCATED: actual movie extended atom header".into());}
            let mut tail=[0u8;8];source.read_exact(&mut tail)?;(u64::from_be_bytes(tail),16)
        }else{(size,8)};
        let end=cursor.checked_add(extent).filter(|n|extent>=head&&*n<=length).ok_or("E_ENCODING: actual movie atom boundary")?;
        match &bytes[4..]{
            b"moov"=>{
                let amount=usize::try_from(extent-head)?;
                if header.is_some()||amount==0||amount>max_metadata{return Err("E_LIMIT: actual bounded movie metadata".into());}
                header=Some((cursor+head,amount));
            }
            b"mdat"=>{reserve_items(&mut media,1,b)?;media.push((usize::try_from(cursor+head)?,usize::try_from(end)?));}
            b"moof"=>return Err("E_CAPABILITY: exact fragmented movie playback is not supported by this track reader".into()),
            _=>{}
        }
        cursor=end;
    }
    let (offset,amount)=header.ok_or("E_TRUNCATED: actual movie metadata not found")?;
    b.reserve(u64::try_from(amount)?.checked_add(8192).ok_or("E_LIMIT: actual movie metadata buffer")?)?;
    let mut metadata=vec![0u8;amount];source.seek(SeekFrom::Start(offset))?;
    for chunk in metadata.chunks_mut(65536){b.charge(u64::try_from(chunk.len())?,c)?;source.read_exact(chunk)?;}
    let (packets,kind)=movie_sample_table(&metadata,Atom{kind:*b"moov",start:0,end:metadata.len()},
        &media,usize::try_from(length)?,&json!({"track":track}),100_000,b,c)?;
    // The production route writes zero-based contiguous presentation clocks.
    // A genuine gap or overlap must be explicitly understood, not filled
    // with an invented frame or silently reordered.
    let mut end=Time::new(0,1)?;
    for packet in &packets{
        b.charge(128,c)?;
        let delta=packet.duration.filter(|duration|duration.n>0).ok_or("E_CLOCK: actual movie positive frame duration")?;
        if end.sub(packet.time)?.n!=0{return Err("E_CAPABILITY: actual movie timeline requires a presentation gap/overlap policy".into());}
        end=end.add(delta)?;
    }
    let to_ms=u128::try_from(end.n)?.checked_mul(1000).ok_or("E_LIMIT: actual movie duration projection")?.div_ceil(end.d);
    let extent=kind["sampleExtent"].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual movie canvas")?;
    let w=u32::try_from(extent[0].as_u64().ok_or("E_TYPE: actual movie width")?)?;
    let h=u32::try_from(extent[1].as_u64().ok_or("E_TYPE: actual movie height")?)?;
    let pixels=usize::try_from(u64::from(w)*u64::from(h))?;
    if pixels==0||pixels>max_frame_pixels{return Err("E_LIMIT: native movie frame canvas".into());}
    let view=json!({"frames":packets.len(),"width":w,"height":h,"durationMs":u64::try_from(to_ms)?,
        "duration":end.value()?,"codec":"png","playCount":1,"track":kind["track"]});
    let image=if let Some(milliseconds)=requested{
        let at=Time::new(i128::from(milliseconds),1000)?;
        let mut selected=packets.first().ok_or("E_ENCODING: actual movie has no samples")?;
        for packet in &packets{
            b.charge(64,c)?;
            if at.sub(packet.time)?.n<0{break;}
            selected=packet;
        }
        if selected.size>max_metadata{return Err("E_LIMIT: actual compressed movie sample extent".into());}
        b.reserve(u64::try_from(selected.size)?)?;
        let mut bytes=vec![0u8;selected.size];source.seek(SeekFrom::Start(u64::try_from(selected.start)?))?;
        for chunk in bytes.chunks_mut(65536){b.charge(u64::try_from(chunk.len())?,c)?;source.read_exact(chunk)?;}
        Some(decode_image(&bytes,image::ImageFormat::Png,pixels,pixels,Some((w,h)),b,c)?)
    }else{None};
    Ok((view,image))
}

/// Independently reopen actual private PNG-in-MOV track bytes. Sample hashes
/// come from authenticated original frame artifacts, not the sample writer.
pub(crate) fn observe_private_movie(writer:&mut crate::operative::tasks::TaskOutputWriter,
    expected:&[[u8;32]],schedule:&Value,canvas:(u32,u32),frame_cap:usize,maximum_metadata:usize,
    b:&mut crate::operative::Budget<'_>)->Result<Value>{
    use sha2::{Digest,Sha256};
    let length=writer.written_extent();
    let mut where_at=0u64;let mut clock=None;let mut payload=Vec::new();
    while where_at<length{
        let mut header=[0u8;8];writer.observe_range(where_at,&mut header,b)?;
        let marker=u32::from_be_bytes(header[..4].try_into()?);
        let (size,start)=match marker{
            0=>(length-where_at,8),1=>{let mut wide=[0u8;8];writer.observe_range(where_at+8,&mut wide,b)?;(u64::from_be_bytes(wide),16)},
            _=>(u64::from(marker),8),
        };
        let end=where_at.checked_add(size).filter(|end|size>=start&&*end<=length).ok_or("E_EXPORT: independent MOV atom range")?;
        match &header[4..]{
            b"moov" if clock.is_none()&&size>start=>clock=Some((where_at+start,usize::try_from(size-start)?)),
            b"mdat" if payload.is_empty()=>payload.push((usize::try_from(where_at+start)?,usize::try_from(end)?)),
            b"ftyp" if where_at==0=>{},
            _=>return Err("E_EXPORT: unexpected private MOV atom or repeated track metadata".into()),
        }
        where_at=end;
    }
    let (begin,size)=clock.filter(|(_,size)|*size<=maximum_metadata).ok_or("E_EXPORT: independently bounded MOV metadata")?;
    if payload.len()!=1{return Err("E_EXPORT: exact single private MOV payload".into());}
    let memory=b.limits.memory_bytes.checked_sub(u64::try_from(size)?).ok_or("E_RESOURCE_EXHAUSTED: private MOV metadata resident")?;
    let old=b.limits.memory_bytes;
    b.limits.memory_bytes=memory;
    let observed=(||->Result<Value>{
        let mut header=vec![0u8;size];
        for (i,chunk) in header.chunks_mut(65536).enumerate(){writer.observe_range(begin+u64::try_from(i)?*65536,chunk,b)?;}
        let mut numeric=crate::owned_inference::Budget::new(memory,b.limits.work.saturating_sub(b.work));
        let parsed=movie_sample_table(&header,Atom{kind:*b"moov",start:0,end:header.len()},&payload,usize::try_from(length)?,
            &json!({}),expected.len(),&mut numeric,b.cancellation());
        b.charge(numeric.work,0)?;
        let(packets,metadata)=parsed?;
        if packets.len()!=expected.len()||metadata["sampleExtent"]!=json!([canvas.0,canvas.1]){
            return Err("E_EXPORT: private MOV frame count or geometry changed".into());
        }
        let durations=schedule.as_array().filter(|v|v.len()==expected.len()).ok_or("E_TYPE: actual exact schedule")?;
        let mut sequence=Time::new(0,1)?;
        let scratch=memory.checked_sub(numeric.live_bytes).ok_or("E_RESOURCE_EXHAUSTED: simultaneous MOV sample and metadata")?;
        let mut expected_offset=payload[0].0;
        for ((packet,duration),hash) in packets.iter().zip(durations).zip(expected){
            let(n,d)=crate::owned_codec::rational(duration)?;
            let exact=Time::new(i128::from(n),u128::from(d))?;
            if packet.time.sub(sequence)?.n!=0||packet.duration.map(|value|value.sub(exact)).transpose()?.is_none_or(|value|value.n!=0){
                return Err("E_EXPORT: private MOV actual sample clock differs".into());
            }
            if packet.start!=expected_offset||packet.size==0||packet.size>frame_cap||
                u64::try_from(packet.size)?.checked_mul(2).is_none_or(|cost|cost>scratch){
                return Err("E_EXPORT: private MOV sample extent or order changes source coverage".into());
            }
            let mut raw=vec![0u8;packet.size];
            for (i,chunk) in raw.chunks_mut(65536).enumerate(){
                writer.observe_range(u64::try_from(packet.start)?+u64::try_from(i)?*65536,chunk,b)?;
            }
            b.charge(u64::try_from(raw.len())?.div_ceil(16)+1,0)?;
            if <[u8;32]>::from(Sha256::digest(&raw))!=*hash{return Err("E_EXPORT: private MOV changed actual retained PNG samples".into());}
            let pixels=(canvas.0 as usize).checked_mul(canvas.1 as usize).ok_or("E_LIMIT: actual MOV canvas")?;
            let mut decoder=crate::owned_inference::Budget::new(scratch-u64::try_from(raw.len())?,b.limits.work.saturating_sub(b.work));
            let image=decode_image(&raw,image::ImageFormat::Png,pixels,pixels,Some(canvas),&mut decoder,b.cancellation());
            b.charge(decoder.work,0)?;
            if image?.dimensions()!=canvas{return Err("E_EXPORT: decoded private MOV raster extent differs".into());}
            expected_offset=expected_offset.checked_add(packet.size).ok_or("E_LIMIT: complete private movie coverage")?;
            sequence=sequence.add(exact)?;
        }
        if expected_offset!=payload[0].1{return Err("E_EXPORT: unreferenced private MOV raster bytes".into());}
        Ok(json!({"frames":packets.len(),"exactClock":true,"decodedRasterSamples":true,
            "originalFrameDigestMatch":true,"geometry":metadata,"completePayloadCoverage":true}))
    })();
    b.limits.memory_bytes=old;observed
}
