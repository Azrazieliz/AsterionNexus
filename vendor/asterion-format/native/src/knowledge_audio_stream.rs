//! K05 reads exact private recordings, never a caller path. The embedding
//! host separately grants the complete ordered list at E09 opening. The
//! candidate holds only typed chunks, regular record data and source hashes;
//! the host must bind those chunks back to the same bytes before signing.
use super::*;
use crate::neutral::{ChunkKind,Digest};
use sha2::{Digest as Hash,Sha256};
use std::{collections::BTreeSet,fs::File,io::{self,BufReader,Read},path::PathBuf,
    sync::atomic::{AtomicBool,Ordering}};

const PAGE:u64=1<<20;
const DEMO:usize=24_000;
pub(crate) struct Roster{
    directory:PathBuf,tracks:Vec<(String,u64)>,pub workspace:u64,contour_bytes:u64,
}
pub(crate) struct Measurement{
    pub bands:Bands,pub spatial:Option<f64>,pub macro_counts:[u64;9],pub transition_counts:macro_grammar::Transitions,pub articulation:colour::Observation,pub spread:Option<f64>,pub attack:Option<f64>,pub release:Option<f64>,pub projection:Vec<f64>,
    pub observation:Value,pub descriptors:Vec<Value>,
    levels:Vec<f64>,spec:Spec,calibration:Option<calibration::Response>,
}
#[derive(Copy,Clone,PartialEq,Eq)]
struct Spec{rate:u32,frames:usize,channels:usize}
// Keep the measured control and one quantile scratch vector alive. Limit
// simultaneous interventions, never the extent of a song or the number
// of candidates. Re-reading a batch costs another metered, authenticated
// pass and cannot silently switch the original.
fn simultaneous(windows:usize,count:usize,grant:u64)->Result<usize>{
    let bytes=(windows as u64).checked_mul(8).filter(|n|*n!=0).ok_or("E_LIMIT: Artist contour extent")?;
    let fit=(grant/bytes).saturating_sub(2).min(count as u64);
    if fit==0{return Err("E_RESOURCE_EXHAUSTED: complete Artist comparison contours".into())}
    Ok(usize::try_from(fit)?)
}
impl Roster{
    pub(crate) fn open(grant:&Value,q:&Value,b:&mut Budget<'_>)->Result<Self>{
        if grant["schema"]!="asterion.artist-originals/1"||grant["expected"]!=q["expected"]||
            grant["target"]!=q["target"]||grant["originals"]!=q["originals"]||q["derivative"]!="K05"||
            grant.as_object().is_none_or(|r|r.len()!=5){
            return Err("E_PERMISSION: exact Artist source order, attribution, owner and revision required".into())
        }
        let directory=PathBuf::from(crate::operative::field(grant,"directory")?);
        if !directory.is_absolute()||directory.file_name().and_then(|n|n.to_str())!=Some("nexus-artist-v1")||
            directory.canonicalize()?!=directory||!std::fs::symlink_metadata(&directory)?.file_type().is_dir(){
            return Err("E_PERMISSION: canonical private Artist originals required".into())
        }
        let rows=q["originals"].as_array().filter(|a|a.len()>=6&&a.len()%2==0)
            .ok_or("E_INCOMPLETE: two teaching pairs and a separate selection pair")?;
        let mut unique=BTreeSet::new();let mut ordinals=BTreeSet::new();
        let indexed=rows[0].get("sourceOrdinal").is_some();
        let mut tracks=Vec::new();let mut pages=0u64;
        for (i,row) in rows.iter().enumerate(){
            b.branch()?;
            let sha=crate::operative::field(row,"sha256")?;
            let bytes=row["bytes"].as_u64().filter(|n|*n>=44).ok_or("E_TYPE: complete recording length")?;
            if indexed{
                let ordinal=row["sourceOrdinal"].as_u64().filter(|v|*v<rows.len()as u64&&*v%2==i as u64%2)
                    .ok_or("E_INTEGRITY: exact Artist recording identity and role")?;
                if !ordinals.insert(ordinal)||i%2==1&&rows[i-1]["sourceOrdinal"]!=ordinal-1{
                    return Err("E_INTEGRITY: changed or repeated Artist recording pair".into())
                }
            }
            if sha.len()!=64||!sha.bytes().all(|v|v.is_ascii_digit()||matches!(v,b'a'..=b'f'))||
                row.as_object().is_none_or(|r|r.len()!=2+i%2+usize::from(indexed))||!unique.insert(sha)||
                (if i%2==0{row.get("attribution").is_some()}else{row["attribution"]!=rows[1]["attribution"]||
                    row["attribution"].as_str().is_none_or(|a|a.trim().is_empty()||a.len()>1024)}){
                return Err("E_CONFLICT: exact distinct recordings and one attribution required".into())
            }
            pages=pages.checked_add(bytes.div_ceil(PAGE)).ok_or("E_LIMIT: Artist source page count")?;
            tracks.push((sha.to_owned(),bytes));
        }
        // Full examples travel in the ordinary neutral chunk closure, never
        // octet JSON. Both dispatch bodies and the applied demonstration
        // also consume a descriptor from the neutral constructor envelope.
        if pages>100_000-3{return Err("E_LIMIT: neutral construction chunk envelope".into())}
        let metadata=pages.checked_mul(16<<10).and_then(|n|n.checked_add(tracks.len() as u64*(32<<10)))
            .and_then(|n|n.checked_add(12<<20)).ok_or("E_LIMIT: Artist stream descriptors")?;
        let contour_bytes=b.limits.memory_bytes/8;
        let workspace=metadata.checked_add(contour_bytes).filter(|n|*n<=b.limits.memory_bytes/2)
            .ok_or("E_RESOURCE_EXHAUSTED: signed Artist examples and streaming workspace")?;
        Ok(Self{directory,tracks,workspace,contour_bytes})
    }
    fn visit<T>(&self,index:usize,describe:bool,b:&mut Budget<'_>,
        process:impl FnOnce(Spec,&mut dyn Iterator<Item=Result<f64>>,&mut Budget<'_>)->Result<T>)->Result<(T,Vec<Value>,Option<f64>,[u64;9],macro_grammar::Transitions)>{
        let (sha,bytes)=self.tracks.get(index).ok_or("E_SCOPE: Artist recording ordinal")?;
        let path=self.directory.join(format!("{sha}.wav"));
        if path.canonicalize()?!=path||!std::fs::symlink_metadata(&path)?.file_type().is_file(){
            return Err("E_PERMISSION: expected sealed private Artist source".into())
        }
        let file=File::open(path)?;
        if file.metadata()?.len()!=*bytes{return Err("E_INTEGRITY: selected WAV changed".into())}
        b.charge(bytes.checked_mul(6).ok_or("E_LIMIT: WAV original authentication")?,*bytes)?;
        let mut input=BufReader::with_capacity(65536,Checked{
            file,cancel:b.cancellation(),expected:sha,total:*bytes,remaining:*bytes,offset:0,describe,
            hash:Sha256::new(),page:Vec::with_capacity(if describe{PAGE as usize}else{0}),descriptors:Vec::new(),
        });
        let mut spatial=space::Survey::default();let mut macro_survey=None;
        let value={
            let mut wave=hound::WavReader::new(&mut input)?;
            let spec=wave.spec();
            let header=Spec{rate:spec.sample_rate,channels:spec.channels as usize,frames:wave.duration()as usize};
            if !(8000..=192000).contains(&header.rate)||!(1..=2).contains(&header.channels)||
                !(8..=32).contains(&spec.bits_per_sample)||wave.len()as u64>*bytes||
                header.frames<header.rate as usize/10||wave.len()as u64!=header.frames as u64*header.channels as u64{
                return Err("E_TYPE: complete finite mono or stereo WAV at 8–192 kHz required".into())
            }
            if describe{macro_survey=Some(macro_grammar::Survey::new(header.rate));}
            let count=header.frames as u64/(header.rate as u64/100);
            // While observing originals, one saved control can coexist with
            // the current contour and a scratch vector of quantiles. The
            // second pass checks its actual number of variants separately.
            if count.checked_mul(3*8).is_none_or(|n|n>self.contour_bytes){
                return Err("E_RESOURCE_EXHAUSTED: Artist exact envelope and comparison memory".into())
            }
            let mut samples:Box<dyn Iterator<Item=Result<f64>>+'_>=if spec.sample_format==hound::SampleFormat::Float{
                Box::new(wave.samples::<f32>().map(|s|->Result<f64>{Ok(s? as f64)}))
            }else{
                let scale=(1u64<<(spec.bits_per_sample-1))as f64;
                Box::new(wave.samples::<i32>().map(move|s|->Result<f64>{Ok(s? as f64/scale)}))
            };
            let mut mono=(0..header.frames).map(|_|->Result<f64>{
                let mut sum=0.;let mut pair=[0.;2];
                for channel in 0..header.channels{
                    let x=samples.next().ok_or("E_INTEGRITY: truncated Artist observations")??;
                    if !x.is_finite()||x.abs()>8.{return Err("E_NUMERIC: invalid channel sample".into())}
                    sum+=x/header.channels as f64;pair[channel]=x;
                }
                if describe&&header.channels==2{spatial.add(pair[0],pair[1]);}
                if let Some(survey)=&mut macro_survey{
                    survey.add(pair[..header.channels].iter().map(|x|x*x).sum::<f64>()/header.channels as f64);
                }
                Ok(sum)
            });
            let value=process(header,&mut mono,b)?;
            if mono.next().is_some(){return Err("E_INTEGRITY: incomplete full-work analysis".into())}
            value
        };
        // Include ancillary chunks and trailing bytes in the original's
        // evidence digest, not just frames decoded by the WAV reader.
        io::copy(&mut input,&mut io::sink())?;
        Ok((value,input.into_inner().finish()?,spatial.ratio(),macro_survey.as_ref().map(macro_grammar::Survey::counts).unwrap_or([0;9]),macro_survey.as_ref().map(macro_grammar::Survey::transitions).unwrap_or([[0;9];9])))
    }
    pub(crate) fn measure(&self,index:usize,width:usize,channels:usize,b:&mut Budget<'_>)->Result<Measurement>{
        if !(1..=65536).contains(&width)||!(1..=2).contains(&channels){
            return Err("E_SHAPE: compact E09 audio projection".into())
        }
        let ((spec,bands,spread,levels,articulation,projection,calibration),descriptors,spatial,macro_counts,transition_counts)=self.visit(index,true,b,|spec,pcm,b|{
            let selection_control=index==self.tracks.len()-2;
            b.charge(spec.frames as u64*(160+if selection_control{calibration::WORK_PER_FRAME}else{0}+if spec.channels==2{16}else{0}),0)?;
            let mut measure=Survey::new(spec)?;
            let mut response=selection_control.then(||calibration::Observer::new(spec.rate));
            let mut projection=Vec::new();projection.try_reserve_exact(width*channels)?;
            for (i,x) in pcm.enumerate(){
                if i%4096==0{b.check()?}
                let v=x?;
                // Preserve the E09 compact feature contract. Unlike this
                // projection, the fit and control comparison use every frame.
                while projection.len()<width&&(projection.len()as u64*spec.frames as u64/width as u64)==i as u64{
                    projection.push(v);
                }
                measure.push(v);if let Some(response)=response.as_mut(){response.push(v);}
            }
            if projection.len()!=width{return Err("E_INTEGRITY: incomplete learned audio projection".into())}
            if channels==2{projection.extend_from_within(..width);}
            let (bands,spread,levels,articulation)=measure.finish()?;
            Ok((spec,bands,spread,levels,articulation,projection,response.map(|v|v.finish())))
        })?;
        let attack=attack_spread(&levels);
        let release=release_spread(&levels,spec.rate,b)?;
        let observation=json!({"spatialLogSideMid":spatial,"macroAccentTransitionCounts":macro_counts,"macroSequentialTransitionCounts":transition_counts,"articulationSlopes":articulation.linear,"extendedArticulationSlopes":articulation.extended,"releaseDepthP75":release,"attackRiseP90":attack,"sha256":self.tracks[index].0,"frames":spec.frames,"channels":spec.channels,
            "sampleRate":spec.rate,"measurement":"complete mono fold-down","learnedProjectionFrames":width,
            "levelWindows":levels.len(),"control":index%2==0,"selection":index>=self.tracks.len()-2});
        Ok(Measurement{spec,bands,spatial,macro_counts,transition_counts,spread,attack,release,projection,observation,descriptors,levels,articulation,calibration})
    }
    pub(crate) fn select(&self,control:&Measurement,pairs:&[Bands],levels:&[[Option<f64>;2]],
        attacks:&[[Option<f64>;2]],releases:&[[Option<f64>;2]],articulations:&[colour::Observation],
        target:Bands,prior:&Value,b:&mut Budget<'_>)->Result<(Value,Value,Vec<u8>)>{
        let index=self.tracks.len()-2;
        let reference=levels.last().ok_or("E_EVIDENCE: missing Artist comparison")?[1];
        let (mut models,mut report)=proposals(pairs,levels,Some(attacks),Some(releases),prior)?;
        let tone_goal=colour::extend(&mut models,articulations,pairs.len(),prior,&mut report,b)?;
        let mut tone_errors=Vec::new();tone_errors.try_reserve_exact(models.len())?;
        let goal=attacks.last().ok_or("E_EVIDENCE: missing Artist attack comparison")?[1];
        let tail_goal=releases.last().ok_or("E_EVIDENCE: missing Artist release comparison")?[1];
        let batch=simultaneous(control.levels.len(),models.len(),self.contour_bytes)?;
        // A short, explicitly labelled audition around the loudest window
        // is taken *after* rendering. Its source and all measured controls
        // remain complete in the Knowledge revision.
        let count=DEMO.min(control.spec.frames);
        let peak=control.levels.iter().enumerate().max_by(|a,b|a.1.total_cmp(b.1)).map(|t|t.0).unwrap_or(0);
        let start=(peak*(control.spec.rate as usize/100)).saturating_sub(count/2).min(control.spec.frames-count);
        let mut errors=Vec::new();let mut previews=Vec::new();
        errors.try_reserve_exact(models.len())?;previews.try_reserve_exact(models.len())?;
        for group in models.chunks(batch){
            b.check()?;
            let ((observed,auditions,measured),_,_,_,_)=self.visit(index,false,b,|spec,pcm,b|{
                if spec!=control.spec{return Err("E_INTEGRITY: changed Artist control shape".into())}
                b.charge((spec.frames as u64).checked_mul(80+324*group.len()as u64).ok_or("E_LIMIT: Artist rendering")?,0)?;
                let mut variants=Vec::new();
                for (_,model) in group{
                    let offset=model["offset"].as_array().filter(|a|a.len()==4&&model["kind"]=="ArtistContrast")
                        .ok_or("E_TYPE: acoustic operator")?;
                    let mut gains=[0.;4];
                    for i in 0..4{
                        let v=offset[i].as_f64().filter(|v|v.is_finite()).ok_or("E_TYPE: acoustic coefficient")?;
                        gains[i]=libm::exp(v.clamp(-0.69,0.69));
                    }
                    if calibration::enabled(model)?{
                        b.charge(calibration::SOLVE_WORK,0)?;
                        gains=control.calibration.as_ref().ok_or("E_EVIDENCE: missing relative spectral control")?.choose_owned(offset,1.,model,None)?;
                    }
                    let exponent=match model.get("levelExponent"){
                        None=>0.,Some(v)=>v.as_f64().filter(|v|(-0.5..=0.5).contains(v)).ok_or("E_TYPE: dynamic coefficient")?,
                    };
                    variants.push((gains,exponent,attack_exponent(model)?,release_exponent(model)?,
                        colour::Clock::new(model,spec.rate,1.)?,Survey::new(spec)?,Vec::<i16>::with_capacity(count)));
                }
                let mut split=split(spec.rate);
                let mut clock=tail_clock(&control.levels,spec.rate);
                for (i,x) in pcm.enumerate(){
                    if i%2048==0{b.check()?}
                    let mono=x?;let bands=split(mono);
                    let tail=clock(i);
                    for (gains,exponent,attack,release,colour,summary,demo) in &mut variants{
                        let scale=transfer_scale(i,spec.rate,&control.levels,*exponent,*attack,*release*tail);
                        let y=if let Some(response)=colour{
                            let modulation=response.sample(mono);
                            scale*(0..4).map(|k|bands[k]*gains[k]*modulation[k]).sum::<f64>()
                        }else{scale*bands.iter().zip(*gains).map(|(a,g)|a*g).sum::<f64>()};
                        let value=(y as f32 as f64).clamp(-1.,1.);
                        summary.push(value);
                        if (start..start+count).contains(&i){demo.push((value*32767.).round()as i16);}
                    }
                }
                let mut errors=Vec::new();let mut previews=Vec::new();let mut measured=Vec::new();
                for (_,_,_,_,_,summary,demo) in variants{
                    let (bands,spread,windows,observed)=summary.finish()?;
                    measured.push(colour::distance(tone_goal,observed));
                    let attack_error=goal.zip(attack_spread(&windows)).map(|(x,y)|(x-y).abs());
                    let release_error=tail_goal.zip(release_spread(&windows,spec.rate,b)?).map(|(x,y)|(x-y).abs());
                    let error=(0..4).map(|k|(target[k]-bands[k]).abs()).sum::<f64>()/4.;
                    errors.push((error,reference.zip(spread).map(|(x,y)|(x-y).abs()),attack_error,release_error));
                    previews.push(demo);
                }
                Ok((errors,previews,measured))
            })?;
            errors.extend(observed);previews.extend(auditions);tone_errors.extend(measured);
        }
        let (model,mut report)=choose(models,errors,report,levels,prior.is_object(),true,Some(tone_errors))?;
        let chosen=usize::try_from(report["selected"].as_u64().ok_or("E_INTEGRITY: Artist selection")?)?;
        let selected=previews.get_mut(chosen).filter(|p|p.len()==count).ok_or("E_INTEGRITY: incomplete Artist audition")?;
        let mut cursor=io::Cursor::new(Vec::new());
        let mut writer=hound::WavWriter::new(&mut cursor,hound::WavSpec{sample_rate:control.spec.rate,channels:1,
            bits_per_sample:16,sample_format:hound::SampleFormat::Int})?;
        for sample in selected.drain(..){writer.write_sample(sample)?;}
        writer.finalize()?;
        report["releaseRanges"]=json!(releases);
        report["releaseMeasure"]=json!("75th percentile log RMS depth of separated audible tails, 180 ms relaxing peak; at least four sustained tails");
        report["attackRanges"]=json!(attacks);
        report["attackMeasure"]=json!("90th percentile positive 10 ms log RMS rise on audible windows");
        report["audition"]=json!({"firstFrame":start,"frames":count,"controlFrames":control.spec.frames,
            "excerpt":count<control.spec.frames,"sampleRate":control.spec.rate});
        report["selectionSha256"]=json!([self.tracks[index].0,self.tracks[index+1].0]);
        report["measuredFrames"]=json!(control.spec.frames);
        Ok((model,report,cursor.into_inner()))
    }
}

struct Checked<'a>{
    file:File,cancel:&'a AtomicBool,expected:&'a str,total:u64,remaining:u64,offset:u64,describe:bool,
    hash:Sha256,page:Vec<u8>,descriptors:Vec<Value>,
}
impl Checked<'_>{
    fn flush(&mut self){
        if self.page.is_empty(){return}
        self.descriptors.push(json!({"kind":6,"artistOriginal":self.expected,"sourceOffset":self.offset,
            "length":self.page.len(),"expectedDigest":Digest::chunk(ChunkKind::NATIVE,&self.page).to_string(),
            "expectedSha256":format!("{:x}",Sha256::digest(&self.page))}));
        self.offset+=self.page.len()as u64;
        self.page.clear();
    }
    fn finish(mut self)->Result<Vec<Value>>{
        self.flush();
        if self.remaining!=0||self.file.metadata()?.len()!=self.total||(self.describe&&self.offset!=self.total)||
            format!("{:x}",self.hash.finalize())!=self.expected{
            return Err("E_INTEGRITY: Artist original changed or incomplete".into())
        }
        Ok(self.descriptors)
    }
}
impl Read for Checked<'_>{
    fn read(&mut self,buf:&mut [u8])->io::Result<usize>{
        if self.cancel.load(Ordering::Acquire){return Err(io::Error::other("E_CANCELLED: Artist study"))}
        if self.remaining==0||buf.is_empty(){return Ok(0)}
        let max=buf.len().min(self.remaining.min(65536) as usize);
        let n=self.file.read(&mut buf[..max])?;
        if n==0{return Err(io::Error::new(io::ErrorKind::UnexpectedEof,"truncated Artist WAV"))}
        self.remaining-=n as u64;self.hash.update(&buf[..n]);
        if self.describe{
            let mut next=&buf[..n];
            while !next.is_empty(){
                let count=(PAGE as usize-self.page.len()).min(next.len());
                self.page.extend_from_slice(&next[..count]);next=&next[count..];
                if self.page.len()==PAGE as usize{self.flush()}
            }
        }
        Ok(n)
    }
}

struct Survey{
    filter:Box<dyn FnMut(f64)->Bands>,energy:Bands,whole:f64,local:f64,step:usize,
    seen:usize,frames:usize,windows:Vec<f64>,local_bands:Bands,colour:colour::Survey,
}
impl Survey{
    fn new(spec:Spec)->Result<Self>{
        let step=spec.rate as usize/100;
        let mut windows=Vec::new();windows.try_reserve_exact(spec.frames/step)?;
        Ok(Self{filter:Box::new(split(spec.rate)),energy:[0.;4],whole:0.,local:0.,step,
            seen:0,frames:spec.frames,windows,local_bands:[0.;4],colour:colour::Survey::new(spec.rate)})
    }
    fn push(&mut self,x:f64){
        let y=(self.filter)(x);
        for k in 0..4{let e=y[k]*y[k];self.energy[k]+=e;self.local_bands[k]+=e;}
        self.whole+=x*x;self.local+=x*x;self.seen+=1;
        if self.seen%self.step==0{
            let power=self.local/self.step as f64;
            self.colour.hop(power,self.local_bands);
            self.windows.push(power);self.local=0.;self.local_bands=[0.;4];
        }
    }
    fn finish(mut self)->Result<(Bands,Option<f64>,Vec<f64>,colour::Observation)>{
        let total=self.energy.iter().sum::<f64>();
        if self.seen!=self.frames||!total.is_finite()||total<1e-10{return Err("E_INCONCLUSIVE: no measurable complete audio".into())}
        let bands=self.energy.map(|v|0.5*libm::log((v/total).max(1e-8)));
        let rms=self.whole/self.frames as f64;let floor=(rms*1e-4).max(1e-15);
        for v in &mut self.windows{*v=0.5*libm::log((*v+floor)/(rms+floor));}
        let mut e=self.windows.clone();e.retain(|v|*v> -4.);
        e.sort_unstable_by(f64::total_cmp);
        let spread=(e.len()>=8).then(||e[(e.len()-1)*9/10]-e[(e.len()-1)/10]);
        Ok((bands,spread,self.windows,self.colour.finish()))
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    use crate::operative::Limits;

    fn recording(frames:usize,seed:usize)->Vec<u8>{
        let mut out=io::Cursor::new(Vec::new());
        let mut wave=hound::WavWriter::new(&mut out,hound::WavSpec{channels:2,sample_rate:16_000,
            bits_per_sample:16,sample_format:hound::SampleFormat::Int}).unwrap();
        for i in 0..frames{
            let x=(((i+seed)%83) as i16-41)*224;
            wave.write_sample(x).unwrap();
            wave.write_sample(x/2).unwrap();
        }
        wave.finalize().unwrap();
        out.into_inner()
    }

    #[test]
    fn control_and_quantiles_remain_reserved_for_each_render_batch(){
        let n=120_000usize;let span=n as u64*8;
        assert!(simultaneous(n,25,3*span-1).is_err());
        assert_eq!(simultaneous(n,25,3*span).unwrap(),1);
        assert_eq!(simultaneous(n,25,10*span).unwrap(),8);
        assert_eq!(simultaneous(n,25,1000*span).unwrap(),25);
        assert!(simultaneous(0,25,1000*span).is_err());
    }

    #[test]
    fn streamed_bands_contour_and_original_pages_match_complete_recording(){
        let tmp=tempfile::tempdir().unwrap();
        let root=tmp.path().canonicalize().unwrap().join("nexus-artist-v1");
        std::fs::create_dir(&root).unwrap();
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:1_000_000_000,..Limits::default()},&cancel);
        let mut originals=Vec::<Value>::new();
        let raw=recording((1<<18)+117,1);
        let key=format!("{:x}",Sha256::digest(&raw));
        let path=root.join(format!("{key}.wav"));std::fs::write(&path,&raw).unwrap();
        for i in 0..6{
            let sha=if i==0{key.clone()}else{format!("{i:064x}")};
            let mut row=json!({"sha256":sha,"bytes":raw.len()});
            if i%2==1{row["attribution"]=json!("owner attribution");}
            originals.push(row);
        }
        let mut q=json!({"expected":"revision","target":"target","originals":originals,"derivative":"K05"});
        let grant=json!({"schema":"asterion.artist-originals/1","directory":root,"expected":"revision",
            "target":"target","originals":originals});
        let sources=Roster::open(&grant,&q,&mut b).unwrap();
        let observed=sources.measure(0,1024,2,&mut b).unwrap();
        let expected=super::super::read(&raw,&mut b).unwrap();
        assert_eq!(observed.bands,super::super::measure(&expected.samples,expected.rate,&mut b).unwrap());
        assert_eq!(observed.spread,super::super::dynamics(&expected.samples,expected.rate));
        assert_eq!(observed.levels,contour(&expected.samples,expected.rate));
        assert_eq!(observed.projection.len(),2048);
        assert_eq!(observed.descriptors.len(),2);
        assert_eq!(observed.descriptors[1]["sourceOffset"],PAGE);
        assert_eq!(observed.descriptors[1]["length"],raw.len()as u64-PAGE);
        assert_eq!(observed.descriptors[0]["expectedSha256"],format!("{:x}",Sha256::digest(&raw[..PAGE as usize])));
        q["originals"][1]["attribution"]=json!("different");
        assert!(Roster::open(&grant,&q,&mut b).is_err());
        let mut changed=raw;*changed.last_mut().unwrap()^=1;
        std::fs::write(path,&changed).unwrap();
        assert!(sources.measure(0,1024,2,&mut b).is_err());
    }
}
