//! Sealed minimal-pair discrimination. The independent reviewer labels
//! both recordings and the distinguishing intervals BEFORE either arm.
//! No transcript, timing prediction or phone posterior supplied by the
//! producer is used to locate or score those intervals in delivered PCM.
use super::*;
use std::fs::File;
use sha2::{Digest as _,Sha256};
use std::io::{Read, Seek, SeekFrom};

impl NativeSession {
    pub(crate) fn phone_voice_inventory(&self, rows:&[Value], b:&mut Budget<'_>,
                                         flag:Arc<AtomicBool>)->Result<String>{
        let inspection=self.voice_phrase(&json!({"mode":"inspect","expected":self.source.revision()}),b,flag)?;
        let rate=inspection["sampleRate"].as_u64().filter(|n|(8000..=48000).contains(n))
            .ok_or("E_SHAPE: signed vocal clock outside observed pitch range")?;
        let limit=inspection["phoneCapacity"].as_u64().ok_or("E_SHAPE: Voice phone capacity")?;
        let mut vocabulary=std::collections::BTreeMap::new();
        let mut applied=std::collections::BTreeMap::new();
        for phone in array(&inspection["inventory"],observation_capacity(b,384)?)?{
            b.charge(256,0)?;
            let id=phone["id"].as_u64().ok_or("E_SHAPE: Voice phone ID")?;
            let lang=operative::field(phone,"language")?;
            let symbol=operative::field(phone,"symbol")?;
            if lang.trim().is_empty()||symbol.trim().is_empty()||vocabulary.insert(id,(lang,symbol)).is_some(){
                return Err("E_AMBIGUOUS: signed Voice phonetic inventory".into())
            }
        }
        for row in rows{
            let capacity=usize::try_from(limit)?;
            let plan=row["contrast"].get("phrasePlan");
            let phonemes=array(&row["target"],if plan.is_some(){capacity.saturating_mul(2)}else{capacity})?;
            if let Some(spec)=plan{
                let split=index(spec,"phoneBreak")?;
                if split==0||split>=phonemes.len()||split.max(phonemes.len()-split)>capacity{
                    return Err("E_SHAPE: both phrases must fit the signed inventory".into())
                }
                let words=split_text(operative::field(&row["case"],"brief")?,index(spec,"wordBreak")?)?;
                let bytes=index(&inspection,"textBytes")?;
                if words.iter().any(|part|part.len()>bytes){
                    return Err("E_SHAPE: phrase exceeds signed text capacity".into())
                }
            }
            let rival=array(&row["contrast"]["phones"],phonemes.len())?;
            if row["contrast"]["wave"]["sampleRate"]!=rate||rival.len()!=phonemes.len(){
                return Err("E_SHAPE: paired Voice clock or transcript".into())
            }
            let mut language=None;
            let mut differences=0;
            for (wanted,other) in phonemes.iter().zip(rival){
                b.charge(768,0)?;
                for item in [wanted,other]{
                    let id=item.as_u64().ok_or("E_SHAPE: phonetic ID")?;
                    let definition=*vocabulary.get(&id).ok_or("E_SCOPE: contrast outside signed inventory")?;
                    if language.replace(definition.0).is_some_and(|lang|lang!=definition.0){
                        return Err("E_SCOPE: independent contrast must use one language".into())
                    }
                    applied.insert(id,definition);
                }
                if wanted!=other{
                    differences+=1;
                    if vocabulary[&wanted.as_u64().ok_or("E_TYPE: phone")?]==vocabulary[&other.as_u64().ok_or("E_TYPE: phone")?]{
                        return Err("E_AMBIGUOUS: a second ID is not a distinct spoken phone".into())
                    }
                }
            }
            if differences!=1{return Err("E_EVIDENCE: change exactly one spoken phone in a contrasting word".into())}
        }
        operative::digest_metered("phone-reviewed-vocabulary/1",&json!([rate,applied]),&mut |n|b.charge(n,0))
    }
}

#[derive(Clone,Copy)]
struct Span{start:usize,end:usize}
impl Span{
    fn new(v:&Value,extent:usize)->Result<Self>{
        let raw=array(v,2)?;
        if raw.len()!=2{return Err("E_SHAPE: independent Voice interval".into())}
        let read=|n:&Value|->Result<usize>{Ok(usize::try_from(n.as_u64().ok_or("E_TYPE: sample frame")?)?)};
        let span=Self{start:read(&raw[0])?,end:read(&raw[1])?};
        if span.start>=span.end||span.end>extent{return Err("E_RANGE: independent Voice annotation".into())}
        Ok(span)
    }
    fn project(self,source:usize,destination:usize)->Result<Self>{
        if source==0||self.end>source{return Err("E_RANGE: comparison clock".into())}
        let at=|i:usize|((i as u128*destination as u128)/source as u128)as usize;
        Ok(Self{start:at(self.start),end:at(self.end)})
    }
    fn in_phrase(self,boundary:usize,source:usize,finish:usize,frames:usize,gap:usize)->Result<Self>{
        if self.end<=boundary{return self.project(boundary,finish)}
        let before=boundary.checked_add(gap).ok_or("E_LIMIT: labelled phrase")?;
        let after=finish.checked_add(gap).ok_or("E_LIMIT: emitted phrase")?;
        if self.start<before||before>=source||after>=frames{return Err("E_RANGE: label overlaps phrase transition".into())}
        let local=Self{start:self.start-before,end:self.end-before}.project(source-before,frames-after)?;
        Ok(Self{start:local.start+after,end:local.end+after})
    }
    fn len(self)->usize{self.end-self.start}
    fn part(self,index:usize,parts:usize)->Self{
        let at=|i:usize|self.start+((i as u128*self.len()as u128)/parts as u128)as usize;
        Self{start:at(index),end:at(index+1)}
    }
}
fn stereo(file:&mut File,span:Span,b:&mut Budget<'_>)->Result<[Vec<f64>;2]>{
    let mut bytes=vec![0;4*span.len()];
    b.charge(64*span.len()as u64,bytes.len()as u64)?;
    file.seek(SeekFrom::Start(span.start as u64*4))?;
    file.read_exact(&mut bytes)?;
    let mut data=[Vec::with_capacity(span.len()),Vec::with_capacity(span.len())];
    for frame in bytes.chunks_exact(4){
        for (ch,samples) in data.iter_mut().enumerate(){
            samples.push(f64::from(i16::from_le_bytes([frame[2*ch],frame[2*ch+1]]))/32768.);
        }
    }
    Ok(data)
}
fn audible(samples:&[f64])->bool{
    let mean=samples.iter().sum::<f64>()/samples.len()as f64;
    samples.iter().map(|x|(x-mean).powi(2)).sum::<f64>()>samples.len()as f64/(32768.*32768.)
}
fn distance(x:&[f64],y:&[f64],rate:usize,b:&mut Budget<'_>)->Result<f64>{
    let [envelope,drift,recurrence]=path_evidence::observe(x,y,rate,true,b)?;
    let value=envelope+drift+recurrence;
    if !value.is_finite()||value<0.{return Err("E_NUMERIC: vocal contrast path".into())}
    Ok(value)
}

pub(super) fn measure(out:&[f64],frames:usize,rate:usize,target:&Value,reference:&mut File,
                      contrast:&Value,mut foil:File,transition:Option<(usize,usize)>,b:&mut Budget<'_>)->Result<[f64;3]>{
    let other=&contrast["wave"];
    if target["sampleRate"]!=rate||other["sampleRate"]!=rate||!(8000..=48000).contains(&rate)||
        frames.checked_mul(2)!=Some(out.len())||target["pcm"]==other["pcm"]{
        return Err("E_SHAPE: complete distinct stereo contrast at the signed clock".into())
    }
    let extent=|v:&Value|->Result<usize>{Ok(usize::try_from(v["shape"][2].as_u64().ok_or("E_TYPE: WAV extent")?)?)};
    let yes=Span::new(&contrast["positive"],extent(target)?)?;
    let no=Span::new(&contrast["negative"],extent(other)?)?;
    let generated=if let Some((end,gap))=transition{
        // Do not stretch a labelled phone across the pause. The separately
        // labelled first-phrase end, never a producer phone, sets the clock.
        yes.in_phrase(index(&contrast["phrasePlan"],"positiveEnd")?,extent(target)?,end,frames,gap)?
    }else{yes.project(extent(target)?,frames)?};
    // Every complete interval is traversed. Bound alignment to half a
    // second at a time. No resampling or duplication of a short phone.
    let window=(rate/2).min(observation_capacity(b,512)?);
    if window<rate/80{return Err("E_RESOURCE_EXHAUSTED: vocal contrast traces".into())}
    let longest=yes.len().max(no.len()).max(generated.len());
    let parts=longest.div_ceil(window);
    if yes.len().min(no.len()).min(generated.len())/parts<rate/80{
        return Err("E_INCOMPLETE: contrast cannot resolve both annotated intervals".into())
    }
    let mut error=0f64;let mut ratio=0f64;let mut miss=false;
    for i in 0..parts{
        let truth=stereo(reference,yes.part(i,parts),b)?;
        let rival=stereo(&mut foil,no.part(i,parts),b)?;
        let output=generated.part(i,parts);
        for channel in 0..2{
            b.charge((truth[channel].len()+rival[channel].len()+output.len())as u64*64,0)?;
            let expected=&truth[channel];let alternate=&rival[channel];
            let x=&out[channel*frames+output.start..channel*frames+output.end];
            if !audible(expected)||!audible(alternate){
                return Err("E_EVIDENCE: inaudible distinguishing reference".into())
            }
            let separation=distance(expected,alternate,rate,b)?;
            if separation<=f64::EPSILON{return Err("E_AMBIGUOUS: indistinguishable reference vocal paths".into())}
            let wanted=distance(x,expected,rate,b)?;
            let competing=distance(x,alternate,rate,b)?;
            // Every channel must prefer the requested word, not a tie or
            // chance abstention. Do not average a failed phone away.
            miss|=!audible(x)||wanted>=competing;
            error=error.max(wanted);
            ratio=ratio.max(if wanted+competing==0.{1.}else{wanted/(wanted+competing)});
        }
    }
    // The full positive file is re-hashed in phone_pcm::measure.
    // Reopen the rival byte stream here, after its last interval read,
    // because a comparison-only file never reaches the full observer.
    foil.rewind()?;
    let mut checksum=Sha256::new();
    let mut remaining=extent(other)? as u64*4;
    if foil.metadata()?.len()!=remaining{return Err("E_INTEGRITY: changed contrast extent".into())}
    let mut block=[0;16384];
    while remaining>0{
        let n=remaining.min(block.len()as u64);
        b.charge(n*8,n)?;
        foil.read_exact(&mut block[..n as usize])?;
        checksum.update(&block[..n as usize]);remaining-=n;
    }
    if format!("{:x}",checksum.finalize())!=operative::field(other,"pcm")?{
        return Err("E_INTEGRITY: changed contrasting vocal samples".into())
    }
    reference.rewind()?;
    Ok([if miss{1.}else{0.},error,ratio])
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn vocal_marks_may_not_straddle_pauses_or_use_a_predicted_phone_clock(){
        assert_eq!(split_text("one night",1).unwrap(),["one","night"]);
        assert!(split_text("one  night",1).is_err());
        assert!(split_text("one night",2).is_err());
        let mark=Span{start:2600,end:2800};
        let output=mark.in_phrase(1600,4000,800,4000,800).unwrap();
        assert_eq!((output.start,output.end),(1900,2200));
        let overlap=Span{start:1500,end:2450};
        assert!(overlap.in_phrase(1600,4000,800,4000,800).is_err());
        assert_eq!(pause(&json!({"pauseMs":5}),44100).unwrap(),221);
        assert!(pause(&json!({"pauseMs":5001}),44100).is_err());
    }
    #[test]
    fn independently_labelled_time_is_not_a_producer_segment(){
        let interval=Span::new(&json!([160,480]),640).unwrap();
        let observed=interval.project(640,801).unwrap();
        assert_eq!((observed.start,observed.end),(200,600));
        assert_eq!(observed.part(0,3).start,200);
        assert_eq!(observed.part(1,3).end,observed.part(2,3).start);
        assert_eq!(observed.part(2,3).end,600);
        assert!(Span::new(&json!([30,29]),40).is_err());
        assert!(Span::new(&json!([0,41]),40).is_err());
        assert!(!audible(&[0.2;4096]));
    }
}

fn index(record:&Value,key:&str)->Result<usize>{
    Ok(usize::try_from(record[key].as_u64().ok_or("E_TYPE: Voice script clock or index")?)?)
}
fn split_text(text:&str,count:usize)->Result<[&str;2]>{
    if count==0||text.split(' ').any(|word|word.trim().is_empty()||word.contains('|')){
        return Err("E_TYPE: separate Voice words by one space".into())
    }
    let at=text.match_indices(' ').nth(count-1).ok_or("E_RANGE: Voice word boundary")?.0;
    Ok([&text[..at],&text[at+1..]])
}
fn pause(plan:&Value,rate:usize)->Result<usize>{
    let ms=index(plan,"pauseMs")?;
    if !(8000..=48000).contains(&rate)||ms>5000{return Err("E_CLOCK: signed Voice pause".into())}
    Ok((ms*rate+500)/1000)
}
fn extent(wave:&Value)->Result<usize>{
    Ok(usize::try_from(wave["shape"][2].as_u64().filter(|v|(128..=1073741823).contains(v))
        .ok_or("E_SHAPE: stereo Voice reference extent")?)?)
}

impl NativeSession{
    /// Validate public segmentation separately from the independently
    /// labelled phone and clocks. Kept in the original custody family in
    /// addition to the complete text, PCM pair and user instruction.
    pub(crate) fn phone_voice_plan<'a>(case:&'a Value,expected:&Value,pair:&'a Value,
                                       wave:&Value,b:&mut Budget<'_>)->Result<[&'a str;4]>{
        let plan=&pair["phrasePlan"];
        let rate=index(wave,"sampleRate")?;
        let gap=pause(plan,rate)?;
        let word=index(plan,"wordBreak")?;
        let split=index(plan,"phoneBreak")?;
        let target=array(expected,observation_capacity(b,128)?)?;
        let rival=array(&pair["phones"],target.len())?;
        let brief=operative::field(case,"brief")?;
        let foil=operative::field(pair,"text")?;
        b.charge((brief.len()+foil.len()+target.len())as u64*64,0)?;
        if plan.as_object().is_none_or(|v|v.len()!=5)||split==0||split>=target.len()||
            rival.len()!=target.len()||pair["wave"]["sampleRate"]!=rate{
            return Err("E_SHAPE: complete paired Voice controls required".into())
        }
        let wanted=split_text(brief,word)?;
        let other=split_text(foil,word)?;
        let mut changed=target.iter().zip(rival).enumerate().filter(|(_,pair)|pair.0!=pair.1);
        let (at,_)=changed.next().ok_or("E_EVIDENCE: missing vocal contrast")?;
        let which=usize::from(at>=split);
        if changed.next().is_some()||wanted[which].to_lowercase()==other[which].to_lowercase()||
            wanted[1-which]!=other[1-which]{
            return Err("E_EVIDENCE: change just the word in the phrase with the distinguishing phone".into())
        }
        for (name,cut,file) in [("positive","positiveEnd",wave),("negative","negativeEnd",&pair["wave"])]{
            let end=index(plan,cut)?;
            let start=end.checked_add(gap).ok_or("E_LIMIT: held pause")?;
            let n=extent(file)?;
            let span=Span::new(&pair[name],n)?;
            if end<128||start>n-128||span.len()<rate/80||(which==0&&span.end>end)||(which==1&&span.start<start){
                return Err("E_EVIDENCE: label the distinguishing phone wholly within its phrase".into())
            }
        }
        let notes=case["notes"].as_array().ok_or("E_TYPE: sung Voice score")?;
        if !notes.is_empty(){
            if notes.len()!=target.len(){return Err("E_CLOCK: sung phones".into())}
            let mut frames=0usize;
            for (i,note) in notes.iter().enumerate(){
                frames=frames.checked_add(index(note,"samples")?).ok_or("E_LIMIT: sung clock")?;
                if i+1==split&&frames!=index(plan,"positiveEnd")?{
                    return Err("E_CLOCK: sung break differs from note clock".into())
                }
            }
            if frames.checked_add(gap)!=Some(extent(wave)?){return Err("E_CLOCK: sung target duration".into())}
        }
        Ok([wanted[0],wanted[1],other[0],other[1]])
    }
}

fn verify_silence(file:&mut File,start:usize,gap:usize,b:&mut Budget<'_>)->Result<()>{
    if gap==0{return Ok(())}
    file.seek(SeekFrom::Start(start as u64*4))?;
    let mut remaining=gap*4;
    let mut block=[0u8;4096];
    while remaining>0{
        let n=remaining.min(block.len());
        b.charge(n as u64*8,n as u64)?;
        file.read_exact(&mut block[..n])?;
        if block[..n].iter().any(|v|*v!=0){return Err("E_EVIDENCE: non-silent annotated pause".into())}
        remaining-=n;
    }
    Ok(())
}

// The continuous observer compares every delivered frame. In addition,
// align each phrase against its own annotated interval so good timing on
// one side cannot compensate for a dropped phrase or a splice click.
fn transition(out:&[f64],frames:usize,finish:usize,gap:usize,rate:usize,file:&mut File,
              reference_frames:usize,cut:usize,b:&mut Budget<'_>)->Result<[f64;4]>{
    let mut worst=0f64;
    let mut drift=0f64;
    let mut click=0f64;
    let mut peak=0f64;
    let window=32768.min(observation_capacity(b,512)?);
    if window<256{return Err("E_RESOURCE_EXHAUSTED: Voice transition observer".into())}
    for (actual,truth) in [(Span{start:0,end:finish},Span{start:0,end:cut}),
        (Span{start:finish+gap,end:frames},Span{start:cut+gap,end:reference_frames})]{
        let parts=actual.len().max(truth.len()).div_ceil(window);
        if actual.len().min(truth.len())/parts<128{return Err("E_INCOMPLETE: phrase alignment coverage".into())}
        drift=drift.max(actual.len().abs_diff(truth.len())as f64/truth.len()as f64);
        let mut signals=[[false;2];2];
        for i in 0..parts{
            let source=stereo(file,truth.part(i,parts),b)?;
            let span=actual.part(i,parts);
            for channel in 0..2{
                let delivered=&out[channel*frames+span.start..channel*frames+span.end];
                let original=&source[channel];
                b.charge((delivered.len()+original.len())as u64*64,0)?;
                signals[channel][0]|=audible(delivered);
                signals[channel][1]|=audible(original);
                worst=worst.max(distance(delivered,original,rate,b)?);
            }
        }
        if signals.iter().flatten().any(|heard|!*heard){
            return Err("E_INCOMPLETE: inaudible phrase in stereo comparison".into())
        }
    }
    for offset in [0,gap]{
        let t=cut+offset;
        let edge=stereo(file,Span{start:t-1,end:t+1},b)?;
        for channel in 0..2{
            let n=channel*frames+finish+offset;
            let jump=out[n]-out[n-1];
            peak=peak.max(jump.abs());
            click=click.max((jump-(edge[channel][1]-edge[channel][0])).abs());
        }
        if gap==0{break}
    }
    Ok([worst,drift,click,peak])
}

/// Same two signed Voice invocations and PCM24 WAV lowering as the
/// measured workspace. No held word, reference timing, automatic phone
/// transcript, recording or comparison result is passed to the producer.
pub(super) fn sequence(session:&NativeSession,q:&Value,mut wanted:File,mut other:File,
                       b:&mut Budget<'_>,flag:Arc<AtomicBool>)->Result<Value>{
    use crate::native_session::sound_sequence::controls;
    let case=&q["case"];
    let pair=&q["voiceContrast"];
    let target=&q["target"];
    let plan=&pair["phrasePlan"];
    let expected=&q["editionTarget"];
    let texts=NativeSession::phone_voice_plan(case,expected,pair,target,b)?;
    let rate=index(target,"sampleRate")?;
    let gap=pause(plan,rate)?;
    let split=index(plan,"phoneBreak")?;
    let phones=case["argument"].as_array().ok_or("E_TYPE: supplied pronunciation")?;
    let notes=case["notes"].as_array().ok_or("E_TYPE: Voice notes")?;
    let truth=array(expected,observation_capacity(b,128)?)?;
    if !phones.is_empty()&&phones.as_slice()!=truth||!notes.is_empty()&&notes.len()!=phones.len(){
        return Err("E_SHAPE: split corrections and notes".into())
    }
    let (language,capacity,samples)={
        let info=session.voice_phrase(&json!({"mode":"inspect","expected":q["expected"]}),b,flag.clone())?;
        if info["sampleRate"]!=rate{return Err("E_CLOCK: signed Voice clock changed".into())}
        let language=if phones.is_empty(){String::new()}else{
            let first=array(&info["inventory"],observation_capacity(b,384)?)?.iter()
                .find(|phone|phone["id"]==phones[0]).ok_or("E_SCOPE: explicit Voice correction")?;
            operative::field(first,"language")?.to_owned()
        };
        (language,index(&info,"phoneCapacity")?,index(&info,"maximumSamples")?)
    };
    let max=samples.checked_mul(2).and_then(|n|n.checked_add(gap)).ok_or("E_LIMIT: vocal sequence frames")?;
    let held=(max as u64).checked_mul(40)
        .and_then(|n|n.checked_add((capacity as u64).checked_mul(4096)?))
        .and_then(|n|n.checked_add(crate::native_program::value_bytes(q,b.limits.memory_bytes,0).ok()?.checked_mul(4)?))
        .ok_or("E_LIMIT: paired Voice readback")?;
    let free=b.limits.memory_bytes.checked_sub(held).filter(|n|*n>=1<<20)
        .ok_or("E_RESOURCE_EXHAUSTED: two complete Voice phrases")?;
    b.with_memory_cap(free,|b|{
        let mut codes=Vec::<i32>::new();
        let mut segments=Vec::<Value>::new();
        let mut first_language=String::new();
        let mut finish=0usize;
        let mut break_index=0usize;
        let mut mismatches=0usize;
        let mut saturated=0usize;
        let mut channel_count=0usize;
        for i in 0..2{
            b.check()?;
            let range=if i==0{0..split}else{split..truth.len()};
            let supplied=if phones.is_empty(){&[][..]}else{&phones[range.clone()]};
            let score=if notes.is_empty(){&[][..]}else{&notes[range.clone()]};
            let mut request=json!({"mode":"produce","reviewTransition":true,"expected":q["expected"],
                "text":texts[i],"language":language,"phones":supplied,"notes":score,"seed":q["seed"]});
            request["knowledge"]=q.get("visualKnowledge").cloned().unwrap_or_else(||json!([]));
            let result=session.voice_phrase(&request,b,flag.clone())?;
            let n=index(&result["timeline"],"end")?;
            let actual_language=operative::field(&result,"language")?;
            let channels=index(&result,"channels")?;
            if result["revision"]!=q["expected"]||result["sampleRate"]!=rate||!matches!(channels,1|2)||
                n<128||n>samples||actual_language.trim().is_empty()||(i==1&&(actual_language!=first_language||channels!=channel_count)){
                return Err("E_SCOPE: complete same-language phrases at the exact signed channel layout required".into())
            }
            if i==0{first_language=actual_language.to_owned();finish=n;channel_count=channels;}
            let offset=if i==0{0}else{finish+gap};
            let spoken=array(&result["timeline"]["segments"],capacity)?;
            let reference=&truth[range];
            mismatches+=spoken.len().abs_diff(reference.len());
            for (j,segment) in spoken.iter().enumerate(){
                b.charge(256,0)?;
                if reference.get(j).is_some_and(|phone|*phone!=segment["phone"]){mismatches+=1;}
                segments.push(json!({"phone":segment["phone"],"start":offset+index(segment,"start")?,
                    "end":offset+index(segment,"end")?}));
            }
            if i==0{break_index=segments.len();}
            let pcm=array(&result["pcm24"],channels*n)?;
            if pcm.len()!=channels*n{return Err("E_INCOMPLETE: actual Voice samples".into())}
            b.charge((n+if i==1{gap}else{0})as u64*128,0)?;
            codes.resize(channels*offset,0);
            for code in pcm{
                let value=code.as_i64().filter(|v|(-8388608..8388608).contains(v)).ok_or("E_RANGE: signed Voice sample")?;
                codes.push(value as i32);
            }
            saturated+=index(&result,"saturated")?;
        }
        if channel_count==0{return Err("E_INCOMPLETE: actual Voice channel layout".into())}
        let frames=codes.len()/channel_count;
        let mut out=vec![0f64;frames*2];
        let mut digest=Sha256::new();
        digest.update(controls::header(frames,rate as u32,channel_count)?);
        for (i,word) in codes.into_iter().enumerate(){
            if i%1024==0{b.charge(1024*32,0)?;}
            controls::append(&mut digest,word);
            out[(i%channel_count)*frames+i/channel_count]=f64::from(word)/8388608.;
        }
        // Observe actual mono delivery against the common comparison vector
        // without ever emitting or hashing a manufactured stereo artifact.
        if channel_count==1{let (first,second)=out.split_at_mut(frames);second.copy_from_slice(first);}
        let cut=index(plan,"positiveEnd")?;
        verify_silence(&mut wanted,cut,gap,b)?;
        verify_silence(&mut other,index(plan,"negativeEnd")?,gap,b)?;
        let [worst,drift,click,peak]=transition(&out,frames,finish,gap,rate,&mut wanted,extent(target)?,cut,b)?;
        let [miss,distance,ratio]=measure(&out,frames,rate,target,&mut wanted,pair,other,Some((finish,gap)),b)?;
        let payload=json!({"timeline":{"end":frames,"segments":segments},"notes":notes});
        let mut errors=phone_pcm::phrases(&payload,target,rate,wanted,b,&out,
            saturated as f64/((frames-gap)*channel_count)as f64,break_index,finish,finish+gap)?;
        if channel_count==1{errors["actualChannels"]=json!(channel_count);}
        errors["phoneSequenceErrors"]=json!(mismatches);
        errors["contrastMiss"]=json!(miss);
        errors["contrastDistance"]=json!(distance);
        errors["contrastLoss"]=json!(ratio);
        errors["worstPhrase"]=json!(worst);
        errors["phraseClockError"]=json!(drift);
        errors["transitionError"]=json!(click);
        errors["maxTransitionJump"]=json!(peak);
        errors["deliveredPhrases"]=json!(2);
        errors["verifiedExport"]=json!(1);
        let mut response=json!({"revision":q["expected"],"outputDigest":format!("{:x}",digest.finalize()),
            "errors":errors,"scope":"two same-language phrases at seed 0; measured contrast and transition, not general intelligibility or speaker identity",
            "details":{"frames":frames,"firstEnd":finish,"pauseFrames":gap,"secondStart":finish+gap},
            "qualityAccepted":false,"canonicalWrite":false});
        if q.get("visualKnowledge").is_some(){response["jointProducerSha256"]=q["producerSha256"].clone();}
        b.output(&response)?;
        Ok(response)
    })
}
