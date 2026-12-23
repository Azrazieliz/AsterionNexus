//! Studio's progressive publication format: straight RGBA8, non-interlaced,
//! filter 0, one zlib stream. Certify pixel identity, not the byte choices
//! of Android's deflater. Never accept an ancillary transform or a prefix.
use super::{Budget,File,Read,Result,Seek,Sha256,Size,Write};
use sha2::Digest;
use flate2::{Compression,Decompress,FlushDecompress,Status,write::ZlibEncoder};
use std::io::{self,BufWriter};

const BLOCK:usize=65536;
const SIGNATURE:&[u8;8]=b"\x89PNG\r\n\x1a\n";

fn crc(ty:&[u8],body:&[u8])->u32{
    const TABLE:[u32;256]={
        let mut t=[0;256];let mut i=0;
        while i<256{
            let mut v=i as u32;let mut k=0;
            while k<8{v=(v>>1)^(0xedb88320*(v&1));k+=1;}
            t[i]=v;i+=1;
        }
        t
    };
    let mut val=u32::MAX;
    for &byte in ty.iter().chain(body){val=TABLE[((val as u8)^byte)as usize]^(val>>8);}
    !val
}

fn header([w,h]:Size)->[u8;13]{
    let mut out=[0;13];out[..4].copy_from_slice(&(w as u32).to_be_bytes());
    out[4..8].copy_from_slice(&(h as u32).to_be_bytes());out[8]=8;out[9]=6;
    out
}

fn extent([w,h]:Size)->u64{
    let filtered=(w as u64*4+1)*h as u64;
    filtered+filtered/32+65536
}

struct Chunks<'a,W>{out:&'a mut W,written:u64,limit:u64}
impl<W:Write> Chunks<'_,W>{
    fn emit(&mut self,kind:&[u8;4],data:&[u8])->io::Result<()>{
        let add=data.len()as u64+12;
        if data.len()>BLOCK||add>self.limit-self.written{
            return Err(io::Error::new(io::ErrorKind::InvalidData,"PNG exceeds booked output"))
        }
        self.out.write_all(&(data.len()as u32).to_be_bytes())?;
        self.out.write_all(kind)?;self.out.write_all(data)?;
        self.out.write_all(&crc(kind,data).to_be_bytes())?;
        self.written+=add;Ok(())
    }
}
impl<W:Write> Write for Chunks<'_,W>{
    fn write(&mut self,data:&[u8])->io::Result<usize>{
        for block in data.chunks(BLOCK){self.emit(b"IDAT",block)?;}
        Ok(data.len())
    }
    fn flush(&mut self)->io::Result<()>{self.out.flush()}
}

fn encode(input:&mut impl Read,out:&mut impl Write,frame:Size,b:&mut Budget<'_>)->Result<u64>{
    let [w,h]=frame;
    let mut chunks=Chunks{out,written:8,limit:extent(frame)};
    chunks.out.write_all(SIGNATURE)?;
    chunks.emit(b"IHDR",&header(frame))?;
    let mut stream=ZlibEncoder::new(BufWriter::with_capacity(BLOCK,chunks),Compression::default());
    let mut buf=vec![0;BLOCK];
    for _ in 0..h{
        stream.write_all(&[0])?;
        let mut left=w*4;
        while left>0{
            let n=left.min(BLOCK);left-=n;
            b.charge(96*n as u64,n as u64)?;
            input.read_exact(&mut buf[..n])?;stream.write_all(&buf[..n])?;
        }
    }
    let mut chunks=stream.finish()?.into_inner().map_err(|e|e.into_error())?;
    chunks.emit(b"IEND",&[])?;chunks.flush()?;
    Ok(chunks.written)
}

struct Scan{
    pixels:Sha256,remaining:u64,line:usize,at:usize,
}
impl Scan{
    fn take(&mut self,mut data:&[u8],b:&mut Budget<'_>)->Result<()>{
        b.charge(24*data.len()as u64,0)?;
        self.remaining=self.remaining.checked_sub(data.len()as u64).ok_or("E_SHAPE: excess PNG scanlines")?;
        while !data.is_empty(){
            if self.at==0{
                if data[0]!=0{return Err("E_TYPE: unexpected PNG predictor".into())}
                self.at=1;data=&data[1..];
            }
            let n=(self.line-self.at).min(data.len());
            self.pixels.update(&data[..n]);data=&data[n..];
            self.at=(self.at+n)%self.line;
        }
        Ok(())
    }
}

fn reopen(input:&mut impl Read,frame:Size,length:u64,expected:&str,b:&mut Budget<'_>)->Result<String>{
    if length>extent(frame)||length<57{return Err("E_SHAPE: PNG extent".into())}
    let mut hash=Sha256::new();let mut remaining=length;
    let mut get=|dst:&mut [u8],b:&mut Budget<'_>|->Result<()>{
        remaining=remaining.checked_sub(dst.len()as u64).ok_or("E_INTEGRITY: incomplete PNG chunk")?;
        b.charge(48*dst.len()as u64,dst.len()as u64)?;
        input.read_exact(dst)?;hash.update(dst);Ok(())
    };
    let mut sig=[0;8];get(&mut sig,b)?;
    if &sig!=SIGNATURE{return Err("E_TYPE: PNG signature".into())}
    let mut decoder=Decompress::new(true);let mut complete=false;
    let mut packed=vec![0;BLOCK];let mut raw=vec![0;BLOCK];
    let line=frame[0]*4+1;
    let mut scan=Scan{pixels:Sha256::new(),remaining:line as u64*frame[1]as u64,line,at:0};
    let mut first=true;
    loop{
        let mut info=[0;8];get(&mut info,b)?;
        let n=u32::from_be_bytes(info[..4].try_into()?)as usize;
        let body=packed.get_mut(..n).ok_or("E_LIMIT: oversized PNG block")?;
        get(body,b)?;let mut sum=[0;4];get(&mut sum,b)?;
        if crc(&info[4..],body)!=u32::from_be_bytes(sum){return Err("E_INTEGRITY: PNG chunk CRC".into())}
        if first{
            if &info[4..]!=b"IHDR"||body!=header(frame).as_slice(){return Err("E_SHAPE: changed frame encoding".into())}
            first=false;continue
        }
        let last=&info[4..]==b"IEND";
        if last&&n!=0||!last&&(&info[4..]!=b"IDAT"||n==0||complete){
            return Err("E_TYPE: unexpected PNG chunk or extra zlib stream".into())
        }
        let mut pos=0;
        while !complete&&(last||pos<n){
            let before=decoder.total_in();let previous=decoder.total_out();
            let mode=if last{FlushDecompress::Finish}else{FlushDecompress::None};
            let state=decoder.decompress(&body[pos..],&mut raw,mode).map_err(|_|"E_INTEGRITY: PNG zlib")?;
            pos+=usize::try_from(decoder.total_in()-before)?;
            let added=usize::try_from(decoder.total_out()-previous)?;
            scan.take(&raw[..added],b)?;
            complete=state==Status::StreamEnd;
            if !complete&&before==decoder.total_in()&&added==0{return Err("E_INTEGRITY: short PNG stream".into())}
        }
        if pos!=n{return Err("E_INTEGRITY: unused compressed PNG suffix".into())}
        if last{break}
    }
    if remaining!=0||!complete||scan.remaining!=0||scan.at!=0||format!("{:x}",scan.pixels.finalize())!=expected{
        return Err("E_INTEGRITY: progressive export differs from observed raster".into())
    }
    Ok(format!("{:x}",hash.finalize()))
}

/// Both files are unlinked review scratch. Reuse the idle prior level;
/// neither a new file lease nor an in-memory full frame is necessary.
pub(super) fn verify(raster:&mut File,spare:&mut File,frame:Size,sha:&str,b:&mut Budget<'_>)->Result<(String,u64)>{
    if raster.metadata()?.len()!=frame[0]as u64*frame[1]as u64*4{return Err("E_SHAPE: progressive raster size".into())}
    raster.rewind()?;spare.set_len(0)?;spare.rewind()?;
    let len=encode(raster,spare,frame,b)?;
    spare.sync_data()?;spare.rewind()?;
    if spare.metadata()?.len()!=len{return Err("E_INTEGRITY: progressive PNG size".into())}
    Ok((reopen(spare,frame,len,sha,b)?,len))
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]
    fn a_complete_reopened_raster_is_required(){
        let cancel=AtomicBool::new(false);
        let mut meter=Budget::new(crate::operative::Limits{work:1<<32,..Default::default()},&cancel);
        let mut state=1u32;
        let pixels:Vec<u8>=(0..513*129*4).map(|_|{
            state=state.wrapping_mul(1664525).wrapping_add(1013904223);(state>>24)as u8
        }).collect();
        let mut png=vec![];let shape=[513,129];
        let n=encode(&mut pixels.as_slice(),&mut png,shape,&mut meter).unwrap();
        assert_eq!(n,png.len()as u64);
        let expected=format!("{:x}",Sha256::digest(&pixels));
        let mut check=|data:&[u8],frame,digest:&str|reopen(&mut &data[..],frame,data.len()as u64,digest,&mut meter);
        assert_eq!(check(&png,shape,&expected).unwrap(),format!("{:x}",Sha256::digest(&png)));
        assert!(check(&png,[129,513],&expected).is_err());
        assert!(check(&png,shape,&"0".repeat(64)).is_err());
        assert!(check(&png[..png.len()-1],shape,&expected).is_err());
        png.push(0);assert!(check(&png,shape,&expected).is_err());png.pop();
        png[41]^=1;assert!(check(&png,shape,&expected).is_err());
    }
}
