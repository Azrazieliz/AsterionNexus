//! Coarse-to-fine correspondence on actual generated frame samples. The
//! pyramid expands displacement support with the observed image extent.
//! Forward/backward disagreement and texture ambiguity remain explicit;
//! these measurements do not identify joints or certify physical motion.
use super::{array,number,observation_capacity,tensor,Budget,Result,Value,json};

struct Level{width:usize,height:usize,pixels:Vec<f64>}
fn pyramid(frame:usize,frames:usize,width:usize,height:usize,values:&[f64],b:&mut Budget<'_>)->Result<Vec<Level>>{
    let n=width.checked_mul(height).ok_or("E_LIMIT: motion image extent")?;
    let mut image=Vec::new();image.try_reserve_exact(n)?;
    for i in 0..n{b.charge(8,0)?;let at=frame*n+i;
        image.push(0.2126*values[at]+0.7152*values[at+frames*n]+0.0722*values[at+2*frames*n]);}
    let mut levels=vec![Level{width,height,pixels:image}];
    loop{
        let source=levels.last().ok_or("E_INTERNAL: motion pyramid")?;
        let w=source.width.div_ceil(2);let h=source.height.div_ceil(2);
        if w<5||h<5{break}
        let mut pixels=Vec::new();pixels.try_reserve_exact(w*h)?;
        for y in 0..h{b.check()?;for x in 0..w{let mut sum=0.;let mut count=0;
            for j in 2*y..(2*y+2).min(source.height){for i in 2*x..(2*x+2).min(source.width){
                b.charge(2,0)?;sum+=source.pixels[j*source.width+i];count+=1;
            }}pixels.push(sum/count as f64);
        }}
        levels.push(Level{width:w,height:h,pixels});
    }
    Ok(levels)
}
fn patch(level:&Level,x:isize,y:isize)->Option<([f64;9],f64,f64)>{
    if x<1||y<1||x+1>=level.width as isize||y+1>=level.height as isize{return None}
    let mut values=[0.;9];let mut k=0;
    for dy in -1..=1{for dx in -1..=1{values[k]=level.pixels[(y+dy)as usize*level.width+(x+dx)as usize];k+=1;}}
    let mean=values.iter().sum::<f64>()/9.;let variance=values.iter().map(|v|(v-mean).powi(2)).sum::<f64>();
    let magnitude=values.iter().map(|v|v.abs()).fold(1.,f64::max);
    // Below floating point resolution, correspondence is unobservable.
    if !variance.is_finite()||variance<=f64::EPSILON*magnitude*magnitude{return None}
    Some((values,mean,libm::sqrt(variance)))
}
#[derive(Clone,Copy)]struct Match{shift:[f64;2],residual:f64}
fn correspondence(first:&[Level],second:&[Level],x:f64,y:f64,b:&mut Budget<'_>)->Result<Option<Match>>{
    let original=&first[0];let mut shift=[0f64;2];let mut selected=None;let mut finest=false;
    for (a,z)in first.iter().zip(second).rev(){
        let scale=[a.width as f64/original.width as f64,a.height as f64/original.height as f64];
        let px=((x+0.5)*scale[0]-0.5).round()as isize;let py=((y+0.5)*scale[1]-0.5).round()as isize;
        let Some((source,mean,norm))=patch(a,px,py)else{continue};
        let center=[px+(shift[0]*scale[0]).round()as isize,py+(shift[1]*scale[1]).round()as isize];
        let mut best=f64::INFINITY;let mut next=f64::INFINITY;let mut at=None;let mut photometric=0.;
        for dy in -2..=2{for dx in -2..=2{
            b.charge(96,0)?;
            let qx=center[0]+dx;let qy=center[1]+dy;
            let Some((target,other,norm_other))=patch(z,qx,qy)else{continue};
            let error=(0..9).map(|i|((source[i]-mean)/norm-(target[i]-other)/norm_other).powi(2)).sum::<f64>();
            if error<best{next=best;best=error;at=Some([qx,qy]);photometric=(0..9).map(|i|(source[i]-target[i]).abs()).sum::<f64>()/9.;}else{next=next.min(error)}
        }}
        let Some(at)=at else{continue};
        if !next.is_finite()||next-best<=f64::EPSILON*next.abs().max(1.)*32.{
            // An ambiguous coarse scale can still become distinguishable at
            // a finer scale. Never turn its arbitrary tie into a motion fact.
            if a.width==original.width{return Ok(None)}continue
        }
        shift=[(at[0]-px)as f64/scale[0],(at[1]-py)as f64/scale[1]];
        selected=Some(Match{shift,residual:photometric});
        if a.width==original.width&&a.height==original.height{finest=true;}
    }
    Ok(if finest{selected}else{None})
}
pub(super) fn measure(p:&Value,target:&Value,b:&mut Budget<'_>)->Result<Value>{
    let (shape,values)=tensor(&p["rawFrames"],5,observation_capacity(b,112)?)?;
    let (frames,height,width)=(shape[2],shape[3],shape[4]);
    if shape[1]<3||frames<3||height<8||width<8{return Err("E_SHAPE: adjacent observable RGB frames required".into())}
    let path=if target.is_object(){
        Some(target["path"].as_array().filter(|rows|rows.len()==frames-1).ok_or("E_INCOMPLETE: one offset per frame after origin")?)
    }else{None};
    let truth=array(path.and_then(|rows|rows.last()).unwrap_or(target),2)?;if truth.len()!=2{return Err("E_SHAPE: independently expected screen displacement".into())}
    let mut previous=pyramid(0,frames,width,height,&values,b)?;
    let levels=previous.len();let mut trajectory=Vec::<[f64;2]>::new();let mut regions=Vec::<[[f64;2];4]>::new();
    let mut unsupported=0usize;let mut ambiguous=0usize;let mut inconsistent=0usize;let mut total=0usize;let mut residual=0.;let mut matched=0usize;
    for frame in 1..frames{
        let current=pyramid(frame,frames,width,height,&values,b)?;
        let mut moves=[Vec::new(),Vec::new()];let mut cells=[[0.;2];4];let mut counts=[0usize;4];
        for y in (3..height-3).step_by(3){b.check()?;for x in (3..width-3).step_by(3){
            total+=1;
            let Some(forward)=correspondence(&previous,&current,x as f64,y as f64,b)?else{ambiguous+=1;continue};
            let qx=x as f64+forward.shift[0];let qy=y as f64+forward.shift[1];
            let Some(backward)=correspondence(&current,&previous,qx,qy,b)?else{ambiguous+=1;continue};
            // Full-resolution integer matching has one-pixel round-trip
            // quantization per axis. Larger disagreement is retained as a
            // separate defect instead of being averaged into the track.
            if (0..2).any(|axis|(forward.shift[axis]+backward.shift[axis]).abs()>1.){inconsistent+=1;continue}
            let region=(y*2/height)*2+x*2/width;counts[region]+=1;residual+=forward.residual;matched+=1;
            for axis in 0..2{moves[axis].push(forward.shift[axis]);cells[region][axis]+=forward.shift[axis];}
        }}
        if moves[0].is_empty(){return Err("E_AMBIGUOUS: no independently consistent frame correspondence".into())}
        for region in 0..4{
            if counts[region]==0{unsupported+=1;}
            for axis in 0..2{cells[region][axis]/=counts[region].max(1)as f64;}
        }
        regions.push(cells);
        b.charge((moves[0].len()as u64).checked_mul(u64::from(moves[0].len().checked_ilog2().unwrap_or(0)+1))
            .and_then(|v|v.checked_mul(16)).ok_or("E_LIMIT: motion correspondence ordering")?,0)?;
        trajectory.push(moves.map(|mut v|{v.sort_by(f64::total_cmp);(v[v.len()/2]+v[(v.len()-1)/2])*0.5}));
        previous=current;
    }
    let travel=|axis:usize|trajectory.iter().map(|v|v[axis]).sum::<f64>();
    let jitter=trajectory.windows(2).map(|v|(v[0][0]-v[1][0]).abs()+(v[0][1]-v[1][1]).abs()).sum::<f64>()/(frames-2)as f64;
    let mut shear=0.;
    for pair in regions.windows(2){for (a,z)in [(0,1),(2,3),(0,2),(1,3)]{for axis in 0..2{
        shear+=((pair[1][a][axis]-pair[1][z][axis])-(pair[0][a][axis]-pair[0][z][axis])).abs();
    }}}
    let mut observation=json!({"errors":{"horizontalTravel":(travel(0)/width as f64-number(&truth[0])?).abs(),
        "verticalTravel":(travel(1)/height as f64-number(&truth[1])?).abs(),"velocityVariation":jitter,
        "relativeMotionJitter":shear/(8*(frames-2))as f64,"untrackedRegions":unsupported,
        "motionResidual":residual/matched.max(1)as f64,"ambiguousBlocks":ambiguous+inconsistent},
        "details":{"roundTripFailures":inconsistent,"textureAmbiguousBlocks":ambiguous,"matchedBlocks":matched,
        "unresolvedCorrespondenceFraction":(ambiguous+inconsistent)as f64/total.max(1)as f64,
        "pyramidLevels":levels,"observedFrames":frames,"roundTripQuantizationPixels":1}});
    if let Some(rows)=path{
        // Synchronized cumulative screen coordinates. No time warping or
        // realignment by the target. A late stop remains a timing error.
        let mut position=[0.;2];let mut last=[0.;2];let mut last_delta=[0.;2];
        let(mut distance,mut worst,mut step,mut acceleration,mut drift,mut stops)=(0.,0f64,0.,0.,0.,0usize);
        for (i,(motion,expected)) in trajectory.iter().zip(rows).enumerate(){
            b.charge(64,0)?;
            let xy=array(expected,2)?;
            if xy.len()!=2{return Err("E_SHAPE: trajectory pair".into())}
            let point=[number(&xy[0])?,number(&xy[1])?];
            let delta=[motion[0]/width as f64,motion[1]/height as f64];
            let mut error=0.;
            if last==point{drift+=delta[0].abs()+delta[1].abs();stops+=1;}
            for axis in 0..2{
                position[axis]+=delta[axis];error+=(position[axis]-point[axis]).abs();
                let difference=delta[axis]-(point[axis]-last[axis]);
                step+=difference.abs();
                if i>0{acceleration+=(difference-last_delta[axis]).abs();}
                last_delta[axis]=difference;
            }
            worst=worst.max(error);distance+=error;last=point;
        }
        let errors=&mut observation["errors"];
        errors["trajectoryError"]=json!(distance/rows.len()as f64);
        errors["worstFrame"]=json!(worst);
        errors["stepError"]=json!(step/rows.len()as f64);
        errors["pauseDrift"]=json!(drift/stops.max(1)as f64);
        errors["accelerationError"]=json!(acceleration/(rows.len()-1)as f64);
        observation["details"]["pauseTransitions"]=json!(stops);
    }
    Ok(observation)
}

// Whole-production measurements operate on displayed RGBA (not the raw
// generator tensor). Motion is reset at a declared cut, but not a native
// window seam. Hidden RGB in fully transparent pixels cannot fake a track.
#[derive(Default)]
pub(super) struct Tracker{previous:Option<Vec<Level>>}
#[derive(Clone,Copy,Default)]
pub(super) struct Transition{
    pub shift:[f64;2],pub regions:[[f64;2];4],pub unresolved:f64,pub residual:f64,pub unsupported:usize,
}
impl Tracker{
    pub(super) fn delivered(&mut self,frame:&[u8],width:usize,height:usize,cut:bool,b:&mut Budget<'_>)->Result<Transition>{
        let n=width.checked_mul(height).filter(|n|*n<=usize::MAX/4).ok_or("E_LIMIT: display pixels")?;
        if width<8||height<8||frame.len()!=4*n||n>observation_capacity(b,192)?{
            return Err("E_SHAPE: complete observable RGBA presentation required".into())
        }
        let mut values=vec![0.;n*3];
        for (i,px) in frame.chunks_exact(4).enumerate(){
            if i%1024==0{b.charge(1024*24,0)?;}
            for c in 0..3{values[c*n+i]=f64::from(px[c])*f64::from(px[3])/65025.;}
        }
        let current=pyramid(0,1,width,height,&values,b)?;
        drop(values);
        let mut step=Transition::default();
        if !cut{
            let previous=self.previous.as_ref().ok_or("E_INCOMPLETE: missing previous frame")?;
            let mut cells=[0usize;4];
            let mut axes=[Vec::<f64>::new(),Vec::new()];
            let mut total=0usize;
            for y in (3..height-3).step_by(3){
                for x in (3..width-3).step_by(3){
                    total+=1;
                    let Some(a)=correspondence(previous,&current,x as f64,y as f64,b)?else{continue};
                    let Some(z)=correspondence(&current,previous,x as f64+a.shift[0],y as f64+a.shift[1],b)?else{continue};
                    if (0..2).any(|axis|(a.shift[axis]+z.shift[axis]).abs()>1.){continue}
                    let k=(y*2/height)*2+x*2/width;cells[k]+=1;
                    step.residual+=a.residual;
                    for axis in 0..2{
                        let shift=a.shift[axis]/[width,height][axis]as f64;
                        axes[axis].push(shift);step.regions[k][axis]+=shift;
                    }
                }
            }
            let count=axes[0].len();
            if count==0{return Err("E_AMBIGUOUS: missing bidirectional frame support".into())}
            b.charge(count as u64*(count.ilog2()as u64+1)*16,0)?;
            step.unresolved=(total-count)as f64/total as f64;
            step.residual/=count as f64;
            step.shift=axes.map(|mut v|{v.sort_by(f64::total_cmp);(v[count/2]+v[(count-1)/2])*0.5});
            for i in 0..4{
                if cells[i]==0{step.unsupported+=1;}
                for axis in 0..2{step.regions[i][axis]/=cells[i].max(1)as f64;}
            }
        }
        self.previous=Some(current);
        Ok(step)
    }
}
