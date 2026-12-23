//! Shared APNG byte construction. Ordinary native animation retains its
//! tagged vector format. Long Studio takes use the same frame packets,
//! streamed one at a time into a private, untagged RGBA8 file.
use super::{compressed_rows,png_chunk,png_header,Result};

pub(crate) fn begin(width:usize,height:usize,count:usize,plays:u32,tagged:bool)->Result<Vec<u8>>{
    let mut out=b"\x89PNG\r\n\x1a\n".to_vec();
    png_chunk(&mut out,b"IHDR",&png_header(width,height)?)?;
    if tagged{png_chunk(&mut out,b"sRGB",&[0])?;}
    let mut control=Vec::new();
    control.extend_from_slice(&u32::try_from(count)?.to_be_bytes());
    control.extend_from_slice(&plays.to_be_bytes());
    png_chunk(&mut out,b"acTL",&control)?;
    Ok(out)
}

pub(crate) fn frame(out:&mut Vec<u8>,index:usize,rgba:&[u8],width:usize,height:usize,delay:[u16;2])->Result<()>{
    let ordinal=u32::try_from(index)?.checked_mul(2).ok_or("E_LIMIT: APNG sequence")?;
    let mut f=Vec::with_capacity(26);
    f.extend_from_slice(&ordinal.saturating_sub(1).to_be_bytes());
    f.extend_from_slice(&u32::try_from(width)?.to_be_bytes());
    f.extend_from_slice(&u32::try_from(height)?.to_be_bytes());
    f.extend_from_slice(&[0;8]);
    f.extend_from_slice(&delay[0].to_be_bytes());
    f.extend_from_slice(&delay[1].to_be_bytes());
    f.extend_from_slice(&[0,0]);
    png_chunk(out,b"fcTL",&f)?;
    let data=compressed_rows(rgba,width,height)?;
    if index==0{png_chunk(out,b"IDAT",&data)?;}
    else{
        let mut record=ordinal.to_be_bytes().to_vec();
        record.extend(data);
        png_chunk(out,b"fdAT",&record)?;
    }
    Ok(())
}

pub(crate) fn end(out:&mut Vec<u8>)->Result<()>{png_chunk(out,b"IEND",&[])}
