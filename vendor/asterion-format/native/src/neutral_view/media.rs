//! Selective, revision-pinned media consumption for the existing native host.
//! Decoders read owned resource bytes; no URI, subprocess or ambient file access.
use super::{body,check,object,NativeSession,Result};
use serde_json::{json,Value};
use std::{cell::RefCell,io::{self,BufReader,Cursor,Read,Seek,SeekFrom},rc::Rc,sync::atomic::AtomicBool};
use image::AnimationDecoder;
#[path="music_spectrum.rs"]mod spectrum;
pub(crate) use spectrum::powers as observed_acoustic_power;
pub(super) fn spectrum_in(grant:&Grant<'_>,snapshot:&Value,q:&Value,c:&AtomicBool)->Result<Value>{spectrum::window(grant,snapshot,q,c)}

/// One media operation shares native verification/read/work counters across
/// every seek, packet and texture read. Memory scopes subtract actual retained
/// input/decoder buffers before a nested verified resource can allocate.
#[derive(Clone)]
pub(super) struct Grant<'a>{session:&'a NativeSession,budget:Rc<RefCell<crate::operative::Budget<'a>>>,cancel:&'a AtomicBool}
pub(super) struct MemoryScope<'a>{budget:Rc<RefCell<crate::operative::Budget<'a>>>,reserved:u64}
impl Drop for MemoryScope<'_>{fn drop(&mut self){let mut b=self.budget.borrow_mut();b.limits.memory_bytes=b.limits.memory_bytes.saturating_add(self.reserved);}}
pub(super) struct WorkScope<'a>{budget:Rc<RefCell<crate::operative::Budget<'a>>>,previous:u64}
impl Drop for WorkScope<'_>{fn drop(&mut self){self.budget.borrow_mut().limits.work=self.previous;}}
impl<'a> Grant<'a>{
    pub fn new(session:&'a NativeSession,maximum_memory:u64,maximum_work:u64,cancel:&'a AtomicBool)->Result<Self>{let mut limits=session.host_limits.clone();
        limits.memory_bytes=limits.memory_bytes.min(maximum_memory);limits.work=limits.work.min(maximum_work);
        if limits.memory_bytes<65536{return Err("E_RESOURCE_EXHAUSTED: media verification workspace".into());}
        Ok(Self{session,budget:Rc::new(RefCell::new(crate::operative::Budget::new(limits,cancel))),cancel})
    }
    pub fn from_caller(session:&'a NativeSession,caller:&crate::operative::Budget<'a>,maximum_memory:u64)->Result<Self>{
        let mut limits=caller.limits.intersection(&session.host_limits);
        limits.work=limits.work.min(caller.limits.work.saturating_sub(caller.work));
        limits.read_bytes=limits.read_bytes.min(caller.limits.read_bytes.saturating_sub(caller.read_bytes));
        limits.output_bytes=limits.output_bytes.min(caller.limits.output_bytes.saturating_sub(caller.output_bytes));
        limits.branches=limits.branches.min(caller.limits.branches.saturating_sub(caller.branches));
        limits.memory_bytes=limits.memory_bytes.min(maximum_memory);
        if limits.memory_bytes<65536{return Err("E_RESOURCE_EXHAUSTED: scoped native view workspace".into());}
        let cancel=caller.cancellation();let budget=if let Some(reads)=caller.read_meter(){crate::operative::Budget::with_reads(limits,cancel,reads)}else{crate::operative::Budget::new(limits,cancel)};
        Ok(Self{session,budget:Rc::new(RefCell::new(budget)),cancel})
    }
    /// Propagate performed work even when a view fails. A shared verified-byte
    /// meter has already reserved those reads and must not be charged twice.
    pub fn finish(&self,caller:&mut crate::operative::Budget<'_>)->Result<()>{
        let used=self.budget.borrow();
        let work=caller.work.checked_add(used.work).filter(|n|*n<=caller.limits.work).ok_or("E_RESOURCE_EXHAUSTED: aggregate native view work")?;
        let read=caller.read_bytes.checked_add(used.read_bytes).filter(|n|*n<=caller.limits.read_bytes).ok_or("E_RESOURCE_EXHAUSTED: aggregate native view reads")?;
        let output=caller.output_bytes.checked_add(used.output_bytes).filter(|n|*n<=caller.limits.output_bytes).ok_or("E_RESOURCE_EXHAUSTED: aggregate native view output")?;
        let branches=caller.branches.checked_add(used.branches).filter(|n|*n<=caller.limits.branches).ok_or("E_RESOURCE_EXHAUSTED: aggregate native view branches")?;
        caller.work=work;caller.read_bytes=read;caller.output_bytes=output;caller.branches=branches;Ok(())
    }
    pub fn memory(&self)->u64{self.budget.borrow().limits.memory_bytes}
    pub fn work_used(&self)->u64{self.budget.borrow().work}
    pub fn work_remaining(&self)->u64{let b=self.budget.borrow();b.limits.work.saturating_sub(b.work)}
    pub fn charge(&self,work:u64)->Result<()>{self.budget.borrow_mut().charge(work,0)}
    /// Share the same counters and current live-memory grant with a bounded
    /// source projection. The returned tree is retained by the caller before
    /// any subsequent operation may allocate from this grant.
    pub fn with_budget<T>(&self,call:impl FnOnce(&mut crate::operative::Budget<'a>)->Result<T>)->Result<T>{
        call(&mut self.budget.borrow_mut())
    }
    pub fn work_cap(&self,maximum:u64)->Result<WorkScope<'a>>{let mut b=self.budget.borrow_mut();let previous=b.limits.work;
        b.limits.work=b.work.checked_add(maximum).ok_or("E_LIMIT: media work grant")?.min(previous);Ok(WorkScope{budget:Rc::clone(&self.budget),previous})}
    pub fn cap(&self,maximum:u64)->Result<MemoryScope<'a>>{let mut b=self.budget.borrow_mut();let previous=b.limits.memory_bytes;
        b.limits.memory_bytes=previous.min(maximum);Ok(MemoryScope{budget:Rc::clone(&self.budget),reserved:previous-b.limits.memory_bytes})}
    pub fn hold(&self,bytes:u64)->Result<MemoryScope<'a>>{let remaining=self.memory().checked_sub(bytes).ok_or("E_RESOURCE_EXHAUSTED: media retained buffers")?;self.cap(remaining)}
    pub fn info(&self,id:&str)->Result<Value>{self.session.resource_info_bounded(id,&mut self.budget.borrow_mut())}
    pub fn read(&self,id:&str,start:u64,end:u64)->Result<Vec<u8>>{self.session.resource_bounded(id,start,end,&mut self.budget.borrow_mut())}
    pub fn all(&self,id:&str,limit:usize,c:&AtomicBool)->Result<Vec<u8>>{check(c)?;let info=self.info(id)?;
        let length=usize::try_from(info["size"].as_u64().ok_or("E_TYPE: resource extent")?)?;
        if length==0||length>limit{return Err("E_LIMIT: representation source extent".into());}
        let retained=crate::native_program::value_bytes(&info,self.memory(),0)?.checked_add(length as u64).and_then(|n|n.checked_add(128)).ok_or("E_LIMIT: media read reservation")?;
        let _held=self.hold(retained)?;let block=usize::try_from((self.memory()/8).min(4<<20))?;
        if block==0{return Err("E_RESOURCE_EXHAUSTED: verified media read scratch".into());}
        let mut result=Vec::new();result.try_reserve_exact(length)?;let mut offset=0usize;
        while offset<length{check(c)?;let end=offset.saturating_add(block).min(length);result.extend(self.read(id,offset as u64,end as u64)?);offset=end;}
        if result.len()!=length{return Err("E_INTEGRITY: representation resource coverage".into());}Ok(result)
    }
    pub fn scoped_all(&self,id:&str,limit:usize,c:&AtomicBool)->Result<Vec<u8>>{let _cap=self.cap(limit as u64)?;self.all(id,limit,c)}
}

pub(super) fn resource_id(value:&Value)->Result<&str>{
    value["resource"].as_str().or_else(||value["media"]["resource"].as_str())
        .or_else(||value["source"]["resource"].as_str())
        .ok_or_else(||"E_UNAVAILABLE: native representation resource".into())
}
pub(super) fn all(s:&NativeSession,id:&str,limit:usize,c:&AtomicBool)->Result<Vec<u8>>{
    Grant::new(s,s.available_memory()?,s.host_limits.work,c)?.all(id,limit,c)
}
pub(super) struct Resource<'a>{
    grant:Grant<'a>,id:String,cancel:&'a AtomicBool,pos:u64,size:u64,
    prepared:Option<crate::native_session::ResourceReadPlan>,_prepared_memory:Option<MemoryScope<'a>>,
}
impl<'a> Resource<'a>{
    pub fn new(session:&'a NativeSession,id:&str,cancel:&'a AtomicBool)->Result<Self>{Self::with_grant(&Grant::new(session,session.available_memory()?,session.host_limits.work,cancel)?,id)}
    fn with_grant(grant:&Grant<'a>,id:&str)->Result<Self>{
        if id.len()>4096{return Err("E_LIMIT: native media identity".into());}
        let (size,prepared)=grant.with_budget(|b|grant.session.prepare_resource_read(id,b))?;
        let memory=prepared.as_ref().map(|plan|plan.memory()).transpose()?.map(|bytes|grant.hold(bytes)).transpose()?;
        Ok(Self{grant:grant.clone(),id:id.into(),cancel:grant.cancel,pos:0,size,prepared,_prepared_memory:memory})
    }
    fn read_range(&self,start:u64,end:u64)->Result<Vec<u8>>{
        check(self.cancel)?;
        match &self.prepared{
            Some(plan)=>self.grant.with_budget(|b|plan.read(start,end,b)),
            None=>self.grant.read(&self.id,start,end),
        }
    }
}
impl Read for Resource<'_>{
    fn read(&mut self,out:&mut[u8])->io::Result<usize>{
        check(self.cancel).map_err(|e|io::Error::other(e.to_string()))?;
        let n=self.size.saturating_sub(self.pos).min(out.len() as u64).min(4<<20) as usize;
        if n>0{
            let bytes=self.read_range(self.pos,self.pos+n as u64).map_err(|e|io::Error::other(e.to_string()))?;
            if bytes.len()!=n{return Err(io::Error::other("E_INTEGRITY: short verified media range"));}
            out[..n].copy_from_slice(&bytes);self.pos+=n as u64;
        }Ok(n)
    }
}
impl Seek for Resource<'_>{
    fn seek(&mut self,to:SeekFrom)->io::Result<u64>{
        let pos=match to{SeekFrom::Start(n)=>i128::from(n),SeekFrom::End(n)=>i128::from(self.size)+i128::from(n),SeekFrom::Current(n)=>i128::from(self.pos)+i128::from(n)};
        self.pos=u64::try_from(pos).map_err(|_|io::Error::other("E_RANGE: media seek"))?;Ok(self.pos)
    }
}

/// A decoder's non-strict short-read recovery does not confer authority to
/// expose pixels. Record the first verifier failure even if the numerical
/// backend discards it, and track exact contiguous coverage across seeks.
struct CompleteVerifiedInput<R>{
    source:R,length:u64,position:u64,covered:u64,fault:Option<(io::ErrorKind,String)>,
}
impl<R:Read+Seek> CompleteVerifiedInput<R>{
    fn new(source:R,length:u64)->Self{Self{source,length,position:0,covered:0,fault:None}}
    fn prior_fault(&self)->io::Result<()>{
        match &self.fault{Some((kind,message))=>Err(io::Error::new(*kind,message.clone())),None=>Ok(())}
    }
    fn remember(&mut self,error:io::Error)->io::Error{
        // Transient interruption is the standard retryable Read/Seek result.
        // Any actual verifier rejection remains sticky for this invocation.
        if error.kind()!=io::ErrorKind::Interrupted&&self.fault.is_none(){
            self.fault=Some((error.kind(),error.to_string()));
        }
        error
    }
    fn finish(self)->Result<()>{self.finish_with(&mut[0u8;8192])}
    fn finish_with(mut self,scratch:&mut[u8])->Result<()>{
        self.prior_fault()?;
        if scratch.is_empty(){return Err("E_RESOURCE_EXHAUSTED: exact verified media completion workspace".into());}
        if self.covered<self.length{
            // A seek can have skipped an authenticated block. Revisit from
            // the earliest unproved byte, not the decoder's current cursor.
            // Sanity-check the seek before trusting returned exact ranges.
            let first=self.covered;
            if self.seek(SeekFrom::Start(first))?!=first{return Err("E_INTEGRITY: exact verified media seek".into());}
            while self.covered<self.length{self.read(scratch)?;}
        }
        self.prior_fault()?;Ok(())
    }
}
impl<R:Read+Seek> Read for CompleteVerifiedInput<R>{
    fn read(&mut self,out:&mut[u8])->io::Result<usize>{
        self.prior_fault()?;
        let amount=self.length.saturating_sub(self.position).min(out.len()as u64)as usize;
        if amount==0{return Ok(0);}
        let n=match self.source.read(&mut out[..amount]){
            Ok(n)if n>0&&n<=amount=>n,
            Ok(_)=>return Err(self.remember(io::Error::other("E_INTEGRITY: exact verified media range was short"))),
            Err(error)=>return Err(self.remember(error)),
        };
        let end=self.position+n as u64;
        if self.position<=self.covered{self.covered=self.covered.max(end);}
        self.position=end;Ok(n)
    }
}
impl<R:Read+Seek> Seek for CompleteVerifiedInput<R>{
    fn seek(&mut self,to:SeekFrom)->io::Result<u64>{
        self.prior_fault()?;
        match self.source.seek(to){
            Ok(pos)=>{self.position=pos;Ok(pos)}
            Err(error)=>Err(self.remember(error)),
        }
    }
}

/// The neutral GIF view reads the same verified package resource as other
/// media operations. Batch small GIF records into one bounded read cache
/// instead of staging one Vec containing the entire original.
struct GifOriginal<'session>{resource:Resource<'session>,length:usize,block:usize,first:usize,bytes:Vec<u8>}
impl crate::owned_video::ImageByteSource for GifOriginal<'_>{
    fn len(&self)->usize{self.length}
    fn read_at(&mut self,mut at:usize,mut out:&mut[u8])->Result<()>{
        if at.checked_add(out.len()).is_none_or(|end|end>self.length){return Err("E_RANGE: original GIF presentation source".into());}
        while !out.is_empty(){
            if self.bytes.is_empty()||at<self.first||at-self.first>=self.bytes.len(){
                // Discard the previous block before admitting a second one.
                self.bytes=Vec::new();
                let first=at/self.block*self.block;
                let end=first.saturating_add(self.block).min(self.length);
                self.bytes=self.resource.read_range(u64::try_from(first)?,u64::try_from(end)?)?;
                if self.bytes.len()!=end-first{return Err("E_INTEGRITY: exact original GIF presentation range".into());}
                self.first=first;
            }
            let start=at-self.first;let n=out.len().min(self.bytes.len()-start);
            self.resource.grant.charge(u64::try_from(n)?.div_ceil(16)+1)?;
            out[..n].copy_from_slice(&self.bytes[start..start+n]);at+=n;out=&mut out[n..];
        }
        Ok(())
    }
}
fn gif_range_view<'session,T>(resource:Resource<'session>,
    decode:impl FnOnce(&mut GifOriginal<'session>,&mut crate::owned_inference::Budget)->Result<T>)->Result<T>{
    let length=resource.size;
    if length==0||length>64<<20{return Err("E_LIMIT: representation source extent".into());}
    let grant=resource.grant.clone();
    // The operation-local signed span plan, when present, is already
    // reserved from this same grant before splitting read/numeric memory.
    let available=grant.memory();
    let read_memory=(available/3).max((available/2).min(128<<10));
    let numeric_memory=available-read_memory;
    let block=usize::try_from((read_memory/8).min(128<<10))?;
    if block==0||read_memory<16<<10{return Err("E_RESOURCE_EXHAUSTED: bounded GIF source range".into());}
    let work=grant.work_remaining();let numeric_work=work/2;
    let io=grant.work_cap(work-numeric_work)?;
    let memory=grant.cap(read_memory)?;
    let cached=grant.hold(u64::try_from(block)?.checked_add(4096).ok_or("E_LIMIT: GIF source cache")?)?;
    let mut source=GifOriginal{resource,length:usize::try_from(length)?,block,first:0,bytes:Vec::new()};
    let mut numeric=crate::owned_inference::Budget::new(numeric_memory,numeric_work);
    let result=decode(&mut source,&mut numeric);
    drop(source);drop(cached);drop(memory);drop(io);
    grant.charge(numeric.work)?;result
}

pub(super) fn image(s:&NativeSession,value:&Value,time_ms:u64,c:&AtomicBool)->Result<image::RgbaImage>{
    image_bounded(s,value,time_ms,c,s.available_memory()?,s.host_limits.work)
}
pub(super) fn image_bounded(s:&NativeSession,value:&Value,time_ms:u64,c:&AtomicBool,maximum_memory:u64,maximum_work:u64)->Result<image::RgbaImage>{
    let grant=Grant::new(s,maximum_memory,maximum_work,c)?;image_in(&grant,value,time_ms,c)
}
pub(super) fn image_granted(grant:&Grant<'_>,value:&Value,time_ms:u64,c:&AtomicBool)->Result<image::RgbaImage>{image_in(grant,value,time_ms,c)}
pub(super) fn authenticated_static_jpeg(grant:&Grant<'_>,value:&Value,c:&AtomicBool)->Result<Option<(Vec<u8>,String)>>{
    // Do not rebind composed illustrations, signed temporal samples, image
    // stacks or format-routing aliases. Their authority includes more than
    // the single ordinary JPEG resource this proof can reopen.
    if value["mime"]!="image/jpeg"||is_ugoira(value)||value["frames"].is_array()||
        value["codec"]=="vp8"||value["media"]["codec"]=="vp8"||value["format"]=="mov"{
        return Ok(None);
    }
    let Some(id)=value["resource"].as_str().filter(|id|id.len()<=4096)else{return Ok(None);};
    let info=grant.info(id)?;
    let Some(size)=info["size"].as_u64().filter(|n|(3..=4<<20).contains(n))else{return Ok(None);};
    if info["mime"]!="image/jpeg"{return Ok(None);}
    drop(info);
    let raw=grant.all(id,usize::try_from(size)?,c)?;
    if !raw.starts_with(&[0xff,0xd8,0xff]){return Ok(None);}
    grant.charge(u64::try_from(raw.len())?.div_ceil(16)+1)?;
    check(c)?;
    use sha2::Digest as _;
    let sha=format!("{:x}",sha2::Sha256::digest(&raw));
    Ok(Some((raw,sha)))
}
pub(super) fn decode_authenticated_static_jpeg(grant:&Grant<'_>,raw:&Vec<u8>,c:&AtomicBool)->Result<image::RgbaImage>{
    let _hold=grant.hold(u64::try_from(raw.capacity())?.checked_add(128).ok_or("E_LIMIT: authenticated JPEG reopen retention")?)?;
    decode_still_granted(grant,raw,c)
}
fn native_illustration(grant:&Grant<'_>,value:&Value,c:&AtomicBool)->Result<image::RgbaImage>{
    let work=grant.work_remaining()/2;let read_work=grant.work_remaining()-work;let io=grant.work_cap(read_work)?;
    let mut used=0;
    let result=rasterize_illustration_observed(value,None,&|id,limit,c|grant.scoped_all(id,limit,c),c,grant.memory(),work,&mut used);
    drop(io);grant.with_budget(|budget|budget.record_observed(used,0,true))?;
    let(image,_)=result?;check(c)?;Ok(image)
}
fn image_in(grant:&Grant<'_>,value:&Value,time_ms:u64,c:&AtomicBool)->Result<image::RgbaImage>{
    check(c)?;
    if resource_id(value).is_err()&&(value["paths"].is_array()||value["regions"].is_array()||value["layers"].is_array()){
        return native_illustration(grant,value,c);
    }
    if is_ugoira(value){return ugoira(grant,value,time_ms,c);}
    // A native temporal sequence keeps each independently authored frame and
    // its actual rational duration. No mesh reconstruction is introduced.
    if let Some(frames)=value["frames"].as_array(){
        if frames.is_empty()||frames.len()>100_000{return Err("E_LIMIT: native animation frame count".into());}
        grant.charge(frames.len()as u64*2)?;let mut total=0u64;
        for frame in frames{
            let duration=frame["durationMs"].as_u64().filter(|n|*n>0).ok_or("E_TYPE: native animation duration")?;
            total=total.checked_add(duration).ok_or("E_LIMIT: animation duration")?;
        }
        let time=time_ms;
        let mut remaining=if value["loop"]==false{time.min(total-1)}else{time%total};
        for frame in frames{let duration=frame["durationMs"].as_u64().ok_or("E_TYPE: native animation duration")?;
            if remaining<duration{return still(grant,frame,c);}
            remaining-=duration;
        }
        return Err("E_INTEGRITY: native animation timeline".into());
    }
    if value["codec"]=="vp8"||value["media"]["codec"]=="vp8"{
        return video(grant,if value["codec"]=="vp8"{value}else{&value["media"]},time_ms,c);
    }
    let id=resource_id(value)?;
    if value["mime"]=="video/quicktime"||value["format"]=="mov"{
        return movie_in(grant,id,&value["track"],Some(time_ms),c)?.1.ok_or_else(||"E_INVARIANT: actual selected native MOV raster".into());
    }
    let source=Resource::with_grant(grant,id)?;let length=source.size;
    if length>=6&&matches!(source.read_range(0,6)?.as_slice(),b"GIF87a"|b"GIF89a"){
        return gif_range_view(source,|source,decode|crate::owned_video::gif_preview_range(source,time_ms,decode,c));
    }
    if let Some(timeline)=png_timeline_read(source,length,grant.memory(),c,&|work|grant.charge(work))?{
        let _timeline=grant.hold(timeline.memory()?)?;
        let _reader=grant.hold(64<<10)?;
        return apng_read(BufReader::with_capacity(32<<10,Resource::with_grant(grant,id)?),&timeline,
            time_ms,c,grant.memory(),&|work|grant.charge(work));
    }
    still_resource(grant,id,length,c)
}
fn still(grant:&Grant<'_>,value:&Value,c:&AtomicBool)->Result<image::RgbaImage>{
    if resource_id(value).is_err()&&(value["paths"].is_array()||value["regions"].is_array()||value["layers"].is_array()){
        return native_illustration(grant,value,c);
    }
    let id=resource_id(value)?;let length=Resource::with_grant(grant,id)?.size;
    still_resource(grant,id,length,c)
}
fn still_resource(grant:&Grant<'_>,id:&str,length:u64,c:&AtomicBool)->Result<image::RgbaImage>{
    const MAX_SOURCE:u64=64<<20;
    check(c)?;
    if length==0||length>MAX_SOURCE{return Err("E_LIMIT: representation source extent".into());}
    let prefix=grant.read(id,0,length.min(33))?;
    if u64::try_from(prefix.len())?!=length.min(33){return Err("E_INTEGRITY: exact still source prefix".into());}
    let extent=match image::guess_format(&prefix)?{
        image::ImageFormat::Png=>png_still_extent(&prefix)?,
        image::ImageFormat::Jpeg=>{
            drop(prefix);
            if let Some(image)=decode_jpeg_granted_range(grant,id,length,c)?{return Ok(image);}
            // Preserve the existing tolerant reader for inputs whose
            // marker geometry/scan framing cannot prove the live route.
            let raw=grant.all(id,usize::try_from(MAX_SOURCE)?,c)?;
            let _held=grant.hold(u64::try_from(raw.capacity())?.checked_add(64).ok_or("E_LIMIT: native JPEG input buffer")?)?;
            return decode_owned_still_jpeg(raw,c,grant.memory(),&|work|grant.charge(work));
        }
        _=>return Err("E_CAPABILITY: native image decoder format".into()),
    };
    drop(prefix);
    grant.charge(length.checked_mul(8).and_then(|n|n.checked_add(64)).ok_or("E_LIMIT: still image header work")?)?;
    let pixels=u64::from(extent.0).checked_mul(u64::from(extent.1)).filter(|n|*n>0&&*n<=67_108_864)
        .ok_or("E_LIMIT: native image dimensions")?;
    let converted=pixels.checked_mul(4).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: image conversion memory")?;
    let minimum=pixels.checked_mul(8).ok_or("E_LIMIT: PNG decoder working memory")?;
    let room=grant.memory().checked_sub(converted).and_then(|n|n.checked_sub(minimum))
        .filter(|n|*n>=16<<10).ok_or("E_RESOURCE_EXHAUSTED: PNG decoder and verified ranges")?;
    // The full opaque decoder, output conversion, retained buffered range and
    // the package's independent verification/allocation must fit concurrently.
    let block=(room/16).clamp(1024,4<<20).min(length);
    let buffered=block.checked_add(8192).ok_or("E_LIMIT: PNG buffered range workspace")?;
    let read_workspace=(room-buffered)/2;
    let decode=minimum+(room-buffered-read_workspace);
    let work=pixels.checked_mul(256).and_then(|n|n.checked_add(length.checked_mul(4)?))
        .ok_or("E_LIMIT: bounded image decode work")?;
    grant.charge(work)?;
    let source=Resource::with_grant(grant,id)?;
    if source.size!=length{return Err("E_INTEGRITY: still source extent changed".into());}
    let _hold=grant.hold(buffered+converted+decode)?;
    let mut reader=BufReader::with_capacity(usize::try_from(block)?,CompleteVerifiedInput::new(source,length));
    let image=decode_png_still_read(&mut reader,extent,decode,c)?;
    reader.into_inner().finish()?;
    check(c)?;Ok(image)
}
fn png_still_extent(header:&[u8])->Result<(u32,u32)>{
    if header.len()!=33||&header[..8]!=b"\x89PNG\r\n\x1a\n"||&header[8..16]!=b"\0\0\0\x0dIHDR"{
        return Err("E_ENCODING: exact PNG still header".into());
    }
    // The independent codec validates the header CRC, legal PNG fields,
    // a second dimension binding and the actual produced sample extent.
    Ok((u32::from_be_bytes(header[16..20].try_into()?),u32::from_be_bytes(header[20..24].try_into()?)))
}
fn decode_png_still_read(mut source:impl io::BufRead+Seek,extent:(u32,u32),decode:u64,c:&AtomicBool)->Result<image::RgbaImage>{
    let mut limits=image::Limits::default();limits.max_alloc=Some(decode);
    limits.max_image_width=Some(extent.0);limits.max_image_height=Some(extent.1);
    check(c)?;
    let mut decoder=image::ImageReader::with_format(&mut source,image::ImageFormat::Png);decoder.limits(limits);
    let image=decoder.decode()?.into_rgba8();
    if image.dimensions()!=extent{return Err("E_INTEGRITY: decoded image extent".into());}
    // Reading the raster can finish before the original's final package
    // blocks. Reproduce the old exact resource authentication, including
    // such trailing bytes, without retaining them or changing PNG semantics.
    io::copy(&mut source,&mut io::sink())?;
    check(c)?;Ok(image)
}
/// The pinned image JPEG constructor takes all compressed bytes through
/// read_to_end. Hand its empty Vec ownership of the already verified buffer;
/// do not read into a second allocation or clone the allocation to probe it.
/// This remains a bounded complete-source codec, not a streaming JPEG codec.
struct OwnedJpegIntake(Option<Vec<u8>>);
fn jpeg_intake_mode()->io::Error{io::Error::other("E_INTEGRITY: pinned JPEG decoder requires single owned source intake")}
impl Read for OwnedJpegIntake{
    fn read(&mut self,_:&mut[u8])->io::Result<usize>{Err(jpeg_intake_mode())}
    fn read_to_end(&mut self,dst:&mut Vec<u8>)->io::Result<usize>{
        if dst.capacity()!=0{return Err(jpeg_intake_mode());}
        *dst=self.0.take().ok_or_else(jpeg_intake_mode)?;Ok(dst.len())
    }
}
impl io::BufRead for OwnedJpegIntake{
    fn fill_buf(&mut self)->io::Result<&[u8]>{Err(jpeg_intake_mode())}
    fn consume(&mut self,_:usize){}
}
impl Seek for OwnedJpegIntake{
    fn seek(&mut self,_:SeekFrom)->io::Result<u64>{Err(jpeg_intake_mode())}
}
/// Bound the already-pinned zune JPEG initial header's retained allocations
/// without interpreting the image or charging ordinary entropy as metadata.
/// The residue covers the same small fixed tables/structures as the prior
/// still decode workspace. Known APP paths only duplicate bounded physical
/// payload, never a declared Extended XMP size without those actual bytes.
/// Noncanonical marker synchronization stays the codec's decision but gets
/// conservative admission, not an incorrectly trusted partial header proof.
#[derive(Clone,Copy)]
struct JpegRasterPlan{extent:(u32,u32),samples:[u8;4],components:usize,progressive:bool,first_scan:usize,framed_scans:bool}
impl JpegRasterPlan{
    fn row_scratch(self)->Result<u64>{
        let mut max_h=1u64;let mut max_v=1u64;
        for &sample in &self.samples[..self.components]{max_h=max_h.max(u64::from(sample>>4));max_v=max_v.max(u64::from(sample&15));}
        let width=u64::from(self.extent.0);
        let mut running_h=1u64;let mut largest=0u64;let mut terms=0u64;
        for &sample in &self.samples[..self.components]{
            let h=u64::from(sample>>4);let v=u64::from(sample&15);
            running_h=running_h.max(h);
            let mut stride=width.div_ceil(running_h*8)*h*8;
            if self.components==1{stride=stride.max(width.div_ceil(8)*8);}
            largest=largest.max(stride);
            let ratio=(max_h/h)*(max_v/v);
            // Raw MCU row, two neighboring rows, first upsampled row,
            // destination including pinned doubled-row correction, and the
            // H-only destination growth (old and new allocation together).
            let units=stride*(8*v+2*v+v*ratio+16*ratio)+
                if max_h/h==2&&max_v/v==1{stride*8*v*4}else{0};
            terms=terms.checked_add(units).ok_or("E_LIMIT: JPEG raster MCU rows")?;
        }
        // Baseline can have both its initial and finishing row scratch live.
        terms.checked_add(largest*16).and_then(|n|n.checked_mul(2))
            .ok_or_else(||"E_LIMIT: JPEG raster row workspace".into())
    }
    fn coefficient_bytes(plan:Option<Self>,extent:(u32,u32))->Result<u64>{
        let(w,h)=(u64::from(extent.0),u64::from(extent.1));
        if let Some(plan)=plan{
            if plan.extent!=extent{return Err("E_INTEGRITY: JPEG framed geometry differs from decoder".into());}
            if !plan.progressive&&plan.first_scan==plan.components{return Ok(0);}
            let mut max_h=1;let mut max_v=1;let mut blocks=0u64;
            for sample in &plan.samples[..plan.components]{
                let horizontal=u64::from(sample>>4);let vertical=u64::from(sample&15);
                max_h=max_h.max(horizontal);max_v=max_v.max(vertical);blocks+=horizontal*vertical;
            }
            // Both the progressive path and split baseline scans retain i16
            // coefficient planes by padded MCU axes. The grayscale path can
            // reset to an independently padded 8x8 grid, so include that case.
            let sampled=w.div_ceil(8*max_h)*h.div_ceil(8*max_v)*blocks;
            let grid=if plan.components==1{sampled.max(w.div_ceil(8)*h.div_ceil(8))}else{sampled};
            return grid.checked_mul(64*2).ok_or_else(||"E_LIMIT: JPEG coefficient planes".into());
        }
        // Keep permissive/noncanonical input with the pinned codec. Only the
        // memory proof becomes conservative. Components are at most four;
        // every sampling factor is limited to 4, including a 24-wide axis.
        let pad=|axis:u64|[8u64,16,24,32].into_iter().map(|n|axis.div_ceil(n)*n).max().unwrap_or(axis);
        pad(w).checked_mul(pad(h)).and_then(|n|n.checked_mul(4*2))
            .ok_or_else(||"E_LIMIT: JPEG conservative coefficient planes".into())
    }
}
/// All marker admission is over a position-bounded original, not over a
/// requirement to retain that original. The caller grants the only cache.
/// Marker header/body probes use fixed arrays; unrelated body bytes may be
/// skipped and are still subject to the codec's full-original authority.
struct JpegOriginalProbe<'a,S>{source:&'a mut S,cache:&'a mut[u8],first:usize,valid:usize}
impl<S:crate::owned_video::ImageByteSource> JpegOriginalProbe<'_,S>{
    fn length(&self)->usize{self.source.len()}
    fn cache_at(&mut self,at:usize)->Result<()>{
        if self.valid!=0&&at>=self.first&&at-self.first<self.valid{return Ok(());}
        if at>=self.length(){return Err("E_RANGE: JPEG original marker offset".into());}
        let width=self.cache.len();
        if width==0{return Err("E_RESOURCE_EXHAUSTED: JPEG original marker cache".into());}
        let first=at/width*width;
        let size=(self.length()-first).min(width);
        self.source.read_at(first,&mut self.cache[..size])?;
        self.first=first;self.valid=size;Ok(())
    }
    fn byte(&mut self,at:usize)->Result<Option<u8>>{
        if at>=self.length(){return Ok(None);}
        self.cache_at(at)?;Ok(Some(self.cache[at-self.first]))
    }
    fn exact(&mut self,mut at:usize,mut out:&mut[u8])->Result<()>{
        if at.checked_add(out.len()).is_none_or(|end|end>self.length()){
            return Err("E_RANGE: bounded JPEG original marker payload".into());
        }
        while !out.is_empty(){
            self.cache_at(at)?;
            let offset=at-self.first;let n=(self.valid-offset).min(out.len());
            out[..n].copy_from_slice(&self.cache[offset..offset+n]);at+=n;out=&mut out[n..];
        }
        Ok(())
    }
    fn next_ff(&mut self,mut at:usize,c:&AtomicBool)->Result<Option<usize>>{
        while at<self.length(){
            check(c)?;self.cache_at(at)?;
            let offset=at-self.first;let finish=self.valid.min(offset.saturating_add(8192));
            if let Some(ff)=self.cache[offset..finish].iter().position(|byte|*byte==0xff){return Ok(Some(at+ff));}
            at+=finish-offset;
        }
        Ok(None)
    }
}
#[derive(Clone,Copy,Default)]
struct JpegMetadataAdmission{retained:u64,largest:u64,records:u64}
impl JpegMetadataAdmission{
    fn observe(&mut self,kind:u8,body_length:usize,prefix_bytes:&[u8])->Result<()>{
        const NAMESPACE:&[u8]=b"http://ns.adobe.com/xap/1.0/\0";
        const EXTENDED:&[u8]=b"http://ns.adobe.com/xmp/extension/\0";
        const HDR:&[u8]=b"urn:iso:std:iso:ts:21496:-1\0";
        let has=|prefix:&[u8]|body_length>prefix.len()&&prefix_bytes.starts_with(prefix);
        let counts=match kind{
            0xe1=>has(b"Exif\0\0")||has(NAMESPACE)||has(EXTENDED),
            0xe2=>(body_length>14&&prefix_bytes.starts_with(b"ICC_PROFILE\0"))||has(HDR)||has(b"MPF\0"),
            0xed=>has(b"Photoshop 3.0\0"),
            _=>false,
        };
        if counts{
            let bytes=u64::try_from(body_length)?;
            self.retained=self.retained.checked_add(bytes).ok_or("E_LIMIT: JPEG retained metadata")?;
            self.largest=self.largest.max(bytes);
            self.records=self.records.checked_add(1).ok_or("E_LIMIT: JPEG retained metadata records")?;
        }
        Ok(())
    }
    fn memory(self,components:u64)->Result<u64>{
        // Cover retained tags and assembled XMP, geometric peek scratch,
        // and record Vec reallocation and sort workspace.
        self.retained.checked_mul(2).and_then(|n|n.checked_add(self.largest.checked_mul(3)?))
            .and_then(|n|n.checked_add(self.records.checked_mul(256)?))
            .and_then(|n|n.checked_add(components.saturating_sub(4).checked_mul(1024)?))
            .and_then(|n|n.checked_add(65_536)).ok_or_else(||"E_LIMIT: JPEG metadata memory".into())
    }
    fn observe_marker(&mut self,source:&mut JpegOriginalProbe<'_,impl crate::owned_video::ImageByteSource>,
        kind:u8,body:usize,body_length:usize)->Result<()>{
        if !matches!(kind,0xe1|0xe2|0xed){return Ok(());}
        let mut prefix=[0u8;48];let used=body_length.min(prefix.len());
        source.exact(body,&mut prefix[..used])?;
        self.observe(kind,body_length,&prefix[..used])
    }
    fn through_scans(mut self,source:&mut JpegOriginalProbe<'_,impl crate::owned_video::ImageByteSource>,
        mut at:usize,c:&AtomicBool)->Result<Option<Self>>{
        let mut in_entropy=true;
        while let Some(ff)=source.next_ff(at,c)?{
            check(c)?;
            // The pinned refill and get_marker paths share FF00 stuffing,
            // FF fill, and standalone in-entropy restart syntax.
            at=ff+1;
            while source.byte(at)?==Some(0xff){at+=1;if at%8192==0{check(c)?;}}
            let Some(kind)=source.byte(at)? else{return Ok(None)};
            at+=1;
            if kind==0{continue;}
            if matches!(kind,0xd0..=0xd7){
                // Between setup markers the permissive sequential decoder
                // can read an unexpected restart as a length-bearing item,
                // unlike the standalone in-entropy restart.
                if !in_entropy{return Ok(None);}
                continue;
            }
            if kind==0xd9{return Ok(Some(self));}
            if matches!(kind,1|0xd8){return Ok(None);}
            if at.checked_add(2).is_none_or(|end|end>source.length()){return Ok(None);}
            let mut two=[0u8;2];source.exact(at,&mut two)?;
            let length=usize::from(u16::from_be_bytes(two));
            let Some(end)=at.checked_add(length).filter(|end|length>=2&&*end<=source.length())else{return Ok(None)};
            // This exact malformed APP0 length causes the pinned parser to
            // resume a byte beyond the nominal body; use conservative
            // coverage for the entire source, not a partial roster.
            if kind==0xe0&&length==6{return Ok(None);}
            if kind==0xda{
                if length<3{return Ok(None);}
                let Some(count)=source.byte(at+2)? else{return Ok(None)};
                if !(1..=4).contains(&count)||length!=6+2*usize::from(count){return Ok(None);}
            }
            self.observe_marker(source,kind,at+2,length-2)?;
            in_entropy=kind==0xda;
            at=end;
        }
        // Pinned non-strict decode can expose a partial raster on truncation.
        // Leave that decision to the codec, but conservatively admit memory.
        Ok(None)
    }
}
#[cfg(test)]
fn jpeg_owned_header_memory(raw:&[u8],c:&AtomicBool)->Result<u64>{Ok(jpeg_owned_header_admission(raw,c)?.0)}
fn jpeg_owned_header_admission(raw:&[u8],c:&AtomicBool)->Result<(u64,u64,Option<JpegRasterPlan>)>{
    let mut source=crate::owned_video::SliceSource(raw);let mut scratch=[0u8;8192];
    jpeg_original_admission(&mut source,&mut scratch,true,c)
}
fn jpeg_original_admission(source:&mut impl crate::owned_video::ImageByteSource,cache:&mut[u8],
    scan_late:bool,c:&AtomicBool)->Result<(u64,u64,Option<JpegRasterPlan>)>{
    const FIXED:u64=65_536;
    let len=u64::try_from(source.len())?;
    let mut source=JpegOriginalProbe{source,cache,first:0,valid:0};
    let worst=||->Result<u64>{
        // Every appended ICC/XMP/HDR record needs at least 19 original
        // bytes. Also cover a failed 16-bit peek and up to 255 SOF slots.
        let records=len/19+1;
        len.checked_mul(2).and_then(|n|n.checked_add(records.checked_mul(256)?))
            .and_then(|n|n.checked_add(FIXED+3*65_535+255*1024))
            .ok_or_else(||"E_LIMIT: conservative JPEG metadata memory".into())
    };
    let conservative=||->Result<(u64,u64,Option<JpegRasterPlan>)>{let bytes=worst()?;Ok((bytes,bytes,None))};
    if source.byte(0)?!=Some(0xff)||source.byte(1)?!=Some(0xd8){return conservative();}
    let mut at=2usize;
    let mut metadata=JpegMetadataAdmission::default();
    let mut components=0u64;
    let mut raster=None;
    let mut seen_sof=false;
    let mut multiple_sof=false;
    while at<source.length(){
        check(c)?;
        if source.byte(at)?!=Some(0xff){return conservative();}
        while source.byte(at)?==Some(0xff){at+=1;if at%8192==0{check(c)?;}}
        let Some(kind)=source.byte(at)? else{return conservative()};
        at+=1;
        if matches!(kind,0|1|0xd0..=0xd9){return conservative();}
        if at.checked_add(2).is_none_or(|end|end>source.length()){return conservative();}
        let mut two=[0u8;2];source.exact(at,&mut two)?;
        let length=usize::from(u16::from_be_bytes(two));
        let Some(end)=at.checked_add(length).filter(|end|length>=2&&*end<=source.length())else{return conservative()};
        // The pinned APP0 implementation's five-byte peek/skip can advance
        // differently on this undersized header, so don't assume alignment.
        if kind==0xe0&&length==6{return conservative();}
        let body_length=length-2;
        metadata.observe_marker(&mut source,kind,at+2,body_length)?;
        if matches!(kind,0xc0..=0xc2){
            if body_length<6{return conservative();}
            let count=source.byte(at+7)?.ok_or("E_INTEGRITY: JPEG framed SOF count")?;
            if body_length!=6+3*usize::from(count){return conservative();}
            components=components.max(u64::from(count));
            multiple_sof|=seen_sof;
            seen_sof=true;
            if (1..=4).contains(&count){
                let mut body=[0u8;18];source.exact(at+2,&mut body[..body_length])?;
                let mut samples=[0u8;4];
                for(index,component)in body[6..body_length].chunks_exact(3).enumerate(){samples[index]=component[1];}
                if body[0]==8&&samples[..usize::from(count)].iter().all(|sample|{
                    matches!(sample>>4,1|2|4)&&(1..=4).contains(&(sample&15))
                }){
                    let extent=(u32::from(u16::from_be_bytes([body[3],body[4]])),u32::from(u16::from_be_bytes([body[1],body[2]])));
                    raster=Some(JpegRasterPlan{extent,samples,components:usize::from(count),progressive:kind==0xc2,first_scan:0,framed_scans:false});
                }else{raster=None;}
            }else{raster=None;}
        }
        if kind==0xda{
            let first_scan=if body_length>0{source.byte(at+2)?.map(usize::from)}else{None};
            let raster=if multiple_sof{None}else{
                raster.and_then(|mut plan|{
                    let count=first_scan?;
                    if (1..=4).contains(&count)&&body_length==4+2*count{
                        plan.first_scan=count;Some(plan)
                    }else{None}
                })
            };
            let initial=metadata.memory(components)?;
            if !scan_late{return Ok((initial,initial,raster));}
            let(retained,framed_scans)=match metadata.through_scans(&mut source,end,c)?{
                Some(complete)=>(complete.memory(components)?,true),
                None=>(worst()?,false),
            };
            return Ok((initial,retained,raster.map(|mut plan|{plan.framed_scans=framed_scans;plan})));
        }
        at=end;
    }
    conservative()
}
/// One block serves marker seeks and the pinned numerical decoder. Seeks
/// within a block do not trigger decompression/authentication of it again.
struct RangedJpegRead<'a,R>{source:&'a mut CompleteVerifiedInput<R>,cache:&'a mut[u8],first:u64,valid:usize,position:u64}
impl<R:Read+Seek> RangedJpegRead<'_,R>{
    fn fill(&mut self)->io::Result<()>{
        self.source.prior_fault()?;
        if self.position>=self.source.length{return Ok(());}
        if self.valid!=0&&self.position>=self.first&&self.position-self.first<self.valid as u64{return Ok(());}
        let width=self.cache.len()as u64;
        if width==0{return Err(self.source.remember(io::Error::other("E_RESOURCE_EXHAUSTED: JPEG prepared range cache")));}
        let first=self.position/width*width;
        let size=self.source.length.saturating_sub(first).min(width)as usize;
        if self.source.seek(SeekFrom::Start(first))?!=first{
            return Err(self.source.remember(io::Error::other("E_INTEGRITY: JPEG bounded original seek")));
        }
        self.source.read_exact(&mut self.cache[..size])?;
        self.first=first;self.valid=size;Ok(())
    }
}
impl<R:Read+Seek> io::BufRead for RangedJpegRead<'_,R>{
    fn fill_buf(&mut self)->io::Result<&[u8]>{
        self.fill()?;
        if self.position>=self.source.length{return Ok(&[]);}
        Ok(&self.cache[(self.position-self.first)as usize..self.valid])
    }
    fn consume(&mut self,n:usize){
        let cached=self.first.saturating_add(self.valid as u64).saturating_sub(self.position);
        self.position=self.position.saturating_add((n as u64).min(cached));
    }
}
impl<R:Read+Seek> Read for RangedJpegRead<'_,R>{
    fn read(&mut self,out:&mut[u8])->io::Result<usize>{
        self.source.prior_fault()?;
        if out.is_empty(){return Ok(0);}
        let available=io::BufRead::fill_buf(self)?;let n=out.len().min(available.len());
        out[..n].copy_from_slice(&available[..n]);io::BufRead::consume(self,n);Ok(n)
    }
}
impl<R:Read+Seek> Seek for RangedJpegRead<'_,R>{
    fn seek(&mut self,to:SeekFrom)->io::Result<u64>{
        self.source.prior_fault()?;
        let pos=match to{SeekFrom::Start(n)=>i128::from(n),SeekFrom::Current(n)=>i128::from(self.position)+i128::from(n),
            SeekFrom::End(n)=>i128::from(self.source.length)+i128::from(n)};
        let Ok(next)=u64::try_from(pos)else{return Err(self.source.remember(io::Error::other("E_RANGE: JPEG reader seek")))};
        self.position=next;Ok(self.position)
    }
}
impl<R:Read+Seek> crate::owned_video::ImageByteSource for RangedJpegRead<'_,R>{
    fn len(&self)->usize{self.source.length as usize}
    fn read_at(&mut self,at:usize,out:&mut[u8])->Result<()>{
        if at.checked_add(out.len()).is_none_or(|end|end>self.len()){return Err("E_RANGE: JPEG original marker range".into());}
        self.seek(SeekFrom::Start(u64::try_from(at)?))?;self.read_exact(out)?;Ok(())
    }
}
fn zune_jpeg_base()->zune_core::options::DecoderOptions{
    zune_core::options::DecoderOptions::default().set_strict_mode(false).set_max_width(usize::MAX).set_max_height(usize::MAX)
}
fn zune_jpeg_target(source:zune_core::colorspace::ColorSpace)->zune_core::colorspace::ColorSpace{
    use zune_core::colorspace::ColorSpace::*;
    match source{RGB|RGBA|Luma|LumaA=>source,_=>RGB}
}
fn zune_jpeg_header(source:impl io::BufRead+Seek)->Result<((u32,u32),zune_core::colorspace::ColorSpace)>{
    let mut decoder=zune_jpeg::JpegDecoder::new_with_options(source,zune_jpeg_base());
    decoder.decode_headers().map_err(|error|format!("E_ENCODING: pinned JPEG header: {error:?}"))?;
    let(w,h)=decoder.dimensions().ok_or("E_INTEGRITY: pinned JPEG header dimensions")?;
    let color=decoder.input_colorspace().ok_or("E_INTEGRITY: pinned JPEG header color space")?;
    Ok(((u32::try_from(w)?,u32::try_from(h)?),zune_jpeg_target(color)))
}
struct ZuneJpegRaster<R>{source:R,extent:(u32,u32),target:zune_core::colorspace::ColorSpace}
impl<R:io::BufRead+Seek> image::ImageDecoder for ZuneJpegRaster<R>{
    fn dimensions(&self)->(u32,u32){self.extent}
    fn color_type(&self)->image::ColorType{
        use zune_core::colorspace::ColorSpace::*;
        match self.target{RGBA=>image::ColorType::Rgba8,Luma=>image::ColorType::L8,LumaA=>image::ColorType::La8,_=>image::ColorType::Rgb8}
    }
    fn read_image(self,out:&mut[u8])->image::ImageResult<()>{
        let error=|message:&str|image::ImageError::IoError(io::Error::other(message.to_string()));
        if out.len()as u64!=self.total_bytes(){return Err(error("E_INTEGRITY: pinned JPEG native output size"));}
        let options=zune_jpeg_base().jpeg_set_out_colorspace(self.target);
        let mut decoder=zune_jpeg::JpegDecoder::new_with_options(self.source,options);
        decoder.decode_headers().map_err(|value|error(&format!("E_ENCODING: pinned JPEG raster header: {value:?}")))?;
        if decoder.dimensions()!=Some((self.extent.0 as usize,self.extent.1 as usize))||
            decoder.input_colorspace().map(zune_jpeg_target)!=Some(self.target){
            return Err(error("E_INTEGRITY: pinned JPEG raster header differs from admitted scan"));
        }
        decoder.decode_into(out).map_err(|value|error(&format!("E_ENCODING: pinned JPEG raster: {value:?}")))
    }
    fn read_image_boxed(self:Box<Self>,out:&mut[u8])->image::ImageResult<()>{(*self).read_image(out)}
}
fn decode_jpeg_granted_range(grant:&Grant<'_>,id:&str,length:u64,c:&AtomicBool)->Result<Option<image::RgbaImage>>{
    use image::ImageDecoder as _;
    check(c)?;
    let source=Resource::with_grant(grant,id)?;
    if source.size!=length{return Err("E_INTEGRITY: exact JPEG range source extent changed".into());}
    let block=(grant.memory()/16).min(4<<20).min(length);
    if block==0{return Err("E_RESOURCE_EXHAUSTED: JPEG range cache".into());}
    let _window=grant.hold(block.checked_add(8192).ok_or("E_LIMIT: JPEG range cache workspace")?)?;
    let mut cache=Vec::new();cache.try_reserve_exact(usize::try_from(block)?)?;cache.resize(usize::try_from(block)?,0);
    let mut verified=CompleteVerifiedInput::new(source,length);
    let mut input=RangedJpegRead{source:&mut verified,cache:&mut cache,first:0,valid:0,position:0};
    grant.charge(length.checked_mul(8).and_then(|n|n.checked_add(64)).ok_or("E_LIMIT: JPEG bounded marker probe work")?)?;
    let plan={
        let mut scratch=[0u8;8192];
        jpeg_original_admission(&mut input,&mut scratch,true,c)?
    };
    let(initial,all_metadata,Some(plan))=plan else{return Ok(None)};
    if !plan.framed_scans{return Ok(None);}
    let extent=plan.extent;
    let count=u64::from(extent.0).checked_mul(u64::from(extent.1)).filter(|n|*n>0&&*n<=67_108_864)
        .ok_or("E_LIMIT: native image dimensions")?;
    let(out_extent,target)={
        let _header=grant.hold(initial)?;
        input.seek(SeekFrom::Start(0))?;
        let result=zune_jpeg_header(&mut input);
        input.source.prior_fault()?;result?
    };
    if extent!=out_extent{return Err("E_INTEGRITY: exact JPEG marker and native header extent".into());}
    let numeric=count.checked_mul(12).and_then(|n|n.checked_add(all_metadata))
        .and_then(|n|n.checked_add(plan.row_scratch().ok()?))
        .and_then(|n|n.checked_add(JpegRasterPlan::coefficient_bytes(Some(plan),extent).ok()?))
        .ok_or("E_LIMIT: JPEG range raster simultaneous working set")?;
    let work=count.checked_mul(256).and_then(|n|n.checked_add(length.checked_mul(4)?))
        .ok_or("E_LIMIT: bounded JPEG raster work")?;
    grant.charge(work)?;
    let rgba={
        let _numeric=grant.hold(numeric)?;
        input.seek(SeekFrom::Start(0))?;
        let decoder=ZuneJpegRaster{source:&mut input,extent,target};
        let mut limits=image::Limits::default();limits.max_alloc=Some(numeric);
        limits.reserve(decoder.total_bytes())?;
        let result=image::DynamicImage::from_decoder(decoder);
        input.source.prior_fault()?;result?.into_rgba8()
    };
    if rgba.dimensions()!=extent{return Err("E_INTEGRITY: JPEG range raster extent".into());}
    drop(input);
    let _output=grant.hold(count.checked_mul(4).ok_or("E_LIMIT: JPEG range retained output")?)?;
    verified.finish_with(&mut cache)?;
    check(c)?;Ok(Some(rgba))
}
fn decode_owned_still_jpeg(raw:Vec<u8>,c:&AtomicBool,maximum_memory:u64,
    admit:&dyn Fn(u64)->Result<()>)->Result<image::RgbaImage>{
    use image::ImageDecoder as _;
    check(c)?;
    let length=u64::try_from(raw.len())?;
    admit(length.checked_mul(8).and_then(|n|n.checked_add(64)).ok_or("E_LIMIT: still image header work")?)?;
    let(header,all_metadata,raster)=jpeg_owned_header_admission(&raw,c)?;
    if header>maximum_memory{return Err("E_RESOURCE_EXHAUSTED: JPEG initial header metadata".into());}
    let mut decoder=image::codecs::jpeg::JpegDecoder::new(OwnedJpegIntake(Some(raw)))?;
    let extent=decoder.dimensions();
    let count=u64::from(extent.0).checked_mul(u64::from(extent.1)).filter(|n|*n>0&&*n<=67_108_864)
        .ok_or("E_LIMIT: native image dimensions")?;
    let converted=count.checked_mul(4).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: image conversion memory")?;
    let coefficients=JpegRasterPlan::coefficient_bytes(raster,extent)?;
    let minimum=count.checked_mul(8).and_then(|n|n.checked_add(coefficients))
        .and_then(|n|n.checked_add(all_metadata.saturating_sub(65_536)))
        .ok_or("E_LIMIT: bounded JPEG raster, coefficient planes and scan metadata")?;
    let decode=maximum_memory.checked_sub(converted).filter(|n|*n>=minimum)
        .ok_or("E_RESOURCE_EXHAUSTED: image decoder and straight RGBA memory")?;
    let work=count.checked_mul(256).and_then(|n|n.checked_add(length.checked_mul(4)?))
        .ok_or("E_LIMIT: bounded image decode work")?;
    check(c)?;admit(work)?;
    // Exactly the ImageReader::decode path after decoder construction,
    // reusing its native header rather than creating another decoder.
    let mut limits=image::Limits::default();limits.max_alloc=Some(decode);
    limits.reserve(decoder.total_bytes())?;decoder.set_limits(limits)?;
    let image=image::DynamicImage::from_decoder(decoder)?.into_rgba8();
    check(c)?;
    if image.dimensions()!=extent{return Err("E_INTEGRITY: decoded image extent".into());}Ok(image)
}
fn decode_still_granted(grant:&Grant<'_>,raw:&[u8],c:&AtomicBool)->Result<image::RgbaImage>{
    // Format probing and dimension discovery may scan input before the main
    // image decoder runs. Admit that pass and the opaque decode separately.
    grant.charge((raw.len()as u64).checked_mul(8).and_then(|n|n.checked_add(64)).ok_or("E_LIMIT: still image header work")?)?;
    Ok(decode_still_observed(raw,c,grant.memory(),grant.work_remaining(),&|work|grant.charge(work))?.0)
}
fn decode_still(raw:&[u8],c:&AtomicBool)->Result<image::RgbaImage>{
    Ok(decode_still_bounded(raw,c,256<<20,1_000_000_000)?.0)
}
fn decode_still_bounded(raw:&[u8],c:&AtomicBool,maximum_memory:u64,maximum_work:u64)->Result<(image::RgbaImage,u64)>{
    decode_still_observed(raw,c,maximum_memory,maximum_work,&|_|Ok(()))
}
fn decode_still_observed(raw:&[u8],c:&AtomicBool,maximum_memory:u64,maximum_work:u64,
    admit:&dyn Fn(u64)->Result<()>)->Result<(image::RgbaImage,u64)>{
    check(c)?;
    let format=image::guess_format(&raw)?;
    if !matches!(format,image::ImageFormat::Png|image::ImageFormat::Jpeg){return Err("E_CAPABILITY: native image decoder format".into());}
    // Borrowed JPEG media (pixel-independent reopen, embedded illustrations
    // and sequence members) cannot transfer the caller's original. The
    // adapter's unconditionally owned copy is outside image::Limits and
    // must fit before either decoder constructor runs.
    let (maximum_memory,metadata_extra,raster)=if format==image::ImageFormat::Jpeg{
        let owned=u64::try_from(raw.len())?.checked_add(64).ok_or("E_LIMIT: JPEG adapter input copy")?;
        let available=maximum_memory.checked_sub(owned).ok_or("E_RESOURCE_EXHAUSTED: JPEG adapter input copy")?;
        let(header,all_metadata,raster)=jpeg_owned_header_admission(raw,c)?;
        if header>available{return Err("E_RESOURCE_EXHAUSTED: JPEG initial header metadata".into());}
        (available,all_metadata.saturating_sub(65_536),raster)
    }else{(maximum_memory,0,None)};
    let (width,height)=image::ImageReader::with_format(Cursor::new(raw),format).into_dimensions()?;
    let count=u64::from(width).checked_mul(u64::from(height)).filter(|n|*n>0&&*n<=67_108_864).ok_or("E_LIMIT: native image dimensions")?;
    let reserved=count.checked_mul(4).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: image conversion memory")?;
    let coefficients=if format==image::ImageFormat::Jpeg{JpegRasterPlan::coefficient_bytes(raster,(width,height))?}else{0};
    let minimum=count.checked_mul(8).and_then(|n|n.checked_add(coefficients)).and_then(|n|n.checked_add(metadata_extra))
        .ok_or("E_LIMIT: bounded image raster, coefficient planes and scan metadata")?;
    let decode=maximum_memory.checked_sub(reserved).filter(|n|*n>=minimum).ok_or("E_RESOURCE_EXHAUSTED: image decoder and straight RGBA memory")?;
    let work=count.checked_mul(256).and_then(|n|n.checked_add((raw.len()as u64).checked_mul(4)?)).filter(|n|*n<=maximum_work).ok_or("E_RESOURCE_EXHAUSTED: bounded image decode work")?;
    let mut decoder=image::ImageReader::with_format(Cursor::new(raw),format);
    let mut limits=image::Limits::default();limits.max_alloc=Some(decode);decoder.limits(limits);
    check(c)?;admit(work)?;
    let result=decoder.decode()?.into_rgba8();check(c)?;
    if result.width()!=width||result.height()!=height{return Err("E_INTEGRITY: decoded image extent".into());}Ok((result,work))
}
pub(crate) fn color(value:&Value)->Result<tiny_skia::Color>{
    if let Some(hex)=value.as_str(){let hex=hex.trim_start_matches('#');if !matches!(hex.len(),6|8){return Err("E_TYPE: native paint hex".into());}
        let mut rgba=[255u8;4];for (i,pair)in hex.as_bytes().chunks_exact(2).enumerate(){rgba[i]=u8::from_str_radix(std::str::from_utf8(pair)?,16)?;}
        return Ok(tiny_skia::Color::from_rgba8(rgba[0],rgba[1],rgba[2],rgba[3]));
    }
    let values=value.as_array().filter(|a|matches!(a.len(),3|4)).ok_or("E_TYPE: native paint color")?;
    let channels=values.iter().map(|v|v.as_f64().filter(|n|n.is_finite()&&*n>=0.&&*n<=255.).ok_or("E_RANGE: native paint channel")).collect::<std::result::Result<Vec<_>,_>>()?;
    let scale=if channels.iter().any(|v|*v>1.){255.}else{1.};
    tiny_skia::Color::from_rgba((channels[0]/scale)as f32,(channels[1]/scale)as f32,(channels[2]/scale)as f32,
        channels.get(3).map_or(1.,|a|*a/scale)as f32).ok_or_else(||"E_RANGE: native paint color".into())
}
fn native_path(value:&Value,c:&AtomicBool)->Result<tiny_skia::Path>{
    let mut path=tiny_skia::PathBuilder::new();
    let point=|v:&Value|->Result<[f32;2]>{let p:Vec<f32>=serde_json::from_value(v.clone())?;if p.len()!=2||p.iter().any(|n|!n.is_finite()||n.abs()>1e8){return Err("E_RANGE: native path point".into());}Ok([p[0],p[1]])};
    if let Some(commands)=value["commands"].as_array(){
        if commands.len()>1_000_000{return Err("E_LIMIT: path commands".into());}
        for (index,command) in commands.iter().enumerate(){if index%256==0{check(c)?;}match command["op"].as_str(){
            Some("move"|"M")=>{let p=point(&command["point"])?;path.move_to(p[0],p[1]);},
            Some("line"|"L")=>{let p=point(&command["point"])?;path.line_to(p[0],p[1]);},
            Some("quadratic"|"Q")=>{let a=point(&command["control"])?;let p=point(&command["point"])?;path.quad_to(a[0],a[1],p[0],p[1]);},
            Some("cubic"|"C")=>{let a=point(&command["control1"])?;let b=point(&command["control2"])?;let p=point(&command["point"])?;path.cubic_to(a[0],a[1],b[0],b[1],p[0],p[1]);},
            Some("close"|"Z")=>path.close(),_=>return Err("E_TYPE: native path command".into()),
        }}
    }else{
        let points=value["points"].as_array().or_else(||value["polygon"].as_array()).filter(|a|!a.is_empty()&&a.len()<=1_000_000).ok_or("E_LIMIT: native path points")?;
        for(i,v)in points.iter().enumerate(){if i%256==0{check(c)?;}let p=point(v)?;if i==0{path.move_to(p[0],p[1]);}else{path.line_to(p[0],p[1]);}}
    }
    // Point sequences and command paths are open unless the owned content
    // explicitly closes them. Filling still uses the renderer's implicit
    // contour closure, without adding an unintended closing ink segment.
    if value["closed"]==true{path.close();}
    path.finish().ok_or_else(||"E_INTEGRITY: empty native path".into())
}
fn native_opacity(value:&Value)->Result<f32>{
    match value.get("opacity"){
        None=>Ok(1.),Some(value)=>value.as_f64().filter(|n|n.is_finite()&&(0.0..=1.0).contains(n))
            .map(|n|n as f32).ok_or_else(||"E_RANGE: native element opacity".into()),
    }
}
fn native_stroke_width(value:&Value)->Result<f64>{
    let read=|field:&str|->Result<Option<f64>>{value.get(field).map(|width|width.as_f64()
        .filter(|n|n.is_finite()&&*n>=0.&&*n<=1e6).ok_or_else(||"E_RANGE: native stroke width".into())).transpose()};
    let width=read("width")?;let authored=read("strokeWidth")?;
    if let(Some(a),Some(b))=(width,authored){if a!=b{return Err("E_CONFLICT: different authored stroke widths".into());}}
    Ok(width.or(authored).unwrap_or(1.))
}
fn native_stroke_style(value:&Value)->Result<tiny_skia::Stroke>{
    let mut style=tiny_skia::Stroke::default();
    let choice=|name:&str|->Result<Option<&str>>{value.get(name).map(|value|value.as_str().ok_or_else(||"E_TYPE: native stroke style selector".into())).transpose()};
    style.line_cap=match choice("linecap")?.unwrap_or("round"){"butt"=>tiny_skia::LineCap::Butt,"square"=>tiny_skia::LineCap::Square,"round"=>tiny_skia::LineCap::Round,_=>return Err("E_CAPABILITY: native stroke cap".into())};
    style.line_join=match choice("linejoin")?.unwrap_or("round"){"miter"=>tiny_skia::LineJoin::Miter,"bevel"=>tiny_skia::LineJoin::Bevel,"round"=>tiny_skia::LineJoin::Round,_=>return Err("E_CAPABILITY: native stroke join".into())};
    style.miter_limit=match value.get("miterlimit"){None=>4.,Some(limit)=>limit.as_f64().filter(|n|n.is_finite()&&*n>=1.&&*n<=1e6).ok_or("E_RANGE: native stroke miter limit")? as f32};
    Ok(style)
}
fn outline_polygon(path:&mut tiny_skia::PathBuilder,points:&[[f64;2]])->Result<()>{
    if points.iter().flatten().any(|n|!n.is_finite()||n.abs()>f32::MAX as f64){return Err("E_NUMERIC: native stroke outline".into());}
    let area=points.iter().zip(points.iter().cycle().skip(1)).take(points.len()).map(|(a,b)|a[0]*b[1]-a[1]*b[0]).sum::<f64>();
    if area==0.{return Ok(());}
    // tiny-skia circles use clockwise contours in screen coordinates. All
    // ribbons/join wedges use that winding so overlaps form a true union.
    for offset in 0..points.len(){let index=if area>0.{offset}else{points.len()-1-offset};let p=points[index];
        if offset==0{path.move_to(p[0]as f32,p[1]as f32);}else{path.line_to(p[0]as f32,p[1]as f32);}}
    path.close();Ok(())
}
fn variable_stroke_outline(value:&Value,style:&tiny_skia::Stroke,c:&AtomicBool)->Result<Option<tiny_skia::Path>>{
    use tiny_skia::{LineCap,LineJoin,PathBuilder};
    let points=value["points"].as_array().ok_or("E_TYPE: variable width path points")?;
    let widths=value["widths"].as_array().ok_or("E_TYPE: native variable widths")?;
    if widths.len()!=points.len()||value.get("commands").is_some(){return Err("E_SHAPE: variable stroke widths belong to the explicit point sequence".into());}
    let mut rows:Vec<([f64;2],f64)>=Vec::new();rows.try_reserve_exact(points.len())?;
    for(index,(point,width))in points.iter().zip(widths).enumerate(){if index%256==0{check(c)?;}
        let p:[f64;2]=serde_json::from_value(point.clone())?;if p.iter().any(|n|!n.is_finite()||n.abs()>1e8){return Err("E_RANGE: native variable path point".into());}
        let radius=width.as_f64().filter(|n|n.is_finite()&&*n>=0.&&*n<=1e6).ok_or("E_RANGE: stroke width")?*0.5;
        if let Some((previous,old_radius))=rows.last(){if *previous==p{
            if *old_radius!=radius{return Err("E_SHAPE: a zero-length width transition requires an explicit native contour".into());}continue;
        }}rows.push((p,radius));
    }
    let closed=value["closed"]==true;
    if closed&&rows.len()>1&&rows.first().map(|row|row.0)==rows.last().map(|row|row.0){
        if rows.first().map(|row|row.1)!=rows.last().map(|row|row.1){return Err("E_SHAPE: closed stroke endpoint width differs".into());}rows.pop();
    }
    let mut path=PathBuilder::new();let n=rows.len();if n==0{return Ok(None);}
    let add=|p:[f64;2],v:[f64;2],scale:f64|[p[0]+v[0]*scale,p[1]+v[1]*scale];
    let sub=|a:[f64;2],b:[f64;2]|[a[0]-b[0],a[1]-b[1]];
    let cross=|a:[f64;2],b:[f64;2]|a[0]*b[1]-a[1]*b[0];
    let direction=|a:[f64;2],b:[f64;2]|{let delta=sub(b,a);let length=delta[0].hypot(delta[1]);[delta[0]/length,delta[1]/length]};
    let circle=|path:&mut PathBuilder,p:[f64;2],radius:f64|{if let Some(circle)=PathBuilder::from_circle(p[0]as f32,p[1]as f32,radius as f32){path.push_path(&circle);}};
    if n==1{
        let(p,r)=rows[0];match style.line_cap{LineCap::Round=>circle(&mut path,p,r),LineCap::Square=>outline_polygon(&mut path,&[[p[0]-r,p[1]-r],[p[0]+r,p[1]-r],[p[0]+r,p[1]+r],[p[0]-r,p[1]+r]])?,LineCap::Butt=>{}}
        return Ok(path.finish());
    }
    for index in 0..n-1+usize::from(closed){if index%256==0{check(c)?;}let next=(index+1)%n;let(a,wa)=rows[index];let(b,wb)=rows[next];
        let d=direction(a,b);let normal=[-d[1],d[0]];
        outline_polygon(&mut path,&[add(a,normal,wa),add(a,normal,-wa),add(b,normal,-wb),add(b,normal,wb)])?;
    }
    for index in 0..n{if index%256==0{check(c)?;}let(p,radius)=rows[index];if radius==0.{continue;}
        if !closed&&(index==0||index==n-1){
            match style.line_cap{
                LineCap::Round=>circle(&mut path,p,radius),LineCap::Butt=>{},LineCap::Square=>{
                    let neighbor=if index==0{rows[1].0}else{rows[n-2].0};let away=direction(neighbor,p);let normal=[-away[1],away[0]];
                    let end=add(p,away,radius);outline_polygon(&mut path,&[add(p,normal,radius),add(p,normal,-radius),add(end,normal,-radius),add(end,normal,radius)])?;
                },
            }continue;
        }
        if matches!(style.line_join,LineJoin::Round){circle(&mut path,p,radius);continue;}
        let(previous,previous_radius)=rows[(index+n-1)%n];let(next,next_radius)=rows[(index+1)%n];
        let incoming=direction(previous,p);let outgoing=direction(p,next);let turn=cross(incoming,outgoing);if turn==0.{continue;}
        let side=if turn>0.{-1.}else{1.};let n0=[-incoming[1]*side,incoming[0]*side];let n1=[-outgoing[1]*side,outgoing[0]*side];
        let a=add(p,n0,radius);let b=add(p,n1,radius);
        if matches!(style.line_join,LineJoin::Bevel){outline_polygon(&mut path,&[p,a,b])?;continue;}
        // Intersect the actual varying-width ribbon edges, rather than the
        // centreline offsets of a hypothetical constant-width stroke.
        let edge0=sub(a,add(previous,n0,previous_radius));let edge1=sub(add(next,n1,next_radius),b);let denominator=cross(edge0,edge1);
        if denominator==0.{outline_polygon(&mut path,&[p,a,b])?;continue;}
        let miter=add(a,edge0,cross(sub(b,a),edge1)/denominator);let delta=sub(miter,p);let length=delta[0].hypot(delta[1]);
        let limit=radius*f64::from(style.miter_limit);
        if length<=limit{outline_polygon(&mut path,&[p,a,miter,b])?;}
        else{outline_polygon(&mut path,&[p,a,b])?;}
    }
    Ok(path.finish())
}
fn paint_vector_element(value:&Value,region:bool,canvas:&mut tiny_skia::Pixmap,work:&mut u64,live_bytes:&mut u64,
    peak:&mut u64,maximum_memory:u64,maximum_work:u64,c:&AtomicBool)->Result<()>{
    use tiny_skia::{FillRule,Paint,Transform};
    check(c)?;
    *work=work.checked_add(1).filter(|n|*n<=maximum_work).ok_or("E_RESOURCE_EXHAUSTED: native vector work")?;
    if value["included"]==false||value["visible"]==false{return Ok(());}
    let opacity=native_opacity(value)?;if opacity==0.{return Ok(());}
    let extent=value["commands"].as_array().or_else(||value["points"].as_array()).or_else(||value["polygon"].as_array())
        .filter(|items|!items.is_empty()&&items.len()<=1_000_000).ok_or("E_LIMIT: native vector construction extent")?.len()as u64;
    let canvas_bytes=u64::from(canvas.width())*u64::from(canvas.height())*4;
    // Retain one path and, for varying widths, its single union outline.
    // One winding fill avoids accumulating the ink's alpha at ribbon joins.
    let temporary=extent.checked_mul(768).and_then(|n|n.checked_add(16<<10)).ok_or("E_LIMIT: native vector scratch extent")?;
    let before=*live_bytes;
    let element_bytes=if opacity<1.{canvas_bytes}else{0};
    *live_bytes=live_bytes.checked_add(temporary).and_then(|n|n.checked_add(element_bytes))
        .filter(|n|*n<=maximum_memory).ok_or("E_RESOURCE_EXHAUSTED: native vector working memory")?;
    *peak=(*peak).max(*live_bytes);
    *work=work.checked_add(extent.checked_mul(384).ok_or("E_LIMIT: native vector construction work")?)
        .and_then(|n|n.checked_add(canvas_bytes.checked_mul(if element_bytes>0{4}else{2})?))
        .filter(|n|*n<=maximum_work).ok_or("E_RESOURCE_EXHAUSTED: native vector paint work")?;
    let mut isolated=if element_bytes>0{Some(tiny_skia::Pixmap::new(canvas.width(),canvas.height()).ok_or("E_LIMIT: native element buffer")?)}else{None};
    let target=match isolated.as_mut(){Some(pixmap)=>pixmap,None=>&mut *canvas};
    if value.get("widths").is_some_and(|widths|!widths.is_array()){return Err("E_TYPE: actual variable stroke widths".into());}
    let variable=value["widths"].is_array();
    let fill=if region{Some(value.get("fill").or_else(||value.get("color")).ok_or("E_TYPE: native region paint")?)}else{value.get("fill")};
    let fill=fill.filter(|paint|!paint.is_null()&&paint.as_str()!=Some("none"));
    let path=if !region&&variable&&fill.is_none(){None}else{Some(native_path(value,c)?)};
    let rule=match value["fillRule"].as_str(){None|Some("nonzero"|"winding")=>FillRule::Winding,Some("evenodd")=>FillRule::EvenOdd,_=>return Err("E_TYPE: native fill rule".into())};
    if let Some(fill)=fill{let mut paint=Paint::default();paint.set_color(color(fill)?);target.fill_path(path.as_ref().ok_or("E_INVARIANT: native fill contour")?,&paint,rule,Transform::identity(),None);}
    if !region{if let Some(ink)=value.get("strokeColor").or_else(||value.get("stroke")).filter(|ink|!ink.is_null()&&ink.as_str()!=Some("none")){
        let mut paint=Paint::default();paint.set_color(color(ink)?);
        let mut style=native_stroke_style(value)?;
        if variable{
            if let Some(outline)=variable_stroke_outline(value,&style,c)?{target.fill_path(&outline,&paint,FillRule::Winding,Transform::identity(),None);}
        }else{
            let width=native_stroke_width(value)?;
            if width>0.{style.width=width as f32;
                target.stroke_path(path.as_ref().ok_or("E_INVARIANT: native stroke contour")?,&paint,&style,Transform::identity(),None);}
        }
    }}
    if let Some(isolated)=isolated{let mut paint=tiny_skia::PixmapPaint::default();paint.opacity=opacity;
        canvas.draw_pixmap(0,0,isolated.as_ref(),&paint,Transform::identity(),None);}
    *live_bytes=before;Ok(())
}
pub(super) fn rasterize_illustration(value:&Value,extent:Option<[u32;2]>,resolve:&dyn Fn(&str,usize,&AtomicBool)->Result<Vec<u8>>,c:&AtomicBool)->Result<image::RgbaImage>{
    Ok(rasterize_illustration_bounded(value,extent,resolve,c,512<<20,4_000_000_000)?.0)
}
pub(super) fn rasterize_illustration_bounded(value:&Value,extent:Option<[u32;2]>,resolve:&dyn Fn(&str,usize,&AtomicBool)->Result<Vec<u8>>,c:&AtomicBool,
    maximum_memory:u64,maximum_work:u64)->Result<(image::RgbaImage,u64,u64)>{
    let mut work=0;
    let(image,peak)=rasterize_illustration_observed(value,extent,resolve,c,maximum_memory,maximum_work,&mut work)?;
    Ok((image,work,peak))
}
pub(super) fn rasterize_illustration_observed(value:&Value,extent:Option<[u32;2]>,resolve:&dyn Fn(&str,usize,&AtomicBool)->Result<Vec<u8>>,
    c:&AtomicBool,maximum_memory:u64,maximum_work:u64,work:&mut u64)->Result<(image::RgbaImage,u64)>{
    rasterize_illustration_mode(value,extent,resolve,c,maximum_memory,maximum_work,work,false)
}
pub(super) fn rasterize_illustration_mode(value:&Value,extent:Option<[u32;2]>,resolve:&dyn Fn(&str,usize,&AtomicBool)->Result<Vec<u8>>,
    c:&AtomicBool,maximum_memory:u64,maximum_work:u64,work:&mut u64,vector_only:bool)->Result<(image::RgbaImage,u64)>{
    check(c)?;
    let width=u32::try_from(value["width"].as_u64().or_else(||value["extent"][0].as_u64()).ok_or("E_TYPE: native image width")?)?;
    let height=u32::try_from(value["height"].as_u64().or_else(||value["extent"][1].as_u64()).ok_or("E_TYPE: native image height")?)?;
    if u64::from(width)*u64::from(height)>67_108_864{return Err("E_LIMIT: native 2D extent".into());}
    let canvas_bytes=u64::from(width)*u64::from(height)*4;
    if canvas_bytes>maximum_memory{return Err("E_RESOURCE_EXHAUSTED: native raster canvas".into());}
    let output=extent.unwrap_or([width,height]);
    let output_pixels=u64::from(output[0]).checked_mul(u64::from(output[1])).filter(|n|*n>0&&*n<=67_108_864).ok_or("E_LIMIT: native raster export extent")?;
    let mut live_bytes=canvas_bytes;let mut peak=live_bytes;
    *work=work.checked_add(canvas_bytes/4).filter(|n|*n<=maximum_work).ok_or("E_RESOURCE_EXHAUSTED: raster initialization work")?;
    let mut canvas=tiny_skia::Pixmap::new(width,height).ok_or("E_LIMIT: native 2D buffer")?;
    if let Some(background)=value.get("background").filter(|_|!vector_only){
        let background=color(background)?;
        *work=work.checked_add(canvas_bytes).filter(|n|*n<=maximum_work).ok_or("E_RESOURCE_EXHAUSTED: raster background work")?;
        canvas.fill(background);
    }
    paint_layer(resolve,value,&mut canvas,0,work,&mut live_bytes,&mut peak,maximum_memory,maximum_work,c,vector_only)?;
    let mut bytes=canvas.take();
    // tiny-skia stores premultiplied channels; media interfaces expose straight
    // alpha so independent encoded exports and the host composite agree.
    for block in bytes.chunks_mut(64<<10){
        check(c)?;*work=work.checked_add(block.len()as u64).filter(|n|*n<=maximum_work)
            .ok_or("E_RESOURCE_EXHAUSTED: straight alpha conversion work")?;
        for pixel in block.chunks_exact_mut(4){let alpha=u32::from(pixel[3]);if alpha>0{for k in 0..3{pixel[k]=(u32::from(pixel[k])*255/alpha).min(255)as u8;}}}
    }
    let result=image::RgbaImage::from_raw(width,height,bytes).ok_or("E_INTEGRITY: native 2D buffer extent")?;
    if output==[width,height]{check(c)?;return Ok((result,peak));}
    // Resampling affects only the requested independent projection. The
    // native paths, layer stack and owned source pixels stay authoritative.
    let resample=live_bytes.checked_add(output_pixels*12).filter(|n|*n<=maximum_memory).ok_or("E_RESOURCE_EXHAUSTED: native raster resampling memory")?;peak=peak.max(resample);
    check(c)?;*work=work.checked_add(output_pixels.checked_mul(144).ok_or("E_LIMIT: resampling extent")?).filter(|n|*n<=maximum_work).ok_or("E_RESOURCE_EXHAUSTED: raster resampling work")?;
    let result=image::imageops::resize(&result,output[0],output[1],image::imageops::FilterType::Lanczos3);check(c)?;Ok((result,peak))
}
/// Read an immutable embedded original, not an arbitrary resource reference.
pub(super) fn registered_bitmap(value:&Value,maximum:u64,work:&mut u64,maximum_work:u64,c:&AtomicBool)->Result<(Vec<u8>,[u32;2])>{
    use sha2::{Digest,Sha256};
    let fields=value.as_object().ok_or("E_TYPE: registered original plate bitmap")?;
    if fields.len()!=6||value["schema"]!="asterion.registered-original-plate-png/1"||value["mime"]!="image/png"{
        return Err("E_TYPE: exact registered original plate PNG record".into());
    }
    let width=u32::try_from(value["width"].as_u64().ok_or("E_TYPE: original PNG width")?)?;
    let height=u32::try_from(value["height"].as_u64().ok_or("E_TYPE: original PNG height")?)?;
    if width==0||height==0||u64::from(width)*u64::from(height)>67_108_864{
        return Err("E_LIMIT: admitted registered original plate PNG extent".into());
    }
    let expected=value["sha256"].as_str().filter(|s|s.len()==64&&s.as_bytes().iter().all(|b|b.is_ascii_digit()||matches!(*b,b'a'..=b'f')))
        .ok_or("E_TYPE: registered original PNG lowercase SHA-256")?;
    let bytes=value["bytes"].as_array().filter(|a|a.len()>=24&&(a.len()as u64)<=maximum.min(64<<20))
        .ok_or("E_RESOURCE_EXHAUSTED: exact bounded registered original PNG bytes")?;
    let mut raw=Vec::new();raw.try_reserve_exact(bytes.len())?;
    if raw.capacity() as u64>maximum{return Err("E_RESOURCE_EXHAUSTED: retained registered original PNG bytes".into());}
    let mut digest=Sha256::new();
    for block in bytes.chunks(65536){
        check(c)?;
        *work=work.checked_add((block.len()as u64).checked_mul(4).ok_or("E_LIMIT: registered original PNG work")?)
            .filter(|n|*n<=maximum_work).ok_or("E_RESOURCE_EXHAUSTED: registered original PNG read and digest")?;
        let start=raw.len();
        for element in block{
            raw.push(u8::try_from(element.as_u64().ok_or("E_TYPE: typed original PNG byte")?)?);
        }
        digest.update(&raw[start..]);
    }
    if &raw[..16]!=b"\x89PNG\r\n\x1a\n\x00\x00\x00\x0dIHDR"||
        raw[16..20]!=width.to_be_bytes()||raw[20..24]!=height.to_be_bytes()||
        format!("{:x}",digest.finalize())!=expected{
        return Err("E_INTEGRITY: registered original PNG signature, extent or bytes changed".into());
    }
    // A material backing is a still original, never the default frame of an
    // animation or a prefix followed by another payload. Validate the entire
    // admitted wire envelope, including currently hidden registered layers.
    let mut at=8usize;
    let mut have_image_data=false;
    let mut ended=false;
    while at<raw.len(){
        check(c)?;
        let header=raw.get(at..at.checked_add(8).ok_or("E_LIMIT: original PNG chunk header")?)
            .ok_or("E_ENCODING: original PNG incomplete chunk header")?;
        let length=u32::from_be_bytes(header[..4].try_into()?) as usize;
        let kind:&[u8;4]=header[4..8].try_into()?;
        let end=at.checked_add(12).and_then(|n|n.checked_add(length)).filter(|n|*n<=raw.len())
            .ok_or("E_ENCODING: original PNG checked chunk extent")?;
        if !kind.iter().all(u8::is_ascii_alphabetic)||matches!(kind,b"acTL"|b"fcTL"|b"fdAT"){
            return Err("E_EVIDENCE: original plate raster must be a complete still PNG".into());
        }
        let mut crc=!0u32;
        for block in raw[at+4..end-4].chunks(8192){
            check(c)?;
            *work=work.checked_add((block.len()as u64).checked_mul(10).ok_or("E_LIMIT: original PNG CRC work")?)
                .filter(|n|*n<=maximum_work).ok_or("E_RESOURCE_EXHAUSTED: registered original PNG complete checksum")?;
            for byte in block{
                crc^=u32::from(*byte);
                for _ in 0..8{crc=(crc>>1)^(0xedb8_8320u32.wrapping_mul(crc&1));}
            }
        }
        if !crc!=u32::from_be_bytes(raw[end-4..end].try_into()?){
            return Err("E_INTEGRITY: registered original PNG chunk checksum changed".into());
        }
        match kind{
            b"IHDR" if at!=8=>return Err("E_ENCODING: unexpected repeated original PNG image header".into()),
            b"IDAT"=>have_image_data|=length>0,
            b"IEND"=>{
                if length!=0||!have_image_data||end!=raw.len(){
                    return Err("E_ENCODING: original PNG does not end at its exact image boundary".into());
                }
                ended=true;
            },
            _=>(),
        }
        at=end;
    }
    if !ended{return Err("E_ENCODING: original PNG lacks its complete terminal chunk".into());}
    Ok((raw,[width,height]))
}
fn paint_layer(resolve:&dyn Fn(&str,usize,&AtomicBool)->Result<Vec<u8>>,value:&Value,canvas:&mut tiny_skia::Pixmap,depth:usize,work:&mut u64,live_bytes:&mut u64,peak:&mut u64,maximum_memory:u64,maximum_work:u64,c:&AtomicBool,vector_only:bool)->Result<()>{
    use tiny_skia::Transform;
    check(c)?;if depth>32{return Err("E_LIMIT: native layer depth".into());}
    *work=work.checked_add(1).filter(|n|*n<=maximum_work).ok_or("E_LIMIT: native paint work")?;
    if value["visible"]==false||value["included"]==false{return Ok(());}
    let transform=if let Some(v)=value.get("transform"){
        let [a,b,c,d,e,f]:[f32;6]=serde_json::from_value(v.clone())?;
        if [a,b,c,d,e,f].iter().any(|v|!v.is_finite()||v.abs()>1e8){return Err("E_RANGE: layer transform".into());}Transform::from_row(a,b,c,d,e,f)
    }else{Transform::identity()};
    let alpha=native_opacity(value)?;if alpha==0.{return Ok(());}
    let blend=match value["blend"].as_str().unwrap_or("normal"){
        "normal"=>tiny_skia::BlendMode::SourceOver,"multiply"=>tiny_skia::BlendMode::Multiply,"screen"=>tiny_skia::BlendMode::Screen,
        "overlay"=>tiny_skia::BlendMode::Overlay,"darken"=>tiny_skia::BlendMode::Darken,"lighten"=>tiny_skia::BlendMode::Lighten,
        "difference"=>tiny_skia::BlendMode::Difference,_=>return Err("E_CAPABILITY: native layer blend mode".into()),
    };
    // Opacity and the affine transform apply once to the complete layer group.
    let group_bytes=u64::from(canvas.width())*u64::from(canvas.height())*4;
    *live_bytes=live_bytes.checked_add(group_bytes).filter(|n|*n<=maximum_memory).ok_or("E_LIMIT: live native layer buffers")?;*peak=(*peak).max(*live_bytes);
    *work=work.checked_add(group_bytes).filter(|n|*n<=maximum_work).ok_or("E_RESOURCE_EXHAUSTED: native layer composite work")?;
    let mut group=tiny_skia::Pixmap::new(canvas.width(),canvas.height()).ok_or("E_LIMIT: native layer buffer")?;
    let external=resource_id(value).ok();
    let embedded=value.get("registeredBitmap");
    if embedded.is_some()&&(external.is_some()||depth==0){
        return Err("E_EVIDENCE: original plate raster must be a distinct embedded layer without external alias".into());
    }
    if !vector_only&&(external.is_some()||embedded.is_some()){
        let allowance=maximum_memory.checked_sub(*live_bytes).ok_or("E_LIMIT: native layer scratch")?;
        let(raw,claimed_extent)=if let Some(original)=embedded{
            let(raw,extent)=registered_bitmap(original,allowance,work,maximum_work,c)?;
            (raw,Some(extent))
        }else{
            (resolve(external.ok_or("E_INVARIANT: actual native layer source")?,usize::try_from(allowance.min(64<<20))?,c)?,None)
        };
        if raw.capacity()as u64>allowance{return Err("E_LIMIT: native layer resource resolver extent".into());}
        check(c)?;*work=work.checked_add((raw.len()as u64).div_ceil(16)+1).filter(|n|*n<=maximum_work)
            .ok_or("E_RESOURCE_EXHAUSTED: raster source header work")?;
        let (w,h)=image::ImageReader::new(Cursor::new(&raw)).with_guessed_format()?.into_dimensions()?;
        let scratch=u64::from(w).checked_mul(u64::from(h)).and_then(|n|n.checked_mul(12)).and_then(|n|n.checked_add(raw.capacity()as u64))
            .and_then(|n|n.checked_add(32<<20)).ok_or("E_LIMIT: native layer decode scratch")?;
        *live_bytes=live_bytes.checked_add(scratch).filter(|n|*n<=maximum_memory).ok_or("E_LIMIT: native layer decode memory")?;*peak=(*peak).max(*live_bytes);
        *work=work.checked_add(u64::from(w)*u64::from(h)*16).filter(|n|*n<=maximum_work).ok_or("E_RESOURCE_EXHAUSTED: raster source work")?;
        let submitted=std::cell::Cell::new(0);
        let decoded=decode_still_observed(&raw,c,scratch.checked_sub(raw.capacity()as u64).ok_or("E_LIMIT: raster source memory")?,
            maximum_work.saturating_sub(*work),&|admitted|{submitted.set(admitted);Ok(())});
        *work=work.checked_add(submitted.get()).filter(|n|*n<=maximum_work).ok_or("E_RESOURCE_EXHAUSTED: raster decoder work")?;
        let(image,_)=decoded?;let mut rgba=image.into_raw();
        for p in rgba.chunks_exact_mut(4){let alpha=u16::from(p[3]);for k in 0..3{p[k]=(u16::from(p[k])*alpha/255)as u8;}}
        let width=value["sourceWidth"].as_u64().map(u32::try_from).transpose()?;
        // The image header remains the authority for source extent.
        if width.is_some_and(|width|width!=w)||claimed_extent.is_some_and(|extent|extent!=[w,h]){
            return Err("E_INTEGRITY: raster layer source extent".into());
        }
        let pixmap=tiny_skia::Pixmap::from_vec(rgba,tiny_skia::IntSize::from_wh(w,h).ok_or("E_LIMIT: raster layer")?).ok_or("E_INTEGRITY: raster layer channels")?;
        group.draw_pixmap(0,0,pixmap.as_ref(),&tiny_skia::PixmapPaint::default(),Transform::identity(),None);
        drop(pixmap);drop(raw);*live_bytes=live_bytes.saturating_sub(scratch);
    }
    for region in value["regions"].as_array().into_iter().flatten(){
        paint_vector_element(region,true,&mut group,work,live_bytes,peak,maximum_memory,maximum_work,c)?;
    }
    for stroke in value["paths"].as_array().into_iter().flatten(){
        paint_vector_element(stroke,false,&mut group,work,live_bytes,peak,maximum_memory,maximum_work,c)?;
    }
    if let Some(layers)=value["layers"].as_array(){if layers.len()>10000{return Err("E_LIMIT: native layer count".into());}for layer in layers{paint_layer(resolve,layer,&mut group,depth+1,work,live_bytes,peak,maximum_memory,maximum_work,c,vector_only)?;}}
    let mut paint=tiny_skia::PixmapPaint::default();paint.opacity=alpha as f32;paint.blend_mode=blend;
    canvas.draw_pixmap(0,0,group.as_ref(),&paint,transform,None);*live_bytes=live_bytes.saturating_sub(group_bytes);Ok(())
}
struct PngTimeline{delays:Vec<[u16;2]>,denominator:num_bigint::BigUint,duration:num_bigint::BigUint,plays:u32,extent:[u32;2]}
fn small(value:&num_bigint::BigUint)->Result<u64>{
    let mut digits=value.iter_u64_digits();
    let result=digits.next().unwrap_or(0);
    if digits.next().is_some(){return Err("E_LIMIT: APNG clock projection".into());}Ok(result)
}
impl PngTimeline{
    fn memory(&self)->Result<u64>{
        (self.delays.capacity()as u64).checked_mul(4).and_then(|n|n.checked_add(self.denominator.bits().div_ceil(8).checked_mul(16)?))
            .and_then(|n|n.checked_add(8192)).ok_or_else(||"E_LIMIT: actual APNG exact clock memory".into())
    }
    fn duration_ms(&self)->Result<u64>{
        small(&((&self.duration*1000u32+&self.denominator-1u32)/&self.denominator))
    }
    fn frame_at(&self,time_ms:u64,c:&AtomicBool,charge:&dyn Fn(u64)->Result<()>)->Result<usize>{
        use num_bigint::BigUint;
        let width=self.denominator.bits().div_ceil(8)+64;
        charge(width.checked_mul(32).ok_or("E_LIMIT: exact APNG clock work")?)?;
        // Represent the request and all source boundaries in comparable
        // exact integer units with denominator 1000 * self.denominator.
        let cycle=&self.duration*1000u32;
        let elapsed=BigUint::from(time_ms)*&self.denominator;
        if self.plays>0&&elapsed>=&cycle*self.plays{return Ok(self.delays.len()-1);}
        let mut time=elapsed%cycle;
        for (index,[n,d]) in self.delays.iter().copied().enumerate(){
            check(c)?;charge(width)?;
            let span=(&self.denominator/u32::from(d))*u32::from(n)*1000u32;
            if time<span{return Ok(index);}
            time-=span;
        }
        Err("E_INTEGRITY: exact APNG presentation interval not covered".into())
    }
}
#[cfg(test)]
fn png_timeline(raw:&[u8])->Result<Option<PngTimeline>>{
    png_timeline_bounded(raw,16<<20,&AtomicBool::new(false))
}
#[cfg(test)]
fn png_timeline_bounded(raw:&[u8],maximum_memory:u64,c:&AtomicBool)->Result<Option<PngTimeline>>{
    png_timeline_read(Cursor::new(raw),raw.len()as u64,maximum_memory,c,&|_|Ok(()))
}
fn png_timeline_read(mut source:impl Read+Seek,size:u64,maximum_memory:u64,c:&AtomicBool,charge:&dyn Fn(u64)->Result<()>)->Result<Option<PngTimeline>>{
    use num_bigint::BigUint;
    check(c)?;
    if size<8{return Ok(None);}
    let mut prefix=[0u8;8];source.read_exact(&mut prefix)?;
    if prefix!=*b"\x89PNG\r\n\x1a\n"{return Ok(None);}
    let mut at=8u64;let mut control=None;let mut delays=Vec::new();let mut terminated=false;let mut extent=None;
    let mut sequence=0u32;let mut active_frame=false;let mut active_frame_data=false;
    let u32be=|v:&[u8]|->Result<u32>{Ok(u32::from_be_bytes(v.try_into()?))};
    while at<size{
        check(c)?;charge(64)?;
        if at.checked_add(12).is_none_or(|end|end>size){return Err("E_ENCODING: PNG verified range header".into());}
        source.seek(SeekFrom::Start(at))?;source.read_exact(&mut prefix)?;
        let length=u64::from(u32be(&prefix[..4])?);let kind=&prefix[4..];
        let end=at.checked_add(12).and_then(|n|n.checked_add(length)).filter(|n|*n<=size).ok_or("E_ENCODING: PNG verified range extent")?;
        if kind==b"IDAT"&&control.is_none(){return Ok(None);}
        if kind==b"IDAT"&&active_frame{active_frame_data|=length>0;}
        if kind==b"fdAT"{
            if length<4||!active_frame{return Err("E_INTEGRITY: APNG frame data without matching control".into());}
            let mut observed=[0u8;4];source.read_exact(&mut observed)?;
            if u32be(&observed)?!=sequence{return Err("E_INTEGRITY: APNG actual frame-data sequence".into());}
            sequence=sequence.checked_add(1).ok_or("E_LIMIT: APNG frame-data sequence")?;
            active_frame_data|=length>4;
        }
        // Scan only control data. The media reader checks/decodes compressed
        // payloads needed for the requested composited frame, not unrelated
        // later IDAT/fdAT bytes during clock indexing.
        if matches!(kind,b"IHDR"|b"acTL"|b"fcTL"|b"IEND"){
            let fixed=match kind{b"IHDR"=>13,b"acTL"=>8,b"fcTL"=>26,_=>0};
            if length!=fixed as u64{return Err("E_ENCODING: APNG exact control extent".into());}
            let mut payload=[0u8;26];source.read_exact(&mut payload[..fixed])?;
            let mut stored=[0u8;4];source.read_exact(&mut stored)?;
            let mut crc=!0u32;
            for byte in kind.iter().chain(&payload[..fixed]){
                crc^=u32::from(*byte);for _ in 0..8{crc=(crc>>1)^(0xedb8_8320u32.wrapping_mul(crc&1));}}
            if !crc!=u32be(&stored)?{return Err("E_INTEGRITY: actual APNG control checksum".into());}
            match kind{
                b"IHDR" if at==8&&extent.is_none()=>{extent=Some([u32be(&payload[..4])?,u32be(&payload[4..8])?]);}
                b"acTL" if control.is_none()=>{
                    let frames=u32be(&payload[..4])?;let plays=u32be(&payload[4..8])?;
                    if frames==0||frames>100_000{return Err("E_LIMIT: APNG frame count".into());}
                    // Actual source delays are 16-bit. Their common exact
                    // denominator cannot need more than sixteen bits per
                    // distinct denominator and is accounted before allocation.
                    let n=u64::from(frames);
                    if n.checked_mul(4).and_then(|n|n.checked_add(u64::from(frames.min(65535))*32))
                        .and_then(|n|n.checked_add(8192)).is_none_or(|n|n>maximum_memory){
                        return Err("E_RESOURCE_EXHAUSTED: exact retained APNG clock".into());}
                    delays.try_reserve_exact(usize::try_from(frames)?)?;control=Some((frames,plays));
                }
                b"fcTL" if control.is_some_and(|(count,_)|delays.len()<count as usize)=>{
                    if u32be(&payload[..4])?!=sequence||active_frame&&!active_frame_data{
                        return Err("E_INTEGRITY: APNG exact displayed frame sequence or missing data".into());}
                    sequence=sequence.checked_add(1).ok_or("E_LIMIT: APNG frame control sequence")?;
                    let n=u16::from_be_bytes(payload[20..22].try_into()?);let d=u16::from_be_bytes(payload[22..24].try_into()?);
                    delays.push([n,if d==0{100}else{d}]);active_frame=true;active_frame_data=false;
                }
                b"IEND" if end==size=>{terminated=control.is_none()||active_frame_data;break;}
                _=>return Err("E_INTEGRITY: unexpected APNG frame control".into()),
            }
        }
        at=end;
    }
    let Some((frames,plays))=control else{return Ok(None)};
    let extent=extent.filter(|v|!v.contains(&0)).ok_or("E_INTEGRITY: actual PNG canvas")?;
    if !terminated||delays.len()!=frames as usize{return Err("E_INTEGRITY: actual APNG clock coverage".into());}
    let mut common=BigUint::from(1u8);
    let mut seen=std::collections::BTreeSet::new();
    for [_,d] in delays.iter().copied(){
        check(c)?;
        if !seen.insert(d){continue;}
        charge(common.bits().div_ceil(8)+64)?;
        let mut v=u64::from(d);let mut r=small(&(&common%u32::from(d)))?;
        while r!=0{let next=v%r;v=r;r=next;}
        common*=u32::from(d)/u32::try_from(v)?;
    }
    let mut duration=BigUint::from(0u8);
    for [n,d] in delays.iter().copied(){
        check(c)?;charge(common.bits().div_ceil(8)+64)?;
        duration+=(&common/u32::from(d))*u32::from(n);
    }
    if duration.bits()==0{return Err("E_INTEGRITY: APNG has no positive presentation interval".into());}
    let timeline=PngTimeline{delays,denominator:common,duration,plays,extent};
    if timeline.memory()?>maximum_memory{return Err("E_RESOURCE_EXHAUSTED: actual exact APNG clock".into());}
    Ok(Some(timeline))
}
#[cfg(test)]
fn apng(raw:&[u8],timeline:&PngTimeline,time_ms:u64,c:&AtomicBool)->Result<image::RgbaImage>{
    let remaining=std::cell::Cell::new(1_000_000_000u64);apng_read(Cursor::new(raw),timeline,time_ms,c,256<<20,&|work|{
        remaining.set(remaining.get().checked_sub(work).ok_or("E_RESOURCE_EXHAUSTED: APNG work")?);Ok(())})
}
fn apng_read<R:io::BufRead+Seek>(source:R,timeline:&PngTimeline,time_ms:u64,c:&AtomicBool,
    maximum_memory:u64,charge:&dyn Fn(u64)->Result<()>)->Result<image::RgbaImage>{
    check(c)?;
    let target=timeline.frame_at(time_ms,c,charge)?;
    let [width,height]=timeline.extent;
    let pixels=u64::from(width).checked_mul(u64::from(height)).filter(|n|*n>0).ok_or("E_LIMIT: APNG canvas")?;
    let held=pixels.checked_mul(16).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: APNG compositing memory")?;
    let decode=maximum_memory.checked_sub(held).filter(|n|*n>=pixels*8).ok_or("E_RESOURCE_EXHAUSTED: APNG decoder, disposal and output buffers")?;
    let mut limits=image::Limits::default();limits.max_alloc=Some(decode);
    limits.max_image_width=Some(width);limits.max_image_height=Some(height);
    let decoder=image::codecs::png::PngDecoder::with_limits(source,limits)?;
    if !decoder.is_apng()?{return Err("E_INTEGRITY: APNG decoder control disagreement".into());}
    let mut frames=decoder.apng()?.into_frames();
    for i in 0..=target{
        check(c)?;charge(pixels.checked_mul(320).ok_or("E_LIMIT: APNG frame work")?)?;
        let frame=frames.next().ok_or("E_INTEGRITY: APNG missing selected frame")??;
        if frame.buffer().dimensions()!=(width,height){return Err("E_INTEGRITY: APNG composite canvas extent".into());}
        if i==target{return Ok(frame.into_buffer());}
    }
    Err("E_INTEGRITY: APNG missing selected frame".into())
}
fn movie_in(grant:&Grant<'_>,resource:&str,track:&Value,at:Option<u64>,c:&AtomicBool)->Result<(Value,Option<image::RgbaImage>)>{
    let source=Resource::with_grant(grant,resource)?;let length=source.size;
    let maximum=grant.memory().checked_sub(grant.memory()/4).ok_or("E_RESOURCE_EXHAUSTED: movie decode workspace")?;
    let reserved=grant.hold(maximum)?;
    let mut numeric=crate::owned_inference::Budget::new(maximum,grant.work_remaining());
    let observed=crate::owned_video::movie_preview(source,length,at,track,
        usize::try_from(maximum/3)?,usize::try_from(maximum/64)?,&mut numeric,c);
    drop(reserved);
    grant.charge(numeric.work)?;
    observed
}
fn is_ugoira(value:&Value)->bool{
    if value["format"]=="ugoira"||matches!(value["mime"].as_str(),Some("application/ugoira"|"application/x-ugoira"))||
        value["frames"].as_array().is_some_and(|a|a.first().is_some_and(|f|f["file"].is_string())){
        return true;
    }
    // Ordinary E04 native_result records the primary media as a ZIP and
    // stores its format in the signed export row. An unrelated alternate
    // Ugoira export must not reinterpret a different primary resource.
    value["mime"]=="application/zip"&&resource_id(value).is_ok_and(|primary|
        value["exports"].as_array().is_some_and(|rows|rows.iter().any(|row|
            row["format"]=="ugoira"&&row["resource"].as_str()==Some(primary))))
}
fn ugoira_delay(frame:&Value)->Result<u64>{
    frame["delay"].as_u64().or_else(||frame["durationMs"].as_u64()).filter(|n|*n>0)
        .ok_or_else(||"E_TYPE: Ugoira frame delay".into())
}
fn ugoira_duration(frames:&[Value])->Result<u64>{
    frames.iter().try_fold(0u64,|sum,frame|->Result<u64>{
        sum.checked_add(ugoira_delay(frame)?).ok_or_else(||"E_LIMIT: Ugoira duration".into())
    })
}
fn ugoira_frame_at<'a>(frames:&'a [Value],time_ms:u64,loop_playback:bool)->Result<&'a Value>{
    let total=ugoira_duration(frames)?;
    if total==0{return Err("E_TYPE: Ugoira has no playback duration".into());}
    // Ugoira has no embedded loop setting. Preview follows the signed
    // presentation, with the established repeat default for imported ZIPs.
    let mut time=if loop_playback{time_ms%total}else{time_ms.min(total-1)};
    for frame in frames{
        let duration=ugoira_delay(frame)?;
        if time<duration{return Ok(frame);}
        time-=duration;
    }
    Err("E_INTEGRITY: Ugoira timing".into())
}
struct Archive<'a>{inner:zip::ZipArchive<BufReader<Resource<'a>>>,_held:MemoryScope<'a>}
fn archive<'a>(s:&'a NativeSession,id:&str,c:&'a AtomicBool)->Result<Archive<'a>>{
    archive_in(&Grant::new(s,s.available_memory()?,s.host_limits.work,c)?,id)
}
fn archive_in<'a>(grant:&Grant<'a>,id:&str)->Result<Archive<'a>>{
    check(grant.cancel)?;let resource=Resource::with_grant(grant,id)?;let size=resource.size;
    if size<22{return Err("E_ENCODING: ZIP extent".into());}
    let start=size.saturating_sub(65_557);let tail=grant.read(id,start,size)?;let tail_hold=grant.hold(tail.capacity()as u64+256)?;
    let at=(0..=tail.len()-22).rev().find(|at|tail[*at..].starts_with(b"PK\x05\x06")&&
        usize::from(u16::from_le_bytes([tail[*at+20],tail[*at+21]]))+*at+22==tail.len()).ok_or("E_ENCODING: ZIP end directory")?;
    let eocd=&tail[at..];let eocd_offset=start+at as u64;
    if eocd[4..8]!=[0;4]||eocd[8..10]!=eocd[10..12]{return Err("E_CAPABILITY: multi-disk ZIP".into());}
    let mut entries=u64::from(u16::from_le_bytes(eocd[10..12].try_into()?));
    let mut directory_bytes=u64::from(u32::from_le_bytes(eocd[12..16].try_into()?));let mut offset=u64::from(u32::from_le_bytes(eocd[16..20].try_into()?));
    let mut end=eocd_offset;
    if entries==65535||directory_bytes==u32::MAX as u64||offset==u32::MAX as u64{
        let location=eocd_offset.checked_sub(20).ok_or("E_ENCODING: ZIP64 locator")?;let locator=grant.read(id,location,eocd_offset)?;
        if locator[..8]!=[b'P',b'K',6,7,0,0,0,0]||u32::from_le_bytes(locator[16..20].try_into()?)!=1{return Err("E_CAPABILITY: ZIP64 disk layout".into());}
        let record=u64::from_le_bytes(locator[8..16].try_into()?);let bytes=grant.read(id,record,record.checked_add(56).filter(|n|*n<=location).ok_or("E_ENCODING: ZIP64 record extent")?)?;
        if &bytes[..4]!=b"PK\x06\x06"||u64::from_le_bytes(bytes[4..12].try_into()?)<44||bytes[16..24]!=[0;8]||bytes[24..32]!=bytes[32..40]{return Err("E_ENCODING: ZIP64 directory record".into());}
        entries=u64::from_le_bytes(bytes[32..40].try_into()?);directory_bytes=u64::from_le_bytes(bytes[40..48].try_into()?);offset=u64::from_le_bytes(bytes[48..56].try_into()?);end=record;
    }
    if entries==0||entries>100_002||directory_bytes>16<<20||offset.checked_add(directory_bytes).is_none_or(|n|n>end){return Err("E_LIMIT: bounded ZIP directory".into());}
    grant.charge(directory_bytes.checked_add(entries.checked_mul(256).ok_or("E_LIMIT: archive index work")?).ok_or("E_LIMIT: archive directory work")?)?;
    drop(tail);drop(tail_hold);
    let retained=directory_bytes.checked_mul(4).and_then(|n|n.checked_add(entries.checked_mul(2048)?)).and_then(|n|n.checked_add(1<<20)).ok_or("E_LIMIT: ZIP directory retained memory")?;
    let held=grant.hold(retained)?;
    let archive=zip::ZipArchive::new(BufReader::with_capacity(65_536,resource))?;
    if archive.len()as u64!=entries{return Err("E_INTEGRITY: ZIP directory count".into());}Ok(Archive{inner:archive,_held:held})
}
fn archive_timing<R:Read+Seek>(archive:&mut zip::ZipArchive<R>,value:&Value,c:&AtomicBool,grant:&Grant<'_>)->Result<Value>{
    let timing=archive.file_names().any(|name|name=="timing.json");let animation=archive.file_names().any(|name|name=="animation.json");
    if timing&&animation{return Err("E_CONFLICT: multiple authoritative Ugoira timing members".into());}
    let embedded=if timing||animation{
        let mut entry=archive.by_name(if timing{"timing.json"}else{"animation.json"})?;
        if entry.size()>4<<20{return Err("E_LIMIT: Ugoira timeline".into());}
        let length=usize::try_from(entry.size())?;let held=grant.hold(length as u64+65536)?;let mut bytes=Vec::with_capacity(length);let mut buffer=[0;65_536];
        loop{check(c)?;let n=entry.read(&mut buffer)?;if n==0{break;}if bytes.len().checked_add(n).is_none_or(|end|end>length){return Err("E_LIMIT: Ugoira timing expansion".into());}grant.charge(n as u64*16)?;bytes.extend_from_slice(&buffer[..n]);}
        if bytes.len()!=length{return Err("E_INTEGRITY: Ugoira timing extent".into());}
        let parsed=crate::operative::transactions::decode_json_bounded(&bytes,&mut grant.budget.borrow_mut())?;drop(bytes);drop(held);Some(parsed)
    }else{None};
    if value["frames"].is_array(){
        if embedded.as_ref().is_some_and(|v|v["frames"]!=value["frames"]){return Err("E_CONFLICT: native and archive timing disagree".into());}
        let source=crate::native_program::value_bytes(value,grant.memory(),0)?;let prior=embedded.as_ref().map(|value|crate::native_program::value_bytes(value,grant.memory(),0)).transpose()?.unwrap_or(0);
        if source.checked_add(prior).is_none_or(|n|n>grant.memory()){return Err("E_RESOURCE_EXHAUSTED: Ugoira native timing projection".into());}
        Ok(value.clone())
    }else{embedded.ok_or_else(||"E_INCOMPLETE: owned Ugoira frame timing".into())}
}
fn ugoira(grant:&Grant<'_>,value:&Value,time_ms:u64,c:&AtomicBool)->Result<image::RgbaImage>{
    let id=resource_id(value)?;let mut archive=archive_in(grant,id)?;let manifest=archive_timing(&mut archive.inner,value,c,grant)?;
    let _manifest=grant.hold(crate::native_program::value_bytes(&manifest,grant.memory(),0)?)?;
    let frames=manifest["frames"].as_array().filter(|a|!a.is_empty()&&a.len()<=100_000).ok_or("E_TYPE: Ugoira frames")?;
    grant.charge(frames.len()as u64*2)?;
    let frame=ugoira_frame_at(frames,time_ms,value["loop"]!=false)?;
    let name=frame["file"].as_str().ok_or("E_TYPE: Ugoira frame member")?;
    if name.starts_with('/')||name.split('/').any(|p|p=="..")||name.contains('\\'){return Err("E_SCOPE: Ugoira member name".into());}
    let mut entry=archive.inner.by_name(name)?;if entry.is_dir()||entry.size()==0||entry.size()>64<<20{return Err("E_LIMIT: Ugoira image extent".into());}
    let length=usize::try_from(entry.size())?;let _raw=grant.hold(length as u64+65536)?;
    let mut bytes=Vec::with_capacity(length);let mut buffer=[0;65_536];
    while bytes.len()<length{
        check(c)?;let requested=buffer.len().min(length-bytes.len());
        grant.charge((requested as u64).checked_mul(16).ok_or("E_LIMIT: Ugoira submitted decode work")?)?;
        let count=entry.read(&mut buffer[..requested])?;
        if count==0{return Err("E_INTEGRITY: Ugoira expanded frame extent".into());}
        bytes.extend_from_slice(&buffer[..count]);
    }
    check(c)?;grant.charge(16)?;
    if entry.read(&mut buffer[..1])?!=0{return Err("E_INTEGRITY: Ugoira expanded frame trailing bytes".into());}
    decode_still_granted(grant,&bytes,c)
}
fn playback_vp8_header(offset:u64,size:u64,mut read:impl FnMut(u64,u64)->Result<Vec<u8>>)
    ->Result<(crate::owned_video::Vp8PacketHeader,[u8;10],usize)>{
    let end=offset.checked_add(size).ok_or("E_RANGE: video packet")?;
    let first=offset.checked_add(3).filter(|n|*n<=end).ok_or("E_TRUNCATED: actual VP8 frame tag")?;
    let mut tag=[0u8;10];
    let bytes=read(offset,first)?;
    if bytes.len()!=3{return Err("E_INTEGRITY: exact native VP8 frame tag range".into());}
    tag[..3].copy_from_slice(&bytes);
    let extent=if tag[0]&1==0{
        let finish=offset.checked_add(10).filter(|n|*n<=end).ok_or("E_TRUNCATED: actual VP8 keyframe header")?;
        let bytes=read(first,finish)?;
        if bytes.len()!=7{return Err("E_INTEGRITY: exact native VP8 keyframe layout range".into());}
        tag[3..].copy_from_slice(&bytes);10
    }else{3};
    let admitted=crate::owned_video::vp8_packet_header(&tag[..extent],usize::try_from(size)?)?;
    Ok((admitted,tag,extent))
}
fn video(grant:&Grant<'_>,value:&Value,ms:u64,c:&AtomicBool)->Result<image::RgbaImage>{
    let packets=value["packets"].as_array().filter(|a|!a.is_empty()&&a.len()<=100_000).ok_or("E_LIMIT: native video index")?;
    grant.charge(packets.len()as u64)?;let mut previous=None;let mut first=None;let mut last=0;
    for (i,packet) in packets.iter().enumerate(){
        let time=packet["ms"].as_u64().ok_or("E_TYPE: video timestamp")?;
        if previous.is_some_and(|p|time<=p)||(i==0&&time!=0){return Err("E_INTEGRITY: native video timestamp order".into());}
        previous=Some(time);if time<=ms{last=i;if packet["key"]==true{first=Some(i);}}
    }
    let first=first.ok_or("E_INTEGRITY: native video keyframe")?;
    if last-first>120{return Err("E_LIMIT: native video decode horizon".into());}
    let resource=Resource::with_grant(grant,resource_id(value)?)?;
    let maximum_pixels=grant.memory().saturating_sub(4<<20)/32;
    if maximum_pixels==0{return Err("E_RESOURCE_EXHAUSTED: VP8 reference and output buffers".into());}
    let maximum_pixels=maximum_pixels.min(2_073_600);
    let _decoder_setup=grant.hold(8192)?;
    let mut _decoder_hold=None;let mut actual_extent=None;
    let mut decoder=vp8_decoder::Decoder::new();decoder.set_max_pixels(maximum_pixels);
    let mut total=0u64;let mut decoded_pixels=0u64;
    for (index,packet) in packets[first..=last].iter().enumerate(){
        check(c)?;let offset=packet["offset"].as_u64().ok_or("E_TYPE: video packet offset")?;
        let size=packet["size"].as_u64().filter(|n|*n>0&&*n<=4<<20).ok_or("E_LIMIT: native video packet")?;
        total=total.checked_add(size).filter(|n|*n<=16<<20).ok_or("E_LIMIT: video decode window")?;
        let (header,expected,header_extent)=playback_vp8_header(offset,size,|a,z|resource.read_range(a,z))?;
        if header.key!=(packet["key"]==true)||index==0&&!header.key{
            return Err("E_INTEGRITY: native VP8 keyframe differs from its retained packet index".into());
        }
        let extent=header.dimensions.or(actual_extent).ok_or("E_INTEGRITY: native VP8 has no admitted reference frame")?;
        let pixels=u64::from(extent.0)*u64::from(extent.1);
        if pixels==0||pixels>maximum_pixels{return Err("E_RESOURCE_EXHAUSTED: VP8 native frame extent".into());}
        let (storage,work)=crate::owned_video::vp8_decode_budget(extent.0,extent.1)?;
        // A keyframe can change either dimension even at equal visible area.
        // Old references may coexist with the newly reserved aligned planes.
        let replacement=if actual_extent!=Some(extent){Some(grant.hold(storage)?)}else{None};
        let work=size.checked_mul(16).and_then(|n|n.checked_add(work)).ok_or("E_LIMIT: video packet decode work")?;
        grant.charge(work)?;
        if header.shown{
            decoded_pixels=decoded_pixels.checked_add(pixels).filter(|n|*n<=32_000_000).ok_or("E_LIMIT: decoded video pixels")?;
        }
        let raw_lease=grant.hold(size.checked_add(64).ok_or("E_LIMIT: native VP8 original packet")?)?;
        let raw=resource.read_range(offset,offset.checked_add(size).ok_or("E_RANGE: video packet")?)?;
        if raw.len()as u64!=size||raw.get(..header_extent)!=Some(&expected[..header_extent]){
            return Err("E_INTEGRITY: staged VP8 bytes differ from their admitted packet header".into());
        }
        let decoded=decoder.decode(&raw).map_err(|e|format!("E_MEDIA: VP8 {e:?}"))?;
        drop(raw);drop(raw_lease);
        check(c)?;
        if replacement.is_some(){_decoder_hold=replacement;}
        actual_extent=Some(extent);
        if header.shown!=decoded.is_some(){return Err("E_INTEGRITY: native VP8 display flag differs from its decoded picture".into());}
        if let Some(pic)=decoded{
            if (pic.width,pic.height)!=extent{return Err("E_INTEGRITY: VP8 retained extent differs from its owned header".into());}
            if first+index==last{
                let width=usize::try_from(pic.width)?;let height=usize::try_from(pic.height)?;
                let uv_width=width.div_ceil(2);let uv_height=height.div_ceil(2);
                let y_end=(height-1).checked_mul(pic.y_stride).and_then(|n|n.checked_add(width)).ok_or("E_LIMIT: native VP8 luma plane")?;
                let uv_end=(uv_height-1).checked_mul(pic.uv_stride).and_then(|n|n.checked_add(uv_width)).ok_or("E_LIMIT: native VP8 chroma planes")?;
                if pic.y_stride<width||pic.uv_stride<uv_width||pic.y.len()<y_end||pic.u.len()<uv_end||pic.v.len()<uv_end{
                    return Err("E_INTEGRITY: native VP8 displayed plane extents".into());
                }
                let bytes=pixels.checked_mul(4).ok_or("E_LIMIT: VP8 displayed raster")?;
                let _output=grant.hold(bytes.checked_add(64).ok_or("E_LIMIT: VP8 displayed raster")?)?;
                let mut rgba=Vec::new();rgba.try_reserve_exact(usize::try_from(bytes)?)?;rgba.resize(usize::try_from(bytes)?,0u8);
                for (i,pixel) in rgba.chunks_exact_mut(4).enumerate(){
                    let row=i/width;let col=i%width;
                    if col==0{grant.charge(u64::try_from(width)?.checked_mul(16).ok_or("E_LIMIT: native VP8 color conversion")?)?;}
                    let light=298*(i32::from(pic.y[row*pic.y_stride+col])-16);let k=(row/2)*pic.uv_stride+col/2;
                    let u=i32::from(pic.u[k])-128;let v=i32::from(pic.v[k])-128;
                    for (channel,n) in [light+409*v,light-100*u-208*v,light+516*u].iter().enumerate(){pixel[channel]=((n+128)/256).clamp(0,255) as u8;}
                    pixel[3]=255;
                }
                return image::RgbaImage::from_raw(pic.width,pic.height,rgba).ok_or_else(||"E_INTEGRITY: native video pixel extent".into());
            }
        }
    }
    Err("E_MEDIA: native video has no displayed frame at the selected time".into())
}

#[cfg(test)]
mod vp8_playback_preflight_fixture{
    use super::*;
    #[test]
    fn retained_vp8_only_reads_exact_header_ranges_for_admission()->Result<()>{
        let bytes=[0x10,0,0,0x9d,1,0x2a,1,0,0,4];
        let mut observed=Vec::new();
        let (header,source,span)=playback_vp8_header(100,400_000,|a,z|{
            observed.push((a,z));Ok(bytes[usize::try_from(a-100)?..usize::try_from(z-100)?].to_vec())
        })?;
        assert_eq!(observed,vec![(100,103),(103,110)]);
        assert_eq!(span,10);assert_eq!(source,bytes);
        assert!(header.key&&header.shown);assert_eq!(header.dimensions,Some((1,1024)));
        let (storage,_)=crate::owned_video::vp8_decode_budget(1,1024)?;
        assert!(storage>crate::owned_video::vp8_decode_budget(32,32)?.0);
        let mut observed=Vec::new();
        let (header,_,span)=playback_vp8_header(100,400_000,|a,z|{
            observed.push((a,z));Ok(vec![0x11,0,0])
        })?;
        assert_eq!(observed,vec![(100,103)]);assert_eq!(span,3);
        assert!(!header.key&&header.shown);assert!(header.dimensions.is_none());
        let error=playback_vp8_header(100,9,|a,z|{
            assert_eq!((a,z),(100,103));Ok(bytes[..3].to_vec())
        }).unwrap_err();
        assert!(error.to_string().contains("keyframe header"));
        Ok(())
    }
}

fn audio_body<'a>(snapshot:&'a Value,id:&str)->Result<&'a Value>{
    let native=body(object(snapshot,id)?);
    Ok(if native["audio"].is_object(){&native["audio"]}else{native})
}
pub(super) fn audio(s:&NativeSession,snapshot:&Value,q:&Value,c:&AtomicBool)->Result<Value>{
    let remaining=s.available_memory()?.checked_sub(crate::native_program::value_bytes(snapshot,s.host_limits.memory_bytes,0)?).ok_or("E_RESOURCE_EXHAUSTED: retained audio context")?;
    audio_in(&Grant::new(s,remaining,s.host_limits.work,c)?,snapshot,q,c)
}
// Read the actual speaker mask under the revision-pinned grant. Above
// stereo, do not invent a channel layout for legacy or ambiguous PCM.
fn wave_mask(grant:&Grant<'_>,resource:&str,size:u64,channels:u16,c:&AtomicBool)->Result<u32>{
    let expected=crate::owned_codec::conventional_wave_mask(usize::from(channels))?;
    let mut position=12u64;
    while position.checked_add(8).is_some_and(|end|end<=size){
        check(c)?;grant.charge(1)?;
        let h=grant.read(resource,position,position+8)?;
        let length=u64::from(u32::from_le_bytes(h[4..8].try_into()?));
        let begin=position+8;let end=begin.checked_add(length).filter(|end|*end<=size).ok_or("E_INTEGRITY: WAV chunk extent")?;
        if &h[..4]==b"fmt "{
            if length<16{return Err("E_INTEGRITY: WAV format chunk".into());}
            let fmt=grant.read(resource,begin,begin+length.min(40))?;
            if u16::from_le_bytes(fmt[2..4].try_into()?)!=channels{return Err("E_INTEGRITY: WAV channel count differs from decoder".into());}
            let tag=u16::from_le_bytes(fmt[..2].try_into()?);
            if tag==0xfffe{
                if fmt.len()<40||u16::from_le_bytes(fmt[16..18].try_into()?)<22{return Err("E_INTEGRITY: extensible WAV channel declaration".into());}
                let mask=u32::from_le_bytes(fmt[20..24].try_into()?);
                if mask==expected||channels<=2&&mask==0||channels==1&&mask==1{return Ok(expected);}
                return Err("E_CAPABILITY: unsupported or ambiguous declared WAV speaker layout".into());
            }
            if channels<=2{return Ok(expected);}
            return Err("E_CAPABILITY: multichannel WAV has no declared speaker mask".into());
        }
        if &h[..4]==b"data"{break;}
        position=end.checked_add(length%2).ok_or("E_LIMIT: WAV chunk alignment")?;
    }
    Err("E_INTEGRITY: WAV format chunk missing".into())
}
pub(super) fn audio_in(grant:&Grant<'_>,snapshot:&Value,q:&Value,c:&AtomicBool)->Result<Value>{
    let id=q["object"].as_str().or_else(||grant.session.view_state["media"].as_str());
    let Some(id)=id else{return Ok(Value::Null)};
    let native=audio_body(snapshot,id)?;
    let resource=match resource_id(native){Ok(id)=>id,Err(_)if native["frames"].is_array()||native["paths"].is_array()||native["layers"].is_array()=>return Ok(Value::Null),Err(error)=>return Err(error)};
    let info=grant.info(resource)?;let _info=grant.hold(crate::native_program::value_bytes(&info,grant.memory(),0)?)?;let size=info["size"].as_u64().ok_or("E_TYPE: audio extent")?;
    let header=grant.read(resource,0,size.min(12))?;
    if header.len()!=12||&header[..4]!=b"RIFF"||&header[8..]!=b"WAVE"{
        if info["mime"].as_str().is_some_and(|m|m.starts_with("audio/")){return Err("E_CAPABILITY: native PCM transport requires an owned decoded WAV resource".into());}
        return Ok(Value::Null);
    }
    let _reader=grant.hold(131072)?;let mut wav=hound::WavReader::new(BufReader::with_capacity(65_536,Resource::with_grant(grant,resource)?))?;
    let spec=wav.spec();
    if !(1..=8).contains(&spec.channels)||!(8000..=384000).contains(&spec.sample_rate)||
        !matches!(spec.bits_per_sample,8|16|24|32){return Err("E_CAPABILITY: native WAV format".into());}
    if spec.sample_format==hound::SampleFormat::Float&&spec.bits_per_sample!=32{return Err("E_CAPABILITY: floating audio depth".into());}
    let mask=wave_mask(grant,resource,size,spec.channels,c)?;
    let start=u32::try_from(q["start"].as_u64().unwrap_or(0))?;let frames=u32::try_from(q["frames"].as_u64().unwrap_or(0))?;
    if frames>32768||start>wav.duration(){return Err("E_RANGE: native PCM window".into());}
    let duration=wav.duration();wav.seek(start)?;let count=(frames.min(duration-start) as usize)*spec.channels as usize;
    grant.charge(count as u64*32)?;let _samples=grant.hold((count as u64).checked_mul(96).and_then(|n|n.checked_add(32768)).ok_or("E_LIMIT: PCM JSON transport memory")?)?;
    let samples=if spec.sample_format==hound::SampleFormat::Float{
        wav.samples::<f32>().take(count).map(|s|{
            let n=s?;if !n.is_finite(){return Err("E_INTEGRITY: nonfinite audio sample".into());}
            Ok((n.clamp(-1.,1.)*32767.).round() as i16)
        }).collect::<Result<Vec<_>>>()?
    }else{
        let shift=i32::from(spec.bits_per_sample)-16;
        wav.samples::<i32>().take(count).map(|sample|{
            let n=sample?;let n=if shift>=0{n>>shift}else{n.checked_shl((-shift)as u32).ok_or("E_INTEGRITY: PCM depth")?};
            Ok(i16::try_from(n).map_err(|_|"E_INTEGRITY: PCM sample range")?)
        }).collect::<Result<Vec<_>>>()?
    };
    check(c)?;if samples.len()!=count{return Err("E_INTEGRITY: short native PCM window".into());}
    Ok(json!({"object":id,"resource":resource,"revision":snapshot["revision"],"sampleRate":spec.sample_rate,
        "channels":spec.channels,"channelMask":mask,"lengthFrames":duration,"sourceBits":spec.bits_per_sample,
        "transportFormat":"pcm-s16","frames":samples.len()/spec.channels as usize,"start":start,"samples":samples}))
}
pub(super) fn waveform(s:&NativeSession,snapshot:&Value,q:&Value,c:&AtomicBool)->Result<Value>{
    let remaining=s.available_memory()?.checked_sub(crate::native_program::value_bytes(snapshot,s.host_limits.memory_bytes,0)?).ok_or("E_RESOURCE_EXHAUSTED: retained waveform context")?;
    waveform_in(&Grant::new(s,remaining,s.host_limits.work,c)?,snapshot,q,c)
}
pub(super) fn waveform_in(grant:&Grant<'_>,snapshot:&Value,q:&Value,c:&AtomicBool)->Result<Value>{
    check(c)?;let id=q["object"].as_str().ok_or("E_TYPE: waveform object")?;let native=audio_body(snapshot,id)?;
    let _reader=grant.hold(131072)?;
    let resource=resource_id(native)?;let mut wav=hound::WavReader::new(BufReader::with_capacity(65_536,Resource::with_grant(grant,resource)?))?;
    let spec=wav.spec();if !(1..=8).contains(&spec.channels)||!(8000..=384000).contains(&spec.sample_rate)||!matches!(spec.bits_per_sample,8|16|24|32)||
        (spec.sample_format==hound::SampleFormat::Float&&spec.bits_per_sample!=32){return Err("E_CAPABILITY: waveform PCM format".into());}
    let total=u64::from(wav.duration());let duration=total as f64/f64::from(spec.sample_rate);
    let start=q["startSeconds"].as_f64().unwrap_or(0.);let end=q["endSeconds"].as_f64().unwrap_or(duration);
    if !start.is_finite()||!end.is_finite()||start<0.||start>=end||end>duration{return Err("E_RANGE: waveform window".into());}
    let first=(start*f64::from(spec.sample_rate)).floor()as u64;let last=((end*f64::from(spec.sample_rate)).ceil()as u64).min(total);
    let extent=last.checked_sub(first).filter(|n|*n>0).ok_or("E_RANGE: waveform frame window")?;
    let requested=q["bins"].as_u64().unwrap_or(512);if requested==0||requested>4096{return Err("E_LIMIT: waveform bin count".into());}
    let bins=requested.min(extent);let begin=q["startBin"].as_u64().unwrap_or(0);if begin>=bins{return Err("E_RANGE: waveform bin cursor".into());}
    let boundary=|bin:u64|->u64{first+((u128::from(extent)*u128::from(bin))/u128::from(bins))as u64};
    let mut stop=begin;let mut scalar_count=0u64;while stop<bins{
        let next=(boundary(stop+1)-boundary(stop))*u64::from(spec.channels);
        if scalar_count+next>2_000_000{break;}scalar_count+=next;stop+=1;
    }
    if stop==begin{return Err("E_RESOURCE_EXHAUSTED: one waveform bin exceeds the scalar-sample grant; request finer bins or a shorter window".into());}
    let output=(stop-begin).checked_mul(u64::from(spec.channels).checked_mul(2304).and_then(|n|n.checked_add(2048)).ok_or("E_LIMIT: waveform channels")?).ok_or("E_LIMIT: waveform JSON memory")?;
    let _output=grant.hold(output.checked_add(32768).ok_or("E_LIMIT: waveform scratch")?)?;grant.charge(scalar_count.checked_mul(32).ok_or("E_LIMIT: waveform work")?)?;
    wav.seek(u32::try_from(boundary(begin))?)?;
    let mut samples:Box<dyn Iterator<Item=Result<f64>>+'_>=if spec.sample_format==hound::SampleFormat::Float{
        Box::new(wav.samples::<f32>().map(|v|{let v=f64::from(v?);if !v.is_finite(){return Err("E_INTEGRITY: nonfinite waveform sample".into());}Ok(v)}))
    }else{
        let denominator=2f64.powi(i32::from(spec.bits_per_sample)-1);
        Box::new(wav.samples::<i32>().map(move|v|Ok(f64::from(v?)/denominator)))
    };
    let mut result=Vec::with_capacity(usize::try_from(stop-begin)?);let channels=usize::from(spec.channels);
    for bin in begin..stop{
        check(c)?;let(a,b)=(boundary(bin),boundary(bin+1));let count=b-a;let mut minimum=vec![f64::INFINITY;channels];let mut maximum=vec![f64::NEG_INFINITY;channels];let mut square=vec![0.;channels];
        for frame in 0..count{if frame%4096==0{check(c)?;}for channel in 0..channels{
            let value=samples.next().ok_or("E_INTEGRITY: waveform samples ended before the declared extent")??;
            minimum[channel]=minimum[channel].min(value);maximum[channel]=maximum[channel].max(value);square[channel]+=value*value;
        }}
        let levels=(0..channels).map(|channel|json!({"min":minimum[channel],"max":maximum[channel],"rms":(square[channel]/count as f64).sqrt()})).collect::<Vec<_>>();
        result.push(json!({"index":bin,"startFrame":a,"endFrame":b,"channels":levels}));
    }
    Ok(json!({"object":id,"resource":resource,"revision":snapshot["revision"],"sampleRate":spec.sample_rate,"channels":spec.channels,
        "sourceBits":spec.bits_per_sample,"totalBins":bins,"bins":result,"nextBin":if stop<bins{Some(stop)}else{None},
        "range":{"startFrame":first,"endFrame":last},"durationMs":total*1000/u64::from(spec.sample_rate),"decodedScalarSamples":scalar_count,
        "method":"complete source PCM extrema and root mean square within each exact bin"}))
}
pub(super) fn info(s:&NativeSession,snapshot:&Value,id:&str,c:&AtomicBool)->Result<Value>{
    let remaining=s.available_memory()?.checked_sub(crate::native_program::value_bytes(snapshot,s.host_limits.memory_bytes,0)?).ok_or("E_RESOURCE_EXHAUSTED: retained media context")?;
    info_bounded(s,snapshot,id,c,remaining)
}
pub(super) fn info_bounded(s:&NativeSession,snapshot:&Value,id:&str,c:&AtomicBool,maximum_memory:u64)->Result<Value>{
    info_granted(&Grant::new(s,maximum_memory,s.host_limits.work,c)?,snapshot,id,c)
}
pub(super) fn info_granted(grant:&Grant<'_>,snapshot:&Value,id:&str,c:&AtomicBool)->Result<Value>{
    let value=body(object(snapshot,id)?);
    let _projection=grant.hold(crate::native_program::value_bytes(value,grant.memory(),0)?.checked_add(32768).ok_or("E_LIMIT: media info projection")?)?;
    let mut out=json!({"object":id,"revision":snapshot["revision"],"native":value,
        "playable":false,"timeUnit":"milliseconds","frames":null});
    if is_ugoira(value){
        let resource=resource_id(value)?;let mut archive=archive_in(&grant,resource)?;
        let manifest=archive_timing(&mut archive.inner,value,c,&grant)?;
        let frames=manifest["frames"].as_array().filter(|a|!a.is_empty()&&a.len()<=100_000).ok_or("E_TYPE: Ugoira timeline")?;
        grant.charge(frames.len() as u64)?;
        let duration=ugoira_duration(frames)?;
        out["playable"]=json!(true);out["durationMs"]=json!(duration);out["frames"]=json!(frames.len());out["medium"]=json!("animation");
    }else if let Some(frames)=value["frames"].as_array(){
        let mut duration=0u64;
        for frame in frames{duration=duration.checked_add(frame["durationMs"].as_u64().filter(|n|*n>0).ok_or("E_TYPE: frame duration")?).ok_or("E_LIMIT: timeline extent")?;}
        out["playable"]=json!(!frames.is_empty());out["durationMs"]=json!(duration);out["frames"]=json!(frames.len());out["medium"]=json!("animation");
    }else if value["codec"]=="vp8"||value["media"]["codec"]=="vp8"{
        let video=if value["codec"]=="vp8"{value}else{&value["media"]};
        let duration=video["durationMs"].as_u64().ok_or("E_TYPE: actual video duration")?;
        out["playable"]=json!(true);out["durationMs"]=json!(duration);out["medium"]=json!("video");
    }else if resource_id(value).is_err()&&(value["paths"].is_array()||value["regions"].is_array()||value["layers"].is_array()){
        out["medium"]=json!("illustration");
    }else{
        let resource=resource_id(value).or_else(|_|resource_id(&value["audio"]))?;let info=grant.info(resource)?;
        let _info=grant.hold(crate::native_program::value_bytes(&info,grant.memory(),0)?)?;
        let mime=info["mime"].as_str().or_else(||value["mime"].as_str()).unwrap_or("");
        if matches!(mime,"image/png"|"image/apng"){
            let source=Resource::with_grant(grant,resource)?;let length=source.size;
            if let Some(timeline)=png_timeline_read(source,length,grant.memory(),c,&|work|grant.charge(work))?{
                let _clock=grant.hold(timeline.memory()?)?;
                grant.charge(timeline.denominator.bits().div_ceil(8)*16+64)?;
                out["playable"]=json!(true);out["durationMs"]=json!(timeline.duration_ms()?);
                out["frames"]=json!(timeline.delays.len());out["playCount"]=json!(timeline.plays);out["medium"]=json!("animation");}
        }else if mime=="video/quicktime"||value["format"]=="mov"{
            let (timeline,_)=movie_in(grant,resource,&value["track"],None,c)?;
            out["playable"]=json!(true);out["durationMs"]=timeline["durationMs"].clone();out["frames"]=timeline["frames"].clone();
            out["playCount"]=timeline["playCount"].clone();out["medium"]=json!("video");out["sourceClock"]=timeline["duration"].clone();
        }else if mime=="image/gif"{
            let media=Resource::with_grant(grant,resource)?;
            if info["size"].as_u64()!=Some(media.size){return Err("E_INTEGRITY: exact GIF resource extent".into());}
            let timeline=gif_range_view(media,|source,decode|crate::owned_video::gif_clock_range(source,decode,c))?;
            let _clock=grant.hold(timeline.resident_bytes())?;
            out["playable"]=json!(timeline.duration_centiseconds>0);
            out["durationMs"]=json!(timeline.duration_centiseconds.checked_mul(10).ok_or("E_LIMIT: GIF presentation duration")?);
            out["frames"]=json!(timeline.frames());out["playCount"]=json!(timeline.plays);out["medium"]=json!("animation");
        }else if matches!(mime,"audio/wav"|"audio/x-wav"|"audio/wave")||value["codec"]=="pcm"||value["audio"].is_object(){
            let audio=audio_in(&grant,snapshot,&json!({"object":id,"frames":0}),c)?;
            out["playable"]=json!(true);out["medium"]=json!("audio");
            out["durationMs"]=json!(audio["lengthFrames"].as_u64().ok_or("E_TYPE")?*1000/audio["sampleRate"].as_u64().ok_or("E_TYPE")?);
            out["audio"]=audio;
        }
        out["resource"]=json!(resource);out["mime"]=json!(mime);
    }
    Ok(out)
}

#[cfg(test)]
mod deferred_media_contracts{
    use super::*;
    use std::io::Write;
    #[test]
    fn still_png_ranged_codec_reproduces_bytes_and_reads_past_raster()->Result<()>{
        use image::ImageEncoder as _;
        let cancel=AtomicBool::new(false);
        let mut raw=Vec::new();let pixels=[12,51,202,19,51,72,194,88];
        image::codecs::png::PngEncoder::new(&mut raw).write_image(&pixels,2,1,image::ExtendedColorType::Rgba8)?;
        let extent=png_still_extent(&raw[..33])?;
        assert_eq!(extent,(2,1));
        assert_eq!(decode_png_still_read(BufReader::with_capacity(11,Cursor::new(&raw)),extent,1<<20,&cancel)?,
            decode_still(&raw,&cancel)?);
        assert!(decode_png_still_read(BufReader::new(Cursor::new(&raw)),(3,1),1<<20,&cancel).is_err());
        struct EndRefused<'a>{source:Cursor<&'a[u8]>}
        impl Read for EndRefused<'_>{
            fn read(&mut self,out:&mut[u8])->io::Result<usize>{let n=self.source.read(out)?;
                if n==0&&!out.is_empty(){return Err(io::Error::other("refused final verified resource block"));}Ok(n)}
        }
        impl Seek for EndRefused<'_>{
            fn seek(&mut self,to:SeekFrom)->io::Result<u64>{self.source.seek(to)}
        }
        let refused=BufReader::with_capacity(11,EndRefused{source:Cursor::new(raw.as_slice())});
        assert!(decode_png_still_read(refused,extent,1<<20,&cancel).is_err());
        Ok(())
    }
    #[test]
    fn native_still_jpeg_donates_exact_bytes_and_preserves_rgba()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut original=Vec::new();
        image::codecs::jpeg::JpegEncoder::new_with_quality(&mut original,89).encode(
            &[255,96,11,45,218,141,25,11,225,250,242,190],2,2,image::ExtendedColorType::Rgb8)?;
        let reference=decode_still(&original,&cancel)?;
        let initial_pointer=original.as_ptr();
        let compressed_size=original.len();
        let mut transfer=OwnedJpegIntake(Some(original));
        let mut donated=Vec::new();
        assert_eq!(transfer.read_to_end(&mut donated)?,compressed_size);
        assert!(std::ptr::eq(initial_pointer,donated.as_ptr()));
        assert!(transfer.read_to_end(&mut Vec::new()).is_err());
        let borrowed_memory=u64::try_from(donated.len())?;
        assert!(decode_still_observed(&donated,&cancel,borrowed_memory,1<<20,&|_|Ok(()))
            .unwrap_err().to_string().contains("JPEG adapter input copy"));
        let actual=decode_owned_still_jpeg(donated,&cancel,1<<20,&|_|Ok(()))?;
        assert_eq!(actual,reference);
        Ok(())
    }
    #[test]
    fn native_still_jpeg_pre_admits_real_metadata_but_not_entropy_or_inert_app_bytes()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut original=Vec::new();
        image::codecs::jpeg::JpegEncoder::new(&mut original).encode(
            &[45,218,141,25,11,225],2,1,image::ExtendedColorType::Rgb8)?;
        let plain=jpeg_owned_header_memory(&original,&cancel)?;
        let segment=|signature:&[u8]|->Result<Vec<u8>>{
            let mut fields=signature.to_vec();fields.resize(16_384,9);
            let mut out=vec![0xff,0xe1];out.extend_from_slice(&u16::try_from(fields.len()+2)?.to_be_bytes());
            out.extend(fields);Ok(out)
        };
        let mut inert=original.clone();
        drop(inert.splice(2..2,segment(b"UNRECOGNIZED")?));
        assert_eq!(jpeg_owned_header_memory(&inert,&cancel)?,plain);
        let mut exif=original.clone();
        drop(exif.splice(2..2,segment(b"Exif\0\0")?));
        let expected=decode_still(&original,&cancel)?;
        assert!(jpeg_owned_header_memory(&exif,&cancel)?>plain+65_536);
        assert!(decode_owned_still_jpeg(exif.clone(),&cancel,96<<10,&|_|Ok(()))
            .unwrap_err().to_string().contains("JPEG initial header metadata"));
        assert_eq!(decode_owned_still_jpeg(exif,&cancel,1<<20,&|_|Ok(()))?,expected);
        Ok(())
    }
    #[test]
    fn native_still_jpeg_admits_progressive_and_split_baseline_coefficients_on_both_axes()->Result<()>{
        let cancel=AtomicBool::new(false);
        // Initial framed probe only: 17x19, Y 2x2 and chroma 1x1.
        let framed=|sof:u8,scan:u8|{
            let mut source=vec![0xff,0xd8,0xff,sof,0,17,8,0,19,0,17,3,
                1,0x22,0,2,0x11,1,3,0x11,1,0xff,0xda,0,6+2*scan,scan];
            for index in 1..=scan{source.extend_from_slice(&[index,0]);}
            source.extend_from_slice(&[0,63,0]);source
        };
        for(sof,scan,expected)in[(0xc0,3,0),(0xc0,1,3072),(0xc2,3,3072),(0xc2,1,3072)]{
            let(_,_,plan)=jpeg_owned_header_admission(&framed(sof,scan),&cancel)?;
            assert!(plan.is_some());
            assert_eq!(JpegRasterPlan::coefficient_bytes(plan,(17,19))?,expected);
            assert!(JpegRasterPlan::coefficient_bytes(plan,(18,19)).is_err());
        }
        let mut shifted=framed(0xc0,3);drop(shifted.splice(2..2,[0xff,0xe0,0,6,0,0,0,0]));
        let(_,_,plan)=jpeg_owned_header_admission(&shifted,&cancel)?;
        assert!(plan.is_none());
        assert_eq!(JpegRasterPlan::coefficient_bytes(plan,(17,19))?,8192);
        Ok(())
    }
    #[test]
    fn native_still_jpeg_admits_retained_metadata_between_scans_without_counting_entropy()->Result<()>{
        let cancel=AtomicBool::new(false);
        let scan=[0xff,0xda,0,8,1,1,0,0,0,0];
        let first=[0xff,0xd8,0xff,0xc2,0,11,8,0,19,0,17,1,1,0x11,0];
        let mut raw=first.to_vec();
        raw.extend_from_slice(&scan);
        // Stuffed FF E2 is entropy; neither it nor the restart is an APP.
        raw.extend_from_slice(&[0x11,0xff,0,0xe2,0xff,0xd0,0x33]);
        raw.extend_from_slice(&[0xff,0xe1,0,12,b'E',b'x',b'i',b'f',0,0,1,2,3,4]);
        raw.extend_from_slice(&scan);
        let final_marker=raw.len();
        raw.extend_from_slice(&[0x55,0xff,0xff,0xd9,0xff,0xe2,0,4,0,0]);
        let(initial,complete,plan)=jpeg_owned_header_admission(&raw,&cancel)?;
        assert!(plan.is_some());
        assert_eq!(initial,65_536);
        assert_eq!(complete,initial+306);
        // Late malformed APP0 re-synchronization must use conservative
        // coverage, while keeping the authenticated first SOF/SOS plan.
        drop(raw.splice(final_marker..final_marker,[0xff,0xe0,0,6,0,0,0,0]));
        let(initial,fallback,plan)=jpeg_owned_header_admission(&raw,&cancel)?;
        assert!(plan.is_some()&&fallback>initial+306);
        Ok(())
    }
    #[test]
    fn complete_verified_media_rejects_swallowed_failure_and_rechecks_seek_gaps()->Result<()>{
        struct StrictOriginal<'a>{position:u64,denied:u64,observed:&'a std::cell::Cell<u8>}
        impl Read for StrictOriginal<'_>{
            fn read(&mut self,out:&mut[u8])->io::Result<usize>{
                if self.position==self.denied{return Err(io::Error::other("E_PERMISSION: original range rejected"));}
                if out.is_empty()||self.position>=4{return Ok(0);}
                self.observed.set(self.observed.get()|(1<<self.position));
                out[0]=self.position as u8;self.position+=1;Ok(1)
            }
        }
        impl Seek for StrictOriginal<'_>{
            fn seek(&mut self,to:SeekFrom)->io::Result<u64>{
                let SeekFrom::Start(position)=to else{return Err(io::Error::other("unexpected test seek"))};
                self.position=position;Ok(position)
            }
        }
        let observed=std::cell::Cell::new(0);
        let mut input=CompleteVerifiedInput::new(StrictOriginal{position:0,denied:1,observed:&observed},4);
        input.seek(SeekFrom::Start(1))?;
        let _ignored=input.read(&mut[0u8;1]);
        assert!(input.finish().unwrap_err().to_string().contains("original range rejected"));
        let mut skipped=CompleteVerifiedInput::new(StrictOriginal{position:0,denied:1,observed:&observed},4);
        skipped.seek(SeekFrom::Start(3))?;skipped.read_exact(&mut[0u8;1])?;
        assert!(skipped.finish().unwrap_err().to_string().contains("original range rejected"));
        let mut valid=CompleteVerifiedInput::new(StrictOriginal{position:0,denied:99,observed:&observed},4);
        valid.seek(SeekFrom::Start(3))?;valid.read_exact(&mut[0u8;1])?;valid.finish()?;
        assert_eq!(observed.get(),15);
        Ok(())
    }
    #[test]
    fn native_still_jpeg_projects_framing_from_small_seekable_ranges()->Result<()>{
        use crate::owned_video::ImageByteSource;
        struct Observed<'a>{raw:&'a[u8],bytes:usize}
        impl ImageByteSource for Observed<'_>{
            fn len(&self)->usize{self.raw.len()}
            fn read_at(&mut self,at:usize,out:&mut[u8])->Result<()>{
                assert!(out.len()<=31);self.bytes+=out.len();
                out.copy_from_slice(self.raw.get(at..at+out.len()).ok_or("invalid observed range")?);Ok(())
            }
        }
        let cancel=AtomicBool::new(false);
        let mut original=Vec::new();
        image::codecs::jpeg::JpegEncoder::new(&mut original).encode(
            &[45,218,141,25,11,225],2,1,image::ExtendedColorType::Rgb8)?;
        let mut inert=vec![0xff,0xe7,0xf0,0x02];inert.resize(4+0xf000,0x99);
        drop(original.splice(2..2,inert));
        let mut source=Observed{raw:&original,bytes:0};
        let(mut scratch,mut scratch2)=([0u8;31],[0u8;31]);
        let(initial,_,plan)=jpeg_original_admission(&mut source,&mut scratch,false,&cancel)?;
        assert_eq!(initial,65_536);assert!(plan.is_some());
        assert!(source.bytes<4096,"the unrelated APP body was never requested");
        source.bytes=0;
        let(a,b,_)=jpeg_original_admission(&mut source,&mut scratch2,true,&cancel)?;
        let(c,d,_)=jpeg_owned_header_admission(&original,&cancel)?;
        assert_eq!((a,b),(c,d));
        assert!(source.bytes<8192,"full marker admission also skips unrelated APP bodies");
        Ok(())
    }
    #[test]
    fn native_still_jpeg_direct_pinned_range_matches_cursor_rgb_luma_and_raw_orientation()->Result<()>{
        let cancel=AtomicBool::new(false);
        for(code,pixels)in[(image::ExtendedColorType::Rgb8,&[45,218,141,25,11,225][..]),
                              (image::ExtendedColorType::L8,&[45,218][..])]{
            let mut raw=Vec::new();image::codecs::jpeg::JpegEncoder::new(&mut raw).encode(pixels,2,1,code)?;
            // Exif orientation 6 still has original pixel axes; old dynamic
            // conversion does not apply the orientation as a transform.
            let exif=[0xff,0xe1,0,34,b'E',b'x',b'i',b'f',0,0,b'I',b'I',42,0,8,0,0,0,
                1,0,0x12,1,3,0,1,0,0,0,6,0,0,0,0,0,0,0];
            drop(raw.splice(2..2,exif));
            let reference=decode_still(&raw,&cancel)?;
            let length=u64::try_from(raw.len())?;
            let mut verified=CompleteVerifiedInput::new(Cursor::new(raw),length);
            let mut cache=[0u8;17];
            let mut input=RangedJpegRead{source:&mut verified,cache:&mut cache,first:0,valid:0,position:0};
            let(extent,target)=zune_jpeg_header(&mut input)?;
            assert_eq!(extent,(2,1));
            input.seek(SeekFrom::Start(0))?;
            let actual=image::DynamicImage::from_decoder(ZuneJpegRaster{source:&mut input,extent,target})?.into_rgba8();
            assert_eq!(actual,reference);
            drop(input);verified.finish()?;
        }
        Ok(())
    }
    fn vectors(value:&Value)->Result<image::RgbaImage>{
        Ok(rasterize_illustration_bounded(value,None,&|_,_,_|Err("unexpected raster dependency".into()),&AtomicBool::new(false),2<<20,2_000_000)?.0)
    }
    #[test]
    fn actual_vector_inclusion_opacity_and_explicit_closure_reach_pixels()->Result<()>{
        let hidden=json!({"width":32,"height":32,"regions":[{"included":false,"points":[[0,0],[32,0],[32,32]],"fill":"#ff0000"}],
            "paths":[{"included":false,"points":[[4,4],[28,28]],"width":8,"strokeColor":"#0000ff"}]});
        assert!(vectors(&hidden)?.pixels().all(|pixel|pixel.0==[0;4]));
        let mut path=json!({"width":32,"height":32,"paths":[{"points":[[6,6],[26,6],[26,26]],"widths":[4,4,4],"strokeColor":"#ff000080","opacity":0.5}]});
        let open=vectors(&path)?;assert_eq!(open.get_pixel(16,16).0,[0;4],"an open path has no diagonal closing stroke");
        let alpha=open.get_pixel(26,6).0[3];assert!((62..=65).contains(&alpha),"ribbon/cap overlap must not multiply the stroke alpha");
        path["paths"][0]["closed"]=json!(true);let closed=vectors(&path)?;
        assert!((62..=65).contains(&closed.get_pixel(16,16).0[3]),"the authored last-to-first segment is painted once");
        let opacity=json!({"width":32,"height":32,"opacity":0.5,"regions":[{"points":[[2,2],[30,2],[30,30],[2,30]],"fill":"#00ff00","opacity":0.5}]});
        assert!((62..=65).contains(&vectors(&opacity)?.get_pixel(16,16).0[3]),"element opacity and containing-layer opacity each apply once");Ok(())
    }
    #[test]
    fn authored_contour_width_reaches_the_actual_raster_and_conflicting_widths_fail()->Result<()>{
        let mut source=json!({"width":32,"height":32,"paths":[{"points":[[5,16],[27,16]],"strokeWidth":6,"stroke":"#ffffffff","linecap":"butt"}]});
        let authored=vectors(&source)?;
        assert_eq!(authored.get_pixel(16,13).0[3],255);
        assert_eq!(authored.get_pixel(16,12).0[3],0);
        source["paths"][0]["width"]=json!(6);
        assert_eq!(vectors(&source)?.into_raw(),authored.into_raw());
        source["paths"][0]["width"]=json!(1);
        assert!(vectors(&source).unwrap_err().to_string().contains("different authored stroke widths"));Ok(())
    }
    #[test]
    fn vector_scope_rejects_conflicting_geometry_and_obeys_work_and_cancellation()->Result<()>{
        let source=json!({"width":16,"height":16,"paths":[{"points":[[1,1],[14,14]],"commands":[{"op":"move","point":[1,1]},{"op":"line","point":[14,14]}],
            "widths":[2,4],"strokeColor":"#000000"}]});
        assert!(vectors(&source).unwrap_err().to_string().contains("explicit point sequence"));
        let source=json!({"width":16,"height":16,"paths":[{"points":[[1,1],[14,14]],"width":2,"strokeColor":"#000000"}]});
        assert!(rasterize_illustration_bounded(&source,None,&|_,_,_|Err("unexpected dependency".into()),&AtomicBool::new(false),2<<20,128).is_err());
        assert!(rasterize_illustration_bounded(&source,None,&|_,_,_|Err("unexpected dependency".into()),&AtomicBool::new(true),2<<20,2_000_000).is_err());Ok(())
    }
    #[test]
    fn cancelled_layer_keeps_admitted_raster_work_without_publishing(){
        let value=json!({"width":2,"height":2,"resource":"scoped-original"});
        let stop=AtomicBool::new(false);let mut work=0;
        let result=rasterize_illustration_observed(&value,None,&|_,_,cancel|{
            cancel.store(true,std::sync::atomic::Ordering::Release);Err("E_CANCELLED: scoped original".into())
        },&stop,2<<20,100,&mut work);
        assert!(result.unwrap_err().to_string().starts_with("E_CANCELLED:"));
        assert_eq!(work,4+1+16);
    }
    fn crc32(bytes:&[u8])->u32{let mut crc=!0u32;for byte in bytes{crc^=u32::from(*byte);for _ in 0..8{crc=(crc>>1)^(0xedb8_8320u32.wrapping_mul(crc&1));}}!crc}
    fn chunk(out:&mut Vec<u8>,kind:&[u8;4],body:&[u8]){out.extend((body.len()as u32).to_be_bytes());out.extend(kind);out.extend(body);let mut check=kind.to_vec();check.extend(body);out.extend(crc32(&check).to_be_bytes());}
    fn compressed(pixel:[u8;4])->Result<Vec<u8>>{let mut z=flate2::write::ZlibEncoder::new(Vec::new(),flate2::Compression::default());z.write_all(&[0])?;z.write_all(&pixel)?;Ok(z.finish()?)}
    fn control(sequence:u32,delay:u16)->Vec<u8>{let mut b=Vec::new();b.extend(sequence.to_be_bytes());b.extend(1u32.to_be_bytes());b.extend(1u32.to_be_bytes());b.extend([0;8]);b.extend(delay.to_be_bytes());b.extend(1000u16.to_be_bytes());b.extend([0,0]);b}
    fn two_frame_apng()->Result<Vec<u8>>{
        let mut png=b"\x89PNG\r\n\x1a\n".to_vec();let mut header=Vec::new();header.extend(1u32.to_be_bytes());header.extend(1u32.to_be_bytes());header.extend([8,6,0,0,0]);chunk(&mut png,b"IHDR",&header);
        let mut animation=Vec::new();animation.extend(2u32.to_be_bytes());animation.extend(0u32.to_be_bytes());chunk(&mut png,b"acTL",&animation);
        chunk(&mut png,b"fcTL",&control(0,17));chunk(&mut png,b"IDAT",&compressed([255,0,0,255])?);
        chunk(&mut png,b"fcTL",&control(1,33));let mut frame=2u32.to_be_bytes().to_vec();frame.extend(compressed([0,255,0,255])?);chunk(&mut png,b"fdAT",&frame);chunk(&mut png,b"IEND",&[]);Ok(png)
    }
    #[test]
    fn still_decoder_admission_survives_revoked_publication()->Result<()>{
        use image::ImageEncoder;
        let mut png=Vec::new();
        image::codecs::png::PngEncoder::new(&mut png).write_image(&[0,0,0,255],1,1,image::ExtendedColorType::Rgba8)?;
        let cancel=AtomicBool::new(false);let observed=std::cell::Cell::new(0);
        let result=decode_still_observed(&png,&cancel,1<<20,1_000_000,&|work|{
            observed.set(work);cancel.store(true,std::sync::atomic::Ordering::Release);Ok(())
        });
        assert!(result.is_err());assert!(observed.get()>=256);
        Ok(())
    }

    #[test]
    fn embedded_plate_rejects_an_animated_default_frame_and_signed_trailing_payload()->Result<()>{
        use sha2::{Digest,Sha256};
        let cancel=AtomicBool::new(false);
        let source=|raw:Vec<u8>|{
            let sha=format!("{:x}",Sha256::digest(&raw));
            json!({"schema":"asterion.registered-original-plate-png/1","mime":"image/png",
                "width":1,"height":1,"bytes":raw,"sha256":sha})
        };
        let mut work=0;
        assert!(registered_bitmap(&source(two_frame_apng()?),1<<20,&mut work,1_000_000,&cancel).is_err());
        let mut still=Vec::new();
        use image::ImageEncoder;
        image::codecs::png::PngEncoder::new(&mut still).write_image(&[0,0,0,255],1,1,image::ExtendedColorType::Rgba8)?;
        assert!(registered_bitmap(&source(still.clone()),1<<20,&mut work,1_000_000,&cancel).is_ok());
        still.push(1);
        assert!(registered_bitmap(&source(still),1<<20,&mut work,1_000_000,&cancel).is_err());
        Ok(())
    }

    #[test]
    fn saved_primary_ugoira_reopens_by_exact_export_and_respects_signed_play_once()->Result<()>{
        let mut saved=json!({"mime":"application/zip","resource":"primary", "loop":false,
            "exports":[{"format":"ugoira","resource":"primary","filename":"Asterion-output.ugoira"}]});
        assert!(is_ugoira(&saved));
        let frames=[json!({"file":"first.png","delay":17}),json!({"file":"last.png","delay":33})];
        assert_eq!(ugoira_duration(&frames)?,50);
        assert_eq!(ugoira_frame_at(&frames,16,saved["loop"]!=false)?["file"],"first.png");
        assert_eq!(ugoira_frame_at(&frames,17,saved["loop"]!=false)?["file"],"last.png");
        assert_eq!(ugoira_frame_at(&frames,50,saved["loop"]!=false)?["file"],"last.png");
        saved["loop"]=json!(true);
        assert_eq!(ugoira_frame_at(&frames,50,saved["loop"]!=false)?["file"],"first.png");
        saved["resource"]=json!("unrelated-zip");
        assert!(!is_ugoira(&saved));
        saved["exports"]=json!([]);
        assert!(!is_ugoira(&saved));
        assert!(is_ugoira(&json!({"mime":"application/x-ugoira","resource":"imported-archive"})));
        let broken=[json!({"file":"first.png","delay":17}),json!({"file":"last.png","delay":0})];
        assert!(ugoira_frame_at(&broken,0,false).is_err());
        Ok(())
    }

    #[test]
    fn exact_fractional_apng_clock_does_not_accumulate_loop_drift(){
        let cancel=AtomicBool::new(false);
        let mut clock=PngTimeline{delays:vec![[1,3],[1,6]],denominator:6u32.into(),duration:3u32.into(),plays:0,extent:[1,1]};
        assert_eq!(clock.duration_ms().unwrap(),500);
        // Truncating each source frame to nanoseconds would put this request
        // after the 1/3 s boundary by the 400000th repeat.
        assert_eq!(clock.frame_at(400_000*500+333,&cancel,&|_|Ok(())).unwrap(),0);
        assert_eq!(clock.frame_at(400_000*500+334,&cancel,&|_|Ok(())).unwrap(),1);
        clock.plays=2;
        assert_eq!(clock.frame_at(1000,&cancel,&|_|Ok(())).unwrap(),1);
    }
    #[test]
    fn apng_timing_and_pixels_are_decoded_from_native_bytes()->Result<()>{
        let png=two_frame_apng()?;let timeline=png_timeline(&png)?.ok_or("APNG")?;let cancel=AtomicBool::new(false);
        assert_eq!(timeline.delays,vec![[17,1000],[33,1000]]);assert_eq!(timeline.duration_ms()?,50);
        assert_eq!(apng(&png,&timeline,0,&cancel)?.get_pixel(0,0).0,[255,0,0,255]);
        assert_eq!(apng(&png,&timeline,16,&cancel)?.get_pixel(0,0).0,[255,0,0,255]);
        assert_eq!(apng(&png,&timeline,17,&cancel)?.get_pixel(0,0).0,[0,255,0,255]);
        assert_eq!(apng(&png,&timeline,49,&cancel)?.get_pixel(0,0).0,[0,255,0,255]);
        assert_eq!(apng(&png,&timeline,50,&cancel)?.get_pixel(0,0).0,[255,0,0,255]);Ok(())
    }
    #[test]
    fn malformed_native_timing_and_cancellation_are_not_success()->Result<()>{
        let mut png=two_frame_apng()?;png.pop();assert!(png_timeline(&png).is_err());
        let mut png=two_frame_apng()?;png[29]^=1;assert!(png_timeline(&png).is_err());
        let png=two_frame_apng()?;assert!(png_timeline_bounded(&png,16<<20,&AtomicBool::new(true)).is_err());
        let png=two_frame_apng()?;let timeline=png_timeline(&png)?.ok_or("APNG")?;
        assert!(apng(&png,&timeline,17,&AtomicBool::new(true)).is_err());Ok(())
    }
}
