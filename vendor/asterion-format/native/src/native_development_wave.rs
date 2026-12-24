//! Complete, development-only stereo references. Opening authority belongs
//! to Nexus's read-only integrated comparison session. A file program, task,
//! model output, public probe, or independent evaluation cannot name a path.
//! Nothing here allocates, imports or signs protected evidence.
use super::*;
use std::io::{Read,Seek,SeekFrom};
use sha2::{Digest as _,Sha256};

pub(super) struct Recording{
    file:std::fs::File,
    bytes:u64,
    target:Value,
    original:String,
    case:String,
}
const FORMAT:&str="nexus.development-wave/1";

fn id(text:&str)->Result<()>{
    if text.len()!=64||!text.bytes().all(|c|c.is_ascii_digit()||(b'a'..=b'f').contains(&c)){
        return Err("E_TYPE: exact development digest required".into())
    }
    Ok(())
}

fn source_path(package:&std::path::Path,profile:&str,pin:&str,original:&str)->Result<std::path::PathBuf>{
    id(pin)?;id(original)?;
    let root=package.parent().and_then(|p|p.parent()).and_then(|p|p.parent())
        .ok_or("E_SCOPE: integrated producer required")?;
    if !root.is_absolute()||!matches!(profile,"E05"|"E06")||
        root.join("nexus-integrated-executables").join(profile).join(format!("{pin}.asterion"))!=package{
        return Err("E_SCOPE: expected the retained Sound or Voice file".into())
    }
    Ok(root.join("nexus-raster-v1").join(format!("{original}.source")))
}

// Check the entire original and the exact interleaved PCM in the same
// bounded pass. Odd chunk pads, unknown chunks and trailing metadata belong
// to the original digest, not the signal. Caller-provided offsets and
// lengths can never select a different portion of the recording.
fn scan(input:&mut impl Read,length:u64,rate:u64,wanted:&str,b:&mut Budget<'_>)->Result<(u64,Value)>{
    if !(44..=u64::from(u32::MAX)+8).contains(&length)||!(8000..=48000).contains(&rate){
        return Err("E_SHAPE: RIFF32 size or native observation clock".into())
    }
    let mut whole=Sha256::new();
    let mut pcm=Sha256::new();
    let mut read=|bytes:&mut[u8],signal:bool|->Result<()>{
        b.charge(bytes.len()as u64*(if signal{16}else{8}),bytes.len()as u64)?;
        input.read_exact(bytes)?;
        whole.update(&*bytes);
        if signal{pcm.update(&*bytes);}
        Ok(())
    };
    let le=|data:&[u8]|u64::from(u32::from_le_bytes([data[0],data[1],data[2],data[3]]));
    let mut header=[0u8;12];read(&mut header,false)?;
    if &header[..4]!=b"RIFF"||le(&header[4..8])+8!=length||&header[8..]!=b"WAVE"{
        return Err("E_TYPE: complete bounded WAV recording required".into())
    }
    let mut position=12u64;
    let mut data=None;
    let mut format=false;
    let mut buffer=[0u8;65536];
    while position<length{
        if length-position<8{return Err("E_TRUNCATED: WAV chunk header".into())}
        let mut chunk=[0u8;8];read(&mut chunk,false)?;
        position+=8;
        let size=le(&chunk[4..]);
        let end=position+size+(size&1);
        if end>length{return Err("E_TRUNCATED: WAV chunk payload".into())}
        let samples=&chunk[..4]==b"data";
        let mut left=size;
        if samples{
            if data.is_some()||size%4!=0||size<512{return Err("E_SHAPE: one full paired stereo recording required".into())}
            data=Some((position,size/4));
        }else if &chunk[..4]==b"fmt "{
            if format||size<16{return Err("E_TYPE: unique WAV format block required".into())}
            let mut fmt=[0;16];read(&mut fmt,false)?;
            if fmt[..4]!=[1,0,2,0]||le(&fmt[4..])!=rate||le(&fmt[8..])!=4*rate||fmt[12..]!=[4,0,16,0]{
                return Err("E_INCOMPATIBLE: stereo PCM16 with exact native sample rate required".into())
            }
            left-=16;format=true;
        }
        while left>0{
            let n=left.min(buffer.len()as u64)as usize;
            read(&mut buffer[..n],samples)?;left-=n as u64;
        }
        if size&1!=0{read(&mut buffer[..1],false)?;}
        position=end;
    }
    let (offset,frames)=data.ok_or("E_INCOMPLETE: WAV data")?;
    if !format||format!("{:x}",whole.finalize())!=wanted{
        return Err("E_INTEGRITY: changed development recording".into())
    }
    Ok((offset,json!({"signal":"exported-pcm/1","shape":[1,2,frames],"sampleRate":rate,"pcm":format!("{:x}",pcm.finalize())})))
}

pub(super) fn open(session:&NativeSession,q:&Value,b:&mut Budget<'_>)->Result<Recording>{
    let grant=session.development_audio.as_ref().ok_or("E_PERMISSION: no development recording grant")?;
    let case=operative::field(q,"developmentWave")?;id(case)?;
    let profile=match session.source.reader.manifest().manifest.profile{
        Some(Profile::Executable(5))=>"E05",Some(Profile::Executable(6))=>"E06",
        _=>return Err("E_SCOPE: not a Sound or Voice comparison".into())
    };
    let pin=session.source.reader.preserved_sha256().ok_or("E_PERMISSION: read-only pinned comparison required")?.to_string();
    let row=grant["cases"].get(case).ok_or("E_PERMISSION: recording not in opening workload")?;
    let original=operative::field(row,"source")?;id(original)?;
    let rate=row["sampleRate"].as_u64().ok_or("E_TYPE: approved sample rate")?;
    if session.embedded_library.is_none()||!session.compute||session.edit||session.output_only||
        session.source.reader.authority()!=AuthorityState::Authorized||grant["profile"]!=profile||
        grant["namespace"]!=session.source.namespace()||grant["producer"]!=pin||grant["expected"]!=session.source.revision()||
        row["schema"]!=FORMAT||q["method"]!="nativeProductionProbe"||q["expected"]!=grant["expected"]||
        q["observationPolicy"]!="nexus.production-structure/1"||profile=="E05"&&rate!=16000||
        q.get("target").is_some()||q.get("editionTarget").is_some()||q.get("profile").is_some()||
        q.get("historicalDigestOnly").is_some()||q.get("routedPreview").is_some(){
        return Err("E_PERMISSION: exact read-only development case required".into())
    }
    if !(0..3).any(|stream|{
        let expected=Sha256::digest(format!("nexus.paired-preservation/2/{case}/{stream}").as_bytes());
        q["seed"].as_array().is_some_and(|s|s.len()==32&&s.iter().zip(expected.iter().copied()).all(|(v,n)|v.as_u64()==Some(u64::from(n))))
    }){return Err("E_INTEGRITY: unexpected development seed".into())}
    let path=source_path(&session.path,profile,&pin,original)?;
    if session.path.canonicalize()?!=session.path||path.canonicalize()?!=path||!path.symlink_metadata()?.is_file(){
        return Err("E_PATH: retained development original required".into())
    }
    let mut options=std::fs::OpenOptions::new();
    options.read(true);
    #[cfg(target_os="android")]{
        use std::os::unix::fs::OpenOptionsExt;
        options.custom_flags(libc::O_NOFOLLOW|libc::O_NONBLOCK);
    }
    let mut file=options.open(path)?;
    let meta=file.metadata()?;
    let bytes=meta.len();
    if !meta.is_file()||row["bytes"]!=bytes{return Err("E_INTEGRITY: retained WAV extent".into())}
    if b.limits.memory_bytes<131072{return Err("E_RESOURCE_EXHAUSTED: recording input block".into())}
    let (offset,target)=scan(&mut file,bytes,rate,original,b)?;
    if row["frames"]!=target["shape"][2]{return Err("E_INTEGRITY: development reference frame count".into())}
    file.seek(SeekFrom::Start(offset))?;
    Ok(Recording{file,bytes,target,original:original.to_string(),case:case.to_string()})
}

fn adapt_note_clock(case:&Value,rate:u64,reference:u64)->Result<Value>{
        if rate==reference{return Ok(case.clone())}
        if rate!=48000||reference==0||rate%reference!=0{return Err("E_INCOMPATIBLE: no common Voice development clock".into())}
        let mut adapted=case.clone();
        let notes=adapted["notes"].as_array_mut().ok_or("E_SHAPE: frozen note duration")?;
        for note in notes{
            let frames=note["samples"].as_u64().filter(|v|*v>0).ok_or("E_SHAPE: note duration")?;
            note["samples"]=json!(frames.checked_mul(rate/reference).ok_or("E_CLOCK: note duration extent")?);
        }
        Ok(adapted)
}

impl Recording{
    // A frozen suite expresses note durations in its reference frame clock.
    // The acquired producer gets the identical physical duration using
    // its signed production clock, never a caller-selected target rate.
    pub(super) fn case_for(&self,session:&NativeSession,case:&Value,b:&mut Budget<'_>)->Result<Value>{
        let manifest=&session.source.reader.manifest().manifest;
        if manifest.profile!=Some(Profile::Executable(6)){return Ok(case.clone())}
        let id=manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: signed Voice profile")?.object.to_string();
        let profile=session.source.record("objects",&id,b)?.ok_or("E_INCOMPLETE: Voice profile")?;
        let id=profile["payload"]["content"]["executable.production"][0].as_str().ok_or("E_INCOMPLETE: Voice production")?;
        let production=session.source.record("objects",id,b)?.ok_or("E_INCOMPLETE: Voice production record")?;
        let rate=production["payload"]["sampleRate"].as_u64().ok_or("E_SHAPE: Voice clock")?;
        let reference=self.target["sampleRate"].as_u64().ok_or("E_SHAPE: reference clock")?;
        adapt_note_clock(case,rate,reference)
    }

    pub(super) fn observe(self,result:&Value,voice:bool,rate:usize,b:&mut Budget<'_>,cancel:&AtomicBool)->Result<(Value,Value)>{
        let reference=usize::try_from(self.target["sampleRate"].as_u64().ok_or("E_SHAPE: reference sample clock")?)?;
        let (mut errors,rendered_frames,rendered_channels)=if voice{
            if rate!=reference&&(rate!=48000||rate%reference!=0){return Err("E_INCOMPATIBLE: actual Voice clock differs from approved observation".into())}
            phone_pcm::development_voice(result,&self.target,rate,reference,self.file,self.bytes,b,cancel)?
        }else{
            if rate!=reference{return Err("E_INCOMPATIBLE: development clock differs from producer".into())}
            (phone_pcm::recording(result,&self.target,false,rate,self.file,self.bytes,b,cancel)?,0,2)
        };
        let metadata=errors.as_object_mut().ok_or("E_TYPE: missing delivered acoustic axes")?;
        let frames=metadata.remove("exportedSamples").ok_or("E_INCOMPLETE: delivered audio required")?;
        let mut details=json!({"schema":FORMAT,"sampleRate":reference,"frames":self.target["shape"][2],
            "bytes":self.bytes,"source":self.original,"case":self.case,"exportedSamples":frames});
        if voice&&(rate!=reference||rendered_channels!=2){
            details["renderedRate"]=json!(rate);
            details["renderedFrames"]=json!(rendered_frames);
            details["renderedChannels"]=json!(rendered_channels);
            details["comparisonProjection"]=json!("voice-reference-clock-observation/1");
        }
        if let Some(n)=metadata.remove("recurrencePairs"){details["recurrencePairs"]=n;}
        Ok((errors,details))
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::path::Path;
    #[test]fn frozen_note_clock_changes_only_the_native_sample_counts()->Result<()>{
        let case=json!({"brief":"test","argument":[1,2],"notes":[{"frequency_hz":200.,"samples":123},{"frequency_hz":300.,"samples":77}]});
        let projected=adapt_note_clock(&case,48000,8000)?;
        assert_eq!(projected["notes"][0]["samples"],738);
        assert_eq!(projected["notes"][1]["samples"],462);
        assert_eq!(projected["notes"][1]["frequency_hz"],case["notes"][1]["frequency_hz"]);
        assert_eq!(projected["argument"],case["argument"]);
        assert_eq!(case["notes"][0]["samples"],123);
        assert!(adapt_note_clock(&case,44100,8000).is_err());
        Ok(())
    }
    #[test]fn digest_must_belong_to_the_opened_integrated_producer(){
        let original="b".repeat(64);let sha="a".repeat(64);
        let path=format!("/private/nexus-integrated-executables/E05/{sha}.asterion");
        assert_eq!(source_path(Path::new(&path),"E05",&sha,&original).unwrap(),
            Path::new("/private/nexus-raster-v1").join(format!("{original}.source")));
        assert!(source_path(Path::new(&path),"E06",&sha,&original).is_err());
        assert!(source_path(Path::new(&path),"E05",&sha,"../other").is_err());
    }
    #[test]fn ancillary_bytes_are_authenticated_but_not_part_of_the_signal()->Result<()>{
        let mut f=b"RIFF".to_vec();
        f.extend_from_slice(&558u32.to_le_bytes());f.extend_from_slice(b"WAVEfmt ");
        f.extend_from_slice(&16u32.to_le_bytes());f.extend_from_slice(&[1,0,2,0]);
        f.extend_from_slice(&16000u32.to_le_bytes());f.extend_from_slice(&64000u32.to_le_bytes());
        f.extend_from_slice(&[4,0,16,0]);f.extend_from_slice(b"data");f.extend_from_slice(&512u32.to_le_bytes());
        f.extend_from_slice(&[3;512]);f.extend_from_slice(b"JUNK");f.extend_from_slice(&[1,0,0,0,99,0]);
        let pin=format!("{:x}",Sha256::digest(&f));
        let stop=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&stop);
        let (offset,target)=scan(&mut f.as_slice(),f.len()as u64,16000,&pin,&mut b)?;
        assert_eq!(offset,44);assert_eq!(target["shape"][2],128);
        assert_eq!(target["pcm"],format!("{:x}",Sha256::digest([3u8;512])));
        f[564]=88;
        assert!(scan(&mut f.as_slice(),f.len()as u64,16000,&pin,&mut b).is_err());
        assert!(scan(&mut f.as_slice(),f.len()as u64,8000,&pin,&mut b).is_err());
        Ok(())
    }
}
