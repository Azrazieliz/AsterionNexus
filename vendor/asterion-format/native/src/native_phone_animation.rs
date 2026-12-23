//! E04 production review. The only generator is the signed E04 session.
//! Decode every delivered APNG picture. Prospective directed reviews
//! additionally reopen every ordered Studio picture in its final APNG.
//! Existing grants retain the original straight RGBA comparison. The privately
//! reopened reference and its trajectory never enter a production request.
//! Only a prospective, separately disclosed pair can supply the first and
//! last drawings. Interior frames always remain private to the evaluator.
use super::*;
use crate::owned_video::{ImageByteSource,SliceSource,visit_ordered_apng};
use motion_evidence::{Tracker,Transition};
use sha2::{Digest as _,Sha256};
use std::io::{Read,Seek,SeekFrom};

#[path="native_phone_drawings.rs"]mod drawings;
#[path="native_phone_animation_export.rs"]mod publication;

struct Sealed{file:std::fs::File,length:usize,reads:u64,limit:u64}
impl ImageByteSource for Sealed{
    fn len(&self)->usize{self.length}
    fn read_at(&mut self,offset:usize,out:&mut[u8])->Result<()>{
        if offset.checked_add(out.len()).is_none_or(|n|n>self.length){return Err("E_TRUNCATED: sealed APNG".into())}
        self.reads=self.reads.checked_add(out.len()as u64).filter(|n|*n<=self.limit).ok_or("E_RESOURCE_EXHAUSTED: sealed APNG reads")?;
        self.file.seek(SeekFrom::Start(offset as u64))?;self.file.read_exact(out)?;Ok(())
    }
}
fn count(row:&Value,key:&str)->Result<usize>{
    Ok(usize::try_from(row[key].as_u64().filter(|n|*n>0&&*n<=u32::MAX as u64).ok_or("E_SHAPE: Animation layout")?)?)
}
struct Clock<'a>{
    width:usize,height:usize,window:usize,total:usize,fps:u16,shots:&'a[Value],cuts:Vec<usize>,kind:&'static str,
}
impl<'a> Clock<'a>{
    fn parse(case:&Value,direction:&'a Value)->Result<Self>{
        let (width,height,window)=(count(direction,"width")?,count(direction,"height")?,count(direction,"window")?);
        if window<4||width<8||height<8{return Err("E_SHAPE: observable Animation window required".into())}
        let fps=u16::try_from(count(case,"argument")?)?;
        let shots=direction["shots"].as_array().ok_or("E_TYPE: camera shots")?.as_slice();
        let bracket=direction.get("boundaryInputs").is_some();
        if bracket&&(direction["boundaryInputs"]!="opening-and-closing-drawings/1"||shots.len()!=1){
            return Err("E_PERMISSION: explicitly disclosed drawing pair and one shot required".into())
        }
        let mut cuts=Vec::new();
        let mut total=0usize;
        if !shots.is_empty(){
            let mut briefs=operative::field(case,"brief")?.split('/').map(str::trim);
            for (i,shot) in shots.iter().enumerate(){
                if shot["id"]!=format!("00000000-0000-4000-8000-{i:012x}")||
                    briefs.next()!=Some(operative::field(shot,"instruction")?)||shot["ease"].as_bool().is_none(){
                    return Err("E_TYPE: shot direction differs from public instruction".into())
                }
                let duration=count(shot,"frames")?;
                if duration<=window{return Err("E_INCOMPLETE: each directed shot must cross a native window".into())}
                cuts.push(total);
                total=total.checked_add(duration).filter(|t|*t<=i32::MAX as usize).ok_or("E_LIMIT: directed APNG clock")?;
                let mut poses=[[0.;7];2];
                for (j,key) in ["from","to"].iter().enumerate(){
                    let v=array(&shot[*key],7)?;
                    if v.len()!=7{return Err("E_TYPE: seven camera coordinates".into())}
                    for (k,x) in v.iter().enumerate(){poses[j][k]=number(x)?;}
                    if poses[j][2]<=0.||poses[j][6]<=0.||poses[j][6]>=180.{return Err("E_RANGE: lens or distance".into())}
                }
                if bracket{
                    if poses!=[[0.,0.,1.,0.,0.,0.,90.];2]||shot["ease"]!=true||
                        shot.as_object().is_none_or(|fields|fields.len()!=6){
                        return Err("E_SCOPE: drawing controls require neutral projection without staging".into())
                    }
                }else if poses[0]==poses[1]{return Err("E_INCOMPLETE: actual moving camera controls required".into())}
            }
            if briefs.next().is_some(){return Err("E_TYPE: extra shot instruction".into())}
        }else{cuts.push(0);total=window;}
        let kind=match shots.len(){0=>"window",1 if bracket=>"drawn-interval",1=>"camera",_=>"cuts"};
        Ok(Self{width,height,window,total,fps,shots,cuts,kind})
    }
    fn grid(&self)->[usize;3]{[self.width,self.height,self.total]}
    fn stride(&self)->Result<usize>{
        self.width.checked_mul(self.height).and_then(|n|n.checked_mul(4)).ok_or_else(||"E_LIMIT: frame stride".into())
    }
    fn scratch(&self)->Result<u64>{
        let spans=self.total.checked_mul(std::mem::size_of::<Frame>()).and_then(|n|n.checked_mul(2)).ok_or("E_LIMIT: trajectory storage")?;
        let buffers=self.stride()?.checked_mul(self.window).and_then(|n|n.checked_mul(16)).ok_or("E_LIMIT: plate storage")?;
        // Both disclosed drawings and their command encodings coexist
        // with one delivered window, never a movie-sized decoded buffer.
        let extra=if self.kind=="drawn-interval"{self.stride()?.checked_mul(16).ok_or("E_LIMIT: drawing buffers")?}else{0};
        let buffers=buffers.checked_add(extra).ok_or("E_LIMIT: drawing workspace")?;
        Ok(u64::try_from(spans.checked_add(buffers).ok_or("E_LIMIT: motion observation storage")?)?)
    }
}

struct Frame{blocks:[[f64;4];16],edge:[f64;2],step:Transition}
#[derive(Default)]
struct Series{tracker:Tracker,rows:Vec<Frame>,digest:Sha256,boundary:drawings::Boundary}
impl Series{
    fn new(total:usize)->Result<Self>{
        let mut out=Self::default();out.rows.try_reserve_exact(total)?;Ok(out)
    }
    fn push(&mut self,clock:&Clock<'_>,bytes:&[u8],b:&mut Budget<'_>)->Result<()>{
        if clock.kind=="drawn-interval"{self.boundary.record(clock,self.rows.len(),bytes,b)?;}
        let cut=clock.cuts.binary_search(&self.rows.len()).is_ok();
        let step=self.tracker.delivered(bytes,clock.width,clock.height,cut,b)?;
        let mut blocks=[[0.;4];16];let mut edge=[0.;2];let mut counts=[0usize;16];
        let stride=clock.width*4;
        for (y,row) in bytes.chunks_exact(stride).enumerate(){
            b.charge(stride as u64*40,0)?;
            for (x,pixel) in row.chunks_exact(4).enumerate(){
                let k=(4*y/clock.height)*4+4*x/clock.width;
                counts[k]+=1;
                let alpha=f64::from(pixel[3])/255.;blocks[k][3]+=alpha;
                for ch in 0..3{
                    let value=f64::from(pixel[ch])*alpha/255.;
                    blocks[k][ch]+=value;
                    for (axis,d) in [4,stride].into_iter().enumerate(){
                        if [x,y][axis]>0{
                            let j=y*stride+4*x-d;
                            edge[axis]+=(value-f64::from(bytes[j+ch])*f64::from(bytes[j+3])/65025.).abs();
                        }
                    }
                }
            }
        }
        for k in 0..16{for value in &mut blocks[k]{*value/=counts[k]as f64;}}
        for value in &mut edge{*value/=(clock.width*clock.height*3)as f64;}
        self.digest.update(bytes);self.rows.push(Frame{blocks,edge,step});Ok(())
    }
}
fn decode(source:&mut impl ImageByteSource,clock:&Clock<'_>,b:&mut Budget<'_>)->Result<Series>{
    let mut series=Series::new(clock.total)?;
    let memory=b.limits.memory_bytes/2;
    let work=b.limits.work.saturating_sub(b.work)/2;
    let mut numeric=crate::owned_inference::Budget::new(memory,work);
    let cancel=b.cancellation();
    let ceiling=b.limits.work;
    b.limits.work-=work;
    let result=b.with_memory_cap(memory,|b|{
        visit_ordered_apng(source,clock.grid(),clock.fps,&mut numeric,cancel,|_,rgba|series.push(clock,rgba,b))
    });
    b.limits.work=ceiling;
    b.record_observed(numeric.work,0,false)?;
    result?;
    series.tracker=Tracker::default();
    Ok(series)
}
fn reference(file:std::fs::File,target:&Value,clock:&Clock<'_>,b:&mut Budget<'_>)->Result<Series>{
    let length=usize::try_from(file.metadata()?.len())?;
    if target["bytes"]!=length{return Err("E_INTEGRITY: sealed APNG length".into())}
    let mut source=Sealed{file,length,reads:0,limit:b.limits.read_bytes.saturating_sub(b.read_bytes)};
    let result=decode(&mut source,clock,b);
    b.record_observed(0,source.reads,false)?;
    let series=result?;
    verify_handle(&mut source,target,b)?;
    Ok(series)
}
fn verify_handle(source:&mut Sealed,target:&Value,b:&mut Budget<'_>)->Result<()>{
    let length=source.length;
    // Check the same handle after the range decoder's last read.
    source.file.rewind()?;
    let mut buffer=[0;65536];let mut digest=Sha256::new();let mut left=length;
    while left>0{
        let n=left.min(buffer.len());b.charge(n as u64*8,n as u64)?;
        source.file.read_exact(&mut buffer[..n])?;digest.update(&buffer[..n]);left-=n;
    }
    if source.file.metadata()?.len()!=length as u64||target["apng"]!=format!("{:x}",digest.finalize()){
        return Err("E_INTEGRITY: altered animation witness".into())
    }
    Ok(())
}
impl NativeSession{
    pub(crate) fn check_phone_animation_export(row:&Value,observation:&Value)->Result<()>{
        publication::validate(row,observation)
    }
    pub(crate) fn phone_animation_admit(row:&Value,target:&Value,file:std::fs::File,b:&mut Budget<'_>)->Result<Vec<String>>{
        let clock=Clock::parse(&row["case"],&row["direction"])?;
        publication::limit(row,&clock)?;
        if row["target"]!=clock.kind{return Err("E_INTEGRITY: Animation condition".into())}
        let cap=b.limits.memory_bytes.checked_sub(clock.scratch()?).ok_or("E_RESOURCE_EXHAUSTED: Animation reference")?;
        let series=b.with_memory_cap(cap,|b|reference(file,target,&clock,b))?;
        for (i,&start) in clock.cuts.iter().enumerate(){
            let end=clock.cuts.get(i+1).copied().unwrap_or(clock.total);
            let steps=&series.rows[start+1..end];
            if steps.iter().any(|r|r.step.unsupported!=0)||!steps.iter().any(|r|r.step.regions.iter().flatten().any(|s|*s!=0.)){
                return Err("E_AMBIGUOUS: moving reference with tracked regions required in each shot".into())
            }
        }
        let mut fingerprints=vec![format!("{:x}",series.digest.finalize())];
        if clock.kind=="drawn-interval"{
            series.boundary.validate(clock.stride()?)?;
            fingerprints.extend(series.boundary.fingerprints());
        }
        Ok(fingerprints)
    }
}

fn difference(a:&Frame,z:&Frame)->f64{
    a.blocks.iter().flatten().zip(z.blocks.iter().flatten()).map(|(x,y)|(x-y).abs()).sum::<f64>()/64.
}
fn compare(actual:&Series,expected:&Series,clock:&Clock<'_>,b:&mut Budget<'_>)->Result<Value>{
    if actual.rows.len()!=clock.total||expected.rows.len()!=clock.total{return Err("E_INCOMPLETE: incomplete motion path".into())}
    let mut position=[0.;2];let mut previous=[0.;2];
    let (mut path,mut worst,mut velocity,mut acceleration,mut regions)=(0.,0f64,0.,0.,0.);
    let (mut unsupported,mut uncertainty,mut residual)=(0usize,0.,0.);
    let (mut appearance,mut edges,mut flicker,mut continuity,mut worst_picture,mut alpha)=(0.,0.,0.,0.,0f64,0.);
    let mut transition_count=0usize;
    let mut shot_moved=false;
    for (i,(a,z)) in actual.rows.iter().zip(&expected.rows).enumerate(){
        b.charge(4096,0)?;
        let error=difference(a,z);appearance+=error;worst_picture=worst_picture.max(error);
        for k in 0..16{alpha+=(a.blocks[k][3]-z.blocks[k][3]).abs()/16.;}
        for axis in 0..2{edges+=(a.edge[axis]-z.edge[axis]).abs()*0.5;}
        continuity+=(difference(a,&actual.rows[0])-difference(z,&expected.rows[0])).abs();
        if clock.cuts.binary_search(&i).is_ok(){
            if i>0&&!shot_moved{return Err("E_INCOMPLETE: static replacement for moving shot".into())}
            position=[0.;2];previous=[0.;2];shot_moved=false;
            continue
        }
        shot_moved|=a.step.regions.iter().flatten().any(|v|*v!=0.);
        transition_count+=1;
        flicker+=(difference(a,&actual.rows[i-1])-difference(z,&expected.rows[i-1])).abs();
        unsupported+=a.step.unsupported;
        uncertainty+=a.step.unresolved;residual+=a.step.residual;
        for axis in 0..2{
            let delta=a.step.shift[axis]-z.step.shift[axis];position[axis]+=delta;
            velocity+=delta.abs();acceleration+=(delta-previous[axis]).abs();previous[axis]=delta;
            for k in 0..4{regions+=(a.step.regions[k][axis]-z.step.regions[k][axis]).abs()/4.;}
        }
        let error=position[0].abs()+position[1].abs();path+=error;worst=worst.max(error);
    }
    if !shot_moved||transition_count==0{return Err("E_INCOMPLETE: missing temporal motion".into())}
    let n=clock.total as f64;let t=transition_count as f64;
    Ok(json!({"verifiedExport":1,"displayFrames":clock.total,"trajectoryError":path/t,"worstFrame":worst,
        "stepError":velocity/t,"accelerationError":acceleration/t,"regionalMotion":regions/t,
        "motionResidual":residual/t,"untrackedRegions":unsupported,"unresolvedFraction":uncertainty/t,
        "appearance":appearance/n,"worstPicture":worst_picture,"edgeLoss":edges/n,"alphaError":alpha/n,
        "flicker":flicker/t,"anchorDrift":continuity/n}))
}

fn ordered(result:&Value,bytes:usize,b:&mut Budget<'_>)->Result<Vec<u8>>{
    b.charge(bytes as u64*24,0)?;
    let pixels=super::super::canvas::bytes(operative::field(result,"orderedRgba")?,bytes)?;
    if result["sha256"]!=format!("{:x}",Sha256::digest(&pixels)){return Err("E_INTEGRITY: Animation plate bytes".into())}
    Ok(pixels)
}
// Both comparison modes use exactly the same production clocks. The public
// projection of a bracketed request has only two drawings, not its witness.
#[derive(Default)]
struct Windows{anchor:Option<String>,previous:Option<String>}
impl Windows{
fn next(&mut self,session:&NativeSession,q:&Value,clock:&Clock<'_>,shot:&Value,offset:usize,
        drawings:Option<drawings::Public<'_>>,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Vec<u8>>{
    let invoke=|mut request:Value,b:&mut Budget<'_>|->Result<Value>{
        request["expected"]=q["expected"].clone();
        let reply=session.animation_sequence(&request,b,cancel.clone())?;
        if reply["revision"]!=q["expected"]||reply["namespace"]!=q["namespace"]||reply["schema"]!="asterion.e04-window/1"||
            reply["qualityAccepted"]!=false||reply["width"]!=clock.width||reply["height"]!=clock.height||reply["frames"]!=clock.window{
            return Err("E_INTEGRITY: Animation producer or directed layout".into())
        }
        Ok(reply)
    };
    let stride=clock.stride()?;
    let duration=count(shot,"frames")?;
    if offset==0{self.previous=None;}
    if drawings.is_some()!=(clock.kind=="drawn-interval")||self.previous.is_some()!=(offset!=0)||offset>=duration{
        return Err("E_INTEGRITY: invalid directed continuation".into())
    }
    b.check()?;
    // Match Studio's seed/shot-id/offset address and use only the
    // previously emitted *unframed* E04 plates as continuation.
    let seed=format!("{:x}",Sha256::digest(format!("0/{}/{offset}",operative::field(shot,"id")?).as_bytes()));
    let mut request=json!({"mode":"generate","instruction":shot["instruction"],"seed":seed});
    request["knowledge"]=q.get("visualKnowledge").cloned().unwrap_or_else(||json!([]));
    if let Some(pair)=drawings{request["keys"]=pair.keys(offset,duration,b)?;}
    if let Some(first)=&self.anchor{request["anchor"]=json!(first);}
    if let Some(prior)=self.previous.take(){request["previous"]=json!(prior);request["recall"]=json!(0.25);}
    let result=invoke(request,b)?;
    let splice=usize::try_from(result["splice"].as_u64().ok_or("E_CLOCK: missing splice")?)?;
    if result["sourceConditioned"]!=(self.anchor.is_some()||drawings.is_some())||
        drawings.is_some()&&result["keyframeSpace"]!="unprojected-scene-plate/1"||
        (if offset==0{splice!=0}else{!(2..=clock.window/2).contains(&splice)}){
        return Err("E_INTEGRITY: missing Animation recall or splice".into())
    }
    let count=(clock.window-splice).min(duration-offset);
    let frames=ordered(&result,(clock.window-splice)*stride,b)?;
    let raw=operative::field(&result,"orderedRgba")?;
    if self.anchor.is_none(){self.anchor=Some(raw[..2*stride].to_owned());}
    self.previous=Some(raw[raw.len()-4*stride..].to_owned());
    let project=json!({"mode":"project","count":count,"duration":duration,"offset":offset,"plates":&raw[..2*count*stride],
        "from":shot["from"],"to":shot["to"],"interpolation":if shot["ease"]==true{"ease"}else{"linear"}});
    drop(frames);drop(result);
    let shown=invoke(project,b)?;
    if shown["projection"]!="perspective-z0-plane/1"||shown["unobservedPixels"].as_array().is_none_or(|holes|
        holes.len()!=count||holes.iter().any(|v|v.as_u64()!=Some(0))){
        return Err("E_INCOMPLETE: unsupported view outside the observed plate".into())
    }
    ordered(&shown,count*stride,b)
}
}
fn directed(session:&NativeSession,q:&Value,clock:&Clock<'_>,stage:&mut Option<publication::Stage>,
            b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Series>{
    let stride=clock.stride()?;
    let mut output=Series::new(clock.total)?;
    let mut windows=Windows::default();
    for shot in clock.shots{
        let duration=count(shot,"frames")?;
        let mut offset=0usize;
        while offset<duration{
            let rgba=windows.next(session,q,clock,shot,offset,None,b,cancel)?;
            let count=rgba.len()/stride;
            for frame in rgba.chunks_exact(stride){
                if let Some(writer)=stage.as_mut(){writer.push(clock,output.rows.len(),frame,b)?;}
                output.push(clock,frame,b)?;
            }
            offset+=count;
        }
    }
    output.tracker=Tracker::default();
    Ok(output)
}
pub(super) fn observe(session:&NativeSession,q:&Value,reference_file:std::fs::File,direct:Option<&Value>,
    scratch_file:Option<std::fs::File>,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
    let clock=Clock::parse(&q["case"],&q["direction"])?;
    let limit=publication::limit(q,&clock)?;
    if scratch_file.is_some()!=(limit.is_some()&&direct.is_none()){
        return Err("E_PERMISSION: isolated directed animation scratch required".into())
    }
    let encode=if scratch_file.is_some(){
        (clock.stride()? as u64).checked_mul(12).and_then(|n|n.checked_add(4<<20)).ok_or("E_LIMIT: APNG frame workspace")?
    }else{0};
    if q["editionTarget"]!=clock.kind||direct.is_some()!=clock.shots.is_empty(){
        return Err("E_INTEGRITY: wrong animation condition".into())
    }
    let scratch=clock.scratch()?.checked_add(crate::native_program::value_bytes(q,b.limits.memory_bytes,0)?.saturating_mul(3))
        .and_then(|n|n.checked_add(encode))
        .ok_or("E_LIMIT: Animation window envelope")?;
    let cap=b.limits.memory_bytes.checked_sub(scratch).ok_or("E_RESOURCE_EXHAUSTED: directed Animation and reference")?;
    b.with_memory_cap(cap,|b|{
        let mut stage=match (scratch_file,limit){
            (Some(file),Some(maximum))=>Some(publication::Stage::start(file,&clock,maximum,b)?),
            _=>None,
        };
        let mut direct_bytes=None;
        let (actual,mut errors)=if clock.kind=="drawn-interval"{
            let expected=reference(reference_file.try_clone()?,&q["target"],&clock,b)?;
            drawings::observe(session,q,&clock,reference_file,expected,&mut stage,b,cancel)?
        }else{
        let actual=if let Some(result)=direct{
            let artifact=&array(&result["artifacts"],1)?[0];
            if artifact["mime"]!="image/apng"{return Err("E_TYPE: delivered APNG required".into())}
            let mut numeric=crate::owned_inference::Budget::new(b.limits.memory_bytes/3,b.limits.work.saturating_sub(b.work));
            let bytes=crate::owned_codec::checked_source_bytes(artifact,&mut numeric,cancel);
            b.record_observed(numeric.work,0,false)?;
            let bytes=bytes?;b.charge(bytes.len()as u64*8,0)?;
            if artifact["sha256"]!=format!("{:x}",Sha256::digest(&bytes)){return Err("E_INTEGRITY: exported APNG hash".into())}
            if let Some(maximum)=limit{
                if bytes.len()as u64>maximum{return Err("E_RESOURCE_EXHAUSTED: delivered APNG exceeds publication grant".into())}
                direct_bytes=Some((operative::field(artifact,"sha256")?.to_owned(),bytes.len()as u64));
            }
            let free=b.limits.memory_bytes.checked_sub(bytes.len()as u64).ok_or("E_RESOURCE_EXHAUSTED: actual Animation export")?;
            b.with_memory_cap(free,|b|decode(&mut SliceSource(&bytes),&clock,b))?
        }else{directed(session,q,&clock,&mut stage,b,cancel)?};
        let expected=reference(reference_file,&q["target"],&clock,b)?;
        let errors=compare(&actual,&expected,&clock,b)?;
        (actual,errors)
        };
        let pixels=format!("{:x}",actual.digest.finalize());
        let export=match (limit,stage,direct_bytes){
            (Some(_),Some(writer),None)=>Some(writer.finish(&clock,&pixels,b)?),
            (Some(_),None,Some((sha,bytes)))=>Some(publication::proof(&clock,&pixels,sha,bytes)),
            (None,None,None)=>None,
            _=>return Err("E_INTEGRITY: incomplete presentation export".into()),
        };
        let digest=if let Some(value)=&export{
            errors["verifiedApng"]=json!(1);
            operative::digest("phone-observed-animation-export/1",value)?
        }else{operative::digest("phone-delivered-e04/1",&json!([clock.grid(),clock.fps,pixels]))?};
        let mut result=json!({"revision":q["expected"],"outputDigest":digest,"errors":errors,
            "details":{"orderedRgbaSha256":pixels,"frames":clock.total,"fps":clock.fps,"shots":clock.cuts.len()},
            "scope":"complete displayed paths and appearance against independent APNG; not identity, contacts or inferred depth",
            "canonicalWrite":false,"qualityAccepted":false});
        if let Some(export)=export{result["animationExport"]=export;}
        if q.get("visualKnowledge").is_some(){result["jointProducerSha256"]=q["producerSha256"].clone();}
        b.output(&result)?;Ok(result)
    })
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn a_single_native_window_cannot_count_as_directed_motion(){
        let case=json!({"brief":"A","argument":24});
        let mut direction=json!({"width":64,"height":64,"window":4,"shots":[]});
        assert_eq!(Clock::parse(&case,&direction).unwrap().kind,"window");
        direction["shots"]=json!([{"id":"00000000-0000-4000-8000-000000000000","frames":4,"instruction":"A","ease":true,
            "from":[0,0,1,0,0,0,90],"to":[0,0,1,0,0,0,70]}]);
        assert!(Clock::parse(&case,&direction).is_err());
        direction["shots"][0]["frames"]=json!(5);
        assert_eq!(Clock::parse(&case,&direction).unwrap().kind,"camera");
        direction["shots"][0]["to"]=json!([0,0,1,0,0,0,90]);
        assert!(Clock::parse(&case,&direction).is_err());
        direction["boundaryInputs"]=json!("opening-and-closing-drawings/1");
        assert_eq!(Clock::parse(&case,&direction).unwrap().kind,"drawn-interval");
        direction["shots"][0]["to"][6]=json!(80);
        assert!(Clock::parse(&case,&direction).is_err());
        direction["shots"][0]["to"][6]=json!(90);
        direction["shots"][0]["layers"]=json!([]);
        assert!(Clock::parse(&case,&direction).is_err());
    }
}
