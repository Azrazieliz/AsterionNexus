//! Original-raster tracking input for the v2 Motion study. The host holds the
//! original and stages a complete, unscaled straight RGBA raster. This module
//! reads only that held staged extent, verifies its digest and meters all
//! physical reads, but never derives evidence from the 32-pixel preview.
use super::*;
use sha2::{Digest as HashDigest,Sha256};
use std::{collections::VecDeque,fs::{File,Metadata},io::{Read,Seek,SeekFrom},path::{Path,PathBuf}};

const READ_BLOCK:usize=4096;
const CACHE_BLOCKS:usize=32;
pub(super) const WORKSPACE:u64=(2*(CACHE_BLOCKS+1)*READ_BLOCK+128*1024)as u64;
pub(super) const TRANSPORT:&str="asterion.motion-original-raster/2";

fn hash(s:&str)->bool{s.len()==64&&s.bytes().all(|b|b.is_ascii_digit()||matches!(b,b'a'..=b'f'))}
fn stamp(a:&Metadata,z:&Metadata)->Result<bool>{
    if a.len()!=z.len()||a.modified()?!=z.modified()?{return Ok(false)}
    #[cfg(unix)]{
        use std::os::unix::fs::MetadataExt;
        if a.dev()!=z.dev()||a.ino()!=z.ino()||a.ctime()!=z.ctime()||a.ctime_nsec()!=z.ctime_nsec()||
            a.nlink()!=1||z.nlink()!=1{return Ok(false)}
    }
    Ok(true)
}
const PRIVATE_ROOT:&str="held-original-motion";
// Reconstruct from the current preserved Creator parent, never a request
// pathname. The two opaque names belong only to the same host's live lease.
pub(super) fn scope(creator:&Path,witness:&Value)->Result<PathBuf>{
    let exact_label=|key:&str,prefix:&str|->Result<&str>{
        witness[key].as_str().filter(|name|name.strip_prefix(prefix).is_some_and(|tail|
            tail.len()==36&&tail.bytes().enumerate().all(|(i,c)|
                if matches!(i,8|13|18|23){c==b'-'}else{c.is_ascii_digit()||matches!(c,b'a'..=b'f')})))
            .ok_or_else(||"E_PATH: held Motion stage identity".into())
    };
    if !witness.as_object().is_some_and(|v|v.len()==2)||!creator.is_absolute()||creator.canonicalize()?.as_path()!=creator{
        return Err("E_PATH: exact preserved Creator Motion scope".into());
    }
    let root=creator.parent().ok_or("E_PATH: preserved Creator parent")?.join(PRIVATE_ROOT);
    let capsule_name=exact_label("capsule","private-stage-v2-")?;
    let capsule=root.join(capsule_name);
    let dir=capsule.join(exact_label("source","motion-source-")?);
    let marker=root.join(format!("{capsule_name}.hold"));
    if dir.canonicalize()?!=dir||!dir.is_dir()||!std::fs::symlink_metadata(&marker)?.file_type().is_file(){
        return Err("E_PATH: canonical held Motion capsule required".into());
    }
    Ok(dir)
}

struct Block{first:u64,data:Vec<u8>}
pub(super) struct Raster{
    pub(super) extent:[i32;2],
    file:File, before:Metadata, cache:VecDeque<Block>, bytes:u64,
}
/// Compact actual-original video tensors captured in the existing digest
/// read. No second pass over source bytes and no preview used as evidence.
pub(crate) struct VideoProjection{pub(crate) dims:[usize;3],pub(crate) frames:Vec<Vec<f32>>,pub(crate) limit:usize,pub(crate) work_left:u64}
impl VideoProjection{
    pub(crate) fn new(dims:[usize;3],limit:usize,work_left:u64)->Self{Self{dims,frames:vec![],limit,work_left}}
}
struct Pool{w:usize,h:usize,source_w:usize,source_h:usize,at:usize,samples:Vec<[u8;4]>}
impl Pool{
    fn new(w:usize,h:usize,sw:usize,sh:usize)->Option<Self>{
        if w==0||h==0||w>sw||h>sh{return None}
        let mut samples=Vec::new();samples.try_reserve_exact(w.checked_mul(h)?).ok()?;
        Some(Self{w,h,source_w:sw,source_h:sh,at:0,samples})
    }
    fn add(&mut self,raw:&[u8])->Result<()>{
        // Extract exact cell-centre pixels during the original digest pass,
        // not by visiting every native pixel a second time. Original full
        // resolution tracking remains unchanged. Grid size is signed head
        // capacity; no claim of interpreting unobserved local detail.
        if raw.len()%4!=0{return Err("E_INTEGRITY: pixel-aligned original Motion read".into())}
        let end=self.at.checked_add(raw.len()/4).ok_or("E_LIMIT: original Motion projection offset")?;
        while self.samples.len()<self.w*self.h{
            let output=self.samples.len();let x=output%self.w;let y=output/self.w;
            let sx=((2*x+1)as u128*self.source_w as u128/(2*self.w)as u128)as usize;
            let sy=((2*y+1)as u128*self.source_h as u128/(2*self.h)as u128)as usize;
            let pixel=sy*self.source_w+sx;
            if pixel>=end{break}
            let offset=pixel.checked_sub(self.at).and_then(|n|n.checked_mul(4)).ok_or("E_INTEGRITY: original Motion projection coordinate order")?;
            self.samples.push(raw.get(offset..offset+4).ok_or("E_INTEGRITY: original Motion projection pixel")?.try_into()?);
        }
        self.at=end;Ok(())
    }
    fn finish(self)->Result<Vec<f32>>{
        if self.at!=self.source_w*self.source_h||self.samples.len()!=self.w*self.h{return Err("E_INTEGRITY: acquired Motion coordinate projection coverage".into())}
        Ok((0..4).flat_map(|k|self.samples.iter().map(move|v|v[k]as f32/127.5-1.)).collect())
    }
}
impl Raster{
    pub(super) fn open(descriptor:&Value,root:&str,ordinal:usize,dir:&Path,b:&mut Budget<'_>)->Result<(Self,Value)>{
        Self::open_with_projection(descriptor,root,ordinal,dir,None,b)
    }
    fn open_with_projection(descriptor:&Value,root:&str,ordinal:usize,dir:&Path,mut projection:Option<&mut VideoProjection>,b:&mut Budget<'_>)->Result<(Self,Value)>{
        b.check()?;
        let keys=["sha256","rasterSha256","bytes","width","height","ordinal"];
        if !descriptor.as_object().is_some_and(|o|o.len()==keys.len()&&keys.iter().all(|key|o.contains_key(*key)))||
            descriptor["ordinal"].as_u64()!=Some(ordinal as u64)||descriptor["sha256"]!=root||!hash(root){
            return Err("E_BINDING: exact Motion original order changed".into());
        }
        let raw_digest=descriptor["rasterSha256"].as_str().filter(|s|hash(s)).ok_or("E_TYPE: raw Motion digest")?;
        let dim=|key:&str|descriptor[key].as_u64().filter(|n|(12..=1<<20).contains(n))
            .map(|n|n as i32).ok_or("E_SHAPE: actual Motion raster extent");
        let extent=[dim("width")?,dim("height")?];
        let bytes=(extent[0]as u64)*(extent[1]as u64)*4;
        if descriptor["bytes"].as_u64()!=Some(bytes)||
            bytes>b.limits.read_bytes.saturating_sub(b.read_bytes){
            return Err("E_RESOURCE_EXHAUSTED: exact Motion raster extent/physical read allowance".into());
        }
        let path=dir.join(format!("frame-{ordinal}.rgba"));
        if path.canonicalize()?!=path||!std::fs::symlink_metadata(&path)?.file_type().is_file(){
            return Err("E_PATH: canonical private Motion raster required".into());
        }
        let mut options=std::fs::OpenOptions::new();options.read(true);
        #[cfg(target_os="android")]
        {use std::os::unix::fs::OpenOptionsExt;options.custom_flags(libc::O_NOFOLLOW|libc::O_NONBLOCK);}
        let mut file=options.open(&path)?;
        let before=file.metadata()?;
        if !before.is_file()||before.len()!=bytes||!stamp(&before,&std::fs::symlink_metadata(&path)?)?{
            return Err("E_STALE: held Motion raster changed".into());
        }
        let mut pool=None;
        if let Some(capture)=projection.as_deref_mut(){
            // Only consecutive original frames, respecting actual remaining
            // projection work and memory; the tracker itself remains primary.
            let [_,h,w]=capture.dims;
            let work=(h as u64).checked_mul(w as u64).and_then(|n|n.checked_mul(64))
                .and_then(|n|n.checked_add(bytes.div_ceil(32<<10)*16)).ok_or("E_LIMIT: original Motion projection work")?;
            if capture.frames.len()==ordinal&&ordinal<capture.limit&&work<=capture.work_left&&
                work<=b.limits.work.saturating_sub(b.work)/4{
                if let Some(next)=Pool::new(w,h,extent[0]as usize,extent[1]as usize){
                    b.charge(work,0)?;capture.work_left-=work;pool=Some(next);
                }
            }
        }
        let mut block=[0u8;32<<10];
        let mut left=bytes;
        let mut check=Sha256::new();
        while left>0{
            let n=left.min(block.len()as u64);
            b.charge(n.saturating_mul(2),n)?;
            file.read_exact(&mut block[..n as usize])?;
            check.update(&block[..n as usize]);if let Some(p)=pool.as_mut(){p.add(&block[..n as usize])?;}left-=n;
        }
        if !stamp(&before,&file.metadata()?)?||format!("{:x}",check.finalize())!=raw_digest{
            return Err("E_INTEGRITY: original-resolution Motion raster SHA changed".into());
        }
        b.check()?;
        if let(Some(capture),Some(pool))=(projection,pool){capture.frames.push(pool.finish()?);}
        Ok((Self{extent,file,before,cache:VecDeque::new(),bytes},json!({
            "ordinal":ordinal,"sha256":root,"rasterSha256":raw_digest,"bytes":bytes,
            "width":extent[0],"height":extent[1]})))
    }

    pub(super) fn unchanged(&self,b:&Budget<'_>)->Result<()> {
        b.check()?;
        if !stamp(&self.before,&self.file.metadata()?)?{return Err("E_STALE: raster changed while tracking".into());}
        Ok(())
    }

    fn pixel(&mut self,point:[i32;2],b:&mut Budget<'_>)->Result<Option<[u8;4]>>{
        let [x,y]=point;let [w,h]=self.extent;
        if x<0||y<0||x>=w||y>=h{return Ok(None)}
        let byte=4*((y as u64)*(w as u64)+x as u64);
        let first=byte/(READ_BLOCK as u64)*(READ_BLOCK as u64);
        let block=if let Some(index)=self.cache.iter().position(|v|v.first==first){
            self.cache.remove(index).ok_or("E_INTEGRITY: held Motion sample cache")?
        }else{
            // The footprint owns at most CACHE_BLOCKS blocks and one in
            // flight. Charge the real backing read, not only the four bytes.
            let n=(self.bytes-first).min(READ_BLOCK as u64);
            let mut data=if self.cache.len()>=CACHE_BLOCKS{
                self.cache.pop_back().map(|old|old.data).unwrap_or_default()
            }else{Vec::new()};
            b.charge(n.saturating_add(32),n)?;
            data.resize(n as usize,0);
            self.file.seek(SeekFrom::Start(first))?;
            self.file.read_exact(&mut data)?;
            Block{first,data}
        };
        let offset=(byte-first)as usize;
        let value=block.data[offset..offset+4].try_into()?;
        if self.cache.len()>=CACHE_BLOCKS{self.cache.pop_back();}
        self.cache.push_front(block);
        Ok(Some(value))
    }
}

fn patch(r:&mut Raster,centre:[i32;2],stride:i32,b:&mut Budget<'_>)->Result<Option<[[u8;4];25]>>{
    if centre[0]<2*stride||centre[1]<2*stride||centre[0]+2*stride>=r.extent[0]||centre[1]+2*stride>=r.extent[1]{return Ok(None)}
    let mut result=[[0;4];25];
    for y in 0..5{for x in 0..5{
        let Some(p)=r.pixel([centre[0]+(x as i32-2)*stride,centre[1]+(y as i32-2)*stride],b)?else{return Ok(None)};
        if p[3]<128{return Ok(None)} // Invisible RGB is not a motion witness.
        result[y*5+x]=p;
    }}
    let spread=result.iter().map(|p|(0..3).map(|k|p[k].abs_diff(result[12][k])as u32).sum::<u32>()).sum::<u32>();
    Ok((spread>=100).then_some(result))
}

fn score(a:&[[u8;4];25],z:&[[u8;4];25])->u32{
    a.iter().zip(z).map(|(a,z)|(0..4).map(|k|a[k].abs_diff(z[k])as u32).sum::<u32>()).sum()
}

fn best(a:&mut Raster,z:&mut Raster,point:[i32;2],b:&mut Budget<'_>)->Result<Option<([i32;2],u32)>>{
    let [w,h]=a.extent;
    // Resolution changes the lattice, not the retained screen coordinates.
    // Coarse matches merely seed the search; the final calculation always
    // uses consecutive original pixels and rejects nonunique alternatives.
    let mut stride=((w.max(h)as u32).div_ceil(32)).next_power_of_two()as i32;
    let mut seed=[0,0];
    let mut first=true;
    loop{
        let patch_stride=(stride/2).max(1);
        let source=patch(a,point,patch_stride,b)?;
        let mut top=(u32::MAX,[0,0]);
        let mut runner=u32::MAX;
        if let Some(known)=source{
            let radius=if first{8}else{4};
            let centre=seed.map(|n|n/stride*stride);
            for y in -radius..=radius{
                b.check()?;
                for x in -radius..=radius{
                    b.charge(250,0)?;
                    let shift=[centre[0]+x*stride,centre[1]+y*stride];
                    if shift[0].abs()>w/4||shift[1].abs()>h/4{continue;}
                    let Some(observed)=patch(z,[point[0]+shift[0],point[1]+shift[1]],patch_stride,b)?else{continue};
                    let value=score(&known,&observed);
                    if value<top.0{runner=top.0;top=(value,shift);}else{runner=runner.min(value);}
                }
            }
        }
        let unique=runner!=u32::MAX&&top.0<2400&&runner.saturating_sub(top.0)>=75;
        if stride==1{return Ok(unique.then_some((top.1,runner-top.0)))}
        if unique{seed=top.1;}
        first=false;
        stride/=2;
    }
}

pub(super) fn reciprocal(a:&mut Raster,z:&mut Raster,point:[i32;2],b:&mut Budget<'_>)->Result<Option<([f64;2],f64)>>{
    if a.extent!=z.extent{return Err("E_SHAPE: Motion frames must keep one original raster extent".into())}
    let Some((forward,margin))=best(a,z,point,b)?else{return Ok(None)};
    let target=[point[0]+forward[0],point[1]+forward[1]];
    let Some((back,inverse_margin))=best(z,a,target,b)?else{return Ok(None)};
    if (0..2).map(|i|(forward[i]+back[i]).abs()).sum::<i32>()>1{return Ok(None)}
    Ok(Some((std::array::from_fn(|i|(forward[i]-back[i])as f64*0.5/a.extent[i]as f64),
        margin.min(inverse_margin)as f64/100.)))
}

#[derive(Clone,Copy)]
struct Cell{x0:i32,y0:i32,x1:i32,y1:i32}
impl Cell{
    fn centre(self)->[i32;2]{[self.x0+(self.x1-self.x0)/2,self.y0+(self.y1-self.y0)/2]}
    fn children(self)->Option<[Self;4]>{
        let [x,y]=self.centre();
        // Five consecutive original pixels are the actual patch footprint;
        // refinements cannot meaningfully place independent centres closer
        // than that. This is source resolution, not a 4x4/32x32 quota.
        if (self.x1-self.x0)<10||(self.y1-self.y0)<10{return None}
        Some([Self{x0:self.x0,y0:self.y0,x1:x,y1:y},Self{x0:x,y0:self.y0,x1:self.x1,y1:y},
            Self{x0:self.x0,y0:y,x1:x,y1:self.y1},Self{x0:x,y0:y,x1:self.x1,y1:self.y1}])
    }
}
fn optional_resource(e:&dyn std::error::Error)->bool{
    ["E_RESOURCE","E_BUDGET","E_LIMIT"].iter().any(|prefix|e.to_string().starts_with(prefix))
}
fn refine(a:&mut Raster,z:&mut Raster,regions:u16,coarse:&[Option<[f64;2]>],margins:&[Option<f64>],
    roots:(&str,&str),per_interval:usize,remaining:usize,b:&mut Budget<'_>)->Result<(motion_adaptive::RasterInterval,bool)>{
    use motion_adaptive::{RasterAnchor,RasterInterval};
    let [w,h]=a.extent;
    let mut anchors=Vec::new();let mut queue=VecDeque::new();let mut seen=std::collections::BTreeSet::new();
    for k in 0..16{
        if regions&(1<<k)==0{continue;}
        let x=(k%4)as i32;let y=(k/4)as i32;
        let p=[w*(2*x+1)/8,h*(2*y+1)/8];
        if let(Some(displacement),Some(reciprocal_margin))=(coarse[k],margins[k]){
            seen.insert(p);anchors.push(RasterAnchor{origin_pixels:p,displacement,reciprocal_margin});
        }
        let cell=Cell{x0:w*x/4,y0:h*y/4,x1:w*(x+1)/4,y1:h*(y+1)/4};
        if let Some(children)=cell.children(){queue.extend(children);}
    }
    let baseline=anchors.len();
    let old_work=b.limits.work;let old_read=b.limits.read_bytes;
    // Leave the primary complete regional trajectory and later intervals
    // sufficient real budget. More available work, reads and memory allows
    // deeper refinement; no fixed point count or image rescaling.
    let denominator=(remaining.max(1)as u64).saturating_mul(3);
    let work_share=old_work.saturating_sub(b.work)/denominator;
    let read_share=old_read.saturating_sub(b.read_bytes)/denominator;
    let work_end=b.work.saturating_add(work_share);
    let read_end=b.read_bytes.saturating_add(read_share);
    b.limits.work=b.work.saturating_add(work_share/4*3);
    b.limits.read_bytes=read_end;
    let attempt=(||->Result<()>{
        while let Some(cell)=queue.pop_front(){
            b.check()?;
            if anchors.len().saturating_add(queue.len()).saturating_add(seen.len()).saturating_add(5)>per_interval{break;}
            let origin=cell.centre();
            if seen.insert(origin){
                if let Some((displacement,reciprocal_margin))=reciprocal(a,z,origin,b)?{
                    anchors.push(RasterAnchor{origin_pixels:origin,displacement,reciprocal_margin});
                }
            }
            // Breadth-first coverage of actual selected regions first,
            // then progressively finer local structure. Failed ambiguous
            // observations remain unknown, not zero motion.
            if let Some(children)=cell.children(){queue.extend(children);}
        }
        Ok(())
    })();
    b.limits.work=work_end;
    let verified=match attempt{
        Ok(())=>motion_adaptive::validate_interpolation(&anchors,a.extent,coarse,baseline,b),
        Err(ref e)if optional_resource(e.as_ref())=>motion_adaptive::validate_interpolation(&anchors,a.extent,coarse,baseline,b),
        Err(e)=>Err(e),
    };
    b.limits.work=old_work;b.limits.read_bytes=old_read;
    let (interpolation_accepted,heldout_count,grid_squared_error,adaptive_squared_error)=match verified{
        Ok(v)=>v,Err(e)if optional_resource(e.as_ref())=>{b.check()?;(false,0,0.,0.)},Err(e)=>return Err(e)
    };
    a.unchanged(b)?;z.unchanged(b)?;
    let expanded=anchors.len()>baseline;
    Ok((RasterInterval{source_raster_sha256:roots.0.into(),destination_raster_sha256:roots.1.into(),anchors,
        interpolation_accepted,heldout_count,grid_squared_error,adaptive_squared_error},expanded))
}

struct CycleTrace{
    origin:[i32;2],opening:[[u8;4];25],controls:Vec<[i64;2]>,margins:Vec<f64>,alive:bool,
}
fn half_step(delta:[f64;2],extent:[i32;2])->Result<[i64;2]>{
    let mut result=[0;2];
    for axis in 0..2{
        let exact=delta[axis]*2.*extent[axis]as f64;let rounded=exact.round();
        if !exact.is_finite()||(exact-rounded).abs()>1e-8||rounded.abs()>extent[axis]as f64/2.{
            return Err("E_INTEGRITY: actual reciprocal half-pixel material step".into());
        }
        result[axis]=rounded as i64;
    }
    Ok(result)
}
fn patch_sha(patch:&[[u8;4];25])->String{
    let mut hash=Sha256::new();for pixel in patch{hash.update(pixel);}
    format!("{:x}",hash.finalize())
}
/// Extra material tracking uses only available incremental work/read room;
/// the primary complete regional capture remains authoritative if sparse
/// refinement is interrupted or loses reversible local correspondence.
fn cycle_window<T>(remaining:usize,b:&mut Budget<'_>,work:impl FnOnce(&mut Budget<'_>)->Result<T>)->Result<Option<T>>{
    let old_work=b.limits.work;let old_read=b.limits.read_bytes;
    let share=(remaining.max(1)as u64).saturating_mul(4);
    b.limits.work=b.work.saturating_add(old_work.saturating_sub(b.work)/share);
    b.limits.read_bytes=b.read_bytes.saturating_add(old_read.saturating_sub(b.read_bytes)/share);
    let result=work(b);b.limits.work=old_work;b.limits.read_bytes=old_read;
    match result{Ok(v)=>Ok(Some(v)),Err(e)if optional_resource(e.as_ref())=>{b.check()?;Ok(None)},Err(e)=>Err(e)}
}
fn start_cycles(a:&mut Raster,field:&motion_adaptive::RasterInterval,room:usize,remaining:usize,b:&mut Budget<'_>)->Result<Vec<CycleTrace>>{
    let extent=a.extent;let mut traces=Vec::new();
    cycle_window(remaining,b,|b|{
        for anchor in &field.anchors{
            b.check()?;
            if traces.len()>=room{break;}
            let origin=anchor.origin_pixels;
            // Do not duplicate the original sixteen material trajectories.
            if (0..16).any(|k|origin==[extent[0]*(2*(k%4)+1)/8,extent[1]*(2*(k/4)+1)/8]){continue;}
            if let Some(first)=patch(a,origin,1,b)?{
                traces.push(CycleTrace{origin,opening:first,controls:vec![[0,0],half_step(anchor.displacement,extent)?],
                    margins:vec![anchor.reciprocal_margin],alive:true});
            }
        }
        Ok(())
    })?;
    Ok(traces)
}
fn advance_cycles(a:&mut Raster,z:&mut Raster,traces:&mut Vec<CycleTrace>,interval:usize,remaining:usize,b:&mut Budget<'_>)->Result<()>{
    let extent=a.extent;
    cycle_window(remaining,b,|b|{
        for path in traces.iter_mut(){
            b.check()?;
            if !path.alive{continue;}
            let prior=*path.controls.last().ok_or("E_INTEGRITY: adaptive material path")?;
            let point=std::array::from_fn(|axis|path.origin[axis]+(prior[axis]as f64/2.).round()as i32);
            if let Some((movement,margin))=reciprocal(a,z,point,b)?{
                let step=half_step(movement,extent)?;
                let position=[prior[0].checked_add(step[0]).ok_or("E_LIMIT: adaptive material X")?,
                    prior[1].checked_add(step[1]).ok_or("E_LIMIT: adaptive material Y")?];
                path.controls.push(position);path.margins.push(margin);
            }else{path.alive=false;}
        }
        Ok(())
    })?;
    // If optional admission stops part-way, any path without this actual
    // interval is no longer complete. Never recover one by interpolation.
    traces.retain(|path|path.alive&&path.margins.len()==interval);
    Ok(())
}
fn finish_cycles(last:&mut Raster,traces:Vec<CycleTrace>,intervals:usize,b:&mut Budget<'_>)->Result<Vec<motion_adaptive::PeriodicPath>>{
    let mut verified=Vec::new();
    cycle_window(1,b,|b|{
        for path in traces{
            if !path.alive||path.margins.len()!=intervals||path.controls.last()!=Some(&[0,0]){continue;}
            if let Some(closing)=patch(last,path.origin,1,b)?{
                if closing!=path.opening{continue;}
                let opening_patch_sha256=patch_sha(&path.opening);let closing_patch_sha256=patch_sha(&closing);
                verified.push(motion_adaptive::PeriodicPath{origin_pixels:path.origin,controls_half_pixels:path.controls,
                    reciprocal_margins:path.margins,opening_patch_sha256,closing_patch_sha256});
            }
        }
        Ok(())
    })?;
    last.unchanged(b)?;Ok(verified)
}
/// A pair of rasters is enough. An interval keeps its normalized results and
/// a complete driver's current material location, not the backing frames.
pub(super) fn observe(input:&[Value],descriptors:&[Value],dir:&Path,fps:u32,regions:u16,b:&mut Budget<'_>)->Result<(Motion,Value)>{
    observe_projected(input,descriptors,dir,fps,regions,None,false,false,b)
}
pub(super) fn observe_projected(input:&[Value],descriptors:&[Value],dir:&Path,fps:u32,regions:u16,mut projection:Option<&mut VideoProjection>,regional_cycle:bool,adaptive_coordination:bool,b:&mut Budget<'_>)->Result<(Motion,Value)>{
    if input.len()<4||input.len()!=descriptors.len()||regions==0||!(1..=240).contains(&fps){
        return Err("E_SHAPE: complete ordered original-resolution Motion roster".into());
    }
    let mut open=|i:usize,b:&mut Budget<'_>|{
        let hash=input[i]["sha256"].as_str().ok_or("E_TYPE: exact Motion original digest")?;
        if ["width","height"].iter().any(|axis|input[i][*axis]!=descriptors[i][*axis]){
            return Err("E_BINDING: original Motion extent differs from its preview reference".into());
        }
        Raster::open_with_projection(&descriptors[i],hash,i,dir,projection.as_deref_mut(),b)
    };
    let (mut previous,first)=open(0,b)?;
    let extent=previous.extent;
    let origin=|k:usize|[extent[0]*(2*(k%4)as i32+1)/8,extent[1]*(2*(k/4)as i32+1)/8];
    let mut first_patches:[Option<[[u8;4];25]>;16]=[None;16];
    if regional_cycle{
        let old_work=b.limits.work;let old_read=b.limits.read_bytes;
        b.limits.work=b.work.saturating_add(old_work.saturating_sub(b.work)/32);
        b.limits.read_bytes=b.read_bytes.saturating_add(old_read.saturating_sub(b.read_bytes)/32);
        let attempt=(||->Result<()>{
            for k in 0..16{if regions&(1<<k)!=0{first_patches[k]=patch(&mut previous,origin(k),1,b)?;}}
            Ok(())
        })();
        b.limits.work=old_work;b.limits.read_bytes=old_read;
        match attempt{Ok(())=>{},Err(e)if ["E_RESOURCE","E_BUDGET","E_LIMIT"].iter().any(|p|e.to_string().starts_with(p))=>{b.check()?;},Err(e)=>return Err(e)}
    }
    let mut evidence=vec![first];
    let mut adaptive_intervals=Vec::new();let mut adaptive_expanded=false;let mut adaptive_summary=Vec::new();
    // Owned JSON/record overhead is part of the actual retained model.
    let adaptive_room=b.limits.memory_bytes.min(b.limits.output_bytes.saturating_sub(b.output_bytes))/16;
    let per_interval=usize::try_from(adaptive_room/(input.len().max(1)as u64)/256).unwrap_or(usize::MAX);
    let cycle_room=usize::try_from(adaptive_room/(input.len().max(1)as u64)/128).unwrap_or(usize::MAX);
    let mut cycle_traces=Vec::new();

    let mut alive=[true;16];
    let mut position=[[0.;2];16];
    let mut half_pixel_position=[[0i64;2];16];
    let mut paths:[Vec<[f64;2]>;16]=std::array::from_fn(|_|vec![[0.;2]]);
    let mut tracks=Vec::new();
    let mut phase=vec![0.];
    let mut speeds=Vec::new();
    let mut uncertain=Vec::new();
    let mut groups=Vec::new();
    let mut total=0.;
    let sizes=extent.map(f64::from);
    for i in 1..input.len(){
        let (mut current,descriptor)=open(i,b)?;
        if current.extent!=extent{return Err("E_SHAPE: Motion frames changed original raster extent".into())}
        let mut supported=0;
        let mut used=0;
        let mut energy=0.;
        let mut vectors=vec![None;16];
        let mut margins=vec![None;16];
        for k in 0..16{
            b.charge(128,0)?;
            let centre=origin(k);
            let measured=reciprocal(&mut previous,&mut current,centre,b)?;
            supported+=usize::from(measured.is_some());
            if regions&(1<<k)==0{continue;}
            if let Some(([x,y],margin))=measured{
                used+=1;energy+=x*x+y*y;vectors[k]=Some([x,y]);margins[k]=Some(margin);
            }
            if !alive[k]{continue}
            let point=std::array::from_fn(|axis|centre[axis]+(position[k][axis]*sizes[axis]).round()as i32);
            let path_step=if point==centre{measured}else{reciprocal(&mut previous,&mut current,point,b)?};
            if let Some((movement,_))=path_step{
                for axis in 0..2{
                    position[k][axis]+=movement[axis];
                    if regional_cycle{
                        let step=(movement[axis]*sizes[axis]*2.).round()as i64;
                        half_pixel_position[k][axis]=half_pixel_position[k][axis].checked_add(step).ok_or("E_LIMIT: exact Motion path displacement")?;
                    }
                }
                paths[k].push(position[k]);
            }else{alive[k]=false;}
        }
        if adaptive_coordination{
            let source=evidence.last().and_then(|v|v["rasterSha256"].as_str()).ok_or("E_INTEGRITY: previous exact adaptive raster root")?;
            let destination=descriptor["rasterSha256"].as_str().ok_or("E_INTEGRITY: next exact adaptive raster root")?;
            let (field,expanded)=refine(&mut previous,&mut current,regions,&vectors,&margins,(source,destination),per_interval,input.len()-i,b)?;
            adaptive_expanded|=expanded;
            if expanded{
                let mut summaries=Vec::new();
                // A regional clock may use the actual observed motion of
                // subregion samples even when its centre is ambiguous or
                // stationary. Retain the real location of each fallback,
                // never relabel it as an observed centre.
                let mut refined_energy=0.;let mut refined_regions=0usize;
                b.charge((field.anchors.len()as u64).checked_mul(16*32).ok_or("E_LIMIT: adaptive regional aggregation")?,0)?;
                for k in 0..16{
                    if regions&(1<<k)==0{continue;}
                    let centre=origin(k);
                    let samples=field.anchors.iter().filter(|a|{
                        let x=(a.origin_pixels[0]as i64*4/extent[0]as i64)as usize;
                        let y=(a.origin_pixels[1]as i64*4/extent[1]as i64)as usize;
                        y*4+x==k
                    }).collect::<Vec<_>>();
                    if samples.is_empty(){continue;}
                    refined_regions+=1;
                    refined_energy+=samples.iter().map(|a|a.displacement.iter().map(|v|v*v).sum::<f64>()).sum::<f64>()/samples.len()as f64;
                    if vectors[k].is_none(){
                        let closest=samples.into_iter().min_by_key(|a|{
                            let dx=a.origin_pixels[0]as i64-centre[0]as i64;let dy=a.origin_pixels[1]as i64-centre[1]as i64;
                            dx*dx+dy*dy
                        }).unwrap();
                        vectors[k]=Some(closest.displacement);margins[k]=Some(closest.reciprocal_margin);
                        summaries.push(json!({"region":k,"actualOriginPixels":closest.origin_pixels,"centreObserved":false}));
                    }
                }
                if refined_regions>0{energy=refined_energy;used=refined_regions;}
                supported=supported.max(field.anchors.len());
                if !summaries.is_empty(){adaptive_summary.push(json!({"interval":i-1,"summaries":summaries}));}
            }
            if i==1&&expanded{
                cycle_traces=start_cycles(&mut previous,&field,cycle_room,input.len()-i,b)?;
            }else if i>1&&!cycle_traces.is_empty(){
                advance_cycles(&mut previous,&mut current,&mut cycle_traces,i,input.len()-i,b)?;
            }
            adaptive_intervals.push(field);
        }
        if supported<2||used==0{
            return Err("E_INCONCLUSIVE: not enough reversible original-pixel Motion in an interval".into());
        }
        previous.unchanged(b)?;current.unchanged(b)?;
        groups.push(motion_match::coordination_radius(&vectors,&margins,2./sizes[0].min(sizes[1]),b)?);
        let speed=libm::sqrt(energy/used as f64);
        total+=speed;phase.push(total);speeds.push(speed*fps as f64);
        uncertain.push(regions.count_ones()as usize-used);tracks.push(vectors);
        evidence.push(descriptor);
        previous=current;
    }
    previous.unchanged(b)?;
    if total<=0.{return Err("E_INCONCLUSIVE: no measurable movement in original frames".into());}
    for v in &mut phase{*v/=total;}
    let closed=evidence.first().zip(evidence.last()).is_some_and(|(first,last)|
        first["sha256"]==last["sha256"]&&first["rasterSha256"]==last["rasterSha256"]);
    let raster_closed=regional_cycle&&evidence.first().zip(evidence.last()).is_some_and(|(first,last)|first["rasterSha256"]==last["rasterSha256"]);
    let mut seam=[false;16];
    if regional_cycle&&!raster_closed&&!closed{
        let old_work=b.limits.work;let old_read=b.limits.read_bytes;
        b.limits.work=b.work.saturating_add(old_work.saturating_sub(b.work)/16);
        b.limits.read_bytes=b.read_bytes.saturating_add(old_read.saturating_sub(b.read_bytes)/16);
        let attempt=(||->Result<()>{
            for k in 0..16{
                if !alive[k]||half_pixel_position[k]!=[0,0]||paths[k].len()!=input.len(){continue}
                let Some(first)=first_patches[k]else{continue};
                // Exact coordinate and byte-equal original material patch at
                // the seam; no whole-raster equality or physical contact.
                if let Some(last)=patch(&mut previous,origin(k),1,b)?{seam[k]=first==last;}
            }Ok(())
        })();
        b.limits.work=old_work;b.limits.read_bytes=old_read;
        match attempt{Ok(())=>{},Err(e)if ["E_RESOURCE","E_BUDGET","E_LIMIT"].iter().any(|p|e.to_string().starts_with(p))=>{b.check()?;},Err(e)=>return Err(e)}
        previous.unchanged(b)?;
    }
    let mut drivers=serde_json::Map::new();
    let mut periodic=0usize;
    for k in 0..16{
        if !alive[k]||regions&(1<<k)==0||paths[k].len()!=input.len(){continue}
        let name=format!("screen/{}/{}",k/4,k%4);
        let exact_cycle=regional_cycle&&half_pixel_position[k]==[0,0]&&(closed||raster_closed||seam[k]);
        if exact_cycle{
            // Reciprocal measurements are exact half-pixel displacements.
            // Their integer sum is zero; erase only floating summation drift
            // from the closing point, not any observed interior control.
            *paths[k].last_mut().unwrap()=[0.,0.];
        }
        let driver=path_driver_extent(&name,origin(k),&paths[k],fps,closed||raster_closed||exact_cycle,extent);
        if driver["basis"]=="observed-periodic-hermite"{periodic+=1;}
        drivers.insert(name,driver);
    }
    let regional_only=regional_cycle&&!closed&&!raster_closed;
    let complete=!drivers.is_empty()&&periodic==drivers.len()&&(!regional_only||drivers.len()==regions.count_ones()as usize);
    let coupling=if adaptive_coordination&&adaptive_summary.is_empty(){coupled::fit(&tracks,b)?}else{None};
    let periodic_paths=if cycle_traces.is_empty(){Vec::new()}else{finish_cycles(&mut previous,cycle_traces,input.len()-1,b)?};
    let mut adaptive_anchors=adaptive_expanded.then(||RasterAnchors{schema:"asterion.k06-adaptive-original-anchors/1".into(),extent,
        intervals:adaptive_intervals,periodic_paths,periodic_validation:None});
    if let Some(bank)=&mut adaptive_anchors{
        if !bank.periodic_paths.is_empty(){
            let validation=cycle_window(1,b,|b|bank.validate_periodic_spatial(&tracks,b))?;
            bank.periodic_validation=validation;
            // These are actual complete material paths and exact seams, not
            // independently inferred identities or a forced regional cycle.
            for path in &bank.periodic_paths{
                b.charge((path.controls_half_pixels.len()as u64).checked_mul(64).ok_or("E_LIMIT: adaptive cyclic driver extent")?,0)?;
                let name=format!("screen/point/{}/{}",path.origin_pixels[0],path.origin_pixels[1]);
                let controls=path.controls_half_pixels.iter().map(|p|std::array::from_fn(|axis|p[axis]as f64/(2.*extent[axis]as f64))).collect::<Vec<_>>();
                let driver=path_driver_extent(&name,path.origin_pixels,&controls,fps,true,extent);
                if driver["basis"]!="observed-periodic-hermite"{return Err("E_INTEGRITY: verified adaptive cycle export".into());}
                drivers.insert(name,driver);periodic+=1;
            }
        }
    }
    let motion=Motion{kind:"Motion".into(),fps,tracks,phase,correspondence:Some(2),cycle:complete.then_some(true),coupling,adaptive_anchors};
    motion.validate()?;
    let events=events::describe(&motion,b)?;
    b.check()?;
    let mut report=json!({"motion":{"activity":events,"drivers":drivers,"regionMask":regions,"phase":motion.phase,
        "rmsSpeed":speeds,"unresolvedTiles":uncertain,"coordination":groups,"clockHz":fps,
        "frame":"normalised screen","scope":"regional clocks and complete screen paths, no inferred anatomical correspondences",
        "cycle":{"sameSourceEndpoint":closed,"periodicDrivers":periodic,"allDriversPeriodic":complete,
            "observedFrames":input.len(),"playedFrames":input.len()-usize::from(closed||raster_closed),
            "seam":"matching controls and first derivatives required","physicalContact":"unknown"},
        "correspondence":{"schema":TRANSPORT,"sourceExtent":extent,"finalSample":"consecutive original pixels",
            "roundTripTolerancePixels":1,"previewUsedAsEvidence":false,"rasters":evidence}},
        "independentQuality":"unevaluated"});
    if let Some(adaptive)=&motion.adaptive_anchors{
        report["motion"]["adaptiveOriginalAnchors"]=json!({"schema":adaptive.schema,"sourceExtent":extent,
            "anchorsPerInterval":adaptive.intervals.iter().map(|row|row.anchors.len()).collect::<Vec<_>>(),
            "spatialValidation":adaptive.intervals.iter().map(|row|json!({"accepted":row.interpolation_accepted,"heldout":row.heldout_count,
                "regionalSquaredError":row.grid_squared_error,"adaptiveSquaredError":row.adaptive_squared_error})).collect::<Vec<_>>(),
            "originalResolution":true,"denseFlowEstablished":false,"sameCaptureHeldout":true,"anatomicalIdentityEstablished":false,"regionalFallbacks":adaptive_summary,
            "verifiedPeriodicMaterialPaths":adaptive.periodic_paths.len(),"periodicSpatialValidation":adaptive.periodic_validation,
            "periodicPathEvidence":"complete reciprocal half-pixel path and byte-equal opening/closing original patch",
            "wholeRasterClosureInferredFromAdaptivePaths":false});
    }
    if let Some(relations)=&motion.coupling{
        report["motion"]["adaptiveRegionalCoupling"]=json!({"schema":"asterion.k06-regional-vector-coupling/1","relations":relations,
            "training":"disjoint early and late reciprocal intervals of same original","independentCapture":false,
            "causalityEstablished":false,"physicalIdentityEstablished":false,"marginalObservationsPreserved":true});
    }
    if regional_cycle{
        report["motion"]["cycle"]["identicalOriginalRasterEndpoint"]=json!(raster_closed);
        report["motion"]["cycle"]["regionalClosureOnly"]=json!(regional_only&&complete);
        report["motion"]["cycle"]["exactRegionalSeam"]=json!({"schema":"asterion.motion-local-exact-seam/1",
            "halfPixelDisplacement":half_pixel_position,"originalPatchEquality":seam,"patchExtent":[5,5],
            "wholeRasterEqualityInferredFromRegions":false,"sameMaterialContactEstablished":false});
    }
    Ok((motion,report))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn video_projection_samples_exact_original_coordinates_across_digest_blocks()->Result<()>{
        let mut raw=Vec::new();for y in 0..4{for x in 0..6{raw.extend([x*20,y*30,120,255]);}}
        let mut pool=Pool::new(3,2,6,4).unwrap();
        for block in raw.chunks(20){pool.add(block)?;}
        let values=pool.finish()?;
        assert_eq!(values.len(),24);
        for (i,x)in [1u8,3,5,1,3,5].into_iter().enumerate(){assert!((values[i]-(x as f32*20./127.5-1.)).abs()<1e-6)}
        for (i,y)in [1u8,1,1,3,3,3].into_iter().enumerate(){assert!((values[6+i]-(y as f32*30./127.5-1.)).abs()<1e-6)}
        Ok(())
    }

    use crate::operative::Limits;
    use std::sync::atomic::{AtomicBool,Ordering};

    // Each 4×4 block keeps exactly the same channel sums, while its original
    // texel moves between columns. A real 32×32 area projection cannot see it.
    fn fine(dx:i32,dy:i32)->Vec<u8>{
        let mut bytes=Vec::new();
        for y in 0..128i32{for x in 0..128i32{
            let i=(x/4+y/4*32)as u32;
            let v=i.wrapping_mul(0x9e3779b9).rotate_left(17);
            let [r,g,b,_]=(v^(v>>13)).wrapping_mul(0x7feb352d).to_le_bytes();
            // Each moving dot is on the block's first row or column,
            // outside the centred bilinear sample as well as preserving
            // the four-by-four box sum.
            let dot=x%4==dx&&y%4==dy;
            let pixel=if dot{[r,g,b,255]}else{[32,32,32,255]};
            bytes.extend_from_slice(&pixel);
        }}
        bytes
    }
    fn preview(raw:&[u8])->Vec<u8>{
        let mut out=Vec::new();
        for y in 0..32{for x in 0..32{
            for c in 0..4{
                let mut sum=0u32;
                for v in 0..4{for u in 0..4{sum+=u32::from(raw[4*((4*y+v)*128+4*x+u)+c]);}}
                out.push((sum/16)as u8);
            }
        }}
        out
    }
    fn bilinear_preview(raw:&[u8])->Vec<u8>{
        let mut out=Vec::new();
        for y in 0..32{for x in 0..32{for c in 0..4{
            let sum=(1..=2).flat_map(|j|(1..=2).map(move |i|raw[((y*4+j)*128+x*4+i)*4+c]as u16)).sum::<u16>();
            out.push((sum/4)as u8);
        }}}
        out
    }
    fn roster(dir:&Path,frames:&[Vec<u8>])->Result<(Vec<Value>,Vec<Value>)>{
        std::fs::create_dir_all(dir)?;
        let mut previews=Vec::new();
        let mut sources=Vec::new();
        for (i,pixels) in frames.iter().enumerate(){
            let file=dir.join(format!("frame-{i}.rgba"));
            std::fs::write(&file,pixels)?;
            let original=crate::owned_codec::png(pixels,128,128)?;
            let digest=format!("{:x}",Sha256::digest(original));
            let raster=format!("{:x}",Sha256::digest(pixels));
            previews.push(json!({"sha256":digest,"width":128,"height":128}));
            sources.push(json!({"ordinal":i,"sha256":digest,
                "rasterSha256":raster,"bytes":pixels.len(),"width":128,"height":128}));
        }
        Ok((previews,sources))
    }

    fn held(root:&Path,source:&str)->Result<PathBuf>{
        let receiver=root.join("receiver.asterion");
        std::fs::write(&receiver,b"fixture held E09 locator; authority checks are outside this algorithm scope")?;
        let capsule="private-stage-v2-00000000-0000-4000-8000-000000000001";
        let base=root.join(PRIVATE_ROOT);
        let stage=base.join(capsule).join(source);
        std::fs::create_dir_all(&stage)?;
        std::fs::write(base.join(format!("{capsule}.hold")),b"")?;
        let exact=json!({"capsule":capsule,"source":source});
        assert!(scope(&receiver,&json!({"capsule":"../elsewhere","source":source})).is_err());
        assert!(scope(&receiver,&json!({"capsule":capsule,"source":source,"path":stage})).is_err());
        scope(&receiver,&exact)
    }

    #[test]fn reproduces_fine_motion_hidden_in_identical_32_pixel_projection()->Result<()>{
        let dir=tempfile::tempdir()?;
        let root=dir.path().canonicalize()?;
        let horizontal=[0,1,2,1,0].map(|i|fine(i,0));
        let vertical=[0,1,2,1,0].map(|i|fine(0,i));
        let legacy=horizontal.iter().map(|pixels|preview(pixels)).collect::<Vec<_>>();
        let identical=vertical.iter().map(|pixels|preview(pixels)).collect::<Vec<_>>();
        assert_eq!(legacy,identical);
        assert!(legacy.iter().all(|v|v==&legacy[0]));
        let actual_preview=bilinear_preview(&horizontal[0]);
        assert!(horizontal.iter().chain(&vertical).all(|p|bilinear_preview(p)==actual_preview));
        let cancel=AtomicBool::new(false);
        let budget=||Budget::new(Limits{work:800_000_000,read_bytes:512<<20,..Limits::default()},&cancel);
        let actual_views=vec![actual_preview;horizontal.len()];
        assert!(super::super::observe(&legacy,24,true,0x0660,&mut budget()).is_err());
        assert!(super::super::observe(&actual_views,24,true,0x0660,&mut budget()).is_err());
        for (frames,axis,stage) in [
            (horizontal,0,"motion-source-00000000-0000-4000-8000-000000000001"),
            (vertical,1,"motion-source-00000000-0000-4000-8000-000000000002"),
        ]{
            let stage=held(&root,stage)?;
            let (roots,refs)=roster(&stage,&frames)?;
            let (law,report)=observe(&roots,&refs,&stage,24,0x0660,&mut budget())?;
            assert_eq!(law.correspondence,Some(2));
            assert_eq!(report["motion"]["correspondence"]["sourceExtent"],json!([128,128]));
            assert_eq!(report["motion"]["correspondence"]["previewUsedAsEvidence"],false);
            assert_eq!(report["motion"]["cycle"]["playedFrames"],4);
            let tracked=law.tracks[0].iter().flatten().collect::<Vec<_>>();
            assert!(tracked.len()>=2,"{report}");
            for step in tracked{
                assert_eq!(step[axis],1./128.);
                assert_eq!(step[1-axis],0.);
            }
            assert!(law.tracks[0][0].is_none());
            let evidence=report["motion"]["correspondence"]["rasters"].as_array().unwrap();
            assert!(evidence.iter().zip(&refs).all(|(v,reference)|v.get("path").is_none()&&
                v["sha256"]==reference["sha256"]&&v["rasterSha256"]==reference["rasterSha256"]&&v["sha256"]!=v["rasterSha256"]));
            let row=json!({"profile":"K06","namespace":"fixture","revision":"exact","strength":1.,"model":law});
            let (fps,positions)=super::super::scene_motion(&[&row],&mut budget())?;
            assert_eq!(fps,24);assert_eq!(positions.len(),5);
            assert_eq!(positions[1][axis+1],1./128.);assert_eq!(positions[1][2-axis],0.);
            let mut older=row.clone();older["namespace"]=json!("legacy");older["model"]["correspondence"]=json!(1);
            assert!(super::super::scene_motion(&[&row,&older],&mut budget()).err().unwrap().to_string().contains("evidence versions"));
        }
        Ok(())
    }

    #[test]fn independently_closed_local_motion_remains_distinct_from_whole_frame_loop()->Result<()>{
        let dir=tempfile::tempdir()?;let root=dir.path().canonicalize()?;
        let mut frames=[0,1,2,1,0].map(|i|fine(i,0));
        frames[4][0]^=1; // outside selected central material regions
        let stage=held(&root,"motion-source-00000000-0000-4000-8000-000000000004")?;
        let(roots,refs)=roster(&stage,&frames)?;
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(Limits{work:800_000_000,read_bytes:512<<20,..Limits::default()},&cancel);
        let(law,report)=observe_projected(&roots,&refs,&stage,24,0x0660,None,true,false,&mut budget)?;
        assert_eq!(report["motion"]["cycle"]["sameSourceEndpoint"],false);
        assert_eq!(report["motion"]["cycle"]["identicalOriginalRasterEndpoint"],false);
        assert_eq!(report["motion"]["cycle"]["playedFrames"],5);
        let seam=&report["motion"]["cycle"]["exactRegionalSeam"];
        assert!(seam["originalPatchEquality"].as_array().unwrap().iter().any(|v|v==true));
        if law.cycle==Some(true){assert_eq!(report["motion"]["cycle"]["regionalClosureOnly"],true);}
        assert_eq!(seam["wholeRasterEqualityInferredFromRegions"],false);
        Ok(())
    }

    #[test]fn static_control_changed_raster_and_cancel_never_deliver_evidence()->Result<()>{
        let dir=tempfile::tempdir()?;
        let root=dir.path().canonicalize()?;
        let fixed=(0..4).map(|_|fine(0,0)).collect::<Vec<_>>();
        let stage=held(&root,"motion-source-00000000-0000-4000-8000-000000000003")?;
        let (mut roots,mut refs)=roster(&stage,&fixed)?;
        let cancel=AtomicBool::new(false);
        let budget=||Budget::new(Limits{work:800_000_000,read_bytes:512<<20,..Limits::default()},&cancel);
        assert!(observe(&roots,&refs,&stage,24,0x0660,&mut budget()).err().unwrap().to_string().contains("no measurable movement"));
        let mut bounded=Budget::new(Limits{work:800_000_000,read_bytes:80<<10,..Limits::default()},&cancel);
        assert!(observe(&roots,&refs,&stage,24,0x0660,&mut bounded).err().unwrap().to_string().contains("RESOURCE_EXHAUSTED"));
        assert!(bounded.read_bytes>=65536&&bounded.read_bytes<=80<<10);
        roots[1]["width"]=json!(64);
        assert!(observe(&roots,&refs,&stage,24,0x0660,&mut budget()).err().unwrap().to_string().contains("extent differs"));
        roots[1]["width"]=json!(128);
        let value=refs[1]["rasterSha256"].clone();
        refs[1]["rasterSha256"]=json!("0".repeat(64));
        assert!(observe(&roots,&refs,&stage,24,0x0660,&mut budget()).err().unwrap().to_string().contains("raster SHA changed"));
        refs[1]["rasterSha256"]=value;
        let (raster,_)=Raster::open(&refs[1],roots[1]["sha256"].as_str().unwrap(),1,&stage,&mut budget())?;
        let mut source=std::fs::OpenOptions::new().append(true).open(stage.join("frame-1.rgba"))?;
        std::io::Write::write_all(&mut source,&[0])?;
        assert!(raster.unchanged(&budget()).err().unwrap().to_string().contains("changed while tracking"));
        cancel.store(true,Ordering::Release);
        assert!(observe(&roots,&refs,&stage,24,0x0660,&mut budget()).err().unwrap().to_string().contains("CANCELLED"));
        Ok(())
    }
}
