//! E04 learned sequence windows. The ordinary produce/animation operation
//! and all existing revisions keep their old semantics. Use *only* the
//! enrolled E04 context, still encoder, temporal fields and decoder; the
//! host can sequence windows but cannot supply a graph or replace weights.
use super::*;
use sha2::{Digest as _, Sha256};
#[path="native_animation_camera.rs"]mod camera;
#[path="native_animation_writing.rs"]mod writing;
#[path="native_animation_seam.rs"]mod seam;
#[path="native_animation_transport.rs"]mod transport;
#[path="native_animation_motion_specialist.rs"]mod motion_specialist;
#[path="native_animation_boundary_motion.rs"]mod boundary_motion;
#[path="native_animation_key_residual.rs"]mod key_residual;
#[path="native_animation_general_rig.rs"]mod general_rig;
#[path="native_authored_screen_motion.rs"]mod authored_screen;

const REGIONAL_RECORD:u64=280;
const REGIONAL_PAGE_INTERVALS:usize=1024;
const REGIONAL_PAGE:u64=REGIONAL_RECORD*REGIONAL_PAGE_INTERVALS as u64;
type RegionalTrack=[Option<[f64;2]>;16];

// Holds one physical page per selected source, never an entire trajectory.
// Each retained reader already belongs to the exact preserved native session.
struct RegionalLawReader{
    source:super::PackageSnapshot,resource:Value,plan:Option<super::ResourceReadPlan>,pin:Value,key:String,
    bytes:u64,page:Vec<u8>,start:u64,held_bytes:u64,_memory:super::memory::Reservation,
}
impl RegionalLawReader{
    fn load(&mut self,index:usize,b:&mut Budget<'_>)->Result<&[u8]>{
        let at=u64::try_from(index)?.checked_mul(REGIONAL_RECORD).filter(|v|*v<self.bytes).ok_or("E_RANGE: observed Motion interval")?;
        let first=at/REGIONAL_PAGE*REGIONAL_PAGE;
        if first!=self.start{
            self.page.clear();
            let end=first+(self.bytes-first).min(REGIONAL_PAGE);
            self.page=match self.plan.as_ref(){Some(plan)=>plan.read(first,end,b),None=>super::read_resource(&self.source,&self.resource,first,end,b)}?;
            if self.page.len()as u64!=end-first{return Err("E_INTEGRITY: complete Motion interval page".into())}
            self.start=first;
        }
        Ok(&self.page)
    }
    fn interval(&mut self,index:usize,b:&mut Budget<'_>)->Result<(f64,RegionalTrack)>{
        self.load(index,b)?;
        let i=usize::try_from(u64::try_from(index)?.checked_mul(REGIONAL_RECORD).ok_or("E_LIMIT: Motion interval offset")?-self.start)?;
        let data=self.page.get(i..i+REGIONAL_RECORD as usize).ok_or("E_INTEGRITY: exact Motion interval record")?;
        let phase=f64::from_le_bytes(data[..8].try_into()?);
        if !phase.is_finite()||phase<0.||phase>1.{return Err("E_RANGE: signed Motion phase".into())}
        let mut track=[None;16];
        for (slot,cell) in track.iter_mut().zip(data[8..].chunks_exact(17)){
            match cell[0]{
                0 if cell[1..].iter().all(|v|*v==0)=>{},
                1=>{let a=f64::from_le_bytes(cell[1..9].try_into()?);let z=f64::from_le_bytes(cell[9..17].try_into()?);
                    if !a.is_finite()||!z.is_finite()||a.abs()>0.25||z.abs()>0.25{return Err("E_RANGE: regional Motion sample".into())}
                    *slot=Some([a,z]);},
                _=>return Err("E_INTEGRITY: unknown Motion interval evidence".into())
            }
        }
        if track.iter().all(Option::is_none){return Err("E_INTEGRITY: empty retained Motion sample".into())}
        Ok((phase,track))
    }
}

// For more than one source the old compose() rebuilds cumulative phase from
// the exact union of regional vectors. Keep the same ordered floating sum,
// but only retain a cumulative prefix at each physical page boundary.
pub(super) struct RegionalCustody{key:String,total:f64,prefix:Vec<f64>}
impl RegionalCustody{
    pub(super) fn bytes(&self)->Result<u64>{
        (self.prefix.capacity()as u64).checked_mul(8).and_then(|v|v.checked_add(self.key.capacity()as u64+128))
            .ok_or_else(||"E_LIMIT: retained Motion regional phase index".into())
    }
}
fn union_interval(readers:&mut [RegionalLawReader],i:usize,b:&mut Budget<'_>)->Result<RegionalTrack>{
    let mut union=[None;16];
    for reader in readers{
        b.charge(32,0)?;
        let (_,source)=reader.interval(i,b)?;
        for (k,(dst,src)) in union.iter_mut().zip(source).enumerate(){
            match (*dst,src){
                (Some(a),Some(z)) if a!=z=>return Err(format!("E_CONFLICT: Motion disagrees at interval {}, row {}, column {}. Choose matching movement or separate regions.",i+1,k/4+1,k%4+1).into()),
                (None,Some(_))=>*dst=src,
                _=>{},
            }
        }
    }
    Ok(union)
}
fn regional_energy(track:&RegionalTrack)->f64{
    let mut energy=0.;let mut n=0;
    for [x,y] in track.iter().flatten(){energy+=x*x+y*y;n+=1;}
    libm::sqrt(energy/n as f64)
}

struct CyclicMaterialReader{
    source:super::PackageSnapshot,resource:Value,plan:Option<super::ResourceReadPlan>,
    bytes:u64,path_bytes:u64,count:u64,paths:usize,extent:[i32;2],page:Vec<u8>,start:u64,
    scan:Option<Sha256>,held:u64,_memory:super::memory::Reservation,
}
impl CyclicMaterialReader{
    fn raw<const N:usize>(&mut self,at:u64,b:&mut Budget<'_>)->Result<[u8;N]>{
        if at.checked_add(N as u64).is_none_or(|n|n>self.bytes){return Err("E_RANGE: cyclic material source record".into())}
        let mut output=[0u8;N];let mut done=0usize;
        while done<N{
            let pos=at+done as u64;let first=pos/(1<<20)*(1<<20);
            if first!=self.start{
                b.check()?;let end=first+(self.bytes-first).min(1<<20);
                self.page=match self.plan.as_ref(){Some(plan)=>plan.read(first,end,b),None=>super::read_resource(&self.source,&self.resource,first,end,b)}?;
                if self.page.len()as u64!=end-first{return Err("E_INTEGRITY: exact cyclic material page".into())}
                if let Some(hash)=self.scan.as_mut(){hash.update(&self.page);}
                self.start=first;
            }
            let offset=(pos-first)as usize;let n=(N-done).min(self.page.len()-offset);
            output[done..done+n].copy_from_slice(&self.page[offset..offset+n]);done+=n;
        }
        Ok(output)
    }
    fn base(&self,path:usize)->Result<u64>{
        if path>=self.paths{return Err("E_RANGE: cyclic material path".into())}
        (path as u64).checked_mul(self.path_bytes).ok_or_else(||"E_LIMIT: cyclic material path offset".into())
    }
    fn header(&mut self,path:usize,b:&mut Budget<'_>)->Result<[u8;88]>{self.raw(self.base(path)?,b)}
    fn origin(&mut self,path:usize,b:&mut Budget<'_>)->Result<[i32;2]>{
        let h=self.raw::<8>(self.base(path)?,b)?;Ok([i32::from_le_bytes(h[..4].try_into()?),i32::from_le_bytes(h[4..].try_into()?)])
    }
    fn sample(&mut self,path:usize,frame:usize,b:&mut Budget<'_>)->Result<([i64;2],f64)>{
        if frame as u64>self.count{return Err("E_RANGE: cyclic source control".into())}
        let at=self.base(path)?.checked_add(88).and_then(|n|n.checked_add((frame as u64).checked_mul(24)?)).ok_or("E_LIMIT: cyclic control offset")?;
        let row=self.raw::<24>(at,b)?;
        Ok(([i64::from_le_bytes(row[..8].try_into()?),i64::from_le_bytes(row[8..16].try_into()?)],f64::from_le_bytes(row[16..].try_into()?)))
    }
    fn verify(&mut self,expected:&str,b:&mut Budget<'_>)->Result<()>{
        self.scan=Some(Sha256::new());self.start=u64::MAX;
        let mut origins=std::collections::BTreeSet::new();
        let count=usize::try_from(self.count)?;
        for path in 0..self.paths{
            b.check()?;let header=self.header(path,b)?;
            let origin=[i32::from_le_bytes(header[..4].try_into()?),i32::from_le_bytes(header[4..8].try_into()?)];
            let displacement=[f64::from_le_bytes(header[72..80].try_into()?),f64::from_le_bytes(header[80..88].try_into()?)];
            if !origins.insert(origin)||header[8..40]!=header[40..72]||displacement.iter().any(|n|!n.is_finite()||n.abs()>0.25){
                return Err("E_INTEGRITY: exact cyclic opening anchor and material seam".into())
            }
            let mut previous=[0i64;2];
            for i in 0..=count{
                b.charge(1,0)?;let (point,margin)=self.sample(path,i,b)?;
                if (i==0||i==count)&&point!=[0,0]||i<count&&(!margin.is_finite()||margin<=0.)||i==count&&margin.to_bits()!=0{
                    return Err("E_INTEGRITY: complete cyclic material control and reciprocal margin".into())
                }
                for axis in 0..2{
                    let pos=(origin[axis]as i64).checked_mul(2).and_then(|n|n.checked_add(point[axis])).ok_or("E_LIMIT: cyclic original coordinate")?;
                    if pos<0||pos>=2*self.extent[axis]as i64||
                        i>0&&point[axis].checked_sub(previous[axis]).is_none_or(|n|n.unsigned_abs()>self.extent[axis]as u64/2)||
                        i==1&&(displacement[axis]*2.*self.extent[axis]as f64-point[axis]as f64).abs()>1e-8{
                        return Err("E_INTEGRITY: exact cyclic material source path".into())
                    }
                }
                previous=point;
            }
        }
        if format!("{:x}",self.scan.take().ok_or("E_INTEGRITY: cyclic material source hash")?.finalize())!=expected{
            return Err("E_INTEGRITY: complete signed cyclic material source".into())
        }
        Ok(())
    }
}
impl NativeSession{
    pub(crate) fn retained_rig_cycle_law(&self,q:&Value,b:&mut Budget<'_>,cancel:&AtomicBool)->Result<(Vec<u8>,Value)>{
        let memory=self.available_memory()?.min(b.limits.memory_bytes);
        let reservation=self.reserve_external(memory)?;
        let out=general_rig::retained_cycle_law(q,b,memory,cancel);
        drop(reservation);out
    }
}
fn positive(v:&Value)->Result<usize>{
    Ok(usize::try_from(v.as_u64().filter(|n|*n>0).ok_or("E_SHAPE: positive Animation dimension")?)?)
}
fn product(axes:&[usize])->Result<usize>{
    Ok(axes.iter().try_fold(1usize,|x,&y|x.checked_mul(y)).ok_or("E_LIMIT: Animation window extent")?)
}
/// The movie pass indexes already retained PNGs and audio; it does not
/// allocate the renderer's full latent/frame workspace.
fn movie_index_reserve(frames:usize, signed_limit:u64)->Result<u64>{
    let bytes=product(&[frames,512])?.checked_add(65536).ok_or("E_LIMIT: animation sample metadata")?;
    let bytes=u64::try_from(bytes)?;
    if bytes>signed_limit{return Err("E_RESOURCE_EXHAUSTED: Animation movie sample index".into())}
    Ok(bytes)
}
fn finite(v:&Value)->Result<f64>{
    v.as_f64().filter(|v|v.is_finite()).ok_or_else(||"E_NUMERIC: non-finite Animation sample".into())
}
fn encode(v:&[u8])->String{
    let digits=b"0123456789abcdef";
    let mut out=String::with_capacity(v.len()*2);
    for &byte in v{out.push(digits[(byte>>4)as usize]as char);out.push(digits[(byte&15)as usize]as char);}
    out
}
// Exact little-endian binary32 wire for a spatial tile of the signed
// NCTHW latent. No external graph, weights or arbitrary tensor dimensions.
fn detail_tensor(q:&Value,shape:&Value,count:usize,b:&mut Budget<'_>)->Result<Value>{
    let raw=super::canvas::bytes(operative::field(q,"state")?,product(&[count,4])?)?;
    b.charge(count as u64*24,0)?;
    let mut values=Vec::with_capacity(count);
    for value in raw.chunks_exact(4){let v=f32::from_le_bytes(value.try_into()?);if !v.is_finite(){return Err("E_NUMERIC: temporal latent wire".into());}values.push(v);}
    Ok(json!({"shape":shape,"values":values}))
}
fn detail_wire(tensor:&Value,shape:&Value,count:usize,b:&mut Budget<'_>)->Result<String>{
    if tensor["shape"]!=*shape{return Err("E_SHAPE: refined temporal latent".into());}
    let values=tensor["values"].as_array().filter(|v|v.len()==count).ok_or("E_SHAPE: refined temporal values")?;
    let mut raw=Vec::with_capacity(product(&[count,4])?);
    for value in values{b.charge(16,0)?;let v=finite(value)? as f32;if !v.is_finite(){return Err("E_NUMERIC: temporal latent".into());}raw.extend_from_slice(&v.to_le_bytes());}
    Ok(encode(&raw))
}
// Match actual previous and generated frames in linear premultiplied
// light. Invisible hidden RGB must not determine either the splice or a
// correction; straight-sRGB arithmetic otherwise adds coloured halos.
fn splice_sample(pixel:&[u8],table:&[f64;256])->[f64;4]{
    let alpha=pixel[3]as f64/255.;
    [table[pixel[0]as usize]*alpha,table[pixel[1]as usize]*alpha,table[pixel[2]as usize]*alpha,alpha]
}
fn splice_pixel(pixel:&mut [u8],sample:[f64;4]){
    let alpha=sample[3].clamp(0.,1.);
    pixel[3]=(255.*alpha).round()as u8;
    for c in 0..3{
        if pixel[3]==0{pixel[c]=0;continue;}
        let linear=(sample[c]/alpha).clamp(0.,1.);
        let srgb=if linear<=0.0031308{12.92*linear}else{1.055*libm::pow(linear,1./2.4)-0.055};
        pixel[c]=(srgb*255.).round().clamp(0.,255.)as u8;
    }
}
/// Before/after error of the first emitted boundary increment relative to
/// the actual retained increment, measured after RGBA quantization.
struct Splice{start:usize,residual:f64,increment_before:f64,increment_after:f64,frames_corrected:usize,motion_pixels:usize,clear_pixels:usize,protected_new_pixels:usize}
#[cfg(test)]
fn splice(clip:&mut [u8],prior:&[u8],stride:usize,b:&mut Budget<'_>)->Result<Splice>{
    splice_registered(clip,prior,stride,None,b)
}
fn splice_registered(clip:&mut [u8],prior:&[u8],stride:usize,motion:Option<&boundary_motion::Target>,b:&mut Budget<'_>)->Result<Splice>{
    if stride==0||stride%4!=0||prior.len()!=2*stride||clip.len()%stride!=0||clip.len()/stride<4{
        return Err("E_SHAPE: two actual preceding frames and a complete learned motion window required".into())
    }
    let table:[f64;256]=std::array::from_fn(|i|{
        let v=i as f64/255.;if v<=0.04045{v/12.92}else{libm::pow((v+0.055)/1.055,2.4)}
    });
    let frames=clip.len()/stride;
    let mut best=(2usize,f64::INFINITY);
    for start in 2..=frames/2{
        b.charge(stride as u64*40,0)?;
        let mut loss=0.;
        for c in (0..stride).step_by(4){
            if c%16384==0{b.check()?;}
            let last=splice_sample(&prior[stride+c..stride+c+4],&table);
            let before=splice_sample(&prior[c..c+4],&table);
            let here=splice_sample(&clip[(start-1)*stride+c..(start-1)*stride+c+4],&table);
            let earlier=splice_sample(&clip[(start-2)*stride+c..(start-2)*stride+c+4],&table);
            for k in 0..4{
                let velocity=(last[k]-before[k])-(here[k]-earlier[k]);
                loss+=(here[k]-last[k]).powi(2)+0.5*velocity.powi(2);
            }
        }
        if loss<best.1{best=(start,loss)}
    }
    let start=best.0;
    let stop=(frames-start).min((frames/3).max(2));
    let mut increment_before=0.;let mut increment_after=0.;let mut protected_new_pixels=0usize;
    b.charge((stop as u64).checked_mul(stride as u64).and_then(|v|v.checked_mul(96)).ok_or("E_LIMIT: E04 seam correction work")?,0)?;
    b.charge((stride as u64).checked_mul(24).ok_or("E_LIMIT: E04 uncovered material comparison work")?,0)?;
    for c in (0..stride).step_by(4){
        if c%16384==0{b.check()?;}
        let prior_last=splice_sample(&prior[stride+c..stride+c+4],&table);
        let prior_first=splice_sample(&prior[c..c+4],&table);
        let generated_last=splice_sample(&clip[(start-1)*stride+c..(start-1)*stride+c+4],&table);
        let generated_first=splice_sample(&clip[start*stride+c..start*stride+c+4],&table);
        let generated_velocity:[f64;4]=std::array::from_fn(|k|generated_first[k]-generated_last[k]);
        let mut actual_velocity:[f64;4]=std::array::from_fn(|k|prior_last[k]-prior_first[k]);
        let mut target=std::array::from_fn::<_,4,_>(|k|(prior_last[k]+actual_velocity[k]).clamp(0.,1.));
        let registered=motion.and_then(|m|m.at(c/4));
        if registered.is_none(){
            // The decoder actually produced a newly visible region or event.
            // No observed correspondence authorizes replacing it by a same-pixel
            // extrapolation. Compare the learned new change with the measured
            // preceding motion and boundary mismatch; preserve new local events
            // that cannot be explained by that old motion. Exact alpha
            // visibility changes also deserve protection.
            let norm=|value:[f64;4]|libm::sqrt(value.iter().map(|v|v*v).sum::<f64>());
            let boundary=std::array::from_fn(|k|generated_last[k]-prior_last[k]);
            let revealed=prior_last[3]==0.&&generated_first[3]>0.;
            let disappeared=prior_last[3]>0.&&generated_last[3]>0.&&generated_first[3]==0.;
            let independent=norm(generated_velocity)>norm(actual_velocity)+norm(boundary);
            if revealed||disappeared||independent{
                protected_new_pixels=protected_new_pixels.checked_add(1).ok_or("E_LIMIT: E04 new material count")?;
                continue;
            }
        }
        if motion.is_some(){
            if let Some((prediction,confidence))=registered{
                // Continue the actual preceding material's measured
                // displacement, not the previous same-pixel color delta.
                target=std::array::from_fn(|k|prediction[k]*confidence+generated_first[k]*(1.-confidence));
                actual_velocity=std::array::from_fn(|k|(prediction[k]-prior_last[k])*confidence+generated_velocity[k]*(1.-confidence));
            }else if prior_last!=prior_first{
                // No defensible material prediction through this changed
                // pixel: retain the learned continuation byte-for-byte.
                target=generated_first;actual_velocity=generated_velocity;
            }
        }
        // Keep the valid premultiplied gamut, including alpha.
        for k in 0..3{target[k]=target[k].min(target[3]);}
        let correction:[f64;4]=std::array::from_fn(|k|target[k]-generated_first[k]);
        let slope:[f64;4]=std::array::from_fn(|k|actual_velocity[k]-(generated_first[k]-generated_last[k]));
        for k in 0..4{increment_before+=(generated_first[k]-target[k]).powi(2);}
        // Hermite residual decays to zero with zero derivative, leaving the
        // remainder of the learned motion byte-identical. The slope term is
        // shaped by the same temporal span; bound its overshoot to the
        // measured boundary residual/velocity envelope.
        for n in 0..stop{
            let i=(start+n)*stride+c;
            let sample=splice_sample(&clip[i..i+4],&table);
            let t=n as f64/(stop-1).max(1)as f64;
            let fade=(1.-t).powi(2)*(1.+2.*t);
            let tangent=t*(1.-t).powi(2)*(stop-1)as f64;
            if n+1==stop||motion.is_some()&&correction==[0.;4]&&slope==[0.;4]{continue;} // untouched learned bytes, including hidden RGB
            let corrected=std::array::from_fn(|k|{
                let envelope=correction[k].abs()+slope[k].abs();
                sample[k]+(fade*correction[k]+tangent*slope[k]).clamp(-envelope,envelope)
            });
            splice_pixel(&mut clip[i..i+4],corrected);
        }
        let first=splice_sample(&clip[start*stride+c..start*stride+c+4],&table);
        for k in 0..4{increment_after+=(first[k]-target[k]).powi(2);}
    }
    Ok(Splice{start,residual:libm::sqrt(best.1/stride as f64),increment_before:libm::sqrt(increment_before/stride as f64),
        increment_after:libm::sqrt(increment_after/stride as f64),frames_corrected:stop-1,
        motion_pixels:motion.map_or(0,|m|m.predicted),clear_pixels:motion.map_or(0,|m|m.clear),protected_new_pixels})
}

// Two approved drawings can bracket a physical shot interval. Interpolate
// encoded source features on the temporal axis of E04's actual learned
// representation, not a series of independent cross-faded still images.
struct KeyFrames{opening:Vec<u8>,closing:Option<Vec<u8>>,offset:usize,duration:usize}
impl KeyFrames{
    fn read(value:&Value,stride:usize,continued:bool,b:&mut Budget<'_>)->Result<Self>{
        let duration=positive(&value["duration"])?;
        let offset=usize::try_from(value["offset"].as_u64().ok_or("E_CLOCK: key offset")?)?;
        if duration>u32::MAX as usize||offset>=duration||continued!=(offset!=0){
            return Err("E_CLOCK: actual E04 key interval".into())
        }
        let picture=|name:&str|super::canvas::bytes(operative::field(value,name)?,stride);
        b.charge(stride as u64*24,0)?;
        let opening=picture("from")?;
        let closing=value.get("to").map(|_|picture("to")).transpose()?;
        if duration==1&&closing.as_ref().is_some_and(|v|v!=&opening){
            return Err("E_CLOCK: different keyframes cannot occupy one instant".into())
        }
        Ok(Self{opening,closing,offset,duration})
    }
    /// Progress of a temporal latent band's center relative to the most
    /// recently retained physical sample. On resumption the source encoding
    /// is the actual latest scene, not the original opening frame. Applying
    /// absolute opening-to-goal ease again accelerates the shot toward the
    /// endpoint every window; normalize the remaining ease instead.
    fn blend_phase(&self,frames:usize,band:usize,time:usize)->f64{
        if self.duration<=1{return 1.;}
        let at=(self.offset as f64+(band as f64+0.5)*frames as f64/time as f64-0.5).max(0.);
        let last=(self.duration-1)as f64;
        let remaining=|f:f64|{let r=((last-f)/last).clamp(0.,1.);r*r*(3.-2.*r)};
        let before=remaining(self.offset.saturating_sub(1)as f64);
        if before<=0.{return 1.;}
        (1.-remaining(at)/before).clamp(0.,1.)
    }
    fn guide(&self,projected:&mut Value,target:&Value,frames:usize,axes:&[Value],n:usize,b:&mut Budget<'_>)->Result<()>{
        let time=positive(&axes[2])?;
        let plane=product(&[positive(&axes[3])?,positive(&axes[4])?])?;
        b.charge(n as u64*40,0)?;
        for i in 0..n{
            let t=(i/plane)%time;
            let weight=self.blend_phase(frames,t,time);
            let first=finite(&projected["values"][i])?;
            let last=finite(&target["values"][i])?;
            projected["values"][i]=json!((first+(last-first)*weight)as f32);
        }
        Ok(())
    }
    // Preserve the actual endpoint bytes after decoding. Distribute only
    // the endpoint error over the current learned interval, with zero
    // endpoint slope and no change to the preceding window or other cuts.
    fn constrain(&self,clip:&mut [u8],stride:usize,b:&mut Budget<'_>)->Result<()>{
        let used=(clip.len()/stride).min(self.duration-self.offset);
        if used==0{return Err("E_CLOCK: no covered E04 key interval".into())}
        let opening=(self.offset==0).then_some(self.opening.as_slice());
        let closing=self.closing.as_deref().filter(|_|self.offset+used==self.duration);
        if opening.is_none()&&closing.is_none(){return Ok(())}
        b.charge(stride as u64*used as u64*32,0)?;
        let first=clip[..stride].to_vec();
        let last=clip[(used-1)*stride..used*stride].to_vec();
        for (frame,row) in clip.chunks_exact_mut(stride).take(used).enumerate(){
            b.check()?;
            let t=frame as f64/(used-1).max(1)as f64;
            let v=if used==1&&closing.is_some(){1.}else{t*t*(3.-2.*t)};
            for (i,pixel) in row.iter_mut().enumerate(){
                let a=opening.map_or(0.,|p|p[i]as f64-first[i]as f64);
                let z=closing.map_or(0.,|p|p[i]as f64-last[i]as f64);
                *pixel=(*pixel as f64+(1.-v)*a+v*z).round().clamp(0.,255.)as u8;
            }
        }
        Ok(())
    }
}

impl NativeSession{
    // Packaging is driven by actual frame sizes from the retained APNG.
    // The host streams PNG samples then PCM and checks both byte streams;
    // only the existing Files codec constructs the QuickTime track tables.
    fn animation_movie(&self,q:&Value,w:usize,h:usize,mut result:Value,b:&mut Budget<'_>)->Result<Value>{
        use crate::owned_codec::{movie_header,movie_table_with_mix,MovieMix};
        let lengths=q["pngBytes"].as_array().filter(|v|!v.is_empty()).ok_or("E_SHAPE: actual PNG extents")?;
        let fps=positive(&q["fps"])?;
        let sound=q["mode"]!="movie-silent";
        let rate=if sound{positive(&q["rate"])?}else{0};
        if fps>65535||rate>65535{return Err("E_CLOCK: unsupported video or audio scale".into())}
        let n=lengths.len();
        let memory=movie_index_reserve(n,b.limits.memory_bytes)?;
        let _owned=self.reserve_external(memory)?;
        result["workspaceBytes"]=json!(memory);
        let duration=u64::from(u32::try_from(n)?);
        let samples=u32::try_from((duration*rate as u64).div_ceil(fps as u64))?;
        let mut header=movie_header()?;
        let mut position=u64::try_from(header.len()+16)?;
        let mut offsets=Vec::new();offsets.try_reserve_exact(n)?;
        let mut sizes=Vec::new();sizes.try_reserve_exact(n)?;
        for length in lengths{
            b.charge(128,0)?;b.check()?;
            let size=u32::try_from(positive(length)?)?;
            if size<57{return Err("E_SHAPE: PNG sample too short".into())}
            offsets.push(position);sizes.push(size);
            position=position.checked_add(u64::from(size)).ok_or("E_LIMIT: movie offset")?;
        }
        let audio=MovieMix{offset:position,frames:samples,rate:rate as u32};
        let end=position.checked_add(u64::from(samples)*4).ok_or("E_LIMIT: movie PCM")?;
        let mdat=end-header.len()as u64;
        header.extend_from_slice(&1u32.to_be_bytes());header.extend_from_slice(b"mdat");header.extend_from_slice(&mdat.to_be_bytes());
        let trailer=movie_table_with_mix(w,h,fps as u64,&vec![1;n],duration,&offsets,&sizes,sound.then_some(audio))?;
        let bytes=end.checked_add(trailer.len()as u64).ok_or("E_LIMIT: movie extent")?;
        result["format"]=json!(if sound{"quicktime-png-sowt/1"}else{"quicktime-png/1"});result["fps"]=json!(fps);result["rate"]=json!(rate);
        result["header"]=json!(encode(&header));result["trailer"]=json!(encode(&trailer));
        result["audioOffset"]=json!(position);result["audioFrames"]=json!(samples);result["bytes"]=json!(bytes);
        b.output(&result)?;Ok(result)
    }

    fn animation_head(&self,op:&str,b:&mut Budget<'_>)->Result<Value>{
        let id=self.source.reader.manifest().manifest.exports.get(op).ok_or("E_INCOMPLETE: signed E04 operation")?.object.to_string();
        let m=self.source.record("mechanisms",&id,b)?.ok_or("E_INCOMPLETE: actual E04 mechanism")?;
        if m["payload"]["acquisitionState"]!="trained_candidate"{return Err("E_UNAVAILABLE: need an acquired Animation head".into())}
        let pid=operative::field(&m["payload"],"program")?;
        let mut program=self.source.record("objects",pid,b)?.ok_or("E_INCOMPLETE: actual E04 graph")?;
        Ok(program["payload"].take())
    }

    fn animation_motion_law(&self,row:&Value,b:&mut Budget<'_>)->Result<crate::knowledge_media::Motion>{
        let Some(binding)=row.get("motionNativeLaw")else{return Ok(serde::Deserialize::deserialize(&row["model"])?)};
        let namespace=operative::field(row,"namespace")?;let revision=operative::field(row,"revision")?;
        let reader=self.source_at(namespace,revision)?;
        if row["profile"]!="K06"||reader.authority()!=AuthorityState::Authorized||
            reader.manifest().manifest.profile!=Some(Profile::Knowledge(6))||!reader.manifest().manifest.dependencies.is_empty()||
            row["manifestChunk"]!=reader.manifest().chunk_digest()?.to_string()||
            reader.preserved_sha256().map(|id|id.to_string()).as_deref()!=row["sha256"].as_str(){
            return Err("E_PERMISSION: exact authorized retained K06 law".into())
        }
        let source=super::PackageSnapshot::new(reader);
        let root=source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: K06 profile")?;
        let profile=source.record("objects",&root.object.to_string(),b)?.ok_or("E_INCOMPLETE: K06 profile")?;
        if profile["payload"]["data"]["visualStudy"]["motionNativeLaw"]!=*binding||binding["schema"]!="asterion.motion-native-law/1"||
            row["strength"]!=1.0{return Err("E_INTEGRITY: signed exact Motion model binding".into())}
        let id=operative::field(binding,"resource")?;
        let record=source.record("objects",id,b)?.ok_or("E_INCOMPLETE: Motion model resource")?;
        let resource=&record["payload"];
        let bytes=binding["bytes"].as_u64().filter(|n|*n>0).ok_or("E_TYPE: Motion model bytes")?;
        if record["type"]!="native:resource"||resource["size"]!=bytes||resource["sha256"]!=binding["sha256"]||resource["mime"]!="application/json"{
            return Err("E_INTEGRITY: signed Motion law resource".into())
        }
        let tree=binding["treeBytes"].as_u64().ok_or("E_TYPE: exact Motion model tree accounting")?;
        let room=tree.checked_add(1<<20).filter(|n|*n<=b.limits.memory_bytes).ok_or("E_RESOURCE_EXHAUSTED: exact native Motion model")?;
        let _held=self.reserve_external(room)?;
        let plan=super::ResourceReadPlan::compile(&source,resource,b)?;
        let _plan=plan.as_ref().map(|p|self.reserve_external(p.memory()?)).transpose()?;
        use std::io::{self,Read};
        struct ModelPages<'a,'b,'c>{source:&'a super::PackageSnapshot,resource:&'a Value,plan:Option<&'a super::ResourceReadPlan>,
            b:&'b mut Budget<'c>,now:u64,end:u64,pos:usize,page:Vec<u8>,hash:Sha256}
        impl Read for ModelPages<'_,'_,'_>{
            fn read(&mut self,out:&mut [u8])->io::Result<usize>{
                if out.is_empty(){return Ok(0)}
                if self.pos==self.page.len(){
                    if self.now==self.end{return Ok(0)}
                    let end=self.now+(self.end-self.now).min(1<<20);
                    self.page=match self.plan{Some(plan)=>plan.read(self.now,end,self.b),
                        None=>super::read_resource(self.source,self.resource,self.now,end,self.b)}.map_err(|e|io::Error::other(e.to_string()))?;
                    if self.page.len()as u64!=end-self.now{return Err(io::Error::other("Motion model range extent"))}
                    self.now=end;self.pos=0;self.hash.update(&self.page);
                }
                let n=out.len().min(self.page.len()-self.pos);out[..n].copy_from_slice(&self.page[self.pos..self.pos+n]);self.pos+=n;Ok(n)
            }
        }
        let mut pages=ModelPages{source:&source,resource,plan:plan.as_ref(),b,now:0,end:bytes,pos:0,page:vec![],hash:Sha256::new()};
        let model:crate::knowledge_media::Motion=serde_json::from_reader(&mut pages)?;
        if pages.now!=bytes||pages.pos!=pages.page.len()||format!("{:x}",pages.hash.finalize())!=operative::field(binding,"sha256")?{
            return Err("E_INTEGRITY: complete signed Motion native law".into())
        }
        model.check_signed_descriptor(binding)?;
        Ok(model)
    }
    fn open_animation_regional(&self,row:&Value,b:&mut Budget<'_>)->Result<RegionalLawReader>{
        let binding=&row["motionNativeLaw"];let regional=&binding["regionalIntervals"];
        let namespace=operative::field(row,"namespace")?;let revision=operative::field(row,"revision")?;
        let reader=self.source_at(namespace,revision)?;
        if row["profile"]!="K06"||row["strength"]!=1.0||reader.authority()!=AuthorityState::Authorized||
            reader.manifest().manifest.profile!=Some(Profile::Knowledge(6))||!reader.manifest().manifest.dependencies.is_empty()||
            row["manifestChunk"]!=reader.manifest().chunk_digest()?.to_string()||
            reader.preserved_sha256().map(|id|id.to_string()).as_deref()!=row["sha256"].as_str(){
            return Err("E_PERMISSION: exact authorized retained regional Motion source".into())
        }
        let source=super::PackageSnapshot::new(reader);
        let root=source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: K06 profile")?;
        let profile=source.record("objects",&root.object.to_string(),b)?.ok_or("E_INCOMPLETE: K06 profile")?;
        if profile["payload"]["data"]["visualStudy"]["motionNativeLaw"]!=*binding||binding["schema"]!="asterion.motion-native-law/1"||
            regional["schema"]!="asterion.motion-regional-intervals/1"||regional["stride"]!=280||regional["pageIntervals"]!=1024||
            regional["intervals"]!=binding["intervals"]||regional["fps"]!=binding["fps"]||regional["cycle"]!=binding["cycle"]{
            return Err("E_INTEGRITY: complete signed regional Motion law".into())
        }
        let id=operative::field(regional,"resource")?;
        let record=source.record("objects",id,b)?.ok_or("E_INCOMPLETE: Motion interval resource")?;
        let resource=&record["payload"];let count=regional["intervals"].as_u64().filter(|n|*n>=3).ok_or("E_TYPE: Motion interval count")?;
        let bytes=count.checked_mul(280).ok_or("E_LIMIT: Motion interval extent")?;
        if record["type"]!="native:resource"||resource["size"]!=bytes||regional["bytes"]!=bytes||
            resource["sha256"]!=regional["sha256"]||resource["mime"]!="application/octet-stream"{
            return Err("E_INTEGRITY: regional Motion resource extent".into())
        }
        let plan=super::ResourceReadPlan::compile(&source,resource,b)?;
        let plan_bytes=plan.as_ref().map(super::ResourceReadPlan::memory).transpose()?.unwrap_or(0);
        let retained=crate::native_program::value_bytes(resource,b.limits.memory_bytes,0)?
            .checked_add(crate::native_program::value_bytes(regional,b.limits.memory_bytes,0)?)
            .and_then(|n|n.checked_add(plan_bytes)).and_then(|n|n.checked_add(2*REGIONAL_PAGE+1024))
            .ok_or("E_LIMIT: regional Motion reader workspace")?;
        let hold=self.reserve_external(retained)?;
        let key=crate::operative::digest("asterion.e04-regional-law-custody/1",&json!({
            "namespace":namespace,"revision":revision,"sha256":row["sha256"],"manifestChunk":row["manifestChunk"],"regional":regional}))?;
        Ok(RegionalLawReader{source,resource:resource.clone(),plan,pin:regional.clone(),key,bytes,page:vec![],start:u64::MAX,held_bytes:retained,_memory:hold})
    }
    fn animation_finite_adaptive(&self,source:&super::PackageSnapshot,binding:&Value,clock:&Value,n:usize,b:&mut Budget<'_>)
        ->Result<Option<(usize,crate::knowledge_media::RasterAnchors,Vec<super::memory::Reservation>,u64)>>{
        let Some((start,end))=crate::knowledge_media::finite_adaptive_extent(binding,clock,n)?else{return Ok(None)};
        let index=&binding["finiteAdaptiveIndex"];
        let count=binding["intervals"].as_u64().ok_or("E_TYPE: Motion source interval count")?;
        let index_bytes=count.checked_mul(56).ok_or("E_LIMIT: adaptive interval index")?;
        if index["schema"]!="asterion.motion-finite-adaptive-index/1"||index["stride"]!=56||
            index["intervals"]!=count||index["bytes"]!=index_bytes{return Err("E_INTEGRITY: signed finite adaptive index descriptor".into())}
        let index_record=source.record("objects",operative::field(index,"resource")?,b)?.ok_or("E_INCOMPLETE: adaptive interval index")?;
        let model_record=source.record("objects",operative::field(binding,"resource")?,b)?.ok_or("E_INCOMPLETE: adaptive original model")?;
        let index_resource=&index_record["payload"];let model_resource=&model_record["payload"];
        let model_bytes=binding["bytes"].as_u64().ok_or("E_TYPE: Motion model extent")?;
        if index_record["type"]!="native:resource"||model_record["type"]!="native:resource"||
            index_resource["size"]!=index_bytes||index_resource["sha256"]!=index["sha256"]||index_resource["mime"]!="application/octet-stream"||
            model_resource["size"]!=model_bytes||model_resource["sha256"]!=binding["sha256"]||model_resource["mime"]!="application/json"{
            return Err("E_INTEGRITY: signed adaptive interval resources".into())
        }
        let extent:[i32;2]=serde::Deserialize::deserialize(&index["extent"])?;
        if extent.iter().any(|n|*n<=0){return Err("E_RANGE: adaptive original extent".into())}
        let index_plan=super::ResourceReadPlan::compile(source,index_resource,b)?;
        let model_plan=super::ResourceReadPlan::compile(source,model_resource,b)?;
        let mut held=crate::native_program::value_bytes(&index_record,b.limits.memory_bytes,0)?
            .checked_add(crate::native_program::value_bytes(&model_record,b.limits.memory_bytes,0)?)
            .and_then(|v|v.checked_add(2<<20)).ok_or("E_LIMIT: adaptive row reader workspace")?;
        for plan in [index_plan.as_ref(),model_plan.as_ref()].into_iter().flatten(){
            held=held.checked_add(plan.memory()?).ok_or("E_LIMIT: adaptive row reader workspace")?;
        }
        let mut reservations=vec![self.reserve_external(held)?];
        let mut intervals=Vec::new();intervals.try_reserve_exact(end-start)?;
        let mut last_index_page=u64::MAX;let mut index_page=vec![];
        let read=|plan:Option<&super::ResourceReadPlan>,res:&Value,from:u64,to:u64,b:&mut Budget<'_>|match plan{
            Some(p)=>p.read(from,to,b),None=>super::read_resource(source,res,from,to,b)};
        let mut previous_end=None;
        for ordinal in start..end{
            b.check()?;let at=(ordinal as u64).checked_mul(56).ok_or("E_LIMIT: adaptive index offset")?;
            const PAGE:u64=56*1024;
            let first=at/PAGE*PAGE;
            if first!=last_index_page{index_page=read(index_plan.as_ref(),index_resource,first,first+(index_bytes-first).min(PAGE),b)?;last_index_page=first;}
            let i=(at-first)as usize;let record=index_page.get(i..i+56).ok_or("E_INTEGRITY: exact adaptive index record")?;
            let offset=u64::from_le_bytes(record[..8].try_into()?);let bytes=u64::from_le_bytes(record[8..16].try_into()?);
            let tree=u64::from_le_bytes(record[16..24].try_into()?);let hash:&[u8]=&record[24..];
            let until=offset.checked_add(bytes).filter(|n|bytes>0&&*n<=model_bytes).ok_or("E_RANGE: adaptive model interval")?;
            if previous_end.is_some_and(|v:u64|v.checked_add(1)!=Some(offset)){return Err("E_INTEGRITY: consecutive adaptive interval JSON offsets".into())}
            previous_end=Some(until);
            if tree==0{return Err("E_TYPE: adaptive interval decoded extent".into())}
            held=held.checked_add(tree).filter(|n|*n<=b.limits.memory_bytes).ok_or("E_RESOURCE_EXHAUSTED: selected adaptive source intervals")?;
            reservations.push(self.reserve_external(tree)?);
            // Decode an exact variable-size row directly from authenticated
            // model pages, with one raw resident page and the typed result.
            use std::io::{self,Read};
            struct IntervalRead<'a,'b,'c>{source:&'a super::PackageSnapshot,resource:&'a Value,plan:Option<&'a super::ResourceReadPlan>,
                b:&'b mut Budget<'c>,at:u64,end:u64,page:Vec<u8>,pos:usize,hash:Sha256}
            impl Read for IntervalRead<'_,'_,'_>{
                fn read(&mut self,out:&mut [u8])->io::Result<usize>{
                    if out.is_empty(){return Ok(0)}
                    if self.pos==self.page.len(){
                        if self.at==self.end{return Ok(0)}
                        let end=self.at+(self.end-self.at).min(1<<20);
                        self.page=match self.plan{Some(plan)=>plan.read(self.at,end,self.b),
                            None=>super::read_resource(self.source,self.resource,self.at,end,self.b)}.map_err(|e|io::Error::other(e.to_string()))?;
                        if self.page.len()as u64!=end-self.at{return Err(io::Error::other("adaptive source interval range extent"))}
                        self.hash.update(&self.page);self.at=end;self.pos=0;
                    }
                    let n=out.len().min(self.page.len()-self.pos);out[..n].copy_from_slice(&self.page[self.pos..self.pos+n]);self.pos+=n;Ok(n)
                }
            }
            let mut input=IntervalRead{source,resource:model_resource,plan:model_plan.as_ref(),b,at:offset,end:until,page:vec![],pos:0,hash:Sha256::new()};
            let row=serde_json::from_reader(&mut input)?;
            if input.at!=until||input.pos!=input.page.len()||input.hash.finalize().as_slice()!=hash{return Err("E_INTEGRITY: exact adaptive source interval digest".into())}
            intervals.push(row);
        }
        let bank=crate::knowledge_media::RasterAnchors{schema:"asterion.k06-adaptive-original-anchors/1".into(),extent,intervals,periodic_paths:vec![],periodic_validation:None};
        bank.validate_finite_window()?;
        Ok(Some((start,bank,reservations,held)))
    }
    fn open_animation_cyclic(&self,source:super::PackageSnapshot,binding:&Value,b:&mut Budget<'_>)->Result<CyclicMaterialReader>{
        let pin=&binding["cyclicAdaptivePaths"];
        let count=pin["intervals"].as_u64().filter(|n|*n>=3).ok_or("E_TYPE: cyclic original interval count")?;
        let paths=usize::try_from(pin["paths"].as_u64().filter(|n|*n>0).ok_or("E_TYPE: cyclic material path count")?)?;
        let path_bytes=count.checked_add(1).and_then(|n|n.checked_mul(24)).and_then(|n|n.checked_add(88)).ok_or("E_LIMIT: cyclic path bytes")?;
        let bytes=path_bytes.checked_mul(paths as u64).ok_or("E_LIMIT: cyclic material resource extent")?;
        let extent:[i32;2]=serde::Deserialize::deserialize(&pin["extent"])?;
        if binding["cycle"]!=true||pin["schema"]!="asterion.motion-cyclic-material-paths/1"||pin["intervals"]!=binding["intervals"]||
            pin["headerBytes"]!=88||pin["controlBytes"]!=24||pin["pathBytes"]!=path_bytes||pin["bytes"]!=bytes||extent.iter().any(|n|*n<=0){
            return Err("E_INTEGRITY: exact signed cyclic material descriptor".into())
        }
        if let Some(v)=pin["periodicValidation"].as_object(){
            let held=v.get("heldoutPaths").and_then(Value::as_u64).filter(|n|*n<=paths as u64).ok_or("E_TYPE: cyclic heldout path count")?;
            let old=v.get("baselineSquaredError").and_then(Value::as_f64).filter(|n|n.is_finite()&&*n>=0.).ok_or("E_TYPE: cyclic heldout error")?;
            let new=v.get("adaptiveSquaredError").and_then(Value::as_f64).filter(|n|n.is_finite()&&*n>=0.).ok_or("E_TYPE: cyclic heldout error")?;
            if v.get("accepted").and_then(Value::as_bool).is_none_or(|accepted|accepted&&(held<3||new>=old)){
                return Err("E_INTEGRITY: cyclic heldout source verification".into())
            }
        }
        let record=source.record("objects",operative::field(pin,"resource")?,b)?.ok_or("E_INCOMPLETE: cyclic material resource")?;
        let resource=&record["payload"];
        if record["type"]!="native:resource"||resource["size"]!=bytes||resource["sha256"]!=pin["sha256"]||resource["mime"]!="application/octet-stream"{
            return Err("E_INTEGRITY: exact signed cyclic material resource".into())
        }
        let plan=super::ResourceReadPlan::compile(&source,resource,b)?;
        let held=crate::native_program::value_bytes(resource,b.limits.memory_bytes,0)?
            .checked_add(plan.as_ref().map(super::ResourceReadPlan::memory).transpose()?.unwrap_or(0))
            .and_then(|n|n.checked_add(2<<20)).ok_or("E_LIMIT: cyclic material reader workspace")?;
        let hold=self.reserve_external(held)?;
        let key=crate::operative::digest("asterion.e04-cyclic-material-custody/1",&json!({"namespace":source.namespace(),"revision":source.revision(),"pin":pin}))?;
        let mut reader=CyclicMaterialReader{source,resource:resource.clone(),plan,bytes,path_bytes,count,paths,extent,page:vec![],start:u64::MAX,
            scan:None,held,_memory:hold};
        if self.e04_verified_cyclic_motion.borrow().as_deref()!=Some(key.as_str()){
            let origins=(paths as u64).checked_mul(128).ok_or("E_LIMIT: cyclic opening origin verification")?;
            let _held=self.reserve_external(origins)?;
            let cap=b.limits.memory_bytes.checked_sub(held).and_then(|n|n.checked_sub(origins)).ok_or("E_RESOURCE_EXHAUSTED: cyclic material source verification")?;
            b.with_memory_cap(cap,|b|reader.verify(operative::field(pin,"sha256")?,b))?;
            self.e04_verified_cyclic_motion.replace(Some(key));
        }
        Ok(reader)
    }
    fn animation_regional_pages(&self,rows:&[&Value],rgba:&mut [u8],w:usize,h:usize,clock:&Value,adaptive_policy:bool,b:&mut Budget<'_>)->Result<Value>{
        if rows.is_empty(){return Err("E_INCOMPLETE: Motion sources".into())}
        let mut owners=std::collections::BTreeSet::new();
        let mut readers=Vec::new();readers.try_reserve_exact(rows.len())?;
        let limit=b.limits.memory_bytes;
        let page_memory=(rows.len()as u64).checked_mul(2*REGIONAL_PAGE+1024).ok_or("E_LIMIT: regional source pages")?;
        if page_memory>limit{return Err("E_RESOURCE_EXHAUSTED: regional source pages".into())}
        for row in rows{
            if !owners.insert(operative::field(row,"namespace")?){return Err("E_CONFLICT: duplicate pinned K06 Motion source".into())}
            readers.push(self.open_animation_regional(row,b)?);
        }
        let reader_memory=readers.iter().try_fold(0u64,|total,r|total.checked_add(r.held_bytes).ok_or("E_LIMIT: regional reader storage"))?;
        let reader_room=b.limits.memory_bytes.checked_sub(reader_memory).ok_or("E_RESOURCE_EXHAUSTED: all regional Motion readers")?;
        let mut pin=readers[0].pin.clone();
        for reader in &readers[1..]{
            if ["fps","intervals","cycle","correspondence"].into_iter().any(|k|reader.pin[k]!=pin[k]){
                return Err("E_CONFLICT: Motion studies need matching evidence versions, rates, frame counts, loop policy and transfer strength".into())
            }
        }
        if readers.len()>1{pin["coupling"]=Value::Null;} // Same compose(): distinct captures cannot establish shared coupling.
        let count=usize::try_from(pin["intervals"].as_u64().ok_or("E_TYPE: regional Motion interval count")?)?;
        let key=crate::operative::digest("asterion.e04-regional-source-union/1",&json!(readers.iter().map(|r|r.key.as_str()).collect::<Vec<_>>()))?;
        let pages=count.div_ceil(REGIONAL_PAGE_INTERVALS);
        let prefix_bytes=(pages as u64).checked_mul(8).ok_or("E_LIMIT: Motion phase index")?;
        if self.e04_verified_regional_motion.borrow().as_ref().is_none_or(|cache|cache.key!=key){
            // Every page is authenticated once within the same merge scan.
            // A conflict anywhere invalidates the whole composition, even
            // if that source interval is not visible in this output window.
            let _prefix=self.reserve_external(prefix_bytes.checked_add(1024).ok_or("E_LIMIT: Motion prefix index")?)?;
            let mut hashes=readers.iter().map(|_|Sha256::new()).collect::<Vec<_>>();
            let mut prefix=Vec::new();prefix.try_reserve_exact(pages)?;
            let mut distance=0.;
            let scan_room=reader_room.checked_sub(prefix_bytes).ok_or("E_RESOURCE_EXHAUSTED: regional Motion phase scan")?;
            b.with_memory_cap(scan_room,|b|{
                for i in 0..count{
                    if i%REGIONAL_PAGE_INTERVALS==0{
                        b.check()?;prefix.push(distance);
                        for (hash,reader) in hashes.iter_mut().zip(&mut readers){hash.update(reader.load(i,b)?);}
                    }
                    if readers.len()>1{distance+=regional_energy(&union_interval(&mut readers,i,b)?);}
                }
                Ok(())
            })?;
            for (hash,reader) in hashes.into_iter().zip(&readers){
                if format!("{:x}",hash.finalize())!=operative::field(&reader.pin,"sha256")?{
                    return Err("E_INTEGRITY: complete signed regional Motion digest".into())
                }
            }
            if readers.len()>1&&(!distance.is_finite()||distance<=0.){
                return Err("E_INCONCLUSIVE: no shared motion timing".into())
            }
            self.e04_verified_regional_motion.replace(Some(RegionalCustody{key:key.clone(),total:distance,prefix}));
        }
        // Every retained prefix value is reproduced from original signed
        // controls in exactly the historical accumulation order. Derive
        // normalized adjacent phase differences only after the global sum.
        let cache=self.e04_verified_regional_motion.borrow();let cache=cache.as_ref().ok_or("E_INTEGRITY: retained regional Motion phase custody")?;
        if cache.key!=key||cache.prefix.len()!=pages{return Err("E_INTEGRITY: exact regional Motion phase custody".into())}
        if readers.len()==1{
            let room=reader_room.checked_sub(prefix_bytes).ok_or("E_RESOURCE_EXHAUSTED: regional Motion source page")?;
            let binding=&rows[0]["motionNativeLaw"];
            if adaptive_policy&&binding["cyclicAdaptivePaths"].is_object(){
                let stride=w.checked_mul(h).and_then(|n|n.checked_mul(4)).filter(|n|*n>0).ok_or("E_LIMIT: Motion frame extent")?;
                let source=super::PackageSnapshot::new(readers[0].source.reader.clone());
                let bank=b.with_memory_cap(room,|b|self.open_animation_cyclic(source,binding,b))?;
                let available=room.checked_sub(bank.held).ok_or("E_RESOURCE_EXHAUSTED: cyclic source reader")?;
                let bank=std::cell::RefCell::new(bank);
                let origin=|path,b:&mut Budget<'_>|bank.borrow_mut().origin(path,b);
                let control=|path,frame,b:&mut Budget<'_>|bank.borrow_mut().sample(path,frame,b).map(|v|v.0);
                let cyclic=crate::knowledge_media::cyclic_adaptive_clock(binding,clock,rgba.len()/stride,&origin,&control)?;
                return b.with_memory_cap(available,|b|crate::knowledge_media::retime_regional_adaptive_pages(rgba,w,h,&pin,clock,b,None,
                    cyclic.as_ref().map(|c|c as &dyn crate::knowledge_media::DesiredClock),|i,b|readers[0].interval(i,b)))
            }
            let adaptive=if adaptive_policy&&binding["adaptive"]==true{
                let stride=w.checked_mul(h).and_then(|n|n.checked_mul(4)).filter(|n|*n>0).ok_or("E_LIMIT: Motion frame extent")?;
                b.with_memory_cap(room,|b|self.animation_finite_adaptive(&readers[0].source,&rows[0]["motionNativeLaw"],clock,rgba.len()/stride,b))?
            }else{None};
            let available=room.checked_sub(adaptive.as_ref().map_or(0,|row|row.3)).ok_or("E_RESOURCE_EXHAUSTED: selected adaptive source window")?;
            return b.with_memory_cap(available,|b|crate::knowledge_media::retime_regional_adaptive_pages(rgba,w,h,&pin,clock,b,
                adaptive.as_ref().map(|row|(row.0,&row.1)),None,|i,b|readers[0].interval(i,b)))
        }
        // Cache only the currently intersecting merged page. A lower film
        // rate may intersect many original intervals; each still contributes
        // exact overlap and net vectors, without sample-count clipping.
        let merged_bytes=(REGIONAL_PAGE_INTERVALS as u64).checked_mul(std::mem::size_of::<(f64,RegionalTrack)>()as u64)
            .ok_or("E_LIMIT: merged Motion page")?;
        let _merged=self.reserve_external(merged_bytes)?;
        let remaining=reader_room.checked_sub(merged_bytes).and_then(|n|n.checked_sub(prefix_bytes))
            .ok_or("E_RESOURCE_EXHAUSTED: merged regional Motion pages")?;
        let mut merged=Vec::new();merged.try_reserve_exact(REGIONAL_PAGE_INTERVALS)?;
        let mut start=usize::MAX;
        b.with_memory_cap(remaining,|b|crate::knowledge_media::retime_regional_pages(rgba,w,h,&pin,clock,b,|i,b|{
            let page=i/REGIONAL_PAGE_INTERVALS;
            let first=page*REGIONAL_PAGE_INTERVALS;
            if first!=start{
                merged.clear();
                let mut distance=*cache.prefix.get(page).ok_or("E_INTEGRITY: Motion phase page prefix")?;
                let end=count.min(first.saturating_add(REGIONAL_PAGE_INTERVALS));
                for index in first..end{
                    let track=union_interval(&mut readers,index,b)?;
                    let before=distance/cache.total;distance+=regional_energy(&track);
                    merged.push((distance/cache.total-before,track));
                }
                start=first;
            }
            merged.get(i-first).copied().ok_or_else(||"E_INTEGRITY: complete merged regional Motion interval".into())
        }))
    }
    pub(super) fn animation_sequence(&self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        if q.get("motionAdaptiveRetimePolicy").is_some()&&
            (q["mode"]!="generate"||q["motionClock"]["schema"]!="e04.film-motion/1"||q["motionAdaptiveRetimePolicy"]!="reciprocal-anchor-clock/1"){
            return Err("E_CLOCK: adaptive original local retiming requires the ordinary exact film generation clock".into());
        }

        if q.get("transport").is_some()&&(q["mode"]!="generate"||q["keys"].get("to").is_none()){
            return Err("E_TYPE: E04 patch transport requires two key drawings".into())
        }
        let m=&self.source.reader.manifest().manifest;
        // E03 owns editable model inspection, exact authored joint retargeting,
        // K06-driven rig builds and scene rendering independently of E04's
        // learned raster/flow heads. An E03 receiver cannot execute an E04
        // learned motion plan merely by relabelling it.
        if m.profile==Some(Profile::Executable(3))&&matches!(q["mode"].as_str(),Some("general-rig-inspect"|"general-rig-build"|"general-rig-render")){
            if !self.compute||self.output_only||self.source.reader.authority()!=AuthorityState::Authorized||
                q["expected"]!=self.source.revision()||!m.dependencies.is_empty(){
                return Err("E_PERMISSION: current signed self-contained E03 geometry receiver required".into());
            }
            if q.get("directLearnedMotion").is_some(){
                return Err("E_BINDING: an E04 learned motion plan requires its exact independent producer".into());
            }
            let key=general_rig::cache_key(q);
            let cached=key.as_ref().and_then(|key|self.scene_cache.borrow().find(key));
            if key.is_some()&&cached.is_none(){*self.scene_cache.borrow_mut()=Default::default();}
            let memory=self.available_memory()?.min(b.limits.memory_bytes);
            let reservation=self.reserve_external(memory)?;
            let mut retained=None;
            let mut out=general_rig::request(q,b,memory,cached,&mut retained,&cancel)?;
            drop(reservation);
            if let (Some(key),Some(asset))=(key,retained){self.scene_cache.borrow_mut().retain(key,asset);}
            out["revision"]=json!(self.source.revision());out["namespace"]=json!(self.source.namespace());
            b.output(&out)?;return Ok(out);
        }
        if q.get("authoredGeometryMotion").is_some(){return Err("E_PERMISSION: authored editable local keys belong to the E03 receiver".into());}
        if !self.compute||self.output_only||self.source.reader.authority()!=AuthorityState::Authorized||
            q["expected"]!=self.source.revision()||!m.dependencies.is_empty()||m.profile!=Some(Profile::Executable(4)){
            return Err("E_PERMISSION: current signed self-contained E04 required".into())
        }
        if q["mode"]=="authored-screen-motion"||matches!(q["mode"].as_str(),Some("movie"|"movie-silent"))&&q["authoredScreenMotion"]==true{
            // Explicit native authored screen motion has no acquired flow
            // prerequisite. Actual output dimensions and memory govern it.
            let (w,h)=(positive(&q["outputWidth"])?,positive(&q["outputHeight"])?);
            if w>65535||h>65535{return Err("E_SHAPE: authored picture format extent".into())}
            let result=json!({"schema":"asterion.e04-window/1","revision":self.source.revision(),"namespace":self.source.namespace(),"width":w,"height":h,"frames":1,"qualityAccepted":false});
            if q["mode"]!="authored-screen-motion"{return self.animation_movie(q,w,h,result,b)}
            let memory=u64::try_from(product(&[w,h,64])?.checked_add(65536).ok_or("E_LIMIT: authored screen memory")?)?;
            if memory>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: authored screen memory".into())}
            let _held=self.reserve_external(memory)?;
            return authored_screen::page(q,w,h,result,b)
        }
        let profile=m.exports.get("asterion.profile").ok_or("E_INCOMPLETE: signed E04 profile")?.object.to_string();
        let root=self.source.record("objects",&profile,b)?.ok_or("E_INCOMPLETE: E04 profile")?;
        let production=root["payload"]["content"]["executable.production"][0].as_str()
            .ok_or("E_INCOMPLETE: signed Animation workspace")?;
        let workspace=self.source.record("objects",production,b)?.ok_or("E_INCOMPLETE: signed Animation workspace")?;
        let form=&workspace["payload"];
        let extent=&form["extent"];
        if form["actions"]["produce"]["operation"]!="produce/animation"||extent.as_array().is_none_or(|v|v.len()!=3){
            return Err("E_INCOMPATIBLE: Animation window contract unavailable on this edition".into())
        }
        let (frames,h,w)=(positive(&extent[0])?,positive(&extent[1])?,positive(&extent[2])?);
        let capacity=positive(&form["contextCapacity"])?;
        let mut choices=m.exports.keys().filter_map(|s|s.strip_prefix("owned/")?.strip_suffix("/flow-source"));
        let label=choices.next().ok_or("E_INCOMPLETE: acquired source-conditioned Animation field")?;
        use crate::owned_animation_corpus::appearance_memory;
        let appearance_label=label.strip_suffix(crate::owned_spatial_translation::SUFFIX).unwrap_or(label);
        let appearance_trained=appearance_label.ends_with(appearance_memory::FAMILY_SUFFIX)||appearance_label.strip_suffix(crate::owned_spatial_rotation::SUFFIX).is_some_and(|v|v.ends_with(appearance_memory::FAMILY_SUFFIX));
        if choices.next().is_some(){return Err("E_AMBIGUOUS: multiple Animation head families".into())}
        let op=|name:&str|format!("owned/{label}/{name}");
        let causal_motion_trained=appearance_trained&&m.exports.contains_key(&op("causal-motion-construction"));
        if q["mode"]=="general-rig-learned-motion"{
            use crate::owned_spatial_rotation as learned;
            let rotations=m.exports.contains_key(&op("spatial-rotation"));let translations=m.exports.contains_key(&op("spatial-translation"));
            if !rotations&&!translations{return Err("E_CAPABILITY: no acquired direct spatial motion head".into());}
            let instruction=operative::field(q,"instruction")?;
            let mut inspect=q.clone();inspect["mode"]=json!("general-rig-inspect");inspect["includeSpatialTranslation"]=json!(translations);
            let memory=self.available_memory()?.min(b.limits.memory_bytes);let hold=self.reserve_external(memory)?;let mut retained=None;
            let rig=general_rig::request(&inspect,b,memory,None,&mut retained,&cancel)?;drop(hold);
            let typed=self.animation_head(&op("native-construction"),b)?;
            let nodes=positive(&typed["inputs"]["labels"]["shape"][1])?;let tokens=positive(&typed["inputs"]["labels"]["shape"][2])?;
            let context=self.animation_head(&op("context"),b)?;let lex=&context["tokenizer"];
            let width=positive(&context["encoder"]["nodes"].as_array().and_then(|v|v.last()).ok_or("E_MODEL: actual motion context output")?["shape"][2])?;
            let slots=capacity.checked_add(nodes).ok_or("E_LIMIT: direct motion context")?;
            let profile=json!({"nodes":nodes,"label_tokens":tokens,"maximum_depth":8});
            let rows=rig["directJointContexts"].as_array().ok_or("E_MODEL: actual direct joint scope")?;
            let action_clock=q.get("actionClock");
            let actions=if let Some(clock)=action_clock{
                if clock["schema"]!=general_rig::direct_actions::SCHEMA{return Err("E_TYPE: actual direct action clock schema".into());}
                let frames=positive(&clock["frames"])?;positive(&clock["fps"])?;
                let mut prefix=0;
                for row in rows{
                    let name=operative::field(&row["joint"],"joint")?;
                    if rotations{prefix=prefix.max(learned::prompt("",name).len());}
                    if translations{prefix=prefix.max(crate::owned_spatial_translation::prompt("",name).len());}
                }
                general_rig::direct_actions::clock(&clock["directions"],frames,capacity,prefix)?
            }else{vec![general_rig::direct_actions::Action{first:0,end:0,text:instruction.to_owned()}]};
            let mut all_tracks=vec![Vec::<Value>::new();actions.len()];
            let mut track_holds=Vec::new();
            let closed=q["loop"]==true&&action_clock.is_none();
            let invoke=|key:&str,inputs:Value,b:&mut Budget<'_>|->Result<Value>{
                let mut reply=self.invoke_metered(&json!({"operation":op(key),"inputs":inputs}),b,cancel.clone())?;
                if reply["revision"]!=self.source.revision()||reply["namespace"]!=self.source.namespace(){return Err("E_STALE: direct learned motion revision".into());}
                self.check_output_retention(&reply["dependencies"],"export",&cancel)?;Ok(reply["result"].take())
            };
            for row in rows{
                let mut joint_context:Option<Value>=None;
                for (kind,available) in [("rotation",rotations),("translation",translations)]{
                if !available{continue;}
                if kind=="translation"&&!rig["directTranslationMetrics"].as_array().is_some_and(|r|r.iter().any(|v|v["node"]==row["node"])){continue;}
                for (action_index,action)in actions.iter().enumerate(){
                b.check()?;
                let joint=&row["joint"];let name=operative::field(joint,"joint")?;
                let prompt=if kind=="translation"{crate::owned_spatial_translation::prompt(&action.text,name)}else{learned::prompt(&action.text,name)};
                let mut text=match invoke("context",json!({"text":prompt}),b){
                    Ok(v)=>v,Err(e)if e.to_string().starts_with("E_BUDGET:")||e.to_string().starts_with("E_LIMIT:")=>continue,Err(e)=>return Err(e)};
                if text["context"]["shape"]!=json!([1,capacity,width])||text["mask"]["shape"]!=json!([1,1,1,capacity]){return Err("E_SHAPE: actual direct motion context".into());}
                let typed=if let Some(cached)=&joint_context{cached.clone()}else{
                    let fields=crate::native_session::typed_geometry(joint,&profile,&lex["merges"],b)?;
                    let v=invoke("native-construction",fields,b)?;
                    if action_clock.is_some(){joint_context=Some(v.clone());}v
                };
                if typed["outputs"]["context"]["shape"]!=json!([1,nodes,width])||typed["outputs"]["mask"]["shape"]!=json!([1,1,1,nodes]){
                    return Err("E_SHAPE: actual learned spatial joint features".into());
                }
                for (name,shape,key) in [("context",json!([1,slots,width]),"context"),("mask",json!([1,1,1,slots]),"mask")]{
                    let extra=typed["outputs"][key]["values"].as_array().ok_or("E_SHAPE: actual joint context features")?;
                    text[name]["values"].as_array_mut().ok_or("E_SHAPE: actual text context")?.extend(extra.iter().cloned());
                    text[name]["shape"]=shape;
                }
                let answer=invoke(if kind=="translation"{"spatial-translation"}else{"spatial-rotation"},json!({"context_tensor":text["context"],"context_mask":text["mask"]}),b)?;
                if answer["complete"]!=true{continue;}
                let candidates=answer["values"].as_array().ok_or("E_SHAPE: direct quaternion candidates")?;
                let Some(selected)=candidates.iter().find(|v|{
                    if kind=="translation"{return crate::owned_spatial_translation::read_keys(&v["value"]).is_ok_and(|keys|!closed||crate::owned_spatial_translation::closed(&keys));}
                    if let Ok(keys)=learned::read_keys(&v["value"]){
                        let a=keys.first().unwrap().1;let z=keys.last().unwrap().1;
                        !closed||(0..4).map(|i|a[i]*z[i]).sum::<f64>().abs()>=0.99999
                    }else{false}
                })else{continue;};
                let track=json!({"node":row["node"],"joint":joint,"kind":kind,"curve":selected["value"],"decodePolicy":answer["decode_policy"]});
                if action_clock.is_some(){track_holds.push(self.reserve_external(crate::native_program::value_bytes(&track,b.limits.memory_bytes,0)?)?);}
                all_tracks[action_index].push(track);
                }
                }
            }
            if all_tracks.iter().any(Vec::is_empty){return Err("E_EVIDENCE: an actual authored action has no complete native learned local curves".into());}
            let mut out=json!({"schema":learned::MARKER,"sourceSha256":rig["sourceSha256"],"rigDigest":rig["directRigDigest"],
                "revision":self.source.revision(),"namespace":self.source.namespace(),"travelMetricDigest":rig["directTranslationMetricDigest"],"rasterIkUsed":false,"independentMotionQualityVerified":false});
            if let Some(clock)=action_clock{
                out["schema"]=json!(general_rig::direct_actions::SCHEMA);out["frames"]=clock["frames"].clone();out["fps"]=clock["fps"].clone();
                out["transitionPolicy"]=json!(general_rig::direct_actions::TRANSITION);
                out["actions"]=json!(actions.into_iter().zip(all_tracks).map(|(action,tracks)|json!({
                    "first":action.first,"end":action.end,"instruction":action.text,"tracks":tracks})).collect::<Vec<_>>());
            }else{out["tracks"]=json!(all_tracks.remove(0));}
            b.output(&out)?;return Ok(out);
        }
        if matches!(q["mode"].as_str(),Some("general-rig-inspect"|"general-rig-build"|"general-rig-render"|"general-rig-speech")){
            // File capabilities come from the trusted owner embedding and
            // use the actual pinned E03 source bytes. No external path is
            // resolved by a file program; no unrelated E04 weights loaded.
            if let Some(plan)=q.get("directLearnedMotion"){
                let valid_tracks=|tracks:&Value|tracks.as_array().is_some_and(|r|!r.is_empty()&&r.iter().all(|t|m.exports.contains_key(&op(if t["kind"]=="translation"{"spatial-translation"}else{"spatial-rotation"}))));
                let actual=if plan["schema"]==general_rig::direct_actions::SCHEMA{
                    plan["actions"].as_array().is_some_and(|rows|!rows.is_empty()&&rows.iter().all(|a|valid_tracks(&a["tracks"])))
                }else{valid_tracks(&plan["tracks"])};
                if !actual||plan["revision"]!=self.source.revision()||plan["namespace"]!=self.source.namespace(){
                    return Err("E_BINDING: actual acquired spatial motion producer changed".into());
                }
            }
            let key=general_rig::cache_key(q);
            let cached=key.as_ref().and_then(|key|self.scene_cache.borrow().find(key));
            // Single disposable scene; evict unrelated preparation before
            // calculating the physical workspace budget for a new decode.
            if key.is_some()&&cached.is_none(){*self.scene_cache.borrow_mut()=Default::default();}
            let memory=self.available_memory()?.min(b.limits.memory_bytes);
            let reservation=self.reserve_external(memory)?;
            let mut retained=None;
            let mut out=general_rig::request(q,b,memory,cached,&mut retained,&cancel)?;
            drop(reservation);
            if let (Some(key),Some(asset))=(key,retained){
                // The exact decoded scene was included in the live numeric
                // grant. Transition that allocation to regular cache residency.
                self.scene_cache.borrow_mut().retain(key,asset);
            }
            out["revision"]=json!(self.source.revision());out["namespace"]=json!(self.source.namespace());
            b.output(&out)?;return Ok(out);
        }
        let mut source_program=self.animation_head(&op("flow-source"),b)?;
        let mut flow_program=self.animation_head(&op("flow"),b)?;
        let default_steps=positive(&flow_program["integration"]["steps"])?;
        let maximum_steps=positive(&flow_program["integration"]["maximumSteps"])?;
        if default_steps>maximum_steps||source_program["integration"]["steps"]!=default_steps||source_program["integration"]["maximumSteps"]!=maximum_steps{
            return Err("E_MODEL: actual animation integration policies differ".into());
        }
        let inputs=source_program["field"]["inputs"].take();
        let ordinary=flow_program["field"]["inputs"].take();
        drop(source_program);drop(flow_program);
        let latent=&inputs["state"]["shape"];
        let steps=if q.get("steps").is_some(){positive(&q["steps"])?}else{default_steps};
        if steps>maximum_steps{return Err("E_RESOURCE: actual acquired animation integration extent".into());}
        let axes=latent.as_array().filter(|v|v.len()==5&&v[0]==1).ok_or("E_SHAPE: E04 temporal latent")?;
        let latents=product(&axes.iter().map(positive).collect::<Result<Vec<_>>>()?)?;
        let slots=positive(&inputs["native"]["shape"][1])?;
        let width=positive(&inputs["native"]["shape"][2])?;
        let source_head=self.animation_head(&op("source-encode"),b)?;
        let motion_prefix=source_head["inputs"].get("next").is_some();
        if motion_prefix&&source_head["inputs"]["next"]["shape"]!=json!([1,4,h,w]){return Err("E_SHAPE: acquired Animation two-frame source extent".into());}
        if frames<4||capacity<3||capacity>slots||ordinary["state"]["shape"]!=*latent||inputs["source"]["shape"]!=*latent||
            [ &ordinary,&inputs ].iter().any(|entry|entry["native"]["shape"]!=json!([1,slots,width])||
                entry["native_mask"]["shape"]!=json!([1,1,1,slots]))||
            source_head["inputs"]["media"]["shape"]!=json!([1,4,h,w])||
            self.animation_head(&op("decode"),b)?["inputs"]["latent"]["shape"]!=*latent||
            self.animation_head(&op("context"),b)?["encoder"]["inputs"]["tokens"]["shape"]!=json!([1,capacity]){
            return Err("E_SHAPE: acquired Animation heads do not match the signed workspace".into())
        }
        if matches!(q["mode"].as_str(),Some("pivot-header"|"pivot-page")){
            let memory=self.available_memory()?.min(b.limits.memory_bytes)/3;
            let _export=self.reserve_external(memory)?;
            let result=json!({"schema":"asterion.e04-pivot-clip/1","revision":self.source.revision(),
                "namespace":self.source.namespace(),"qualityAccepted":false});
            return camera::surface::pivots::clip::emit(q,result,memory,b,&cancel)
        }
        if q["mode"]=="repeat-blend"{
            let len=seam::bytes(q,w,h)?;
            let memory=product(&[len,24])?.checked_add(65536).ok_or("E_LIMIT: E04 repeat memory")?;
            let _held=self.reserve_external(u64::try_from(memory)?)?;
            let result=json!({"schema":"asterion.e04-repeat-blend/1","revision":self.source.revision(),
                "namespace":self.source.namespace(),"qualityAccepted":false});
            return seam::page(q,len,result,b)
        }
        let stride=product(&[w,h,4])?;
        let samples=product(&[stride,frames])?;
        let slots_bytes=product(&[slots,width,192])?;
        let reserve=product(&[samples,192])?.checked_add(product(&[latents,256])?)
            .and_then(|n|n.checked_add(slots_bytes)).and_then(|n|n.checked_add(1<<20)).ok_or("E_LIMIT: Animation scratch")? as u64;
        drop(source_head);
        let mut result=json!({"schema":"asterion.e04-window/1","revision":self.source.revision(),"namespace":self.source.namespace(),
            "width":w,"height":h,"frames":frames,"contextCapacity":capacity,"workspaceBytes":reserve,"family":label,"qualityAccepted":false,"knownMotionPrefixFrames":if motion_prefix{2}else{1}});
        if appearance_trained{result["appearanceMemory"]=json!(appearance_memory::MARKER);}
        if m.exports.contains_key(&op("spatial-rotation"))||m.exports.contains_key(&op("spatial-translation")){result["directSpatialMotion"]=json!(crate::owned_spatial_rotation::MARKER);}
        // Authority, revision and the trained workspace were checked above.
        // Do not hold generation scratch while saving completed samples.
        if matches!(q["mode"].as_str(),Some("movie"|"movie-silent")){
            let (ow,oh)=if q.get("outputWidth").is_some()||q.get("outputHeight").is_some(){
                let size=(positive(&q["outputWidth"])?,positive(&q["outputHeight"])?);
                if size.0>65535||size.1>65535||!m.exports.contains_key(&op("clip-encoder")){return Err("E_SHAPE: temporal detail movie dimensions".into());}
                size
            }else{(w,h)};
            return self.animation_movie(q,ow,oh,result,b)
        }
        if reserve>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: Animation tensor scratch".into())}
        let _held=self.reserve_external(reserve)?;
        if q["mode"]=="inspect"{if q["studioControls"]==true{result["flowSteps"]=json!(default_steps);result["maximumFlowSteps"]=json!(maximum_steps);
            if let Some(extra)=m.exports.contains_key(&op("artwork-source")).then(||transport::workspace(axes,width,latents).ok()).flatten(){
                if reserve.checked_add(extra).is_some_and(|n|n<=b.limits.memory_bytes)&&extra<=self.available_memory()?{
                    // Ordinary reference animation can use the trained
                    // correspondence head when it actually fits. Old
                    // acquired editions without this head retain their
                    // existing source-conditioned motion route.
                    result["automaticDrawingTransport"]=json!(true);
                }
            }
            if m.exports.contains_key(&op("clip-encoder")){
                let head=self.animation_head(&op("clip-encoder"),b)?;
                if head["inputs"]["media"]["shape"]!=json!([1,4,frames,h,w]){return Err("E_SHAPE: acquired temporal refinement encoder".into());}
                result["temporalDetail"]=json!({"schema":"asterion.e04-shared-heun/1","latentShape":latent,"tile":[w,h],"frames":frames});
            }}b.output(&result)?;return Ok(result)}
        let (_trajectory,reserve)=if (q["mode"]=="project"||q["mode"]=="surface")&&
            (q.get("cameraKeys").is_some()||q.get("focus").is_some()){
            let extra=camera::motion::reserve(q)?;
            let combined=reserve.checked_add(extra).filter(|&n|n<=b.limits.memory_bytes)
                .ok_or("E_RESOURCE_EXHAUSTED: E04 optical trajectory")?;
            (Some(self.reserve_external(extra)?),combined)
        }else{(None,reserve)};
        if q["mode"]=="surface"{
            let page=camera::surface::reserve(q,w,h)?;
            if reserve.checked_add(page).is_none_or(|n|n>b.limits.memory_bytes){
                return Err("E_RESOURCE_EXHAUSTED: E03 surface page".into())
            }
            let _page=self.reserve_external(page)?;
            return camera::window(q,w,h,frames,result,b)
        }
        if q["mode"]=="project"{
            let _stage=if q.get("layers").is_some(){
                let extra=camera::staging::reserve(q,stride)?;
                if reserve.checked_add(extra).is_none_or(|n|n>b.limits.memory_bytes){
                    return Err("E_RESOURCE_EXHAUSTED: E04 staged artwork and motion keys".into())
                }
                Some(self.reserve_external(extra)?)
            }else{None};
            return camera::window(q,w,h,frames,result,b)
        }
        let mut motion_alternative=None;
        if q["mode"]=="motion-observe"{
            // Measure actual generated guidance, using the same reciprocal
            // regional observer as K06. It is a creative rig proposal, not
            // an independently observed source or a metric 3D capture.
            let count=positive(&q["count"])?;let fps=u32::try_from(positive(&q["fps"])?)?;
            if count<2||count>frames||fps>240{return Err("E_SHAPE: actual temporal motion guide clock".into());}
            let raw=super::canvas::bytes(operative::field(q,"rgba")?,product(&[stride,count])?)?;
            let hash=format!("{:x}",Sha256::digest(&raw));if q["sha256"]!=hash{return Err("E_INTEGRITY: Animation guide bytes".into());}
            let (law,evidence)=crate::owned_animation_corpus::generated_motion_guide(&raw,w,h,count,fps,b)?;
            result["motionGuide"]=json!({"schema":"asterion.e04-generated-motion-guide/1","sourceSha256":hash,"frames":count,
                "fps":fps,"law":law,"evidence":evidence,"independentMotionCapture":false});
            // Older callers and editions retain the exact observation-only
            // route. Ordinary authored rigs may also use their acquired
            // spatial-motion specialist against the same actual pixels.
            if q["instruction"].as_str().is_none_or(|v|v.trim().is_empty())||!m.exports.contains_key(&op("spatial-motion")){
                b.output(&result)?;return Ok(result);
            }
            motion_alternative=motion_specialist::alternative(&result["motionGuide"],w,h,b)?;
            if motion_alternative.is_none(){b.output(&result)?;return Ok(result);}
        }
        if !matches!(q["mode"].as_str(),Some("generate"|"localize"|"detail-encode"|"detail-velocity"|"detail-decode"|"motion-observe")){return Err("E_TYPE: E04 sequence window operation".into())}
        // Each acquired operation sees only its own optional residual
        // bank identities. No unrelated E03/E04 specialist is loaded.
        // An absent explicit selection preserves all applicable learned
        // weights; an exact subset (including empty) routes the real graph.
        let route_cache=std::cell::RefCell::new(std::collections::BTreeMap::<String,Vec<String>>::new());
        let requested=q.get("activeSpecialists").map(|v|->Result<std::collections::BTreeSet<String>>{
            let rows=v.as_array().ok_or("E_TYPE: E04 selected specialist roster")?;
            let mut set=std::collections::BTreeSet::new();
            for row in rows{
                let id=row.as_str().ok_or("E_TYPE: native specialist identity")?;
                if !set.insert(id.to_owned()){return Err("E_CONFLICT: repeated E04 specialist".into());}
            }Ok(set)
        }).transpose()?;
        if let Some(set)=&requested{
            let mut signed=std::collections::BTreeSet::new();
            for key in ["context","flow","flow-source","decode","clip-encoder","source-encode","native-construction","spatial-motion","spatial-scene","artwork-source","artwork-correspondence","edit-localization"]{
                if !m.exports.contains_key(&op(key)){continue;}
                let program=self.animation_head(&op(key),b)?;
                let graph=if key=="context"{&program["encoder"]}else if matches!(key,"flow"|"flow-source"){&program["field"]}else{&program};
                for node in graph["nodes"].as_array().ok_or("E_MODEL: actual specialist graph")?{
                    if let Some(value)=node["attrs"].get("optionalSpecialist"){
                        signed.insert(value.as_str().ok_or("E_TYPE: actual specialist identity")?.to_owned());
                    }
                }
            }
            if !set.is_subset(&signed){return Err("E_SCOPE: unsigned E04 specialist route".into());}
            result["specialistRoute"]=json!({"selected":set,"competenceVerified":false});
        }
        let call=|key:&str,mut inputs:Value,b:&mut Budget<'_>|->Result<Value>{
            let cached=route_cache.borrow().get(key).cloned();
            let declared=if let Some(row)=cached{row}else{
                let program=self.animation_head(&op(key),b)?;
                let graph=if key=="context"{&program["encoder"]}else if matches!(key,"flow"|"flow-source"){&program["field"]}else{&program};
                let mut ids=std::collections::BTreeSet::new();
                for node in graph["nodes"].as_array().ok_or("E_MODEL: actual animation specialist graph")?{
                    if let Some(value)=node["attrs"].get("optionalSpecialist"){
                        ids.insert(value.as_str().ok_or("E_TYPE: actual animation specialist identity")?.to_owned());
                    }
                }
                let row=ids.into_iter().collect::<Vec<_>>();
                route_cache.borrow_mut().insert(key.to_owned(),row.clone());row
            };
            if !declared.is_empty(){
                let active=declared.iter().filter(|id|requested.as_ref().is_none_or(|set|set.contains(*id))).cloned().collect::<Vec<_>>();
                if key=="context"{inputs["controls"]["activeSpecialists"]=json!(active);}
                else if inputs["tensors"].is_object(){inputs["controls"]["activeSpecialists"]=json!(active);}
                else{inputs=json!({"tensors":inputs,"controls":{"activeSpecialists":active}});}
            }
            let mut reply=self.invoke_metered(&json!({"operation":op(key),"inputs":inputs}),b,cancel.clone())?;
            if reply["revision"]!=self.source.revision()||reply["namespace"]!=self.source.namespace(){
                return Err("E_STALE: Animation producer changed".into())
            }
            self.check_output_retention(&reply["dependencies"],"export",&cancel)?;
            Ok(reply["result"].take())
        };
        if matches!(q["mode"].as_str(),Some("detail-encode"|"detail-velocity"|"detail-decode")){
            let head=self.animation_head(&op("clip-encoder"),b)?;
            if head["inputs"]["media"]["shape"]!=json!([1,4,frames,h,w]){return Err("E_SHAPE: actual temporal encoder".into());}
            result["detailSchema"]=json!("asterion.e04-shared-heun/1");
            if q["mode"]=="detail-encode"{
                let clip=super::canvas::bytes(operative::field(q,"rgba")?,samples)?;
                b.charge(samples as u64*16,0)?;
                let values=(0..4).flat_map(|k|clip.chunks_exact(4).map(move|p|p[k]as f32/127.5-1.)).collect::<Vec<_>>();
                let mut out=call("clip-encoder",json!({"media":{"shape":[1,4,frames,h,w],"values":values}}),b)?;
                result["sourceSha256"]=json!(format!("{:x}",Sha256::digest(&clip)));
                result["latentWire"]=json!(detail_wire(&out["outputs"]["latent"].take(),latent,latents,b)?);
                b.output(&result)?;return Ok(result);
            }
            if q["mode"]=="detail-decode"{
                let state=detail_tensor(q,latent,latents,b)?;
                let mut out=call("decode",json!({"latent":state}),b)?;
                let tensor=out["outputs"]["media"].take();
                if tensor["shape"]!=json!([1,4,frames,h,w]){return Err("E_SHAPE: decoded detail tile".into());}
                let values=tensor["values"].as_array().filter(|v|v.len()==samples).ok_or("E_SHAPE: decoded detail samples")?;
                let mut rgba=Vec::with_capacity(samples);
                for i in 0..samples/4{b.charge(48,0)?;for ch in 0..4{rgba.push(((finite(&values[ch*(samples/4)+i])?.clamp(-1.,1.)+1.)*127.5).round()as u8);}}
                result["inputWireSha256"]=json!(format!("{:x}",Sha256::digest(operative::field(q,"state")?.as_bytes())));
                result["sha256"]=json!(format!("{:x}",Sha256::digest(&rgba)));result["orderedRgba"]=json!(encode(&rgba));
                b.output(&result)?;return Ok(result);
            }
        }
        let prompt=operative::field(q,"instruction")?;
        if prompt.trim().is_empty(){return Err("E_TYPE: an Animation brief is required".into())}
        let mut text=if let Some(document)=q.get("writing"){
            let graph=self.animation_head(&op("native-construction"),b)?;
            let shape=&graph["inputs"]["labels"]["shape"];
            let nodes=positive(&shape[1])?;let tokens=positive(&shape[2])?;
            if shape!=&json!([1,nodes,tokens])||nodes!=slots-capacity||
                graph["inputs"]["fields"]["shape"]!=json!([1,nodes,16])||
                graph["inputs"]["adjacency"]["shape"]!=json!([1,nodes,nodes])||
                graph["inputs"]["valid"]["shape"]!=json!([1,nodes])||
                q["mode"]=="generate"&&(document["offset"].as_u64()==Some(0))==q.get("previous").is_some(){
                return Err("E_SHAPE: typed E04 scene and clock".into())
            }
            let extra=writing::workspace(nodes,tokens,capacity,width)?;
            if reserve.checked_add(extra).is_none_or(|n|n>b.limits.memory_bytes){
                return Err("E_RESOURCE_EXHAUSTED: E04 writing attention".into())
            }
            let _script=self.reserve_external(extra)?;
            let (context,receipt)=writing::context(document,prompt,frames,capacity,width,nodes,tokens,&call,b)?;
            result["writing"]=receipt;
            context
        }else{
            let mut text=call("context",json!({"text":prompt}),b)?;
            let count=positive(&text["context"]["shape"][1])?;
            if count>capacity||text["context"]["shape"]!=json!([1,count,width])||text["mask"]["shape"]!=json!([1,1,1,count]){
                return Err("E_SHAPE: actual Animation prompt".into())
            }
            for (port,n,shape) in [("context",width,json!([1,slots,width])),("mask",1,json!([1,1,1,slots]))]{
                let v=text[port]["values"].as_array_mut().filter(|v|v.len()==count*n).ok_or("E_SHAPE: acquired Animation context")?;
                v.resize(slots*n,json!(0));text[port]["shape"]=shape;
            }
            text
        };
        let mut construction_pages=Vec::<Value>::new();
        let mut _context_copy=None;
        if let Some(construction)=q.get("animationConstruction"){
            if !matches!(q["mode"].as_str(),Some("generate"|"detail-velocity"|"motion-observe"))||q.get("writing").is_some(){return Err("E_SCOPE: native ordinary Animation scene construction".into());}
            let construction_digest=operative::digest("animation-native-construction",construction)?;
            let context_key=operative::digest_metered("asterion.animation-native-context/1",&json!({"source":self.source.revision(),"prompt":prompt,"construction":construction_digest,"specialistRoute":requested}),&mut |n|b.charge(n,0))?;
            let cached={let held=self.artwork_context_cache.borrow();if let Some(row)=held.as_ref().filter(|v|v.key==context_key){
                _context_copy=Some(self.reserve_external(row.bytes)?);Some((row.primary.clone(),row.pages.clone()))
            }else{None}};
            if let Some((mut primary,pages))=cached{
                text["context"]=primary["native"].take();text["mask"]=primary["native_mask"].take();
                result["nativeConstructionPages"]=json!(pages.len()+1);result["nativeConstructionDigest"]=json!(construction_digest);
                construction_pages=pages;
            }else{
            let graph=self.animation_head(&op("native-construction"),b)?;
            let nodes=positive(&graph["inputs"]["labels"]["shape"][1])?;
            let tokens=positive(&graph["inputs"]["labels"]["shape"][2])?;
            if slots!=capacity+nodes{return Err("E_SHAPE: actual animation typed scene capacity".into());}
            let profile=json!({"construction":{"nodes":nodes,"label_tokens":tokens}});
            let encoder=self.animation_head(&op("context"),b)?;
            let per_page=(slots*width+slots)as u64*40+8192;
            let ceiling=b.limits.memory_bytes.saturating_sub(reserve)/3;
            crate::native_session::initial_acquisition::visual_field_pages(construction,&profile,&encoder["tokenizer"]["merges"],b,|fields,b|{
                let memory=per_page.checked_mul(construction_pages.len()as u64+1).ok_or("E_LIMIT: animation construction pages")?;
                if memory>ceiling{return Err("E_RESOURCE_EXHAUSTED: actual animation construction context".into());}
                let encoded=call("native-construction",fields,b)?;
                let outputs=&encoded["outputs"];
                if outputs["context"]["shape"]!=json!([1,nodes,width])||outputs["mask"]["shape"]!=json!([1,1,1,nodes]){
                    return Err("E_SHAPE: acquired animation construction features".into());
                }
                let mut native=text["context"].clone();let mut mask=text["mask"].clone();
                for(target,name,offset,count)in[(&mut native,"context",capacity*width,nodes*width),(&mut mask,"mask",capacity,nodes)]{
                    let values=outputs[name]["values"].as_array().filter(|v|v.len()==count).ok_or("E_SHAPE: actual typed animation context")?;
                    let dest=target["values"].as_array_mut().ok_or("E_SHAPE: animation context page")?;
                    dest[offset..offset+count].clone_from_slice(values);
                }
                construction_pages.push(json!({"native":native,"native_mask":mask}));Ok(())
            })?;
            let pages=construction_pages.len();
            if pages==0{return Err("E_INTEGRITY: empty animation scene projection".into());}
            result["nativeConstructionPages"]=json!(pages);
            result["nativeConstructionDigest"]=json!(construction_digest);
            let mut first=construction_pages.remove(0);
            let bytes=construction_pages.iter().try_fold(crate::native_program::value_bytes(&first,b.limits.memory_bytes,0)?,|sum,v|->Result<u64>{
                sum.checked_add(crate::native_program::value_bytes(v,b.limits.memory_bytes,0)?).ok_or_else(||"E_LIMIT: retained Animation context".into())})?;
            *self.artwork_context_cache.borrow_mut()=None;
            if let Ok(reservation)=self.reserve_external(bytes){
                *self.artwork_context_cache.borrow_mut()=Some(super::canvas::ArtworkContextCache{key:context_key,primary:first.clone(),pages:construction_pages.clone(),bytes,_reservation:reservation});
            }
            text["context"]=first["native"].take();text["mask"]=first["native_mask"].take();
            }
        }
        if q["mode"]=="motion-observe"{
            let head=self.animation_head(&op("spatial-motion"),b)?;
            let lex=self.animation_head(&op("context"),b)?["tokenizer"].clone();
            let reconciliation=motion_specialist::reconcile(&mut result["motionGuide"],motion_alternative.ok_or("E_INTEGRITY: missing observed motion alternative")?,&head,&lex,&text,&construction_pages,&call,b);
            if let Err(error)=reconciliation{
                b.check()?;
                let reason=error.to_string();
                if !reason.contains("E_RESOURCE")&&!reason.contains("E_LIMIT"){return Err(error);}
                result["motionGuide"]["evidence"]["learnedMotionReconciliation"]=json!({"state":"retained-exact-observation-resource-bound","inventedObservations":false});
            }
            b.output(&result)?;return Ok(result);
        }
        if q["mode"]=="detail-velocity"{
            let time=finite(&q["time"])? as f32;if !(0.0..=1.0).contains(&time){return Err("E_RANGE: shared temporal integration time".into());}
            let state=detail_tensor(q,latent,latents,b)?;
            let mut answer=call("flow",json!({"tensors":{"state":state,"time":{"shape":[1],"values":[time]},
                "native":text["context"].take(),"native_mask":text["mask"].take()},"controls":{"animationVelocityProbe":true,"animationContexts":construction_pages}}),b)?;
            if answer["animationVelocityProbe"]!=true{return Err("E_INTEGRITY: actual temporal field did not return a velocity".into());}
            result["time"]=json!(time);result["inputWireSha256"]=json!(format!("{:x}",Sha256::digest(operative::field(q,"state")?.as_bytes())));
            result["latentWire"]=json!(detail_wire(&answer["outputs"]["state"].take(),latent,latents,b)?);
            b.output(&result)?;return Ok(result);
        }
        if q["mode"]=="localize"{
            // The acquired BCE head estimates *editable* probability, not
            // protected ownership. An estimate grants no permission to alter
            // any pixel: the host intersects it with the owner's exact scope.
            b.charge((stride as u64).saturating_mul(32),0)?;b.check()?;
            let rgba=super::canvas::bytes(operative::field(q,"image")?,stride)?;
            let raw=format!("{:x}",Sha256::digest(&rgba));
            if raw!=operative::field(q,"imageSha256")?{
                return Err("E_INTEGRITY: E04 localization frame mismatch".into())
            }
            let values=(0..4).flat_map(|k|rgba.chunks_exact(4).map(move|p|p[k]as f32/127.5-1.)).collect::<Vec<_>>();
            let mut proposed=call("edit-localization",json!({"image":{"shape":[1,4,h,w],"values":values},
                "native":text["context"].take(),"native_mask":text["mask"].take()}),b)?;
            let prediction=proposed["outputs"]["probability"].take();
            if prediction["shape"]!=json!([1,1,h,w]){return Err("E_SHAPE: E04 editable probability".into())}
            let row=prediction["values"].as_array().filter(|v|v.len()==stride/4).ok_or("E_SHAPE: E04 mask grid")?;
            let mut bytes=Vec::new();bytes.try_reserve_exact(row.len())?;
            for (j,y) in row.iter().enumerate(){
                if j%4096==0{b.check()?;}
                let value=finite(y)?;
                if !(0.0..=1.).contains(&value){return Err("E_NUMERIC: invalid E04 edit probability".into())}
                bytes.push((value*255.).round()as u8);
            }
            result["imageSha256"]=json!(raw);
            result["probability"]=json!(encode(&bytes));
            result["maskSha256"]=json!(format!("{:x}",Sha256::digest(&bytes)));
            b.output(&result)?;return Ok(result)
        }
        let mut key=Sha256::new();
        key.update(b"asterion.e04-sequence/1");key.update(super::canvas::bytes(operative::field(q,"seed")?,32)?);
        let mut noise=Vec::new();noise.try_reserve_exact(latents)?;
        for i in 0..latents{b.charge(96,0)?;noise.push(super::canvas::gaussian(&key,i,0,0)as f32);}
        let mut args=json!({"native":text["context"].take(),"native_mask":text["mask"].take(),
            "state":{"shape":latent,"values":noise},"time":{"shape":[1],"values":[0]}});
        drop(noise);
        let mut prior=q.get("previous").map(|_|super::canvas::bytes(operative::field(q,"previous")?,stride*2)).transpose()?;
        let anchor=q.get("anchor").map(|_|super::canvas::bytes(operative::field(q,"anchor")?,stride)).transpose()?;
        let keys=q.get("keys").map(|row|KeyFrames::read(row,stride,prior.is_some(),b)).transpose()?;
        let mut _appearance_workspace=None;
        // Multiple exact K01 references remain distinct acquired context
        // pages. They must all belong to the selected Knowledge closure.
        let character_rows=q.get("characterAnchors").map(|v|v.as_array().ok_or("E_TYPE: actual E04 character source roster")).transpose()?;
        if q.get("appearanceHistory").is_some()&&!appearance_trained{return Err("E_CAPABILITY: historical appearance requires the actual acquired E04 appearance head".into());}
        if character_rows.is_some()&&!appearance_trained{return Err("E_CAPABILITY: character appearance pages require the acquired E04 appearance head".into());}
        let mut character_sources=Vec::new();let mut _character_memory=None;
        if let Some(rows)=character_rows{
            let knowledge=q["knowledge"].as_array().ok_or("E_TYPE: exact E04 Knowledge roster")?;
            let selected=knowledge.iter().filter(|v|v["profile"]=="K01").map(|v|operative::field(v,"sha256")).collect::<Result<std::collections::BTreeSet<_>>>()?;
            if selected.len()!=rows.len()||rows.len()<2{return Err("E_BINDING: complete independent E04 Character appearance roster".into());}
            let bytes=(stride as u64).checked_mul(rows.len()as u64).ok_or("E_LIMIT: independent character appearance source bytes")?;
            if bytes>b.limits.memory_bytes.saturating_sub(reserve){return Err("E_RESOURCE_EXHAUSTED: actual independent character source raster bank".into());}
            _character_memory=Some(self.reserve_external(bytes)?);
            let mut seen=std::collections::BTreeSet::new();
            for row in rows{
                let identity=operative::field(row,"characterSha256")?;let resource=operative::field(row,"canonicalResourceSha256")?;let projection=operative::field(row,"projectionSha256")?;
                let valid=|v:&str|v.len()==64&&v.bytes().all(|b|b.is_ascii_hexdigit());
                if !valid(identity)||!valid(resource)||!valid(projection)||!selected.contains(identity)||!seen.insert(identity){return Err("E_BINDING: unique selected Character source and canonical pin".into());}
                let data=super::canvas::bytes(operative::field(row,"rgba")?,stride)?;
                b.charge(stride as u64,0)?;
                if format!("{:x}",Sha256::digest(&data))!=projection{return Err("E_INTEGRITY: actual Character projection digest".into());}
                character_sources.push((identity,resource,projection,data));
            }
        }
        if appearance_trained{
            // Compiled Knowledge pages are retained. The acquired structural
            // head adds the exact source opening/current pair as a separate
            // causally observed page, not another shot or hidden future key.
            let current=prior.as_deref().map(|p|(&p[..stride],Some(&p[stride..]))).or_else(||keys.as_ref().map(|k|(k.opening.as_slice(),None))).or_else(||anchor.as_deref().map(|a|(a,None)));
            if current.is_some()||!character_sources.is_empty(){
                let graph=self.animation_head(&op("native-construction"),b)?;
                let nodes=positive(&graph["inputs"]["labels"]["shape"][1])?;
                let tokens=positive(&graph["inputs"]["labels"]["shape"][2])?;
                if slots!=capacity+nodes||graph["inputs"]["fields"]["shape"]!=json!([1,nodes,16]){return Err("E_SHAPE: acquired causal appearance construction".into());}
                let per_page=(slots*width+slots)as u64*40+8192;
                let mut receipts=Vec::new();
                // The exact stable anchor is useful across physical cuts.
                // Never force same-position identity or duplicate an already
                // consumed opening; the ordinary source-conditioned latent
                // and explicit authored shot direction remain authoritative.
                let mut sources=Vec::new();
                if let Some((first,next))=current{sources.push(("current-known",first,next,None,None));
                    if let Some(identity)=anchor.as_deref(){if identity!=first&&next.is_none_or(|v|v!=identity){sources.push(("sequence-opening",identity,None,None,None));}}}
                for (character,resource,projection,data) in &character_sources{sources.push(("character-reference",data.as_slice(),None,Some((*character,*resource,*projection)),None));}
                // Historical pages use the very same acquired
                // appearance encoder as observed opening samples.
                let mut history=Vec::<(u64,String,Vec<u8>)>::new();let mut history_holds=Vec::new();
                if let Some(request)=q.get("appearanceHistory"){
                    if request["schema"]!="e04.observed-source-plane-appearance-history/1"{return Err("E_TYPE: actual causal appearance history schema".into());}
                    let before=request["consumedBefore"].as_u64().filter(|v|*v>0).ok_or("E_EVIDENCE: actual consumed source-plane clock")?;
                    if q["motionClock"]["schema"]=="e04.film-motion/1"&&q["motionClock"]["offset"]!=before{return Err("E_BINDING: observed appearance and actual film clock disagree".into());}
                    let rows=request["frames"].as_array().ok_or("E_TYPE: actual source-plane history rows")?;
                    let mut seen_frames=std::collections::BTreeSet::new();
                    let mut seen=std::collections::BTreeSet::new();
                    let available=(b.limits.memory_bytes.saturating_sub(reserve)/3).min(self.available_memory()?);
                    let mandatory=per_page.checked_mul(sources.len()as u64).ok_or("E_LIMIT: actual context pages")?;
                    let per_history=per_page.checked_add(stride as u64).ok_or("E_LIMIT: actual historical context and source bytes")?;
                    let mut room=available.saturating_sub(mandatory);
                    for row in rows{
                        let frame=row["sourceFrame"].as_u64().filter(|v|*v<before).ok_or("E_EVIDENCE: future source-plane appearance is not a causal lesson")?;
                        let sha=operative::field(row,"sha256")?;
                        if sha.len()!=64||!sha.bytes().all(|v|v.is_ascii_hexdigit())||!seen.insert(sha)||!seen_frames.insert(frame){return Err("E_BINDING: unique observed historical appearance pins".into());}
                        if room<per_history{continue;}
                        let Ok(held)=self.reserve_external(stride as u64)else{continue};
                        let data=super::canvas::bytes(operative::field(row,"rgba")?,stride)?;
                        b.charge(stride as u64,0)?;
                        if format!("{:x}",Sha256::digest(&data))!=sha{return Err("E_INTEGRITY: actual prior source-plane appearance bytes".into());}
                        if sources.iter().any(|(_,a,z,_,_)|*a==data.as_slice()||z.is_some_and(|v|v==data.as_slice())){continue;}
                        room-=per_history;history_holds.push(held);history.push((frame,sha.to_owned(),data));
                    }
                }
                for (frame,_,data) in &history{sources.push(("historical-source-plane",data.as_slice(),None,None,Some(*frame)));}
                // Context cache stores the complete stable independent
                // source roster, not whichever character was processed last.
                let multi_key=if !character_sources.is_empty()||!history.is_empty(){let mut scope=json!({
                    "revision":self.source.revision(),"extent":[w,h,nodes,tokens],"specialistRoute":requested,
                    "characters":character_sources.iter().map(|(c,r,p,_)|json!([c,r,p])).collect::<Vec<_>>(),
                    "opening":anchor.as_deref().map(|a|format!("{:x}",Sha256::digest(a)))});
                    if !history.is_empty(){scope["historicalSourcePlanes"]=json!(history.iter().map(|(frame,sha,_)|json!([frame,sha])).collect::<Vec<_>>());}
                    Some(operative::digest_metered("e04-independent-character-appearance/1",&scope,&mut |n|b.charge(n,0))?)}else{None};
                let mut multi_retained=serde_json::Map::new();
                let multi_cached=multi_key.as_ref().and_then(|key|self.e04_opening_appearance_cache.borrow().as_ref().filter(|row|&row.key==key).map(|row|row.primary.clone()));
                let needed=per_page.checked_mul(sources.len()as u64).ok_or("E_LIMIT: causal appearance context pages")?;
                let available=b.limits.memory_bytes.saturating_sub(reserve)/3;
                if needed>available{return Err("E_RESOURCE_EXHAUSTED: actual E04 causal appearance context pages".into());}
                let _appearance_hold=self.reserve_external(needed)?;
                for (role,first,next,character,history_frame) in sources{
                    let first_sha=format!("{:x}",Sha256::digest(first));
                    let stable=next.is_none()&&(anchor.as_deref()==Some(first)||character.is_some()||history_frame.is_some());
                    let cache_key=if stable&&multi_key.is_none(){Some(operative::digest_metered("e04-actual-opening-appearance/1",&json!({"revision":self.source.revision(),"source":first_sha,
                        "extent":[w,h,nodes,tokens],"specialistRoute":requested}),&mut |n|b.charge(n,0))?)}else{None};
                    let cached=if stable&&multi_key.is_some(){multi_cached.as_ref().and_then(|cache|cache.get(&first_sha).cloned())}else{cache_key.as_ref().and_then(|key|self.e04_opening_appearance_cache.borrow().as_ref().filter(|row|&row.key==key).map(|row|row.primary.clone()))};
                    let reused=cached.is_some();
                    let outputs=if let Some(row)=cached{row}else{
                        // This alias exists only after a real paired
                        // original taught both relation and conditioning
                        // heads. Use exactly the same observed two-frame
                        // patch matcher and graph relation as acquisition.
                        let (fields,linked)=if causal_motion_trained&&next.is_some(){
                            // Do not exhaust the real production window's
                            // work grant before its learned flow runs.
                            let whole=b.limits.work;
                            b.limits.work=b.work.saturating_add(whole.saturating_sub(b.work)/8).min(whole);
                            let observed=appearance_memory::from_bytes_motion(w,h,first,next.unwrap(),nodes,tokens,b);
                            b.limits.work=whole;
                            match observed{
                                Ok(v)=>v,
                                Err(e) if e.to_string().contains("E_RESOURCE")||e.to_string().contains("E_BUDGET")||e.to_string().contains("E_LIMIT")=>{
                                    b.check()?;(appearance_memory::from_bytes(w,h,first,next,nodes,tokens,b)?,0)
                                },
                                Err(e)=>return Err(e),
                            }
                        }else{(appearance_memory::from_bytes(w,h,first,next,nodes,tokens,b)?,0)};
                        if linked>0{result["causalMotionAppearanceRelations"]=json!(linked);}
                        let mut encoded=call(if linked>0{"causal-motion-construction"}else{"native-construction"},fields,b)?;encoded["outputs"].take()
                    };
                    if outputs["context"]["shape"]!=json!([1,nodes,width])||outputs["mask"]["shape"]!=json!([1,1,1,nodes]){return Err("E_SHAPE: actual learned appearance memory".into());}
                    if stable&&multi_key.is_some()&&multi_cached.is_none(){multi_retained.insert(first_sha.clone(),outputs.clone());}
                    if !reused{if let Some(key)=cache_key{
                        let bytes=crate::native_program::value_bytes(&outputs,b.limits.memory_bytes,0)?;
                        *self.e04_opening_appearance_cache.borrow_mut()=None;
                        if let Ok(reservation)=self.reserve_external(bytes){
                            *self.e04_opening_appearance_cache.borrow_mut()=Some(super::canvas::ArtworkContextCache{key,primary:outputs.clone(),pages:Vec::new(),bytes,_reservation:reservation});
                        }
                    }}
                    let mut native=args["native"].clone();let mut mask=args["native_mask"].clone();
                    for(target,name,offset,count)in[(&mut native,"context",capacity*width,nodes*width),(&mut mask,"mask",capacity,nodes)]{
                        let values=outputs[name]["values"].as_array().filter(|v|v.len()==count).ok_or("E_SHAPE: actual learned appearance memory row")?;
                        let dest=target["values"].as_array_mut().filter(|v|v.len()==offset+count).ok_or("E_SHAPE: actual causal appearance context extent")?;
                        dest[offset..offset+count].clone_from_slice(values);
                    }
                    if q.get("animationConstruction").is_none()&&q.get("writing").is_none()&&receipts.is_empty(){args["native"]=native;args["native_mask"]=mask;}
                    else{construction_pages.push(json!({"native":native,"native_mask":mask}));}
                    let mut receipt=json!({"role":role,"firstSha256":first_sha,
                        "secondSha256":next.map(|z|format!("{:x}",Sha256::digest(z))),"knownFrames":1+usize::from(next.is_some()),"reusedExactOpeningContext":reused});
                    if let Some((identity,resource,_))=character{receipt["characterSha256"]=json!(identity);receipt["canonicalResourceSha256"]=json!(resource);}
                    if let Some(frame)=history_frame{receipt["sourceFrame"]=json!(frame);receipt["priorGeneratedOrAuthoredSourcePlane"]=json!(true);receipt["reusedExactObservedAppearanceContext"]=json!(reused);}
                    receipts.push(receipt);
                }
                if let Some(key)=multi_key.filter(|_|multi_cached.is_none()){
                    let retained=Value::Object(multi_retained);
                    let bytes=crate::native_program::value_bytes(&retained,b.limits.memory_bytes,0)?;
                    if let Ok(reservation)=self.reserve_external(bytes){
                        *self.e04_opening_appearance_cache.borrow_mut()=Some(super::canvas::ArtworkContextCache{key,primary:retained,pages:Vec::new(),bytes,_reservation:reservation});
                    }
                }
                result["appearanceMemoryReceipt"]=json!({"schema":appearance_memory::MARKER,"pages":receipts,"futureFramesUsed":false,"identityEstablished":false});
                // Keep the reservation through the numerical invocation.
                // The existing window reserve includes baseline context; the
                // additional pages are dropped only after its invocation.
                _appearance_workspace=Some(_appearance_hold);
            }
        }
        let condition=|rgba:&[u8],next:Option<&[u8]>,b:&mut Budget<'_>|->Result<Value>{
            b.charge(stride as u64*if motion_prefix{32}else{16},0)?;
            let image=|bytes:&[u8]|json!({"shape":[1,4,h,w],"values":(0..4).flat_map(|k|bytes.chunks_exact(4).map(move|p|p[k]as f32/127.5-1.)).collect::<Vec<_>>()});
            let mut input=json!({"media":image(rgba)});
            if motion_prefix{input["next"]=image(next.unwrap_or(rgba));}
            let mut encoded=call("source-encode",input,b)?;
            let projected=encoded["outputs"]["latent"].take();
            if projected["shape"]!=*latent||projected["values"].as_array().is_none_or(|v|v.len()!=latents){
                return Err("E_SHAPE: actual Animation source latent".into())
            }
            Ok(projected)
        };
        let field=if let Some(source)=prior.as_deref().map(|p|&p[stride..]).or_else(||keys.as_ref().map(|k|k.opening.as_slice())).or(anchor.as_deref()){
            let mut projected=if motion_prefix{if let Some(previous)=prior.as_deref(){
                result["conditionedOnActualPreviousPair"]=json!(true);condition(&previous[..stride],Some(&previous[stride..]),b)?
            }else{condition(source,None,b)?}}else{condition(source,None,b)?};
            // Reintroduce the stable appearance in feature space rather than
            // replacing the current pose with a repeated copy of frame zero.
            if let (Some(_),Some(identity))=(&prior,&anchor){
                let gain=q["recall"].as_f64().filter(|v|(0.0..=1.0).contains(v)).ok_or("E_RANGE: E04 appearance recall")?;
                if gain>0.&&m.exports.contains_key(&op("artwork-source")){
                    let extra=transport::workspace(axes,width,latents)?;
                    if reserve.checked_add(extra).is_some_and(|n|n<=b.limits.memory_bytes){
                        if let Ok(_features)=self.reserve_external(extra){
                            let recall=condition(identity,None,b)?;
                            result["appearanceRecall"]=transport::recall(&mut projected,&recall,source,identity,
                                [frames,h,w],axes,width,gain,&call,b)?;
                        }else{result["appearanceRecall"]=json!({"state":"current-pose-retained-resource-bound"});}
                    }else{result["appearanceRecall"]=json!({"state":"current-pose-retained-resource-bound"});}
                }else if gain>0.{
                    // Older acquired editions lacking the feature head retain
                    // their original same-index behavior.
                    let recall=condition(identity,None,b)?;
                    b.charge(latents as u64*16,0)?;
                    for i in 0..latents{
                        let a=finite(&projected["values"][i])?;
                        let z=finite(&recall["values"][i])?;
                        projected["values"][i]=json!(((1.-gain)*a+gain*z)as f32);
                    }
                }
            }
            if let Some(keys)=&keys{
                if let Some(ref target)=keys.closing{
                    let final_features=condition(target,None,b)?;
                    if let Some(settings)=q.get("transport"){
                        let extra=transport::workspace(axes,width,latents)?;
                        if reserve.checked_add(extra).is_none_or(|n|n>b.limits.memory_bytes){
                            return Err("E_RESOURCE_EXHAUSTED: E04 drawing transport".into())
                        }
                        let _features=self.reserve_external(extra)?;
                        result["transport"]=transport::guide(settings,keys,&mut projected,&final_features,
                            source,target,[frames,h,w],axes,width,&call,b)?;
                    }else{
                        keys.guide(&mut projected,&final_features,frames,axes,latents,b)?;
                    }
                }
            }
            args["source"]=projected;"flow-source"
        }else{"flow"};
        let mut controls=json!({});
        if q.get("steps").is_some(){controls["steps"]=json!(steps);result["integrationSteps"]=json!(steps);}
        if !construction_pages.is_empty(){controls["animationContexts"]=json!(construction_pages);}
        let inputs=if controls.as_object().is_some_and(|m|!m.is_empty()){json!({"tensors":args,"controls":controls})}else{args};
        let mut evolved=call(field,inputs,b)?;
        let mut decoded=call("decode",json!({"latent":evolved["outputs"]["state"].take()}),b)?;
        let clip=crate::knowledge_media::animation_plate(decoded["outputs"]["media"].take(),q,b)?;
        if clip["shape"]!=json!([1,4,frames,h,w]){return Err("E_SHAPE: E04 NCTHW decoder extent".into())}
        let values=clip["values"].as_array().filter(|v|v.len()==samples).ok_or("E_SHAPE: E04 decoded samples")?;
        let mut rgba=Vec::new();rgba.try_reserve_exact(samples)?;
        for pixel in 0..samples/4{
            b.charge(48,0)?;
            for ch in 0..4{
                rgba.push(((finite(&values[ch*(samples/4)+pixel])?.clamp(-1.,1.)+1.)*127.5).round()as u8);
            }
        }
        drop(clip);
        let seam=if let Some(previous)=prior.as_mut(){
            let extra=boundary_motion::workspace(w,h)?;
            let workspace=if reserve.checked_add(extra).is_some_and(|v|v<=b.limits.memory_bytes)&&previous[..stride]!=previous[stride..]{
                self.reserve_external(extra).ok()
            }else{None};
            let registered=if workspace.is_some(){
                // Keep the remaining mandatory splice/output work admitted
                // even if optional dense motion observation is too costly.
                // Reuse the same cancellation and work ledger, never refund
                // completed correspondence search.
                let mandatory=(stride as u64).saturating_mul((frames as u64).saturating_mul(180))
                    .saturating_add((samples as u64).saturating_mul(256));
                let prior_limit=b.limits.work;
                let optional_limit=prior_limit.saturating_sub(mandatory);
                if optional_limit>b.work{
                    b.limits.work=optional_limit;
                    let result=(||->Result<_>{
                        let field=crate::knowledge_media::animation_boundary_motion(previous,w,h,b)?;
                        if field.is_empty(){return Ok(None);}
                        let table:[f64;256]=std::array::from_fn(|i|{let v=i as f64/255.;if v<=0.04045{v/12.92}else{libm::pow((v+0.055)/1.055,2.4)}});
                        boundary_motion::transport(previous,w,h,&field,&table,b)
                    })();
                    b.limits.work=prior_limit;
                    match result{
                        Ok(v)=>v,
                        Err(e) if e.to_string().contains("E_RESOURCE")||e.to_string().contains("E_LIMIT")=>{
                            b.check()?;None
                        }
                        Err(e)=>return Err(e)
                    }
                }else{None}
            }else{None};
            Some(splice_registered(&mut rgba,previous,stride,registered.as_ref(),b)?)
        }else{None};
        let start=seam.as_ref().map_or(0,|s|s.start);
        b.charge(samples as u64*12,0)?;b.check()?;
        if let Some(clock)=q.get("motionClock"){
            // Absolute cut time begins AFTER the seam. An unused decoder
            // tail beyond a drawing key or cut cannot affect the observed
            // motion. Clamp against the authored interval, not draft size.
            let (at,left,direction)=crate::knowledge_media::motion_window_bounds(clock,prior.is_some())?;
            let mut visible=(frames-start).min(left).min(direction);
            if let Some(k)=&keys{
                if k.offset>at||k.duration-k.offset>left{return Err("E_CLOCK: drawing outside E04 Motion".into())}
                visible=visible.min(k.duration-k.offset);
            }
            let adaptive_policy=match q.get("motionAdaptiveRetimePolicy"){
                None=>false,
                Some(value)if value=="reciprocal-anchor-clock/1"&&clock["schema"]=="e04.film-motion/1"=>true,
                _=>return Err("E_CLOCK: exact adaptive original film retiming policy required".into()),
            };
            let motion=q["knowledge"].as_array().ok_or("E_TYPE: actual Motion roster")?.iter()
                .filter(|r|r["model"]["kind"]=="Motion").collect::<Vec<_>>();
            let direction=if !motion.is_empty()&&motion.iter().all(|r|r["motionNativeLaw"]["regionalIntervals"].is_object())&&
                (!adaptive_policy||motion.iter().all(|r|r["motionNativeLaw"]["adaptive"]==false)||
                    motion.len()==1&&(motion[0]["motionNativeLaw"]["cycle"]==false&&motion[0]["motionNativeLaw"]["finiteAdaptiveIndex"].is_object()||
                        motion[0]["motionNativeLaw"]["cycle"]==true&&motion[0]["motionNativeLaw"]["cyclicAdaptivePaths"].is_object())){
                self.animation_regional_pages(&motion,&mut rgba[start*stride..(start+visible)*stride],w,h,clock,adaptive_policy,b)?
            }else{crate::knowledge_media::retime_window_with_loader(&mut rgba[start*stride..(start+visible)*stride],
                w,h,&q["knowledge"],clock,adaptive_policy,b,|row,b|self.animation_motion_law(row,b))?};
            if adaptive_policy{result["motionAdaptiveRetimePolicy"]=json!("reciprocal-anchor-clock/1");}
            if direction["schema"]=="asterion.e04-retiming-witnesses/1"{
                if !direction["directional"].is_null(){result["directionalMotionAlignment"]=direction["directional"].clone();}
                if !direction["adaptive"].is_null(){result["adaptiveMotionAlignment"]=direction["adaptive"].clone();}
            }else if !direction.is_null(){result["directionalMotionAlignment"]=direction;}
            result["motionClock"]=clock.clone();
            let paged=q["knowledge"].as_array().ok_or("E_TYPE: Motion law roster")?.iter().filter(|r|r["motionNativeLaw"].is_object())
                .map(|r|json!({"namespace":r["namespace"],"revision":r["revision"],"sha256":r["sha256"],"manifestChunk":r["manifestChunk"],
                    "lawSha256":r["motionNativeLaw"]["sha256"],"intervals":r["motionNativeLaw"]["intervals"],"verifiedCompleteSource":true}))
                .collect::<Vec<_>>();
            if !paged.is_empty(){result["motionNativeLawSources"]=json!(paged);}
        }
        if let Some(keys)=&keys{
            result["decodedBeforeKeysSha256"]=json!(format!("{:x}",Sha256::digest(&rgba[start*stride..])));
            if let Some(policy)=q.get("registeredDrawingResidual"){
                if policy["schema"]!="e04.registered-drawing-residual/1"||policy.as_object().is_none_or(|v|v.len()!=2){
                    return Err("E_CLOCK: actual registered drawing continuity contract".into());
                }
                let consumed=positive(&policy["consumedDirectionFrames"])?;
                let used=(frames-start).min(consumed).min(keys.duration-keys.offset);
                if used==0{return Err("E_CLOCK: no consumed drawing frames".into());}
                let opening=(keys.offset==0).then_some(keys.opening.as_slice());
                let closing=keys.closing.as_deref().filter(|_|keys.offset+used==keys.duration);
                let clip=&mut rgba[start*stride..(start+used)*stride];
                let mut supported=0;let mut completed=true;
                if opening.is_some()||closing.is_some(){
                    let extra=key_residual::workspace(clip.len(),w,h)?;
                    let hold=if reserve.checked_add(extra).is_some_and(|n|n<=b.limits.memory_bytes){self.reserve_external(extra).ok()}else{None};
                    if hold.is_some(){
                        let prior_limit=b.limits.work;
                        let mandatory=(samples as u64).saturating_mul(256);
                        b.limits.work=prior_limit.saturating_sub(mandatory).max(b.work);
                        let r=key_residual::constrain(clip,opening,closing,w,h,b);
                        b.limits.work=prior_limit;
                        match r{
                            Ok(n)=>supported=n,
                            Err(e) if e.to_string().contains("E_RESOURCE")||e.to_string().contains("E_LIMIT")=>{b.check()?;completed=false;key_residual::pin(clip,opening,closing,stride);}
                            Err(e)=>return Err(e),
                        }
                    }else{completed=false;key_residual::pin(clip,opening,closing,stride);}
                }
                result["registeredDrawingResidual"]=json!({"schema":policy["schema"],"consumedFrames":used,"openingPinned":opening.is_some(),
                    "closingPinned":closing.is_some(),"supportedPixelFrames":supported,"registeredCorrectionCompleted":completed,"discardedTailUnchanged":true});
            }else{keys.constrain(&mut rgba[start*stride..],stride,b)?;}
            result["keyframeSpace"]=json!("unprojected-scene-plate/1");
        }
        let emitted=&rgba[start*stride..];
        result["sourceConditioned"]=json!(field=="flow-source");
        result["splice"]=json!(start);
        result["boundaryResidual"]=seam.as_ref().map_or(Value::Null,|s|json!(s.residual));
        // These observations describe the actual native splice before any
        // separately requested K06 motion retiming/keyframe correction.
        if let Some(s)=seam{result["boundaryContinuation"]=json!({"space":"linear-premultiplied-rgba","motionPredictedPixels":s.motion_pixels,"observedClearBackingPixels":s.clear_pixels,"unmatchedLearnedEventPixelsPreserved":s.protected_new_pixels,"futureObservationClaimed":false,
            "beforeMotionRetiming":true,"firstIncrementRmsBefore":s.increment_before,"firstIncrementRmsAfter":s.increment_after,
            "correctedFrames":s.frames_corrected,"tailPreserved":true});}
        result["orderedRgba"]=json!(encode(emitted));
        result["sha256"]=json!(format!("{:x}",Sha256::digest(emitted)));
        b.output(&result)?;Ok(result)
    }
}

#[cfg(test)]
mod movie_budget_tests {
    use super::*;
    #[test]
    fn resumed_key_window_only_consumes_the_remaining_ease(){
        let keys=KeyFrames{opening:vec![],closing:Some(vec![]),duration:101,offset:80};
        let first=keys.blend_phase(8,0,8);let last=keys.blend_phase(8,7,8);
        assert!(first>0.&&first<0.15);assert!(last>first&&last<1.);
        assert!((first-(1.-(0.2f64*0.2*(3.-0.4))/(0.21f64*0.21*(3.-0.42)))).abs()<1e-12);
        let final_key=KeyFrames{offset:100,..keys};
        assert_eq!(final_key.blend_phase(8,0,8),1.);
    }
    #[test]
    fn native_splice_continues_actual_increment_and_preserves_learned_tail()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let prior=[80,80,80,255,255,0,0,0,100,100,100,255,0,0,255,0];
        let mut clip=vec![];
        for value in [72,92,96,98,105,110,115,120]{
            clip.extend_from_slice(&[value,value,value,255,0,255,0,0]);
        }
        let untouched=clip.clone();
        let seam=splice(&mut clip,&prior,8,&mut b)?;
        assert_eq!(seam.start,2);
        assert!(seam.increment_before>0.01);
        assert!(seam.increment_after<seam.increment_before*0.1);
        assert_eq!(&clip[seam.start*8+4..seam.start*8+8],&[0,0,0,0]);
        let end=(seam.start+seam.frames_corrected)*8;
        assert_eq!(&clip[end..],&untouched[end..]);
        Ok(())
    }
    #[test]
    fn actual_motion_boundary_cancels_the_old_material_ghost_and_keeps_the_learned_tail()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:10_000_000,..Default::default()},&cancel);
        let (w,h)=(24usize,8usize);let stride=w*h*4;
        let mut prior=vec![0u8;2*stride];
        for(frame,x0) in [(0,2),(1,6)]{for y in 2..6{for x in x0..x0+3{
            let p=frame*stride+(y*w+x)*4;
            prior[p..p+4].copy_from_slice(&[200,((x-x0)*60)as u8,30,255]);
        }}}
        let mut clip=vec![0u8;8*stride];
        for frame in 0..8{let from=usize::from(frame>0)*stride;clip[frame*stride..(frame+1)*stride].copy_from_slice(&prior[from..from+stride]);}
        let untouched=clip.clone();let mut naive=clip.clone();
        let baseline=splice(&mut naive,&prior,stride,&mut b)?;
        let field=vec![([4.,0.],1.);w.div_ceil(8)*h.div_ceil(8)];
        let table:[f64;256]=std::array::from_fn(|i|{let v=i as f64/255.;if v<=0.04045{v/12.92}else{libm::pow((v+0.055)/1.055,2.4)}});
        let target=boundary_motion::transport(&prior,w,h,&field,&table,&mut b)?.unwrap();
        let motion=splice_registered(&mut clip,&prior,stride,Some(&target),&mut b)?;
        assert_eq!(motion.start,baseline.start);
        let at=|frame:usize,x:usize|frame*stride+(3*w+x)*4+3;
        assert_eq!(naive[at(baseline.start,6)],255);assert_eq!(naive[at(baseline.start,10)],0);
        assert_eq!(clip[at(motion.start,6)],0);assert_eq!(clip[at(motion.start,10)],255);
        assert_eq!(motion.motion_pixels,12);assert_eq!(motion.clear_pixels,12);
        let end=(motion.start+motion.frames_corrected)*stride;assert_eq!(&clip[end..],&untouched[end..]);
        Ok(())
    }
    #[test]
    fn disoccluded_and_independent_decoded_event_pixels_are_not_replaced_by_old_motion()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let stride=12;
        let prior=[80,80,80,255,0,0,0,0,100,100,100,255,
            100,100,100,255,0,0,0,0,100,100,100,255];
        let mut clip=vec![];
        for (frame,value) in [72,92,96,98,105,110,115,120].into_iter().enumerate(){
            clip.extend_from_slice(&[value,value,value,255]);
            clip.extend_from_slice(if frame<2{&[0,0,0,0]}else{&[30,220,180,255]});
            clip.extend_from_slice(if frame<2{&[100,100,100,255]}else{&[240,10,20,255]});
        }
        let untouched=clip.clone();
        let seam=splice(&mut clip,&prior,stride,&mut b)?;
        assert_eq!(seam.start,2);
        assert!(seam.protected_new_pixels>=2);
        for frame in seam.start..clip.len()/stride{
            assert_eq!(&clip[frame*stride+4..(frame+1)*stride],&untouched[frame*stride+4..(frame+1)*stride]);
        }
        assert!(seam.increment_after<seam.increment_before);
        Ok(())
    }
    #[test]
    fn movie_index_does_not_require_memory_for_rendering_retained_frames(){
        assert_eq!(movie_index_reserve(160,512*160+65536).unwrap(),147456);
        assert!(movie_index_reserve(160,147455).is_err());
        assert!(movie_index_reserve(usize::MAX,u64::MAX).is_err());
    }
}
