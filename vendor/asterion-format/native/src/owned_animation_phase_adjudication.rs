//! Nonpublishing paired A/B comparison through the actual conventional frame
//! raster path. This observer is independent of latent fitting and does not
//! sign, write, or grant production permission.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::sync::atomic::AtomicBool;

fn extent(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().filter(|n|*n>0).ok_or("E_SHAPE: actual adjudication raster extent")?)?)}
fn real(v:&Value)->Result<f64>{v.as_f64().filter(|n|n.is_finite()).ok_or_else(||"E_NUMERIC: finite owned rendered or original sample required".into())}
fn count(a:usize,z:usize)->Result<usize>{a.checked_mul(z).ok_or_else(||"E_LIMIT: phase A/B actual extent".into())}
fn unit(v:f64)->u8{((v.clamp(-1.,1.)+1.)*127.5).round_ties_even() as u8}
fn rgba(samples:&[Value],channels:usize,planes:usize,area:usize,index:usize,at:usize,reference:bool)->Result<[u8;4]>{
    let mut px=[255;4];
    for ch in 0..channels{
        let n=real(&samples[(ch*planes+index)*area+at])?;
        if reference&&!(-1.0..=1.0).contains(&n){return Err("E_TYPE: actual original packet pixel range".into());}
        px[ch]=unit(n);
    }
    Ok(px)
}
fn rgba_metric(raw:[u8;4])->[f64;4]{
    let a=f64::from(raw[3])/255.;
    // Same visible code domain as conventional retained RGBA, with hidden
    // colors removed instead of rewarding reconstruction of invisible RGB.
    std::array::from_fn(|i|if i==3{a}else{f64::from(raw[i])/255.*a})
}
fn distance(a:[f64;4],z:[f64;4])->f64{a.into_iter().zip(z).map(|(x,y)|(x-y).powi(2)).sum()}
fn difference(a:[f64;4],z:[f64;4])->[f64;4]{std::array::from_fn(|i|a[i]-z[i])}

fn render(values:&[Value],channels:usize,frames:usize,width:usize,height:usize,index:usize,
    hash:&mut Sha256,b:&mut Budget,c:&AtomicBool)->Result<image::RgbaImage>{
    let baseline=b.live_bytes;
    let result=(||->Result<image::RgbaImage>{
        let area=count(width,height)?;
        let bytes=count(area,4)?;
        // Raw RGBA, filtered rows, compressed writer, independent decoder
        // and its own reconstructed raster all overlap conservatively.
        b.reserve(u64::try_from(bytes)?.checked_mul(24).and_then(|n|n.checked_add(1<<20)).ok_or("E_LIMIT: phase frame rendering scratch")?)?;
        let mut raster=Vec::new();raster.try_reserve_exact(bytes)?;
        for pixel in 0..area{
            if pixel%4096==0{b.charge(u64::try_from((area-pixel).min(4096))?.saturating_mul(64),c)?;}
            raster.extend_from_slice(&rgba(values,channels,frames,area,index,pixel,false)?);
        }
        let png=crate::owned_codec::png(&raster,width,height)?;
        for slice in png.chunks(65536){b.charge((slice.len()as u64).saturating_add(16),c)?;hash.update(slice);}
        hash.update((png.len()as u64).to_le_bytes());
        let w=u32::try_from(width)?;let h=u32::try_from(height)?;
        let reopened=crate::owned_video::decode_image(&png,image::ImageFormat::Png,area,area,Some((w,h)),b,c)?;
        if reopened.as_raw()!=&raster{return Err("E_INTEGRITY: independently reopened production pixel buffer differs from actual conventional rendering".into());}
        Ok(reopened)
    })();
    b.live_bytes=baseline;
    if let Ok(frame)=&result{b.reserve(u64::try_from(frame.as_raw().capacity())?.checked_add(256).ok_or("E_LIMIT: actual independent raster residency")?)?;}
    result
}
fn metric_sum(a:&image::RgbaImage,idx:usize)->[f64;4]{
    let raw=a.as_raw();let i=4*idx;
    rgba_metric([raw[i],raw[i+1],raw[i+2],raw[i+3]])
}
pub(crate) fn compare(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let base=b.live_bytes;
    let result=run(program,inputs,b,c);
    b.live_bytes=base;
    if result.is_ok(){b.reserve(16384)?;}result
}
fn run(p:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let sh=p["sourceShape"].as_array().filter(|v|v.len()==5&&v[0]==1).ok_or("E_SHAPE: exact signed production source shape")?;
    let (channels,frames,height,width)=(extent(&sh[1])?,extent(&sh[2])?,extent(&sh[3])?,extent(&sh[4])?);
    if !matches!(channels,3|4)||frames<2{return Err("E_SHAPE: actual rendered evidence needs temporal RGB or RGBA".into());}
    let clock=&inputs["clock"];
    let start=clock["startFrame"].as_u64().ok_or("E_CLOCK: original A/B start frame")?;
    let end=clock["endFrameInclusive"].as_u64().ok_or("E_CLOCK: original A/B last frame")?;
    if clock["actualPacketClock"]!=true||end.checked_sub(start).and_then(|n|n.checked_add(1))!=Some(u64::try_from(frames)?)
        ||!clock["cadence"].is_object(){
        return Err("E_CLOCK: actual original packet record does not cover every compared A/B frame".into());
    }
    let area=count(width,height)?;let size=count(count(area,frames)?,channels)?;
    let input=|key:&str|->Result<&[Value]>{
        let x=&inputs[key];
        if x["shape"]!=p["sourceShape"]{return Err("E_BINDING: original and both production arms need exactly the same raster scale and clocks".into());}
        x["values"].as_array().filter(|values|values.len()==size).map(Vec::as_slice).ok_or_else(||"E_SHAPE: actual rendered phase evidence raster extent".into())
    };
    let (truth,yes,no)=(input("original")?,input("conditioned")?,input("control")?);
    let absolute=real(&p["maximumConditionedRmse"])?;
    let delta_cap=real(&p["maximumConditionedTransitionRmse"])?;
    let strength=real(&p["minimumPixelImprovement"])?;
    let delta_strength=real(&p["minimumTransitionImprovement"])?;
    let activity_floor=real(&p["minimumOriginalTransitionRms"])?;
    let direction_margin=real(&p["minimumDirectionSeparation"])?;
    for v in [absolute,delta_cap,strength,delta_strength,activity_floor,direction_margin]{
        if !(0.<v&&v<=2.){return Err("E_RANGE: phase A/B independent observer limits".into());}
    }
    let mut correct_hash=Sha256::new();let mut wrong_hash=Sha256::new();
    correct_hash.update(b"asterion:phase-adjudication-actual-png-series/1\0");wrong_hash.update(b"asterion:phase-adjudication-actual-png-series/1\0");
    let mut earlier_yes:Option<image::RgbaImage>=None;let mut earlier_no:Option<image::RgbaImage>=None;
    let (mut lossy_yes,mut lossy_no,mut correct_reverse,mut orig_reverse,mut arm_difference)=(0.,0.,0.,0.,0.);
    let (mut delta_yes,mut delta_no,mut activity)=(0.,0.,0.);
    for frame in 0..frames{
        let current_yes=render(yes,channels,frames,width,height,frame,&mut correct_hash,b,c)?;
        let current_no=render(no,channels,frames,width,height,frame,&mut wrong_hash,b,c)?;
        for pixel in 0..area{
            if pixel%4096==0{b.charge(u64::try_from((area-pixel).min(4096))?.saturating_mul(196),c)?;}
            let a=metric_sum(&current_yes,pixel);let z=metric_sum(&current_no,pixel);
            let expected=rgba_metric(rgba(truth,channels,frames,area,frame,pixel,true)?);
            let reversed=rgba_metric(rgba(truth,channels,frames,area,frames-1-frame,pixel,true)?);
            lossy_yes+=distance(a,expected);lossy_no+=distance(z,expected);
            correct_reverse+=distance(a,reversed);orig_reverse+=distance(expected,reversed);arm_difference+=distance(a,z);
            if let (Some(first),Some(second))=(&earlier_yes,&earlier_no){
                let last=rgba_metric(rgba(truth,channels,frames,area,frame-1,pixel,true)?);
                let reference_step=difference(expected,last);
                let aa=difference(a,metric_sum(first,pixel));let zz=difference(z,metric_sum(second,pixel));
                delta_yes+=distance(aa,reference_step);delta_no+=distance(zz,reference_step);
                activity+=distance(reference_step,[0.;4]);
            }
        }
        let memory=|r:&image::RgbaImage|->Result<u64>{Ok(u64::try_from(r.as_raw().capacity())?.checked_add(256).ok_or("E_LIMIT: released adjudication raster")?)};
        let old_y=earlier_yes.replace(current_yes);let old_n=earlier_no.replace(current_no);
        for old in [old_y,old_n].into_iter().flatten(){let held=memory(&old)?;drop(old);b.release(held);}
    }
    let n=count(count(area,frames)?,4)? as f64;
    let dn=count(count(area,frames-1)?,4)? as f64;
    let level_yes=(lossy_yes/n).sqrt();let level_no=(lossy_no/n).sqrt();
    let transition_yes=(delta_yes/dn).sqrt();let transition_no=(delta_no/dn).sqrt();
    let direction_witness=(orig_reverse/n).sqrt();
    let reversed=(correct_reverse/n).sqrt();let activity=(activity/dn).sqrt();
    let arm_difference=(arm_difference/n).sqrt();
    let direction_clear=direction_witness>=direction_margin&&reversed-level_yes>=direction_margin;
    let nontrivial=activity>=activity_floor&&arm_difference>0.;
    let passed=direction_clear&&nontrivial&&level_yes<=absolute&&transition_yes<=delta_cap
        &&level_no-level_yes>=strength&&transition_no-transition_yes>=delta_strength;
    let status=if !nontrivial{"unresolved-original-or-production-phase-variation"}
        else if !direction_clear{"unresolved-frame-direction-or-role-symmetry"}
        else if !passed{"conditioned-production-not-supported"}else{"observed-conditioned-production-advantage"};
    b.reserve(16384)?;
    Ok(json!({"state":status,"passed":passed,"truePhaseError":level_yes,"shuffledPhaseError":level_no,
        "trueTransitionError":transition_yes,"shuffledTransitionError":transition_no,"reverseReferenceError":reversed,
        "originalDirectionWitness":direction_witness,"originalTransitionActivity":activity,"armPixelDifference":arm_difference,
        "conditionedRasterDigest":format!("{:x}",correct_hash.finalize()),"controlRasterDigest":format!("{:x}",wrong_hash.finalize()),
        "framesIndependentlyReopenedPerArm":frames,"sameExtentAndPixelClock":true,
        "metricScope":"premultiplied-visible-RGBA8-code-values-level-and-adjacent-frame-differences",
        "continuousTrajectoryOrCreativeQualityQualified":false}))
}

#[cfg(test)]
mod tests{
    use super::*;
    fn tensor(first:[f64;4])->Value{
        let mut values=first.to_vec();values.extend_from_slice(&[-1.;8]);
        json!({"shape":[1,3,4,1,1],"values":values})
    }
    fn observe(reference:[f64;4],yes:[f64;4],no:[f64;4])->Result<Value>{
        let shape=json!([1,3,4,1,1]);
        let clock=json!({"startFrame":2,"endFrameInclusive":5,"actualPacketClock":true,
            "cadence":{"numerator":1,"denominator":30}});
        compare(&json!({"sourceShape":shape,"maximumConditionedRmse":0.08,"maximumConditionedTransitionRmse":0.08,
            "minimumPixelImprovement":0.03,"minimumTransitionImprovement":0.03,
            "minimumOriginalTransitionRms":0.04,"minimumDirectionSeparation":0.03}),
            &json!({"original":tensor(reference),"conditioned":tensor(yes),"control":tensor(no),"clock":clock}),
            &mut Budget::new(1<<24,1<<25),&AtomicBool::new(false))
    }
    #[test]
    fn actual_reopened_pictures_and_temporal_response_distinguish_the_frozen_arms()->Result<()>{
        let original=[-1.,-0.1,1.,0.4];let shifted=[-0.1,1.,0.4,-1.];
        let good=observe(original,original,shifted)?;
        assert_eq!(good["state"],"observed-conditioned-production-advantage");
        assert_eq!(good["framesIndependentlyReopenedPerArm"],4);
        assert_ne!(good["conditionedRasterDigest"],good["controlRasterDigest"]);
        assert_eq!(good["truePhaseError"],0.);
        assert_eq!(good["trueTransitionError"],0.);
        let mistaken=observe(original,shifted,original)?;
        assert_eq!(mistaken["passed"],false);
        assert_ne!(mistaken["truePhaseError"],0.);
        Ok(())
    }
    #[test]
    fn a_moving_but_symmetric_reference_does_not_prove_phase_direction()->Result<()>{
        let pal=[-1.,1.,1.,-1.];
        let measured=observe(pal,pal,[1.,1.,-1.,-1.])?;
        assert_eq!(measured["state"],"unresolved-frame-direction-or-role-symmetry");
        assert_eq!(measured["passed"],false);
        assert_eq!(measured["originalDirectionWitness"],0.);
        let stationary=observe([-0.5;4],pal,[1.,1.,-1.,-1.])?;
        assert_eq!(stationary["state"],"unresolved-original-or-production-phase-variation");
        Ok(())
    }
}
