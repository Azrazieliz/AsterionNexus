//! Typed bindings to the existing native production controllers. The input
//! contributes to the production identity before any output is retained.
use crate::{operative::Budget,Result};
use serde_json::{json,Value};

pub(crate) fn bind(program:&mut Value,contract:&mut Value,port:Value,slot:&str,op:&str)->Result<()>{
    let bindings=program["body"]["value"]["bindings"].as_array_mut().ok_or("E_MODEL: production bindings")?;
    let item=bindings.iter_mut().find(|row|row["name"]==slot).ok_or("E_MODEL: missing producer output")?;
    let models=json!({"op":"get","value":{"op":"input","path":""},"path":"/visualKnowledge","default":{"op":"const","value":[]}});
    let raw=item["value"].take();
    item["value"]=json!({"op":op,"tensor":raw,"models":models});
    let fields=program.pointer_mut("/body/value/body/body/fields/objects/items/1/fields/payload/fields")
        .filter(|f|f.is_object()).ok_or("E_MODEL: production provenance")?;
    fields["knowledge"]=models;
    contract["inputs"]["visualKnowledge"]=port;
    Ok(())
}

#[derive(serde::Serialize,serde::Deserialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct Motion{
    kind:String,
    fps:u32,
    // Velocity per observed interval, in units of frame width/height.
    tracks:Vec<Vec<Option<[f64;2]>>>,
    phase:Vec<f64>,
    #[serde(default,skip_serializing_if="Option::is_none")]
    correspondence:Option<u8>,
    // Only complete, exactly closed new acquisitions may wrap a shot.
    // Historical laws remain finite even if their opening looks similar.
    #[serde(default,skip_serializing_if="Option::is_none")]
    cycle:Option<bool>,
    #[serde(default,skip_serializing_if="Option::is_none")]
    coupling:Option<Vec<coupled::Relation>>,
    #[serde(default,skip_serializing_if="Option::is_none",rename="adaptiveRasterAnchors")]
    adaptive_anchors:Option<RasterAnchors>,

}
impl Motion{
    pub(crate) fn check_signed_descriptor(&self,pin:&Value)->Result<()>{
        self.validate()?;
        if pin["fps"]!=self.fps||pin["intervals"]!=self.tracks.len()||pin["cycle"]!=(self.cycle==Some(true))||
            pin["adaptive"]!=self.adaptive_anchors.is_some(){return Err("E_INTEGRITY: signed Motion clock and retained law".into())}
        Ok(())
    }
    fn validate(&self)->Result<()>{
        if let Some(adaptive)=&self.adaptive_anchors{adaptive.validate(self.tracks.len())?;if self.correspondence!=Some(2){return Err("E_SCOPE: adaptive field requires actual original rasters".into());}}
        if self.coupling.as_ref().is_some_and(|rows|!coupled::valid(rows))||self.correspondence.is_some_and(|x|!matches!(x,1|2))||self.kind!="Motion"||!(1..=240).contains(&self.fps)||self.tracks.len()<3||
            self.tracks.iter().any(|frame|frame.len()!=16||frame.iter().all(Option::is_none)||
                frame.iter().flatten().flatten().any(|v|!v.is_finite()||v.abs()>0.25))||
            self.phase.len()!=self.tracks.len()+1||self.phase[0]!=0.||self.phase.last()!=Some(&1.)||
            self.phase.windows(2).any(|p|p[0]>p[1]||!p[1].is_finite()){
            return Err("E_TYPE: unsupported screen-space movement".into())
        }
        Ok(())
    }
}
#[path="knowledge_motion_events.rs"]mod events;
#[path="knowledge_motion_coupled.rs"]mod coupled;
#[path="knowledge_motion_match.rs"]mod motion_match;
#[path="knowledge_motion_raster.rs"]mod motion_raster;
#[path="knowledge_motion_adaptive.rs"]mod motion_adaptive;
pub(crate) use motion_adaptive::{RasterAnchors,RasterInterval};
/// Reuse the same reciprocal measured correspondence as independently
/// authored Motion Knowledge. Callers must bind their actual source canvas.
pub(crate) fn animation_correspondence(a:&[u8],z:&[u8],x:i32,y:i32,b:&mut Budget<'_>)->Result<Option<([f64;2],f64)>>{
    if a.len()!=4096||z.len()!=4096{return Err("E_SHAPE: actual temporal correspondence raster".into());}
    motion_match::reciprocal(a,z,x,y,b)
}
/// Independent evolution has already reopened and compared the exact
/// signed predecessor model. Preserve its earlier local evidence only for
/// the exact original raster prefix; a resource-constrained extended study
/// cannot erase those learned trajectories or claim new ones without proof.
pub(crate) fn retain_adaptive_prefix(law:&mut Motion,previous:&Value,report:&mut Value,b:&mut Budget<'_>)->Result<()>{
    let Some(value)=previous.get("adaptiveRasterAnchors").filter(|v|!v.is_null())else{return Ok(());};
    let prior:RasterAnchors=serde_json::from_value(value.clone())?;
    prior.validate(prior.intervals.len())?;
    let evidence=report["motion"]["correspondence"]["rasters"].as_array().ok_or("E_INTEGRITY: exact extended Motion raster roots")?;
    if prior.intervals.len()>law.tracks.len()||evidence.len()!=law.tracks.len()+1||
       report["motion"]["correspondence"]["sourceExtent"]!=json!(prior.extent){
        return Err("E_STALE: previous adaptive Motion raster extent or prefix".into());
    }
    let mut retained=prior;
    for (i,row) in retained.intervals.iter().enumerate(){
        b.charge(row.anchors.len()as u64*64+1,0)?;
        if evidence[i]["rasterSha256"]!=row.source_raster_sha256||
           evidence[i+1]["rasterSha256"]!=row.destination_raster_sha256{
            return Err("E_STALE: previous adaptive Motion raster roots changed".into());
        }
    }
    let candidate=law.adaptive_anchors.take();
    for i in retained.intervals.len()..law.tracks.len(){
        let src=evidence[i]["rasterSha256"].as_str().ok_or("E_TYPE: actual adaptive source root")?;
        let dst=evidence[i+1]["rasterSha256"].as_str().ok_or("E_TYPE: actual adaptive destination root")?;
        let row=candidate.as_ref().and_then(|bank|bank.intervals.get(i)).cloned().unwrap_or(motion_adaptive::RasterInterval{
            source_raster_sha256:src.into(),destination_raster_sha256:dst.into(),anchors:Vec::new(),interpolation_accepted:false,
            heldout_count:0,grid_squared_error:0.,adaptive_squared_error:0.});
        if row.source_raster_sha256!=src||row.destination_raster_sha256!=dst{return Err("E_INTEGRITY: adaptive extended interval root".into());}
        retained.intervals.push(row);
    }
    // A verified shorter cycle is still available in the prior revision,
    // but extending the source clock does not extend its closure proof.
    // Keep only paths actually measured over the entire new capture and
    // whose opening witness belongs to the exact retained original prefix.
    let old_cycle_paths=candidate.as_ref().map_or(0,|bank|bank.periodic_paths.len());
    let verified_paths=candidate.as_ref().map(|bank|bank.periodic_paths.iter().filter(|path|{
        retained.intervals.first().is_some_and(|row|row.anchors.iter().any(|a|a.origin_pixels==path.origin_pixels&&
            (0..2).all(|axis|(a.displacement[axis]*2.*retained.extent[axis]as f64-path.controls_half_pixels[1][axis]as f64).abs()<=1e-8)))
    }).cloned().collect::<Vec<_>>()).unwrap_or_default();
    retained.periodic_paths=verified_paths;
    retained.periodic_validation=if retained.periodic_paths.len()==old_cycle_paths{
        candidate.as_ref().and_then(|bank|bank.periodic_validation.clone())
    }else{None};
    if let Some(drivers)=report["motion"]["drivers"].as_object_mut(){
        drivers.retain(|name,_|!name.starts_with("screen/point/")||retained.periodic_paths.iter().any(|path|
            name==&format!("screen/point/{}/{}",path.origin_pixels[0],path.origin_pixels[1])));
        let count=drivers.values().filter(|row|row["basis"]=="observed-periodic-hermite").count();
        report["motion"]["cycle"]["periodicDrivers"]=json!(count);
    }
    retained.validate(law.tracks.len())?;
    report["motion"]["adaptiveOriginalAnchors"]=json!({"schema":retained.schema,"sourceExtent":retained.extent,
        "anchorsPerInterval":retained.intervals.iter().map(|row|row.anchors.len()).collect::<Vec<_>>(),
        "spatialValidation":retained.intervals.iter().map(|row|json!({"accepted":row.interpolation_accepted,"heldout":row.heldout_count,
            "regionalSquaredError":row.grid_squared_error,"adaptiveSquaredError":row.adaptive_squared_error})).collect::<Vec<_>>(),
        "retainedExactPredecessorPrefix":true,"originalResolution":true,"denseFlowEstablished":false,"sameCaptureHeldout":true,
        "anatomicalIdentityEstablished":false,"verifiedPeriodicMaterialPaths":retained.periodic_paths.len(),
        "periodicSpatialValidation":retained.periodic_validation,"wholeRasterClosureInferredFromAdaptivePaths":false});
    law.adaptive_anchors=Some(retained);law.validate()?;Ok(())
}
pub(crate) const MOTION_RASTER_TRANSPORT:&str=motion_raster::TRANSPORT;
pub(crate) const MOTION_RASTER_WORKSPACE:u64=motion_raster::WORKSPACE;
/// A paged preview row is exact custody of the original 32x32 RGBA
/// projection, not evidence of motion. Legacy inline rows may migrate only
/// if the actual old preview hash, source root and original extent match.
pub(crate) fn compact_motion_preview(row:&Value)->Result<Value>{
    use sha2::{Digest,Sha256};
    let fields=row.as_object().ok_or("E_TYPE: exact Motion preview row")?;
    let root=crate::operative::field(row,"sha256")?;
    if root.len()!=64||!root.bytes().all(|v|v.is_ascii_digit()||matches!(v,b'a'..=b'f'))||
        fields.len()!=4||row["width"].as_u64().is_none_or(|v|v==0)||row["height"].as_u64().is_none_or(|v|v==0){
        return Err("E_TYPE: exact Motion preview source identity".into())
    }
    let digest=if let Some(raw)=row.get("rgba"){
        let raw=crate::native_session::decode_hex::<4096>(raw.as_str().ok_or("E_TYPE: exact RGBA preview")?)?;
        format!("{:x}",Sha256::digest(raw))
    }else{
        let sha=crate::operative::field(row,"previewSha256")?;
        if sha.len()!=64||!sha.bytes().all(|v|v.is_ascii_digit()||matches!(v,b'a'..=b'f')){
            return Err("E_TYPE: exact compact preview digest".into())
        }
        sha.to_owned()
    };
    Ok(json!({"sha256":root,"width":row["width"],"height":row["height"],"previewSha256":digest}))
}
pub(crate) fn same_motion_preview(a:&Value,z:&Value)->Result<bool>{
    if a==z{return Ok(true)}
    Ok(compact_motion_preview(a)?==compact_motion_preview(z)?)
}

pub(crate) fn original_motion_stage(creator:&std::path::Path,stage:&Value)->Result<std::path::PathBuf>{motion_raster::scope(creator,stage)}
pub(crate) use motion_raster::VideoProjection;
pub(crate) fn observe_projected_original_rasters(input:&[Value],rasters:&[Value],creator:&std::path::Path,stage:&Value,
    fps:u32,regions:u16,projection:&mut VideoProjection,regional_cycle:bool,adaptive_coordination:bool,b:&mut Budget<'_>)->Result<(Motion,Value)>{
    b.check()?;let dir=motion_raster::scope(creator,stage)?;
    motion_raster::observe_projected(input,rasters,&dir,fps,regions,Some(projection),regional_cycle,adaptive_coordination,b)
}

pub(crate) fn observe_original_rasters_cycle(input:&[Value],rasters:&[Value],creator:&std::path::Path,stage:&Value,
    fps:u32,regions:u16,regional_cycle:bool,adaptive_coordination:bool,b:&mut Budget<'_>)->Result<(Motion,Value)>{
    b.check()?;let dir=motion_raster::scope(creator,stage)?;
    motion_raster::observe_projected(input,rasters,&dir,fps,regions,None,regional_cycle,adaptive_coordination,b)
}
pub(crate) fn observe_original_rasters(input:&[Value],rasters:&[Value],creator:&std::path::Path,stage:&Value,
    fps:u32,regions:u16,b:&mut Budget<'_>)->Result<(Motion,Value)>{
    b.check()?;
    let dir=motion_raster::scope(creator,stage)?;
    motion_raster::observe(input,rasters,&dir,fps,regions,b)
}

// Follow material locations rather than integrating the velocity of an
// unrelated point that later crosses the same screen cell. Missing matches
// terminate that trajectory. A selected, repeated source endpoint and
// an exactly closed, full-span trajectory are both required for a cycle.
fn drivers(frames:&[impl AsRef<[u8]>],grid:&[Vec<Option<[f64;2]>>],fps:u32,closed:bool,regions:u16,b:&mut Budget<'_>)->Result<Value>{
    let mut out=json!({});
    for k in 0..16{
        if regions&(1u16<<k)==0{continue}
        let origin=[4+8*(k%4),4+8*(k/4)];
        let mut point=origin.map(|v|v as f64);
        let mut path=vec![[0.;2]];
        for (i,pair) in frames.windows(2).enumerate(){
            b.charge(128,0)?;
            let [x,y]=point.map(|v|v.round()as i32);
            // Reuse the exact reciprocal observation, including an unknown
            // result, when the tracked patch still samples its grid centre.
            let measured=if [x,y]==origin{grid[i][k as usize].map(|v|v.map(|x|x*32.))}
                else{motion_match::reciprocal(pair[0].as_ref(),pair[1].as_ref(),x,y,b)?.map(|v|v.0)};
            let Some(step)=measured else{break};
            for axis in 0..2{point[axis]+=step[axis];}
            if point.iter().any(|v|!(2.0..=29.0).contains(v)){break}
            path.push(std::array::from_fn(|axis|(point[axis]-origin[axis]as f64)/32.));
        }
        // Only full-span tracks can drive an independently supplied region.
        if path.len()!=frames.len(){continue}
        let target=format!("screen/{}/{}",k/4,k%4);
        out[&target]=path_driver(&target,origin,&path,fps,closed);
    }
    Ok(out)
}

fn path_driver(target:&str,origin:[i32;2],path:&[[f64;2]],fps:u32,closed:bool)->Value{
    path_driver_extent(target,origin,path,fps,closed,[32,32])
}
fn path_driver_extent(target:&str,origin:[i32;2],path:&[[f64;2]],fps:u32,closed:bool,extent:[i32;2])->Value{
    let last=path.len()-1;
    // A repeated image alone says nothing about a tracked patch that
    // accumulated drift. Keep it finite rather than forcing its closure.
    let cyclic=closed&&path.first()==path.last();
    let mut slopes=Vec::<[f64;2]>::new();
    for i in 0..path.len(){
        let left=if i==0&&cyclic{last-1}else{i.saturating_sub(1)};
        let right=if i==last&&cyclic{1}else{(i+1).min(last)};
        slopes.push(std::array::from_fn(|axis|{
            let a=path[i][axis]-path[left][axis];
            let z=path[right][axis]-path[i][axis];
            if i==0&&!cyclic{z}else if i==last&&!cyclic{a}else if a*z<=0.{0.}else{2.*a*z/(a+z)}
        }));
    }
    let mut driver=json!({"basis":"observed-finite-hermite","frame":"normalised-screen-xy-down",
        "target":target,"effect":"displacement","units":"frame-fraction","originPixels":origin,
        "controls":path,"slopes":slopes,"samplesPerSecond":fps,"extent":extent});
    if cyclic{
        driver["basis"]=json!("observed-periodic-hermite");
        driver["period"]=json!([last,fps]);
    }
    driver
}

/// A generated guide is creative evidence, not an independent K06 capture.
/// Preserve actual stationary holds and unknown correspondence without
/// inventing movement or weakening the independent source-motion admission.
pub(crate) fn observe_generated_guide(frames:&[Vec<u8>],fps:u32,b:&mut Budget<'_>)->Result<(Value,Value)>{
    if !(1..=240).contains(&fps)||frames.len()<4||frames.iter().any(|v|v.len()!=4096){return Err("E_SHAPE: generated motion guide observations".into());}
    let mut tracks=Vec::new();let mut intervals=Vec::new();let mut phase=vec![0.];let mut total=0.;
    for pair in frames.windows(2){b.check()?;let identical=pair[0]==pair[1];let mut vectors=Vec::new();let mut margins=Vec::new();let mut energy=0.;let mut support=0usize;
        for k in 0..16{let(x,y)=(4+8*(k%4),4+8*(k/4));
            // Exact repeated observed rasters already establish a visible
            // hold. Do not spend search work on a synthetic correspondence.
            let measured=if identical{None}else{motion_match::reciprocal(&pair[0],&pair[1],x,y,b)?};
            let displacement=measured.map(|(step,_)|step.map(|v|v/32.)).or_else(||identical.then_some([0.,0.]));
            if let Some([dx,dy])=displacement{energy+=dx*dx+dy*dy;support+=1;}
            margins.push(measured.map(|(_,margin)|margin));vectors.push(displacement);
        }
        if support>0{total+=libm::sqrt(energy/support as f64);}
        phase.push(total);intervals.push(json!({"knownRegions":support,"unknownRegions":16-support,"exactRasterHold":identical,"reciprocalMargins":margins}));tracks.push(vectors);
    }
    let end=phase.len()-1;for(i,v)in phase.iter_mut().enumerate(){*v=if total>0.{*v/total}else{i as f64/end as f64};}
    Ok((json!({"kind":"Motion","fps":fps,"tracks":tracks,"phase":phase,"cycle":false}),json!({"schema":"asterion.generated-screen-motion-observation/1","intervals":intervals,"independentMotionCapture":false,"metricMotionEstablished":false})))
}

pub(crate) fn observe(frames:&[impl AsRef<[u8]>],fps:u32,endpoint_identity:bool,regions:u16,b:&mut Budget<'_>)->Result<(Motion,Value)>{
    let mut tracks=Vec::new();let mut phase=vec![0.];let mut total=0.;
    if regions==0||frames.len()<4||frames.iter().any(|v|v.as_ref().len()!=4096){return Err("E_SHAPE: motion projections".into())}
    let mut coordination=Vec::new();
    let mut speeds=Vec::new();let mut uncertain=Vec::new();
    for pair in frames.windows(2){
        let mut margins=Vec::new();
        let mut vectors=Vec::new();let mut energy=0.;let mut count=0;let mut supported=0;
        for k in 0..16{
            let (x,y)=(4+8*(k%4),4+8*(k/4));
            let measured=motion_match::reciprocal(pair[0].as_ref(),pair[1].as_ref(),x,y,b)?;
            if measured.is_some(){supported+=1;}
            // Source coverage is checked before masking. An omitted region
            // is unknown to the transfer, never a zero velocity constraint.
            let measured=measured.filter(|_|regions&(1u16<<k)!=0);
            margins.push(measured.map(|(_,margin)|margin));
            let displacement=measured.map(|(step,_)|step.map(|v|v/32.));
            if let Some([dx,dy])=displacement{energy+=dx*dx+dy*dy;count+=1;}
            vectors.push(displacement);
        }
        if supported<2{return Err("E_INCONCLUSIVE: too few reversible motion correspondences in an interval".into())}
        if count==0{return Err("E_INCONCLUSIVE: no selected region could be tracked in an interval".into())}
        coordination.push(motion_match::coordination(&vectors,&margins,b)?);
        let speed=libm::sqrt(energy/count as f64);
        total+=speed;phase.push(total);speeds.push(speed*fps as f64);
        uncertain.push(regions.count_ones()as usize-count);tracks.push(vectors);
    }
    if total<=0.{return Err("E_INCONCLUSIVE: no measurable movement".into())}
    for v in &mut phase{*v/=total;}
    let mut m=Motion{kind:"Motion".into(),fps,tracks,phase,correspondence:Some(1),cycle:None,coupling:None,adaptive_anchors:None};m.validate()?;
    let events=events::describe(&m,b)?;
    let closed=endpoint_identity&&frames.first().zip(frames.last())
        .is_some_and(|(first,last)|first.as_ref()==last.as_ref());
    let tracks=drivers(frames,&m.tracks,fps,closed,regions,b)?;
    let rows=tracks.as_object().ok_or("E_INTEGRITY: observed motion drivers")?;
    let cyclic=rows.values().filter(|r|r["basis"]=="observed-periodic-hermite").count();
    let complete=!rows.is_empty()&&cyclic==rows.len();
    if complete{m.cycle=Some(true);}
    let report=json!({"motion":{"activity":events,"drivers":tracks,"regionMask":regions,"phase":m.phase,"rmsSpeed":speeds,"unresolvedTiles":uncertain,
        "cycle":{"sameSourceEndpoint":closed,"periodicDrivers":cyclic,"allDriversPeriodic":complete,
            "observedFrames":frames.len(),"playedFrames":frames.len()-usize::from(closed),
            "seam":"matching controls and first derivatives required","physicalContact":"unknown"},
        "coordination":coordination,"clockHz":fps,"frame":"normalised screen","scope":"regional clocks and complete screen paths, no inferred anatomical correspondences"},
        "independentQuality":"unevaluated"});
    Ok((m,report))
}

#[cfg(test)]
mod borrowed_motion_regression{
    use super::*;
    use crate::{operative::Limits,owned_codec};
    use std::sync::atomic::{AtomicBool,Ordering};

    fn frame(shift:i32)->Vec<u8>{
        let mut pixels=Vec::new();
        for y in 0..32i32{for x in 0..32i32{
            let i=((x-shift+4)+(y+4)*64)as u32;
            let z=i.wrapping_mul(0x9e3779b9).rotate_left(17);
            let z=(z^(z>>16)).wrapping_mul(0x7feb352d);
            let [r,g,b,_]=z.to_le_bytes();pixels.extend_from_slice(&[r,g,b,255]);
        }}
        pixels
    }

    #[test]
    fn exact_mask_clock_endpoint_and_apng_round_trip_from_borrowed_views()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:100_000_000,..Limits::default()},&cancel);
        let moving=[0,1,2,1,0].map(frame);
        let views=moving.each_ref().map(Vec::as_slice);
        let (law,report)=observe(&views,12,true,0x0660,&mut b)?;
        assert_eq!(law.tracks[0][5],Some([1./32.,0.]));
        assert_eq!(law.tracks[0][0],None);
        assert_eq!(report["motion"]["clockHz"],12);
        assert_eq!(report["motion"]["regionMask"],0x0660);
        assert_eq!(report["motion"]["cycle"]["sameSourceEndpoint"],true);
        assert_eq!(report["motion"]["cycle"]["playedFrames"],4);
        let (_,open)=observe(&views,12,false,0x0660,&mut b)?;
        assert_eq!(open["motion"]["cycle"]["sameSourceEndpoint"],false);
        assert_eq!(open["motion"]["cycle"]["playedFrames"],5);
        let duration=json!(vec![json!({"numerator":1,"denominator":12});4]);
        let result=owned_codec::animation_borrowed(views[..4].iter().copied(),32,32,&duration,0,||b.check())?;
        let mut reference=owned_codec::apng::begin(32,32,4,0,true)?;
        for (i,pixels) in views[..4].iter().enumerate(){owned_codec::apng::frame(&mut reference,i,pixels,32,32,[1,12])?;}
        owned_codec::apng::end(&mut reference)?;
        assert_eq!(result,reference);
        Ok(())
    }

    #[test]
    fn cancellation_during_borrowed_encoding_retains_no_partial_pack(){
        let moving=[0,1,2,3].map(frame);
        let duration=json!(vec![json!({"numerator":1,"denominator":12});4]);
        // Before allocation, during frames, after the last frame and
        // after IEND all refuse to hand any bytes to the pack writer.
        for refusal in [1,3,6,7]{
            let cancel=AtomicBool::new(false);
            let b=Budget::new(Limits::default(),&cancel);
            let mut checks=0;
            let result=owned_codec::animation_borrowed(moving.iter().map(Vec::as_slice),32,32,&duration,1,||{
                checks+=1;
                if checks==refusal{cancel.store(true,Ordering::Release);}
                b.check()
            });
            assert!(result.unwrap_err().to_string().starts_with("E_CANCELLED:"));
            assert_eq!(checks,refusal);
        }
    }

}

// Match the activity of corresponding screen regions as well as total action.
// Each regional clock is monotone. Their weighted mean therefore preserves
// frame order and avoids independently shearing adjacent body regions.
fn regional_clock(source:&warp::Surface<'_>,t:usize,w:usize,h:usize,m:&Motion,b:&mut Budget<'_>)->Result<Vec<f64>>{
    let pixels=w*h;let plane=t*pixels;
    let mut clock=Vec::new();clock.try_reserve_exact(t)?;clock.resize(t,0.);let mut mass=0.;
    let mut trajectories=Vec::new();trajectories.try_reserve_exact(t)?;trajectories.resize(t,[0.;16]);
    b.charge((plane as u64).checked_mul(192).ok_or("E_LIMIT: Motion regional clocks")?,0)?;
    for f in 1..t{
        b.check()?;
        let mut increment=[0.;16];
        for i in 0..pixels{
            if i%4096==0{b.check()?}
            let cell=(4*(i/w)/h)*4+4*(i%w)/w;
            for c in 0..4{let j=c*plane+f*pixels+i;increment[cell]+=(source.at(j,plane)-source.at(j-pixels,plane)).powi(2);}
        }
        let previous=trajectories[f-1];
        for k in 0..16{trajectories[f][k]=previous[k]+libm::sqrt(increment[k]);}
    }
    for k in 0..16{
        b.charge(t as u64*120+m.tracks.len()as u64*32,0)?;
        if m.tracks.iter().any(|frame|frame[k].is_none())||trajectories[t-1][k]<=1e-10{continue}
        let mut phase=Vec::new();phase.try_reserve_exact(m.tracks.len()+1)?;phase.push(0.);let mut length=0.;
        for (i,frame) in m.tracks.iter().enumerate(){
            if i%4096==0{b.check()?}
            let [x,y]=frame[k].ok_or("E_INCOMPLETE: regional action")?;
            length+=libm::sqrt(x*x+y*y);phase.push(length);
        }
        if length<=0.{continue}
        let weight=libm::sqrt(length*trajectories[t-1][k]);
        mass+=weight;
        for f in 1..t-1{
            if f%4096==0{b.check()?}
            let x=(phase.len()-1)as f64*f as f64/(t-1)as f64;
            let u=(x as usize).min(phase.len()-2);let v=x-u as f64;
            let distance=(phase[u]*(1.-v)+phase[u+1]*v)/length*trajectories[t-1][k];
            let j=trajectories.partition_point(|r|r[k]<distance).clamp(1,t-1);
            let fpart=((distance-trajectories[j-1][k])/(trajectories[j][k]-trajectories[j-1][k]).max(1e-12)).clamp(0.,1.);
            clock[f]+=weight*((j-1)as f64+fpart);
        }
    }
    let matched=if matches!(m.correspondence,Some(1|2)){events::align(m,&trajectories,b)?}else{None};
    if mass==0.{return Ok(matched.unwrap_or_default())}
    for v in &mut clock{*v/=mass;}
    if let Some(aligned)=matched{
        for (v,z) in clock.iter_mut().zip(aligned){*v=(*v+z)*0.5;}
    }
    Ok(clock)
}

// Use the exact same actual-raster regional mechanism as E04's learned
// training and generated rig guidance for large movement hypotheses.
// Refine them locally rather than limiting the temporal renderer to three
// pixel displacements regardless of resolution. Unknown is not zero flow.
#[derive(Clone,Copy,Default)]
struct FlowCell{delta:[f64;2],confidence:f64,adaptive:bool}
fn premultiplied(s:&warp::Surface<'_>,at:usize,plane:usize)->[f64;4]{
    let alpha=((s.at(3*plane+at,plane)+1.)*0.5).clamp(0.,1.);
    let rgb=|c:usize|((s.at(c*plane+at,plane)+1.)*0.5).clamp(0.,1.)*alpha;
    [rgb(0),rgb(1),rgb(2),alpha]
}
fn displacement(s:&warp::Surface<'_>,plane:usize,w:usize,h:usize,lo:usize,b:&mut Budget<'_>)->Result<Vec<FlowCell>>{
    displacement_with_regions(s,plane,w,h,lo,None,None,b)
}
fn displacement_with_regions(s:&warp::Surface<'_>,plane:usize,w:usize,h:usize,lo:usize,retained:Option<&directional::Observed>,
    adaptive:Option<&[adaptive_retime::Anchor]>,b:&mut Budget<'_>)->Result<Vec<FlowCell>>{
    if w<7||h<7{return Ok(Vec::new())}
    let nx=(w+7)/8;let ny=(h+7)/8;let pixels=w*h;
    let read=|t:usize,i:usize|{
        let at=(lo+t)*pixels+i;
        let alpha=s.at(3*plane+at,plane);
        if alpha<0.{return None;}
        Some(std::array::from_fn(|c|s.at(c*plane+at,plane)as f32))
    };
    let coarse=if let Some(p)=retained{*p}else{crate::owned_animation_corpus::borrowed_motion_regions(w,h,&read,b)?};
    // Adaptive original evidence is a hypothesis generator only. These
    // are independently remeasured actual recipient adjacent-pair pixels,
    // never the K06 source displacement applied directly to the target.
    // Nearby cells may add their measured shift to the normal reciprocal
    // registration search, but only a verified tile match can move pixels.
    let bytes=(adaptive.map_or(0, |anchors|anchors.len())as u64).checked_mul(9*128).ok_or("E_LIMIT: sparse adaptive registration hints")?;
    let available=b.limits.memory_bytes.checked_sub(bytes).ok_or("E_RESOURCE_EXHAUSTED: sparse adaptive registration hints")?;
    b.with_memory_cap(available,|b|{
    let mut hints=std::collections::BTreeMap::<usize,(i64,[i32;2])>::new();
    if let Some(anchors)=adaptive{
        for anchor in anchors{
            b.charge(256,0)?;
            if anchor.margin<=0.||anchor.pixel[0]<0||anchor.pixel[1]<0||anchor.pixel[0]as usize>=w||anchor.pixel[1]as usize>=h{continue;}
            let col=anchor.pixel[0]as usize/8;let row=anchor.pixel[1]as usize/8;
            let delta=[(anchor.displacement[0]*w as f64).round()as i32,(anchor.displacement[1]*h as f64).round()as i32];
            for y in row.saturating_sub(1)..=(row+1).min(ny-1){for x in col.saturating_sub(1)..=(col+1).min(nx-1){
                let dx=(8*x+4).min(w-2)as i64-anchor.pixel[0]as i64;
                let dy=(8*y+4).min(h-2)as i64-anchor.pixel[1]as i64;
                let d=dx*dx+dy*dy;
                // One actual interpolation lattice spacing, not a global
                // inference radius, confines the candidate's local reach.
                if d<=64&&hints.get(&(y*nx+x)).is_none_or(|old|d<old.0){hints.insert(y*nx+x,(d,delta));}
            }}
        }
    }

    let find=|a:usize,z:usize,x:i32,y:i32,guess:[i32;2],extra:Option<[i32;2]>,b:&mut Budget<'_>|->Result<Option<([i32;2],f64)>>{
        let mut best=f64::INFINITY;let mut next=best;
        let mut delta=[0,0];let mut same=f64::INFINITY;
        let mut candidates=std::collections::BTreeSet::new();
        // Search the learned-coherent large hypothesis and the independent
        // small/stationary alternative. The local refinement radius does
        // not bound the displacement predicted by the original raster.
        for center in [[0,0],guess].into_iter().chain(extra){for dv in -3..=3{for du in -3..=3{
            let u=center[0]+du;let v=center[1]+dv;
            if x.checked_add(u).zip(y.checked_add(v)).is_some_and(|(a,z)|(1..w as i32-1).contains(&a)&&(1..h as i32-1).contains(&z)){candidates.insert([u,v]);}
        }}}
        b.charge((candidates.len()as u64).saturating_mul(512),0)?;
        for [u,v] in candidates{
            let mut err=0.;
            for j in -1..=1{for i in -1..=1{
                let p=(y+j)as usize*w+(x+i)as usize;
                let q=(y+j+v)as usize*w+(x+i+u)as usize;
                // Hidden transparent RGB is not a correspondence witness.
                let first=premultiplied(s,a*pixels+p,plane);let second=premultiplied(s,z*pixels+q,plane);
                for k in 0..4{err+=(first[k]-second[k]).powi(2);}
            }}
            if u==0&&v==0{same=err;}
            if err<best{next=best;best=err;delta=[u,v];}else{next=next.min(err);}
        }
        let confidence=if next.is_finite()&&next>best&&same.is_finite()&&best+1e-10<0.7*same&&best+1e-10<0.88*next{
            ((1.-best/(next+1e-14))*(1.-best/(same+1e-14))).clamp(0.,1.)
        }else{0.};
        Ok((confidence>0.).then_some((delta,confidence)))
    };
    let mut field=Vec::new();field.try_reserve_exact(nx*ny)?;field.resize(nx*ny,FlowCell::default());
    for y in 0..ny{
        b.check()?;
        for x in 0..nx{
            if x%32==0{b.check()?}
            let i=(8*x+4).min(w-2)as i32;let j=(8*y+4).min(h-2)as i32;
            let col=(i as usize*4/w).min(3);let row=(j as usize*4/h).min(3);
            let guess=coarse[row*4+col].map_or([0,0],|(v,_)|[(v[0]*w as f64).round()as i32,(v[1]*h as f64).round()as i32]);
            let adaptive_hint=hints.get(&(y*nx+x)).map(|(_,delta)|*delta);
            let Some(([u,v],confidence))=find(lo,lo+1,i,j,guess,adaptive_hint,b)?else{continue;};
            let Some(([r,t],back))=find(lo+1,lo,i+u,j+v,[-u,-v],None,b)?else{continue;};
            if r+u==0&&t+v==0{
                let adaptive=adaptive_hint.is_some()&&u.abs().max(v.abs())>3&&
                    (u as i64-guess[0]as i64).abs().max((v as i64-guess[1]as i64).abs())>3;
                field[y*nx+x]=FlowCell{delta:[u as f64,v as f64],confidence:confidence.min(back),adaptive};
            }
        }
    }
    Ok(field)
    })
}
/// Ordinary learned Animation boundary continuation uses the same
/// reciprocal local motion evidence as the original K06 retimer. The
/// packed previous pair is borrowed, neither altered nor reconstructed.
pub(crate) fn animation_boundary_motion(previous:&mut [u8],w:usize,h:usize,b:&mut Budget<'_>)->Result<Vec<([f64;2],f64)>>{
    let plane=w.checked_mul(h).and_then(|n|n.checked_mul(2)).ok_or("E_LIMIT: actual boundary motion pair")?;
    if plane.checked_mul(4)!=Some(previous.len()){return Err("E_SHAPE: actual preceding motion pair".into());}
    let surface=warp::Surface::Packed(previous);
    let measured=displacement(&surface,plane,w,h,0,b)?;
    Ok(measured.into_iter().map(|cell|(cell.delta,cell.confidence)).collect())
}

fn bilinear(x:f64,y:f64,w:usize,h:usize,value:impl Fn(usize)->f64)->f64{
    let x=x.clamp(0.,(w-1)as f64);let y=y.clamp(0.,(h-1)as f64);
    let i=x as usize;let j=y as usize;
    let u=x-i as f64;let v=y-j as f64;
    let line=|row:usize|value(row*w+i)*(1.-u)+value(row*w+(i+1).min(w-1))*u;
    line(j)*(1.-v)+line((j+1).min(h-1))*v
}

#[path="knowledge_motion_warp.rs"]mod warp;
#[path="knowledge_motion_adaptive_retime.rs"]mod adaptive_retime;
pub(crate) use adaptive_retime::DesiredClock;
#[path="knowledge_motion_directional.rs"]mod directional;

// Coalesce evidence before retiming. Sequential warps would change the
// second study's input and silently let the order of selection win. The
// measured motion grid is a set of observations, not an additive force field.
fn compose(rows:&[&Value],b:&mut Budget<'_>)->Result<(Motion,f64)>{
    compose_with(rows,b,|row,_|Ok(serde::Deserialize::deserialize(&row["model"])?))
}
fn compose_with(rows:&[&Value],b:&mut Budget<'_>,mut load:impl FnMut(&Value,&mut Budget<'_>)->Result<Motion>)->Result<(Motion,f64)>{
    let mut combined=None::<Motion>;let mut strength=0.;
    let mut owners=std::collections::BTreeSet::new();
    for row in rows{
        b.check()?;
        let gain=row["strength"].as_f64().filter(|x|(0.0..=1.0).contains(x)).ok_or("E_RANGE: phase strength")?;
        let m:Motion=load(row,b)?;
        m.validate()?;
        if rows.len()==1{return Ok((m,gain))}
        b.charge(m.tracks.len()as u64*2048,0)?;
        let ns=row["namespace"].as_str().filter(|s|!s.is_empty()).ok_or("E_BINDING: missing K06 namespace")?;
        if row["profile"]!="K06"||row["revision"].as_str().is_none_or(str::is_empty)||
            !owners.insert(ns)||!matches!(m.correspondence,Some(1|2)){
            return Err("E_CONFLICT: combine only distinct pinned K06 studies in the observed screen basis".into())
        }
        if let Some(law)=&mut combined{
            // Different original acquisitions do not establish a shared coupling.
            law.coupling=None;
            // Different acquisitions do not establish that local pixel anchors
            // name one shared original raster. Keep their regional clock only.
            law.adaptive_anchors=None;
            if law.fps!=m.fps||law.tracks.len()!=m.tracks.len()||strength!=gain||law.cycle!=m.cycle||law.correspondence!=m.correspondence{
                return Err("E_CONFLICT: Motion studies need matching evidence versions, rates, frame counts, loop policy and transfer strength".into())
            }
            for (i,(target,source)) in law.tracks.iter_mut().zip(&m.tracks).enumerate(){
                for (k,(dst,src)) in target.iter_mut().zip(source).enumerate(){
                    match (*dst,*src){
                        (Some(a),Some(z)) if a!=z=>return Err(format!(
                            "E_CONFLICT: Motion disagrees at interval {}, row {}, column {}. Choose matching movement or separate regions.",
                            i+1,k/4+1,k%4+1).into()),
                        (None,Some(_))=>*dst=*src,
                        _=>{},
                    }
                }
            }
        }else{combined=Some(m);strength=gain;}
    }
    let mut law=combined.ok_or("E_INCOMPLETE: Motion sources")?;
    // Same estimator as the standalone study. Unknown cells contribute
    // neither evidence nor mass. Coincident evidence contributes once.
    law.phase.clear();law.phase.push(0.);
    let mut distance=0.;
    for interval in &law.tracks{
        let mut energy=0.;let mut n=0;
        for [x,y] in interval.iter().flatten(){energy+=x*x+y*y;n+=1;}
        distance+=libm::sqrt(energy/n as f64);
        law.phase.push(distance);
    }
    if distance<=0.{return Err("E_INCONCLUSIVE: no shared motion timing".into())}
    for t in &mut law.phase{*t/=distance;}
    law.validate()?;
    Ok((law,strength))
}

// A streamed scene can evaluate poses directly rather than retaining
// every picture and warping completed frames. Share the same K06 conflict
// checks and measured phase, with no manufactured poses for unknown cells.
pub(crate) fn scene_motion(rows:&[&Value],b:&mut Budget<'_>)->Result<(u32,Vec<[f64;3]>)>{
    let (law,gain)=compose(rows,b)?;
    let mut keys=vec![[0.;3]];
    let mut x=0.;let mut y=0.;
    for (i,frame) in law.tracks.iter().enumerate(){
        b.charge(128,0)?;
        let n=frame.iter().flatten().count() as f64;
        for delta in frame.iter().flatten(){x+=gain*delta[0]/n;y+=gain*delta[1]/n;}
        let linear=(i+1) as f64/law.tracks.len() as f64;
        keys.push([linear*(1.-gain)+gain*law.phase[i+1],x,y]);
    }
    Ok((law.fps,keys))
}

#[path="knowledge_motion_window.rs"]mod window;
pub(crate) use window::{animation_plate,retime_window_with_policy,retime_window_with_loader,retime_regional_pages,retime_regional_adaptive_pages,cyclic_adaptive_clock,finite_adaptive_extent,motion_window_bounds};

pub(crate) fn animation(mut tensor:Value,models:&Value,b:&mut Budget<'_>)->Result<Value>{
    if models.is_null(){return Ok(tensor)}
    let ops=models.as_array().ok_or("E_TYPE: clip Knowledge")?;
    if ops.is_empty(){return Ok(tensor)}
    let shape=tensor["shape"].as_array().filter(|s|s.len()==5&&s[0]==1&&s[1]==4).ok_or("E_TYPE: NCTHW animation")?;
    let dim=|i:usize|shape[i].as_u64().filter(|n|(1..=65536).contains(n)).ok_or("E_SHAPE: animation dimension");
    let t=usize::try_from(shape[2].as_u64().filter(|n|*n>0).ok_or("E_SHAPE: animation time")?)?;
    let (h,w)=(dim(3)? as usize,dim(4)? as usize);
    let plane=t.checked_mul(h).and_then(|x|x.checked_mul(w)).ok_or("E_LIMIT: animation plane")?;
    let samples=plane.checked_mul(4).ok_or("E_LIMIT: animation samples")?;
    let values=tensor["values"].as_array_mut().filter(|v|v.len()==samples).ok_or("E_SHAPE: animation samples")?;
    let extent=crate::native_program::value_bytes(models,b.limits.memory_bytes/4,0)?;
    let held=extent.checked_mul(4).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: animation operators")?;
    let free=b.limits.memory_bytes.checked_sub(held).ok_or("E_RESOURCE_EXHAUSTED: clip Knowledge")?;
    b.charge((plane as u64).checked_mul(160).ok_or("E_LIMIT: animation observations")?,0)?;
    let mut visual=Vec::new();let mut motion=Vec::new();
    for row in ops{
        if row["model"]["kind"]=="Motion"{motion.push(row);}
        else if visual.len()<4{visual.push(row.clone());}
        else{return Err("E_CONFLICT: one visual rule per non-Motion role".into())}
    }
    if !motion.is_empty(){
        if t<3{return Err("E_CONFLICT: motion timing requires at least three frames".into())}
        let (law,gain)=compose(&motion,b)?;
        if gain>0.{b.with_memory_cap(free,|b|warp::retime(warp::Surface::Planar(values.as_mut_slice()),w,h,t,&law,gain,b))?;}
    }
    if !visual.is_empty(){
        let roster=Value::Array(visual);let n=w*h;
        let bytes=(n as u64).checked_mul(4*std::mem::size_of::<Value>()as u64).ok_or("E_LIMIT: visual plate")?;
        let available=free.checked_sub(bytes).ok_or("E_RESOURCE_EXHAUSTED: visual plate")?;
        for f in 0..t{
            b.check()?;
            let mut frame=Vec::new();frame.try_reserve_exact(4*n)?;
            // Move, do not clone, the four planes of this one owned frame.
            for c in 0..4{
                let start=c*plane+f*n;
                for part in values[start..start+n].chunks_mut(4096){
                    b.check()?;
                    frame.extend(part.iter_mut().map(Value::take));
                }
            }
            let mut single=json!({"shape":[1,4,h,w]});
            single["values"]=Value::Array(frame);
            let mut result=b.with_memory_cap(available,|b|crate::visual_transfer::apply(single,&roster,b))?;
            let samples=result["values"].as_array_mut().filter(|v|v.len()==4*n).ok_or("E_SHAPE: rendered clip")?;
            for c in 0..4{
                let start=c*plane+f*n;
                for (target,input) in values[start..start+n].chunks_mut(4096).zip(samples[c*n..(c+1)*n].chunks_mut(4096)){
                    b.check()?;
                    target.swap_with_slice(input);
                }
            }
        }
    }
    Ok(tensor)
}

#[cfg(test)]
mod observed_cycle_tests{
    use super::*;
    use crate::knowledge_native::{motion_evaluate,motion_compose};

    fn capture(closed:bool)->Value{
        let path=[[0.,0.],[0.125,0.],[0.,0.125],[-0.125,0.],[0.,0.]];
        let driver=path_driver("screen/0/0",[4,4],&path,8,closed);
        json!({"namespace":"fixture","revision":"exact","motion":{"drivers":{"screen/0/0":driver}}})
    }
    #[test]
    fn a_full_second_at_sixty_fps_is_not_cut_at_the_sixteenth_sample(){
        let path=(0..=60).map(|i|[i as f64/256.,0.]).collect::<Vec<_>>();
        let driver=path_driver("screen/0/0",[4,4],&path,60,false);
        let s=json!({"namespace":"fixture","revision":"exact","motion":{"drivers":{"screen/0/0":driver}}});
        let end=motion_evaluate(&s,&json!({"time":1.})).unwrap();
        assert_eq!(end["drivers"][0]["value"][0].as_f64(),Some(60./256.));
        assert!(motion_evaluate(&s,&json!({"time":1.01})).is_err());
    }
    #[test]
    fn closure_requires_repeated_source_and_an_exact_path_and_clock(){
        let mut s=capture(true);
        let at=|s:&Value,t:f64|motion_evaluate(s,&json!({"time":t}));
        let first=at(&s,0.).unwrap();let end=at(&s,0.5).unwrap();
        assert_eq!(first["drivers"],end["drivers"]);
        assert_eq!(first["drivers"][0]["derivative"][0].as_f64(),Some(1.));
        assert_eq!(at(&s,0.125).unwrap()["drivers"],at(&s,1.125).unwrap()["drivers"]);
        assert!(at(&capture(false),0.625).is_err());
        let drift=[[0.,0.],[0.125,0.],[0.,0.125],[0.0001,0.]];
        assert_eq!(path_driver("screen/0/0",[4,4],&drift,8,true)["basis"],"observed-finite-hermite");
        s["motion"]["drivers"]["screen/0/0"]["period"]=json!([5,8]);
        assert!(at(&s,0.4).is_err());
        let mut s=capture(true);
        s["motion"]["drivers"]["screen/0/0"]["slopes"][4][0]=json!(0.2);
        assert!(at(&s,0.1).is_err());
    }
    #[test]
    fn exact_observed_cycle_composes_without_an_extra_frame_and_requires_compatible_regions(){
        let s=capture(true);
        let composed=motion_compose(&s,&json!({"maximumDuration":1,"framesPerSecond":[8,1],
            "motions":[{"source":{"namespace":"fixture","revision":"exact"},"drivers":s["motion"]["drivers"]}]})).unwrap();
        assert_eq!(composed["frameCount"],4);
        assert_eq!(composed["state"],"kinematic-loop-constructed");
        assert_eq!(composed["duplicateEndpointFrame"],false);
        let mut q=json!({"time":0.125,"native":{"regions":[{"id":"screen/0/0","frame":"metres","units":"frame-fraction",
            "points":[{"position":[0.25,0.25],"weight":0.5}]}]}});
        assert!(motion_evaluate(&s,&q).is_err());
        q["native"]["regions"][0]["frame"]=json!("normalised-screen-xy-down");
        let retargeted=motion_evaluate(&s,&q).unwrap();
        assert_eq!(retargeted["native"]["regions"][0]["points"][0]["position"][0].as_f64(),Some(0.3125));
    }
}

#[cfg(test)]
mod motion_stack_tests{
    use super::*;
    use crate::operative::Limits;
    use std::sync::atomic::AtomicBool;

    fn row(name:&str,k:usize,values:[f64;3])->Value{
        let mut tracks=vec![vec![None::<[f64;2]>;16];3];
        for (i,frame) in tracks.iter_mut().enumerate(){frame[k]=Some([values[i],0.]);}
        json!({"profile":"K06","namespace":name,"revision":"pinned","strength":1.,
            "model":{"kind":"Motion","fps":24,"correspondence":1,"tracks":tracks,"phase":[0.,0.3,0.7,1.]}})
    }
    #[test]
    fn matching_overlaps_count_once_and_disjoint_tracks_share_one_clock(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let left=row("a",2,[0.125,0.,0.]);let right=row("b",8,[0.,0.,0.125]);
        let same=row("c",2,[0.125,0.,0.]);
        let (one,_)=compose(&[&left,&right],&mut b).unwrap();
        let (other,_)=compose(&[&right,&same,&left],&mut b).unwrap();
        assert_eq!(one.tracks,other.tracks);assert_eq!(one.phase,other.phase);
        assert_eq!(one.phase,vec![0.,0.5,0.5,1.]);
        assert_eq!(one.tracks[0][5],None);
    }
    #[test]
    fn reject_inconsistent_overlaps_duplicate_revisions_and_clocks(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let first=row("a",2,[0.125,0.,0.]);
        let mut other=row("b",2,[-0.125,0.,0.]);
        assert!(compose(&[&first,&other],&mut b).err().unwrap().to_string().contains("row 1, column 3"));
        assert!(compose(&[&first,&first],&mut b).is_err());
        other=row("b",9,[0.,0.,0.125]);
        other["model"]["fps"]=json!(12);
        assert!(compose(&[&first,&other],&mut b).is_err());
    }
}

#[cfg(test)]
mod generated_guide_tests{
    use super::*;
    #[test]
    fn generated_static_holds_do_not_weaken_independent_motion_admission()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:100_000_000,..Default::default()},&cancel);
        let flat=vec![128u8;4096];let frames=vec![flat;4];
        let (guide,proof)=observe_generated_guide(&frames,24,&mut b)?;
        assert_eq!(guide["tracks"].as_array().unwrap().len(),3);assert_eq!(guide["tracks"][0][0],json!([0.,0.]));
        assert_eq!(proof["intervals"][0]["exactRasterHold"],true);assert_eq!(proof["metricMotionEstablished"],false);
        assert!(observe(&frames,24,false,u16::MAX,&mut b).is_err());
        let changed=vec![vec![16u8;4096],vec![32u8;4096],vec![64u8;4096],vec![128u8;4096]];
        let (unknown,proof)=observe_generated_guide(&changed,24,&mut b)?;assert_eq!(unknown["tracks"][0][0],Value::Null);assert_eq!(proof["intervals"][0]["knownRegions"],0);
        Ok(())
    }
}
