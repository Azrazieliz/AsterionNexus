//! Independently observe a calibrated local feature through the actual
//! committed native raster. No producer keypoints or replacement pixels.
use super::*;
use crate::owned_mechanics::interval::Range;
use std::collections::BTreeSet;
#[path="owned_animation_feature_gap.rs"]mod gap;

type Pixel=[usize;2];
type Affine=[i64;4];
#[derive(Clone,Copy,Debug,PartialEq,Eq,PartialOrd,Ord)]
struct Pose{center:Pixel,transform:Affine}
fn affine(v:&Value)->Result<Affine>{
    let a=v.as_array().filter(|x|x.len()==4).ok_or("E_TYPE: exact signed affine feature matrix")?;
    let mut m=[0i64;4];
    for (out,value) in m.iter_mut().zip(a){*out=value.as_i64().ok_or("E_TYPE: exact signed affine matrix coefficient")?;}
    let det=i128::from(m[0]).checked_mul(i128::from(m[3]))
        .and_then(|v|v.checked_sub(i128::from(m[1]).checked_mul(i128::from(m[2]))?)).ok_or("E_LIMIT: exact affine feature determinant")?;
    if det==0{return Err("E_EVIDENCE: singular affine feature hypothesis".into());}
    Ok(m)
}
fn local_offset(m:Affine,x:i128,y:i128)->Option<[i128;2]>{
    Some([i128::from(m[0]).checked_mul(x)?.checked_add(i128::from(m[1]).checked_mul(y)?)?,
        i128::from(m[2]).checked_mul(x)?.checked_add(i128::from(m[3]).checked_mul(y)?)?])
}
fn transform_close(a:Affine,z:Affine,maximum:u64)->bool{
    a.into_iter().zip(z).all(|(a,z)|(i128::from(a)-i128::from(z)).unsigned_abs()<=u128::from(maximum))
}

fn pixel(v:&Value)->Result<Pixel>{
    let a=v.as_array().filter(|x|x.len()==2).ok_or("E_TYPE: exact planar feature pixel")?;
    Ok([count(&a[0])?,count(&a[1])?])
}
fn digest(v:&Value)->bool{
    v.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|b|b.is_ascii_digit()||(b'a'..=b'f').contains(&b)))
}

struct Track<'a>{
    label:&'a str,feature:&'a Value,pin:&'a Value,seed:Pixel,radius:usize,step:usize,turn:usize,
    subdivisions:usize,minimum:usize,maximum:Pixel,affine:Vec<Affine>,affine_step:Option<u64>,
    contrast:f64,limit:f64,margin:f64,alpha:f64,
}
impl<'a> Track<'a>{
    fn read(v:&'a Value,width:usize,height:usize,b:&mut Budget<'_>)->Result<Self>{
        Self::read_with_source_seed(v,width,height,None,b)
    }
    fn read_with_source_seed(v:&'a Value,width:usize,height:usize,actual_seed:Option<Pixel>,b:&mut Budget<'_>)->Result<Self>{
        let pin=&v["independentCalibration"];
        let label=v["role"].as_str().filter(|s|!s.is_empty()).ok_or("E_EVIDENCE: actual calibrated feature role")?;
        let seed=match actual_seed{Some(actual)=>actual,None=>pixel(&v["firstFramePixel"])?};
        let radius=count(&v["patchRadius"])?;
        let step=count(&v["maximumStepPixels"])?;
        let turn=count(&v["maximumSecondDifferencePixels"])?;
        let contrast=finite(&v["minimumMeanSquaredContrast"])?;
        let limit=finite(&v["maximumMeanSquaredPatchError"])?;
        let margin=finite(&v["minimumDistinctMatchSeparation"])?;
        let alpha=finite(&v["minimumAlpha"])?;
        if v["feature"].as_str().is_none_or(|s|s.is_empty())||
            !digest(&pin["mediaSha256"])||pin["revision"].as_str().is_none_or(|s|s.is_empty()||s=="self")||
            pin["partition"]!="protected-independent"||radius==0||step==0||contrast<=0.||limit<=0.||
            margin<=0.||!(0. ..=1.).contains(&alpha)||seed[0]<radius||seed[1]<radius||
            seed[0].checked_add(radius).is_none_or(|z|z>=width)||seed[1].checked_add(radius).is_none_or(|z|z>=height)||
            step>width.max(height)||turn>width.max(height).checked_mul(2).ok_or("E_LIMIT: feature motion envelope")?{
            return Err("E_EVIDENCE: signed source-pinned local planar feature domain".into());
        }
        let subdivisions=v.get("pixelSubdivisions").map(count).transpose()?.unwrap_or(1);
        if !subdivisions.is_power_of_two(){return Err("E_NUMERIC: exact dyadic raster feature lattice".into());}
        let ticks=|x:usize|x.checked_mul(subdivisions).filter(|v|(*v as u128)<=(1u128<<53))
            .ok_or("E_LIMIT: exact binary64 and addressable native feature lattice");
        let q=i64::try_from(subdivisions)?;
        let identity=[q,0,0,q];
        let (affine,affine_step)=match (v.get("affineTransforms"),v.get("maximumAffineCoefficientStepTicks")){
            (None,None)=>(vec![identity],None),
            (Some(raw),Some(step))=>{
                let rows=raw.as_array().filter(|r|!r.is_empty()).ok_or("E_EVIDENCE: signed affine feature hypotheses")?;
                let step=step.as_u64().filter(|v|*v>0).ok_or("E_EVIDENCE: signed positive affine motion bound")?;
                let mut out=Vec::new();out.try_reserve_exact(rows.len())?;
                let mut seen=BTreeSet::new();
                for row in rows{b.charge(96,0)?;let m=affine(row)?;
                    if !seen.insert(m){return Err("E_EVIDENCE: distinct independently enrolled affine hypotheses".into());}
                    for (axis,limit) in [ticks(width-1)?,ticks(height-1)?].into_iter().enumerate(){
                        let span=(i128::from(m[2*axis]).abs()+i128::from(m[2*axis+1]).abs())
                            .checked_mul(i128::try_from(radius)?).and_then(|v|v.checked_mul(2)).ok_or("E_LIMIT: exact affine feature span")?;
                        if span>i128::try_from(limit)?{return Err("E_EVIDENCE: enrolled affine patch has no complete raster support".into());}
                    }
                    out.push(m);
                }
                if out[0]!=identity{return Err("E_EVIDENCE: first affine hypothesis must be the actual observed original patch frame".into());}
                (out,Some(step))
            },
            _=>return Err("E_EVIDENCE: paired affine calibration hypotheses and transition bound".into()),
        };
        let minimum=if affine_step.is_some(){0}else{ticks(radius)?};
        let maximum=if affine_step.is_some(){[ticks(width-1)?,ticks(height-1)?]}else{[ticks(width-1-radius)?,ticks(height-1-radius)?]};
        let seed=[ticks(seed[0])?,ticks(seed[1])?];
        Ok(Self{label,feature:&v["feature"],pin,seed,radius,step:ticks(step)?,turn:ticks(turn)?,
            subdivisions,minimum,maximum,affine,affine_step,contrast,limit,margin,alpha})
    }
}
#[derive(Clone,Copy)]
enum RasterStorage<'a>{SignedUnit(&'a[Value]),OriginalRgba(&'a image::RgbaImage)}
struct Raster<'a>{values:RasterStorage<'a>,channels:usize,frames:usize,width:usize,height:usize}
impl Raster<'_>{
    fn sample(&self,ch:usize,frame:usize,xy:Pixel)->Result<f64>{
        match self.values{
            RasterStorage::SignedUnit(values)=>finite(&values[(ch*self.frames+frame)*self.width*self.height+xy[1]*self.width+xy[0]]),
            RasterStorage::OriginalRgba(image)=>{
                if frame!=0{return Err("E_CLOCK: selected original raster cannot substitute another frame".into());}
                let p=image.get_pixel(u32::try_from(xy[0])?,u32::try_from(xy[1])?);
                Ok(f64::from(f32::from(p.0[ch])/127.5-1.0))
            }
        }
    }
    fn sample_lattice(&self,ch:usize,frame:usize,at:Pixel,q:usize)->Result<Range>{
        let [x,y]=at.map(|n|n/q);
        let [u,v]=at.map(|n|n%q);
        let at=|x,y|->Result<Range>{Ok(Range::exact(self.sample(ch,frame,[x,y])?))};
        let fraction=|n|Range::exact(n as f64/q as f64);
        let blend=|a:Range,z:Range,t:Range|{
            if a.defined&&z.defined&&a.low==a.high&&a.low==z.low&&z.low==z.high{a}
            else{a.mul(Range::exact(1.).sub(t)).add(z.mul(t))}
        };
        let row=|y|->Result<Range>{
            let a=at(x,y)?;
            if u==0{Ok(a)}else{Ok(blend(a,at(x+1,y)?,fraction(u)))}
        };
        let a=row(y)?;
        if v==0{Ok(a)}else{Ok(blend(a,row(y+1)?,fraction(v)))}
    }
}
fn visit(
    r:usize,channels:usize,sample_cost:u64,mut f:impl FnMut(usize,Pixel)->Result<()>,b:&mut Budget<'_>,
)->Result<()>{
    let side=r.checked_mul(2).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: complete original feature patch span")?;
    b.charge(u64::try_from(product(&[channels,side,side])?)?.checked_mul(sample_cost).ok_or("E_LIMIT: actual dense local feature comparison")?,0)?;
    for ch in 0..channels{for y in 0..side{for x in 0..side{f(ch,[x,y])?;}}}
    Ok(())
}
fn shifted(pose:Pose,local:Pixel,t:&Track<'_>)->Option<Pixel>{
    let radius=i128::try_from(t.radius).ok()?;
    let delta=local_offset(pose.transform,i128::try_from(local[0]).ok()?.checked_sub(radius)?,
        i128::try_from(local[1]).ok()?.checked_sub(radius)?)?;
    Some([usize::try_from(i128::try_from(pose.center[0]).ok()?.checked_add(delta[0])?).ok()?,
        usize::try_from(i128::try_from(pose.center[1]).ok()?.checked_add(delta[1])?).ok()?])
}
fn contains(pose:Pose,t:&Track<'_>)->bool{
    if !(0..2).all(|axis|pose.center[axis]>=t.minimum&&pose.center[axis]<=t.maximum[axis]){return false;}
    let side=2*t.radius;
    let limit=if t.affine_step.is_some(){t.maximum}else{t.maximum.map(|v|v+t.minimum)};
    [[0,0],[0,side],[side,0],[side,side]].into_iter().all(|corner|
        shifted(pose,corner,t).is_some_and(|p|(0..2).all(|axis|p[axis]<=limit[axis])))
}
fn prior_pose(row:&Value,center:&str,matrix:&str,t:&Track<'_>)->Result<Pose>{
    let transform=if t.affine_step.is_some(){affine(&row[matrix])?}else{
        if !row[matrix].is_null(){return Err("E_BINDING: uncalibrated affine continuation".into());}
        t.affine[0]
    };
    let pose=Pose{center:pixel(&row[center])?,transform};
    if !t.affine.contains(&transform)||!contains(pose,t){return Err("E_BINDING: restored native feature pose outside signed original support".into());}
    Ok(pose)
}

fn template(row:&Value,channels:usize,t:&Track<'_>,b:&mut Budget<'_>)->Result<Vec<f64>>{
    let side=t.radius*2+1;
    let cells=product(&[side,side])?;
    let count=product(&[channels,cells])?;
    let original=&row["observedOriginalPatch"];
    if original["shape"]!=json!([channels,side,side]){return Err("E_TYPE: actual exact pinned original CHW feature patch".into());}
    let reference=original["samples"].as_array().filter(|v|v.len()==count)
        .ok_or("E_EVIDENCE: actual pinned observed native feature pixels")?;
    let mut anchor=Vec::new();
    anchor.try_reserve_exact(count)?;
    for v in reference{
        b.charge(96,0)?;
        let value=finite(v)?;
        if !(-1. ..=1.).contains(&value){return Err("E_EVIDENCE: original feature sample outside its signed raster units".into());}
        anchor.push(value);
    }
    if !contrasting(&anchor,side,t.contrast)?{
        return Err("E_UNACCEPTED: calibrated original feature has no independently distinguishing local contrast".into());
    }
    Ok(anchor)
}
fn contrasting(anchor:&[f64],side:usize,minimum:f64)->Result<bool>{
    let cells=product(&[side,side])?;
    let channels=anchor.len()/cells;
    let mut sum=Range::exact(0.);
    for channel in anchor.chunks_exact(cells){
        for i in 0..channel.len(){
            let val=Range::exact(channel[i]);
            if i%side+1<side{sum=sum.add(val.sub(Range::exact(channel[i+1])).square());}
            if i+side<channel.len(){sum=sum.add(val.sub(Range::exact(channel[i+side])).square());}
        }
    }
    let edges=product(&[channels,side,side-1,2])?;
    Ok(sum.defined&&sum.div(Range::exact(edges as f64)).low>=minimum)
}

fn discrepancy(r:&Raster<'_>,frame:usize,pose:Pose,t:&Track<'_>,anchor:&[f64],b:&mut Budget<'_>)->Result<Option<Range>>{
    let mut sum=Range::exact(0.);
    let mut current=0usize;
    let mut alpha_good=true;
    visit(t.radius,r.channels.min(3),if t.subdivisions==1{96}else{384},|ch,pos|{
        let p=shifted(pose,pos,t).ok_or("E_INTEGRITY: checked affine feature sample support")?;
        if r.channels==4&&ch==0{
            let alpha=r.sample_lattice(3,frame,p,t.subdivisions)?;
            // Exact multiplication by two, and Sterbenz subtraction for
            // alpha in [0.5,1], preserves the opaque boundary.
            let threshold=if t.alpha==0.||t.alpha>=0.5{Range::exact(2.*t.alpha-1.)}
                else{Range::exact(t.alpha).mul(Range::exact(2.)).sub(Range::exact(1.))};
            alpha_good&=alpha.defined&&threshold.defined&&alpha.low>=threshold.high;
        }
        let a=r.sample_lattice(ch,frame,p,t.subdivisions)?;
        sum=sum.add(a.sub(Range::exact(anchor[current])).square());
        current+=1;
        Ok(())
    },b)?;
    if !alpha_good{return Ok(None);}
    let error=sum.div(Range::exact(u64::try_from(current)? as f64));
    if !error.defined||!error.high.is_finite(){return Err("E_NUMERIC: unresolved native feature appearance comparison".into());}
    Ok(Some(error))
}

enum MatchOutcome{
    Measured(Pose,Range,Option<f64>),Invisible,Different,Ambiguous,
}
fn select(
    r:&Raster<'_>,frame:usize,t:&Track<'_>,anchor:&[f64],older:Option<Pose>,last:Pose,b:&mut Budget<'_>,
)->Result<(Pose,Range,Option<f64>)>{
    match find_match(r,frame,t,anchor,older,last,b)?{
        MatchOutcome::Measured(p,e,g)=>Ok((p,e,g)),
        MatchOutcome::Invisible=>Err("E_UNACCEPTED: no visible admissible match for actual native monitored feature".into()),
        MatchOutcome::Different=>Err("E_UNACCEPTED: actual native feature appearance exceeds signed source tolerance".into()),
        MatchOutcome::Ambiguous=>Err("E_UNACCEPTED: actual calibrated planar feature is ambiguous across candidate positions or affine poses".into()),
    }
}
fn find_match(
    r:&Raster<'_>,frame:usize,t:&Track<'_>,anchor:&[f64],older:Option<Pose>,last:Pose,b:&mut Budget<'_>,
)->Result<MatchOutcome>{
    let floor=last.center.map(|n|n.saturating_sub(t.step).max(t.minimum));
    let ceiling:[usize;2]=std::array::from_fn(|i|last.center[i].saturating_add(t.step).min(t.maximum[i]));
    let mut best:Option<(Pose,Range)>=None;
    let mut other_lower=f64::INFINITY;
    for y in floor[1]..=ceiling[1]{for x in floor[0]..=ceiling[0]{
        b.charge(32,0)?;
        let hit=[x,y];
        if let Some(previous)=older{
            let turn=|i:usize|(hit[i] as i128-2*last.center[i] as i128+previous.center[i] as i128).unsigned_abs();
            if (0..2).any(|axis|turn(axis)>t.turn as u128){continue;}
        }
        for &transform in &t.affine{
            b.charge(48,0)?;
            if t.affine_step.is_some_and(|maximum|!transform_close(last.transform,transform,maximum)){continue;}
            let pose=Pose{center:hit,transform};
            if !contains(pose,t){continue;}
            let Some(error)=discrepancy(r,frame,pose,t,anchor,b)?else{continue;};
            if best.is_none_or(|(_,prior)|error.high<prior.high){
                if let Some((_,prior))=best{other_lower=other_lower.min(prior.low);}
                best=Some((pose,error));
            }else{other_lower=other_lower.min(error.low);}
        }
    }}
    let Some((found,error))=best else{return Ok(MatchOutcome::Invisible);};
    if error.high>t.limit{return Ok(MatchOutcome::Different);}
    let gap=if other_lower.is_infinite(){None}else{Some(Range::exact(other_lower).sub(Range::exact(error.high)).low)};
    if gap.is_some_and(|gap|gap<t.margin){
        return Ok(MatchOutcome::Ambiguous);
    }
    Ok(MatchOutcome::Measured(found,error,gap))
}

// The original-video Motion acquisition path uses the same bounded directed
// image matcher as independent animation observation, but obtains its anchor
// from the actual first decoded raster, never from supplied patch values.
#[path="owned_motion_texture_track.rs"]mod motion_texture;
pub(crate) use motion_texture::OriginalMotionTexture;

pub(super) fn workspace(policy:&Value,channels:usize,append:usize,b:&mut Budget<'_>)->Result<u64>{
    let rows=policy.as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: signed local feature observation set")?;
    rows.iter().try_fold(0u64,|sum,row|->Result<u64>{
        b.charge(16,0)?;
        let r=count(&row["patchRadius"])?;
        let side=r.checked_mul(2).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: tracked feature patch size")?;
        let transforms=row.get("affineTransforms").map(|v|v.as_array().map(Vec::len).ok_or("E_TYPE: affine feature hypotheses")).transpose()?.unwrap_or(1);
        let gap_workspace=gap::workspace(row,append)?;
        let bytes=u64::try_from(product(&[side,side,channels.min(3),384])?)?
            .checked_add(gap_workspace).ok_or("E_LIMIT: retained feature hypotheses")?
            .checked_add(u64::try_from(transforms)?.checked_mul(192).ok_or("E_LIMIT: retained affine hypotheses")?).ok_or("E_LIMIT: affine feature workspace")?
            .checked_add(u64::try_from(append)?.checked_mul(640).ok_or("E_LIMIT: local feature simultaneous frame cross-checks")?)
            .ok_or("E_LIMIT: local feature buffers")?;
        Ok(sum.checked_add(bytes).and_then(|v|v.checked_add(4096)).ok_or("E_LIMIT: simultaneous signed feature tracking state")?)
    })
}
/// Advance after native overlap comparison and before persistent sample writes.
pub(super) fn observe(
    policy:&Value,samples:&[Value],prior:&Value,shape:[usize;4],clock:[usize;3],b:&mut Budget<'_>,
)->Result<(Value,Value)>{
    observe_with_flow(policy,None,samples,prior,shape,clock,b)
}
pub(super) fn observe_with_flow(
    policy:&Value,flow:Option<&Value>,samples:&[Value],prior:&Value,shape:[usize;4],clock:[usize;3],b:&mut Budget<'_>,
)->Result<(Value,Value)>{
    let [channels,frames,width,height]=shape;
    if samples.len()!=product(&[channels,frames,width,height])?{
        return Err("E_BINDING: actual raster extent for committed local feature monitoring".into());
    }
    observe_raster(policy,flow,&Raster{values:RasterStorage::SignedUnit(samples),channels,frames,width,height},prior,clock,false,b)
}
pub(super) fn observe_original_frame(policy:&Value,flow:&Value,frame:usize,rgba:&image::RgbaImage,
    prior:&Value,b:&mut Budget<'_>)->Result<(Value,Value)>{
    let raster=Raster{values:RasterStorage::OriginalRgba(rgba),channels:4,frames:1,
        width:rgba.width().try_into()?,height:rgba.height().try_into()?};
    observe_raster(policy,Some(flow),&raster,prior,[frame,0,1],true,b)
}
fn observe_raster(policy:&Value,flow:Option<&Value>,raster:&Raster<'_>,prior:&Value,clock:[usize;3],
    original_capture:bool,b:&mut Budget<'_>)->Result<(Value,Value)>{
    let (channels,frames,width,height)=(raster.channels,raster.frames,raster.width,raster.height);
    let [offset,skip,append]=clock;
    let rows=policy.as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: signed nonempty committed feature observation set")?;
    if width==0||height==0||append==0||skip.checked_add(append).is_none_or(|n|n>frames){
        return Err("E_BINDING: actual raster extent for committed local feature monitoring".into());
    }
    let prior_rows=if offset==0{
        if !prior.is_null(){return Err("E_BINDING: initial tracker cannot invent a committed feature frontier".into());}
        None
    }else{
        if prior["schema"]!="asterion.native-committed-feature-frontier/2"||count(&prior["nextFrame"])?!=offset{
            return Err("E_BINDING: interrupted feature track must resume at its agreed committed clock".into());
        }
        Some(prior["features"].as_array().filter(|v|v.len()==rows.len()).ok_or("E_BINDING: original complete feature roster")?)
    };
    let mut ids=BTreeSet::new();
    let mut common_subdivisions=None;
    let mut occupied=BTreeSet::new();
    let checked_occupancy=|set:&mut BTreeSet<(usize,Pixel)>,frame:usize,point:Pixel|->Result<()>{
        if !set.insert((frame,point)){
            return Err("E_UNACCEPTED: distinct calibrated features cannot consume one actual raster correspondence".into());
        }
        Ok(())
    };
    let mut frontier=Vec::new();
    let mut receipts=Vec::new();
    let mut expected_temporal=0_usize;
    for (index,row) in rows.iter().enumerate(){
        let t=Track::read(row,width,height,b)?;
        if common_subdivisions.replace(t.subdivisions).is_some_and(|prior|prior!=t.subdivisions){
            return Err("E_EVIDENCE: cooperating local features need one exact raster lattice in the same scene".into());
        }
        if !ids.insert(t.label){return Err("E_EVIDENCE: duplicate calibrated local feature role".into());}
        let anchor=template(row,channels.min(3),&t,b)?;
        let mut original_flow=super::temporal_flow::Trace::start(flow,t.label,offset,append,original_capture,b)?;
        expected_temporal=expected_temporal.checked_add(original_flow.expected()).ok_or("E_LIMIT: per-window original flow witness coverage")?;
        if let Some(limits)=gap::Limits::read(row)?{
            let (next,receipt)=gap::observe(raster,&t,&anchor,prior_rows.map(|rows|&rows[index]),
                [offset,skip,append],&limits,&mut occupied,&mut original_flow,b)?;
            frontier.push(next);receipts.push(receipt);continue;
        }
        let (mut older,mut last,from)=if let Some(previous)=prior_rows{
            let previous=&previous[index];
            if previous["role"]!=t.label||previous["feature"]!=*t.feature||previous["independentCalibration"]!=*t.pin
                ||count(&previous["pixelSubdivisions"])?!=t.subdivisions{
                return Err("E_BINDING: original committed feature authority changed during continuation".into());
            }
            let older=if previous["olderLattice"].is_null(){None}else{Some(prior_pose(previous,"olderLattice","olderAffine",&t)?)};
            let last=prior_pose(previous,"lastLattice","lastAffine",&t)?;
            if older.is_some_and(|v|t.affine_step.is_some_and(|maximum|!transform_close(v.transform,last.transform,maximum))){return Err("E_BINDING: restored affine transition exceeds its signed calibration".into());}
            (older,last,skip)
        }else{
            // Admission requires that this appearance is initially unique
            // in the actual permitted neighborhood, not only high contrast.
            let seed=Pose{center:t.seed,transform:t.affine[0]};
            let (best,_,_)=select(raster,skip,&t,&anchor,None,seed,b)?;
            if best!=seed{return Err("E_UNACCEPTED: feature seed and original frame not unique in actual initial raster".into());}
            checked_occupancy(&mut occupied,skip,t.seed)?;
            (None,seed,skip+1)
        };
        let entering=last;
        let mut first_committed=(offset==0).then_some(last);
        let mut second_committed=None;
        let mut worst=0f64;
        let mut smallest=f64::INFINITY;
        for frame in from..skip+append{
            let (point,error,gap)=select(raster,frame,&t,&anchor,older,last,b)?;
            checked_occupancy(&mut occupied,frame,point.center)?;
            let absolute=offset.checked_add(frame-skip).ok_or("E_LIMIT: committed temporal witness clock")?;
            original_flow.advance(absolute.checked_sub(1).ok_or("E_EVIDENCE: prior committed temporal sample")?,absolute,last.center,point.center,b)?;
            older=Some(last);last=point;
            if first_committed.is_none(){first_committed=Some(point);}
            else if second_committed.is_none(){second_committed=Some(point);}
            worst=worst.max(error.high);
            if let Some(gap)=gap{smallest=smallest.min(gap);}
        }
        let mut next=json!({"role":t.label,"feature":t.feature,"independentCalibration":t.pin,
            "pixelSubdivisions":t.subdivisions,"olderLattice":older.map(|p|p.center),"lastLattice":last.center});
        let mut receipt=json!({"role":t.label,"feature":t.feature,"independentCalibration":t.pin,
            "pixelSubdivisions":t.subdivisions,"enteringLattice":entering.center,"lastLattice":last.center,
            "penultimateLattice":older.map(|p|p.center),"firstCommittedLattice":first_committed.map(|p|p.center),
            "secondCommittedLattice":second_committed.map(|p|p.center),
            "enteringPixel":entering.center.map(|n|n as f64/t.subdivisions as f64),
            "lastPixel":last.center.map(|n|n as f64/t.subdivisions as f64),"maximumMeanSquaredErrorUpper":worst,
            "minimumDistinctCandidateSeparationLower":smallest.is_finite().then_some(smallest)});
        if t.affine_step.is_some(){
            next["olderAffine"]=json!(older.map(|p|p.transform));next["lastAffine"]=json!(last.transform);
            receipt["enteringAffine"]=json!(entering.transform);receipt["lastAffine"]=json!(last.transform);
            receipt["penultimateAffine"]=json!(older.map(|p|p.transform));
            receipt["firstCommittedAffine"]=json!(first_committed.map(|p|p.transform));
            receipt["secondCommittedAffine"]=json!(second_committed.map(|p|p.transform));
            receipt["affineObservation"]=json!("exact enrolled lattice map of original patch; directed actual raster read; no hidden appearance claim");
        }
        if original_flow.has_expected(){receipt["originalTemporalFlow"]=original_flow.finish()?;}
        frontier.push(next);receipts.push(receipt);
    }
    let temporal=if let Some(flow)=flow{
        let observed=receipts.iter().filter_map(|row|row["originalTemporalFlow"]["checkedTransitions"].as_u64()).sum::<u64>();
        if expected_temporal as u64!=observed{return Err("E_EVIDENCE: source temporal flow roles did not all reach the actual retained raster".into());}
        let reacquired=receipts.iter().filter_map(|row|row["originalTemporalFlow"]["checkedReacquisitionIntervals"].as_u64()).sum::<u64>();
        json!({"id":flow["id"],"original":flow["original"],"conditioningSha256":flow["conditioningSha256"],
            "expectedTransitions":expected_temporal,"observedTransitions":observed,"observedReacquisitionIntervals":reacquired,
            "hiddenTrajectoryProved":false,
            "scope":"signed sparse visible-endpoint displacement and directional agreement, not complete empirical acceptance"})
    }else{Value::Null};
    let reacquired=receipts.iter().any(|r|r["observedReacquisitions"].as_array().is_some_and(|v|!v.is_empty()));
    Ok((json!({"schema":"asterion.native-committed-feature-frontier/2","nextFrame":offset.checked_add(append).ok_or("E_LIMIT: feature clock")?,
        "features":frontier}),json!({"schema":"asterion.native-committed-local-feature-observation/1",
        "firstFrame":offset,"frameCount":append,"features":receipts,"heldOutTemporalFlow":temporal,
        "reading":"actual published raster continuity over an exact dyadic position lattice with directed bilinear image reads",
        "canonicalIdentityProved":false,"crossOcclusionRecoveryProved":false,"calibratedAppearanceReacquisitionObserved":reacquired})))
}

pub(super) fn observe_phase_cut(policy:&Value,values:&[Value],request:&Value,shape:[usize;4],start:usize,period:usize,
    b:&mut Budget<'_>)->Result<Value>{
    b.charge(96,0)?;
    let first=&request["first"];
    let last=&request["last"];
    if count(&first["firstFrame"])?!=0||count(&first["frameCount"])?<2
        ||count(&last["firstFrame"])?.checked_add(count(&last["frameCount"])? )!=Some(period)
        ||count(&request["period"])?!=period{
        return Err("E_BINDING: actual first and final committed feature windows of one native period".into());
    }
    let extent=workspace(policy,shape[0],2,b)?;
    if extent.checked_add(8192).is_none_or(|v|v>b.limits.memory_bytes){
        return Err("E_RESOURCE_EXHAUSTED: simultaneous feature cut and original raster observation".into());
    }
    let rows=last["features"].as_array().ok_or("E_BINDING: actual terminal raster feature roster")?;
    let beginning=first["features"].as_array().filter(|v|v.len()==rows.len()).ok_or("E_BINDING: actual first raster feature roster")?;
    let frontier=json!({"schema":"asterion.native-committed-feature-frontier/2","nextFrame":period,"features":rows.iter().map(|row|{
        let mut state=json!({"role":row["role"],"feature":row["feature"],"independentCalibration":row["independentCalibration"],
            "pixelSubdivisions":row["pixelSubdivisions"],"olderLattice":row["penultimateLattice"],"lastLattice":row["lastLattice"]});
        if row.get("lastAffine").is_some(){state["lastAffine"]=row["lastAffine"].clone();state["olderAffine"]=row["penultimateAffine"].clone();}
        if let Some(retained)=row.get("retainedGapFrontier"){state=retained.clone();}state
    }).collect::<Vec<_>>()});
    let (_,actual)=observe(policy,values,&frontier,shape,[period,start,2],b)?;
    let actual=actual["features"].as_array().filter(|v|v.len()==beginning.len()).ok_or("E_INTEGRITY: actual readback of cut features")?;
    let mut matched=Vec::new();
    let mut complete=true;
    for (begin,decoded) in beginning.iter().zip(actual){
        b.charge(128,0)?;
        let same_identity=["role","feature","independentCalibration","pixelSubdivisions"].into_iter().all(|field|begin[field]==decoded[field]);
        let close=["firstCommittedLattice","secondCommittedLattice","firstCommittedAffine","secondCommittedAffine"].into_iter().all(|field|begin[field]==decoded[field]);
        let exact=same_identity&&close&&!begin["firstCommittedLattice"].is_null()&&!begin["secondCommittedLattice"].is_null()
            &&!decoded["firstCommittedLattice"].is_null()&&!decoded["secondCommittedLattice"].is_null();
        complete&=exact;
        matched.push(json!({"role":begin["role"],"actualCutPosition":decoded["firstCommittedLattice"],
            "independentlyReadNextPosition":decoded["secondCommittedLattice"],"actualCutAffine":decoded["firstCommittedAffine"],
            "independentlyReadNextAffine":decoded["secondCommittedAffine"],"actualPublishedCorrespondenceMatches":exact}));
    }
    Ok(json!({"schema":"asterion.native-raster-feature-cut-observation/1","passed":complete,"periodFrames":period,
        "comparedEntrySamples":2,"usesActualTerminalTrajectory":true,"features":matched,
        "continuousTrajectoryProved":false,"conventionalRepeatAuthorized":false}))
}

#[cfg(test)]
mod future_local_feature_fixtures{
    use super::*;
    use std::sync::atomic::AtomicBool;
    // Authored deterministic local crop with no repeated raster motif.
    fn generated(centres:&[usize],duplicate:Option<(usize,usize)>)->Vec<Value>{
        let mut samples=vec![json!(-1.);centres.len()*15*9];
        let stamp=|samples:&mut [Value],f:usize,x:usize|{
            let pattern=[0.6,0.2,0.9,0.1,0.8,0.3,0.4,0.7,0.5];
            for dy in 0..3{for dx in 0..3{
                samples[(f*9+3+dy)*15+x-1+dx]=json!(pattern[dy*3+dx]);
            }}
        };
        for(f,&x)in centres.iter().enumerate(){stamp(&mut samples,f,x);}
        if let Some((frame,other))=duplicate{stamp(&mut samples,frame,other);}
        samples
    }
    fn policy()->Value{json!([{"role":"retained-field-mark","feature":"calibration-marker",
        "firstFramePixel":[3,4],"patchRadius":1,"maximumStepPixels":4,"maximumSecondDifferencePixels":2,
        "minimumMeanSquaredContrast":0.005,"maximumMeanSquaredPatchError":1e-10,"minimumDistinctMatchSeparation":1e-4,
        "minimumAlpha":1.,"observedOriginalPatch":{"shape":[1,3,3],"samples":[0.6,0.2,0.9,0.1,0.8,0.3,0.4,0.7,0.5]},
        "independentCalibration":{"partition":"protected-independent","revision":"source-calibration-r1",
            "mediaSha256":"a".repeat(64),"evidenceRoot":"actual-calibration-source"}}])}

    #[test]
    fn uninterrupted_committed_centres_are_recovered_and_ties_or_changed_features_are_rejected()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{
            work:10_000_000,memory_bytes:1<<24,read_bytes:1<<22,output_bytes:1<<22,depth:64,branches:10_000,
        },&cancel);
        let policy=policy();
        let initial=generated(&[3,4,5],None);
        let(frontier,first)=observe(&policy,&initial,&Value::Null,[1,3,15,9],[0,0,3],&mut b)?;
        assert_eq!(frontier["nextFrame"],3);
        assert_eq!(first["features"][0]["lastLattice"],json!([5,4]));
        let resumed=generated(&[4,5,6,7],None);
        let(later,receipt)=observe(&policy,&resumed,&frontier,[1,4,15,9],[3,2,2],&mut b)?;
        assert_eq!(later["features"][0]["lastLattice"],json!([7,4]));
        assert_eq!(receipt["canonicalIdentityProved"],false);
        let duplicate=generated(&[4,5,8,7],Some((2,4)));
        // At the first new frame both candidate centers fit the retained
        // motion envelope equally; selecting either would invent identity.
        assert!(observe(&policy,&duplicate,&frontier,[1,4,15,9],[3,2,2],&mut b).is_err());
        let lost=generated(&[4,5,12,7],None);
        assert!(observe(&policy,&lost,&frontier,[1,4,15,9],[3,2,2],&mut b).is_err());
        assert!(observe(&policy,&resumed,&frontier,[1,4,15,9],[4,2,2],&mut b).is_err());
        Ok(())
    }

    #[test]
    fn independent_original_flow_discriminates_the_smooth_wrong_direction_at_an_actual_window_commit()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{
            work:20_000_000,memory_bytes:1<<24,read_bytes:1<<22,output_bytes:1<<22,depth:64,branches:10_000,
        },&cancel);
        let p=policy();
        let flow=json!({"id":"original-motion","original":{"mediaSha256":"d".repeat(64)},
            "conditioningSha256":"c".repeat(64),"witnesses":[{"role":"retained-field-mark","toFrame":3,
                "priorLattice":[9,4],"nextLattice":[11,4],"maximumDisplacementErrorTicks":1}]});
        let (frontier,first)=observe_with_flow(&p,Some(&flow),&generated(&[3,4,5],None),&Value::Null,[1,3,15,9],[0,0,3],&mut b)?;
        assert_eq!(first["heldOutTemporalFlow"]["observedTransitions"],0);
        let (_,right)=observe_with_flow(&p,Some(&flow),&generated(&[4,5,7,9],None),&frontier,[1,4,15,9],[3,2,2],&mut b)?;
        assert_eq!(right["heldOutTemporalFlow"]["observedTransitions"],1);
        assert_eq!(right["features"][0]["originalTemporalFlow"]["maximumLatticeErrorComponent"],0);
        let wrong=generated(&[4,5,4,3],None);
        assert_eq!(observe(&p,&wrong,&frontier,[1,4,15,9],[3,2,2],&mut b)?.0["features"][0]["lastLattice"],json!([3,4]));
        let rejected=observe_with_flow(&p,Some(&flow),&wrong,&frontier,[1,4,15,9],[3,2,2],&mut b).unwrap_err();
        assert!(rejected.to_string().contains("independent original temporal direction"));
        Ok(())
    }

    #[test]
    fn exact_packet_timed_original_observation_reads_pixels_not_signed_endpoint_claims()->Result<()>{
        let c=AtomicBool::new(false);
        let delay=json!({"numerator":1,"denominator":4});
        let pattern=[204,153,242,140,230,166,179,217,191];
        let frames=[3_usize,4,5,6].iter().map(|&x|{
            let mut rgba=vec![0_u8;15*9*4];for pixel in rgba.chunks_exact_mut(4){pixel[3]=255;}
            for dy in 0..3{for dx in 0..3{
                let start=((3+dy)*15+x-1+dx)*4;rgba[start..start+3].fill(pattern[dy*3+dx]);
            }}rgba
        }).collect::<Vec<_>>();
        let mut codec=crate::owned_inference::Budget::new(32<<20,30_000_000);
        let encode_program=json!({"schema":"asterion.codec/1","format":"mov","layout":"RGBA8","input":"media","plays":1});
        let mut original=json!({"media":{"width":15,"height":9,"frames":frames},"durations":vec![delay.clone();4]});
        let mov=crate::owned_codec::encode(&encode_program,&original,&mut codec,&c)?;
        let mut tracks=policy();
        tracks[0]["observedOriginalPatch"]=json!({"shape":[3,3,3],
            "samples":pattern.repeat(3).into_iter().map(|value|f32::from(value)/127.5-1.).collect::<Vec<_>>()});
        let mut program=json!({"schema":"asterion.codec/1","format":"video","input":"bytes","width":15,"height":9,
            "maximumFrames":4,"maximumPixels":15*9*4,"maximumFramePixels":15*9,
            "maximumEncodedFrameBytes":1<<19,"maximumMetadataBytes":1<<19,
            "committedFeatureTracking":tracks,"heldOutTemporalFlow":[{"schema":"asterion.native-heldout-temporal-flow/1",
                "id":"separate-capture","original":{"partition":"protected-independent","mediaSha256":mov["sha256"]},
                "conditioningSha256":"b".repeat(64),"frameCount":4,"frameDelay":delay,"witnesses":[{
                    "role":"retained-field-mark","fromFrame":1,"toFrame":2,
                    "priorLattice":[4,4],"nextLattice":[5,4],"maximumDisplacementErrorTicks":1}]}]});
        let request=json!({"bytes":mov["bytes"],"witnessId":"separate-capture","mime":"video/quicktime","track":null});
        let limits=crate::operative::Limits{work:50_000_000,memory_bytes:32<<20,read_bytes:1<<22,output_bytes:1<<22,depth:64,branches:10_000};
        let run=|p:&Value,request:&Value|{
            let mut dec=crate::owned_inference::Budget::new(32<<20,30_000_000);
            super::super::observe_original_temporal_capture(p,request,&limits,&mut dec,&c)
        };
        let receipt=run(&program,&request)?;
        assert_eq!(receipt["sourceSha256"],mov["sha256"]);
        assert_eq!(receipt["streamedSourcePrefixFrames"],3);
        assert_eq!(receipt["frameCount"],4);
        assert_eq!(receipt["completeOriginalPacketClockVerified"],true);
        assert_eq!(receipt["actualSourceEndpointObservation"]["observedTransitions"],1);
        // Last picture never enters the tracker. Nonetheless, the exact
        // independent original packet clock after the last witness is checked.
        original["durations"][3]=json!({"numerator":1,"denominator":8});
        let mut rewrite=crate::owned_inference::Budget::new(32<<20,30_000_000);
        let alternative=crate::owned_codec::encode(&encode_program,&original,&mut rewrite,&c)?;
        let mut altered=program.clone();
        altered["heldOutTemporalFlow"][0]["original"]["mediaSha256"]=alternative["sha256"].clone();
        let mut alternate_request=request.clone();alternate_request["bytes"]=alternative["bytes"].clone();
        assert!(run(&altered,&alternate_request).unwrap_err().to_string().contains("signed clock"));
        // A signed but translated pair would pass a displacement-only check;
        // it must fail direct observation against the pinned original pixels.
        let row=&mut program["heldOutTemporalFlow"][0]["witnesses"][0];
        row["priorLattice"]=json!([5,4]);row["nextLattice"]=json!([6,4]);
        assert!(run(&program,&request).unwrap_err().to_string().contains("both signed endpoint coordinates"));
        Ok(())
    }

    #[test]
    fn ambiguous_visible_decoys_do_not_erase_hidden_feature_across_committed_windows()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:100_000_000,memory_bytes:1<<28,read_bytes:1<<22,output_bytes:1<<22,depth:64,branches:10_000},&cancel);
        let mut p=policy();p[0]["visibilityRecovery"]=json!({"maximumUnobservedFrames":2,"maximumReachableHypotheses":20000});
        // At frame 2 the real feature is hidden. Two equally good decoys
        // are at x=3 and x=7. From either, x=5 on the following frame
        // violates the original second-difference bound; from the hidden
        // x=5 hypothesis it is allowed. No authored identity is asserted.
        let initial=generated(&[3,4,3],Some((2,7)));
        let(frontier,first)=observe(&p,&initial,&Value::Null,[1,3,15,9],[0,0,3],&mut b)?;
        let feature=&frontier["features"][0];
        let gap=&feature["visibilityRecovery"];
        assert_eq!(gap["schema"],"asterion.native-feature-reachability/2");
        assert!(feature["lastLattice"].is_null());
        assert_eq!(first["features"][0]["visibilityObservations"][1]["state"],"ambiguous-visible");
        assert!(gap["histories"].as_array().unwrap().iter().any(|h|h["last"]["center"]==json!([5,4])));
        let resumed=generated(&[5,6],None);
        let (end,receipt)=observe(&p,&resumed,&frontier,[1,2,15,9],[3,0,2],&mut b)?;
        assert_eq!(end["features"][0]["lastLattice"],json!([6,4]));
        assert_eq!(receipt["features"][0]["observedReacquisitions"][0]["reacquiredLattice"],json!([5,4]));
        assert_eq!(receipt["canonicalIdentityProved"],false);
        assert_eq!(receipt["crossOcclusionRecoveryProved"],false);
        // A legacy unresolved frontier cannot prove it retained the full set.
        let mut legacy=frontier.clone();
        legacy["features"][0]["visibilityRecovery"]["schema"]=json!("asterion.native-feature-reachability/1");
        assert!(observe(&p,&resumed,&legacy,[1,2,15,9],[3,0,2],&mut b).is_err());
        let mut forged=frontier.clone();
        forged["features"][0]["visibilityRecovery"]["lastObserved"]["center"]=json!([12,4]);
        assert!(observe(&p,&resumed,&forged,[1,2,15,9],[3,0,2],&mut b).is_err());
        // A second ambiguous frame must still not publish a seen location.
        let tied=generated(&[4],Some((0,8)));
        let (still,unseen)=observe(&p,&tied,&frontier,[1,1,15,9],[3,0,1],&mut b)?;
        assert!(still["features"][0]["lastLattice"].is_null());
        assert!(unseen["features"][0]["observedReacquisitions"].as_array().unwrap().is_empty());
        Ok(())
    }

    #[test]
    fn actual_feature_reacquisition_across_an_interrupted_missing_raster_window_retains_hidden_uncertainty()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:100_000_000,memory_bytes:1<<28,read_bytes:1<<22,output_bytes:1<<22,depth:64,branches:10_000},&cancel);
        let mut p=policy();p[0]["visibilityRecovery"]=json!({"maximumUnobservedFrames":2,"maximumReachableHypotheses":20000});
        let mut initial=generated(&[3,4,5],None);
        for value in &mut initial[2*15*9..]{*value=json!(-1.);}
        let(frontier,first)=observe(&p,&initial,&Value::Null,[1,3,15,9],[0,0,3],&mut b)?;
        assert!(frontier["features"][0]["lastLattice"].is_null());
        assert_eq!(frontier["features"][0]["visibilityRecovery"]["unobservedFrames"],1);
        assert!(first["features"][0]["observedReacquisitions"].as_array().unwrap().is_empty());
        let next=generated(&[6,7],None);
        let(end,receipt)=observe(&p,&next,&frontier,[1,2,15,9],[3,0,2],&mut b)?;
        assert_eq!(end["features"][0]["lastLattice"],json!([7,4]));
        assert_eq!(receipt["calibratedAppearanceReacquisitionObserved"],true);
        assert_eq!(receipt["crossOcclusionRecoveryProved"],false);
        assert_eq!(receipt["features"][0]["observedReacquisitions"][0]["hiddenTrajectoryProved"],false);
        assert_eq!(receipt["features"][0]["observedReacquisitions"][0]["unobservedFrames"],1);
        let mut forged=frontier.clone();forged["features"][0]["lastLattice"]=json!([5,4]);
        assert!(observe(&p,&next,&forged,[1,2,15,9],[3,0,2],&mut b).is_err());
        let mut flow=json!({"id":"independent-gap-capture","original":{"mediaSha256":"e".repeat(64)},
            "conditioningSha256":"c".repeat(64),"witnesses":[{"role":"retained-field-mark","fromFrame":1,"toFrame":3,
                "priorLattice":[4,4],"nextLattice":[6,4],"maximumDisplacementErrorTicks":1}]});
        let (retained,_)=observe_with_flow(&p,Some(&flow),&initial,&Value::Null,[1,3,15,9],[0,0,3],&mut b)?;
        let (_,bounded)=observe_with_flow(&p,Some(&flow),&next,&retained,[1,2,15,9],[3,0,2],&mut b)?;
        assert_eq!(bounded["heldOutTemporalFlow"]["observedReacquisitionIntervals"],1);
        assert_eq!(bounded["heldOutTemporalFlow"]["hiddenTrajectoryProved"],false);
        flow["witnesses"][0]["fromFrame"]=json!(2);
        let rejected=observe_with_flow(&p,Some(&flow),&next,&retained,[1,2,15,9],[3,0,2],&mut b).unwrap_err();
        assert!(rejected.to_string().contains("actual visible/reacquired original motion interval"));
        Ok(())
    }

    #[test]
    fn exact_subpixel_trajectory_matches_real_bilinear_rendered_values_not_integer_rounding()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{
            work:40_000_000,memory_bytes:1<<24,read_bytes:1<<22,output_bytes:1<<22,depth:64,branches:10_000,
        },&cancel);
        let field=|ch,dx:f64,dy:f64|match ch{0=>dx*0.0625,1=>dy*0.0625,_=>(dx+dy)*0.03125};
        let trace=[[3.,4.],[3.5,4.25],[4.,4.5]];
        let mut samples=Vec::new();
        let mut original=Vec::new();
        for ch in 0..3{
            for point in trace{for y in 0..9{for x in 0..15{
                samples.push(json!(field(ch,x as f64-point[0],y as f64-point[1])));
            }}}
            for y in -1..=1{for x in -1..=1{original.push(field(ch,x as f64,y as f64));}}
        }
        let mut p=policy();
        p[0]["pixelSubdivisions"]=json!(4);
        p[0]["maximumStepPixels"]=json!(1);
        p[0]["minimumMeanSquaredContrast"]=json!(0.001);
        p[0]["minimumDistinctMatchSeparation"]=json!(0.000001);
        p[0]["observedOriginalPatch"]=json!({"shape":[3,3,3],"samples":original});
        let(frontier,reading)=observe(&p,&samples,&Value::Null,[3,3,15,9],[0,0,3],&mut b)?;
        assert_eq!(frontier["features"][0]["olderLattice"],json!([14,17]));
        assert_eq!(frontier["features"][0]["lastLattice"],json!([16,18]));
        assert_eq!(reading["features"][0]["lastPixel"],json!([4.,4.5]));
        assert!(reading["features"][0]["maximumMeanSquaredErrorUpper"].as_f64().unwrap()<1e-24);
        Ok(())
    }


    #[test]
    fn actual_affine_patch_observation_rebinds_scale_shear_and_rotation_across_journal_windows()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:100_000_000,memory_bytes:1<<24,read_bytes:1<<22,
            output_bytes:1<<22,depth:64,branches:10_000},&cancel);
        let poses=[Pose{center:[5,4],transform:[1,0,0,1]},Pose{center:[6,4],transform:[1,1,0,1]},
            Pose{center:[7,4],transform:[0,-1,1,0]},Pose{center:[8,4],transform:[2,0,0,1]}];
        let pattern=[0.6,0.2,0.9,0.1,0.8,0.3,0.4,0.7,0.5];
        let raster=|poses:&[Pose]|{
            let mut out=vec![json!(-1.);poses.len()*15*9];
            for (frame,pose) in poses.iter().enumerate(){for y in 0..3{for x in 0..3{
                let d=local_offset(pose.transform,x as i128-1,y as i128-1).unwrap();
                let a=(pose.center[0]as i128+d[0])as usize;let z=(pose.center[1]as i128+d[1])as usize;
                out[(frame*9+z)*15+a]=json!(pattern[y*3+x]);
            }}}out
        };
        let mut p=policy();p[0]["firstFramePixel"]=json!([5,4]);
        p[0]["affineTransforms"]=json!(poses.map(|v|v.transform));p[0]["maximumAffineCoefficientStepTicks"]=json!(3);
        let (frontier,first)=observe(&p,&raster(&poses[..2]),&Value::Null,[1,2,15,9],[0,0,2],&mut b)?;
        assert_eq!(frontier["features"][0]["lastAffine"],json!([1,1,0,1]));
        let (end,receipt)=observe(&p,&raster(&poses[1..]),&frontier,[1,3,15,9],[2,1,2],&mut b)?;
        assert_eq!(end["features"][0]["lastAffine"],json!([2,0,0,1]));
        assert_eq!(receipt["features"][0]["firstCommittedAffine"],json!([0,-1,1,0]));
        assert_eq!(first["features"][0]["firstCommittedAffine"],json!([1,0,0,1]));
        let mut forged=frontier.clone();forged["features"][0]["lastAffine"]=json!([1,0,0,0]);
        assert!(observe(&p,&raster(&poses[1..]),&forged,[1,3,15,9],[2,1,2],&mut b).is_err());
        p[0]["maximumAffineCoefficientStepTicks"]=json!(1);
        assert!(observe(&p,&raster(&poses[1..]),&frontier,[1,3,15,9],[2,1,2],&mut b).is_err());
        Ok(())
    }

    #[test]
    fn actual_alternate_cut_must_recover_the_same_measured_feature_over_two_entry_samples()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:10_000_000,memory_bytes:1<<24,read_bytes:1<<22,
            output_bytes:1<<22,depth:64,branches:10_000},&cancel);
        let p=policy();
        let start=generated(&[3,4],None);
        let (frontier,first)=observe(&p,&start,&Value::Null,[1,2,15,9],[0,0,2],&mut b)?;
        let end=generated(&[4,3],None);
        let (_,last)=observe(&p,&end,&frontier,[1,2,15,9],[2,0,2],&mut b)?;
        let req=json!({"first":first,"last":last,"period":4});
        let separate=generated(&[4,3,3,4],None);
        let accepted=observe_phase_cut(&p,&separate,&req,[1,4,15,9],2,4,&mut b)?;
        assert_eq!(accepted["passed"],true);
        assert_eq!(accepted["comparedEntrySamples"],2);
        let shifted=generated(&[4,3,4,5],None);
        let invalid=observe_phase_cut(&p,&shifted,&req,[1,4,15,9],2,4,&mut b)?;
        assert_eq!(invalid["passed"],false);
        assert_eq!(invalid["conventionalRepeatAuthorized"],false);
        Ok(())
    }

}
