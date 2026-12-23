//! Bounded E04 learned frame-window commit, using the authenticated task spool.
use crate::{operative::{tasks::TaskReadBinding,Budget},Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
#[path="owned_animation_feature_track.rs"]mod feature_track;
pub(crate) use feature_track::OriginalMotionTexture;
#[path="owned_animation_temporal_flow.rs"]
mod temporal_flow;
#[path="owned_animation_reappearance.rs"]mod reappearance;
#[path="owned_animation_material_continuity.rs"]mod material_continuity;
#[path="owned_animation_learned_layers.rs"]mod learned_layers;

fn count(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: exact animation window count")?)?)}
fn finite(v:&Value)->Result<f64>{v.as_f64().filter(|n|n.is_finite()).ok_or_else(||"E_TYPE: actual finite animation window sample".into())}
fn product(axes:&[usize])->Result<usize>{
    axes.iter().try_fold(1usize,|left,&right|left.checked_mul(right).ok_or_else(||"E_LIMIT: animation window extent".into()))
}
fn encoded_sample(value:f64)->u8{
    let scaled=(value.clamp(-1.,1.)+1.)*127.5;
    let floor=scaled.floor();let rest=scaled-floor;
    (if rest>0.5||rest==0.5&&(floor as u32)%2==1{floor+1.}else{floor})as u8
}
fn validate_overlap(proposal:&[Value],previous:&[Value],channels:usize,frames:usize,overlap:usize,plane:usize,b:&mut Budget<'_>)->Result<(f64,f64)>{
    let mut total=0.;let mut max=0f64;let mut evaluated=0usize;
    for ch in 0..channels{
        let start=ch*frames*plane;let end=start+overlap*plane;
        for (index,(current,prior)) in proposal[start..end].iter().zip(&previous[ch*overlap*plane..(ch+1)*overlap*plane]).enumerate(){
            if index%4096==0{b.charge(u64::try_from((end-start-index).min(4096))?*12,0)?;}
            let delta=(finite(current)?-finite(prior)?).abs();
            total+=delta*delta;max=max.max(delta);evaluated+=1;
        }
    }
    let rms=(total/(evaluated as f64)).sqrt();
    if !rms.is_finite()||!max.is_finite(){return Err("E_TYPE: actual finite temporal overlap verification".into());}
    Ok((rms,max))
}

fn observe_overlap_transitions(proposal:&[Value],prior:&[Value],channels:usize,frames:usize,overlap:usize,plane:usize,
    first_frame:i64,limits:[f64;2],b:&mut Budget<'_>)->Result<Value>{
    if overlap<2||overlap>frames||plane==0||channels==0||
        prior.len()!=product(&[channels,overlap,plane])?||proposal.len()!=product(&[channels,frames,plane])?
        ||limits.iter().any(|v|!v.is_finite()||!(0. ..=4.).contains(v)){
        return Err("E_SCOPE: actual adjacent shared frame comparisons need an enrolled source clock and error bounds".into());
    }
    let mut worst_rms=0f64;let mut largest=0f64;let mut witness=first_frame;
    let total=product(&[channels,plane])?;
    for t in 0..overlap-1{
        let mut square=0f64;
        for ch in 0..channels{
            let base_new=(ch*frames+t)*plane;
            let base_old=(ch*overlap+t)*plane;
            for pixel in 0..plane{
                if pixel%1024==0{b.charge(u64::try_from((plane-pixel).min(1024))?*32,0)?;}
                let newer=finite(&proposal[base_new+plane+pixel])?-finite(&proposal[base_new+pixel])?;
                let older=finite(&prior[base_old+plane+pixel])?-finite(&prior[base_old+pixel])?;
                let residual=(newer-older).abs();
                if residual>largest{
                    largest=residual;witness=first_frame.checked_add(i64::try_from(t)?).ok_or("E_LIMIT: original overlap transition address")?;
                }
                square+=residual*residual;
            }
        }
        let rms=(square/(total as f64)).sqrt();
        if !rms.is_finite()||rms>limits[0]||largest>limits[1]{
            return Err("E_UNACCEPTED: actual shared-window frame transitions disagree beyond the acquired motion bounds".into());
        }
        worst_rms=worst_rms.max(rms);
    }
    Ok(json!({"schema":"asterion.native-overlap-transition-observation/1","actualComparedAdjacentFramePairs":overlap-1,
        "firstSharedFrame":first_frame,"maximumPerTransitionRms":worst_rms,"maximumAbsolute":largest,
        "maximumAbsoluteTransitionStartsAtFrame":witness,"signedRmsAndAbsoluteLimits":limits,
        "basis":"actual native per-pixel frame increments on common source samples; no interpolated velocity claim"}))
}

// Phase bands remain actual unquantized samples from the same NCTHW proposal
// that the authenticated window stage emits. Select contiguous channel
// blocks once; the symbolic VM must not clone the full decoder tensor for
// every scalar in a potentially large band.
pub(crate) fn phase_bands(program:&Value,inputs:&Value,b:&mut Budget<'_>)->Result<Value>{
    b.charge(1,0)?;
    if program["schema"]!="asterion.codec/1"||program["layout"]!="animation-phase-bands"{
        return Err("E_TYPE: actual task-scoped planar phase-band operator".into());
    }
    let request=&inputs["request"];let media=&request["media"];
    let channels=count(&program["channels"])?;let frames=count(&program["windowFrames"])?;
    let height=count(&program["height"])?;let width=count(&program["width"])?;let probe=count(&program["probeFrames"])?;
    let start=count(&request["start"])?;
    if !matches!(channels,1|3|4)||width==0||height==0||probe==0||
        media["shape"]!=json!([1,channels,frames,height,width])||
        start.checked_add(probe).is_none_or(|end|end>frames){
        return Err("E_TYPE: actual planar phase-band clock, shape and channel admission".into());
    }
    let plane=product(&[height,width])?;let samples=product(&[channels,probe,plane])?;
    let full=product(&[channels,frames,plane])?;
    let values=media["values"].as_array().filter(|v|v.len()==full).ok_or("E_TYPE: complete actual decoded phase raster")?;
    match request["action"].as_str(){
        Some("extract")=>{
            let amount=u64::try_from(samples)?.checked_mul(64).and_then(|n|n.checked_add(8192))
                .ok_or("E_LIMIT: actual phase-band retained extent")?;
            if amount>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: actual retained phase-band workspace".into());}
            let mut retained=Vec::new();retained.try_reserve_exact(samples)?;
            for channel in 0..channels{
                let offset=(channel*frames+start)*plane;
                for block in values[offset..offset+probe*plane].chunks(4096){
                    b.charge(u64::try_from(block.len())?.checked_mul(8).ok_or("E_LIMIT: phase-band projection work")?,0)?;
                    for value in block{finite(value)?;retained.push(value.clone());}
                }
            }
            let mut output=json!({"band":null,"preTerminal":null,"postTerminal":null});
            output["band"]=Value::Array(retained);Ok(output)
        },
        Some("compare-cut")=>{
            if b.limits.memory_bytes<8192{return Err("E_RESOURCE_EXHAUSTED: actual compact phase-cut comparison receipt".into());}
            let maximum_rms=finite(&program["maximumOverlapRms"])?;let maximum_sample=finite(&program["maximumOverlapAbsolute"])?;
            if !(0. ..=2.).contains(&maximum_rms)||!(0. ..=2.).contains(&maximum_sample){
                return Err("E_TYPE: actual calibrated native phase-cut numerical limits".into());
            }
            let previous=start.checked_sub(probe).ok_or("E_SCOPE: separately decoded native pre-terminal band")?;
            let compare=|reference:&Value,first:usize,b:&mut Budget<'_>|->Result<Value>{
                let prior=reference.as_array().filter(|v|v.len()==samples).ok_or("E_TYPE: full retained actual cut band")?;
                let mut squared=0.0;let mut max=0.0f64;
                for channel in 0..channels{
                    let original=channel*probe*plane;let decoded=(channel*frames+first)*plane;
                    for (i,(a,z)) in prior[original..original+probe*plane].iter().zip(&values[decoded..decoded+probe*plane]).enumerate(){
                        if i%4096==0{b.charge(u64::try_from((probe*plane-i).min(4096))?.checked_mul(16)
                            .ok_or("E_LIMIT: actual phase-cut comparison work")?,0)?;}
                        let error=(finite(a)?-finite(z)?).abs();squared+=error*error;max=max.max(error);
                    }
                }
                let rms=(squared/samples as f64).sqrt();
                if !rms.is_finite()||!max.is_finite(){return Err("E_NUMERIC: finite actual phase-cut difference".into());}
                Ok(json!({"sampleCount":samples,"rms":rms,"maximum":max,
                    "passed":rms<=maximum_rms&&max<=maximum_sample}))
            };
            let mut post=compare(&request["entry"],start,b)?;
            if let Some(policy)=program.get("committedFeatureTracking"){
                let period=count(&program["featureTrackingPeriodFrames"])?;
                let proof=feature_track::observe_phase_cut(policy,values,&request["featureCut"],
                    [channels,frames,width,height],start,period,b)?;
                post["passed"]=json!(post["passed"]==true&&proof["passed"]==true);
                post["sampledFeatureCut"]=proof;
            }
            Ok(json!({"band":null,"preTerminal":compare(&request["exit"],previous,b)?,"postTerminal":post}))
        },
        _=>Err("E_TYPE: supported actual phase-band observation action".into()),
    }
}

struct Latent<'a>{shape:[usize;5],values:&'a[Value],origin_frame:i64,factor:usize}
fn owned_latent<'a>(program:&Value,media:&'a Value,origin_frame:i64,frames:usize,b:&mut Budget<'_>)->Result<Option<Latent<'a>>>{
    let Some(expected)=program.get("latentShape")else{
        if !media["latent"].is_null(){return Err("E_TYPE: construction latent requires the enrolled codec shape".into());}
        return Ok(None);
    };
    let accepted=expected.as_array().filter(|v|v.len()==5).ok_or("E_TYPE: actual enrolled temporal latent shape")?;
    let actual=&media["latent"];
    let mut shape=[0usize;5];
    for(i,v)in accepted.iter().enumerate(){shape[i]=count(v)?;}
    let factor=count(&program["codecFactor"])?;
    if shape[0]!=1||factor==0||shape[2].checked_mul(factor)!=Some(frames)||origin_frame%i64::try_from(factor)?!=0||
        actual["shape"]!=*expected{
        return Err("E_SCOPE: actual global temporal latent clock and owned model shape differ".into());
    }
    let extent=product(&shape)?;
    let values=actual["values"].as_array().filter(|values|values.len()==extent).ok_or("E_TYPE: complete unquantized model latent")?;
    for block in values.chunks(4096){
        b.charge(u64::try_from(block.len())?.checked_mul(4).ok_or("E_LIMIT: temporal latent validation work")?,0)?;
        for value in block{finite(value)?;}
    }
    Ok(Some(Latent{shape,values,origin_frame,factor}))
}

/// Admit the no-latent route only for an exact independently retained
/// original-layer suite in this file's own operation and a complete
/// per-frame raster receipt. Learned-probe and phase programs never take
/// this route; their empirical checks still execute under their own grant.
fn original_recomposition<'a>(program:&Value,media:&'a Value,origin:i64,real:usize,b:&mut Budget<'_>)->Result<Option<&'a Value>>{
    let replay=&media["originalRecomposition"];
    let receipts=&media["originalRecompositionFrames"];
    if replay.is_null(){
        if !receipts.is_null(){return Err("E_BINDING: original-plane evidence without corresponding signed operation".into());}
        return Ok(None);
    }
    if origin<0||real==0||program["cyclicFirstWindow"]==true||program.get("learnedLayerCompletion").is_some()
        ||!media["latent"].is_null()||replay["schema"]!="asterion.e04-original-layer-recomposition/1"{
        return Err("E_BINDING: actual original-only replay cannot claim a generated latent, phase, or learned probes".into());
    }
    let signed=program["authorizedOriginalRecompositions"].as_array().filter(|v|!v.is_empty()&&v.len()<=64)
        .ok_or("E_BINDING: original layer replay not authorized by the enrolled operation")?;
    let planes=replay["planes"].as_array().filter(|v|!v.is_empty())
        .ok_or("E_BINDING: actual original source planes required for replay without latent")?;
    b.charge(u64::try_from(signed.len())?.checked_mul(u64::try_from(planes.len())?).and_then(|v|v.checked_mul(96))
        .ok_or("E_LIMIT: exact enrolled replay roster")?,0)?;
    if signed.iter().filter(|basis|*basis==replay).count()!=1{
        return Err("E_BINDING: exact source, compositing authority and constituent source plane pins".into());
    }
    let rows=receipts.as_array().filter(|rows|rows.len()==real).ok_or("E_EVIDENCE: exact complete original-only rendered frame roster")?;
    let first=usize::try_from(origin)?;
    for (local,row) in rows.iter().enumerate(){
        let checked=usize::try_from(row["frame"].as_u64().ok_or("E_EVIDENCE: exact original-only frame index")?)?;
        let listed=row["independentlyObservedOriginalRenderPlanes"].as_array().filter(|r|r.len()==planes.len())
            .ok_or("E_EVIDENCE: actual renderer original-only plane custody")?;
        b.charge(u64::try_from(product(&[planes.len(),planes.len(),96])?)?,0)?;
        if first.checked_add(local)!=Some(checked)||row["schema"]!="asterion.native-artwork-frame-provenance/1"
            ||row["completeOriginalLayerDomain"]!=true||row["inferredPixels"].as_u64()!=Some(0)
            ||row["protectedConflicts"].as_u64()!=Some(0)||!planes.iter().all(|plane|listed.iter().filter(|value|*value==plane).count()==1){
            return Err("E_EVIDENCE: original-only output needs its full authorized original layer domain and zero inferred samples".into());
        }
    }
    Ok(Some(replay))
}

fn sample_hash(width:usize,height:usize,channels:usize,offset:usize,append:usize)->Result<Sha256>{
    let mut digest=Sha256::new();
    digest.update(b"asterion:planar-window-samples:b64:v1\0");
    for extent in [width,height,channels,offset,append]{digest.update(u64::try_from(extent)?.to_le_bytes());}
    Ok(digest)
}

const SAMPLE_BLOCK:usize=4096;
fn sample_block_hash(channel:usize,frame:usize,first:usize,samples:usize)->Result<Sha256>{
    let mut digest=Sha256::new();
    digest.update(b"asterion:planar-window-sample-block:b64:v1\0");
    for extent in [channel,frame,first,samples]{digest.update(u64::try_from(extent)?.to_le_bytes());}
    Ok(digest)
}

// Do not substitute codec padding or a candidate latent for an observed
// source frame. Entries beyond the last real sample remain null until the
// uncommitted candidate's own private padding is selected.
fn reopen_prior_blocks(blocks:&Value,channels:usize,frames:usize,width:usize,height:usize,
    origin:usize,total:usize,b:&mut Budget<'_>)->Result<Vec<Value>>{
    let plane=product(&[width,height])?;
    if origin>=total{return Err("E_SCOPE: signed native raster origin outside source playback".into());}
    let real_frames=frames.min(total-origin);
    let extent=product(&[channels,frames,plane])?;
    let expected=product(&[channels,real_frames,plane.div_ceil(SAMPLE_BLOCK)])?;
    let windows=blocks.as_array().filter(|v|!v.is_empty()&&v.len()<=real_frames).ok_or("E_TYPE: actual signed native sample groups")?;
    let mut prior=Vec::new();prior.try_reserve_exact(extent)?;prior.resize(extent,Value::Null);
    let mut checked=0usize;
    for window in windows{
        b.charge(1,0)?;
        let rows=window.as_array().filter(|r|!r.is_empty()&&r.len()<=expected).ok_or("E_TYPE: actual signed native sample block list")?;
        for block in rows{
            b.charge(1,0)?;
            checked=checked.checked_add(1).filter(|n|*n<=expected).ok_or("E_INTEGRITY: extra signed native sample blocks")?;
            let channel=count(&block["channel"])?;let frame=count(&block["frame"])?;let first=count(&block["firstPixel"])?;
            let local=frame.checked_sub(origin).filter(|n|*n<real_frames).ok_or("E_SCOPE: native replay block outside actual output and overlap")?;
            if channel>=channels||first>=plane||first%SAMPLE_BLOCK!=0{return Err("E_SCOPE: source sample block outside exact canvas channel/pixel incidence".into());}
            let count=(plane-first).min(SAMPLE_BLOCK);
            let values=block["values"].as_array().filter(|v|v.len()==count).ok_or("E_TYPE: exact native source sample block size")?;
            let at=(channel*frames+local)*plane+first;
            let mut proof=sample_block_hash(channel,frame,first,count)?;
            b.charge(u64::try_from(count)?.checked_mul(24).ok_or("E_LIMIT: exact native sample block work")?,0)?;
            for(index,sample)in values.iter().enumerate(){
                if !prior[at+index].is_null(){return Err("E_INTEGRITY: duplicate actual native sample incidence".into());}
                proof.update(finite(sample)?.to_bits().to_le_bytes());prior[at+index]=sample.clone();
            }
            if block["digest"].as_str()!=Some(format!("{:x}",proof.finalize()).as_str()){
                return Err("E_INTEGRITY: signed native sample block has different binary64 content".into());
            }
        }
    }
    if checked!=expected{return Err("E_INTEGRITY: incomplete exact prior native sample or overlap coverage".into());}
    Ok(prior)
}

fn old_samples<'a>(correction:&'a Value,exact:Option<&'a[Value]>,channels:usize,frames:usize,width:usize,height:usize,
    count:usize)->Result<&'a[Value]>{
    if let Some(samples)=exact{
        if correction["mode"]!="standalone-appearance-splice"||samples.len()!=count||!correction["priorProposal"].is_null(){
            return Err("E_TYPE: one authentic native sample replay authority".into());
        }
        return Ok(samples);
    }
    let previous=&correction["priorProposal"];
    if previous["shape"]!=json!([1,channels,frames,height,width]){
        return Err("E_TYPE: exact earlier native planar tensor extent".into());
    }
    Ok(previous["values"].as_array().filter(|v|v.len()==count).ok_or("E_TYPE: complete earlier native planar samples")?)
}

// A standalone appearance correction may combine the newly generated
// proposal with an exact reopened predecessor before retention. Motion-bound
// windows use the observer only, so no renderer-backed claim is spliced.
fn compose_appearance(input:&Value,proposal:&[Value],exact:Option<&[Value]>,channels:usize,frames:usize,width:usize,height:usize,
    origin:usize,total:usize,b:&mut Budget<'_>)->Result<Option<Vec<Value>>>{
    let correction=&input["correction"];
    if correction["mode"]!="standalone-appearance-splice"{return Ok(None);}
    let old=old_samples(correction,exact,channels,frames,width,height,proposal.len())?;
    let plane=product(&[width,height])?;
    if correction["region"]["shape"]!=json!([height,width]){
        return Err("E_TYPE: exact standalone native correction raster extent".into());
    }
    let region=correction["region"]["values"].as_array().filter(|v|v.len()==plane).ok_or("E_TYPE: complete standalone correction mask")?;
    let permitted=correction["editable"].as_array().filter(|v|v.len()==plane).ok_or("E_TYPE: complete standalone correction permissions")?;
    let first=count(&correction["firstFrame"])?;let last=count(&correction["lastFrameExclusive"])?;
    if first>=last||last>total{return Err("E_SCOPE: exact standalone native correction time domain".into());}
    let mut output=Vec::new();output.try_reserve_exact(proposal.len())?;
    for (index,(prior,candidate)) in old.iter().zip(proposal).enumerate(){
        if index%4096==0{b.charge(u64::try_from((proposal.len()-index).min(4096))?*16,0)?;}
        let pixel=index%plane;let local=(index/plane)%frames;
        let time=origin.checked_add(local).ok_or("E_LIMIT: standalone appearance clock")?;
        let active=region[pixel].as_bool().ok_or("E_TYPE: boolean standalone correction selection")?;
        let editable=permitted[pixel].as_bool().ok_or("E_TYPE: boolean standalone correction permission")?;
        let selected=if time>=total||time>=first&&time<last&&active&&editable{candidate}else{prior};
        finite(selected)?;
        output.push(selected.clone());
    }
    Ok(Some(output))
}

// Verify the actual earlier rendered values against their revision-pinned
// digest, then compare every exact appended sample. Leading overlap is not
// republished and has its separate continuous window-boundary observation.
fn verify_correction(input:&Value,proposal:&[Value],exact:Option<&[Value]>,channels:usize,frames:usize,width:usize,height:usize,
    offset:usize,skip:usize,append:usize,b:&mut Budget<'_>)->Result<Value>{
    let correction=&input["correction"];
    if correction.is_null(){return Ok(Value::Null);}
    let old=old_samples(correction,exact,channels,frames,width,height,proposal.len())?;
    let plane=product(&[width,height])?;
    let region=&correction["region"];
    if region["shape"]!=json!([height,width]){return Err("E_TYPE: exact planar correction pixel domain".into());}
    let region=region["values"].as_array().filter(|v|v.len()==plane).ok_or("E_TYPE: complete correction region")?;
    let editable=correction["editable"].as_array().filter(|v|v.len()==plane).ok_or("E_TYPE: complete correction permissions")?;
    let first=count(&correction["firstFrame"])?;let last=count(&correction["lastFrameExclusive"])?;
    if first>=last||last>count(&input["totalFrames"])?||count(&correction["windowFirstFrame"])?!=offset
        ||count(&correction["windowFrameCount"])?!=append{
        return Err("E_SCOPE: exact correction time and native parent window extent".into());
    }
    let mut evidence=sample_hash(width,height,channels,offset,append)?;
    let mut changed=0usize;
    let mut protected_change=false;
    for ch in 0..channels{for local in 0..append{
        let absolute=offset+local;
        let inside=absolute>=first&&absolute<last;
        let start=(ch*frames+skip+local)*plane;
        for px in 0..plane{
            if px%4096==0{b.charge(u64::try_from((plane-px).min(4096))?*32,0)?;}
            let permitted=editable[px].as_bool().ok_or("E_TYPE: boolean correction permission")?;
            let active=region[px].as_bool().ok_or("E_TYPE: boolean correction region")?;
            let earlier=finite(&old[start+px])?.to_bits();
            let current=finite(&proposal[start+px])?.to_bits();
            evidence.update(earlier.to_le_bytes());
            if earlier!=current{
                if !inside||!permitted||!active{protected_change=true;}
                changed=changed.checked_add(1).ok_or("E_LIMIT: actual planar correction sample count")?;
            }
        }
    }}
    let digest=format!("{:x}",evidence.finalize());
    if correction["priorSampleDigest"].as_str()!=Some(digest.as_str()){
        return Err("E_INTEGRITY: reconstructed samples do not reproduce the signed prior native window".into());
    }
    if protected_change{return Err("E_SCOPE: correction alters protected or out-of-scope native samples".into());}
    Ok(json!({"priorSampleDigest":digest,"changedSignedUnitSamples":changed,"firstFrame":offset,
        "frameCount":append,"offScopeNativeSamples":"exact-binary64-match",
        "priorMode":if exact.is_some(){"signed-native-sample-blocks-with-exact-overlap"}
            else if !input["originalRecomposition"].is_null(){"signed-original-planes-and-prior-motion-recomposition"}
            else{"prior-latent-rerender"}}))
}

fn retain_native_samples(proposal:&[Value],channels:usize,frames:usize,width:usize,height:usize,
    offset:usize,skip:usize,append:usize,latent:Option<&Latent<'_>>,original:Option<&Value>,defer_projection:bool,
    binding:&TaskReadBinding,namespace:&str,revision:&str,b:&mut Budget<'_>)->Result<Value>{
    use std::io::Write;
    let plane=product(&[width,height])?;
    let mut buffer=Vec::new();buffer.try_reserve_exact(65536+256)?;
    let mut writer=binding.output_writer(namespace,revision,b)?;
    write!(&mut buffer,"{{\"schema\":\"asterion.native-animation-window-state/1\",\"firstFrame\":{offset},\"shape\":[1,{channels},{append},{height},{width}],\"values\":[")?;
    let samples_start=u64::try_from(buffer.len())?;
    let mut previous=false;
    let mut flushed=0u64;
    let mut evidence=sample_hash(width,height,channels,offset,append)?;
    let block_count=product(&[channels,append,plane.div_ceil(SAMPLE_BLOCK)])?;
    let mut blocks=Vec::new();blocks.try_reserve_exact(block_count)?;
    for channel in 0..channels{for local in 0..append{
        let at=(channel*frames+skip+local)*plane;let frame=offset+local;
        for (index,batch) in proposal[at..at+plane].chunks(SAMPLE_BLOCK).enumerate(){
            let first=index*SAMPLE_BLOCK;
            if previous{buffer.push(b',');}else{previous=true;}
            let start=flushed.checked_add(u64::try_from(buffer.len())?).ok_or("E_LIMIT: native sample block start")?;
            let mut block_hash=sample_block_hash(channel,frame,first,batch.len())?;
            b.charge(u64::try_from(batch.len())?*24,0)?;
            for (i,value) in batch.iter().enumerate(){
                if i!=0{buffer.push(b',');}
                let bits=finite(value)?.to_bits().to_le_bytes();
                evidence.update(bits);block_hash.update(bits);
                serde_json::to_writer(&mut buffer,value)?;
                if buffer.len()>=65536{
                    writer.write(&buffer,b)?;
                    flushed=flushed.checked_add(u64::try_from(buffer.len())?).ok_or("E_LIMIT: native window byte address")?;
                    buffer.clear();
                }
            }
            let end=flushed.checked_add(u64::try_from(buffer.len())?).ok_or("E_LIMIT: native sample block end")?;
            blocks.push(json!({"channel":channel,"frame":frame,"firstPixel":first,"count":batch.len(),
                "start":start,"end":end,"digest":format!("{:x}",block_hash.finalize())}));
        }
    }}
    let samples_end=flushed.checked_add(u64::try_from(buffer.len())?).ok_or("E_LIMIT: native sample array byte end")?;
    buffer.push(b']');
    let mut latent_range=None;
    if let Some(latent)=latent{
        let [one,channels,time,height,width]=latent.shape;
        let origin=latent.origin_frame;
        let factor=latent.factor;
        buffer.extend_from_slice(b",\"productionLatent\":");
        writer.write(&buffer,b)?;
        flushed=flushed.checked_add(u64::try_from(buffer.len())?).ok_or("E_LIMIT: native latent byte start")?;
        buffer.clear();
        let start=flushed;
        write!(&mut buffer,"{{\"schema\":\"asterion.animation-window-latent/1\",\"originFrame\":{origin},\"codecFactor\":{factor},\"shape\":[{one},{channels},{time},{height},{width}],\"values\":[")?;
        for (i,batch) in latent.values.chunks(4096).enumerate(){
            b.charge(u64::try_from(batch.len())?.checked_mul(24).ok_or("E_LIMIT: temporal latent serialization work")?,0)?;
            for(j,value)in batch.iter().enumerate(){
                if i!=0||j!=0{buffer.push(b',');}
                serde_json::to_writer(&mut buffer,value)?;
                if buffer.len()>=65536{
                    writer.write(&buffer,b)?;
                    flushed=flushed.checked_add(u64::try_from(buffer.len())?).ok_or("E_LIMIT: native latent byte address")?;
                    buffer.clear();
                }
            }
        }
        buffer.extend_from_slice(b"]}");
        let end=flushed.checked_add(u64::try_from(buffer.len())?).ok_or("E_LIMIT: native latent byte end")?;
        latent_range=Some([start,end]);
    }
    if let Some(replay)=original{
        buffer.extend_from_slice(b",\"originalRecomposition\":");
        serde_json::to_writer(&mut buffer,replay)?;
    }
    // Keep an index range in this same signed resource, rather than copying
    // a whole clip's locator table into each continuation checkpoint.
    buffer.extend_from_slice(b",\"sampleIndex\":");
    writer.write(&buffer,b)?;
    buffer.clear();
    let index_start=writer.written_extent();
    let blocks_per_frame=plane.div_ceil(SAMPLE_BLOCK);
    // Sample index stays physically identical. The compact working locator
    // records one row span per frame/channel, not one row per sample block.
    let mut projection=Vec::new();
    if defer_projection{projection.try_reserve_exact(append)?;projection.resize(append,[[0u64;2];4]);}
    write!(&mut buffer,"{{\"schema\":\"asterion.animation-native-sample-index/1\",\"width\":{width},\"height\":{height},\"channels\":{channels},\"firstFrame\":{offset},\"frameCount\":{append},\"blockSize\":{SAMPLE_BLOCK},\"blocks\":[")?;
    for (i,row) in blocks.iter().enumerate(){
        b.charge(64,0)?;
        if i!=0{buffer.push(b',');}
        let frame=i/blocks_per_frame;
        if defer_projection&&i%blocks_per_frame==0{
            projection[frame%append][frame/append][0]=writer.written_extent().checked_add(u64::try_from(buffer.len())?)
                .ok_or("E_LIMIT: retained frame index span start")?;
        }
        serde_json::to_writer(&mut buffer,row)?;
        if defer_projection&&i%blocks_per_frame+1==blocks_per_frame{
            projection[frame%append][frame/append][1]=writer.written_extent().checked_add(u64::try_from(buffer.len())?)
                .ok_or("E_LIMIT: retained frame index span end")?;
        }
        if buffer.len()>=65536{writer.write(&buffer,b)?;buffer.clear();}
    }
    buffer.extend_from_slice(b"]}");
    let index_end=writer.written_extent().checked_add(u64::try_from(buffer.len())?).ok_or("E_LIMIT: native sample index byte end")?;
    buffer.push(b'}');
    writer.write(&buffer,b)?;
    let reference=writer.finish(b)?;
    Ok(json!({"firstFrame":offset,"frameCount":append,"bytes":reference,"sha256":reference["sha256"],
       "mime":"application/json","role":"native-animation-window","sampleDigest":format!("{:x}",evidence.finalize()),
       "sampleClock":{"byteRange":[index_start,index_end],"blockCount":block_count,"blockSize":SAMPLE_BLOCK,"samplesStart":samples_start,"samplesEnd":samples_end},
       "frameProjection":if defer_projection{json!(projection)}else{Value::Null},
       "originalRecomposition":original,
       "latentClock":latent.map(|state|json!({"originFrame":state.origin_frame,"codecFactor":state.factor,
            "shape":state.shape,"nativeLatentRetained":true,"byteRange":latent_range}))}))
}

fn checked_frame_delay(clock:&Value)->Result<crate::owned_mechanics::interval::Range>{
    use crate::{operative::contracts::Rational,owned_mechanics::interval::rational_clock_key};
    let n=clock["numerator"].as_i64().ok_or("E_CLOCK: signed exact committed animation frame delay")?;
    let d=clock["denominator"].as_u64().ok_or("E_CLOCK: actual exact committed animation frame divider")?;
    let exact=Rational::new(n,d)?;
    if exact.numerator!=n||exact.denominator!=d||n<=0{return Err("E_CLOCK: positive reduced exact animation frame delay".into());}
    let duration=rational_clock_key(exact);
    if !duration.defined||duration.low<=0.{return Err("E_CLOCK: independently enclosed positive native frame delay".into());}
    Ok(duration)
}

// Separate boundary check: overlapping predictions can match perfectly
// while the first published new frame jumps. Compare the original
// committed two samples and the real new sample, not regenerated history.
fn observe_committed_join(proposal:&[Value],prior:&[Value],shape:[usize;4],offset:usize,
    clock:&Value,limits:[f64;2],b:&mut Budget<'_>)->Result<Value>{
    use crate::owned_mechanics::interval::Range;
    let [channels,frames,overlap,plane]=shape;
    if offset<2||overlap<2||overlap>=frames||channels==0||plane==0||
        proposal.len()!=product(&[channels,frames,plane])?||prior.len()!=product(&[channels,overlap,plane])?
        ||limits.iter().any(|v|!v.is_finite()||*v<=0.){
        return Err("E_SCOPE: full calibrated exact native animation join domain".into());
    }
    let duration=checked_frame_delay(clock)?;
    let mut sum=Range::exact(0.);let mut absolute=0f64;
    for ch in 0..channels{
        let new=(ch*frames+overlap)*plane;
        let previous=(ch*overlap+overlap-1)*plane;
        for i in 0..plane{
            if i%1024==0{
                b.charge(u64::try_from((plane-i).min(1024))?.checked_mul(104).ok_or("E_LIMIT: actual committed raster rate comparison")?,0)?;
            }
            let old=Range::exact(finite(&prior[previous+i-plane])?);
            let last=Range::exact(finite(&prior[previous+i])?);
            let next=Range::exact(finite(&proposal[new+i])?);
            let change=next.sub(last).sub(last.sub(old)).div(duration);
            if !change.defined{return Err("E_EVIDENCE: finite independently bounded actual native join interval".into());}
            absolute=absolute.max(change.low.abs().max(change.high.abs()));
            sum=sum.add(change.square());
        }
    }
    let mean=sum.div(Range::exact(product(&[channels,plane])? as f64));
    if !mean.defined||!mean.high.is_finite()||absolute>limits[1]{
        return Err("E_UNACCEPTED: first new native animation frame exceeds its signed committed rate-change bound".into());
    }
    let target=mean.high.max(0.);
    let mut rms=libm::sqrt(target);
    if rms!=0.{
        // Upward, independently enclosed square root of the retained
        // per-sample sum, without treating a rounded RMS as evidence.
        let mut proved=false;
        for _ in 0..8{
            if Range::exact(rms).square().low>=target{proved=true;break;}
            rms=f64::from_bits(rms.to_bits()+1);
        }
        if !proved{return Err("E_NUMERIC: independently enclosed native join RMS".into());}
    }
    if rms>limits[0]{return Err("E_UNACCEPTED: actual committed native animation join rate change exceeds calibrated RMS".into());}
    Ok(json!({"schema":"asterion.native-committed-raster-join-observation/1","globalFrames":[offset-2,offset-1,offset],
        "exactFrameDelay":clock,"maximumRateChangeRmsUpper":rms,"maximumAbsoluteRateChangeUpper":absolute,
        "units":"signed-raster-units-per-second","signedBounds":limits,"usesPreviouslyCommittedRasterSamples":true}))
}

/// Every newly committed triple on the actual global clock. Samples before
/// the frontier come exclusively from authenticated committed history;
/// generated overlap and artificial phase preroll are never substituted.
fn observe_committed_sequence(proposal:&[Value],prior:Option<&[Value]>,shape:[usize;4],clock:[usize;3],
    delay:&Value,limits:[f64;2],b:&mut Budget<'_>)->Result<Value>{
    use crate::owned_mechanics::interval::Range;
    let [channels,frames,overlap,plane]=shape;let [offset,skip,append]=clock;
    if overlap<2||skip>overlap||append==0||skip.checked_add(append).is_none_or(|v|v>frames)||plane==0||channels==0
        ||proposal.len()!=product(&[channels,frames,plane])?||offset!=0&&prior.is_none_or(|v|v.len()!=channels*overlap*plane){
        return Err("E_BINDING: actual committed sequence transition domain".into());
    }
    let duration=checked_frame_delay(delay)?;
    let next=offset.checked_add(append).ok_or("E_LIMIT: committed sequence frame clock")?;
    let at=|ch:usize,global:usize,pixel:usize|->Result<Range>{
        let value=if global<offset{
            let history=prior.ok_or("E_BINDING: actual previously committed sequence samples")?;
            let distance=offset-global;
            if distance>overlap{return Err("E_BINDING: actual committed sequence history extent".into());}
            &history[(ch*overlap+overlap-distance)*plane+pixel]
        }else{&proposal[(ch*frames+skip+global-offset)*plane+pixel]};
        Ok(Range::exact(finite(value)?))
    };
    let mut largest=0f64;let mut worst_rms=0f64;let mut worst=None;
    let first=offset.max(2);
    for global in first..next{
        let mut sum=Range::exact(0.);let mut absolute=0f64;
        for ch in 0..channels{for pixel in 0..plane{
            if pixel%1024==0{b.charge(u64::try_from((plane-pixel).min(1024))?.checked_mul(112).ok_or("E_LIMIT: actual committed temporal verification")?,0)?;}
            let a=at(ch,global-2,pixel)?;let m=at(ch,global-1,pixel)?;let z=at(ch,global,pixel)?;
            let change=z.sub(m).sub(m.sub(a)).div(duration);
            if !change.defined{return Err("E_NUMERIC: directed actual sequence rate change".into());}
            absolute=absolute.max(change.low.abs().max(change.high.abs()));
            sum=sum.add(change.square());
        }}
        let mean=sum.div(Range::exact(product(&[channels,plane])? as f64));
        if !mean.defined||!mean.high.is_finite()||absolute>limits[1]{
            return Err("E_UNACCEPTED: committed native sequence exceeds signed absolute rate-change bound".into());
        }
        let target=mean.high.max(0.);let mut rms=libm::sqrt(target);
        if rms!=0.{
            let mut certified=false;
            for _ in 0..8{
                if Range::exact(rms).square().low>=target{certified=true;break;}
                rms=f64::from_bits(rms.to_bits()+1);
            }
            if !certified{return Err("E_NUMERIC: independent outward committed sequence RMS".into());}
        }
        if rms>limits[0]{return Err("E_UNACCEPTED: committed native sequence exceeds signed per-transition RMS".into());}
        if worst.is_none()||absolute>largest{worst=Some(global);}
        largest=largest.max(absolute);worst_rms=worst_rms.max(rms);
    }
    Ok(json!({"schema":"asterion.native-committed-sequence-observation/1",
        "firstFrame":offset,"frameCount":append,"actualAdjacentTriples":next.saturating_sub(first),
        "maximumAbsoluteRateChangeUpper":largest,"maximumRateChangeRmsUpper":worst_rms,
        "maximumAbsoluteTripleEndsAtFrame":worst,"signedBounds":limits,"exactFrameDelay":delay,
        "usesOnlyActualCommittedSamples":true,"continuousSubframeOrOccludedMaterialProof":false}))
}

const RETAINED_RASTER_TAIL:&str="asterion.planar-exact-retained-raster-tail/1";

fn copy_actual_tail(proposal:&[Value],prior:Option<&[Value]>,channels:usize,frames:usize,overlap:usize,plane:usize,
    skip:usize,end:usize,b:&mut Budget<'_>)->Result<Vec<Value>>{
    if end<overlap||end>frames||skip>end||prior.is_some()&&skip!=overlap{
        return Err("E_BINDING: complete actually committed animation overlap tail incidence".into());
    }
    let count=product(&[channels,overlap,plane])?;
    if proposal.len()!=product(&[channels,frames,plane])?||prior.is_some_and(|v|v.len()!=count){
        return Err("E_BINDING: retained raster tail must cover the exact same sample domain".into());
    }
    let mut values=Vec::new();values.try_reserve_exact(count)?;
    for k in 0..channels{
        for frame in end-overlap..end{
            // A tolerably different regenerated overlap is observed but is
            // never committed. Keep the original published sample, including
            // a signed phase pre-roll until new frames fully replace it.
            let (source,start)=match prior{
                Some(prior) if frame<skip=>(prior,(k*overlap+frame)*plane),
                _=>(proposal,(k*frames+frame)*plane),
            };
            for batch in source[start..start+plane].chunks(4096){
                b.charge(u64::try_from(batch.len())?*4,0)?;
                for sample in batch{finite(sample)?;values.push(sample.clone());}
            }
        }
    }
    Ok(values)
}

pub(crate) fn retain(program:&Value,inputs:&Value,binding:&TaskReadBinding,namespace:&str,revision:&str,b:&mut Budget<'_>)->Result<Value>{
    b.charge(0,0)?;
    let input=&inputs["media"];let shape=input["proposal"]["shape"].as_array().filter(|v|v.len()==5&&v[0]==1).ok_or("E_TYPE: animation NCTHW window")?;
    let channels=count(&shape[1])?;let frames=count(&shape[2])?;let height=count(&shape[3])?;let width=count(&shape[4])?;
    let overlap=count(&program["overlapFrames"])?;
    if !matches!(channels,1|3|4)||width==0||height==0||overlap==0||overlap>=frames
        ||frames!=count(&program["windowFrames"])?||width!=count(&program["width"])?||height!=count(&program["height"])?{
        return Err("E_TYPE: animation window does not bind the actual enrolled model extent".into());
    }
    let offset=count(&input["offset"])?;let total=count(&input["totalFrames"])?;
    if let Some(enrolled)=program.get("featureTrackingPeriodFrames"){
        if count(enrolled)?!=total||program["cyclicFirstWindow"]!=true{
            return Err("E_BINDING: phase feature calibration and retained native period must agree exactly".into());
        }
    }
    let deferred=match input.get("deferFrameProjection"){None=>false,Some(value)=>value.as_bool().ok_or("E_TYPE: explicit durable frame projection switch")?};
    let phase=program["cyclicFirstWindow"]==true;
    let transition_limits=match (program.get("maximumOverlapTransitionRms"),program.get("maximumOverlapTransitionAbsolute")){
        (None,None)=>None,
        (Some(rms),Some(maximum)) if overlap>=2=>{
            let result=[finite(rms)?,finite(maximum)?];
            if result.iter().any(|v|!(0. ..=4.).contains(v)){return Err("E_RANGE: actual calibrated signed overlap transition bounds".into());}
            Some(result)
        },
        _=>return Err("E_SCOPE: enroll both overlap transition limits and actual adjacent shared frames".into()),
    };
    let join_limits=match (program.get("maximumCommittedJoinRateChangeRmsPerSecond"),program.get("maximumCommittedJoinRateChangeAbsolutePerSecond")){
        (None,None)=>None,
        (Some(rms),Some(maximum)) if overlap>=2=>{
            let result=[finite(rms)?,finite(maximum)?];
            if result.iter().any(|v|*v<=0.){return Err("E_RANGE: signed positive actual committed animation join bounds".into());}
            Some(result)
        },
        _=>return Err("E_SCOPE: both calibrated committed animation join bounds are required".into()),
    };
    let sequence_limits=match (program.get("maximumCommittedSequenceRateChangeRmsPerSecond"),program.get("maximumCommittedSequenceRateChangeAbsolutePerSecond")){
        (None,None)=>None,
        (Some(rms),Some(maximum)) if overlap>=2=>{
            let result=[finite(rms)?,finite(maximum)?];
            if result.iter().any(|v|*v<=0.){return Err("E_RANGE: signed positive actual committed sequence bounds".into());}Some(result)
        },
        _=>return Err("E_SCOPE: both calibrated committed sequence rate-change bounds are required".into()),
    };
    if join_limits.is_some()||sequence_limits.is_some(){checked_frame_delay(&input["frameDelay"])?;}
    if total==0||total>count(&program["maximumFrames"])?||offset>=total||!phase&&offset!=0&&offset<overlap
        ||phase&&!input["correction"].is_null(){
        return Err("E_SCOPE: actual global animation window extent".into());
    }
    let plane=product(&[width,height])?;let value_count=product(&[channels,frames,plane])?;
    let proposal=input["proposal"]["values"].as_array().filter(|v|v.len()==value_count).ok_or("E_TYPE: complete actual animation window samples")?;
    let previous=&input["priorTail"];
    let skip=if offset==0{
        if !previous.is_null(){return Err("E_SCOPE: first window cannot invent prior state".into());}
        if phase{overlap}else{0}
    }else{
        if previous["shape"]!=json!([1,channels,overlap,height,width]){return Err("E_TYPE: complete exact retained overlap extent".into());}
        overlap
    };
    let append=(frames-skip).min(total-offset);
    let next=offset+append;
    let origin=i64::try_from(offset)?.checked_sub(i64::try_from(skip)?).ok_or("E_LIMIT: actual signed temporal latent origin")?;
    let previous_values=if offset==0{None}else{
        let lead=usize::try_from(origin.saturating_neg().max(0))?;
        if previous["schema"]!=RETAINED_RASTER_TAIL||previous["globalFrameStart"].as_i64()!=Some(origin)
            ||previous["committedAt"].as_u64()!=Some(u64::try_from(offset)?)
            ||previous["phasePreRollFrames"].as_u64()!=Some(u64::try_from(lead)?)
            ||previous["frameDelay"]!=input["frameDelay"]||!phase&&lead!=0{
            return Err("E_BINDING: restore exactly the originally committed native raster tail and its signed global frame interval".into());
        }
        Some(previous["values"].as_array().filter(|v|v.len()==channels*overlap*plane)
            .ok_or("E_TYPE: actual retained overlap samples")?.as_slice())
    };
    let exact=original_recomposition(program,input,origin,skip.checked_add(append).ok_or("E_LIMIT: real observed frame extent")?,b)?;
    if offset>0&&previous["originalRecomposition"]!=input["originalRecomposition"]{
        return Err("E_BINDING: native appearance authority changed across a retained animation frontier".into());
    }
    let latent=if exact.is_some(){None}else{owned_latent(program,input,origin,frames,b)?};
    let retain_count=if next==total{0}else{product(&[channels,overlap,plane])?};
    let per_frame=if deferred{append.checked_mul(1024).ok_or("E_LIMIT: compact retained projection locator")?}
        else{product(&[plane,16])?.checked_add(1<<20).ok_or("E_LIMIT: live temporal frame codec space")?};
    let anchor_count=if retain_count==0{0}else{product(&[channels,plane])?};
    let appearance_scratch=if input["correction"]["mode"]=="standalone-appearance-splice"{
        value_count.checked_mul(64).ok_or("E_LIMIT: standalone appearance composite tensor")?
    }else{0};
    if !input["correction"]["mode"].is_null()&&input["correction"]["mode"]!="standalone-appearance-splice"&&input["correction"]["mode"]!="observe"{
        return Err("E_TYPE: available native planar correction mode".into());
    }
    let prior_blocks=&input["correction"]["priorBlocks"];
    if !prior_blocks.is_null()&&input["correction"]["mode"]!="standalone-appearance-splice"{
        return Err("E_TYPE: signed sample-block replay is restricted to standalone appearance corrections".into());
    }
    let replay_scratch=if prior_blocks.is_null(){0}else{value_count.checked_mul(64).ok_or("E_LIMIT: actual signed sample replay tensor")?};
    let index_scratch=product(&[channels,append,plane.div_ceil(SAMPLE_BLOCK),1024])?;
    let material_policy=program.get("revealedMaterialContinuity");
    let material_samples=&input["artworkMaterialSamples"];
    let prior_material=&previous["committedMaterialFrontier"];
    if material_policy.is_none()&&(!material_samples.is_null()||!prior_material.is_null()){
        return Err("E_SCOPE: actual artwork material samples need acquired continuity authority".into());
    }
    let original_crop_spec=program.get("heldOutOriginalLayerCrops");
    if original_crop_spec.is_some()&&material_policy.is_none(){
        return Err("E_SCOPE: separately retained original crops require independent material ray authority".into());
    }
    let crop_workspace=original_crop_spec.map(|value|crate::native_program::value_bytes(value,b.limits.memory_bytes,0))
        .transpose()?.unwrap_or(0);
    let material_workspace=material_policy.map(|policy|material_continuity::workspace(policy,material_samples,prior_material,b))
        .transpose()?.unwrap_or(0).checked_add(crop_workspace).ok_or("E_LIMIT: independent original crop observation workspace")?;
    let feature_policy=program.get("committedFeatureTracking");
    let flow=temporal_flow::selected(program.get("heldOutTemporalFlow"),feature_policy,input,previous,total,offset,b)?;
    if flow.is_some()&&feature_policy.is_none(){
        return Err("E_BINDING: original temporal qualification needs actual committed raster feature observations".into());}

    let feature_workspace=feature_policy.map(|policy|feature_track::workspace(policy,channels,append,b)).transpose()?.unwrap_or(0)
        .checked_add(flow.map(reappearance::occupancy).transpose()?.unwrap_or(0))
        .ok_or("E_LIMIT: simultaneous actual original reappearance and feature observations")?;
    let layer_policy=program.get("learnedLayerCompletion");
    let layer_packet=&input["learnedLayerProbes"];
    let prior_layer=&previous["committedLearnedLayerFrontier"];
    if layer_policy.is_none()&&(!layer_packet.is_null()||!prior_layer.is_null()){
        return Err("E_SCOPE: learned layer probes require signed temporal calibration".into());
    }
    let layer_shape=[channels,frames,overlap,width,height];
    let growing_layer_scope=program["allowGrowingLearnedRestRoster"]==true&&layer_packet["windowDemandRoster"]==true;
    let layer_workspace=layer_policy.map(|policy|learned_layers::workspace(policy,layer_packet,prior_layer,layer_shape,growing_layer_scope,b))
        .transpose()?.unwrap_or(0);
    let staging=retain_count.checked_add(anchor_count).and_then(|n|n.checked_mul(64)).and_then(|n|n.checked_add(append.checked_mul(8192)?))
        .and_then(|n|n.checked_add(per_frame)).and_then(|n|n.checked_add(appearance_scratch))
        .and_then(|n|n.checked_add(replay_scratch)).and_then(|n|n.checked_add(index_scratch))
        .ok_or("E_LIMIT: live codec, native tail, exact replay and appearance composite space")?;
    let appearance_authority=exact.map(|record|crate::native_program::value_bytes(record,b.limits.memory_bytes,0))
        .transpose()?.unwrap_or(0).checked_mul(4).ok_or("E_LIMIT: retained original-plane replay metadata")?;
    let reserved=u64::try_from(staging)?.checked_add(feature_workspace).and_then(|v|v.checked_add(material_workspace))
        .and_then(|v|v.checked_add(layer_workspace)).and_then(|v|v.checked_add(appearance_authority))
        .ok_or("E_LIMIT: simultaneous feature, material and learned-overlap observation and native window staging")?;
    b.limits.memory_bytes=b.limits.memory_bytes.checked_sub(reserved)
        .filter(|n|*n>=16<<20).ok_or("E_RESOURCE_EXHAUSTED: simultaneous animation frame, native overlap and journal")?;
    let result=(||->Result<Value>{
    let replay=if prior_blocks.is_null(){None}else{
        Some(reopen_prior_blocks(prior_blocks,channels,frames,width,height,usize::try_from(origin)?,total,b)?)
    };
    let composed=if input["correction"].is_null(){None}else{
        compose_appearance(input,proposal,replay.as_deref(),channels,frames,width,height,usize::try_from(origin)?,total,b)?
    };
    let proposal=composed.as_deref().unwrap_or(proposal);
    let checked=if let Some(prior)=previous_values{
        let (rms,max)=validate_overlap(proposal,prior,channels,frames,overlap,plane,b)?;
        if rms>finite(&program["maximumOverlapRms"])?||max>finite(&program["maximumOverlapAbsolute"])?{
            return Err("E_UNACCEPTED: independently observed native frame-window overlap exceeds its acquired bounds".into());
        }
        let transitions=if let Some(limits)=transition_limits{
            observe_overlap_transitions(proposal,prior,channels,frames,overlap,plane,origin,limits,b)?
        }else{Value::Null};
        let join=if let Some(limits)=join_limits.filter(|_|offset>=2){
            observe_committed_join(proposal,prior,[channels,frames,overlap,plane],offset,&input["frameDelay"],limits,b)?
        }else{Value::Null};
        json!({"rms":rms,"maximum":max,"samples":prior.len(),"transitionObservation":transitions,
            "committedJoinObservation":join,"policy":"compare-against-original-committed-overlap; never-replace-or-blend-earlier-samples"})
    }else{Value::Null};
    let sequence_observation=if let Some(limits)=sequence_limits{
        observe_committed_sequence(proposal,previous_values,[channels,frames,overlap,plane],[offset,skip,append],&input["frameDelay"],limits,b)?
    }else{Value::Null};
    let (material_frontier,material_observation)=if let Some(policy)=material_policy{
        if matches!(policy["schema"].as_str(),Some("asterion.native-revealed-material-continuity-policy/9"|
            "asterion.native-revealed-material-continuity-policy/10"|
            "asterion.native-revealed-material-continuity-policy/11"))&&!material_samples.is_null(){
            checked_frame_delay(&input["frameDelay"])?;
            let exact=&material_samples["sequenceClock"];
            if exact["totalFrames"].as_u64()!=Some(u64::try_from(total)?)||exact["frameDelay"]!=input["frameDelay"]{
                return Err("E_CLOCK: held-out artwork is bound to the exact committed animation sequence".into());
            }
        }
        material_continuity::observe_with_original_crops(policy,material_samples,prior_material,proposal,&input["originalArtworkPixels"],
            [channels,frames,width,height],[offset,skip,append],original_crop_spec,b)?
    }else{(Value::Null,Value::Null)};
    let parent_roster=&input["correction"]["priorLearnedLayerRoster"];
    let (layer_frontier,layer_observation)=if let Some(policy)=layer_policy{
        learned_layers::observe_scoped(policy,layer_packet,prior_layer,layer_shape,[offset,skip,append,total],
            growing_layer_scope,parent_roster,b)?
    }else{(Value::Null,Value::Null)};
    let reopened_layer_hash=if parent_roster.is_null(){&layer_observation["committedProbeSha256"]}
        else{&layer_observation["reopenedParentProbeSha256"]};
    if !input["correction"].is_null()&& &input["correction"]["priorLearnedLayerProbeSha256"]!=reopened_layer_hash{
        return Err("E_INTEGRITY: prior learned material probes do not reproduce the authenticated correction origin".into());
    }
    let correction=verify_correction(input,proposal,replay.as_deref(),channels,frames,width,height,offset,skip,append,b)?;
    let (feature_frontier,feature_observation)=if let Some(policy)=feature_policy{
        feature_track::observe_with_flow(policy,flow,proposal,&previous["committedFeatureFrontier"],[channels,frames,width,height],[offset,skip,append],b)?
    }else{(Value::Null,Value::Null)};
    let reappearing_paint=reappearance::observe(flow,input,proposal,[channels,frames,width,height],
        [offset,skip,append,total],b)?;
    // Keep editable native samples independently of playable quantized PNG.
    // The host writer meters aggregate durable output while this routine
    // writes only small serialized ranges from the already live proposal.
    let mut native_window=retain_native_samples(proposal,channels,frames,width,height,offset,skip,append,latent.as_ref(),exact,deferred,binding,namespace,revision,b)?;
    if !feature_observation.is_null(){native_window["committedLocalFeatureObservation"]=feature_observation;}
    if !reappearing_paint.is_null(){native_window["committedOriginalReappearanceObservation"]=reappearing_paint;}
    if !sequence_observation.is_null(){native_window["committedSequenceObservation"]=sequence_observation;}
    if !material_observation.is_null(){native_window["committedMaterialContinuityObservation"]=material_observation;}
    if !layer_observation.is_null(){native_window["committedLearnedLayerOverlap"]=layer_observation;}
    let mut retained=Vec::new();if !deferred{retained.try_reserve_exact(append)?;}
    for (out,frame) in (skip..if deferred{skip}else{skip+append}).enumerate(){
        let mut rgba=vec![0u8;product(&[plane,4])?];
        for px in 0..plane{
            if px%4096==0{b.charge(u64::try_from((plane-px).min(4096))?*32,0)?;}
            for k in 0..4{
                rgba[px*4+k]=if k==3&&channels<4{255}else{
                    let channel=if channels==1{0}else{k};
                    encoded_sample(finite(&proposal[(channel*frames+frame)*plane+px])?)
                };
            }
        }
        b.charge(u64::try_from(plane)?.checked_mul(512).ok_or("E_LIMIT: animation PNG encoding work")?,0)?;
        let bytes=crate::owned_codec::png(&rgba,width,height)?;
        if bytes.len()>count(&program["maximumEncodedFrameBytes"])?{return Err("E_LIMIT: actual encoded animation picture".into());}
        let mut output=binding.output_writer(namespace,revision,b)?;
        output.write(&bytes,b)?;let reference=output.finish(b)?;
        retained.push(json!({"index":offset+out,"bytes":reference,"sha256":reference["sha256"],"mime":"image/png"}));
    }
    let end=skip+append;
    let tail=if retain_count==0{Value::Null}else{
        let values=copy_actual_tail(proposal,previous_values,channels,frames,overlap,plane,skip,end,b)?;
        let start=i64::try_from(next)?.checked_sub(i64::try_from(overlap)?).ok_or("E_LIMIT: true retained frame tail origin")?;
        let preroll=usize::try_from(start.saturating_neg().max(0))?;
        if !phase&&preroll!=0{return Err("E_BINDING: only signed cyclic context may precede the actual first frame".into());}
        let mut record=json!({"schema":RETAINED_RASTER_TAIL,"shape":[1,channels,overlap,height,width],"values":null,
            "globalFrameStart":start,"committedAt":next,"phasePreRollFrames":preroll,"frameDelay":input["frameDelay"]});
        record["values"]=Value::Array(values);
        if !feature_frontier.is_null(){record["committedFeatureFrontier"]=feature_frontier;}
        if let Some(flow)=flow{record["heldOutTemporalFlow"]=flow["id"].clone();}
        if !material_frontier.is_null(){record["committedMaterialFrontier"]=material_frontier;}
        if !layer_frontier.is_null(){record["committedLearnedLayerFrontier"]=layer_frontier;}
        if let Some(replay)=exact{record["originalRecomposition"]=replay.clone();}
        record
    };
    let anchor=if anchor_count==0{Value::Null}else{
        let tail=tail["values"].as_array().ok_or("E_BINDING: actual retained animation anchor raster source")?;
        let mut values=Vec::new();values.try_reserve_exact(anchor_count)?;
        for k in 0..channels{
            let first=k*overlap*plane;
            for batch in tail[first..first+plane].chunks(4096){
                b.charge(u64::try_from(batch.len())?*4,0)?;
                for sample in batch{values.push(sample.clone());}
            }
        }
        let mut record=json!({"shape":[1,channels,height,width],"values":null});record["values"]=Value::Array(values);record
    };
    let mut output=json!({"nextIndex":next,"nativeTail":null,"anchor":null,"retained":null,"overlapObservation":checked,"nativeWindow":native_window,"correctionObservation":correction});
    output["nativeTail"]=tail;output["anchor"]=anchor;output["retained"]=Value::Array(retained);
    Ok(output)
    })();
    b.limits.memory_bytes+=reserved;
    result
}

fn byte_pair(value:&Value)->Result<(u64,u64)>{
    let rows=value.as_array().filter(|v|v.len()==2).ok_or("E_TYPE: captured window byte span pair")?;
    let start=rows[0].as_u64().ok_or("E_TYPE: captured window byte span start")?;
    let end=rows[1].as_u64().filter(|n|*n>start).ok_or("E_TYPE: captured window byte span end")?;
    Ok((start,end))
}
fn array_span(mut raw:Vec<u8>,maximum:usize)->Result<Vec<Value>>{
    if raw.is_empty()||raw.len()>maximum{return Err("E_LIMIT: exact captured window subarray extent".into());}
    raw.try_reserve_exact(2)?;raw.insert(0,b'[');raw.push(b']');
    Ok(serde_json::from_slice::<Vec<Value>>(&raw)?)
}

/// Project one actual immutable frame from the already accepted native
/// window. The kernel streams only authenticated index and sample blocks
/// through the task journal and never reruns inference, warp or overlap.
pub(crate) fn project_retained_frame(program:&Value,request:&Value,binding:&TaskReadBinding,
    namespace:&str,revision:&str,b:&mut Budget<'_>)->Result<Value>{
    b.charge(0,0)?;
    let frame=count(&request["index"])?;
    let window=&request["window"];
    let handle=&request["retained"];
    let actual=binding.actual_handle(handle)?;
    let total=count(&window["frameCount"])?;
    let first=count(&window["firstFrame"])?;
    let channels=count(&program["channels"])?;
    let width=count(&program["width"])?;let height=count(&program["height"])?;
    let maximum_frames=count(&program["maximumFrames"])?;
    if !binding.owned_by(namespace,revision)||actual.media_type!="application/json"||window["sha256"]!=actual.sha256
        ||actual.name!=window["taskArtifactName"].as_str().ok_or("E_TYPE: exact retained native window name")?
        ||!matches!(channels,1|3|4)||width==0||height==0||total==0||total>count(&program["windowFrames"])?
        ||frame<first||frame.checked_sub(first).is_none_or(|n|n>=total)
        ||first.checked_add(total).is_none_or(|n|n>maximum_frames){
        return Err("E_BINDING: captured native window and selected frame incidence".into());
    }
    let artifact=handle["artifact"].as_str().ok_or("E_TYPE: captured native window artifact identity")?;
    let clock=&window["sampleClock"];
    let min=clock["samplesStart"].as_u64().filter(|n|*n>0&&*n<=512).ok_or("E_FORMAT: captured binary64 window header")?;
    let max=clock["samplesEnd"].as_u64().filter(|n|*n>min).ok_or("E_FORMAT: captured binary64 window sample extent")?;
    let (begin,end)=byte_pair(&clock["byteRange"])?;
    let pixels=product(&[width,height])?;let blocks=pixels.div_ceil(SAMPLE_BLOCK);
    if !(max<begin&&end<actual.bytes)||count(&clock["blockSize"])?!=SAMPLE_BLOCK
        ||count(&clock["blockCount"])?!=product(&[total,channels,blocks])?{
        return Err("E_INTEGRITY: captured native window sample and index ranges".into());
    }
    let index_spans=request["locator"].as_array().filter(|r|r.len()==4).ok_or("E_TYPE: aligned frame/channel index locators")?;
    if index_spans.iter().skip(channels).any(|v|*v!=json!([0,0])){return Err("E_BINDING: unowned frame channel locator".into());}
    let maximum_index_span=blocks.checked_mul(320).ok_or("E_LIMIT: frame index span extent")?;
    let maximum_block_span=SAMPLE_BLOCK.checked_mul(32).ok_or("E_LIMIT: frame sample block span")?;
    let read_slab=512u64<<10;
    // Account simultaneously live RGBA, PNG scratch, this channel's index
    // tree, and one decoded binary64 block. Journal reads have only the
    // remaining grant, not the original memory before those objects.
    let scratch=product(&[pixels,24])?.checked_add(1<<20)
        .and_then(|n|n.checked_add(blocks.checked_mul(1536)?))
        .and_then(|n|n.checked_add(maximum_block_span.checked_mul(5)?))
        .and_then(|n|n.checked_add(usize::try_from(read_slab).ok()?.checked_mul(2)?))
        .ok_or("E_LIMIT: retained planar frame projection workspace")?;
    let reserved=u64::try_from(scratch)?;
    b.limits.memory_bytes=b.limits.memory_bytes.checked_sub(reserved)
        .filter(|n|*n>=16<<20).ok_or("E_RESOURCE_EXHAUSTED: simultaneous frame projection and authenticated journal")?;
    let result=(||->Result<Value>{
        let expected=format!("{{\"schema\":\"asterion.native-animation-window-state/1\",\"firstFrame\":{first},\"shape\":[1,{channels},{total},{height},{width}],\"values\":[");
        let header=binding.read(artifact,0,min,b)?;
        if header.as_slice()!=expected.as_bytes(){return Err("E_INTEGRITY: actual window header differs from the captured projection descriptor".into());}
        let mut rgba=vec![255u8;product(&[pixels,4])?];
        let mut previous_index_end=begin;
        let mut previous_channel_sample_end=min;
        for (channel,index_span) in index_spans.iter().take(channels).enumerate(){
            let (index_begin,index_end)=byte_pair(index_span)?;
            if index_begin<previous_index_end||index_end>end||index_end-index_begin>u64::try_from(maximum_index_span)?{
                return Err("E_SCOPE: independently reopened frame index subspan".into());
            }
            previous_index_end=index_end;
            b.charge((index_end-index_begin).checked_mul(6).ok_or("E_LIMIT: retained frame index parser work")?,0)?;
            let rows=array_span(binding.read(artifact,index_begin,index_end,b)?,maximum_index_span)?;
            if rows.len()!=blocks{return Err("E_INTEGRITY: missing or duplicate frame sample blocks".into());}
            let mut last=None;
            for (slot,block) in rows.iter().enumerate(){
                b.charge(32,0)?;
                let first_pixel=slot.checked_mul(SAMPLE_BLOCK).ok_or("E_LIMIT: checked frame block pixel locator")?;
                let size=(pixels-first_pixel).min(SAMPLE_BLOCK);
                let start=block["start"].as_u64().ok_or("E_TYPE: captured sample block start")?;
                let stop=block["end"].as_u64().ok_or("E_TYPE: captured sample block end")?;
                if count(&block["channel"])?!=channel||count(&block["frame"])?!=frame||count(&block["firstPixel"])?!=first_pixel
                    ||count(&block["count"])?!=size||start<previous_channel_sample_end||stop>max||start>=stop
                    ||stop-start>u64::try_from(maximum_block_span)?||last.is_some_and(|n:u64|n.checked_add(1)!=Some(start)){
                    return Err("E_INTEGRITY: retained sample block does not match exact frame/channel coverage".into());
                }
                last=Some(stop);
            }
            previous_channel_sample_end=last.ok_or("E_INTEGRITY: no exact frame samples")?;
            let mut slab=Vec::new();
            let (mut slab_start,mut slab_end)=(0u64,0u64);
            for (slot,block) in rows.iter().enumerate(){
                let first_pixel=slot*SAMPLE_BLOCK;
                let size=(pixels-first_pixel).min(SAMPLE_BLOCK);
                let start=block["start"].as_u64().ok_or("E_TYPE: verified sample block start")?;
                let stop=block["end"].as_u64().ok_or("E_TYPE: verified sample block end")?;
                if stop>slab_end{
                    slab_start=start;slab_end=stop;
                    for adjacent in rows.iter().skip(slot+1){
                        let end=adjacent["end"].as_u64().ok_or("E_TYPE: verified adjacent block end")?;
                        if end-start>read_slab{break;}slab_end=end;
                    }
                    slab=binding.read(artifact,slab_start,slab_end,b)?;
                    if u64::try_from(slab.len())?!=slab_end-slab_start{return Err("E_INTEGRITY: exact captured frame read slab".into());}
                }
                b.charge((stop-start).checked_mul(6).and_then(|n|n.checked_add(u64::try_from(size).ok()?.checked_mul(24)?))
                    .ok_or("E_LIMIT: exact frame sample reparse and projection work")?,0)?;
                let values=array_span(slab[usize::try_from(start-slab_start)?..usize::try_from(stop-slab_start)?].to_vec(),maximum_block_span)?;
                if values.len()!=size{return Err("E_INTEGRITY: captured frame block count differs from actual values".into());}
                let mut witness=sample_block_hash(channel,frame,first_pixel,size)?;
                for (i,sample) in values.iter().enumerate(){
                    let value=finite(sample)?;
                    witness.update(value.to_bits().to_le_bytes());
                    let at=(first_pixel+i)*4;
                    let byte=encoded_sample(value);
                    if channels==1{rgba[at..at+3].fill(byte);}else{rgba[at+channel]=byte;}
                }
                if block["digest"].as_str()!=Some(format!("{:x}",witness.finalize()).as_str()){
                    return Err("E_INTEGRITY: retained projection binary64 sample block changed".into());
                }
            }
        }
        b.charge(u64::try_from(pixels)?.checked_mul(512).ok_or("E_LIMIT: native retained frame PNG work")?,0)?;
        let png=crate::owned_codec::png(&rgba,width,height)?;
        if png.len()>count(&program["maximumEncodedFrameBytes"])?{return Err("E_LIMIT: projected frame exceeds enrolled PNG limit".into());}
        let mut output=binding.output_writer(namespace,revision,b)?;
        output.write(&png,b)?;let reference=output.finish(b)?;
        Ok(json!({"index":frame,"windowSha256":actual.sha256,"verifiedBlocks":product(&[channels,blocks])?,
            "bytes":reference,"sha256":reference["sha256"],"mime":"image/png"}))
    })();
    b.limits.memory_bytes+=reserved;
    result
}

/// Reobserve the protected original through borrowed actual decoder pictures,
/// retaining only the bounded feature frontier. Physical evidence is not the
/// independently signed expected coordinates or the packet clock by itself.
pub(crate) fn observe_original_temporal_capture(program:&Value,request:&Value,limits:&crate::operative::Limits,
    numeric:&mut crate::owned_inference::Budget,c:&std::sync::atomic::AtomicBool)->Result<Value>{
    observe_temporal_capture::<crate::owned_video::SliceSource<'_>>(program,request,None,limits,numeric,c)
}

pub(crate) fn observe_temporal_capture<S:crate::owned_video::ImageByteSource>(
    program:&Value,request:&Value,range:Option<(&mut S,&str)>,
    limits:&crate::operative::Limits,numeric:&mut crate::owned_inference::Budget,c:&std::sync::atomic::AtomicBool
)->Result<Value>{
    if program["schema"]!="asterion.codec/1"||program["format"]!="video"{
        return Err("E_TYPE: actual original temporal capture codec declaration".into());
    }
    numeric.with_live_scope(|numeric|{
        let id=request["witnessId"].as_str().filter(|id|!id.is_empty()).ok_or("E_EVIDENCE: exact original motion witness identity")?;
        let roster=program["heldOutTemporalFlow"].as_array().ok_or("E_EVIDENCE: admitted independent original temporal roster")?;
        numeric.charge(u64::try_from(roster.len())?+2,c)?;
        let row=roster.iter().find(|v|v["id"]==id).ok_or("E_EVIDENCE: no such independent original motion witness")?;
        let frames=count(&row["frameCount"])?;let height=count(&program["height"])?;let width=count(&program["width"])?;
        let delay=&row["frameDelay"];
        let (n,d)=crate::owned_codec::rational(delay)?;
        let tracks=program.get("committedFeatureTracking").ok_or("E_EVIDENCE: original independent calibration patches")?;
        numeric.reserve(32768)?;
        let selection=json!({"temporalFlowWitness":id,"conditioningSha256":row["conditioningSha256"],"frameDelay":delay});
        let scoped=|b:&crate::owned_inference::Budget,memory_bytes:u64|{
            let mut admit=limits.clone();admit.work=b.max_work.saturating_sub(b.work);admit.memory_bytes=memory_bytes;
            Budget::new(admit,c)
        };
        let settle=|b:&mut crate::owned_inference::Budget,observed:&Budget<'_>|->Result<()>{
            // Work was already done even when a later match rejects the
            // evidence or cancellation prevents publication of its receipt.
            b.work=b.work.checked_add(observed.work).filter(|v|*v<=b.max_work)
                .ok_or("E_LIMIT: combined original decode and planar matching work")?;
            Ok(())
        };
        numeric.reserve(reappearance::occupancy(row)?)?;
        let mut preflight=scoped(numeric,numeric.max_bytes.saturating_sub(numeric.live_bytes));
        let setup=(||->Result<_>{
            let flow=temporal_flow::selected(program.get("heldOutTemporalFlow"),Some(tracks),&selection,&Value::Null,frames,0,&mut preflight)?
                .ok_or("E_EVIDENCE: actual independent original temporal witness")?;
            let witnesses=flow["witnesses"].as_array().ok_or("E_EVIDENCE: actual signed temporal witnesses")?;
            let appearance=reappearance::Original::read(flow,[width,height,frames],&mut preflight)?;
            let mut feature_end=0usize;
            for witness in witnesses{preflight.charge(1,0)?;feature_end=feature_end.max(count(&witness["toFrame"])?);}
            let prefix=feature_end.max(appearance.end_frame()).checked_add(1).ok_or("E_LIMIT: temporal source prefix clock")?;
            // One stored frontier, one replacement frontier, receipt and the
            // current match workspace are simultaneously alive.
            let workspace=feature_track::workspace(tracks,4,1,&mut preflight)?.checked_mul(3)
                .ok_or("E_LIMIT: simultaneously live original feature frontiers")?;
            Ok((flow,witnesses.len(),prefix,feature_end,workspace,appearance))
        })();
        settle(numeric,&preflight)?;
        let (flow,expected,prefix,feature_end,workspace,mut appearance)=setup?;
        numeric.reserve(workspace)?;
        let mut observed=0u64;let mut reacquired=0u64;let mut visited=0usize;let mut frontier=Value::Null;
        let media={
            let mut visit=|frame:usize,rgba:&image::RgbaImage,scope:&mut crate::owned_inference::Budget|->Result<()>{
                if frame!=visited||usize::try_from(rgba.width())?!=width||usize::try_from(rgba.height())?!=height{
                    return Err("E_BINDING: actual packet-decoded original feature clock or oriented raster extent".into());
                }
                let mut local=scoped(scope,workspace);
                let matched=appearance.visit(frame,rgba,&mut local).and_then(|()|{
                    if frame>feature_end{return Ok(None);}
                    feature_track::observe_original_frame(tracks,flow,frame,rgba,&frontier,&mut local).map(Some)
                });
                settle(scope,&local)?;
                if let Some((next,receipt))=matched?{
                    let result=&receipt["heldOutTemporalFlow"];
                    let local_observed=result["observedTransitions"].as_u64().ok_or("E_EVIDENCE: independently observed original transition count")?;
                    let local_recovered=result["observedReacquisitionIntervals"].as_u64().ok_or("E_EVIDENCE: genuinely reacquired observed endpoints")?;
                    observed=observed.checked_add(local_observed).ok_or("E_LIMIT: checked original temporal transitions")?;
                    reacquired=reacquired.checked_add(local_recovered).ok_or("E_LIMIT: checked original temporal reacquisitions")?;
                    frontier=next;
                }
                visited=visited.checked_add(1).ok_or("E_LIMIT: verified original prefix clock")?;
                Ok(())
            };
            if let Some((source,sha))=range{
                crate::owned_video::visit_range_packet_raster_prefix(program,request,source,sha,prefix,frames,[n,d],&mut visit,numeric,c)?
            }else{
                let bytes=crate::owned_codec::checked_source_bytes(request,numeric,c)?;
                crate::owned_video::visit_packet_raster_prefix(program,request,&bytes,prefix,frames,[n,d],&mut visit,numeric,c)?
            }
        };
        let source=&media["source"];
        let mime=request["mime"].as_str().ok_or("E_TYPE: actual authorized video descriptor MIME")?;
        let permitted=match source["container"].as_str(){
            Some("quicktime")=>matches!(mime,"video/mp4"|"video/quicktime"),
            Some("webm")=>mime=="video/webm",
            Some("ivf")=>mime=="video/x-ivf",
            _=>false,
        };
        if !permitted||(!request["track"].is_null()&&request["track"]!=source["track"])||
            row["original"]["mediaSha256"]!=media["sourceSha256"]||row["original"]["partition"]!="protected-independent"||
            u64::try_from(expected)?!=observed||visited!=prefix{
            return Err("E_BINDING: independently enrolled original video digest, track or actual observed transition coverage differs".into());
        }
        let proof=json!({"schema":"asterion.native-original-raster-temporal-flow-observation/1",
            "sourceSha256":media["sourceSha256"],"witnessId":id,"frameCount":frames,"frameDelay":delay,
            "container":source["container"],"track":source["track"],"streamedSourcePrefixFrames":visited,
            "completeOriginalPacketClockVerified":media["completePacketClockVerified"],
            "actualSourceEndpointObservation":{"id":id,"original":row["original"],"conditioningSha256":row["conditioningSha256"],
                "expectedTransitions":expected,"observedTransitions":observed,"observedReacquisitionIntervals":reacquired},
            "pixelRepresentation":media["pixelRepresentation"],"hiddenTrajectoryProved":false,
            "reappearingPaint":appearance.finish()?,
            "sourceEndpointAuthorityCreated":false,"empiricalGateQualified":false});
        Ok(proof)
    })
}

/// Observe an independently retained original capture, not a playback loop.
/// The caller has already checked the signed descriptor and full original
/// resource digest. All six rasters and the interior activity come from the
/// actual common decoded stream and its exact packet/presentation clock.
pub(crate) fn observe_original_loop(decoded:&Value,inputs:&Value,policy:&Value,
    b:&mut crate::owned_inference::Budget,c:&std::sync::atomic::AtomicBool)->Result<Value>{
    let probe=&inputs["loopWitness"];
    if probe["schema"]!="asterion.planar-loop-boundary-observation/1"||probe["terminalRole"]!="independently-observed-terminal"{
        return Err("E_TYPE: actual independent original terminal witness contract".into());
    }
    let source=&decoded["native"]["source"];
    if !matches!(source["container"].as_str(),Some("quicktime"|"webm"|"ivf"))
        ||!inputs["track"].is_null()&&inputs["track"]!=source["track"]{
        return Err("E_TYPE: observed loop requires an actual packet-timed video track".into());
    }
    let frames=&decoded["frames"];
    let shape=frames["shape"].as_array().filter(|v|v.len()==5&&v[0]==1).ok_or("E_TYPE: original signed-unit raster tensor")?;
    let channels=count(&shape[1])?;let samples=count(&shape[2])?;let height=count(&shape[3])?;let width=count(&shape[4])?;
    if channels!=4||height==0||width==0||height!=count(&probe["height"])?||width!=count(&probe["width"])?{
        return Err("E_SCOPE: actual original common calibrated RGBA sample plane".into());
    }
    let plane=product(&[height,width])?;
    let extent=product(&[channels,samples,plane])?;
    let pixels=frames["values"].as_array().filter(|v|v.len()==extent).ok_or("E_TYPE: complete original decoded loop samples")?;
    let clock=decoded["positions"].as_array().filter(|v|!v.is_empty()).ok_or("E_CLOCK: complete actual original loop positions")?;
    let initial=count(&probe["firstFrame"])?;let terminal=count(&probe["terminalFrame"])?;
    let retained=&decoded["native"]["retainedPixelWindow"];
    let pixel_first=if retained.is_null(){
        if clock.len()!=samples{return Err("E_CLOCK: full original loop raster roster".into());}
        0
    }else{
        let start=count(&retained["start"])?;
        if count(&retained["count"])?!=samples||start!=initial||
            start.checked_add(samples)!=terminal.checked_add(1)||
            start.checked_add(samples).is_none_or(|end|end>clock.len()){
            return Err("E_CLOCK: signed loop interval and actual retained raster roster differ".into());
        }
        start
    };
    if terminal>=clock.len()||initial.checked_add(5).is_none_or(|v|v>terminal){
        return Err("E_SCOPE: disjoint actual endpoint neighborhoods and separately observed terminal frame required".into());
    }
    if clock[initial]!=probe["firstTime"]||clock[terminal]!=probe["terminalTime"]{
        return Err("E_CLOCK: signed endpoint times differ from actual original presentation clock".into());
    }
    let duration=|a:usize,z:usize|crate::owned_mechanics::clock_projection(&clock[a],&clock[z]).map(|(_,dt)|dt);
    let start_first=duration(initial,initial+1)?;
    let start_second=duration(initial,initial+2)?;
    let terminal_first=duration(terminal-1,terminal)?;
    let terminal_second=duration(terminal-2,terminal)?;
    let min_dt=finite(&policy["minimumProbeSeconds"])?;
    let max_dt=finite(&policy["maximumProbeSeconds"])?;
    let maximum_condition=finite(&policy["maximumStencilCondition"])?;
    let condition=|near:f64,far:f64|{
        let gap=far-near;
        if near<min_dt||far>max_dt||gap<min_dt||!gap.is_finite(){return None;}
        let ratio=far/gap;
        (ratio.is_finite()&&ratio<=maximum_condition).then_some(ratio)
    };
    if min_dt<=0.||max_dt<=min_dt||maximum_condition<1.
        ||condition(start_first,start_second).is_none()||condition(terminal_first,terminal_second).is_none(){
        return Err("E_EVIDENCE: endpoint velocity probes have inadequate original clock resolution or conditioning".into());
    }
    #[derive(Default)]
    struct Error{maximum:f64,squared:f64}
    impl Error{
        fn observe(&mut self,value:f64)->Result<()>{
            if !value.is_finite(){return Err("E_NUMERIC: original loop witness arithmetic".into());}
            let magnitude=value.abs();self.maximum=self.maximum.max(magnitude);self.squared+=magnitude*magnitude;
            if !self.squared.is_finite(){return Err("E_NUMERIC: original loop witness aggregate".into());}Ok(())
        }
        fn report(&self,n:usize)->Value{json!({"maximum":self.maximum,"rms":(self.squared/n as f64).sqrt()})}
    }
    let at=|channel:usize,frame:usize,px:usize|->Result<f64>{
        finite(&pixels[(channel*samples+frame-pixel_first)*plane+px]).and_then(|v|
            if (-1.0..=1.0).contains(&v){Ok(v)}else{Err("E_TYPE: actual signed-unit original loop sample range".into())})
    };
    let mut position=Error::default();let mut velocity=Error::default();
    let mut start_stencil=Error::default();let mut terminal_stencil=Error::default();
    let mut observed_activity=0f64;
    let mut initial_velocity_hash=Sha256::new();let mut terminal_velocity_hash=Sha256::new();
    initial_velocity_hash.update(b"asterion:planar-loop-one-sided-raster-estimate:b64:v1\0");
    terminal_velocity_hash.update(b"asterion:planar-loop-one-sided-raster-estimate:b64:v1\0");
    let used=terminal-initial+1;
    let per_pixel=u64::try_from(used)?.checked_mul(12).and_then(|v|v.checked_add(128)).ok_or("E_LIMIT: original seam per-pixel work")?;
    for channel in 0..channels{for px in 0..plane{
        if px%1024==0{b.charge(u64::try_from((plane-px).min(1024))?.checked_mul(per_pixel).ok_or("E_LIMIT: original seam observation work")?,c)?;}
        let start=at(channel,initial,px)?;let end=at(channel,terminal,px)?;
        let a=(at(channel,initial+1,px)?-start)/start_first;
        let z=(at(channel,initial+2,px)?-start)/start_second;
        let p=(end-at(channel,terminal-1,px)?)/terminal_first;
        let q=(end-at(channel,terminal-2,px)?)/terminal_second;
        let va=a+(a-z)*(start_first/(start_second-start_first));
        let vz=p+(p-q)*(terminal_first/(terminal_second-terminal_first));
        position.observe(end-start)?;velocity.observe(vz-va)?;
        start_stencil.observe(a-z)?;terminal_stencil.observe(p-q)?;
        initial_velocity_hash.update(va.to_bits().to_le_bytes());terminal_velocity_hash.update(vz.to_bits().to_le_bytes());
        for frame in initial+1..terminal{observed_activity=observed_activity.max((at(channel,frame,px)?-start).abs());}
    }}
    let measured=product(&[plane,channels])?;
    b.reserve(16<<10)?;
    Ok(json!({"schema":"asterion.planar-loop-observation/1","sourceSha256":decoded["sourceSha256"],"shape":[height,width,channels],
        "decode":{"container":source["container"],"codec":source["codec"],"track":source["track"],
            "pixelRepresentation":decoded["native"]["pixelRepresentation"]},
        "clock":{"start":clock[initial],"terminal":clock[terminal],"units":"s",
            "sourceFrameIndices":[initial,initial+1,initial+2,terminal-2,terminal-1,terminal],"terminalDistinctSample":true,
            "actualSelectedProbeTimes":[clock[initial],clock[initial+1],clock[initial+2],clock[terminal-2],clock[terminal-1],clock[terminal]]},
        "positionDifference":position.report(measured),"velocityDifference":velocity.report(measured),
        "startStencilDifference":start_stencil.report(measured),"terminalStencilDifference":terminal_stencil.report(measured),
        "startVelocityDigest":format!("{:x}",initial_velocity_hash.finalize()),"terminalVelocityDigest":format!("{:x}",terminal_velocity_hash.finalize()),
        "maximumObservedInteriorSampleChange":observed_activity,
        "endpointDomain":"actual-source-signed-unit-RGBA","velocityUnits":"signed-unit-per-second",
        "velocityEvidence":"two-scale one-sided quadratic raster estimate from actual exact-clock source samples",
        "continuousDerivativeProved":false,"rendererOrLatentEquivalenceProved":false,"playbackRepeatAuthorized":false}))
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]
    fn no_latent_window_needs_original_plane_authority_and_actual_complete_frame_roster(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<22,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&c);
        let plane=json!({"region":"own ink","layer":2,"sourceSha256":"a".repeat(64)});
        let basis=json!({"schema":"asterion.e04-original-layer-recomposition/1",
            "artworkSha256":"b".repeat(64),"authoritySha256":"c".repeat(64),"planes":[plane]});
        let mut program=json!({"authorizedOriginalRecompositions":[basis]});
        let actual=|f|json!({"schema":"asterion.native-artwork-frame-provenance/1","frame":f,
            "completeOriginalLayerDomain":true,"inferredPixels":0,"protectedConflicts":0,
            "independentlyObservedOriginalRenderPlanes":[plane]});
        let mut input=json!({"originalRecomposition":basis,"originalRecompositionFrames":[actual(4),actual(5)]});
        assert_eq!(original_recomposition(&program,&input,4,2,&mut b).unwrap(),Some(&basis));
        input["originalRecompositionFrames"][0]["inferredPixels"]=json!(1);
        assert!(original_recomposition(&program,&input,4,2,&mut b).is_err());
        input["originalRecompositionFrames"][0]=actual(4);
        assert!(original_recomposition(&program,&input,5,2,&mut b).is_err());
        input["originalRecomposition"]["authoritySha256"]=json!("d".repeat(64));
        assert!(original_recomposition(&program,&input,4,2,&mut b).is_err());
        input["originalRecomposition"]=basis;
        program["learnedLayerCompletion"]=json!({});
        assert!(original_recomposition(&program,&input,4,2,&mut b).is_err());
    }

    #[test]
    fn actual_committed_triples_do_not_use_regenerated_overlap_and_check_interior(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<22,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&c);
        let prior=json!([0.,0.25]);let proposal=json!([0.5,0.75,0.5,0.75]);
        let delay=json!({"numerator":1,"denominator":1});
        let result=observe_committed_sequence(proposal.as_array().unwrap(),Some(prior.as_array().unwrap()),
            [1,4,2,1],[2,2,2],&delay,[0.01,0.01],&mut b).unwrap();
        assert_eq!(result["actualAdjacentTriples"],2);
        let bad=json!([0.5,0.75,0.5,-0.75]);
        assert!(observe_committed_sequence(bad.as_array().unwrap(),Some(prior.as_array().unwrap()),
            [1,4,2,1],[2,2,2],&delay,[0.01,0.01],&mut b).is_err());
    }

    #[test]
    fn signed_phase_origin_and_two_actual_cut_bands_are_independent(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<22,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&c);
        let mut program=json!({"schema":"asterion.codec/1","layout":"animation-phase-bands",
            "channels":3,"windowFrames":5,"height":1,"width":1,"probeFrames":2,
            "maximumOverlapRms":0.0,"maximumOverlapAbsolute":0.0});
        let media=json!({"shape":[1,3,5,1,1],"values":[0.,0.1,0.2,0.3,0.4,
            -0.5,-0.4,-0.3,-0.2,-0.1,0.5,0.6,0.7,0.8,0.9]});
        let raw=|start|json!({"request":{"action":"extract","start":start,"media":media}});
        let exit=phase_bands(&program,&raw(0),&mut b).unwrap();
        let entry=phase_bands(&program,&raw(2),&mut b).unwrap();
        assert_eq!(exit["band"],json!([0.,0.1,-0.5,-0.4,0.5,0.6]));
        assert_eq!(entry["band"],json!([0.2,0.3,-0.3,-0.2,0.7,0.8]));
        let mut cut=json!({"request":{"action":"compare-cut","start":2,"media":media,
            "exit":exit["band"],"entry":entry["band"]}});
        let actual=phase_bands(&program,&cut,&mut b).unwrap();
        assert_eq!(actual["preTerminal"]["passed"],true);
        assert_eq!(actual["postTerminal"]["passed"],true);
        cut["request"]["media"]["values"][7]=json!(-0.25);
        let wrong=phase_bands(&program,&cut,&mut b).unwrap();
        assert_eq!(wrong["preTerminal"]["passed"],true);
        assert_eq!(wrong["postTerminal"]["passed"],false);
        program["latentShape"]=json!([1,1,5,1,1]);program["codecFactor"]=json!(1);
        let native=json!({"latent":{"shape":[1,1,5,1,1],"values":[0.,1.,2.,3.,4.]}});
        assert_eq!(owned_latent(&program,&native,-2,5,&mut b).unwrap().unwrap().origin_frame,-2);
    }

    #[test]
    fn original_loop_observer_distinguishes_same_picture_from_opposed_one_sided_velocity(){
        let c=AtomicBool::new(false);let mut b=crate::owned_inference::Budget::new(1<<24,1<<24);
        let recording=|tail:[u8;2]|{
            let red=[128,144,160,192,64,tail[0],tail[1],128];
            let frames=red.into_iter().map(|value|vec![value,0,0,255]).collect::<Vec<_>>();
            let codec=json!({"schema":"asterion.codec/1","format":"mov","input":"media","layout":"RGBA8"});
            let input=json!({"media":{"width":1,"height":1,"frames":frames},
                "durations":vec![json!({"numerator":1,"denominator":1});8]});
            (codec,input)
        };
        let witness=json!({"schema":"asterion.planar-loop-boundary-observation/1",
            "terminalRole":"independently-observed-terminal","width":1,"height":1,"firstFrame":0,"terminalFrame":7,
            "firstTime":{"numerator":0,"denominator":1},"terminalTime":{"numerator":7,"denominator":1}});
        let decoder=json!({"schema":"asterion.codec/1","format":"video","input":"bytes","maximumPixels":64,
            "maximumFramePixels":1,"maximumFrames":12,"maximumEncodedFrameBytes":1024,"maximumMetadataBytes":1<<20,
            "loopObservation":{"minimumProbeSeconds":0.5,"maximumProbeSeconds":2.,"maximumStencilCondition":2.}});
        let (codec,input)=recording([96,112]);
        let closed=crate::owned_codec::encode(&codec,&input,&mut b,&c).unwrap();
        let correct=crate::owned_codec::decode(&decoder,&json!({"bytes":closed["bytes"],"loopWitness":witness}),&mut b,&c).unwrap();
        let correct=&correct["observation"];
        assert_eq!(correct["sourceSha256"],closed["sha256"]);
        assert_eq!(correct["decode"]["container"],"quicktime");
        assert_eq!(correct["decode"]["codec"],"png");
        assert_eq!(correct["decode"]["track"],1);
        assert_eq!(correct["velocityEvidence"],"two-scale one-sided quadratic raster estimate from actual exact-clock source samples");
        assert_eq!(correct["clock"]["sourceFrameIndices"],json!([0,1,2,5,6,7]));
        assert_eq!(correct["positionDifference"]["maximum"],0.);
        assert!(correct["velocityDifference"]["maximum"].as_f64().unwrap()<1e-6);
        assert_eq!(correct["continuousDerivativeProved"],false);
        assert_eq!(correct["playbackRepeatAuthorized"],false);
        let (codec,input)=recording([160,144]);
        let open=crate::owned_codec::encode(&codec,&input,&mut b,&c).unwrap();
        let wrong=crate::owned_codec::decode(&decoder,&json!({"bytes":open["bytes"],"loopWitness":witness}),&mut b,&c).unwrap();
        assert_eq!(wrong["observation"]["positionDifference"]["maximum"],0.);
        assert!(wrong["observation"]["velocityDifference"]["maximum"].as_f64().unwrap()>0.2);
        let mut fake=witness;
        fake["terminalTime"]=json!({"numerator":0,"denominator":1});
        assert!(crate::owned_codec::decode(&decoder,&json!({"bytes":open["bytes"],"loopWitness":fake}),&mut b,&c).is_err());
        let (_,input)=recording([96,112]);
        let scheduled=crate::owned_codec::encode(&json!({"schema":"asterion.codec/1","format":"apng",
            "input":"media","layout":"RGBA8"}),&input,&mut b,&c).unwrap();
        let scheduled_inputs=json!({"bytes":scheduled["bytes"],"loopWitness":fake});
        let error=crate::owned_codec::decode(&decoder,&scheduled_inputs,&mut b,&c).unwrap_err();
        assert!(error.to_string().contains("packet-timed original capture"));
    }

    #[test]
    fn native_sample_replay_authenticates_overlap_and_never_fabricates_terminal_padding(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<22,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&cancel);
        let block=|channel,frame,values:[f64;2]|{
            let mut proof=sample_block_hash(channel,frame,0,2).unwrap();
            for value in values{proof.update(value.to_bits().to_le_bytes());}
            json!({"channel":channel,"frame":frame,"firstPixel":0,"values":values,"digest":format!("{:x}",proof.finalize())})
        };
        // One earlier artifact supplies leading overlap. Current window data
        // ends before the nominal codec extent, leaving no signed padding.
        let groups=json!([[block(0,1,[0.1,0.2]),block(1,1,[0.7,0.8])],
            [block(0,2,[0.3,0.4]),block(0,3,[0.5,0.6]),block(1,2,[0.9,1.]),block(1,3,[-0.1,-0.2])]]);
        let old=reopen_prior_blocks(&groups,2,4,2,1,1,4,&mut b).unwrap();
        assert_eq!(json!(old),json!([0.1,0.2,0.3,0.4,0.5,0.6,null,null,0.7,0.8,0.9,1.,-0.1,-0.2,null,null]));
        let edit=json!({"totalFrames":4,"correction":{"mode":"standalone-appearance-splice","priorProposal":null,
            "firstFrame":2,"lastFrameExclusive":3,"region":{"shape":[1,2],"values":[true,false]},"editable":[true,true]}});
        let candidate=vec![json!(-1.);16];
        let adopted=compose_appearance(&edit,&candidate,Some(&old),2,4,2,1,1,4,&mut b).unwrap().unwrap();
        assert_eq!(json!(adopted),json!([0.1,0.2,-1.,0.4,0.5,0.6,-1.,-1.,0.7,0.8,-1.,1.,-0.1,-0.2,-1.,-1.]));
        let mut duplicate=groups.clone();duplicate[0][1]=groups[0][0].clone();
        assert!(reopen_prior_blocks(&duplicate,2,4,2,1,1,4,&mut b).unwrap_err().to_string().contains("duplicate"));
        let mut broken=groups.clone();broken[0][1]["values"][1]=json!(0.8000000001);
        assert!(reopen_prior_blocks(&broken,2,4,2,1,1,4,&mut b).unwrap_err().to_string().contains("binary64"));
        let mut missing=groups.clone();missing[0].as_array_mut().unwrap().pop();
        assert!(reopen_prior_blocks(&missing,2,4,2,1,1,4,&mut b).unwrap_err().to_string().contains("incomplete"));
        let mut fabricated=groups.clone();fabricated[1][3]=block(1,4,[0.0,0.0]);
        assert!(reopen_prior_blocks(&fabricated,2,4,2,1,1,4,&mut b).unwrap_err().to_string().contains("outside actual"));
    }

    #[test]
    fn standalone_appearance_composition_is_before_commit_and_never_uses_protected_proposals(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<22,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&cancel);
        let input=json!({"totalFrames":6,"correction":{"mode":"standalone-appearance-splice",
            "firstFrame":3,"lastFrameExclusive":4,"region":{"shape":[1,2],"values":[true,true]},"editable":[false,true],
            "priorProposal":{"shape":[1,1,3,1,2],"values":[0.1,0.2,0.3,0.4,0.5,0.6]}}});
        let proposal=vec![json!(1.);6];
        let actual=compose_appearance(&input,&proposal,None,1,3,2,1,2,6,&mut b).unwrap().unwrap();
        assert_eq!(json!(actual),json!([0.1,0.2,0.3,1.,0.5,0.6]));
        let mut observing=input.clone();observing["correction"]["mode"]=json!("observe");
        assert!(compose_appearance(&observing,&proposal,None,1,3,2,1,2,6,&mut b).unwrap().is_none());
    }

    #[test]
    fn correction_preserves_protected_pixels_global_time_and_exact_parent_floats(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<22,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&cancel);
        // A three-frame local window represents global positions [2,3,4].
        // Frame 2 is the overlapping input; frames 3 and 4 are published.
        let prior=[0.1_f64,0.2,0.3,0.4,0.5,0.6];
        let mut digest=sample_hash(2,1,1,3,2).unwrap();
        for n in &prior[2..]{digest.update(n.to_bits().to_le_bytes());}
        let mut input=json!({"totalFrames":5,"correction":{
            "firstFrame":3,"lastFrameExclusive":4,"region":{"shape":[1,2],"values":[true,true]},"editable":[true,false],
            "windowFirstFrame":3,"windowFrameCount":2,"priorSampleDigest":format!("{:x}",digest.finalize()),
            "priorProposal":{"shape":[1,1,3,1,2],"values":prior}}});
        let mut values=prior.map(|n|json!(n));
        values[2]=json!(0.7);
        let admitted=verify_correction(&input,&values,None,1,3,2,1,3,1,2,&mut b).unwrap();
        assert_eq!(admitted["changedSignedUnitSamples"],1);
        values[3]=json!(0.8);
        assert!(verify_correction(&input,&values,None,1,3,2,1,3,1,2,&mut b).unwrap_err().to_string().contains("protected"));
        values[3]=json!(0.4);
        values[4]=json!(0.00000000001);
        assert!(verify_correction(&input,&values,None,1,3,2,1,3,1,2,&mut b).unwrap_err().to_string().contains("out-of-scope"));
        values[4]=json!(0.5);
        // A difference far below conventional 8-bit playback quantization
        // still invalidates the signed native antecedent.
        input["correction"]["priorProposal"]["values"][4]=json!(0.500000000001);
        assert!(verify_correction(&input,&values,None,1,3,2,1,3,1,2,&mut b).unwrap_err().to_string().contains("signed prior"));
    }

    #[test]
    fn narrow_stride_never_rewrites_earlier_committed_samples_or_signed_preroll_with_regenerated_overlap(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<22,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&c);
        let actual=vec![json!(0.1),json!(0.2),json!(0.3),json!(0.4)];
        let first=copy_actual_tail(&actual,None,1,4,3,1,0,4,&mut b).unwrap();
        assert_eq!(first,vec![json!(0.2),json!(0.3),json!(0.4)]);
        let successive=vec![json!(0.21),json!(0.31),json!(0.41),json!(0.5)];
        let next=copy_actual_tail(&successive,Some(&first),1,4,3,1,3,4,&mut b).unwrap();
        assert_eq!(next,vec![json!(0.3),json!(0.4),json!(0.5)]);
        let next_same=copy_actual_tail(&[json!(0.32),json!(0.42),json!(0.51),json!(0.6)],
            Some(&next),1,4,3,1,3,4,&mut b).unwrap();
        assert_eq!(next_same,vec![json!(0.4),json!(0.5),json!(0.6)]);
        let phase=copy_actual_tail(&actual,None,1,4,3,1,3,4,&mut b).unwrap();
        assert_eq!(phase,first);
        assert_eq!(copy_actual_tail(&successive,Some(&phase),1,4,3,1,3,4,&mut b).unwrap(),next);
    }

    #[test]
    fn perfectly_matching_history_does_not_authorize_a_discontinuous_first_new_animation_frame(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<22,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&c);
        let prior=[json!(0.125),json!(0.25)];
        let correct=[json!(0.125),json!(0.25),json!(0.375)];
        let jump=[json!(0.125),json!(0.25),json!(0.9)];
        let clock=json!({"numerator":1,"denominator":24});
        assert_eq!(validate_overlap(&jump,&prior,1,3,2,1,&mut b).unwrap(),(0.,0.));
        assert!(observe_committed_join(&jump,&prior,[1,3,2,1],12,&clock,[0.00001,0.00001],&mut b).is_err());
        let observation=observe_committed_join(&correct,&prior,[1,3,2,1],12,&clock,[0.00001,0.00001],&mut b).unwrap();
        assert_eq!(observation["globalFrames"],json!([10,11,12]));
        assert_eq!(observation["exactFrameDelay"],clock);
    }

    #[test]
    fn shared_windows_with_acceptable_pixels_can_still_reverse_actual_motion_at_a_join(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<22,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&c);
        let previous=[json!(0.),json!(0.08)];
        let reversed=[json!(0.08),json!(0.),json!(-0.08)];
        let correct=[json!(0.01),json!(0.09),json!(0.16)];
        let (rms,absolute)=validate_overlap(&reversed,&previous,1,3,2,1,&mut b).unwrap();
        assert!(rms<=0.09&&absolute<=0.09);
        assert!(observe_overlap_transitions(&reversed,&previous,1,3,2,1,18,[0.05,0.1],&mut b).is_err());
        let receipt=observe_overlap_transitions(&correct,&previous,1,3,2,1,18,[0.05,0.1],&mut b).unwrap();
        assert_eq!(receipt["firstSharedFrame"],18);
        assert_eq!(receipt["actualComparedAdjacentFramePairs"],1);
        let wrapped=observe_overlap_transitions(&correct,&previous,1,3,2,1,-1,[0.05,0.1],&mut b).unwrap();
        assert_eq!(wrapped["firstSharedFrame"],-1);
    }

    #[test]
    fn overlap_matches_each_channel_at_the_real_shared_clock_not_the_last_frame(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<22,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&cancel);
        let samples=|a:&[f64]|a.iter().map(|n|json!(n)).collect::<Vec<_>>();
        let current=samples(&[0.,0.25,1.,1.,-0.25,-0.5,-1.,-1.]);
        let prior=samples(&[0.,0.25,-0.25,-0.5]);
        assert_eq!(validate_overlap(&current,&prior,2,2,1,2,&mut b).unwrap(),(0.,0.));
        let changed=samples(&[0.,0.25,-0.25,0.5]);
        assert_eq!(validate_overlap(&current,&changed,2,2,1,2,&mut b).unwrap(),(0.5,1.));
    }
}
