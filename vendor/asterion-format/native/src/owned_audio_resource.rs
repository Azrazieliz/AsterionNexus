//! Bounded authenticated original audio projection. The original resource
//! reader never leaves its existing lease/thread. The decoder sees only a
//! range-backed byte stream, and its selected PCM window, not a byte vector.
use crate::{operative::Budget,owned_inference,owned_video::ImageByteSource,Result};
use super::image_resource::CachedResource;
#[path="owned_audio_flac.rs"]mod raw_flac;
#[path="owned_audio_elementary.rs"]mod elementary;
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::io::{self,Read,Seek,SeekFrom};
use std::sync::{atomic::AtomicBool,mpsc};
use symphonia::core::{audio::{AsAudioBufferRef,AudioBuffer,AudioBufferRef,Channels,Signal},conv::IntoSample,sample::Sample,codecs::{CodecParameters,Decoder,DecoderOptions,CODEC_TYPE_FLAC,CODEC_TYPE_NULL},errors::Error,
    formats::{FormatOptions,Packet},io::{MediaSource,MediaSourceStream,Monitor},checksum::Md5,meta::{Limit,MetadataOptions},
    probe::{Hint,Probe},units::TimeBase};

fn positive(v:&Value,key:&str)->Result<u64>{v[key].as_u64().filter(|n|*n>0).ok_or_else(||format!("E_TYPE: explicit bounded audio {key}").into())}
fn optional_positive(v:&Value,key:&str,default:u64)->Result<u64>{if v.get(key).is_none(){Ok(default)}else{positive(v,key)}}
fn pair(v:&Value)->Result<[usize;2]>{
    let a=v.as_array().filter(|a|a.len()==2).ok_or("E_TYPE: audio [channel,sample] extent")?;
    Ok([usize::try_from(a[0].as_u64().ok_or("E_TYPE: audio channel coordinate")?)?,usize::try_from(a[1].as_u64().ok_or("E_TYPE: audio sample coordinate")?)?])
}
#[derive(Clone,Copy)]
struct Window{origin:[usize;2],extent:[usize;2],exact:bool}
impl Window{
    fn with_actual_channels(mut self,channels:usize)->Result<Self>{
        // Only exact-window admits zero in the channel extent, meaning
        // all actual source channels from channel zero, not profile padding.
        if self.exact&&self.extent[0]==0{self.extent[0]=channels;}
        if self.exact&&self.origin[0].checked_add(self.extent[0]).is_none_or(|stop|stop>channels){
            return Err("E_SCOPE: exact source audio channel interval".into());
        }
        Ok(self)
    }
}
#[derive(Clone,Copy)]
struct Profile{frames:usize,channels:usize,packet_frames:usize,packet_bytes:usize,metadata:usize,metadata_workspace:usize,complete:bool}

/// Binds a separately observed original/track before the consumer reads it;
/// the decoder must then independently reproduce this full clock commitment.
struct ObservedAudio<'a>{sha:&'a str,track:u32,channels:u64,frames:u64,rate:u64,packets:u64,clock:&'a str}
impl<'a> ObservedAudio<'a>{
    fn admit(pin:&'a Value,expected:&str,track:Option<u32>,window:Window,profile:Profile)->Result<Self>{
        let fields=pin.as_object().filter(|v|v.len()==7).ok_or("E_TYPE: exact observed original audio window binding")?;
        let digest=|key|->Result<&'a str>{
            fields.get(key).and_then(Value::as_str)
                .filter(|s|s.len()==64&&s.bytes().all(|v|v.is_ascii_hexdigit()))
                .ok_or_else(||"E_TYPE: exact observed original audio digest".into())
        };
        let observed=Self{sha:digest("sourceSha256")?,
            track:u32::try_from(pin["track"].as_u64().ok_or("E_TYPE: exact observed original audio track")?)?,
            channels:positive(pin,"channels")?,frames:positive(pin,"frameCount")?,rate:positive(pin,"sampleRate")?,
            packets:positive(pin,"packetCount")?,clock:digest("packetClockDigest")?};
        if !observed.sha.eq_ignore_ascii_case(expected)||track!=Some(observed.track){
            return Err("E_BINDING: observed audio original or track differs from the authorized window".into());
        }
        if observed.channels>u64::try_from(profile.channels)?||observed.frames>u64::try_from(profile.frames)?||
            observed.rate>u64::from(u32::MAX)||window.origin[0]as u64>=observed.channels||window.origin[1]as u64>=observed.frames{
            return Err("E_SCOPE: observed audio clock or channels exceed the signed window grant".into());
        }
        Ok(observed)
    }
    fn verify(&self,result:&Value)->Result<()>{
        let native=&result["native"];
        if result["sourceSha256"].as_str().is_none_or(|v|!v.eq_ignore_ascii_case(self.sha))||
            result["sampleRate"]!=self.rate||native["track"]!=self.track||
            native["sourceShape"]!=json!([1,self.channels,self.frames])||native["packetCount"]!=self.packets||
            native["packetClockDigest"].as_str().is_none_or(|v|!v.eq_ignore_ascii_case(self.clock)){
            return Err("E_BINDING: actual original audio window differs from the independently reproduced source clock".into());
        }
        Ok(())
    }
}
fn product(a:usize,z:usize)->Result<usize>{a.checked_mul(z).ok_or_else(||"E_LIMIT: audio extent".into())}
fn read_exact<const N:usize>(source:&mut impl ImageByteSource,offset:usize)->Result<[u8;N]>{let mut a=[0u8;N];source.read_at(offset,&mut a)?;Ok(a)}
fn result(window:Option<Window>,channels:usize,frames:usize,rate:u32,sha:&str,values:Vec<Value>,complete:bool,mut native:Value)->Result<Value>{
    let source_shape=json!([1,channels,frames]);
    native["sourceShape"]=source_shape.clone();
    native["originalResourcePreserved"]=json!(true);
    native["fullOriginalCompressedProjectionRetained"]=json!(false);
    native["fullDecodedAudioRetained"]=json!(complete);
    let audio=if let Some(w)=window{
        if w.origin[0]>=channels||w.origin[1]>=frames{return Err("E_SCOPE: actual original audio window origin".into());}
        let valid=[w.extent[0].min(channels-w.origin[0]),w.extent[1].min(frames-w.origin[1])];
        if w.exact&&valid!=w.extent{return Err("E_SCOPE: exact source audio interval cannot require synthetic padding".into());}
        native["conditioning"]=json!({"origin":w.origin,"extent":w.extent,"validExtent":valid,
            "padding":if w.exact{"none-exact-source-interval"}else{"zero-outside-original-sample-clock"}});
        let mut audio=json!({"shape":[1,w.extent[0],w.extent[1]],"dtype":"f32"});
        audio["values"]=Value::Array(values);
        audio
    }else{json!({"shape":source_shape,"dtype":"f32"})};
    let mut output=json!({"sampleRate":rate,"sourceSha256":sha});
    output["audio"]=audio;
    output["native"]=native;
    Ok(output)
}
fn window_buffer(window:Option<Window>,b:&mut owned_inference::Budget,c:&AtomicBool)->Result<Vec<Value>>{
    let n=if let Some(w)=window{product(w.extent[0],w.extent[1])?}else{0};
    let bytes=u64::try_from(product(n,std::mem::size_of::<Value>())?)?;
    b.reserve(bytes)?;
    let mut out=Vec::new();out.try_reserve_exact(n)?;
    // Padding keeps the established floating zero representation. Allocate
    // and charge the single final value array before writing decoded samples.
    while out.len()<n{
        let count=(n-out.len()).min(4096);
        b.charge(u64::try_from(count)?,c)?;
        out.resize(out.len()+count,Value::from(0.0f32));
    }
    Ok(out)
}

const PCM_PACKET_ROSTER_BYTES:u64=128;
fn reserve_complete_packet<'a>(packets:&'a mut Vec<Vec<f32>>,n:usize,b:&mut owned_inference::Budget)->Result<&'a mut [f32]>{
    let bytes=u64::try_from(product(n,std::mem::size_of::<f32>())?)?;
    b.reserve(bytes.checked_add(PCM_PACKET_ROSTER_BYTES).ok_or("E_LIMIT: decoded audio packet storage")?)?;
    packets.try_reserve(1)?;
    let mut retained=Vec::new();retained.try_reserve_exact(n)?;retained.resize(n,0.0);
    packets.push(retained);
    Ok(packets.last_mut().expect("just retained a packet").as_mut_slice())
}
fn settle_complete_packets(packets:Vec<Vec<f32>>,channels:usize,frames:usize,values:&mut [Value],
    b:&mut owned_inference::Budget,c:&AtomicBool)->Result<()>{
    if values.len()!=product(channels,frames)?{return Err("E_INTEGRITY: final complete PCM shape".into());}
    let mut index=0usize;
    let roster=u64::try_from(packets.len())?.checked_mul(PCM_PACKET_ROSTER_BYTES).ok_or("E_LIMIT: decoded audio packet roster")?;
    for packet in packets{
        for block in packet.chunks(4096){
            b.charge(u64::try_from(block.len())?,c)?;
            if block.len()>values.len().saturating_sub(index){return Err("E_INTEGRITY: actual complete PCM extent".into());}
            for &value in block{
                values[(index%channels)*frames+index/channels]=Value::from(value);
                index+=1;
            }
        }
        let bytes=u64::try_from(product(packet.len(),std::mem::size_of::<f32>())?)?;
        drop(packet);b.release(bytes);
    }
    b.release(roster);
    if index!=values.len(){return Err("E_INTEGRITY: actual complete PCM sample coverage".into());}
    Ok(())
}
fn clock_digest_update(hash:&mut Sha256,ts:u64,dur:u64,trim_start:u32,trim_end:u32,first:usize,frames:usize){
    hash.update(ts.to_le_bytes());hash.update(dur.to_le_bytes());hash.update(trim_start.to_le_bytes());hash.update(trim_end.to_le_bytes());
    hash.update((first as u64).to_le_bytes());hash.update((frames as u64).to_le_bytes());
}

// Native linear PCM/IEEE-float WAVE. Integer formats require no codec-owned
// allocation. RF64 extended data lengths and extensible channel layouts are
// checked before sample reads; unrecognized encodings remain explicit errors.
struct Wave{data:usize,frames:usize,channels:usize,rate:u32,bits:u16,valid_bits:u16,mask:Option<u32>,floating:bool,big:bool,align:usize}
fn wave_header(source:&mut impl ImageByteSource,profile:Profile,b:&mut owned_inference::Budget,c:&AtomicBool)->Result<Wave>{
    let h=read_exact::<12>(source,0)?;
    let big=&h[..4]==b"RIFX";let rf64=&h[..4]==b"RF64";
    if (!big&&!rf64&&&h[..4]!=b"RIFF")||&h[8..]!=b"WAVE"{return Err("E_MEDIA: original WAVE signature".into());}
    let u16n=|v:[u8;2]|if big{u16::from_be_bytes(v)}else{u16::from_le_bytes(v)};
    let u32n=|v:[u8;4]|if big{u32::from_be_bytes(v)}else{u32::from_le_bytes(v)};
    let mut limit=usize::try_from(u32n(h[4..8].try_into()?))?.checked_add(8).ok_or("E_LIMIT: WAVE extent")?;
    let mut pos=12usize;let mut data64=None;let mut declared_samples=None;
    if rf64{
        if u32n(h[4..8].try_into()?)!=u32::MAX{return Err("E_MEDIA: RF64 sentinel extent".into());}
        let tag=read_exact::<8>(source,pos)?;
        if &tag[..4]!=b"ds64"{return Err("E_MEDIA: RF64 missing size authority".into());}
        let n=usize::try_from(u32::from_le_bytes(tag[4..].try_into()?))?;
        if n<28{return Err("E_TRUNCATED: RF64 size record".into());}
        let ds=read_exact::<28>(source,pos+8)?;
        limit=usize::try_from(u64::from_le_bytes(ds[..8].try_into()?))?.checked_add(8).ok_or("E_LIMIT: RF64 extent")?;
        data64=Some(usize::try_from(u64::from_le_bytes(ds[8..16].try_into()?))?);
        declared_samples=Some(u64::from_le_bytes(ds[16..24].try_into()?));
        let table=usize::try_from(u32::from_le_bytes(ds[24..28].try_into()?))?;
        if 28usize.checked_add(product(table,12)?).is_none_or(|x|x>n){return Err("E_TRUNCATED: RF64 size table".into());}
        // Additional sentinel-sized chunks require a separate exact mapping;
        // the ordinary data sentinel is directly supported below.
        pos=pos.checked_add(8).and_then(|v|v.checked_add(n)).and_then(|v|v.checked_add(n%2)).ok_or("E_LIMIT: RF64 ds64 extent")?;
    }
    if limit!=source.len()||pos>limit{return Err("E_TRUNCATED: actual WAVE container extent".into());}
    let mut fmt=None;let mut data=None;
    while pos<limit{
        b.charge(32,c)?;
        let tag=read_exact::<8>(source,pos)?;let mut n=usize::try_from(u32n(tag[4..].try_into()?))?;
        if rf64&&n==u32::MAX as usize{
            if &tag[..4]!=b"data"{return Err("E_UNSUPPORTED: RF64 additional extended chunk mapping".into());}
            n=data64.ok_or("E_MEDIA: RF64 missing data extent")?;
        }
        let start=pos.checked_add(8).ok_or("E_LIMIT: WAVE chunk offset")?;
        let end=start.checked_add(n).ok_or("E_LIMIT: WAVE chunk extent")?;
        let next=end.checked_add(n%2).filter(|v|*v<=limit).ok_or("E_TRUNCATED: WAVE chunk/padding")?;
        match &tag[..4]{
            b"fmt "=>{
                if fmt.is_some()||n<16{return Err("E_MEDIA: invalid WAVE format authority".into());}
                let f=read_exact::<16>(source,start)?;let mut kind=u16n(f[..2].try_into()?);
                let channels=usize::from(u16n(f[2..4].try_into()?));let rate=u32n(f[4..8].try_into()?);
                let byte_rate=u32n(f[8..12].try_into()?);let align=usize::from(u16n(f[12..14].try_into()?));let bits=u16n(f[14..16].try_into()?);
                let mut valid=bits;let mut mask=None;
                if kind==0xfffe{
                    if big||n<40{return Err("E_UNSUPPORTED: exact extensible WAVE format authority".into());}
                    let e=read_exact::<24>(source,start+16)?;
                    if u16::from_le_bytes(e[..2].try_into()?)<22||&e[10..]!=b"\x00\x00\x00\x00\x10\x00\x80\x00\x00\xaa\x00\x38\x9b\x71"{return Err("E_UNSUPPORTED: extensible WAVE subformat GUID".into());}
                    valid=u16::from_le_bytes(e[2..4].try_into()?);let m=u32::from_le_bytes(e[4..8].try_into()?);
                    if m!=0&&m.count_ones() as usize!=channels{return Err("E_MEDIA: WAVE channel mask extent".into());}
                    mask=Some(m);kind=u16::from_le_bytes(e[8..10].try_into()?);
                }
                let floating=kind==3;
                if (kind!=1&&!floating)||if floating{!matches!(bits,32|64)||valid!=bits}else{!matches!(bits,8|16|24|32)||valid==0||valid>bits}{
                    return Err("E_UNSUPPORTED: native WAVE sample encoding".into());
                }
                if channels==0||channels>profile.channels||rate==0||align!=product(channels,usize::from(bits/8))?
                    ||u64::from(byte_rate)!=u64::from(rate)*align as u64{return Err("E_MEDIA: WAVE actual clock/channel/block alignment".into());}
                fmt=Some((channels,rate,bits,valid,mask,floating,align));
            },
            b"data"=>{if data.replace((start,n)).is_some(){return Err("E_UNSUPPORTED: multiple WAVE data extents require an explicit segment map".into());}},
            _=>{}
        }
        pos=next;
    }
    let (channels,rate,bits,valid_bits,mask,floating,align)=fmt.ok_or("E_MEDIA: WAVE missing format")?;
    let (data,n)=data.ok_or("E_MEDIA: WAVE missing data")?;
    if n%align!=0{return Err("E_TRUNCATED: incomplete WAVE sample frame".into());}
    let frames=n/align;
    if frames==0||frames>profile.frames||declared_samples.is_some_and(|v|v!=0&&v!=frames as u64){return Err("E_BUDGET: actual WAVE sample clock".into());}
    Ok(Wave{data,frames,channels,rate,bits,valid_bits,mask,floating,big,align})
}
fn wave_sample(raw:&[u8],w:&Wave)->Result<f32>{
    let n=if w.floating{
        if w.bits==32{let a:[u8;4]=raw.try_into()?;f64::from(if w.big{f32::from_be_bytes(a)}else{f32::from_le_bytes(a)})}
        else{let a:[u8;8]=raw.try_into()?;if w.big{f64::from_be_bytes(a)}else{f64::from_le_bytes(a)}}
    }else{
        let mut u=0u32;
        if w.big{for v in raw{u=(u<<8)|u32::from(*v);}}else{for(i,v)in raw.iter().enumerate(){u|=u32::from(*v)<<(8*i);}}
        if w.bits==8{let value=u>>(8-w.valid_bits);let midpoint=1u32<<(w.valid_bits-1);(f64::from(value)-f64::from(midpoint))/f64::from(midpoint)}else{
            let signed=((u<<(32-w.bits))as i32)>>(32-w.bits);
            // Extensible valid bits are left-aligned in the container.
            let value=signed>>(w.bits-w.valid_bits);
            f64::from(value)/(1u64<<(w.valid_bits-1))as f64
        }
    };
    let n=n as f32;if !n.is_finite(){return Err("E_NUMERIC: nonfinite original WAVE sample".into());}Ok(n)
}
fn decode_wave(source:&mut impl ImageByteSource,profile:Profile,window:Option<Window>,track:Option<u32>,sha:&str,
    b:&mut owned_inference::Budget,c:&AtomicBool)->Result<Value>{
    if track.is_some_and(|id|id!=0){return Err("E_NOT_FOUND: original WAVE track".into());}
    let w=wave_header(source,profile,b,c)?;
    let window=if profile.complete{Some(Window{origin:[0,0],extent:[w.channels,w.frames],exact:true})}
        else{window.map(|v|v.with_actual_channels(w.channels)).transpose()?};
    if window.is_some_and(|v|v.exact&&v.origin[1].checked_add(v.extent[1]).is_none_or(|stop|stop>w.frames)){
        return Err("E_SCOPE: exact source audio interval exceeds the original WAVE clock".into());
    }
    let mut values=window_buffer(window,b,c)?;
    let (start,end)=if w.floating{(0,w.frames)}else if let Some(win)=window{(win.origin[1].min(w.frames),win.origin[1].saturating_add(win.extent[1]).min(w.frames))}else{(0,0)};
    let block_frames=profile.packet_frames.min((64*1024/w.align).max(1));
    let bytes=product(block_frames,w.align)?;
    b.reserve(bytes as u64)?;let mut raw=Vec::new();raw.try_reserve_exact(bytes)?;raw.resize(bytes,0);
    let width=usize::from(w.bits/8);let mut at=start;
    while at<end{
        let count=(end-at).min(block_frames);let n=product(count,w.align)?;
        let offset=w.data.checked_add(product(at,w.align)?).ok_or("E_LIMIT: WAVE sample offset")?;
        source.read_at(offset,&mut raw[..n])?;b.charge(product(count,w.channels)? as u64,c)?;
        for (i,frame) in raw[..n].chunks_exact(w.align).enumerate(){
            let index=at+i;
            for (ch,sample) in frame.chunks_exact(width).enumerate(){
                let v=wave_sample(sample,&w)?;
                if let Some(win)=window{if ch>=win.origin[0]&&ch-win.origin[0]<win.extent[0]&&index>=win.origin[1]&&index-win.origin[1]<win.extent[1]{
                    values[(ch-win.origin[0])*win.extent[1]+index-win.origin[1]]=Value::from(v);
                }}
            }
        }
        at+=count;
    }
    let mut hash=Sha256::new();hash.update(b"ASTERION/audio-packet-clock/v1");clock_digest_update(&mut hash,0,w.frames as u64,0,0,0,w.frames);
    result(window,w.channels,w.frames,w.rate,sha,values,profile.complete,json!({"track":0,"channelMask":w.mask,
        "timeBase":{"numerator":1,"denominator":w.rate},"startTimestamp":0,"packetClockDigest":format!("{:x}",hash.finalize()),
        "packetCount":1,"packets":if window.is_some(){json!([{"timestamp":0,"duration":w.frames,"firstSample":0,"decodedSamples":w.frames,"trimStart":0,"trimEnd":0}])}else{json!([])},
        "declaredFrames":w.frames,"sampleBits":w.bits,"validBits":w.valid_bits,"encoding":if w.floating{"ieee-float"}else{"linear-pcm"},
        "implementation":"authenticated-range-wave-native-samples","checksumVerified":Value::Null}))
}

// Symphonia uses an owned MediaSource. Transfer a single explicitly bounded
// request/reply at a time; the authorized native resource and Budget stay on
// the caller thread. There is no ambient file/path/network authority.
struct RangeRequest{offset:usize,length:usize,reply:mpsc::SyncSender<std::result::Result<Vec<u8>,String>>}
#[derive(Clone)]
struct RangeSource{size:usize,position:usize,block:usize,requests:mpsc::SyncSender<RangeRequest>}
impl Read for RangeSource{
    fn read(&mut self,out:&mut[u8])->io::Result<usize>{
        let n=out.len().min(self.block).min(self.size-self.position);if n==0{return Ok(0);}
        let (reply,rx)=mpsc::sync_channel(0);
        self.requests.send(RangeRequest{offset:self.position,length:n,reply}).map_err(|_|io::Error::other("E_IO: original audio range bridge closed"))?;
        let bytes=rx.recv().map_err(|_|io::Error::other("E_IO: original audio range reply closed"))?.map_err(io::Error::other)?;
        if bytes.len()!=n{return Err(io::Error::other("E_INTEGRITY: exact original audio range"));}
        out[..n].copy_from_slice(&bytes);self.position+=n;Ok(n)
    }
}
impl Seek for RangeSource{
    fn seek(&mut self,pos:SeekFrom)->io::Result<u64>{
        let p=match pos{SeekFrom::Start(n)=>i128::from(n),SeekFrom::End(n)=>self.size as i128+i128::from(n),SeekFrom::Current(n)=>self.position as i128+i128::from(n)};
        if p<0||p>self.size as i128{return Err(io::Error::new(io::ErrorKind::InvalidInput,"E_RANGE: original audio seek"));}
        self.position=p as usize;Ok(self.position as u64)
    }
}
impl MediaSource for RangeSource{fn is_seekable(&self)->bool{true}fn byte_len(&self)->Option<u64>{Some(self.size as u64)}}

fn visit_packet<S:Sample+IntoSample<f32>>(source:&AudioBuffer<S>,c:&AtomicBool,
    visit:&mut impl FnMut(usize,usize,f32))->Result<()>{
    for channel in 0..source.spec().channels.count(){
        let plane=source.chan(channel);
        if plane.len()!=source.frames(){return Err("E_INVARIANT: actual decoded audio channels".into());}
        for (frame,&sample) in plane.iter().enumerate(){
            if frame%4096==0&&c.load(std::sync::atomic::Ordering::Relaxed){return Err("E_CANCELLED".into());}
            let value:f32=sample.into_sample();
            if !value.is_finite(){return Err("E_NUMERIC: actual decoded audio sample".into());}
            visit(channel,frame,value);
        }
    }
    Ok(())
}
fn visit_decoded_packet(decoded:AudioBufferRef<'_>,c:&AtomicBool,
    mut visit:impl FnMut(usize,usize,f32))->Result<()>{
    match decoded{
        AudioBufferRef::U8(v)=>visit_packet(v.as_ref(),c,&mut visit),
        AudioBufferRef::U16(v)=>visit_packet(v.as_ref(),c,&mut visit),
        AudioBufferRef::U24(v)=>visit_packet(v.as_ref(),c,&mut visit),
        AudioBufferRef::U32(v)=>visit_packet(v.as_ref(),c,&mut visit),
        AudioBufferRef::S8(v)=>visit_packet(v.as_ref(),c,&mut visit),
        AudioBufferRef::S16(v)=>visit_packet(v.as_ref(),c,&mut visit),
        AudioBufferRef::S24(v)=>visit_packet(v.as_ref(),c,&mut visit),
        AudioBufferRef::S32(v)=>visit_packet(v.as_ref(),c,&mut visit),
        AudioBufferRef::F32(v)=>visit_packet(v.as_ref(),c,&mut visit),
        AudioBufferRef::F64(v)=>visit_packet(v.as_ref(),c,&mut visit),
    }
}

struct ProjectedPacket{packet:Packet,reservation:u64,frames:Option<usize>,wide_pcm:Option<AudioBuffer<i32>>}
struct ProjectionClock{
    id:u32,declared_frames:Option<u64>,time_base:Option<TimeBase>,start_timestamp:u64,channel_mask:Option<u32>,
    delay:Option<u32>,padding:Option<u32>,implementation:&'static str,
}
fn admitted_projection(id:u32,params:&CodecParameters,profile:Profile,implementation:&'static str)->Result<ProjectionClock>{
    if params.max_frames_per_packet.is_some_and(|n|n>profile.packet_frames as u64)
        ||params.channels.is_some_and(|ch|ch.count()>profile.channels)
        ||params.sample_rate==Some(0){return Err("E_BUDGET: declared audio decoder profile".into());}
    Ok(ProjectionClock{id,declared_frames:params.n_frames,time_base:params.time_base,start_timestamp:params.start_ts,
        channel_mask:params.channels.map(|v|v.bits()),delay:params.delay,padding:params.padding,implementation})
}

fn decode_compressed(source:RangeSource,media_start:u64,mime:&str,profile:Profile,window:Option<Window>,track:Option<u32>,sha:&str,
    b:&mut owned_inference::Budget,c:&AtomicBool)->Result<Value>{
    let scratch=(profile.packet_frames as u64).checked_mul(profile.channels as u64).and_then(|v|v.checked_mul(32)).ok_or("E_LIMIT: compressed audio packet scratch")?;
    b.reserve(scratch.checked_add(profile.packet_bytes as u64).and_then(|v|v.checked_add((profile.metadata_workspace as u64).checked_mul(8)?)).and_then(|v|v.checked_add(2<<20)).ok_or("E_LIMIT: original audio decoder workspace")?)?;
    let options=FormatOptions{enable_gapless:true,prebuild_seek_index:false,..Default::default()};
    let metadata=MetadataOptions{limit_metadata_bytes:Limit::Maximum(profile.metadata),limit_visual_bytes:Limit::Maximum(profile.metadata)};
    // Raw FLAC is framed below before allocation. Demux probing must not
    // rediscover FlacReader underneath a different resource MIME.
    use symphonia::default::formats::{AdtsReader,IsoMp4Reader,MpaReader,OggReader};
    let mut probe=Probe::default();
    match mime{
        "audio/mpeg"|"audio/mp3"|"audio/aac"|"audio/aacp"=>{probe.register_all::<AdtsReader>();probe.register_all::<MpaReader>();},
        "audio/ogg"|"application/ogg"|"audio/vorbis"=>probe.register_all::<OggReader>(),
        "audio/mp4"|"audio/x-m4a"|"audio/m4a"|"video/mp4"=>probe.register_all::<IsoMp4Reader>(),
        _=>return Err("E_UNSUPPORTED: admitted compressed original audio container".into()),
    }
    if matches!(mime,"audio/mpeg"|"audio/mp3"|"audio/aac"|"audio/aacp")&&profile.packet_bytes<elementary::ADTS_MAX{
        // Probe only framing on an independent cursor over the same
        // authenticated original. The actual decoder still owns the
        // unchanged format probe, packet clocks, trim and signal path.
        let mut framing=MediaSourceStream::new(Box::new(source.clone()),Default::default());
        if media_start>0{framing.seek(SeekFrom::Start(media_start))?;}
        elementary::preadmit(&probe,&mut framing,source.size as u64,profile.packet_bytes,b,c)?;
    }
    let mut stream=MediaSourceStream::new(Box::new(source),Default::default());
    if media_start>0{stream.seek(SeekFrom::Start(media_start))?;}
    let mut probed=probe.format(&Hint::new(),stream,&options,&metadata)?;
    // Do not retain externally decoded picture/tag revisions as audio input.
    probed.metadata.get().map(|mut m|m.skip_to_latest().is_some());
    let mut format=probed.format;
    let mut candidates=format.tracks().iter().filter(|t|t.codec_params.codec!=CODEC_TYPE_NULL);
    let selected=if let Some(id)=track{candidates.find(|t|t.id==id).ok_or("E_NOT_FOUND: actual source audio track")?}
        else{let t=candidates.next().ok_or("E_NOT_FOUND: actual audio track")?;if candidates.next().is_some(){return Err("E_AMBIGUOUS: select the actual source audio track".into());}t};
    let clock=admitted_projection(selected.id,&selected.codec_params,profile,"authenticated-range-symphonia-packet-window")?;
    let mut options=DecoderOptions::default();options.verify=true;
    let decoder=symphonia::default::get_codecs().make(&selected.codec_params,&options)?;
    project_audio(Some(decoder),None,clock,profile,window,sha,b,c,|_,_|{
        let packet=match format.next_packet(){Ok(v)=>v,
            Err(Error::IoError(e)) if e.kind()==io::ErrorKind::UnexpectedEof=>return Ok(None),
            Err(e)=>return Err(format!("E_MEDIA: original audio packet {e}").into())};
        format.metadata().skip_to_latest();
        Ok(Some(ProjectedPacket{packet,reservation:0,frames:None,wide_pcm:None}))
    })
}

fn decode_raw_flac(source:&mut impl ImageByteSource,profile:Profile,window:Option<Window>,track:Option<u32>,sha:&str,
    b:&mut owned_inference::Budget,c:&AtomicBool)->Result<Value>{
    use symphonia::default::codecs::FlacDecoder;
    if track.is_some_and(|n|n!=0){return Err("E_NOT_FOUND: actual raw FLAC track".into());}
    let mut framed=raw_flac::Frames::open(source,profile,b,c)?;
    if let Some((rate,md5,declared_frames))=framed.wide_stereo(){
        let clock=ProjectionClock{id:0,declared_frames,time_base:Some(TimeBase::new(1,rate)),start_timestamp:0,
            channel_mask:Some((Channels::FRONT_LEFT|Channels::FRONT_RIGHT).bits()),delay:None,padding:None,
            implementation:"authenticated-range-native-flac-wide-stereo-proof"};
        return project_audio(None,Some(md5),clock,profile,window,sha,b,c,|b,c|{
            let Some(span)=framed.next(source,b,c)?else{return Ok(None);};
            let (decoded,reservation)=raw_flac::wide_frame(source,&span,rate,b,c)?;
            // No encoded packet allocation or pinned i32 stereo
            // arithmetic is needed in this admitted reconstruction.
            let packet=Packet::new_from_boxed_slice(0,span.sample,u64::try_from(span.frames)?,Box::new([]));
            Ok(Some(ProjectedPacket{packet,reservation,frames:Some(span.frames),wide_pcm:Some(decoded)}))
        });
    }
    let blocks=u64::from(u16::from_be_bytes(framed.stream_info[2..4].try_into()?));
    let channels=u64::from((framed.stream_info[12]>>1)&7)+1;
    // Include the decoder's declared planar capacity and possible
    // coexisting old/new capacities of its interleaved validation buffer.
    let workspace=blocks.checked_mul(channels).and_then(|n|n.checked_mul(16)).and_then(|n|n.checked_add(65536))
        .ok_or("E_LIMIT: raw FLAC verified decoder workspace")?;
    b.reserve(workspace)?;
    let mut params=CodecParameters::new();
    let (rate,frames)=framed.clock();
    params.for_codec(CODEC_TYPE_FLAC).with_packet_data_integrity(true).with_extra_data(Box::new(framed.stream_info))
        .with_time_base(TimeBase::new(1,rate));
    if let Some(frames)=frames{params.with_n_frames(frames);}
    let mut options=DecoderOptions::default();options.verify=true;
    let decoder=Box::new(FlacDecoder::try_new(&params,&options)?);
    let clock=admitted_projection(0,decoder.codec_params(),profile,"authenticated-range-native-flac-frame-proof")?;
    project_audio(Some(decoder),None,clock,profile,window,sha,b,c,|b,c|{
        let Some(span)=framed.next(source,b,c)?else{return Ok(None);};
        // The entire frame grammar, boundary, CRC and clock have already
        // been checked without building a Vec. Admit exact bytes before
        // handing a complete immutable packet to the existing decoder.
        let bytes=u64::try_from(span.bytes)?;
        let reservation=bytes.checked_mul(2).ok_or("E_LIMIT: raw FLAC packet allocation")?;
        b.reserve(reservation)?;
        let mut encoded=Vec::new();encoded.try_reserve_exact(span.bytes)?;encoded.resize(span.bytes,0);
        b.charge(bytes.checked_mul(32).and_then(|n|u64::try_from(span.frames).ok()?.checked_mul(channels)?.checked_mul(64)?.checked_add(n))
            .ok_or("E_LIMIT: raw FLAC reconstruction work")?,c)?;
        source.read_at(span.offset,&mut encoded)?;
        let packet=Packet::new_from_boxed_slice(0,span.sample,u64::try_from(span.frames)?,encoded.into_boxed_slice());
        Ok(Some(ProjectedPacket{packet,reservation,frames:Some(span.frames),wide_pcm:None}))
    })
}

fn project_audio(mut decoder:Option<Box<dyn Decoder>>,wide_expected:Option<[u8;16]>,clock:ProjectionClock,
    profile:Profile,mut window:Option<Window>,sha:&str,
    b:&mut owned_inference::Budget,c:&AtomicBool,
    mut next:impl FnMut(&mut owned_inference::Budget,&AtomicBool)->Result<Option<ProjectedPacket>>)->Result<Value>{
    let ProjectionClock{id,declared_frames,time_base,start_timestamp,channel_mask,delay,padding,implementation}=clock;
    let mut md5=wide_expected.map(|_|Md5::default());
    let mut values=Vec::new();let mut complete_packets=Vec::new();
    let mut channels=0usize;let mut rate=0u32;let mut frames=0usize;let mut packets=0u64;let mut discontinuities=0u64;let mut previous_end=None;
    let mut selected_clock=Vec::new();let mut hash=Sha256::new();hash.update(b"ASTERION/audio-packet-clock/v1");
    loop{
        b.charge(1,c)?;
        let Some(ProjectedPacket{packet,reservation,frames:proved_frames,wide_pcm})=next(b,c)?else{break;};
        if packet.buf().len()>profile.packet_bytes{return Err("E_BUDGET: actual compressed audio packet extent".into());}
        b.charge(packet.buf().len() as u64,c)?;
        if packet.track_id()!=id{drop(packet);b.release(reservation);continue;}
        let decoded=if let Some(pcm)=wide_pcm.as_ref(){
            let hash=md5.as_mut().ok_or("E_INVARIANT: wide FLAC packet admission")?;
            b.charge(u64::try_from(pcm.frames())?.checked_mul(8).ok_or("E_LIMIT: FLAC PCM digest work")?,c)?;
            for(i,(&left,&right))in pcm.chan(0).iter().zip(pcm.chan(1)).enumerate(){
                if i%1024==0{b.charge(0,c)?;}
                let mut codes=[0u8;8];codes[..4].copy_from_slice(&left.to_le_bytes());codes[4..].copy_from_slice(&right.to_le_bytes());
                hash.process_buf_bytes(&codes);
            }
            pcm.as_audio_buffer_ref()
        }else{
            decoder.as_mut().ok_or("E_INVARIANT: audio packet has no admitted decoder")?.decode(&packet)?
        };
        let spec=*decoded.spec();let count=decoded.frames();let capacity=decoded.capacity();let ch=spec.channels.count();
        if proved_frames.is_some_and(|expected|expected!=count){return Err("E_INTEGRITY: decoded FLAC count differs from proved frame".into());}
        if capacity>profile.packet_frames||ch==0||ch>profile.channels||spec.rate==0{return Err("E_BUDGET: actual decoded audio packet extent".into());}
        if channels==0{
            channels=ch;rate=spec.rate;
            window=window.map(|v|v.with_actual_channels(channels)).transpose()?;
            if profile.complete{
                if let (Some(expected),Some(clock))=(declared_frames,time_base){
                    if u64::from(clock.numer)*u64::from(rate)==u64::from(clock.denom){
                        let count=usize::try_from(expected)?;
                        if count==0||count>profile.frames{return Err("E_BUDGET: declared complete audio clock exceeds admitted sample extent".into());}
                        window=Some(Window{origin:[0,0],extent:[channels,count],exact:true});
                    }
                }
            }
            values=window_buffer(window,b,c)?;
        }
        if channels!=ch||rate!=spec.rate{return Err("E_TYPE: changing audio clock/channel layouts require distinct native segments".into());}
        let end=frames.checked_add(count).filter(|n|*n<=profile.frames).ok_or("E_BUDGET: actual original audio sample clock")?;
        let n=product(count,channels)?;
        b.charge(u64::try_from(n)?,c)?;
        // Validate the decoder's actual planes in place. Only a complete
        // response whose clock is not yet known retains compact packet values.
        let mut retained=if profile.complete&&window.is_none()&&n!=0{
            Some(reserve_complete_packet(&mut complete_packets,n,b)?)
        }else{None};
        visit_decoded_packet(decoded,c,|channel,frame,value|{
            if let Some(packet)=retained.as_deref_mut(){packet[frame*channels+channel]=value;}
            if let Some(w)=window{
                let sample=frames+frame;
                if channel>=w.origin[0]&&channel-w.origin[0]<w.extent[0]&&sample>=w.origin[1]&&sample-w.origin[1]<w.extent[1]{
                    values[(channel-w.origin[0])*w.extent[1]+sample-w.origin[1]]=Value::from(value);
                }
            }
        })?;
        let ts=packet.ts();let dur=packet.dur();let ts_end=ts.checked_add(dur).ok_or("E_LIMIT: actual packet clock")?;
        if previous_end.is_some_and(|previous|ts!=previous){discontinuities+=1;}
        previous_end=Some(ts_end);packets=packets.checked_add(1).ok_or("E_LIMIT: actual packet count")?;
        clock_digest_update(&mut hash,ts,dur,packet.trim_start(),packet.trim_end(),frames,count);
        if profile.complete||window.is_some_and(|w|count>0&&frames<w.origin[1].saturating_add(w.extent[1])&&w.origin[1]<end){
            // Complete replies preserve even zero-output source packets and
            // their trim/clock fields, not just a digest of a dropped roster.
            b.reserve(2048)?;selected_clock.try_reserve(1)?;
            selected_clock.push(json!({"timestamp":ts,"duration":dur,"trimStart":packet.trim_start(),"trimEnd":packet.trim_end(),"firstSample":frames,"decodedSamples":count}));
        }
        frames=end;
        drop(wide_pcm);drop(packet);b.release(reservation);
    }
    let verified=if let Some(expected)=wide_expected{
        let hash=md5.ok_or("E_INVARIANT: wide FLAC validation state")?;
        if expected==[0;16]{None}else{Some(hash.md5()==expected)}
    }else{
        decoder.as_mut().ok_or("E_INVARIANT: audio validation decoder")?.finalize().verify_ok
    };
    if verified==Some(false){return Err("E_HASH: actual decoded audio checksum mismatch".into());}
    if frames==0{return Err("E_MEDIA: original audio has no decoded samples".into());}
    if let(Some(expected),Some(clock))=(declared_frames,time_base){
        if u64::from(clock.numer)*u64::from(rate)==u64::from(clock.denom)&&expected!=frames as u64{return Err("E_TRUNCATED: original audio does not cover its declared sample clock".into());}
    }
    if profile.complete&&window.is_none(){
        window=Some(Window{origin:[0,0],extent:[channels,frames],exact:true});
        values=window_buffer(window,b,c)?;
        settle_complete_packets(complete_packets,channels,frames,&mut values,b,c)?;
    }
    if profile.complete&&u64::try_from(selected_clock.len())?!=packets{
        return Err("E_INTEGRITY: complete original audio packet clock coverage".into());
    }
    let mut native=json!({"track":id,"channelMask":channel_mask,
        "timeBase":time_base.map(|v|json!({"numerator":v.numer,"denominator":v.denom})),
        "startTimestamp":start_timestamp,"packetClockDigest":format!("{:x}",hash.finalize()),"packetCount":packets,
        "packetClockDiscontinuities":discontinuities,"checksumVerified":verified,
        "declaredFrames":declared_frames,"encoderDelay":delay,"encoderPadding":padding,
        "implementation":implementation});
    native["packets"]=Value::Array(selected_clock);
    result(window,channels,frames,rate,sha,values,profile.complete,native)
}

// Symphonia 0.5.5 allocates the packet buffer from the ISO sample
// size before next_packet() hands control back to us. Authenticate these
// size authorities before the demuxer is opened, including other tracks
// because packet selection occurs inside the demuxer.
fn mp4_word(source:&mut impl ImageByteSource,at:usize,end:usize)->Result<u32>{
    if at.checked_add(4).is_none_or(|z|z>end){return Err("E_TRUNCATED: original MP4 sample-size authority".into());}
    Ok(u32::from_be_bytes(read_exact::<4>(source,at)?))
}
fn mp4_packet_bound(size:u32,packet:usize)->Result<()>{
    if u64::from(size)>packet as u64{return Err("E_BUDGET: declared original MP4 packet extent".into());}
    Ok(())
}
fn mp4_packet_table(source:&mut impl ImageByteSource,kind:[u8;4],start:usize,end:usize,packet:usize,
    b:&mut owned_inference::Budget,c:&AtomicBool)->Result<()>{
    let version_flags=mp4_word(source,start,end)?;
    let flags=version_flags&0x00ff_ffff;
    let offset=|n:usize|start.checked_add(n).ok_or("E_LIMIT: original MP4 sample-size offset");
    match &kind{
        b"stsz"=>{
            let constant=mp4_word(source,offset(4)?,end)?;
            let count=usize::try_from(mp4_word(source,offset(8)?,end)?)?;
            let first=offset(12)?;
            let length=if constant==0{product(count,4)?}else{0};
            if first.checked_add(length)!=Some(end){return Err("E_TRUNCATED: original MP4 sample-size table extent".into());}
            if constant!=0&&count>0{mp4_packet_bound(constant,packet)?;}
            b.charge(u64::try_from(count)?,c)?;
            if constant==0{for i in 0..count{
                b.charge(1,c)?;mp4_packet_bound(mp4_word(source,first+4*i,end)?,packet)?;
            }}
        },
        b"stts"|b"stsc"|b"stco"|b"co64"=>{
            let count=usize::try_from(mp4_word(source,offset(4)?,end)?)?;
            let (encoded,resident)=match &kind{b"stsc"=>(12,16),b"stco"=>(4,4),_=>(8,8)};
            if offset(8)?.checked_add(product(count,encoded)?).is_none_or(|z|z>end){
                return Err("E_TRUNCATED: original MP4 demux resident table declaration".into());
            }
            // The complete physical moov extent is already admitted and
            // retained by the worker's 8x metadata workspace reservation.
            // These fixed-width tables expand by at most 16/12, so they
            // cannot exceed that aggregate reservation by declaring a count.
            if u64::try_from(product(count,resident)?)?>b.max_bytes.saturating_sub(b.live_bytes){
                return Err("E_BUDGET: original MP4 demux resident table".into());
            }
            b.charge(u64::try_from(count)?.checked_mul(2).ok_or("E_LIMIT: original MP4 demux table work")?,c)?;
        },
        b"trex"=>{mp4_packet_bound(mp4_word(source,offset(16)?,end)?,packet)?;},
        b"tfhd"=>{
            let mut field=8usize;
            if flags&1!=0{field+=8;}
            if flags&2!=0{field+=4;}
            if flags&8!=0{field+=4;}
            if flags&16!=0{mp4_packet_bound(mp4_word(source,offset(field)?,end)?,packet)?;}
        },
        b"trun"=>{
            let count=usize::try_from(mp4_word(source,offset(4)?,end)?)?;
            let mut first=offset(8)?;
            if flags&1!=0{let _=mp4_word(source,first,end)?;first+=4;}
            if flags&4!=0{
                let first_flags=mp4_word(source,first,end)?;first+=4;
                // The pinned demuxer can interpret these first-sample
                // bits as a duration/size even when the corresponding
                // per-row arrays are not present. Fail closed on ambiguity.
                if (first_flags&4!=0&&flags&0x100==0)||(first_flags&0x200!=0&&flags&0x200==0){
                    return Err("E_CAPABILITY: inconsistent original MP4 fragment sample authority".into());
                }
            }
            let stride=usize::try_from((flags&0xf00).count_ones())?*4;
            if first.checked_add(product(count,stride)?)!=Some(end){
                return Err("E_TRUNCATED: original MP4 fragment sample array extent".into());
            }
            b.charge(u64::try_from(count)?,c)?;
            if flags&0x200!=0{
                let within=if flags&0x100!=0{4}else{0};
                for i in 0..count{
                    b.charge(1,c)?;
                    mp4_packet_bound(mp4_word(source,first+i*stride+within,end)?,packet)?;
                }
            }
        },
        _=>{},
    }
    Ok(())
}
fn inspect_mp4_size_authorities(source:&mut impl ImageByteSource,mut at:usize,end:usize,parent:[u8;4],depth:usize,
    maximum:usize,packet:usize,b:&mut owned_inference::Budget,c:&AtomicBool)->Result<usize>{
    if depth>7{return Err("E_LIMIT: original MP4 sample metadata nesting".into());}
    let mut metadata=0usize;
    while at<end{
        b.charge(1,c)?;
        let size=mp4_word(source,at,end)?;let mut tag=[0u8;4];
        if at.checked_add(8).is_none_or(|v|v>end){return Err("E_TRUNCATED: original MP4 atom header".into());}
        source.read_at(at+4,&mut tag)?;
        let (length,header)=if size==0{(end-at,8)}else if size==1{
            if at.checked_add(16).is_none_or(|v|v>end){return Err("E_TRUNCATED: original MP4 extended atom header".into());}
            (usize::try_from(u64::from_be_bytes(read_exact::<8>(source,at+8)?))?,16)
        }else{(size as usize,8)};
        let next=at.checked_add(length).filter(|v|*v<=end).ok_or("E_TRUNCATED: original MP4 atom extent")?;
        if length<header{return Err("E_MEDIA: invalid original MP4 atom extent".into());}
        if depth==0&&&tag!=b"mdat"{
            metadata=metadata.checked_add(length).filter(|n|*n<=maximum).ok_or("E_BUDGET: original MP4 non-payload metadata extent")?;
        }
        let start=at+header;
        match (&parent,&tag){
            (b"root",b"moov"|b"moof")|(b"moov",b"trak"|b"mvex")|(b"trak",b"mdia")|
            (b"mdia",b"minf")|(b"minf",b"stbl")|(b"moof",b"traf")=>{
                inspect_mp4_size_authorities(source,start,next,tag,depth+1,maximum,packet,b,c)?;
            },
            (b"stbl",b"stsz"|b"stts"|b"stsc"|b"stco"|b"co64")|(b"mvex",b"trex")|(b"traf",b"tfhd"|b"trun")=>{
                mp4_packet_table(source,tag,start,next,packet,b,c)?;
            },
            _=>{},
        }
        at=next;
    }
    Ok(metadata)
}

fn id3_media_start(source:&mut impl ImageByteSource,maximum:usize)->Result<usize>{
    let len=source.len();let mut at=0usize;
    while len.saturating_sub(at)>=10{
        let h=read_exact::<10>(source,at)?;
        if &h[..3]!=b"ID3"{break;}
        if h[6..10].iter().any(|v|v&128!=0){return Err("E_MEDIA: invalid ID3 size".into());}
        let n=h[6..10].iter().fold(0usize,|x,v|(x<<7)|usize::from(*v));
        at=at.checked_add(10).and_then(|v|v.checked_add(n))
            .and_then(|v|v.checked_add(if h[3]==4&&h[5]&16!=0{10}else{0}))
            .filter(|v|*v<=len&&*v<=maximum).ok_or("E_BUDGET: original ID3 extent")?;
    }
    Ok(at)
}

/// Bound actual container metadata before opening a demuxer. For indexed
/// containers, charge the full non-media atom extent, not the audio payload.
fn admitted_metadata(source:&mut impl ImageByteSource,mime:&str,maximum:usize,packet:usize,b:&mut owned_inference::Budget,c:&AtomicBool)->Result<usize>{
    let len=source.len();let mut at=0usize;
    if matches!(mime,"audio/mpeg"|"audio/mp3"|"audio/aac"|"audio/aacp"){
        Ok(id3_media_start(source,maximum)?.max(65536))
    }else if matches!(mime,"audio/ogg"|"application/ogg"|"audio/vorbis"){
        // A packet may span many pages. Inspect actual lacing before any
        // decoder-owned packet allocation. Preserve serial-local continuation.
        let mut pending=std::collections::BTreeMap::<u32,(usize,usize)>::new();let mut metadata=0usize;
        while at<len{
            b.charge(1,c)?;let h=read_exact::<27>(source,at)?;
            if &h[..4]!=b"OggS"||h[4]!=0{return Err("E_MEDIA: actual Ogg page signature".into());}
            let serial=u32::from_le_bytes(h[14..18].try_into()?);let n=usize::from(h[26]);let mut lacing=[0u8;255];
            let start=at.checked_add(27).ok_or("E_LIMIT: Ogg page offset")?;source.read_at(start,&mut lacing[..n])?;
            if !pending.contains_key(&serial){if h[5]&2==0{return Err("E_MEDIA: Ogg serial lacks beginning-of-stream authority".into());}b.reserve(128)?;pending.insert(serial,(0,0));}
            let (partial,completed)=pending.get_mut(&serial).unwrap();
            if (h[5]&1!=0)!=(*partial>0){return Err("E_MEDIA: Ogg packet continuation".into());}
            let mut payload=0usize;
            for &lace in &lacing[..n]{let lace=usize::from(lace);payload=payload.checked_add(lace).ok_or("E_LIMIT: Ogg page extent")?;
                // Vorbis has three headers; count their entire continued
                // packet lengths, irrespective of a page's granule position.
                let cap=if *completed<3{maximum}else{packet};
                *partial=partial.checked_add(lace).filter(|n|*n<=cap).ok_or("E_BUDGET: Ogg actual packet extent")?;
                if *completed<3{metadata=metadata.checked_add(lace).filter(|n|*n<=maximum).ok_or("E_BUDGET: Ogg actual header extent")?;}
                if lace<255{*partial=0;*completed=completed.checked_add(1).ok_or("E_LIMIT: Ogg packet count")?;}
            }
            if h[5]&4!=0{if *partial!=0||*completed<3{return Err("E_TRUNCATED: Ogg terminal partial packet or header set".into());}pending.remove(&serial);b.release(128);}
            at=start.checked_add(n).and_then(|v|v.checked_add(payload)).filter(|v|*v<=len).ok_or("E_TRUNCATED: Ogg page payload")?;
        }
        if !pending.is_empty(){return Err("E_TRUNCATED: Ogg original serial lacks a complete terminal page".into());}
        b.release((pending.len()as u64)*128);
        Ok(metadata.max(65536))
    }else if matches!(mime,"audio/mp4"|"audio/x-m4a"|"audio/m4a"|"video/mp4"){
        Ok(inspect_mp4_size_authorities(source,0,len,*b"root",0,maximum,packet,b,c)?.max(65536))
    }else{Err("E_UNSUPPORTED: authenticated original audio container".into())}
}

// Symphonia 0.5.5 WAVE's unblocked PCM/IEEE writer-reader fixture
// contract advertises this synthetic decode packet capacity. Keep the
// existing signed E05 codec's admission rather than replacing that cap
// with the RangeSource's smaller physical read blocks.
const LEGACY_WAVE_PCM_PACKET_FRAMES:usize=1152;
fn is_standard_wave_impulse(source:&mut impl ImageByteSource,profile:Profile)->Result<bool>{
    let length=source.len();
    if length<44||profile.packet_frames<LEGACY_WAVE_PCM_PACKET_FRAMES{return Ok(false);}
    let h=read_exact::<12>(source,0)?;
    if &h[..4]!=b"RIFF"||&h[8..]!=b"WAVE"{return Ok(false);}
    let riff=usize::try_from(u32::from_le_bytes(h[4..8].try_into()?))?;
    if riff.checked_add(8)!=Some(length){return Ok(false);}
    let mut at=12usize;let mut format=None;let mut data=None;
    while at<length{
        let Some(start)=at.checked_add(8).filter(|n|*n<=length)else{return Ok(false);};
        let chunk=read_exact::<8>(source,at)?;
        let n=usize::try_from(u32::from_le_bytes(chunk[4..].try_into()?))?;
        let Some(next)=start.checked_add(n).and_then(|end|end.checked_add(n&1)).filter(|end|*end<=length)
            else{return Ok(false);};
        match &chunk[..4]{
            b"fmt " if n==16&&format.is_none()&&data.is_none()=>{format=Some(read_exact::<16>(source,start)?);},
            b"data" if format.is_some()&&data.is_none()=>{data=Some(n);},
            // The pinned conventional RIFF reader skips exactly these opaque
            // fill chunks and their word padding. No alternative format,
            // metadata, clock or payload is substituted.
            b"JUNK"|b"PAD "=>{},
            _=>return Ok(false),
        }
        at=next;
    }
    let (Some(format),Some(data))=(format,data)else{return Ok(false);};
    let kind=u16::from_le_bytes(format[..2].try_into()?);
    let channels=usize::from(u16::from_le_bytes(format[2..4].try_into()?));
    let rate=u32::from_le_bytes(format[4..8].try_into()?);
    let byte_rate=u32::from_le_bytes(format[8..12].try_into()?);
    let align=usize::from(u16::from_le_bytes(format[12..14].try_into()?));
    let bits=u16::from_le_bytes(format[14..16].try_into()?);
    let same_encoding=kind==1&&matches!(bits,8|16|24|32)||kind==3&&matches!(bits,32|64);
    Ok(same_encoding&&channels!=0&&rate!=0&&align==product(channels,usize::from(bits/8))?&&align!=0&&
        data!=0&&data%align==0&&u64::from(byte_rate)==u64::from(rate)*u64::try_from(align)?)
}

pub(crate) fn condition<'b>(q:&Value,info:&Value,b:&mut Budget<'b>,read:impl FnMut(u64,u64,&mut Budget<'b>)->Result<Vec<u8>>)->Result<Value>{
    b.check()?;let size=positive(info,"size")?;
    if size>positive(q,"maximumSourceBytes")?{return Err("E_RESOURCE_EXHAUSTED: exact original audio byte extent".into());}
    let expected=info["sha256"].as_str().filter(|s|s.len()==64&&s.bytes().all(|v|v.is_ascii_hexdigit())).ok_or("E_INTEGRITY: original audio SHA-256")?;
    let mime=info["mime"].as_str().ok_or("E_TYPE: original audio MIME")?;
    let impulse=q["mode"]=="complete-standard-wave-impulse";
    let wave=matches!(mime,"audio/wav"|"audio/x-wav"|"audio/wave"|"audio/vnd.wave");
    if impulse&&!wave{return Ok(json!({"rangeBackedImpulse":false}));}
    let frames=usize::try_from(positive(q,"maximumFrames")?)?;let channels=usize::try_from(positive(q,"maximumChannels")?)?;
    let packet_frames=usize::try_from(positive(q,"maximumPacketFrames")?)?;
    let packet_bytes=usize::try_from(optional_positive(q,"maximumPacketBytes",(product(packet_frames,channels)? as u64).checked_mul(32).ok_or("E_LIMIT: audio packet allocation")?.max(65536))?)?;
    let available=b.limits.memory_bytes;let read_cap=available/3;let numeric_cap=available-read_cap;
    let block=usize::try_from((1u64<<20).min(read_cap/8).min(b.limits.output_bytes))?;
    if block==0||read_cap<131072{return Err("E_BUDGET: bounded original audio range cache".into());}
    let metadata=usize::try_from(optional_positive(q,"maximumMetadataBytes",numeric_cap/16)?)?;
    let mut profile=Profile{frames,channels,packet_frames,packet_bytes,metadata,metadata_workspace:0,complete:q["mode"]=="complete"||impulse};
    let track=q.get("track").filter(|v|!v.is_null()).map(|v|->Result<u32>{Ok(u32::try_from(v.as_u64().ok_or("E_TYPE: explicit original audio track")?)?)}).transpose()?;
    let window=match q["mode"].as_str(){Some("describe"|"complete"|"complete-standard-wave-impulse")=>None,Some("window"|"exact-window")=>{
        let origin=pair(&q["origin"])?;let extent=pair(&q["conditioningExtent"])?;
        let exact=q["mode"]=="exact-window";
        if extent[1]==0||(extent[0]==0&&(!exact||origin[0]!=0))||extent[0]>channels||extent[1]>frames
            ||origin[0]>=channels||origin[1]>=frames
            ||exact&&(origin[0].checked_add(extent[0]).is_none_or(|stop|stop>channels)
                ||origin[1].checked_add(extent[1]).is_none_or(|stop|stop>frames)){
            return Err("E_SCOPE: bounded original audio window".into());
        }
        Some(Window{origin,extent,exact})},_=>return Err("E_TYPE: actual audio source projection mode".into())};
    let observed=q.get("observedWindowSource").map(|pin|->Result<_>{
        if q["mode"]!="window"{return Err("E_SCOPE: observed audio commitment requires a source-described window".into());}
        ObservedAudio::admit(pin,expected,track,window.ok_or("E_INVARIANT: described audio window extent")?,profile)
    }).transpose()?;
    let work_limit=b.limits.work;let remaining=work_limit.checked_sub(b.work).ok_or("E_LIMIT: original audio work")?;
    let read_work=remaining/2;let numeric_work=remaining-read_work;let cancel=b.cancellation();
    let mut numeric=owned_inference::Budget::new(numeric_cap,numeric_work);
    b.limits.work=b.work.checked_add(read_work).ok_or("E_LIMIT: original audio read work")?;
    let mut worker_work=0u64;
    let outcome=(||->Result<Value>{
        let mut source=CachedResource::new(usize::try_from(size)?,block,read_cap-(block as u64)*3,b,read);
        if impulse&&!is_standard_wave_impulse(&mut source,profile)?{
            return Ok(json!({"rangeBackedImpulse":false}));
        }
        let mut raw=Vec::new();raw.try_reserve_exact(block)?;raw.resize(block,0);
        let mut hash=Sha256::new();let mut at=0usize;
        while at<source.len(){let n=block.min(source.len()-at);source.read_at(at,&mut raw[..n])?;source.charge_work((n as u64).div_ceil(16)+1)?;hash.update(&raw[..n]);at+=n;}
        drop(raw);let sha=format!("{:x}",hash.finalize());
        if !sha.eq_ignore_ascii_case(expected){return Err("E_INTEGRITY: authenticated original audio SHA-256 mismatch".into());}
        if wave{
            let mut decoded=decode_wave(&mut source,profile,window,track,&sha,&mut numeric,cancel)?;
            if impulse{decoded["rangeBackedImpulse"]=Value::Bool(true);}
            return Ok(decoded);
        }
        if matches!(mime,"audio/flac"|"audio/x-flac"){
            return decode_raw_flac(&mut source,profile,window,track,&sha,&mut numeric,cancel);
        }
        profile.metadata_workspace=admitted_metadata(&mut source,mime,profile.metadata,profile.packet_bytes,&mut numeric,cancel)?;
        let media_start=if matches!(mime,"audio/mpeg"|"audio/mp3"|"audio/aac"|"audio/aacp"){
            u64::try_from(id3_media_start(&mut source,profile.metadata)?)?
        }else{0};
        let allowed=numeric_work.checked_sub(numeric.work).ok_or("E_LIMIT: original audio decoder work")?;
        let len=source.len();
        std::thread::scope(|scope|->Result<Value>{
            let (tx,rx)=mpsc::sync_channel::<RangeRequest>(0);
            let worker=std::thread::Builder::new().name("asterion-audio-source".into()).stack_size(2<<20).spawn_scoped(scope,move||{
                let mut decode_budget=owned_inference::Budget::new(numeric_cap,allowed);
                let result=decode_compressed(RangeSource{size:len,position:0,block,requests:tx},media_start,mime,profile,window,track,&sha,&mut decode_budget,cancel).map_err(|e|e.to_string());
                (result,decode_budget.work)
            })?;
            let mut failure=None;
            for request in rx{
                let result=if failure.is_some(){Err("E_IO: prior original range failure".to_owned())}else{
                    (||->Result<Vec<u8>>{if request.length>block{return Err("E_LIMIT: audio range bridge block".into());}
                        let mut out=Vec::new();out.try_reserve_exact(request.length)?;out.resize(request.length,0);source.read_at(request.offset,&mut out)?;Ok(out)})().map_err(|e|e.to_string())
                };
                if let Err(e)=&result{if failure.is_none(){failure=Some(e.clone());}}
                if request.reply.send(result).is_err(){break;}
            }
            let joined=worker.join();
            match joined{Ok((result,work))=>{worker_work=work;if let Some(e)=failure{return Err(e.into());}result.map_err(|e|e.into())},
                Err(_)=>{worker_work=allowed;Err("E_MEDIA: original audio decoder worker failed".into())}}
        })
    })();
    b.limits.work=work_limit;b.record_observed(numeric.work.checked_add(worker_work).ok_or("E_LIMIT: original audio observed work")?,0,true)?;
    let result=outcome?;
    if let Some(pin)=observed{pin.verify(&result)?;}
    b.check()?;Ok(result)
}

#[cfg(test)]
mod future_tests{
    use super::*;
    use crate::operative::Limits;
    #[test]
    fn standard_impulse_range_matches_legacy_codec_samples_and_does_not_sniff_other_layouts()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut raw=b"RIFF".to_vec();raw.extend(44u32.to_le_bytes());raw.extend(b"WAVEfmt ");raw.extend(16u32.to_le_bytes());
        raw.extend(1u16.to_le_bytes());raw.extend(2u16.to_le_bytes());raw.extend(8000u32.to_le_bytes());raw.extend(32000u32.to_le_bytes());
        raw.extend(4u16.to_le_bytes());raw.extend(16u16.to_le_bytes());raw.extend(b"data");raw.extend(8u32.to_le_bytes());
        for v in [-32768i16,16384,8192,-8192]{raw.extend(v.to_le_bytes());}
        let mut request=json!({"mode":"complete-standard-wave-impulse","track":0,"maximumSourceBytes":65536,
            "maximumFrames":2,"maximumChannels":2,"maximumPacketFrames":1152});
        let run=|original:&[u8],mime:&str,q:&Value,expect:&str|->Result<Value>{
            let info=json!({"size":original.len(),"sha256":expect,"mime":mime});
            let mut b=Budget::new(Limits{work:10_000_000,read_bytes:1<<20,output_bytes:1<<20,memory_bytes:16<<20,..Default::default()},&cancel);
            condition(q,&info,&mut b,|a,z,b|{b.charge(1,z-a)?;Ok(original[a as usize..z as usize].to_vec())})
        };
        let sha=format!("{:x}",Sha256::digest(&raw));
        let policy=json!({"schema":"asterion.codec/1","format":"audio","maximumFrames":2,
            "maximumChannels":2,"maximumPacketFrames":1152});
        let mut legacy_budget=owned_inference::Budget::new(16<<20,10_000_000);
        let legacy=crate::owned_codec::decode(&policy,&json!({"bytes":{"nativeBytes":raw},"track":0}),&mut legacy_budget,&cancel)?;
        let current=run(&raw,"audio/wav",&request,&sha)?;
        assert_eq!(current["rangeBackedImpulse"],true);
        for key in ["sampleRate","sourceSha256"]{assert_eq!(current[key],legacy[key]);}
        for key in ["shape","values"]{assert_eq!(current["audio"][key],legacy["audio"][key]);}

        // Opaque RIFF filler, including odd-length word alignment, does not
        // change the exact signed PCM/float decoder semantics or sample clock.
        let mut padded=raw[..12].to_vec();
        padded.extend(b"JUNK");padded.extend(3u32.to_le_bytes());padded.extend([13,87,41,0]);
        padded.extend(&raw[12..36]);
        padded.extend(b"PAD ");padded.extend(0u32.to_le_bytes());
        padded.extend(&raw[36..]);
        let extent=u32::try_from(padded.len()-8)?;padded[4..8].copy_from_slice(&extent.to_le_bytes());
        let padded_digest=format!("{:x}",Sha256::digest(&padded));
        let baseline=crate::owned_codec::decode(&policy,&json!({"bytes":{"nativeBytes":padded},"track":0}),&mut legacy_budget,&cancel)?;
        let projected=run(&padded,"audio/wav",&request,&padded_digest)?;
        assert_eq!(projected["rangeBackedImpulse"],true);
        for key in ["sampleRate","sourceSha256"]{assert_eq!(projected[key],baseline[key]);}
        for key in ["shape","values"]{assert_eq!(projected["audio"][key],baseline["audio"][key]);}
        assert!(run(&padded,"audio/wav",&request,&sha).is_err());
        padded[12..16].copy_from_slice(b"fact");
        assert_eq!(run(&padded,"audio/wav",&request,&format!("{:x}",Sha256::digest(&padded)))?,
            json!({"rangeBackedImpulse":false}));
        assert!(run(&raw,"audio/wav",&request,&"0".repeat(64)).is_err());
        assert_eq!(run(&raw,"application/octet-stream",&request,&sha)?,json!({"rangeBackedImpulse":false}));
        let mut variant=raw.clone();variant[20..22].copy_from_slice(&6u16.to_le_bytes());
        assert_eq!(run(&variant,"audio/wav",&request,&format!("{:x}",Sha256::digest(&variant)))?,
            json!({"rangeBackedImpulse":false}));
        request["maximumPacketFrames"]=json!(1151);
        assert_eq!(run(&raw,"audio/wav",&request,&sha)?,json!({"rangeBackedImpulse":false}));
        request["maximumPacketFrames"]=json!(1152);request["maximumFrames"]=json!(1);
        assert!(run(&raw,"audio/wav",&request,&sha).is_err());
        Ok(())
    }

    #[test]
    fn direct_decoded_planes_use_written_frames_and_validate_each_channel()->Result<()>{
        use std::borrow::Cow;
        use symphonia::core::audio::{Channels,SignalSpec};
        let c=AtomicBool::new(false);
        let spec=SignalSpec::new(8000,Channels::FRONT_LEFT|Channels::FRONT_RIGHT);
        let mut source=AudioBuffer::<i16>::new(64,spec);
        source.render_reserved(Some(2));
        source.chan_mut(0).copy_from_slice(&[-16384,8192]);
        source.chan_mut(1).copy_from_slice(&[0,16384]);
        let mut observed=Vec::new();
        visit_decoded_packet(AudioBufferRef::S16(Cow::Borrowed(&source)),&c,|channel,frame,value|observed.push((channel,frame,value)))?;
        assert_eq!(observed,vec![(0,0,-0.5),(0,1,0.25),(1,0,0.0),(1,1,0.5)]);
        let mut invalid=AudioBuffer::<f32>::new(64,spec);
        invalid.render_reserved(Some(1));
        invalid.chan_mut(0)[0]=0.0;invalid.chan_mut(1)[0]=f32::NAN;
        assert!(visit_decoded_packet(AudioBufferRef::F32(Cow::Borrowed(&invalid)),&c,|_,_,_|{})
            .unwrap_err().to_string().contains("E_NUMERIC"));
        Ok(())
    }

    #[test]
    fn undeclared_audio_clock_moves_bounded_packet_samples_into_exact_planar_storage()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut budget=owned_inference::Budget::new(1<<20,1<<20);
        let mut packets=Vec::new();
        reserve_complete_packet(&mut packets,2,&mut budget)?.copy_from_slice(&[0.25,-0.5]);
        reserve_complete_packet(&mut packets,4,&mut budget)?.copy_from_slice(&[1.,0.,-1.,0.5]);
        let mut out=window_buffer(Some(Window{origin:[0,0],extent:[2,3],exact:true}),&mut budget,&cancel)?;
        settle_complete_packets(packets,2,3,&mut out,&mut budget,&cancel)?;
        assert_eq!(Value::Array(out),json!([0.25,1.,-1.,-0.5,0.,0.5]));
        assert_eq!(budget.live_bytes,6*std::mem::size_of::<Value>() as u64);
        Ok(())
    }

    #[test]
    fn original_mp4_resident_tables_use_authenticated_rows_and_charge_their_work()->Result<()>{
        let cancel=AtomicBool::new(false);
        for (kind,width) in [(*b"stts",8),(*b"stsc",12),(*b"stco",4),(*b"co64",8)]{
            let mut rows=vec![0u8;8+2*width];
            rows[4..8].copy_from_slice(&2u32.to_be_bytes());
            let mut b=owned_inference::Budget::new(1<<20,1<<20);
            mp4_packet_table(&mut crate::owned_video::SliceSource(&rows),kind,0,rows.len(),1024,&mut b,&cancel)?;
            assert_eq!(b.work,4);
            let mut small=owned_inference::Budget::new(1,1<<20);
            assert!(mp4_packet_table(&mut crate::owned_video::SliceSource(&rows),kind,0,rows.len(),1024,&mut small,&cancel).is_err());
            let limit=rows.len()-1;
            assert!(mp4_packet_table(&mut crate::owned_video::SliceSource(&rows[..limit]),kind,0,limit,1024,&mut b,&cancel).is_err());
        }
        Ok(())
    }

    #[test]
    fn original_mp4_admits_normal_and_fragment_packet_extents_before_decoder_use()->Result<()>{
        fn atom(tag:&[u8;4],body:Vec<u8>)->Vec<u8>{
            let mut out=u32::try_from(body.len()+8).expect("small source fixture").to_be_bytes().to_vec();
            out.extend(tag);out.extend(body);out
        }
        let words=|values:&[u32]|values.iter().flat_map(|x|x.to_be_bytes()).collect::<Vec<_>>();
        let table=atom(b"stsz",words(&[0,0,2,14,18]));
        let regular=atom(b"moov",atom(b"trak",atom(b"mdia",atom(b"minf",atom(b"stbl",table)))));
        let track_header=atom(b"tfhd",words(&[0x10,1,16]));
        let fragment_sizes=atom(b"trun",words(&[0x300,2,1024,23,1024,21]));
        let fragmented=atom(b"moof",atom(b"traf",[track_header,fragment_sizes].concat()));
        let c=AtomicBool::new(false);
        for(raw,largest)in [(regular,18usize),(fragmented,23usize)]{
            let mut budget=owned_inference::Budget::new(1<<20,1<<20);
            let mut source=crate::owned_video::SliceSource(&raw);
            assert!(admitted_metadata(&mut source,"audio/mp4",1<<20,largest,&mut budget,&c).is_ok());
            let mut budget=owned_inference::Budget::new(1<<20,1<<20);
            assert!(admitted_metadata(&mut source,"audio/mp4",1<<20,largest-1,&mut budget,&c)
                .unwrap_err().to_string().contains("packet extent"));
        }
        Ok(())
    }

    #[test]
    fn exact_raw_flac_wide_stereo_accepts_33_bit_side_samples_in_every_stereo_assignment()->Result<()>{
        use symphonia::core::checksum::{Crc8Ccitt,Crc16Ansi};
        fn bits(out:&mut Vec<u8>,position:&mut usize,value:u64,width:usize){
            for i in (0..width).rev(){
                if *position%8==0{out.push(0);}
                let n=out.len()-1;
                out[n]|=(((value>>i)&1)as u8)<<(7-*position%8);
                *position+=1;
            }
        }
        let cancel=AtomicBool::new(false);
        let mut md5=Md5::default();
        for _ in 0..16{md5.process_buf_bytes(&i32::MAX.to_le_bytes());md5.process_buf_bytes(&i32::MIN.to_le_bytes());}
        let mut stream=[0u8;34];
        stream[..2].copy_from_slice(&16u16.to_be_bytes());stream[2..4].copy_from_slice(&16u16.to_be_bytes());
        let properties=(8000u64<<44)|(1<<41)|(31<<36)|16;
        stream[10..18].copy_from_slice(&properties.to_be_bytes());stream[18..34].copy_from_slice(&md5.md5());
        for assignment in [1u8,8,9,10]{
            let mut frame=vec![0xff,0xf8,0x60,assignment<<4|0x0e,0,15];
            // Explicit frame precision code 7 is 32 bits. The decoder
            // must keep a 33-bit side sample when the channels straddle
            // signed PCM32 extrema.
            let mut header=Crc8Ccitt::new(0);header.process_buf_bytes(&frame);frame.push(header.crc());
            let left=i64::from(i32::MAX);let right=i64::from(i32::MIN);let side=left-right;
            let fields=match assignment{
                1=>[(left,32),(right,32)],8=>[(left,32),(side,33)],9=>[(side,33),(right,32)],
                10=>[((left+right)>>1,32),(side,33)],_=>unreachable!(),
            };
            let mut payload=Vec::new();let mut position=0usize;
            for (value,width) in fields{bits(&mut payload,&mut position,0,8);bits(&mut payload,&mut position,value as u64,width);}
            frame.extend(payload);
            let mut footer=Crc16Ansi::new(0);footer.process_buf_bytes(&frame);frame.extend(footer.crc().to_be_bytes());
            let mut raw=b"fLaC\x80\x00\x00\x22".to_vec();raw.extend(stream);raw.extend(frame);
            let info=json!({"size":raw.len(),"sha256":format!("{:x}",Sha256::digest(&raw)),"mime":"audio/flac"});
            let mut b=Budget::new(Limits{work:10_000_000,read_bytes:1<<20,output_bytes:1<<20,memory_bytes:16<<20,..Default::default()},&cancel);
            let mut q=json!({"mode":"complete","track":0,"maximumSourceBytes":65536,
                "maximumFrames":16,"maximumChannels":2,"maximumPacketFrames":16});
            let read=|a:u64,z:u64,b:&mut Budget<'_>|->Result<Vec<u8>>{b.charge(1,z-a)?;Ok(raw[a as usize..z as usize].to_vec())};
            let output=condition(&q,&info,&mut b,read)?;
            assert_eq!(output["audio"]["shape"],json!([1,2,16]));
            assert_eq!(output["audio"]["values"],json!([[1.0;16],[-1.0;16]].concat()));
            assert_eq!(output["native"]["checksumVerified"],true);
            assert_eq!(output["native"]["implementation"],"authenticated-range-native-flac-wide-stereo-proof");
            q["mode"]=json!("exact-window");q["origin"]=json!([1,7]);q["conditioningExtent"]=json!([1,2]);
            let tile=condition(&q,&info,&mut b,read)?;
            assert_eq!(tile["audio"]["values"],json!([-1.0,-1.0]));
            assert_eq!(tile["native"]["packetClockDigest"],output["native"]["packetClockDigest"]);
        }
        Ok(())
    }

    #[test]
    fn complete_authenticated_flac_returns_one_source_clock_and_actual_planar_codes()->Result<()>{
        let c=AtomicBool::new(false);
        let samples:Vec<f32>=(0..1024).map(|i|if i%8==0{0.}else if i<512{(i%8)as f32/16.}else{-(i%8)as f32/16.}).collect();
        let program=json!({"schema":"asterion.codec/1","format":"flac","input":"signal","layout":"NCT",
            "sampleRate":8000,"bitDepth":16,"blockSize":256,"predictorOrder":4});
        let mut export=owned_inference::Budget::new(32<<20,10_000_000);
        let encoded=crate::owned_codec::encode(&program,&json!({"signal":{"shape":[1,2,512],"values":samples}}),&mut export,&c)?;
        let raw:Vec<u8>=encoded["bytes"]["nativeBytes"].as_array().ok_or("expected actual FLAC octets")?.iter()
            .map(|v|u8::try_from(v.as_u64().unwrap()).unwrap()).collect();
        let info=json!({"size":raw.len(),"sha256":format!("{:x}",Sha256::digest(&raw)),"mime":"audio/flac"});
        let mut q=json!({"mode":"complete","track":0,"maximumSourceBytes":65536,"maximumFrames":512,
            "maximumChannels":4,"maximumPacketFrames":512});
        let mut b=Budget::new(Limits{work:10_000_000,read_bytes:1<<20,output_bytes:1<<20,memory_bytes:16<<20,..Default::default()},&c);
        let read=|a:u64,z:u64,b:&mut Budget<'_>|->Result<Vec<u8>>{b.charge(1,z-a)?;Ok(raw[a as usize..z as usize].to_vec())};
        let actual=condition(&q,&info,&mut b,read)?;
        assert_eq!(actual["audio"]["shape"],json!([1,2,512]));
        assert_eq!(actual["audio"]["values"],json!(samples));
        assert_eq!(actual["native"]["fullDecodedAudioRetained"],true);
        assert_eq!(actual["native"]["fullOriginalCompressedProjectionRetained"],false);
        assert_eq!(actual["native"]["implementation"],"authenticated-range-native-flac-frame-proof");
        q["mode"]=json!("describe");let description=condition(&q,&info,&mut b,read)?;
        assert_eq!(actual["native"]["packetClockDigest"],description["native"]["packetClockDigest"]);
        assert_eq!(actual["native"]["packetCount"],description["native"]["packetCount"]);
        assert_eq!(description["native"]["packets"],json!([]));
        let clocks=actual["native"]["packets"].as_array().ok_or("complete retained packet clock")?;
        assert_eq!(u64::try_from(clocks.len())?,actual["native"]["packetCount"].as_u64().unwrap());
        assert!(clocks.len()>=2);
        let mut next=0u64;
        for packet in clocks{
            assert_eq!(packet["firstSample"],next);
            next=next.checked_add(packet["decodedSamples"].as_u64().unwrap()).ok_or("complete retained sample extent")?;
        }
        assert_eq!(next,512);
        q["mode"]=json!("exact-window");q["origin"]=json!([0,256]);q["conditioningExtent"]=json!([2,4]);
        let tile=condition(&q,&info,&mut b,read)?;
        assert_eq!(tile["audio"]["values"],json!([samples[256],samples[257],samples[258],samples[259],
            samples[768],samples[769],samples[770],samples[771]]));
        assert_eq!(tile["native"]["packetClockDigest"],actual["native"]["packetClockDigest"]);
        q["mode"]=json!("complete");q["maximumFrames"]=json!(511);
        assert!(condition(&q,&info,&mut b,read).is_err());
        // Metadata and the complete original's new SHA can both be
        // entirely consistent while a timed frame footer is corrupt.
        let mut bad=raw.clone();*bad.last_mut().ok_or("fixture FLAC footer")?^=1;
        let bad_info=json!({"size":bad.len(),"sha256":format!("{:x}",Sha256::digest(&bad)),"mime":"audio/flac"});
        q["maximumFrames"]=json!(512);
        let err=condition(&q,&bad_info,&mut b,|a,z,b|{b.charge(1,z-a)?;Ok(bad[a as usize..z as usize].to_vec())}).unwrap_err();
        assert!(err.to_string().contains("frame footer CRC"));
        q["maximumPacketBytes"]=json!(8);
        let err=condition(&q,&info,&mut b,read).unwrap_err();
        assert!(err.to_string().contains("encoded frame extent"));
        Ok(())
    }

    #[test]
    fn exact_authenticated_wave_windows_preserve_sample_order_and_padding()->Result<()>{
        let samples=[-32768i16,16384,0,-16384,32767,0];
        let mut raw=b"RIFF".to_vec();raw.extend(48u32.to_le_bytes());raw.extend(b"WAVEfmt ");raw.extend(16u32.to_le_bytes());
        raw.extend(1u16.to_le_bytes());raw.extend(2u16.to_le_bytes());raw.extend(8000u32.to_le_bytes());raw.extend(32000u32.to_le_bytes());
        raw.extend(4u16.to_le_bytes());raw.extend(16u16.to_le_bytes());raw.extend(b"data");raw.extend(12u32.to_le_bytes());
        for v in samples{raw.extend(v.to_le_bytes());}
        let info=json!({"size":raw.len(),"sha256":format!("{:x}",Sha256::digest(&raw)),"mime":"audio/wav"});
        let mut q=json!({"mode":"describe","track":0,"maximumSourceBytes":65536,"maximumFrames":16,"maximumChannels":2,"maximumPacketFrames":4});
        let c=AtomicBool::new(false);let mut b=Budget::new(Limits{work:1_000_000,read_bytes:1<<20,output_bytes:1<<20,memory_bytes:16<<20,..Default::default()},&c);
        let read=|a:u64,z:u64,b:&mut Budget<'_>|->Result<Vec<u8>>{b.charge(1,z-a)?;Ok(raw[a as usize..z as usize].to_vec())};
        let desc=condition(&q,&info,&mut b,read)?;
        assert_eq!(desc["audio"]["shape"],json!([1,2,3]));assert!(desc["audio"].get("values").is_none());
        q["mode"]=json!("window");q["origin"]=json!([0,1]);q["conditioningExtent"]=json!([2,4]);
        q["observedWindowSource"]=json!({"sourceSha256":desc["sourceSha256"],"track":0,"channels":2,
            "frameCount":3,"sampleRate":8000,"packetCount":1,"packetClockDigest":desc["native"]["packetClockDigest"]});
        let mut wrong=q.clone();
        wrong["observedWindowSource"]["sourceSha256"]=json!("0".repeat(64));
        assert!(condition(&wrong,&info,&mut b,|_,_,_|panic!("Wrong original reached the range reader")).is_err());
        wrong=q.clone();wrong["observedWindowSource"]["track"]=json!(1);
        assert!(condition(&wrong,&info,&mut b,|_,_,_|panic!("Wrong track reached the range reader")).is_err());
        for (field,value) in [("frameCount",json!(4)),("sampleRate",json!(16000)),("packetCount",json!(2)),
            ("packetClockDigest",json!("0".repeat(64)))]{
            wrong=q.clone();wrong["observedWindowSource"][field]=value;
            let problem=condition(&wrong,&info,&mut b,read).unwrap_err();
            assert!(problem.to_string().contains("reproduced source clock"));
        }
        let tile=condition(&q,&info,&mut b,read)?;
        assert_eq!(tile["native"]["conditioning"]["validExtent"],json!([2,2]));
        assert_eq!(tile["audio"]["values"],json!([0.,32767.0f32/32768.,0.,0.,-0.5,0.,0.,0.]));
        assert_eq!(tile["native"]["packetClockDigest"],desc["native"]["packetClockDigest"]);

        // The observed original channel count, not the granted maximum,
        // determines the one-pass all-channel result and exact sample shape.
        q.as_object_mut().unwrap().remove("observedWindowSource");
        q["mode"]=json!("exact-window");q["maximumChannels"]=json!(4);
        q["conditioningExtent"]=json!([0,2]);
        let exact=condition(&q,&info,&mut b,read)?;
        assert_eq!(exact["native"]["sourceShape"],json!([1,2,3]));
        assert_eq!(exact["native"]["conditioning"]["validExtent"],json!([2,2]));
        assert_eq!(exact["native"]["conditioning"]["padding"],"none-exact-source-interval");
        assert_eq!(exact["audio"]["shape"],json!([1,2,2]));
        assert_eq!(exact["audio"]["values"],json!([0.,32767.0f32/32768.,-0.5,0.]));
        assert_eq!(exact["native"]["packetClockDigest"],desc["native"]["packetClockDigest"]);
        assert_eq!(exact["sourceSha256"],desc["sourceSha256"]);
        q["origin"]=json!([1,1]);q["conditioningExtent"]=json!([1,2]);
        assert_eq!(condition(&q,&info,&mut b,read)?["audio"]["values"],json!([-0.5,0.]));
        q["conditioningExtent"]=json!([1,3]);
        assert!(condition(&q,&info,&mut b,read).is_err());
        q["conditioningExtent"]=json!([0,2]);
        assert!(condition(&q,&info,&mut b,read).is_err());
        q["mode"]=json!("complete");
        let complete=condition(&q,&info,&mut b,read)?;
        assert_eq!(complete["audio"]["shape"],json!([1,2,3]));
        assert_eq!(complete["audio"]["values"],json!([-1.,0.,32767.0f32/32768.,0.5,-0.5,0.]));
        assert_eq!(complete["native"]["packetClockDigest"],desc["native"]["packetClockDigest"]);
        assert_eq!(complete["native"]["fullDecodedAudioRetained"],true);
        let mut wrong=info.clone();wrong["sha256"]=json!("0".repeat(64));
        assert!(condition(&q,&wrong,&mut b,read).is_err());Ok(())
    }
}
