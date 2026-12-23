//! Decode the precise Knowledge audio original incrementally, preserving
//! stereo and codec trim. The output clock is shared with the PNG movie.
use super::*;
use crate::owned_codec::MovieMix;
use std::io::{BufWriter, ErrorKind};
use symphonia::core::{
    audio::SampleBuffer,
    codecs::{DecoderOptions,CODEC_TYPE_NULL},
    errors::Error,
    formats::FormatOptions,
    io::MediaSourceStream,
    probe::Hint,
};

const RATE:u32=48_000;
pub(super) fn write(src:&Sources<'_>, file:&mut File, offset:u64, duration_us:u64) -> Result<Option<MovieMix>> {
    let Some(audio)=src.k.get("audio").filter(|v|!v.is_null() && **v!=false) else{return Ok(None);};
    let original=src.original(audio)?;
    let stream=MediaSourceStream::new(Box::new(File::open(original)?),Default::default());
    let options=FormatOptions{enable_gapless:true,..Default::default()};
    let mut format=symphonia::default::get_probe().format(&Hint::new(),stream,&options,&Default::default())?.format;
    let track=audio.get("track").or_else(||src.k.get("audioTrack")).map(|id|
        id.as_u64().ok_or("E_TYPE: expected audio track id")).transpose()?;
    let mut tracks=format.tracks().iter().filter(|t|t.codec_params.codec!=CODEC_TYPE_NULL &&
        track.is_none_or(|id|u64::from(t.id)==id));
    let selected=tracks.next().ok_or("E_INPUT: no such audio track")?;
    if tracks.next().is_some(){return Err("E_INPUT: select an exact audio track".into());}
    let id=selected.id;
    let mut decoder_options=DecoderOptions::default();
    decoder_options.verify=true;
    let mut decoder=symphonia::default::get_codecs().make(&selected.codec_params,&decoder_options)?;
    let total=u32::try_from((u128::from(duration_us)*u128::from(RATE)).div_ceil(1_000_000))?;
    let offset_ms=number(src.k,"audioOffsetMs",0.,0.,duration_us as f64/1000.)?;
    let trim_ms=number(src.k,"audioStartMs",0.,0.,u32::MAX as f64)?;
    let gain=number(src.k,"audioGain",1.,0.,32.)? as f32;
    let mut written=(offset_ms*RATE as f64/1000.).round() as u32;
    let initial=written;
    let mut out=BufWriter::new(file);
    for _ in 0..written {out.write_all(&[0;4])?;}
    let mut layout=None;
    let mut seen=0u64;
    let mut prior=None::<[f32;2]>;
    let mut next=0u64;
    while written<total {
        let packet=match format.next_packet() {
            Ok(p)=>p,
            Err(Error::IoError(e)) if e.kind()==ErrorKind::UnexpectedEof=>break,
            Err(e)=>return Err(e.into()),
        };
        if packet.track_id()!=id{continue;}
        let decoded=decoder.decode(&packet)?;
        let spec=*decoded.spec();
        let channels=spec.channels.count();
        if !(1..=2).contains(&channels) || spec.rate==0 || decoded.capacity()>src.budget.decoded_bytes/8 {
            return Err("E_FORMAT: soundtrack requires a mono or stereo sample stream".into());
        }
        let rate=u64::from(spec.rate);
        let target=u64::from(RATE);
        if layout.is_none(){
            next=(trim_ms*rate as f64*target as f64/1000.).round() as u64;
            layout=Some((rate,channels));
        }
        if layout!=Some((rate,channels)){return Err("E_FORMAT: soundtrack layout changed".into());}
        let mut block=SampleBuffer::<f32>::new(decoded.capacity() as u64,spec);
        block.copy_interleaved_ref(decoded);
        for input in block.samples().chunks_exact(channels){
            let sample=[input[0],input[channels-1]];
            if !sample.iter().all(|v|v.is_finite()){return Err("E_TYPE: nonfinite soundtrack sample".into());}
            // Interpolate across packet boundaries. Fractional phase is
            // tracked in integers so a long clip does not accumulate drift.
            let position=seen.checked_mul(target).ok_or("E_CLOCK: soundtrack overflow")?;
            while next<=position && written<total {
                let t=(position-next) as f32/target as f32;
                let left=prior.unwrap_or(sample);
                for i in 0..2 {
                    let v=(sample[i]+(left[i]-sample[i])*t)*gain;
                    out.write_all(&((v.clamp(-1.,1.)*32767.).round() as i16).to_le_bytes())?;
                }
                next=next.checked_add(rate).ok_or("E_CLOCK: resampling overflow")?;
                written+=1;
            }
            if written==total{break;}
            prior=Some(sample);
            seen+=1;
        }
    }
    if written==initial{return Err("E_INPUT: requested audio does not overlap the animation".into());}
    if written<total && decoder.finalize().verify_ok==Some(false){return Err("E_INTEGRITY: audio checksum".into());}
    // An intentional shorter soundtrack ends at its own last sample.
    for _ in written..total {out.write_all(&[0;4])?;}
    out.flush()?;
    Ok(Some(MovieMix{offset,frames:total,rate:RATE}))
}
