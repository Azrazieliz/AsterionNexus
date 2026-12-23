//! Optional RIFF container framing for an already admitted E05 grid.
//! Preserve the data chunk's PCM count and all measured DSP results.
use crate::Result;
use serde_json::{json,Value};

pub(super) fn align_grid(grid:&mut Value)->Result<()> {
    let mut header:Vec<u8>=serde_json::from_value(grid["header"].take())?;
    if header.len()!=44||&header[..4]!=b"RIFF"||&header[8..16]!=b"WAVEfmt "||
        &header[16..22]!=&[16,0,0,0,1,0]||&header[34..40]!=b"\x18\x00data"{
        return Err("E_INTEGRITY: exact native Sound PCM24 grid header required".into());
    }
    let payload=u32::from_le_bytes(header[40..44].try_into()?);
    let riff=u32::from_le_bytes(header[4..8].try_into()?);
    let align=u16::from_le_bytes(header[32..34].try_into()?);
    let channels=u16::from_le_bytes(header[22..24].try_into()?);
    let rate=u32::from_le_bytes(header[24..28].try_into()?);
    let clock=u32::from_le_bytes(header[28..32].try_into()?);
    if payload==0||align==0||channels.checked_mul(3)!=Some(align)||rate==0||
        rate.checked_mul(u32::from(align))!=Some(clock)||payload%u32::from(align)!=0||payload.checked_add(36)!=Some(riff){
        return Err("E_INTEGRITY: complete native Sound frames and RIFF extent required".into());
    }
    let padded=riff.checked_add(payload&1).ok_or("E_LIMIT: aligned Sound WAV extent")?;
    header[4..8].copy_from_slice(&padded.to_le_bytes());
    grid["header"]=json!(header);
    Ok(())
}

#[cfg(test)]
mod tests{
    use super::*;
    fn legacy(frames:u32,channels:u16)->Vec<u8>{
        let stride=channels*3;
        let size=frames*u32::from(stride);
        let mut h=b"RIFF".to_vec();
        h.extend((size+36).to_le_bytes());h.extend(b"WAVEfmt ");
        h.extend(16u32.to_le_bytes());h.extend(1u16.to_le_bytes());h.extend(channels.to_le_bytes());
        h.extend(16000u32.to_le_bytes());h.extend((16000*u32::from(stride)).to_le_bytes());
        h.extend(stride.to_le_bytes());h.extend(24u16.to_le_bytes());
        h.extend(b"data");h.extend(size.to_le_bytes());h
    }
    #[test]
    fn one_mono_pad_does_not_change_the_pcm_extent()->Result<()>{
        let mut grid=json!({"header":legacy(3,1),"ends":[3]});
        align_grid(&mut grid)?;
        let h:Vec<u8>=serde_json::from_value(grid["header"].clone())?;
        assert_eq!(&h[4..8],&46u32.to_le_bytes());
        assert_eq!(&h[40..44],&9u32.to_le_bytes());
        assert_eq!(grid["ends"],json!([3]));
        Ok(())
    }
    #[test]
    fn stereo_header_stays_exact_and_wrong_extents_are_rejected()->Result<()>{
        let header=legacy(3,2);
        let mut grid=json!({"header":header});
        let original=grid.clone();
        align_grid(&mut grid)?;
        assert_eq!(grid,original);
        let mut bad=legacy(3,1);
        bad[4]=44;
        assert!(align_grid(&mut json!({"header":bad})).is_err());
        Ok(())
    }
}
