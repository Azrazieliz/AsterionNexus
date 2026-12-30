//! The optional Director shot clock belongs to E04. Preserve the historical
//! full-window route for requests without it. On this path determine the
//! actual splice and trim first, then align only the emitted samples.
use super::*;

pub(crate) fn animation_plate(tensor:Value,q:&Value,b:&mut Budget<'_>)->Result<Value>{
    let original=&q["knowledge"];
    // Several Character-specific global color/shape transforms would
    // sequentially repaint the same pixels as different identities. These
    // selected K01s already have separate acquired appearance pages and
    // structured construction. Apply no global Character transfer to an
    // unidentified multi-character plate. Other exact visual/motion rules
    // still apply as before.
    let isolated=q.get("characterAnchors").map(|_|->Result<Value>{
        let rows=original.as_array().ok_or("E_TYPE: exact selected Character operators")?;
        Ok(Value::Array(rows.iter().filter(|v|v["profile"]!="K01").cloned().collect()))
    }).transpose()?;
    let models=isolated.as_ref().unwrap_or(original);
    if q.get("motionClock").is_none(){return animation(tensor,models,b)}
    let ops=models.as_array().ok_or("E_TYPE: directorial Motion roster")?;
    let bytes=crate::native_program::value_bytes(models,b.limits.memory_bytes/4,0)?;
    b.charge(bytes/16+1,0)?;
    let mut visual=Vec::new();
    for row in ops{
        if row["model"]["kind"]=="Motion"{continue}
        if visual.len()==4{return Err("E_CONFLICT: one visual rule per non-Motion role".into())}
        visual.push(row.clone());
    }
    if visual.len()==ops.len(){return Err("E_INCOMPLETE: shot clock requires a Motion study".into())}
    let free=b.limits.memory_bytes.checked_sub(bytes).ok_or("E_RESOURCE_EXHAUSTED: isolated visual operators")?;
    b.with_memory_cap(free,|b|animation(tensor,&Value::Array(visual),b))
}

/// Motion phase is global in a fresh ordinary film, but source continuity
/// and keyframe intervals remain local to each authored physical shot.
/// Return the local offset, available shot samples and current direction's
/// consumed extent. Legacy retained requests retain exact original rules.
pub(crate) fn motion_window_bounds(clock:&Value,prior:bool)->Result<(usize,usize,usize)>{
    let size=|key:&str|->Result<usize>{Ok(usize::try_from(clock[key].as_u64().filter(|v|*v<=i32::MAX as u64).ok_or("E_CLOCK: actual integral Motion clock")?)?)};
    let total=size("frames")?;let at=size("offset")?;
    if at>=total{return Err("E_CLOCK: E04 Motion after interval".into());}
    if clock["schema"]=="e04.film-motion/1"{
        if clock.as_object().is_none_or(|v|v.len()!=8)||!clock["closedPlayback"].is_boolean(){return Err("E_CLOCK: exact film Motion clock".into());}
        let local=size("shotOffset")?;let shot=size("shotFrames")?;let direction=size("directionRemaining")?;
        let start=at.checked_sub(local).ok_or("E_CLOCK: Motion cut before film")?;
        if local>=shot||shot.checked_add(start).is_none_or(|end|end>total)||(local!=0)!=prior||
            direction==0||direction>shot-local{return Err("E_CLOCK: mismatched film Motion continuation or direction".into());}
        Ok((local,shot-local,direction))
    }else{
        if clock.as_object().is_none_or(|v|v.len()!=3)||(at!=0)!=prior{return Err("E_CLOCK: mismatched E04 Motion continuation".into());}
        Ok((at,total-at,total-at))
    }
}

struct Clock{first:u64,frames:u64,fps:u64,closed:bool}
impl Clock{
    fn parse(q:&Value,n:usize)->Result<Self>{
        let frame=|name:&str|q[name].as_u64().filter(|v|*v<=i32::MAX as u64)
            .ok_or("E_RANGE: exact integral E04 shot frame");
        let first=frame("offset")?;let frames=frame("frames")?;
        let fps=q["fps"].as_u64().filter(|v|(1..=65535).contains(v)).ok_or("E_RANGE: integral E04 shot rate")?;
        if n==0||first.checked_add(n as u64).is_none_or(|v|v>frames){
            return Err("E_TIMING: emitted Motion window is outside the shot".into())
        }
        Ok(Self{first,frames,fps,closed:q["schema"]=="e04.film-motion/1"&&q["closedPlayback"]==true})
    }
}

// Accumulate exact overlap lengths in source interval units before floating
// point normalization. This retains brief actions at a lower project rate,
// and does not lose phase precision near the end of a long shot. Finite
// studies span the shot once; closed studies keep their recorded period.
#[cfg(test)]
fn slice(m:&Motion,c:&Clock,n:usize,b:&mut Budget<'_>)->Result<Option<Motion>>{
    Ok(slice_direction(m,c,n,b)?.map(|(m,_)|m))
}
fn source_ratio(m:&Motion,c:&Clock)->Result<(u64,u64)>{
    source_ratio_fields(m.tracks.len()as u64,m.fps,m.cycle,c)
}
fn source_ratio_fields(count:u64,fps:u32,cycle:Option<bool>,c:&Clock)->Result<(u64,u64)>{
    let (num,den)=if cycle==Some(true)&&c.closed{
        // A closed authored film uses whole observed cycles. Round the
        // exact rational number of repeats rather than accumulating float
        // phase across cuts, and never alter a non-cyclic authored action.
        let scaled=(c.frames-1).checked_mul(fps as u64).ok_or("E_LIMIT: closed Motion repeat clock")?;
        let divisor=c.fps.checked_mul(count).ok_or("E_LIMIT: closed Motion repeat clock")?;
        let repeats=scaled.checked_add(divisor/2).ok_or("E_LIMIT: closed Motion repeat clock")?/divisor;
        (count.checked_mul(repeats.max(1)).ok_or("E_LIMIT: closed Motion source interval count")?,c.frames-1)
    }else if cycle==Some(true){(fps as u64,c.fps)}else{(count,c.frames-1)};
    Ok((num,den))
}
fn slice_direction(m:&Motion,c:&Clock,n:usize,b:&mut Budget<'_>)->Result<Option<(Motion,Vec<directional::Desired>)>>{
    slice_intervals(m.tracks.len(),m.fps,m.cycle,m.correspondence,m.coupling.clone(),c,n,b,|i,_|
        Ok((m.phase[i+1]-m.phase[i],m.tracks[i].as_slice().try_into()?)))
}
fn slice_intervals(count:usize,fps:u32,cycle:Option<bool>,correspondence:Option<u8>,coupling:Option<Vec<coupled::Relation>>,
                   c:&Clock,n:usize,b:&mut Budget<'_>,mut interval:impl FnMut(usize,&mut Budget<'_>)->Result<(f64,[Option<[f64;2]>;16])>)
                   ->Result<Option<(Motion,Vec<directional::Desired>)>>{
    let count=count as u64;
    let (num,den)=source_ratio_fields(count,fps,cycle,c)?;
    let mut phase=Vec::new();phase.try_reserve_exact(n)?;phase.push(0.);
    let mut tracks=Vec::new();tracks.try_reserve_exact(n-1)?;let mut direction=Vec::new();direction.try_reserve_exact(n-1)?;
    let mut total=0.;
    for i in 1..n{
        let t=c.first+i as u64;
        let lo=(t-1).checked_mul(num).ok_or("E_LIMIT: Motion timeline")?;
        let hi=t.checked_mul(num).ok_or("E_LIMIT: Motion timeline")?;
        let mut cursor=lo;
        let mut activity=vec![Some([0.,0.]);16];let mut directed=[Some([0.,0.]);16];
        while cursor<hi{
            b.charge(1024,0)?;
            let cell=cursor/den;
            if cycle!=Some(true)&&cell>=count{return Err("E_TIMING: finite Motion overflow".into())}
            let index=(cell%count)as usize;
            let edge=hi.min((cell+1)*den);
            let overlap=(edge-cursor)as f64/den as f64;
            let (delta,track)=interval(index,b)?;
            total+=overlap*delta;
            // A clock uses travel, not net displacement. Opposed motions
            // within a project frame can have zero net delta but nonzero
            // activity. Partial unsupported intervals remain unknown.
            for ((slot,vector),delta) in activity.iter_mut().zip(&mut directed).zip(&track){
                *slot=match (*slot,*delta){
                    (Some([s,_]),Some([x,y]))=>Some([s+overlap*libm::sqrt(x*x+y*y),0.]),
                    _=>None,
                };
                *vector=match(*vector,*delta){(Some([u,v]),Some([x,y]))=>Some([u+overlap*x,v+overlap*y]),_=>None};
            }
            cursor=edge;
        }
        tracks.push(activity);direction.push(directed);phase.push(total);
    }
    if total==0.{return Ok(None)}
    if !total.is_finite(){return Err("E_NUMERIC: Motion timeline".into())}
    for t in &mut phase{*t/=total;}
    // This transient clock never leaves the renderer or becomes a study.
    Ok(Some((Motion{kind:"Motion".into(),fps,tracks,phase,correspondence,cycle:None,coupling,adaptive_anchors:None},direction)))
}

#[cfg(test)]
pub(crate) fn retime_window(rgba:&mut [u8],w:usize,h:usize,models:&Value,clock:&Value,b:&mut Budget<'_>)->Result<Value>{
    retime_window_with_policy(rgba,w,h,models,clock,false,b)
}
pub(crate) fn retime_window_with_policy(rgba:&mut [u8],w:usize,h:usize,models:&Value,clock:&Value,adaptive_policy:bool,b:&mut Budget<'_>)->Result<Value>{
    retime_window_with_loader(rgba,w,h,models,clock,adaptive_policy,b,|row,_|Ok(serde::Deserialize::deserialize(&row["model"])?))
}
pub(crate) fn retime_window_with_loader(rgba:&mut [u8],w:usize,h:usize,models:&Value,clock:&Value,adaptive_policy:bool,b:&mut Budget<'_>,
    load:impl FnMut(&Value,&mut Budget<'_>)->Result<Motion>)->Result<Value>{
    let pixels=w.checked_mul(h).filter(|&v|v>0).ok_or("E_SHAPE: Motion frame extent")?;
    let stride=pixels.checked_mul(4).ok_or("E_LIMIT: Motion stride")?;
    if rgba.len()%stride!=0{return Err("E_SHAPE: incomplete Motion frame".into())}
    let n=rgba.len()/stride;
    let c=Clock::parse(clock,n)?;
    let extent=crate::native_program::value_bytes(models,b.limits.memory_bytes/4,0)?;
    let motion=models.as_array().ok_or("E_TYPE: Motion roster")?.iter()
        .filter(|r|r["model"]["kind"]=="Motion").collect::<Vec<_>>();
    let (law,gain)=compose_with(&motion,b,load)?;
    // One or two emitted frames have no interior samples. Still check
    // clock, revisions, conflicts and shape before preserving the anchors.
    if n<=2||gain==0.{return Ok(Value::Null)}
    // The host already owns the packed plates. Hold the pinned laws and
    // the sliced clock separately from the warp's actual peak workspace.
    let law_memory=motion.iter().try_fold(0u64,|sum,row|{
        let bytes=row["motionNativeLaw"]["treeBytes"].as_u64().unwrap_or(0);
        sum.checked_add(bytes).ok_or("E_LIMIT: retained typed Motion workspace")
    })?;
    let held=(n as u64).checked_mul(1024).and_then(|v|v.checked_add(extent.checked_mul(4)?)).and_then(|v|v.checked_add(law_memory))
        .and_then(|v|v.checked_add(65536)).ok_or("E_LIMIT: emitted Motion clock")?;
    let available=b.limits.memory_bytes.checked_sub(held).ok_or("E_RESOURCE_EXHAUSTED: emitted Motion clock")?;
    b.charge((rgba.len()as u64).checked_mul(112).ok_or("E_LIMIT: Motion pixels")?,0)?;
    let Some((local,direction))=slice_direction(&law,&c,n,b)?else{
        // A declared hold uses the actual incoming plate, not fabricated
        // travel or a zero-filled replacement. Key constraints run later.
        for f in 1..n{
            b.check()?;
            let k=f*stride;
            for i in 0..stride{
                if i%16384==0{b.check()?}
                rgba[k+i]=(gain*rgba[i]as f64+(1.-gain)*rgba[k+i]as f64).round()as u8;
            }
        }
        return Ok(Value::Null)
    };
    let (num,den)=source_ratio(&law,&c)?;
    let adaptive=if adaptive_policy&&clock["schema"]=="e04.film-motion/1"{adaptive_retime::Clock::new(&law,c.first,num,den)?}else{None};
    b.with_memory_cap(available,|b|warp::retime_with_adaptive(warp::Surface::Packed(rgba),w,h,n,&local,gain,
        (clock["schema"]=="e04.film-motion/1").then_some(direction.as_slice()),adaptive.as_ref().map(|c|c as &dyn adaptive_retime::DesiredClock),b))
}

// Exact interval roster touched by the unchanged finite adaptive source
// clock. A boundary exactly at the next frame does not consume that frame's
// outgoing interval.
pub(crate) fn cyclic_adaptive_clock<'a>(pin:&Value,clock:&Value,n:usize,
    origin:&'a dyn Fn(usize,&mut Budget<'_>)->Result<[i32;2]>,
    control:&'a dyn Fn(usize,usize,&mut Budget<'_>)->Result<[i64;2]>)->Result<Option<adaptive_retime::CyclicPagedClock<'a>>>{
    if n<=2{return Ok(None)}
    let c=Clock::parse(clock,n)?;
    let count=pin["intervals"].as_u64().filter(|v|*v>=3).ok_or("E_CLOCK: cyclic Motion source length")?;
    if pin["cycle"]!=true{return Err("E_SCOPE: exact cyclic material paths".into())}
    let paths=&pin["cyclicAdaptivePaths"];
    let fps=pin["fps"].as_u64().filter(|v|(1..=240).contains(v)).ok_or("E_CLOCK: Motion frame rate")? as u32;
    let (num,den)=source_ratio_fields(count,fps,Some(true),&c)?;
    Ok(Some(adaptive_retime::CyclicPagedClock::new(c.first,num,den,count,
        usize::try_from(paths["paths"].as_u64().ok_or("E_TYPE: cyclic material path count")?)?,
        serde::Deserialize::deserialize(&paths["extent"])?,origin,control)?))
}
pub(crate) fn finite_adaptive_extent(pin:&Value,clock:&Value,n:usize)->Result<Option<(usize,usize)>>{
    if n<=2{return Ok(None)}
    let c=Clock::parse(clock,n)?;
    let count=pin["intervals"].as_u64().filter(|v|*v>=3).ok_or("E_CLOCK: actual finite source length")?;
    if pin["cycle"]!=false{return Err("E_SCOPE: finite adaptive interval pages only".into())}
    let (num,den)=source_ratio_fields(count,pin["fps"].as_u64().filter(|v|(1..=240).contains(v)).ok_or("E_CLOCK: Motion frame rate")? as u32,None,&c)?;
    let start=c.first.checked_mul(num).ok_or("E_LIMIT: adaptive source clock")?/den;
    let end=(c.first+n as u64-1).checked_mul(num).ok_or("E_LIMIT: adaptive source clock")?.div_ceil(den);
    if start>=end||end>count{return Err("E_CLOCK: finite adaptive source extent".into())}
    Ok(Some((usize::try_from(start)?,usize::try_from(end)?)))
}
pub(crate) fn retime_regional_pages(rgba:&mut [u8],w:usize,h:usize,pin:&Value,clock:&Value,b:&mut Budget<'_>,
    interval:impl FnMut(usize,&mut Budget<'_>)->Result<(f64,[Option<[f64;2]>;16])>)->Result<Value>{
    retime_regional_adaptive_pages(rgba,w,h,pin,clock,b,None,None,interval)
}
pub(crate) fn retime_regional_adaptive_pages(rgba:&mut [u8],w:usize,h:usize,pin:&Value,clock:&Value,b:&mut Budget<'_>,
    adaptive:Option<(usize,&RasterAnchors)>,cyclic:Option<&dyn adaptive_retime::DesiredClock>,
    interval:impl FnMut(usize,&mut Budget<'_>)->Result<(f64,[Option<[f64;2]>;16])>)->Result<Value>{
    let stride=w.checked_mul(h).filter(|n|*n>0).and_then(|n|n.checked_mul(4)).ok_or("E_LIMIT: Motion stride")?;
    if rgba.len()%stride!=0{return Err("E_SHAPE: incomplete Motion frame".into())}
    let n=rgba.len()/stride;let c=Clock::parse(clock,n)?;
    let count=usize::try_from(pin["intervals"].as_u64().filter(|n|*n>=3).ok_or("E_RANGE: complete Motion interval roster")?)?;
    let fps=pin["fps"].as_u64().filter(|n|(1..=240).contains(n)).ok_or("E_CLOCK: observed Motion frame rate")? as u32;
    let cycle=pin["cycle"].as_bool().ok_or("E_TYPE: exact Motion cyclic policy")?.then_some(true);
    let correspondence=pin["correspondence"].as_u64().and_then(|n|u8::try_from(n).ok());
    if correspondence!=Some(2){return Err("E_SCOPE: original-raster Motion pages required".into())}
    let coupling:Option<Vec<coupled::Relation>>=serde::Deserialize::deserialize(&pin["coupling"])?;
    if coupling.as_ref().is_some_and(|rows|!coupled::valid(rows)){return Err("E_TYPE: exact Motion coupling".into())}
    if n<=2{return Ok(Value::Null)}
    let held=(n as u64).checked_mul(1024).and_then(|n|n.checked_add((1<<20)+65536)).ok_or("E_LIMIT: emitted Motion clock")?;
    let available=b.limits.memory_bytes.checked_sub(held).ok_or("E_RESOURCE_EXHAUSTED: regional Motion clock")?;
    b.charge((rgba.len()as u64).checked_mul(112).ok_or("E_LIMIT: Motion pixels")?,0)?;
    let Some((local,direction))=slice_intervals(count,fps,cycle,correspondence,coupling,&c,n,b,interval)?else{
        for f in 1..n{b.check()?;let k=f*stride;rgba.copy_within(0..stride,k);}
        return Ok(Value::Null)
    };
    let clock_window=if let Some((start,bank))=adaptive{
        let (num,den)=source_ratio_fields(count as u64,fps,cycle,&c)?;
        Some(adaptive_retime::Clock::finite_window(bank,c.first,num,den,start,count)?)
    }else{None};
    b.with_memory_cap(available,|b|warp::retime_with_adaptive(warp::Surface::Packed(rgba),w,h,n,&local,1.,
        (clock["schema"]=="e04.film-motion/1").then_some(direction.as_slice()),clock_window.as_ref().map(|c|c as &dyn adaptive_retime::DesiredClock).or(cyclic),b))
}

#[cfg(test)]
mod tests{
    use super::*;
    use crate::operative::Limits;
    use std::sync::atomic::AtomicBool;

    fn example()->Motion{
        let tracks=[0.125,0.,0.,0.125].into_iter().map(|dx|vec![Some([dx,0.]);16]).collect();
        Motion{kind:"Motion".into(),fps:4,tracks,phase:vec![0.,0.5,0.5,0.5,1.],
            correspondence:Some(1),cycle:None,coupling:None,adaptive_anchors:None}
    }
    #[test]
    fn finite_spans_the_shot_and_closed_period_survives_a_splice(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let mut law=example();let mut c=Clock{first:2,frames:9,fps:4,closed:false};
        assert!(slice(&law,&c,3,&mut b).unwrap().is_none());
        law.cycle=Some(true);
        let piece=slice(&law,&c,3,&mut b).unwrap().unwrap();
        assert_eq!(piece.phase,vec![0.,0.,1.]);
        c.first=6;
        assert_eq!(slice(&law,&c,3,&mut b).unwrap().unwrap().phase,piece.phase);
        c.first=0;c.fps=2;
        assert_eq!(slice(&law,&c,3,&mut b).unwrap().unwrap().phase,vec![0.,0.5,1.]);
    }
    #[test]
    fn film_cut_keeps_global_phase_but_not_previous_frame_or_discarded_direction_tail(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let mut law=example();
        let q=json!({"schema":"e04.film-motion/1","offset":5,"frames":9,"fps":4,"shotOffset":0,"shotFrames":4,"directionRemaining":3,"closedPlayback":false});
        assert_eq!(motion_window_bounds(&q,false).unwrap(),(0,4,3));
        assert!(motion_window_bounds(&q,true).is_err());
        let cut=Clock::parse(&q,3).unwrap();
        // At frame five of the whole nine-frame finite action only its
        // final source activity occurs, not the opening move.
        let later=slice(&law,&cut,3,&mut b).unwrap().unwrap();
        assert_eq!(later.phase,vec![0.,0.,1.]);
        law.cycle=Some(true);
        let mut closed=q.clone();closed["closedPlayback"]=json!(true);closed["frames"]=json!(10);closed["offset"]=json!(5);
        let c=Clock::parse(&closed,3).unwrap();assert!(c.closed);
        let mut invalid=closed.clone();invalid["directionRemaining"]=json!(5);assert!(motion_window_bounds(&invalid,false).is_err());
        let mut tail=closed.clone();tail["shotOffset"]=json!(1);tail["directionRemaining"]=json!(2);
        assert_eq!(motion_window_bounds(&tail,true).unwrap(),(1,3,2));
    }
    #[test]
    fn short_tail_checks_bounds_but_does_not_rewrite_anchors(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let law=json!([{"model":example(),"strength":1.}]);
        let mut bytes=[0,1,2,255,3,4,5,255];let keep=bytes;
        let mut q=json!({"offset":17,"frames":19,"fps":65535});
        retime_window(&mut bytes,1,1,&law,&q,&mut b).unwrap();
        assert_eq!(bytes,keep);
        q["offset"]=json!(18);
        assert!(retime_window(&mut bytes,1,1,&law,&q,&mut b).is_err());
    }
    #[test]
    fn explicit_pause_uses_actual_first_plate(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let law=json!([{"model":example(),"strength":1.}]);
        let mut bytes=[4,9,1,255,6,4,5,255,2,1,0,255];
        retime_window(&mut bytes,1,1,&law,&json!({"offset":2,"frames":9,"fps":6}),&mut b).unwrap();
        assert_eq!(bytes,[4,9,1,255,4,9,1,255,4,9,1,255]);
    }
}
