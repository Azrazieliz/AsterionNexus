//! Read the original clip directly. The output at frame f needs only two
//! adjacent source frames, including the neighbourhood used by registration.
//! A reader therefore precedes the overwrite of both sources. For mutual
//! dependencies keep the *rendered* plate pending until its last reader;
//! the number of such plates is planned and charged before any mutation.
use super::*;

pub(super) enum Surface<'a>{
    Planar(&'a mut [Value]),
    Packed(&'a mut [u8]),
}
impl Surface<'_>{
    fn validate(&self,extent:usize,b:&mut Budget<'_>)->Result<()>{
        match self{
            Self::Planar(v) if v.len()==extent=>{
                for part in v.chunks(4096){
                    b.check()?;
                    if part.iter().any(|sample|sample.as_f64().is_none_or(|x|!x.is_finite()||x.abs()>f32::MAX as f64)){
                        return Err("E_NUMERIC: animation sample".into())
                    }
                }
            }
            Self::Packed(v) if v.len()==extent=>{},
            _=>return Err("E_SHAPE: exact Motion planes".into()),
        }
        Ok(())
    }
    #[inline]
    pub(super) fn at(&self,index:usize,plane:usize)->f64{
        match self{
            Self::Planar(v)=>v[index].as_f64().unwrap_or(f64::NAN),
            Self::Packed(v)=>v[(index%plane)*4+index/plane]as f64/127.5-1.,
        }
    }
    fn emit(&mut self,f:usize,plane:usize,plate:&[[f32;4]],b:&mut Budget<'_>)->Result<()>{
        let offset=f*plate.len();
        for (i,sample) in plate.iter().enumerate(){
            if i%4096==0{b.check()?}
            match self{
                Self::Planar(v)=>for c in 0..4{v[c*plane+offset+i]=json!(sample[c]);},
                Self::Packed(v)=>for c in 0..4{
                    v[(offset+i)*4+c]=(((sample[c]as f64).clamp(-1.,1.)+1.)*127.5).round()as u8;
                }
            }
        }
        Ok(())
    }
}

#[derive(Clone,Copy,Default)]
struct Position{lo:usize,frac:f64}
impl Position{
    fn pair(self)->[usize;2]{[self.lo,self.lo+1]}
}
struct Plan{order:Vec<usize>,last:Vec<usize>,peak:usize}
fn plan(map:&[Position],b:&mut Budget<'_>)->Result<Plan>{
    let n=map.len();
    if n<3{return Err("E_SHAPE: Motion interpolation needs an interior".into())}
    let interior=1..n-1;
    let mut readers=Vec::new();readers.try_reserve_exact(n)?;readers.resize(n,0usize);
    let mut last=Vec::new();last.try_reserve_exact(n)?;last.resize(n,0usize);
    let mut order=Vec::new();order.try_reserve_exact(n-2)?;
    let mut ready=Vec::new();ready.try_reserve_exact(n-2)?;
    b.charge((n as u64).checked_mul(160).ok_or("E_LIMIT: Motion schedule")?,0)?;
    for f in interior.clone(){
        if f%4096==0{b.check()?}
        if map[f].lo>=n-1||!map[f].frac.is_finite(){return Err("E_CLOCK: invalid Motion interval".into())}
        for src in map[f].pair(){if src!=f{readers[src]+=1;}}
    }
    for f in interior.clone(){if readers[f]==0{ready.push(f);}}
    let mut cursor=1;
    while order.len()<n-2{
        if order.len()%4096==0{b.check()?}
        let f=if let Some(f)=ready.pop(){f}else{
            // No destination is free. Break a dependency cycle and delay
            // this frame's publication; never replace its original early.
            while cursor<n-1&&readers[cursor]==usize::MAX{cursor+=1;}
            if cursor>=n-1{return Err("E_INTEGRITY: Motion dependency graph".into())}
            cursor
        };
        readers[f]=usize::MAX;
        for src in map[f].pair(){
            last[src]=order.len();
            if interior.contains(&src)&&readers[src]!=usize::MAX{
                readers[src]=readers[src].checked_sub(1).ok_or("E_INTEGRITY: Motion reader count")?;
                if readers[src]==0{ready.push(src);}
            }
        }
        order.push(f);
    }
    // Include both the plate being computed and all earlier unpublished
    // plates. Count exact lifetimes rather than assuming monotone rounding.
    readers.fill(usize::MAX);
    let mut blocked=0usize;let mut peak=0;
    for (i,&f) in order.iter().enumerate(){
        if i%4096==0{b.check()?}
        peak=peak.max(blocked+1);
        for src in map[f].pair(){
            if last[src]==i&&readers[src]<i{
                blocked=blocked.checked_sub(1).ok_or("E_INTEGRITY: Motion publication order")?;
            }
        }
        readers[f]=i;
        if last[f]>i{blocked+=1;}
    }
    if blocked!=0{return Err("E_INTEGRITY: unresolved Motion sources".into())}
    Ok(Plan{order,last,peak})
}

fn interpolated_pixel(source:&Surface<'_>,frame:usize,plane:usize,w:usize,h:usize,x:f64,y:f64)->Option<[f64;4]>{
    // Do not clamp an unsupported ray to the edge of the source frame: that
    // creates a long streak of unrelated repeated edge paint. Sample once
    // in premultiplied color so transparent neighbors cannot darken paint.
    if !(0. ..=(w-1)as f64).contains(&x)||!(0. ..=(h-1)as f64).contains(&y){return None;}
    let i=x.floor()as usize;let j=y.floor()as usize;let dx=x-i as f64;let dy=y-j as f64;
    let mut result=[0.;4];let start=frame*w*h;
    for (col,u) in [(i,1.-dx),((i+1).min(w-1),dx)]{for (row,v) in [(j,1.-dy),((j+1).min(h-1),dy)]{
        let pixel=premultiplied(source,start+row*w+col,plane);let mass=u*v;
        for c in 0..4{result[c]+=mass*pixel[c];}
    }}
    Some(result)
}
fn unpremultiply(p:[f64;4])->[f32;4]{
    let alpha=p[3].clamp(0.,1.);
    let rgb=|c:usize|if alpha>0.{(p[c]/alpha).clamp(0.,1.)*2.-1.}else{-1.};
    [rgb(0)as f32,rgb(1)as f32,rgb(2)as f32,(alpha*2.-1.)as f32]
}
fn frame_registered(source:&Surface<'_>,out:&mut Vec<[f32;4]>,pos:Position,plane:usize,w:usize,h:usize,
    field:&[FlowCell],b:&mut Budget<'_>)->Result<()>{
    let Position{lo,frac}=pos;let pixels=w*h;
    b.charge((pixels as u64).checked_mul(680).ok_or("E_LIMIT: registered Motion plate")?,0)?;
    out.clear();out.try_reserve_exact(pixels)?;
    for p in 0..pixels{
        if p%4096==0{b.check()?}
        if frac==0.||frac==1.{
            let at=(lo+usize::from(frac==1.))*pixels+p;
            out.push(std::array::from_fn(|c|source.at(c*plane+at,plane)as f32));continue;
        }
        let x=(p%w)as f64;let y=(p/w)as f64;
        let grid=|value:&dyn Fn(usize)->f64|bilinear((x-4.)/8.,(y-4.)/8.,w.div_ceil(8),h.div_ceil(8),value);
        let confidence=if field.is_empty(){0.}else{grid(&|i|field[i].confidence)};
        // Normalized by known support: an absent neighboring observation
        // does not pull the actual supported movement toward zero.
        let shift=|axis:usize|if confidence<=0.{0.}else{grid(&|i|field[i].delta[axis]*field[i].confidence)/confidence};
        let (dx,dy)=(shift(0),shift(1));
        let a=premultiplied(source,lo*pixels+p,plane);let z=premultiplied(source,(lo+1)*pixels+p,plane);
        let blend=|a:[f64;4],z:[f64;4]|std::array::from_fn(|c|a[c]*(1.-frac)+z[c]*frac);
        let basic=blend(a,z);
        let mut sample=basic;
        if confidence>0.{
            let left=interpolated_pixel(source,lo,plane,w,h,x-frac*dx,y-frac*dy);
            let right=interpolated_pixel(source,lo+1,plane,w,h,x+(1.-frac)*dx,y+(1.-frac)*dy);
            let (aligned,trust)=match(left,right){
                (Some(a1),Some(z1))=>{
                    let old=(0..4).map(|c|(a[c]-z[c]).powi(2)).sum::<f64>();
                    let residual=(0..4).map(|c|(a1[c]-z1[c]).powi(2)).sum::<f64>();
                    (blend(a1,z1),confidence*(1.-residual/(old+1e-14)).clamp(0.,1.)*(old/(old+1e-12)))
                },
                (Some(observed),None)=>(observed,confidence*(1.-frac)),
                (None,Some(observed))=>(observed,confidence*frac),
                (None,None)=>(basic,0.),
            };
            for c in 0..4{sample[c]=basic[c]+trust*(aligned[c]-basic[c]);}
        }
        let sample=unpremultiply(sample);
        if sample.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: interpolated Motion plane".into())}
        out.push(sample);
    }
    Ok(())
}
#[cfg(test)]
fn frame(source:&Surface<'_>,out:&mut Vec<[f32;4]>,pos:Position,plane:usize,w:usize,h:usize,b:&mut Budget<'_>)->Result<()>{
    let field=if pos.frac>1e-8&&pos.frac<1.-1e-8{displacement(source,plane,w,h,pos.lo,b)?}else{Vec::new()};
    frame_registered(source,out,pos,plane,w,h,&field,b)
}

pub(super) fn retime(source:Surface<'_>,w:usize,h:usize,t:usize,m:&Motion,gain:f64,b:&mut Budget<'_>)->Result<()>{
    retime_directional(source,w,h,t,m,gain,None,b).map(|_|())
}
pub(super) fn retime_directional(source:Surface<'_>,w:usize,h:usize,t:usize,m:&Motion,gain:f64,directions:Option<&[directional::Desired]>,b:&mut Budget<'_>)->Result<Value>{
    retime_with_adaptive(source,w,h,t,m,gain,directions,None,b)
}
pub(super) fn retime_with_adaptive(mut source:Surface<'_>,w:usize,h:usize,t:usize,m:&Motion,gain:f64,directions:Option<&[directional::Desired]>,
    adaptive:Option<&dyn adaptive_retime::DesiredClock>,b:&mut Budget<'_>)->Result<Value>{
    let axis=usize::min(i32::MAX as usize-8,usize::MAX/4);
    if w==0||h==0||w>axis||h>axis||t<3{return Err("E_SHAPE: Motion frame geometry".into())}
    let pixels=w.checked_mul(h).ok_or("E_LIMIT: Motion frame")?;
    let plane=pixels.checked_mul(t).ok_or("E_LIMIT: Motion time plane")?;
    let samples=plane.checked_mul(4).ok_or("E_LIMIT: Motion planes")?;
    let fixed=(t as u64).checked_mul(256).and_then(|n|n.checked_add((m.tracks.len()as u64).checked_mul(16)?))
        .and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: Motion phase state")?;
    let available=b.limits.memory_bytes.checked_sub(fixed).ok_or("E_RESOURCE_EXHAUSTED: Motion phase state")?;
    source.validate(samples,b)?;
    let local=b.with_memory_cap(available,|b|regional_clock(&source,t,w,h,m,b))?;
    let mut travel=Vec::new();travel.try_reserve_exact(t)?;travel.push(0.);
    let mut distance=0.;
    for f in 1..t{
        b.check()?;
        let mut change=0.;
        for c in 0..4{
            let start=c*plane+f*pixels;
            for i in start..start+pixels{
                if i%4096==0{b.check()?}
                change+=(source.at(i,plane)-source.at(i-pixels,plane)).powi(2);
            }
        }
        distance+=libm::sqrt(change);travel.push(distance);
    }
    if !distance.is_finite()||distance<=1e-10{return Err("E_INCONCLUSIVE: target has no action to retime".into())}
    let mut map=Vec::new();map.try_reserve_exact(t)?;map.resize(t,Position::default());
    for f in 1..t-1{
        if f%4096==0{b.check()?}
        let pos=(m.phase.len()-1)as f64*f as f64/(t-1)as f64;
        let j=(pos as usize).min(m.phase.len()-2);let u=pos-j as f64;
        let required=distance*((1.-u)*m.phase[j]+u*m.phase[j+1]);
        let next=travel.partition_point(|&v|v<required).clamp(1,t-1);
        let phase=((required-travel[next-1])/(travel[next]-travel[next-1]).max(1e-12)).clamp(0.,1.);
        let global=(next-1)as f64+phase;
        let desired=if local.is_empty(){global}else{(global+local[f])*0.5};
        let at=(1.-gain)*f as f64+gain*desired;
        let lo=(at as usize).min(t-2);
        map[f]=Position{lo,frac:at-lo as f64};
    }
    drop(travel);drop(local);
    let mut bank=Vec::new();let mut proof=Value::Null;let mut bank_bytes=0u64;
    let room_for=|map:&[Position],available:u64,b:&mut Budget<'_>|->Result<bool>{
        let planned=plan(map,b)?;
        let pending=(pixels as u64).checked_mul(planned.peak as u64).and_then(|v|v.checked_mul(16)).ok_or("E_LIMIT: actual directional pending frames")?;
        let field=(w.div_ceil(8)as u64).checked_mul(h.div_ceil(8)as u64).and_then(|v|v.checked_mul(std::mem::size_of::<FlowCell>()as u64)).ok_or("E_LIMIT: actual directional interpolation field")?;
        Ok(pending.checked_add(field).is_some_and(|need|need<=available))
    };
    if let Some(target)=directions.filter(|rows|rows.len()==t-1&&(m.coupling.as_ref().is_some_and(|v|!v.is_empty())||directional::informative(rows))){
        // Conservative current native correspondence search bound: the
        // actual coarse grid, up to three fine hypotheses, reciprocal
        // checks, and one alternate textured anchor per region. Enroll
        // only within the available task grant; the ordinary retimer's
        // rendering work remains separately available.
        let levels=(w.max(h).div_ceil(32).next_power_of_two()).ilog2()as u64;
        let coarse_work=(t as u64-1).saturating_mul(16*4*768).saturating_mul(1156+levels*243).saturating_add(t as u64*32000);
        let render_work=(pixels as u64).saturating_mul(t as u64).saturating_mul(2000);
        let bytes=(t as u64-1).checked_mul(std::mem::size_of::<directional::Observed>()as u64).ok_or("E_LIMIT: retained reciprocal directional source facts")?;
        if bytes<available&&coarse_work.saturating_add(render_work)<b.limits.work.saturating_sub(b.work)&&room_for(&map,available-bytes,b)?{
            bank.try_reserve_exact(t-1)?;
            for f in 0..t-1{b.check()?;
                let read=|i:usize,p:usize|{let at=(f+i)*pixels+p;if source.at(3*plane+at,plane)<0.{return None;}
                    Some(std::array::from_fn(|c|source.at(c*plane+at,plane)as f32))};
                bank.push(crate::owned_animation_corpus::borrowed_motion_regions(w,h,&read,b)?);
            }
            bank_bytes=bytes;
            let baseline=(0..t).map(|f|if f==0{0.}else if f==t-1{(t-1)as f64}else{map[f].lo as f64+map[f].frac}).collect::<Vec<_>>();
            let adaptive=if let Some(relations)=m.coupling.as_deref(){
                b.with_memory_cap(available-bank_bytes,|b|directional::choose_coupled(target,&bank,&baseline,gain,relations,b))?
            }else{None};
            let chosen=if adaptive.is_some(){adaptive}else{b.with_memory_cap(available-bank_bytes,|b|directional::choose(target,&bank,&baseline,gain,b))?};
            if let Some((times,witness))=chosen{
                let mut candidate=map.clone();
                for f in 1..t-1{let at=times[f];let lo=(at.floor()as usize).min(t-2);candidate[f]=Position{lo,frac:at-lo as f64};}
                if room_for(&candidate,available-bank_bytes,b)?{map=candidate;proof=witness;}
            }
            // Bank is reused even if the directional candidate did not
            // pass the heldout regions. Never repeat the same coarse
            // source observations in the registered interpolation.
        }
    }
    let mut local_bank=None;let mut local_proof=Value::Null;let mut local_bytes=0;
    if let Some(clock)=adaptive{
        let baseline=(0..t).map(|f|if f==0{0.}else if f==t-1{(t-1)as f64}else{map[f].lo as f64+map[f].frac}).collect::<Vec<_>>();
        let current=available-bank_bytes;
        if let Some(mut alignment)=b.with_memory_cap(current,|b|adaptive_retime::align(clock,&source,w,h,t,&baseline,gain,current,b))?{
            if alignment.resident<current&&room_for(&map,current-alignment.resident,b)?{
                if let Some(times)=alignment.candidate.take(){
                    let mut candidate=map.clone();
                    for f in 1..t-1{let at=times[f];let lo=(at.floor()as usize).min(t-2);candidate[f]=Position{lo,frac:at-lo as f64};}
                    if room_for(&candidate,current-alignment.resident,b)?{map=candidate;}
                    else{alignment.proof["clockChanged"]=json!(false);alignment.proof["clockResourceDeferred"]=json!(true);}
                }
                local_bytes=alignment.resident;local_proof=alignment.proof;local_bank=Some(alignment.bank);
            }
        }
    }
    let registered=render_with_regions(&mut source,&map,plane,w,h,available-bank_bytes-local_bytes,
        (!bank.is_empty()).then_some(bank.as_slice()),local_bank.as_deref(),b)?;
    if !local_proof.is_null(){
        local_proof["verifiedAdaptiveRegistrationCellUses"]=json!(registered);
        Ok(json!({"schema":"asterion.e04-retiming-witnesses/1","directional":proof,"adaptive":local_proof}))
    }else{Ok(proof)}
}

#[cfg(test)]
fn render(source:&mut Surface<'_>,map:&[Position],plane:usize,w:usize,h:usize,available:u64,b:&mut Budget<'_>)->Result<()>{
    render_with_regions(source,map,plane,w,h,available,None,None,b).map(|_|())
}
fn render_with_regions(source:&mut Surface<'_>,map:&[Position],plane:usize,w:usize,h:usize,available:u64,coarse:Option<&[directional::Observed]>,
    adaptive:Option<&[Vec<adaptive_retime::Anchor>]>,b:&mut Budget<'_>)->Result<usize>{
    let Plan{order,last,peak}=plan(map,b)?;
    let grid=(w.div_ceil(8)as u64).checked_mul(h.div_ceil(8)as u64).ok_or("E_LIMIT: Motion tile grid")?;
    let pending=(w as u64).checked_mul(h as u64).and_then(|n|n.checked_mul(peak as u64))
        .and_then(|n|n.checked_mul(16)).ok_or("E_LIMIT: Motion pending plates")?;
    let field_bytes=grid.checked_mul(if w<7||h<7{16}else{std::mem::size_of::<FlowCell>()as u64})
        .ok_or("E_LIMIT: adjacent Motion registration")?;
    let free=available.checked_sub(pending).filter(|n|*n>=field_bytes).ok_or("E_RESOURCE_EXHAUSTED: Motion registration and pending plates")?;
    // One flow per actual original adjacent pair, reused while the
    // dependency planner still has readers for that pair. The available
    // workspace determines how many pairs are retained, never a fixed
    // product-resolution or animation-duration ceiling.
    let cache_slots=usize::try_from((free/field_bytes).min(map.len()as u64))?;
    let mut fields=std::collections::VecDeque::<(usize,Vec<FlowCell>)>::new();
    let mut verified_uses=0usize;
    let mut final_pair_use=vec![0usize;map.len()];
    for (i,&f) in order.iter().enumerate(){if map[f].frac>1e-8&&map[f].frac<1.-1e-8{final_pair_use[map[f].lo]=i;}}
    let mut waiting=Vec::new();waiting.try_reserve_exact(map.len())?;waiting.resize_with(map.len(),||None::<Vec<[f32;4]>>);
    let mut pool=Vec::new();pool.try_reserve_exact(peak)?;
    for (i,f) in order.into_iter().enumerate(){
        b.check()?;
        let mut plate=pool.pop().unwrap_or_default();
        let pos=map[f];
        if pos.frac>1e-8&&pos.frac<1.-1e-8{
            let field=if let Some(index)=fields.iter().position(|(lo,_)|*lo==pos.lo){
                fields.remove(index).ok_or("E_INTEGRITY: retained Motion pair field")?.1
            }else{
                if fields.len()>=cache_slots{fields.pop_front();}
                displacement_with_regions(source,plane,w,h,pos.lo,coarse.and_then(|rows|rows.get(pos.lo)),adaptive.and_then(|rows|rows.get(pos.lo)).map(Vec::as_slice),b)?
            };
            verified_uses=verified_uses.checked_add(field.iter().filter(|cell|cell.adaptive).count()).ok_or("E_LIMIT: adaptive registered cell uses")?;
            frame_registered(source,&mut plate,pos,plane,w,h,&field,b)?;
            if final_pair_use[pos.lo]>i{fields.push_back((pos.lo,field));}
        }else{frame_registered(source,&mut plate,pos,plane,w,h,&[],b)?;}
        for src in map[f].pair(){
            if last[src]==i{
                if let Some(done)=waiting[src].take(){
                    source.emit(src,plane,&done,b)?;
                    pool.push(done);
                }
            }
        }
        if last[f]>i{waiting[f]=Some(plate);}
        else{
            source.emit(f,plane,&plate,b)?;
            pool.push(plate);
        }
    }
    if waiting.iter().any(Option::is_some){return Err("E_INTEGRITY: unpublished Motion output".into())}
    Ok(verified_uses)
}

#[cfg(test)]
mod tests{
    use super::*;
    use crate::operative::Limits;
    use std::sync::atomic::AtomicBool;

    #[test]
    fn adjacent_cycle_keeps_both_source_frames_until_both_outputs_are_ready(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let map=[Position::default(),Position{lo:1,frac:0.25},Position{lo:1,frac:0.75},Position::default()];
        assert_eq!(plan(&map,&mut b).unwrap().peak,2);
        let mut pixels=[0u8;16];pixels[4..8].fill(20);pixels[8..12].fill(220);pixels[12..].fill(255);
        let mut view=Surface::Packed(&mut pixels);
        assert!(render(&mut view,&map,4,1,1,47,&mut b).is_err());
        render(&mut view,&map,4,1,1,48,&mut b).unwrap();
        assert_eq!(pixels,[0,0,0,0,177,177,177,70,214,214,214,170,255,255,255,255]);
    }

    #[test]
    fn actual_large_motion_midpoint_uses_shared_registration_and_no_transparent_color_fringe(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits{work:1_000_000_000,..Default::default()},&cancel);
        let(w,h,t)=(96usize,80usize,2usize);let plane=w*h*t;
        let mut raw=vec![0u8;4*plane];
        for y in 0..h{for x in 0..w{
            let i=(y*w+x)*4;
            let value=|c:usize|(((x*13+y*7+c*17+x*y)%137)*255/136)as u8;
            let rgba=[value(0),value(1),value(2),255];
            raw[i..i+4].copy_from_slice(&rgba);
            if x+8<w&&y+4<h{let j=((w*h)+(y+4)*w+x+8)*4;raw[j..j+4].copy_from_slice(&rgba);}
        }}
        let expected=raw[(34*w+40)*4..(34*w+40)*4+4].to_vec();
        let source=Surface::Packed(&mut raw);
        let field=displacement(&source,plane,w,h,0,&mut b).unwrap();
        let centre=field[(36/8)*w.div_ceil(8)+44/8];
        assert_eq!(centre.delta,[8.,4.]);assert!(centre.confidence>0.9);
        let mut plate=Vec::new();
        frame_registered(&source,&mut plate,Position{lo:0,frac:0.5},plane,w,h,&field,&mut b).unwrap();
        // Ground truth is the actual source texture moved half of (8,4),
        // not an independently invented center blend.
        for (c,&value) in expected.iter().enumerate(){
            let pixel=((plate[36*w+44][c]as f64+1.)*127.5).round()as i32;
            assert!((pixel-value as i32).abs()<=1);
        }
        let mut alpha=[255,0,0,255,0,0,255,0];let source=Surface::Packed(&mut alpha);
        frame_registered(&source,&mut plate,Position{lo:0,frac:0.5},2,1,1,&[],&mut b).unwrap();
        assert_eq!(plate[0],[1.,-1.,-1.,0.]);
    }

    #[test]
    fn repeated_temporal_reads_reuse_the_actual_adjacent_registration(){
        let cancel=AtomicBool::new(false);let limits=Limits{work:1_000_000_000,..Default::default()};
        let(w,h,t)=(32usize,24usize,5usize);let plane=w*h*t;
        let mut original=(0..4*plane).map(|i|((i*37+i/11*5)%256)as u8).collect::<Vec<_>>();
        let mut output=original.clone();
        let map=[Position::default(),Position{lo:0,frac:0.25},Position{lo:0,frac:0.5},Position{lo:0,frac:0.75},Position::default()];
        let mut reused=Budget::new(limits,&cancel);let mut independent=Budget::new(Limits{work:1_000_000_000,..Default::default()},&cancel);
        render(&mut Surface::Packed(&mut output),&map,plane,w,h,1<<20,&mut reused).unwrap();
        let mut expected=original.clone();let reference=Surface::Packed(&mut original);
        for f in 1..t-1{
            let mut plate=Vec::new();frame(&reference,&mut plate,map[f],plane,w,h,&mut independent).unwrap();
            Surface::Packed(&mut expected).emit(f,plane,&plate,&mut independent).unwrap();
        }
        assert_eq!(output,expected);
        assert!(reused.work<independent.work);
    }

    #[test]
    fn planar_and_packed_reads_share_one_registration_without_reading_overwritten_frames(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits{work:100_000_000,..Default::default()},&cancel);
        let (t,w,h)=(9usize,11usize,9usize);let plane=w*h*t;
        let mut original=(0..4*plane).map(|i|((i*37+i/11*5)%256)as u8).collect::<Vec<_>>();
        let tensor=(0..4*plane).map(|i|json!(original[(i%plane)*4+i/plane]as f64/127.5-1.)).collect::<Vec<_>>();
        let packed=original.clone();
        for (i,lo) in [[0,1,1,3,3,3,5,5,0],[0,3,5,5,5,6,7,7,0],[0,1,4,1,1,5,7,4,0]].iter().enumerate(){
            let map=lo.iter().map(|&x|Position{lo:x,frac:(i+1)as f64*0.25}).collect::<Vec<_>>();
            let mut planar=tensor.clone();
            let mut output=packed.clone();
            render(&mut Surface::Planar(&mut planar),&map,plane,w,h,1<<20,&mut b).unwrap();
            render(&mut Surface::Packed(&mut output),&map,plane,w,h,1<<20,&mut b).unwrap();
            let mut expected=original.clone();
            let reference=Surface::Packed(&mut original);
            for f in 1..t-1{
                let mut plate=Vec::new();
                frame(&reference,&mut plate,map[f],plane,w,h,&mut b).unwrap();
                Surface::Packed(&mut expected).emit(f,plane,&plate,&mut b).unwrap();
                for (p,px) in plate.iter().enumerate(){
                    for j in 0..4{assert_eq!(planar[j*plane+f*w*h+p],json!(px[j]));}
                }
            }
            assert_eq!(output,expected);
        }
    }
}
