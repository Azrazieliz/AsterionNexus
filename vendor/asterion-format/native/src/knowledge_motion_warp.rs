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

fn frame(source:&Surface<'_>,out:&mut Vec<[f32;4]>,pos:Position,plane:usize,w:usize,h:usize,b:&mut Budget<'_>)->Result<()>{
    let Position{lo,frac}=pos;
    let pixels=w*h;
    let field=if frac>1e-8&&frac<1.-1e-8{displacement(source,plane,w,h,lo,b)?}else{Vec::new()};
    b.charge((pixels as u64).checked_mul(680).ok_or("E_LIMIT: registered Motion plate")?,0)?;
    out.clear();out.try_reserve_exact(pixels)?;
    for p in 0..pixels{
        if p%4096==0{b.check()?}
        let x=(p%w)as f64;let y=(p/w)as f64;
        let shift=|axis:usize|if field.is_empty(){0.}else{
            bilinear((x-4.)/8.,(y-4.)/8.,w.div_ceil(8),h.div_ceil(8),|k|field[k][axis])
        };
        let (dx,dy)=(shift(0),shift(1));
        let mut shifted=[[0.;2];4];let mut old=0.;let mut residual=0.;
        let mut basic=[0.;4];
        for c in 0..4{
            let k=c*plane+lo*pixels;
            let a=source.at(k+p,plane);let z=source.at(k+pixels+p,plane);
            old+=(a-z).powi(2);
            basic[c]=a*(1.-frac)+z*frac;
            shifted[c]=[
                bilinear(x-frac*dx,y-frac*dy,w,h,|i|source.at(k+i,plane)),
                bilinear(x+(1.-frac)*dx,y+(1.-frac)*dy,w,h,|i|source.at(k+pixels+i,plane)),
            ];
            residual+=(shifted[c][0]-shifted[c][1]).powi(2);
        }
        let trust=(1.-residual/(old+1e-14)).clamp(0.,1.)*(old/(old+1e-12));
        let mut sample=[0f32;4];
        for c in 0..4{
            let aligned=shifted[c][0]*(1.-frac)+shifted[c][1]*frac;
            sample[c]=(basic[c]+trust*(aligned-basic[c]))as f32;
            if !sample[c].is_finite(){return Err("E_NUMERIC: interpolated Motion plane".into())}
        }
        out.push(sample);
    }
    Ok(())
}

pub(super) fn retime(mut source:Surface<'_>,w:usize,h:usize,t:usize,m:&Motion,gain:f64,b:&mut Budget<'_>)->Result<()>{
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
    render(&mut source,&map,plane,w,h,available,b)
}

fn render(source:&mut Surface<'_>,map:&[Position],plane:usize,w:usize,h:usize,available:u64,b:&mut Budget<'_>)->Result<()>{
    let Plan{order,last,peak}=plan(map,b)?;
    let grid=(w.div_ceil(8)as u64).checked_mul(h.div_ceil(8)as u64).ok_or("E_LIMIT: Motion tile grid")?;
    let scratch=(w as u64).checked_mul(h as u64).and_then(|n|n.checked_mul(peak as u64))
        .and_then(|n|n.checked_add(grid)).and_then(|n|n.checked_mul(16)).ok_or("E_LIMIT: Motion plates")?;
    if scratch>available{return Err("E_RESOURCE_EXHAUSTED: Motion registration and pending plates".into())}
    let mut waiting=Vec::new();waiting.try_reserve_exact(map.len())?;waiting.resize_with(map.len(),||None::<Vec<[f32;4]>>);
    let mut pool=Vec::new();pool.try_reserve_exact(peak)?;
    for (i,f) in order.into_iter().enumerate(){
        b.check()?;
        let mut plate=pool.pop().unwrap_or_default();
        frame(source,&mut plate,map[f],plane,w,h,b)?;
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
    Ok(())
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
        assert_eq!(pixels,[0,0,0,0,70,70,70,70,170,170,170,170,255,255,255,255]);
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
