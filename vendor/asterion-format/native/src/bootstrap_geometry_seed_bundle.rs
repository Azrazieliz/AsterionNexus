//! Versioned fresh E03 definitions. Connector-sized pieces are one exact
//! gzip bitstream; no concatenated compressed allocation and no older
//! edition's signed source is changed by a new curriculum.
use crate::{Result,operative::Budget};
use sha2::{Digest,Sha256};
use std::io::{self,Read};

struct Part { bytes:&'static [u8],length:usize,sha256:&'static str }
struct Bundle {
    parts:&'static [Part],compressed_length:usize,compressed_sha256:&'static str,
    raw_length:usize,raw_sha256:&'static str,
}
static PROFESSIONAL:Bundle=include!("geometry_training_seed_professional_reference_v1.rs");
static LARGE:Bundle=include!("geometry_training_seed_large_reference_v1.rs");
static STUDIO:Bundle=include!("geometry_training_seed_studio_reference_v1.rs");

struct Reader{parts:&'static [Part],part:usize,offset:usize}
impl Read for Reader{
    fn read(&mut self,out:&mut [u8])->io::Result<usize>{
        let mut written=0usize;
        while written<out.len()&&self.part<self.parts.len(){
            let source=self.parts[self.part].bytes;
            let n=(source.len()-self.offset).min(out.len()-written);
            out[written..written+n].copy_from_slice(&source[self.offset..self.offset+n]);
            self.offset+=n;written+=n;
            if self.offset==source.len(){self.part+=1;self.offset=0;}
        }
        Ok(written)
    }
}
pub(super) fn load(tier:&str,limit:u64,b:&mut Budget<'_>)->Result<Vec<u8>>{
    let bundle=match tier{
        "professional-reference-v1"=>&PROFESSIONAL,
        "large-reference-v1"=>&LARGE,
        "studio-reference-v1"=>&STUDIO,
        _=>return Err("E_TYPE: versioned E03 reference source".into()),
    };
    if bundle.raw_length as u64>limit||bundle.parts.is_empty(){
        return Err("E_INTEGRITY: exact E03 reference source extent".into());
    }
    let mut total=0usize;let mut combined=Sha256::new();
    for (i,part) in bundle.parts.iter().enumerate(){
        b.check()?;
        if part.bytes.len()!=part.length||part.length==0||part.length>1<<20||
            i+1<bundle.parts.len()&&part.length!=1<<20{
            return Err("E_INTEGRITY: exact ordered E03 compressed source segment layout".into());
        }
        total=total.checked_add(part.length).ok_or("E_LIMIT: actual E03 compressed extent")?;
        b.charge(part.length as u64,0)?;
        if format!("{:x}",Sha256::digest(part.bytes))!=part.sha256{return Err("E_INTEGRITY: E03 compressed segment digest".into());}
        combined.update(part.bytes);
    }
    if total!=bundle.compressed_length||format!("{:x}",combined.finalize())!=bundle.compressed_sha256{
        return Err("E_INTEGRITY: ordered E03 compressed source digest".into());
    }
    let reader=Reader{parts:bundle.parts,part:0,offset:0};
    let mut raw=Vec::new();raw.try_reserve_exact(bundle.raw_length)?;raw.resize(bundle.raw_length,0);
    // Exact decompression into the one final source vector. A one-byte
    // terminal probe verifies there is no expansion beyond that vector.
    // Check cancellation and update the digest in actual bounded spans.
    let mut decoder=flate2::read::GzDecoder::new(reader);
    let mut digest=Sha256::new();
    for span in raw.chunks_mut(1<<20){
        b.check()?;decoder.read_exact(span)?;b.charge(span.len()as u64,0)?;digest.update(&*span);
    }
    let mut extra=[0u8;1];
    if decoder.read(&mut extra)?!=0||format!("{:x}",digest.finalize())!=bundle.raw_sha256{
        return Err("E_INTEGRITY: exact versioned E03 decompressed source".into());
    }
    Ok(raw)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn reader_crosses_piece_boundaries_without_an_assembled_buffer(){
        static PARTS:&[Part]=&[Part{bytes:b"ab",length:2,sha256:""},Part{bytes:b"cdef",length:4,sha256:""},Part{bytes:b"g",length:1,sha256:""}];
        let mut reader=Reader{parts:PARTS,part:0,offset:0};
        let mut first=[0u8;3];assert_eq!(reader.read(&mut first).unwrap(),3);assert_eq!(&first,b"abc");
        let mut rest=[0u8;8];assert_eq!(reader.read(&mut rest).unwrap(),4);assert_eq!(&rest[..4],b"defg");
        assert_eq!(reader.read(&mut rest).unwrap(),0);
    }
}
