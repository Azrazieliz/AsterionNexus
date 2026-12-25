//! Sequential independently held PCM. All windows include both channels.
//! Preserve the original feature calculation for short jobs. Longer jobs
//! compare local paths plus changes in dynamics across window boundaries.
use super::*;
use std::io::Read;
use sha2::{Digest as _,Sha256};

fn rms(samples:&[f64])->f64{libm::sqrt(samples.iter().map(|x|x*x).sum::<f64>()/samples.len()as f64)}

// The learned wave can precede conditioning, cropping, gain and quantization.
// Observe the exact delivery, never normalize away any of those operations.
fn delivered(result:&Value,rate:usize,phrase:bool,allow_mono:bool,b:&mut Budget<'_>,c:&AtomicBool)->Result<(Vec<usize>,Vec<f64>,f64,usize)>{
    let artifact=&array(&result["artifacts"],1)?[0];
    if artifact["mime"]!="audio/wav"{return Err("E_TYPE: delivered audio artifact".into())}
    let mut numeric=crate::owned_inference::Budget::new(b.limits.memory_bytes/4,b.limits.work.saturating_sub(b.work));
    let bytes=crate::owned_codec::checked_source_bytes(artifact,&mut numeric,c);
    b.record_observed(numeric.work,0,false)?;
    let bytes=bytes?;b.charge(bytes.len()as u64*8,0)?;
    if artifact["sha256"]!=format!("{:x}",Sha256::digest(&bytes)){return Err("E_INTEGRITY: delivered WAV hash".into())}
    let mut input=hound::WavReader::new(std::io::Cursor::new(bytes))?;
    let spec=input.spec();
    let n=usize::try_from(input.duration())?;
    let channels=usize::from(spec.channels);
    if spec.sample_format!=hound::SampleFormat::Int||!(channels==2||allow_mono&&channels==1)||spec.sample_rate as usize!=rate||
        !matches!(spec.bits_per_sample,16|24|32)||n<128||n>observation_capacity(b,96)?{
        return Err("E_SHAPE: delivered stereo sample extent or clock".into())
    }
    let scale=(1u64<<(spec.bits_per_sample-1))as f64;
    let mut planar=vec![0.;n*2];let mut clipped=0usize;let mut total=0usize;
    for (i,s) in input.samples::<i32>().enumerate(){
        if i%1024==0{b.charge(1024*32,0)?;}
        if i>=channels*n{return Err("E_SHAPE: WAV extent".into())}
        let sample=s?;
        let clipped_at_source=f64::from(sample).abs()>=scale-1.;
        let (code,scale)=if phrase{
            (f64::from(super::super::voice_phrase::pcm24(sample,spec.bits_per_sample)?),8388608.)
        }else{(f64::from(sample),scale)};
        if clipped_at_source||code.abs()>=scale-1.{clipped+=1;}
        planar[(i%channels)*n+i/channels]=code/scale;total+=1;
    }
    if total!=channels*n{return Err("E_INCOMPLETE: truncated waveform".into())}
    // Duplicate the mono channel only in the comparison vector. The actual
    // retained recording stays mono; no stereo output is claimed.
    if channels==1{let (first,second)=planar.split_at_mut(n);second.copy_from_slice(first);}
    Ok((vec![1,2,n],planar,clipped as f64/total as f64,channels))
}

// Compare pitch-class motion and accent recurrence across window boundaries.
// The ring contains measurements of this job only. It never trains a producer.
#[derive(Clone,Copy,Default)]
struct Event{chroma:[f64;12],energy:f64}
impl Event{
    fn measure(x:&[f64],n:usize,lo:usize,hi:usize,rate:usize,b:&mut Budget<'_>)->Result<Self>{
        let mut event=Self::default();let width=hi-lo;
        b.charge(width as u64*2048+8192,0)?;
        let taper=(0..width).map(|i|0.5-0.5*libm::cos(std::f64::consts::TAU*i as f64/(width-1)as f64)).collect::<Vec<_>>();
        for channel in 0..2{
            let signal=&x[channel*n+lo..channel*n+hi];
            let mean=signal.iter().sum::<f64>()/width as f64;
            let data=signal.iter().zip(&taper).map(|(v,t)|(v-mean)*t).collect::<Vec<_>>();
            event.energy+=rms(signal)*0.5;
            for note in 0..60{
                let hz=55.*libm::exp2(note as f64/12.);
                let a=2.*libm::cos(std::f64::consts::TAU*hz/rate as f64);
                let(mut l1,mut l2)=(0.,0.);
                for &v in &data{let y=v+a*l1-l2;l2=l1;l1=y;}
                event.chroma[note%12]+=libm::sqrt((l1*l1+l2*l2-a*l1*l2).max(0.));
            }
        }
        let norm=event.chroma.iter().sum::<f64>().max(1e-10);
        for x in &mut event.chroma{*x/=norm;}
        Ok(event)
    }
    fn distance(self,other:Self)->f64{
        self.chroma.iter().zip(other.chroma).map(|(x,y)|(x-y).abs()).sum::<f64>()*0.5
    }
}
struct Structure{
    ring:Vec<[Event;2]>,count:usize,chroma:f64,accent:f64,returns:f64,comparisons:usize,
}
impl Structure{
    fn next(&mut self,events:[Event;2]){
        let [x,y]=events;
        self.chroma+=x.distance(y);
        if self.count>0{
            let [p,q]=self.ring[(self.count-1)%256];
            self.accent+=((x.energy-p.energy).max(0.)-(y.energy-q.energy).max(0.)).abs();
        }
        for lag in [1,2,3,4,6,8,12,16,24,32,48,64,96,128,192,256]{
            if lag>self.count{break}
            let [p,q]=self.ring[(self.count-lag)%256];
            self.returns+=(x.distance(p)-y.distance(q)).abs();
            self.comparisons+=1;
        }
        self.ring[self.count%256]=events;self.count+=1;
    }
}

pub(super) fn observe(result:&Value,target:&Value,voice:bool,rate:usize,file:std::fs::File,
                      pair:Option<(&Value,std::fs::File)>,b:&mut Budget<'_>,c:&AtomicBool)->Result<Value>{
    observe_signal(result,target,voice,rate,file,None,pair,b,c)
}
// A separately admitted development RIFF has already been walked and
// positioned at its sole PCM block. This exception cannot be requested
// through JSON and does not relax the isolated raw witness size check.
pub(super) fn recording(result:&Value,target:&Value,voice:bool,rate:usize,file:std::fs::File,
                        size:u64,b:&mut Budget<'_>,c:&AtomicBool)->Result<Value>{
    observe_signal(result,target,voice,rate,file,Some(size),None,b,c)
}
fn observe_signal(result:&Value,target:&Value,voice:bool,rate:usize,mut file:std::fs::File,container:Option<u64>,
                      pair:Option<(&Value,std::fs::File)>,b:&mut Budget<'_>,c:&AtomicBool)->Result<Value>{
    let payload=&result["objects"][1]["payload"];
    let actual=target["signal"]=="exported-pcm/1";
    let (shape,out,clip,channels)=if actual{delivered(result,rate,pair.is_some(),voice,b,c)?}else{
        let (shape,out)=tensor(&payload["audio"],3,observation_capacity(b,160)?)?;
        let channels=shape[1];(shape,out,0.,channels)
    };
    let contrast=if let Some((annotations,foil))=pair{
        if !actual||!voice{return Err("E_SCOPE: vocal contrast needs real delivered PCM".into())}
        Some(vocal_pair::measure(&out,shape[2],rate,target,&mut file,annotations,foil,None,b)?)
    }else{None};
    let mut errors=measure(payload,target,voice,rate,file,container,b,actual,shape,&out,clip,None,|start,n,channels,stride,b|{
        b.check()?;
        let mut block=Vec::with_capacity(n*channels);
        for channel in 0..channels{
            let offset=channel*stride+start;
            block.extend_from_slice(&out[offset..offset+n]);
        }
        Ok(block)
    })?;
    if voice&&actual&&channels==1{errors["actualChannels"]=json!(channels);}
    if let Some([miss,distance,ratio])=contrast{
        errors["contrastMiss"]=json!(miss);
        errors["contrastDistance"]=json!(distance);
        errors["contrastLoss"]=json!(ratio);
    }
    Ok(errors)
}

// A sequence's source advances the same signed producer with its own
// previously emitted audio. It cannot access the sealed comparison file.
pub(super) fn sequence(target:&Value,frames:usize,rate:usize,file:std::fs::File,b:&mut Budget<'_>,
    mut render:impl FnMut(usize,usize,&mut Budget<'_>)->Result<Vec<f64>>)->Result<Value>{
    measure(&Value::Null,target,false,rate,file,None,b,true,vec![1,2,frames],&[],0.,None,
        |start,n,_,_,b|render(start,n,b))
}

// A gap is an explicitly requested silent region, not a phone or a note.
// Only the two-phrase observer can supply one; no timeline field or
// producer assertion can waive the single-phrase clock checks.
pub(super) fn phrases(payload:&Value,target:&Value,rate:usize,file:std::fs::File,b:&mut Budget<'_>,
                      out:&[f64],clip:f64,split:usize,start:usize,end:usize)->Result<Value>{
    let frames=out.len()/2;
    if out.len()!=2*frames||split==0||start<128||start>end||end.saturating_add(128)>frames||
        (0..2).any(|c|out[c*frames+start..c*frames+end].iter().any(|v|*v!=0.)){
        return Err("E_CLOCK: incomplete vocal program or non-silent pause".into())
    }
    measure(payload,target,true,rate,file,None,b,true,vec![1,2,frames],out,clip,Some((split,start,end)),
        |offset,n,_,stride,b|{
            b.check()?;
            let mut chunk=Vec::with_capacity(n*2);
            for channel in 0..2{
                let first=channel*stride+offset;
                chunk.extend_from_slice(&out[first..first+n]);
            }
            Ok(chunk)
        })
}

fn measure(payload:&Value,target:&Value,voice:bool,rate:usize,mut file:std::fs::File,container:Option<u64>,b:&mut Budget<'_>,
    actual:bool,shape:Vec<usize>,out:&[f64],clip:f64,gap:Option<(usize,usize,usize)>,
    mut delivered:impl FnMut(usize,usize,usize,usize,&mut Budget<'_>)->Result<Vec<f64>>)->Result<Value>{
    let mut music=if actual&&!voice{
        if b.limits.memory_bytes<1<<20{return Err("E_RESOURCE_EXHAUSTED: music comparison".into())}
        Some(Structure{ring:vec![[Event::default();2];256],count:0,chroma:0.,accent:0.,returns:0.,comparisons:0})
    }else{None};
    let duration=if voice{usize::try_from(payload["timeline"]["end"].as_u64().ok_or("E_SHAPE: vocal crop")?)?}else{shape[2]};
    let frames=usize::try_from(target["shape"][2].as_u64().ok_or("E_SHAPE: PCM extent")?)?;
    if actual&&duration!=shape[2]||shape[1]!=2||duration<128||duration>shape[2]||frames<128||target["sampleRate"]!=rate{
        return Err("E_SHAPE: complete matched stereo clock required".into())
    }
    let longest=frames.max(duration);
    let window=32768.min(observation_capacity(b,256)?);
    if window<256{return Err("E_RESOURCE_EXHAUSTED: PCM analysis window".into())}
    let count=longest.div_ceil(window);
    // Never manufacture extra samples by stretching a short output. A pair
    // without enough local signal to compare every section is incomplete.
    if frames.min(duration)/count<128{return Err("E_INCOMPLETE: incompatible acoustic durations".into())}
    let mut buffer=vec![0u8;4*window];
    let mut total=BTreeMap::<String,f64>::new();
    let mut previous=[0f64;2];let mut contour=0.;let mut level=0.;let mut worst=0f64;
    let mut digest=Sha256::new();
    let mut history=[[0f64;2];32];let mut returns=0.;let mut pairs=0usize;
    for section in 0..count{
        let cut=|i:usize,n:usize|((i as u128*n as u128)/count as u128)as usize;
        let start=cut(section,duration);
        let n=cut(section+1,duration)-start;
        let m=cut(section+1,frames)-cut(section,frames);
        let block=&mut buffer[..4*m];
        b.charge((n+m)as u64*128,block.len()as u64)?;
        file.read_exact(block)?;digest.update(&*block);
        let mut y=vec![0.;2*m];let x=delivered(start,n,2,shape[2],b)?;
        if x.len()!=2*n{return Err("E_INCOMPLETE: delivery block length".into())}
        for channel in 0..2{
            for i in 0..m{
                let pos=4*i+2*channel;
                y[channel*m+i]=f64::from(i16::from_le_bytes([block[pos],block[pos+1]]))/32768.;
            }
        }
        if let Some(structure)=music.as_mut(){
            let bins=(n.min(m)/(rate/10).max(128)).max(1);
            for j in 0..bins{
                structure.next([Event::measure(&x,n,n*j/bins,n*(j+1)/bins,rate,b)?,
                    Event::measure(&y,m,m*j/bins,m*(j+1)/bins,rate,b)?]);
            }
        }
        let now=[rms(&x),rms(&y)];
        if section>0{contour+=((now[0]-previous[0])-(now[1]-previous[1])).abs();}
        for lag in [1,2,4,8,16,32]{
            if section>=lag{
                let prior=history[(section-lag)%32];
                returns+=((now[0]-prior[0]).abs()-(now[1]-prior[1]).abs()).abs();
                pairs+=1;
            }
        }
        history[section%32]=now;previous=now;
        level+=(now[0]-now[1]).abs();
        // A shared digital rest or constant channel has no observable
        // periodicity. Only exact matched rests may skip the spectral fit.
        if count>1&&x.iter().all(|v|*v==0.)&&y.iter().all(|v|*v==0.){continue}
        let local=acoustic_features(&[1,2,n],&x,&[1,2,m],&y,n,voice,rate,true,b)?;
        for (key,value) in local.as_object().ok_or("E_TYPE: acoustic observation")?{
            let v=number(value)?;
            if key!="durationSamples"{
                let sum=total.entry(key.clone()).or_default();
                if key=="dcOffset"||key=="jumpExcess"{*sum=(*sum).max(v);}else{*sum+=v/count as f64;}
                worst=worst.max(v);
            }
        }
    }
    let claim=container.unwrap_or((frames as u64).checked_mul(4).ok_or("E_LIMIT: PCM reference length")?);
    if total.is_empty()||file.metadata()?.len()!=claim||
        format!("{:x}",digest.finalize())!=operative::field(target,"pcm")?{
        return Err("E_INTEGRITY: empty or altered acoustic evidence".into())
    }
    let mut observation=serde_json::to_value(total)?;
    observation["durationSamples"]=json!(duration.abs_diff(frames));
    observation["sectionDynamics"]=json!(contour/count.saturating_sub(1).max(1)as f64);
    observation["sectionRecurrence"]=json!(returns/pairs.max(1)as f64);
    observation["levelError"]=json!(level/count as f64);
    observation["worstSection"]=json!(worst);
    if actual{
        observation["exportedSamples"]=json!(duration);
        observation["clippedFraction"]=json!(clip);
    }
    if let Some(m)=music{
        observation["pitchClassPath"]=json!(m.chroma/m.count as f64);
        observation["onsetPath"]=json!(m.accent/m.count.saturating_sub(1).max(1)as f64);
        observation["thematicRecurrence"]=json!(m.returns/m.comparisons.max(1)as f64);
        observation["recurrencePairs"]=json!(m.comparisons);
    }
    if voice{
        let (unknown,cents)=voice_timeline(payload,rate,&shape,out,duration,gap,b)?;
        observation["unresolvedNotes"]=json!(unknown);
        observation["noteCents"]=json!(cents);
    }
    Ok(observation)
}

// Repeat the native-clock evidence on the original samples before any
// cross-clock comparison. A projection is never a new sound artifact.
fn voice_timeline(payload:&Value,rate:usize,shape:&[usize],out:&[f64],duration:usize,
                  gap:Option<(usize,usize,usize)>,b:&mut Budget<'_>)->Result<(usize,f64)>{
        let segments=payload["timeline"]["segments"].as_array().filter(|v|!v.is_empty()).ok_or("E_SHAPE: scored vocal segments")?;
        let notes=payload["notes"].as_array().ok_or("E_SHAPE: produced note sequence")?;
        let mut cursor=0usize;let mut pitch_error=0.;let mut unknown=0;
        if !notes.is_empty()&&segments.len()!=notes.len(){return Err("E_INCOMPLETE: singing alignment".into())}
        if gap.is_some_and(|(split,_,_)|split>=segments.len()){
            return Err("E_CLOCK: missing second phrase".into())
        }
        for (i,segment) in segments.iter().enumerate(){
            if let Some((split,finish,resume))=gap{
                if i==split{
                    if cursor!=finish{return Err("E_CLOCK: shifted vocal pause".into())}
                    cursor=resume;
                }
            }
            let end=usize::try_from(segment["end"].as_u64().ok_or("E_SHAPE: segment end")?)?;
            if segment["start"]!=cursor||end<=cursor||end>duration{return Err("E_SHAPE: vocal alignment gap".into())}
            if let Some(note)=notes.get(i){
                let hz=number(&note["frequency_hz"])?;
                if hz<=0.||note["samples"]!=end-cursor{return Err("E_SHAPE: note clock".into())}
                let width=(end-cursor).min(rate*60/1000);let offset=cursor+(end-cursor-width)/2;
                let signal=&out[offset..offset+width];
                let other=&out[shape[2]+offset..shape[2]+offset+width];
                let dominant=if rms(signal)>=rms(other){signal}else{other};
                if width/2<=rate/65{unknown+=1;}
                else if let Some(actual)=crate::native_independent_metrics::vocal_period(dominant,rate as u64,b)?{
                    pitch_error+=(1200.*libm::log2(actual/hz)).abs();
                }else{unknown+=1;}
            }
            cursor=end;
        }
        if cursor!=duration{return Err("E_INCOMPLETE: incomplete voice clock".into())}
        Ok((unknown,pitch_error/notes.len().max(1)as f64))
}

fn project_clock(out:&[f64],frames:usize,factor:usize,b:&mut Budget<'_>)->Result<Vec<f64>>{
    if factor==0||out.len()!=frames.checked_mul(2).ok_or("E_LIMIT: acoustic projection")?{
        return Err("E_SHAPE: acoustic projection clock".into())
    }
    let count=frames.div_ceil(factor);
    b.charge(frames as u64*24,0)?;
    let mut observation=Vec::with_capacity(count*2);
    for channel in out.chunks_exact(frames){
        for bin in channel.chunks(factor){
            b.check()?;
            observation.push(bin.iter().sum::<f64>()/bin.len()as f64)
        }
    }
    Ok(observation)
}

pub(super) fn development_voice(result:&Value,target:&Value,rate:usize,reference:usize,file:std::fs::File,
                            size:u64,b:&mut Budget<'_>,c:&AtomicBool)->Result<(Value,usize,usize)>{
    // Preservation compares at the original reference clock. The current
    // owned 48 kHz topology can be observed against its integer-ratio legacy
    // clock without claiming the low-rate evidence covers new frequencies.
    if reference==0||rate<reference||rate%reference!=0{return Err("E_INCOMPATIBLE: common development observation clock".into())}
    let (shape,native,clip,channels)=delivered(result,rate,false,true,b,c)?;
    let frames=shape[2];
    let payload=&result["objects"][1]["payload"];
    if payload["timeline"]["end"]!=frames{return Err("E_INTEGRITY: actual voice clock changed".into())}
    if rate==reference&&channels==2{
        let errors=measure(payload,target,true,rate,file,Some(size),b,true,shape,&native,clip,None,
            |first,n,_,stride,b|{b.check()?;let mut data=Vec::with_capacity(n*2);
                for channel in 0..2{data.extend_from_slice(&native[channel*stride+first..channel*stride+first+n]);}Ok(data)})?;
        return Ok((errors,frames,channels))
    }
    let (unknown,cents)=voice_timeline(payload,rate,&shape,&native,frames,None,b)?;
    let factor=rate/reference;
    let projected=project_clock(&native,frames,factor,b)?;
    let n=frames.div_ceil(factor);
    let mut observed=json!({"timeline":payload["timeline"],"notes":payload["notes"]});
    observed["timeline"]["end"]=json!(n);
    let notes=observed["notes"].as_array().ok_or("E_SHAPE: actual note score")?.len();
    let mut segments=observed["timeline"]["segments"].as_array().ok_or("E_SHAPE: actual voice segments")?.clone();
    let total=segments.len();
    let mut cursor=0;
    for (i,s) in segments.iter_mut().enumerate(){
        let end=if i+1==total{n}else{usize::try_from(s["end"].as_u64().ok_or("E_SHAPE: native voice clock")?)?/factor};
        if end<=cursor{return Err("E_INCOMPLETE: voice boundary is unobservable at reference clock".into())}
        s["start"]=json!(cursor);s["end"]=json!(end);
        if notes>0{observed["notes"][i]["samples"]=json!(end-cursor);}
        cursor=end;
    }
    observed["timeline"]["segments"]=json!(segments);
    let mut errors=measure(&observed,target,true,reference,file,Some(size),b,true,vec![1,2,n],&projected,clip,None,
        |first,n,_,stride,b|{b.check()?;let mut data=Vec::with_capacity(n*2);
            for channel in 0..2{data.extend_from_slice(&projected[channel*stride+first..channel*stride+first+n]);}Ok(data)})?;
    // Pitch and note alignment are from actual, unprojected delivery.
    errors["unresolvedNotes"]=json!(unknown);errors["noteCents"]=json!(cents);
    Ok((errors,frames,channels))
}

#[cfg(test)]
mod voice_clock_tests{
    use super::*;
    #[test]fn projection_includes_terminal_partial_bin_without_inventing_frames()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&stop);
        let x=vec![1.,2.,3.,4.,5.,6.,7.,-1.,-2.,-3.,-4.,-5.,-6.,-7.];
        assert_eq!(project_clock(&x,7,3,&mut b)?,vec![2.,5.,7.,-2.,-5.,-7.]);Ok(())
    }
}
