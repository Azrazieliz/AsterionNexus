//! Pre-allocation proofs for the ordinary pinned Symphonia 0.5.5
//! elementary ADTS and MPA demuxers. No decoded samples, timestamps or
//! metadata from this framing pass are used as output authority.
use crate::{owned_inference::Budget,Result};
use std::{io,sync::atomic::AtomicBool};
use symphonia::core::{
    io::{MediaSourceStream,ReadBytes,SeekBuffered},
    probe::{Instantiate,Probe},
};

pub(super) const ADTS_MAX:usize=(1<<13)-1-7; // 13-bit frame extent minus the fixed header.
const MPA_MAX:usize=2881; // Worst admitted Layer II frame, including header at 8 kHz.

fn byte(source:&mut impl ReadBytes,b:&mut Budget,c:&AtomicBool)->Result<Option<u8>>{
    b.charge(1,c)?;
    match source.read_u8(){
        Ok(value)=>Ok(Some(value)),
        Err(error)if error.kind()==io::ErrorKind::UnexpectedEof=>Ok(None),
        Err(error)=>Err(error.into()),
    }
}
fn admit(bytes:usize,cap:usize)->Result<()>{
    if bytes>cap{return Err("E_BUDGET: actual original elementary audio packet extent".into());}
    Ok(())
}
fn skip(source:&mut impl ReadBytes,bytes:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    b.charge(u64::try_from(bytes)?.div_ceil(16)+1,c)?;
    match source.ignore_bytes(u64::try_from(bytes)?){
        Ok(())=>Ok(true),
        Err(error)if error.kind()==io::ErrorKind::UnexpectedEof=>Ok(false),
        Err(error)=>Err(error.into()),
    }
}

fn adts(source:&mut impl ReadBytes,cap:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    loop{
        let mut sync=0u16;
        // The locked demuxer admits exactly FFF1 even after resync. Do
        // not extend its MPEG-version, protection or raw-block semantics.
        while sync!=0xfff1{
            let Some(value)=byte(source,b,c)?else{return Ok(())};
            sync=(sync<<8)|u16::from(value);
        }
        let mut tail=[0u8;5];
        match source.read_buf_exact(&mut tail){
            Ok(())=>{},
            Err(error)if error.kind()==io::ErrorKind::UnexpectedEof=>return Ok(()),
            Err(error)=>return Err(error.into()),
        }
        if (tail[0]>>2)&15>=13||tail[4]&3!=0{return Err("E_MEDIA: pinned ADTS rate or access-unit framing".into());}
        let coded=(usize::from(tail[1]&3)<<11)|(usize::from(tail[2])<<3)|usize::from(tail[3]>>5);
        let payload=coded.checked_sub(7).ok_or("E_MEDIA: pinned ADTS frame extent")?;
        admit(payload,cap)?;
        if !skip(source,payload,b,c)?{return Ok(());}
    }
}

#[derive(Clone,Copy)]
struct Mpa{bytes:usize,version:u32,layer:u32,rate:u32,mono:bool}
impl Mpa{
    fn similar(self,other:Self)->bool{
        (self.version,self.layer,self.rate,self.mono)==(other.version,other.layer,other.rate,other.mono)
    }
}
fn quick_mpa(word:u32)->bool{
    word&0xffe0_0000==0xffe0_0000&&(word>>19)&3!=1&&(word>>17)&3!=0&&
        (word>>12)&15!=15&&(word>>10)&3!=3
}
fn mpa_fields(word:u32)->Option<Mpa>{
    // These are the locked demuxer's tenable indexed rates and ISO slot
    // sizes; free-format and reserved input are not admitted by that codec.
    const V1L1:[u32;15]=[0,32,64,96,128,160,192,224,256,288,320,352,384,416,448];
    const V1L2:[u32;15]=[0,32,48,56,64,80,96,112,128,160,192,224,256,320,384];
    const V1L3:[u32;15]=[0,32,40,48,56,64,80,96,112,128,160,192,224,256,320];
    const V2L1:[u32;15]=[0,32,48,56,64,80,96,112,128,144,160,176,192,224,256];
    const V2L23:[u32;15]=[0,8,16,24,32,40,48,56,64,80,96,112,128,144,160];
    if !quick_mpa(word){return None;}
    let(version,layer,rate_index,bit_index)=((word>>19)&3,(word>>17)&3,((word>>10)&3)as usize,((word>>12)&15)as usize);
    if bit_index==0{return None;}
    let rate=(match version{3=>[44100,48000,32000],2=>[22050,24000,16000],_=>[11025,12000,8000]})[rate_index];
    let table=match(version,layer){(3,3)=>V1L1,(3,2)=>V1L2,(3,1)=>V1L3,(_,3)=>V2L1,_=>V2L23};
    let kbps=table[bit_index];
    let mono=(word>>6)&3==3;
    if layer==2&&((mono&&matches!(kbps,224|256|320|384))||(!mono&&matches!(kbps,32|48|56|80))){return None;}
    // Header layer codes 3/2/1 denote Layer I/II/III respectively.
    let(factor,slot)=match layer{3=>(12,4),2=>(144,1),_ if version==3=>(144,1),_=>(72,1)};
    let padding=if word&0x200!=0{1}else{0};
    let bytes=(factor*kbps*1000/rate+padding)*slot;
    Some(Mpa{bytes:bytes as usize,version,layer,rate,mono})
}
fn mpa_header(source:&mut impl ReadBytes,b:&mut Budget,c:&AtomicBool)->Result<Option<Mpa>>{
    let mut word=0u32;
    while let Some(value)=byte(source,b,c)?{
        word=(word<<8)|u32::from(value);
        if !quick_mpa(word){continue;}
        if let Some(header)=mpa_fields(word){return Ok(Some(header));}
        // A quick candidate whose complete parse failed restarts the
        // pinned sync routine from its current cursor, not overlapping it.
        word=0;
    }
    Ok(None)
}
fn mpa(source:&mut MediaSourceStream,cap:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let mut first=true;
    while let Some(header)=mpa_header(source,b,c)?{
        admit(header.bytes,cap)?;
        let frame_start=source.pos().checked_sub(4).ok_or("E_INTEGRITY: pinned MPEG header position")?;
        if !skip(source,header.bytes-4,b,c)?{return Ok(());}
        if first{
            // The pinned constructor first checks the next frame before
            // accepting its initial candidate. A rejected candidate moves
            // to its second byte; later next_packet never does this rewind.
            let after=source.pos();
            match source.read_be_u32(){
                Ok(next)if mpa_fields(next).is_none_or(|next|!header.similar(next))=>{
                    if source.seek_buffered(frame_start+1)!=frame_start+1{return Err("E_INTEGRITY: MPEG initial resync rewind".into());}
                    continue;
                }
                Ok(_)=>{},
                Err(error)if error.kind()==io::ErrorKind::UnexpectedEof=>{},
                Err(error)=>return Err(error.into()),
            }
            if source.seek_buffered(after)!=after{return Err("E_INTEGRITY: MPEG frame lookahead rewind".into());}
            first=false;
        }
    }
    Ok(())
}

pub(super) fn preadmit(probe:&Probe,source:&mut MediaSourceStream,len:u64,cap:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    if cap>=ADTS_MAX{return Ok(());}
    // Probe::next identifies the exact pinned marker and rewinds to it
    // without calling FormatReader::try_new or allocating any audio packet.
    b.charge(len.saturating_sub(source.pos()).min(1<<20).div_ceil(16)+64,c)?;
    if !matches!(probe.next(source)?,Instantiate::Format(_)){return Err("E_INTEGRITY: elementary audio probe selected metadata".into());}
    let start=source.pos();let marker=source.read_be_u16()?;
    if source.seek_buffered(start)!=start{return Err("E_INTEGRITY: elementary audio marker rewind".into());}
    // FFF1 is the only ADTS descriptor marker and cannot be an MPA
    // descriptor marker (its layer bits are reserved). No MIME guessing.
    if marker==0xfff1{adts(source,cap,b,c)}else if cap<MPA_MAX{mpa(source,cap,b,c)}else{Ok(())}
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::io::Cursor;
    use symphonia::default::formats::{AdtsReader,MpaReader};
    fn scope(raw:&[u8],cap:usize)->Result<()>{
        let mut source=MediaSourceStream::new(Box::new(Cursor::new(raw.to_vec())),Default::default());
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(1<<20,10_000_000);
        let mut probe=Probe::default();probe.register_all::<AdtsReader>();probe.register_all::<MpaReader>();
        preadmit(&probe,&mut source,raw.len()as u64,cap,&mut b,&cancel)
    }
    #[test]fn sample_low_signed_caps_apply_before_demux_for_adts_and_mpa()->Result<()>{
        let adts=[0xff,0xf1,0x50,0x80,0x01,0x9f,0xfc,10,20,30,40,50].repeat(2);
        scope(&adts,5)?;
        assert!(scope(&adts,4).unwrap_err().to_string().contains("elementary audio packet extent"));
        let mut frame=vec![0xff,0xfb,0x90,0x64];frame.resize(417,0);
        let mpa=frame.repeat(2);
        scope(&mpa,417)?;
        assert!(scope(&mpa,416).unwrap_err().to_string().contains("elementary audio packet extent"));
        let worst=mpa_fields(0xffe5_ea00).ok_or("MPEG 2.5 indexed layer II fixture")?;
        assert_eq!(worst.bytes,MPA_MAX);
        Ok(())
    }
}
