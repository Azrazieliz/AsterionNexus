//! Lossless retained audio blocks and complete conventional output production.
//! Intermediates are real IEEE-float64 WAVE files. Mastering measures the actual
//! continuous stream, including every block boundary, before one common gain
//! is applied to the complete mix and aligned independently playable stems.
use super::{amount,number,size,Signal};
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{io::Cursor,sync::atomic::AtomicBool};

pub(super) const FLOAT_GUID:[u8;16]=[3,0,0,0,0,0,16,0,128,0,0,170,0,56,155,113];
fn count(a:usize,b:usize)->Result<usize>{a.checked_mul(b).ok_or_else(||"E_LIMIT: retained audio extent".into())}
fn finite(x:f64)->Result<f64>{if x.is_finite(){Ok(x)}else{Err("E_NUMERIC: finite retained audio sample".into())}}

pub(crate) fn float_wav(program:&Value,value:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<u8>>{
    let signal=Signal::read(value,b,c)?;let rate=u32::try_from(size(&program["sampleRate"] )?)?;
    if program["layout"]!="NCT"||program["bitDepth"]!=64||!(1..=8).contains(&signal.channels)||rate==0{return Err("E_TYPE: actual float64 WAVE profile".into());}
    let bytes=count(count(signal.samples,signal.channels)?,8)?;let data=u32::try_from(bytes)?;let riff=data.checked_add(72).ok_or("E_LIMIT: standard WAVE extent")?;
    b.reserve(amount(bytes.checked_add(80).ok_or("E_LIMIT: float64 WAVE size")?,1)?)?;let mut output=Vec::with_capacity(bytes+80);
    output.extend_from_slice(b"RIFF");output.extend_from_slice(&riff.to_le_bytes());output.extend_from_slice(b"WAVEfmt ");output.extend_from_slice(&40u32.to_le_bytes());
    output.extend_from_slice(&0xfffeu16.to_le_bytes());output.extend_from_slice(&(signal.channels as u16).to_le_bytes());output.extend_from_slice(&rate.to_le_bytes());
    output.extend_from_slice(&rate.checked_mul(u32::try_from(signal.channels*8)?).ok_or("E_LIMIT: float64 WAVE byte rate")?.to_le_bytes());
    output.extend_from_slice(&(signal.channels as u16*8).to_le_bytes());output.extend_from_slice(&64u16.to_le_bytes());output.extend_from_slice(&22u16.to_le_bytes());
    output.extend_from_slice(&64u16.to_le_bytes());output.extend_from_slice(&crate::owned_codec::conventional_wave_mask(signal.channels)?.to_le_bytes());output.extend_from_slice(&FLOAT_GUID);
    output.extend_from_slice(b"fact");output.extend_from_slice(&4u32.to_le_bytes());output.extend_from_slice(&u32::try_from(signal.samples)?.to_le_bytes());
    output.extend_from_slice(b"data");output.extend_from_slice(&data.to_le_bytes());
    for frame in 0..signal.samples{b.charge(signal.channels as u64,c)?;for ch in 0..signal.channels{output.extend_from_slice(&signal.value(ch,frame).to_le_bytes());}}
    signal.release(b);Ok(output)
}

struct Wave{bytes:Vec<u8>,channels:usize,samples:usize,rate:usize}
impl Wave{
    fn read(value:&Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let raw=value.get("nativeBytes").unwrap_or(value).as_array().ok_or("E_TYPE: actual retained WAVE bytes")?;
        b.reserve(amount(raw.len(),1)?)?;b.charge(raw.len()as u64,c)?;let mut bytes=Vec::with_capacity(raw.len());
        for block in raw.chunks(65536){b.charge(0,c)?;for value in block{bytes.push(u8::try_from(value.as_u64().ok_or("E_TYPE: exact WAVE octet")?)?);}}
        Self::parsed(bytes)
    }
    fn parsed(bytes:Vec<u8>)->Result<Self>{let(channels,samples,rate)=header(&bytes,bytes.len())?;Ok(Self{bytes,channels,samples,rate})}
    fn sample(&self,index:usize,channel:usize)->Result<f64>{let start=80+(index*self.channels+channel)*8;
        finite(f64::from_le_bytes(self.bytes[start..start+8].try_into()?))}
}
pub(super) fn header(bytes:&[u8],length:usize)->Result<(usize,usize,usize)>{
        if bytes.len()<80||&bytes[..4]!=b"RIFF"||&bytes[8..16]!=b"WAVEfmt "||&bytes[60..64]!=b"fact"||&bytes[72..76]!=b"data"{return Err("E_TYPE: exact retained float64 WAVE header".into());}
        let u16at=|start:usize|u16::from_le_bytes([bytes[start],bytes[start+1]]);
        let u32at=|start:usize|u32::from_le_bytes([bytes[start],bytes[start+1],bytes[start+2],bytes[start+3]]);
        let channels=usize::from(u16at(22));let rate=usize::try_from(u32at(24))?;let samples=usize::try_from(u32at(68))?;
        if !(1..=8).contains(&channels)||rate==0||samples==0||u32at(16)!=40||u16at(20)!=0xfffe||u16at(34)!=64||u16at(36)!=22||u16at(38)!=64||
            u32at(40)!=crate::owned_codec::conventional_wave_mask(channels)?||bytes[44..60]!=FLOAT_GUID||u32at(64)!=4||
            usize::try_from(u32at(4))?.checked_add(8)!=Some(length)||usize::try_from(u32at(76))?.checked_add(80)!=Some(length)||
            count(count(samples,channels)?,8)?.checked_add(80)!=Some(length)||usize::from(u16at(32))!=channels*8||usize::try_from(u32at(28))?!=count(rate,channels*8)?{
                return Err("E_INTEGRITY: retained WAVE clock, layout or byte extent".into());}
        Ok((channels,samples,rate))
}

pub(crate) fn decode_float_wav(bytes:Vec<u8>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    use sha2::{Digest,Sha256};let wave=Wave::parsed(bytes)?;let count=count(wave.channels,wave.samples)?;
    b.reserve(amount(count,std::mem::size_of::<Value>()+8)?)?;let mut values=Vec::with_capacity(count);
    for ch in 0..wave.channels{for frame in 0..wave.samples{b.charge(1,c)?;values.push(wave.sample(frame,ch)?);}}
    b.charge(wave.bytes.len()as u64,c)?;Ok(json!({"audio":{"shape":[1,wave.channels,wave.samples],"values":values,"dtype":"float64"},
        "sampleRate":wave.rate,"sourceSha256":format!("{:x}",Sha256::digest(&wave.bytes))}))
}

struct Blocks{waves:Vec<Wave>,starts:Vec<usize>,channels:usize,samples:usize,rate:usize,retained:u64}
impl Blocks{
    fn read(value:&Value,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let raw=value.as_array().filter(|v|!v.is_empty()&&v.len()<=maximum).ok_or("E_BUDGET: actual retained audio block population")?;
        let metadata=amount(raw.len(),256)?;b.reserve(metadata)?;let mut result=Self{waves:Vec::with_capacity(raw.len()),starts:Vec::with_capacity(raw.len()),channels:0,samples:0,rate:0,retained:metadata};
        for block in raw{b.charge(1,c)?;let wave=Wave::read(&block["bytes"],b,c)?;
            if block["startSample"].as_u64()!=Some(result.samples as u64)||result.channels!=0&&(wave.channels!=result.channels||wave.rate!=result.rate){return Err("E_CLOCK: complete contiguous equal-clock audio blocks required".into());}
            result.channels=wave.channels;result.rate=wave.rate;result.starts.push(result.samples);
            result.samples=result.samples.checked_add(wave.samples).ok_or("E_LIMIT: complete audio duration")?;
            result.retained=result.retained.checked_add(wave.bytes.len()as u64).ok_or("E_LIMIT: retained audio bytes")?;result.waves.push(wave);
        }Ok(result)
    }
    fn sample(&self,index:usize,ch:usize)->Result<f64>{let part=self.starts.partition_point(|start|*start<=index).checked_sub(1).ok_or("E_RANGE: audio block position")?;
        self.waves[part].sample(index-self.starts[part],ch)}
    fn release(self,b:&mut Budget){b.release(self.retained);}
    fn peak(&self,factor:usize,support:usize,b:&mut Budget,c:&AtomicBool)->Result<f64>{
        if factor<2||support==0{return Err("E_TYPE: actual continuous true-peak reconstruction".into());}
        let taps=support.checked_mul(2).and_then(|v|v.checked_add(1)).ok_or("E_LIMIT: actual audio reconstruction support")?;
        b.reserve(amount(taps,8)?)?;let mut weights=vec![0.;taps];let mut peak=0f64;
        for point in 0..count(self.samples,factor)?{
            let work=count(taps,self.channels.checked_mul(self.waves.len().ilog2()as usize+3).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: continuous peak work")?)?;
            b.charge(work as u64,c)?;let whole=point/factor;let phase=(point%factor)as f64/factor as f64;let mut total=0.;
            for(tap,weight)in weights.iter_mut().enumerate(){let distance=phase-(tap as f64-support as f64);let angle=std::f64::consts::PI*distance;
                let sinc=if angle.abs()<1e-14{1.}else{libm::sin(angle)/angle};let window=if distance.abs()<support as f64{0.5+0.5*libm::cos(std::f64::consts::PI*distance/support as f64)}else{0.};
                *weight=sinc*window;total+=*weight;
            }if !total.is_finite()||total.abs()<1e-15{return Err("E_NUMERIC: continuous audio reconstruction normalization".into());}
            for ch in 0..self.channels{let mut value=0.;for(tap,weight)in weights.iter().enumerate(){let index=whole as i128+tap as i128-support as i128;
                if index>=0&&index<self.samples as i128{value+=self.sample(index as usize,ch)?*weight/total;}}
                peak=peak.max(finite(value)?.abs());}
        }b.release(amount(taps,8)?);Ok(peak)
    }
}

pub(crate) fn master(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let maximum=size(&program["maximumBlocks"])?;let blocks=Blocks::read(&inputs["blocks"],maximum,b,c)?;let rate=size(&inputs["sampleRate"])?;
    if blocks.rate!=rate||blocks.samples>size(&program["maximumSamples"])?{return Err("E_SCOPE: complete retained audio clock".into());}
    let factor=size(&program["oversampling"])?;let support=size(&program["support"])?;let ceiling=number(&inputs["ceiling"])?;
    if !(0.0..=1.0).contains(&ceiling)||ceiling==0.{return Err("E_RANGE: actual complete-output ceiling".into());}
    let mix_peak=blocks.peak(factor,support,b,c)?;let mut peak=mix_peak;let mut references=Vec::new();
    let raw_refs=inputs["references"].as_array().ok_or("E_TYPE: actual aligned stem blocks")?;
    if raw_refs.len()>size(&program["maximumSources"])?{return Err("E_BUDGET: complete reference stem population".into());}
    for reference in raw_refs{let source=Blocks::read(&reference["blocks"],maximum,b,c)?;
        if source.rate!=rate||source.samples!=blocks.samples{return Err("E_CLOCK: isolated stems must share the complete mix origin and duration".into());}
        let actual=source.peak(factor,support,b,c)?;peak=peak.max(actual);references.push(json!({"id":reference["id"],"sampleCount":source.samples,"truePeak":actual}));source.release(b);
    }
    let gain=if peak>ceiling{ceiling/peak}else{1.};let retained=crate::native_program::value_bytes(&inputs["blocks"],b.max_bytes.saturating_sub(b.live_bytes),0)?;b.reserve(retained)?;
    let signal=json!({"schema":"asterion.audio-blocks/1","sampleRate":rate,"channels":blocks.channels,"samples":blocks.samples,"gain":gain,"blocks":inputs["blocks"]});
    let result=json!({"signal":signal,"sampleRate":rate,"clock":{"start":{"numerator":0,"denominator":1},"samples":blocks.samples,"rate":rate},"state":null,
        "measurement":{"method":"continuous-windowed-sinc","support":support,"oversampling":factor,"boundary":"zero-only-at-whole-output-edges",
            "before":mix_peak,"after":mix_peak*gain,"maximumRetainedStemOrMixPeak":peak,"masterGain":gain,"referenceStems":references,"independentStandardValidation":"pending"}});
    blocks.release(b);Ok(result)
}

pub(crate) fn quantize(value:f64,depth:usize)->Result<i32>{
    if !(-1.0..=1.0).contains(&value){return Err("E_PREDICATE: mastered complete audio sample ceiling".into());}
    let scale=(1u64<<(depth-1))as f64;let x=value*scale;let lower=libm::floor(x);let delta=x-lower;
    let rounded=if delta>0.5||delta==0.5&&(lower as i64)&1!=0{lower+1.}else{lower};Ok(rounded.clamp(-scale,scale-1.)as i32)
}

pub(crate) fn encode(program:&Value,value:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<u8>>{
    if value["schema"]!="asterion.audio-blocks/1"{return Err("E_TYPE: actual retained audio blocks".into());}
    let blocks=Blocks::read(&value["blocks"],size(&program["maximumBlocks"] )?,b,c)?;let gain=number(&value["gain"])?;
    let rate=size(&program["sampleRate"])?;let depth=size(&program["bitDepth"])?;
    if blocks.rate!=rate||value["sampleRate"].as_u64()!=Some(rate as u64)||value["samples"].as_u64()!=Some(blocks.samples as u64)||
        value["channels"].as_u64()!=Some(blocks.channels as u64)||!(0.0..=1.0).contains(&gain)||!matches!(depth,16|24|32)||blocks.samples>size(&program["maximumSamples"])?{
            return Err("E_TYPE: complete audio export clock, gain or quantization policy".into());}
    let bytes=if program["format"]=="wav"{
        let extent=count(count(blocks.samples,blocks.channels)?,depth/8)?.checked_add(128).ok_or("E_LIMIT: complete WAVE output")?;
        b.reserve(extent as u64)?;let mut cursor=Cursor::new(Vec::with_capacity(extent));
        let specification=hound::WavSpec{channels:blocks.channels as u16,sample_rate:u32::try_from(rate)?,bits_per_sample:depth as u16,sample_format:hound::SampleFormat::Int};
        {let mut writer=hound::WavWriter::new(&mut cursor,specification)?;for frame in 0..blocks.samples{b.charge(blocks.channels as u64*(blocks.waves.len().ilog2()as u64+2),c)?;
            for ch in 0..blocks.channels{writer.write_sample(quantize(blocks.sample(frame,ch)?*gain,depth)?)?;}}writer.finalize()?;}
        let mut output=cursor.into_inner();if blocks.channels>2{
            if output.len()<60||&output[..4]!=b"RIFF"||&output[8..16]!=b"WAVEfmt "||u16::from_le_bytes(output[20..22].try_into()?)!=0xfffe{return Err("E_INTEGRITY: explicit multichannel WAVE layout".into());}
            output[40..44].copy_from_slice(&crate::owned_codec::conventional_wave_mask(blocks.channels)?.to_le_bytes());}output
    }else if program["format"]=="flac"{flac(program,&blocks,gain,depth,b,c)?}else{return Err("E_UNSUPPORTED: complete audio block output codec".into());};
    blocks.release(b);Ok(bytes)
}

fn flac(program:&Value,source:&Blocks,gain:f64,depth:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<u8>>{
    use flacenc::{component::BitRepr,error::Verify,source::Fill};
    let block=size(&program["blockSize"])?;let order=size(&program["predictorOrder"])?;
    if !matches!(depth,16|24)||!(16..=65535).contains(&block)||!(1..=32).contains(&order){return Err("E_TYPE: actual FLAC block/predictor policy".into());}
    let mut config=flacenc::config::Encoder::default();config.block_size=block;config.multithread=false;config.subframe_coding.qlpc.lpc_order=order;
    let config=config.into_verified().map_err(|error|format!("E_TYPE: FLAC encoder profile {error:?}"))?;
    let scratch=amount(count(source.channels,block)?,128)?;b.reserve(scratch)?;
    let mut framebuf=flacenc::source::FrameBuf::with_size(source.channels,block)?;let mut context=flacenc::source::Context::new(depth,source.channels);
    let mut stream=flacenc::component::Stream::new(source.rate,source.channels,depth)?;stream.stream_info_mut().set_block_sizes(block,block)?;let mut retained=0u64;
    for(ordinal,start)in(0..source.samples).step_by(block).enumerate(){let length=block.min(source.samples-start);
        b.charge(count(count(length,source.channels)?,order.checked_mul(order).and_then(|v|v.checked_add(128+source.waves.len().ilog2()as usize)).ok_or("E_LIMIT: FLAC block work")?)? as u64,c)?;
        let mut pcm=Vec::with_capacity(length*source.channels);for frame in start..start+length{for ch in 0..source.channels{pcm.push(quantize(source.sample(frame,ch)?*gain,depth)?);}}
        framebuf.fill_interleaved(&pcm)?;context.fill_interleaved(&pcm)?;
        let memory=amount(count(length,source.channels)?,32)?.checked_add(amount(source.channels,1024)?).ok_or("E_LIMIT: retained FLAC frame")?;
        b.reserve(memory)?;retained=retained.checked_add(memory).ok_or("E_LIMIT: retained FLAC stream")?;
        let frame=flacenc::encode_fixed_size_frame(&config,&framebuf,ordinal,stream.stream_info())?;stream.add_frame(frame);
    }
    if context.total_samples()!=source.samples{return Err("E_INTEGRITY: complete FLAC sample count".into());}
    stream.stream_info_mut().set_total_samples(source.samples);stream.stream_info_mut().set_md5_digest(&context.md5_digest());
    let bits=stream.count_bits();b.reserve((bits.checked_add(7).ok_or("E_LIMIT: complete FLAC output")?/8)as u64)?;b.charge(bits as u64,c)?;
    let mut sink=flacenc::bitsink::ByteSink::with_capacity(bits);stream.write(&mut sink)?;let bytes=sink.into_inner();drop(stream);drop(framebuf);b.release(retained);b.release(scratch);Ok(bytes)
}

#[cfg(test)]mod tests{
    use super::*;
    fn budget()->Budget{Budget::new(1<<28,100_000_000)}
    fn block(samples:&[f64],start:usize)->Result<Value>{
        let bytes=float_wav(&json!({"sampleRate":48000,"layout":"NCT","bitDepth":64}),
            &json!({"shape":[1,1,samples.len()],"values":samples}),&mut budget(),&AtomicBool::new(false))?;
        Ok(json!({"startSample":start,"bytes":{"nativeBytes":bytes}}))
    }
    fn policy()->Value{json!({"maximumBlocks":64,"maximumSamples":4096,"maximumSources":8,"support":8,"oversampling":4})}
    #[test]fn float64_retention_preserves_exact_samples_above_unmastered_ceiling()->Result<()>{
        let input=[-2.5,-0.,0.125,f64::from_bits(0x3fd5555555555555),3.25];let actual=block(&input,0)?;
        let wave=Wave::read(&actual["bytes"],&mut budget(),&AtomicBool::new(false))?;
        for(index,value)in input.iter().enumerate(){assert_eq!(wave.sample(index,0)?.to_bits(),value.to_bits());}
        assert_eq!(&wave.bytes[44..60],&FLOAT_GUID);assert_eq!(wave.samples,input.len());Ok(())
    }
    #[test]fn complete_peak_includes_actual_interblock_reconstruction()->Result<()>{
        let values=[0.,0.7,-0.9,0.8,-0.4,0.95,-0.8,0.];let whole=json!([block(&values,0)?]);
        let split=json!([block(&values[..3],0)?,block(&values[3..5],3)?,block(&values[5..],5)?]);
        let input=|blocks:Value|json!({"blocks":blocks,"references":[],"sampleRate":48000,"ceiling":0.8});
        let full=master(&policy(),&input(whole),&mut budget(),&AtomicBool::new(false))?;
        let segmented=master(&policy(),&input(split),&mut budget(),&AtomicBool::new(false))?;
        assert_eq!(full["measurement"],segmented["measurement"]);assert!(number(&segmented["measurement"]["after"])?<=0.8+1e-14);Ok(())
    }
    #[test]fn missing_or_reordered_audio_blocks_cannot_be_published()->Result<()>{
        let invalid=json!([block(&[0.1,0.2],0)?,block(&[0.3,0.4],3)?]);
        assert!(Blocks::read(&invalid,4,&mut budget(),&AtomicBool::new(false)).is_err());
        let mut damaged=block(&[0.1,0.2],0)?;damaged["bytes"]["nativeBytes"][76]=json!(0);
        assert!(Blocks::read(&json!([damaged]),4,&mut budget(),&AtomicBool::new(false)).is_err());Ok(())
    }
    #[test]fn retained_reference_stems_share_one_actual_master_gain_and_clock()->Result<()>{
        let mixed=json!([block(&[0.1,0.2],0)?,block(&[0.3,0.2],2)?]);let source=json!([block(&[2.,1.,0.5,0.],0)?]);
        let result=master(&policy(),&json!({"blocks":mixed,"references":[{"id":"actual-stem","blocks":source}],"sampleRate":48000,"ceiling":0.9}),
            &mut budget(),&AtomicBool::new(false))?;
        assert!(number(&result["measurement"]["masterGain"])?<0.5);
        let bad=json!({"blocks":result["signal"]["blocks"],"references":[{"id":"short","blocks":[block(&[0.1],0)?]}],"sampleRate":48000,"ceiling":0.9});
        assert!(master(&policy(),&bad,&mut budget(),&AtomicBool::new(false)).is_err());Ok(())
    }
    #[test]fn complete_wave_export_contains_every_actual_block_sample()->Result<()>{
        let signal=json!({"schema":"asterion.audio-blocks/1","sampleRate":48000,"channels":1,"samples":4,"gain":0.5,
            "blocks":[block(&[0.25,-0.5],0)?,block(&[1.,-0.75],2)?]});
        let bytes=encode(&json!({"format":"wav","sampleRate":48000,"bitDepth":24,"maximumBlocks":8,"maximumSamples":32}),&signal,&mut budget(),&AtomicBool::new(false))?;
        let mut reader=hound::WavReader::new(Cursor::new(bytes))?;assert_eq!(reader.duration(),4);
        let values=reader.samples::<i32>().collect::<std::result::Result<Vec<_>,_>>()?;
        assert_eq!(values,vec![1<<20,-(1<<21),1<<22,-3*(1<<20)]);Ok(())
    }
    #[test]fn cancellation_and_peak_work_are_admitted_before_completion()->Result<()>{
        let actual=json!({"blocks":[block(&[0.5,0.4,0.3,0.2],0)?],"references":[],"sampleRate":48000,"ceiling":0.9});
        assert!(master(&policy(),&actual,&mut budget(),&AtomicBool::new(true)).is_err());
        assert!(master(&policy(),&actual,&mut Budget::new(1<<20,10),&AtomicBool::new(false)).is_err());Ok(())
    }
}
