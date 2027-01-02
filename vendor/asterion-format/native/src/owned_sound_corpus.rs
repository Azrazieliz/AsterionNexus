//! E05 acquisition from actual permission-scoped decoded audio. This is
//! source preparation and learning supervision, not a composed sample,
//! score transcription or claim of artistic quality.
use crate::{Result,operative::{self,Budget},owned_graph::Checked,owned_artwork_flow::{SoundAcquired,sound_encoder,coordinates},owned_inference::{self,Budget as Numeric,Tensor},owned_training::CheckpointStorage,native_kernels::tensor_for};
use serde_json::{json,Value};
use std::{collections::BTreeMap,sync::Arc};
#[path="sound_form_hierarchy.rs"]mod hierarchy;
#[path="sound_future_plan.rs"]pub(crate) mod future_plan;
#[path="sound_macro_realization.rs"]pub(crate) mod macro_realization;
#[path="sound_macro_reprise.rs"]pub(crate) mod macro_reprise;
#[path="sound_production_curriculum.rs"]pub(crate) mod production_curriculum;
#[path="sound_arrangement_language.rs"]pub(crate) mod arrangement_language;
#[path="sound_harmonic_language.rs"]pub(crate) mod harmonic_language;
#[path="sound_timbre_language.rs"]pub(crate) mod timbre_language;
#[path="sound_whole_form.rs"]pub(crate) mod whole_form;
#[path="sound_rhythmic_clock.rs"]pub(crate) mod rhythmic_clock;
#[path="sound_macro_language.rs"]pub(crate) mod macro_language;
#[path="sound_observation_cache.rs"]mod observation_cache;
pub(crate) use hierarchy::{contour_distance as acoustic_contour_distance,CausalHistory,Cell as SoundHistoryCell};
const ROLES:[&str;6]=["sound-structure","long-form-sound","audio-codec","audio-flow","audio-continuation","native-conditioning"];
pub(crate) fn enabled(a:&Value)->bool{a["profile"]=="E05"&&a["source"]["purpose"]=="owned-sound-corpus-acquisition"}
fn rec(shape:&[usize],values:Vec<f32>)->Value{json!({"shape":shape,"dtype":"f32le","values":values})}
fn dimensions(t:&Tensor)->Result<(usize,usize)>{match t.shape.as_slice(){[1,c,n] if *c>0&&*n>0=>Ok((*c,*n)),_=>Err("E_SHAPE: actual NCT Sound window".into())}}
fn actual(row:&Value)->Result<&Value>{
    let mut receipts=row["preparation"].as_array().ok_or("E_EVIDENCE: original Sound preparation")?.iter().filter(|r|r["fields"]["media"]=="/media"&&r["fields"]["valid"]=="/valid");
    let o=&receipts.next().ok_or("E_EVIDENCE: actual original Sound preparation")?["sourceObservation"];let hash=operative::field(o,"sha256")?;
    if receipts.next().is_some()||hash.len()!=64||o["decodedSourceSha256"]!=hash||o["modality"]!="audio"||o["interpretation"]!="actual-decoded-source"||
        o["claimsCanonicalTruth"]!=false||o["window"]["paddingIsObserved"]!=false||o["nativeMetadata"]["packetClockDigest"].as_str().is_none_or(|v|v.len()!=64)||
        row["evidence"].as_array().is_none_or(|e|!e.iter().any(|v|v==hash)){return Err("E_EVIDENCE: exact original audio packet clock required".into());}Ok(o)
}
/// Reuse exact fractional-phase kernels across a rational sample-rate ratio.
/// Filter weights still use the original floating point formula and order;
/// clipped edges are normalized only over source samples actually present.
fn gcd(mut a: usize, mut z: usize) -> usize {
    while z != 0 { let r = a % z; a = z; z = r; } a
}
fn phase_weights(frac:f64, cutoff:f64, radius:i64)->Vec<f64>{
    (-radius..=radius).map(|d|{
        let x=frac-d as f64;
        let a=std::f64::consts::PI*x*cutoff;
        let sinc=if a.abs()<1e-14{1.}else{libm::sin(a)/a};
        let win=if x.abs()<radius as f64{0.5+0.5*libm::cos(std::f64::consts::PI*x/radius as f64)}else{0.};
        cutoff*sinc*win
    }).collect()
}
/// Windowed bandlimited rate adaptation uses only recorded source samples.
/// Missing source intervals remain unobserved, not generated audio. A mono
/// recording can condition both output channels, explicitly as a mono copy.
fn normalize(media:&Tensor,valid:&Tensor,source:&Value,target_rate:usize,n:usize,b:&mut Budget<'_>)->Result<(Tensor,Tensor,Value)>{
    if target_rate==0||n==0{return Err("E_CLOCK: positive Sound projection clock".into());}
    let(c,raw)=dimensions(media)?;if c!=2||media.shape!=valid.shape||media.values.iter().any(|v|!v.is_finite()||!(-1.0..=1.0).contains(v))||valid.values.iter().any(|v|*v!=0.&&*v!=1.){return Err("E_EVIDENCE: actual signed-unit audio and source validity".into());}
    let rate=usize::try_from(source["clock"]["sampleRate"].as_u64().filter(|n|*n>0&&*n<=768000).ok_or("E_CLOCK: actual source audio rate")?)?;
    let actual=source["window"]["validExtent"].as_array().filter(|v|v.len()==2).ok_or("E_SHAPE: valid original audio extent")?;
    let channels=actual[0].as_u64().filter(|v|*v>0&&*v<=2).ok_or("E_SHAPE: actual source channels")? as usize;
    let count=actual[1].as_u64().filter(|v|*v>0&&*v<=raw as u64).ok_or("E_SHAPE: actual source samples")? as usize;
    for ch in 0..2{for t in 0..raw{if valid.values[ch*raw+t]!=if ch<channels&&t<count{1.}else{0.}{return Err("E_EVIDENCE: padded audio cannot become target evidence".into());}}}
    let mono=source["window"]["sourceShape"][1]==1;let visit=source["selection"]["soundVisit"].as_u64().unwrap_or(0);
    let need=(n as u128*rate as u128).div_ceil(target_rate as u128) as usize;let available=count.saturating_sub(need);
    // Subsequent full traversals cover consecutive source subwindows.
    // The final subwindow is aligned to the actual recorded boundary, so
    // partial original tails remain observed rather than silently omitted.
    let windows=source["windows"].as_u64().unwrap_or(1).max(1);
    let stride=need.max(1);let subwindows=available.div_ceil(stride).saturating_add(1);
    let subvisit=(visit/windows)%(subwindows as u64);
    let start=(subvisit as usize).saturating_mul(stride).min(available);
    let cutoff=(target_rate as f64/rate as f64).min(1.);let radius=libm::ceil(16./cutoff)as i64;
    let allocation=(n as u64).checked_mul(16).ok_or("E_LIMIT: projected Sound allocation")?;
    let free=b.limits.memory_bytes.checked_sub(allocation).ok_or("E_RESOURCE_EXHAUSTED: projected Sound PCM")?;
    let taps=(2*radius+1) as usize;
    let common=gcd(rate,target_rate);
    let phase_count=target_rate/common;
    // Common 44.1/48 kHz pairs need only 160 phases. Exotic rates or tiny
    // windows use a scratch kernel rather than allocating a huge phase table.
    // The limit here is a fraction of actual operation memory, not a rate cap.
    let kernel_bytes=(taps as u64).checked_mul(8).ok_or("E_LIMIT: Sound filter kernel")?;
    if rate!=target_rate && kernel_bytes>free{return Err("E_RESOURCE_EXHAUSTED: Sound filter kernel".into());}
    let cache_bytes=(phase_count as u64).checked_mul(kernel_bytes+32).unwrap_or(u64::MAX);
    let cache=rate!=target_rate && phase_count<n && cache_bytes<=free/2;
    let mut phases:Vec<Option<Vec<f64>>>=if cache{vec![None;phase_count]}else{Vec::new()};
    let mut generated=0usize;
    let mut out=vec![0f32;2*n];let mut mask=vec![0f32;2*n];
    for t in 0..n{b.check()?;let numerator=t as u128*rate as u128;let whole=start+usize::try_from(numerator/target_rate as u128)?;if whole>=count{continue;}
        let frac=(numerator%target_rate as u128)as f64/target_rate as f64;
        if rate==target_rate{b.charge(4,0)?;for ch in 0..2{let from=if mono{0}else{ch};if from<channels{out[ch*n+t]=media.values[from*raw+whole];mask[ch*n+t]=1.;}}continue;}
        let scratch;
        let kernel=if cache{
            let phase=((numerator%target_rate as u128) as usize)/common;
            if phases[phase].is_none(){
                b.charge(taps as u64*24,0)?;
                phases[phase]=Some(phase_weights(frac,cutoff,radius));generated+=1;
            }
            phases[phase].as_ref().unwrap()
        }else{
            b.charge(taps as u64*24,0)?;
            scratch=phase_weights(frac,cutoff,radius);generated+=1;&scratch
        };
        b.charge(taps as u64*8,0)?;
        let mut weight=0.;let mut sum=[0.;2];
        for (i,&v) in kernel.iter().enumerate(){
            let at=whole as i128+i as i128-radius as i128;
            if at<0||at>=count as i128{continue;}weight+=v;
            for ch in 0..2{let from=if mono{0}else{ch};if from<channels{sum[ch]+=v*media.values[from*raw+at as usize]as f64;}}
        }
        if weight.abs()>1e-12{for ch in 0..2{if mono||ch<channels{out[ch*n+t]=(sum[ch]/weight).clamp(-1.,1.)as f32;mask[ch*n+t]=1.;}}}
    }
    debug_assert!(!cache||generated<=phase_count);
    if !mask.contains(&1.){return Err("E_EVIDENCE: no actual audio samples on target clock".into());}
    Ok((Tensor::new(vec![1,2,n],out)?,Tensor::new(vec![1,2,n],mask)?,json!({"schema":"asterion.observed-sound-rate-projection/1","sourcePacketClockDigest":source["nativeMetadata"]["packetClockDigest"],"sourceRate":rate,"targetRate":target_rate,"windowStart":source["window"]["start"],"sourceStart":start,"subwindowVisit":subvisit,"subwindowCount":subwindows,"sourceMonoMirrored":mono,"unknownSamplesMasked":true,"inventedAudio":false})))
}
/// The same rate/window projection as training, but on a separately sealed
/// decoded source. No source waveform or reconstructible content is returned.
pub(crate) fn heldout_codec_input(observation:&Value,rate:usize,n:usize,b:&mut Budget<'_>)->Result<(Tensor,Tensor,Value)>{
    let source=&observation["source"];let sha=operative::field(source,"sha256")?;
    if sha.len()!=64||source["decodedSourceSha256"]!=sha||source["modality"]!="audio"||
        source["interpretation"]!="actual-decoded-source"||source["claimsCanonicalTruth"]!=false||
        source["window"]["paddingIsObserved"]!=false||source["nativeMetadata"]["packetClockDigest"].as_str().is_none_or(|v|v.len()!=64){
        return Err("E_EVIDENCE: exact heldout decoded audio source and packet clock".into());
    }
    let media=tensor_for(&observation["fields"]["media"],&Value::Null)?;
    let valid=tensor_for(&observation["fields"]["valid"],&Value::Null)?;
    normalize(&media,&valid,source,rate,n,b)
}
/// Coarse acoustic features from observed samples only. Aggregate broad
/// bands rather than retaining a reconstructible score or wave representation.
fn spectral_observation(media:&Tensor,valid:&Tensor,rate:usize,b:&mut Budget<'_>)->Result<Value>{
    use std::cell::Cell;
    let n=dimensions(media)?.1;let size=1024usize;let step=1024usize;
    let scratch=crate::neutral_view::AcousticSpectrum::workspace_bytes(size)?;
    if scratch>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: planned Sound spectrum".into());}
    let planned=Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
    let mut plan=crate::neutral_view::AcousticSpectrum::new(size,&|work|{
        b.check()?;let next=planned.get().checked_add(work).ok_or("E_LIMIT: planned acoustic work")?;
        if next>remaining{return Err("E_RESOURCE_EXHAUSTED: planned acoustic spectrum".into());}
        planned.set(next);Ok(())
    })?;
    b.charge(planned.get(),0)?;
    let mut bands=[0f64;8];let mut sum=0.;let mut centroid=0.;let mut windows=0usize;
    let borders=[100.,250.,500.,1000.,2000.,4000.,8000.];
    let mut flux=[0f64;8];let mut transitions=0usize;
    for ch in 0..2{let mut previous:Option<[f64;8]>=None;for start in (0..n).step_by(step){
        let stop=(start+size).min(n);let observed=(start..stop).take_while(|i|valid.values[ch*n+i]>0.).count();
        if observed<2{previous.take();continue;}b.check()?;
        let values=(start..start+observed).map(|i|media.values[ch*n+i]as f64).collect::<Vec<_>>();
        let used=Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
        let power=plan.powers(&values,u32::try_from(rate)?,&|work|{
            b.check()?;let next=used.get().checked_add(work).ok_or("E_LIMIT: observed acoustic work")?;
            if next>remaining{return Err("E_RESOURCE_EXHAUSTED: observed acoustic spectrum".into());}used.set(next);Ok(())
        })?;
        b.charge(used.get(),0)?;windows+=1;
        let mut current=[0f64;8];
        for (i,p) in power.into_iter().enumerate(){b.charge(12,0)?;let hz=i as f64*rate as f64/size as f64;let band=borders.partition_point(|edge|hz>=*edge);bands[band]+=p;current[band]+=p;sum+=p;centroid+=hz*p;}
        let energy=current.iter().sum::<f64>();
        // Level-independent spectral transitions differentiate stationary
        // textures from evolving attacks without guessing beats or melody.
        // Partial windows and gaps are not compared as actual transitions.
        if observed==size&&energy>1e-20{
            current.iter_mut().for_each(|p|*p/=energy);
            if let Some(prior)=previous{
                b.charge(32,0)?;transitions+=1;
                for i in 0..8{flux[i]+=(current[i]-prior[i]).max(0.);}
            }
            previous=Some(current);
        }else{previous=None;}
    }}
    Ok(json!({"bandsPermille":if sum>0.{bands.map(|v|(1000.*v/sum).round()as u32)}else{[0;8]},"centroidHz":if sum>0.{(centroid/sum).round()as u32}else{0},"measuredWindows":windows,"positiveSpectralFluxPermille":if transitions>0{flux.map(|v|(1000.*v/transitions as f64).round()as u32)}else{[0;8]},"observedTransitions":transitions,"sourceOnly":true}))
}
fn numerical_observation(media:&Tensor,valid:&Tensor,rate:usize,mono:bool,b:&mut Budget<'_>)->Result<Value>{
    let n=dimensions(media)?.1;let mut bins=Vec::new();let mut overall=0.;let mut total=0usize;
    for i in 0..8{let a=i*n/8;let z=(i+1)*n/8;let mut energy=0.;let mut peak=0f32;let mut crossings=0;let mut count=0;
        for ch in 0..2{for t in a..z{b.charge(8,0)?;if valid.values[ch*n+t]==0.{continue;}let v=media.values[ch*n+t];energy+=(v as f64).powi(2);peak=peak.max(v.abs());count+=1;if t>a&&valid.values[ch*n+t-1]>0.&&v.signum()!=media.values[ch*n+t-1].signum(){crossings+=1;}}}
        overall+=energy;total+=count;bins.push(if count>0{json!([((energy/count as f64).sqrt()*1000.).round() as u32,(peak*1000.).round() as u32,crossings])}else{Value::Null});
    }
    let spectrum=spectral_observation(media,valid,rate,b)?;
    let(mut left,mut right,mut joint,mut paired)=(0f64,0f64,0f64,0usize);
    for t in 0..n{
        b.charge(12,0)?;
        if valid.values[t]==0.||valid.values[n+t]==0.{continue;}
        let l=media.values[t] as f64;let r=media.values[n+t] as f64;
        left+=l*l;right+=r*r;joint+=l*r;paired+=1;
    }
    let stereo=if mono||paired==0||left+right<=1e-20{Value::Null}else{
        json!({"pairedSamples":paired,"coherenceMilli":if left*right>1e-20{Some((1000.*joint/(left*right).sqrt()).round()as i64)}else{None},
            "sideEnergyPermille":(1000.*(left+right-2.*joint).max(0.)/(2.*(left+right))).round()as u32})
    };
    Ok(json!({"bins":bins,"spectrum":spectrum,"stereo":stereo,"observedSamples":total,"rmsMilli":if total>0{(overall/total as f64).sqrt()*1000.}else{0.}}))
}
fn reusable_numerical_observation(row:&Value,source:&Value,media:&Tensor,valid:&Tensor,rate:usize,mono:bool,b:&mut Budget<'_>)->Result<Value>{
    let root=operative::field(source,"sha256")?;
    let rights=&row["memoryRights"];
    // A cached feature grants no reading or training access. The caller
    // has already re-established the exact original/corpus capability.
    // Missing or withdrawn remember/learn authority cannot use this cache.
    if rights["remember"]!=true||rights["learn"]!=true{
        observation_cache::revoke(root);return numerical_observation(media,valid,rate,mono,b);
    }
    let (Some(grant),Some(right),Some(sample),Some(revision))=(row["rightsReceipt"].as_str(),rights["rightsReceipt"].as_str(),row["sampleDigest"].as_str(),row["sourceRevision"].as_str())else{
        return numerical_observation(media,valid,rate,mono,b);
    };
    if grant.is_empty()||right.is_empty()||sample.is_empty()||revision.is_empty(){return numerical_observation(media,valid,rate,mono,b)}
    let maximum=b.limits.memory_bytes/128;
    let hash_work=media.values.len().saturating_add(valid.values.len())as u64+4096;
    if maximum<4096||hash_work>b.limits.work.saturating_sub(b.work)/4{return numerical_observation(media,valid,rate,mono,b)}
    let used=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
    let key=observation_cache::key(&[root,grant,right,sample,revision],&media.shape,rate,mono,&media.values,&valid.values,&|work|{
        b.check()?;let next=used.get().checked_add(work).ok_or("E_LIMIT: Sound exact acoustic observation key")?;
        if next>remaining{return Err("E_RESOURCE_EXHAUSTED: exact acoustic observation key".into());}used.set(next);Ok(())
    })?;b.charge(used.get(),0)?;
    if let Some((value,bytes))=observation_cache::get(&key,maximum){b.charge(bytes.div_ceil(8),0)?;return Ok(value)}
    let value=numerical_observation(media,valid,rate,mono,b)?;
    if let Ok(bytes)=crate::native_program::value_bytes(&value,maximum,0){
        if bytes.div_ceil(8)<=b.limits.work.saturating_sub(b.work){b.charge(bytes.div_ceil(8),0)?;observation_cache::insert(key,root,&value,bytes,maximum)?;}
    }
    Ok(value)
}
fn observed_terms(row:&Value,source:&Value,projection:&Value,media:&Tensor,valid:&Tensor,rate:usize,b:&mut Budget<'_>)->Result<(String,String,Value)>{
    let n=dimensions(media)?.1;
    let mut literal=String::new();let mut known=serde_json::Map::new();if let Some(meta)=row["fields"].get("sound_metadata"){
        let s=&meta["payload"]["source"];let receipts=row["preparation"].as_array().into_iter().flatten().filter(|r|r["operation"]=="acquire/prepare/native-record"&&r["fields"]["sound_metadata"]=="/native").count();
        if receipts!=1||meta["type"]!="acquisition:source-metadata"||meta["payload"]["schema"]!="asterion.nexus-source-metadata/1"||meta["payload"]["epistemic"]!="observed"||meta["payload"]["claimsCanonicalTruth"]!=false||s["contract"]!="asterion.nexus-corpus/1"||s["originalSha256"]!=source["sha256"]{return Err("E_EVIDENCE: Sound metadata belongs to another original".into());}
        for field in ["title","artist","album","genre"]{if let Some(v)=s["metadata"][field].as_str().filter(|v|!v.trim().is_empty()&&!v.chars().any(char::is_control)){known.insert(field.into(),json!(v));literal.push_str(&format!("{field} {}; ",v.trim()));}}
    }
    let original_frames=source["window"]["sourceShape"][2].as_u64().ok_or("E_CLOCK: original Sound extent")?;
    let source_rate=source["clock"]["sampleRate"].as_u64().filter(|v|*v>0).ok_or("E_CLOCK: original Sound rate")?;
    let window_start=source["window"]["start"][1].as_u64().ok_or("E_CLOCK: original Sound window start")?;
    let first=window_start.checked_add(projection["sourceStart"].as_u64().ok_or("E_CLOCK: original Sound subwindow start")?).filter(|v|*v<original_frames).ok_or("E_CLOCK: exact observed Sound subwindow")?;
    let channel=source["window"]["start"][0].as_u64().ok_or("E_CLOCK: original Sound channel start")?;
    // Metadata and scope stay freshly verified, separately from the tiny
    // reusable numeric acoustic summary. No role-specific future target or
    // artistic assessment is stored by this observation cache.
    let mut numeric=reusable_numerical_observation(row,source,media,valid,rate,projection["sourceMonoMirrored"]!=false,b)?;
    let bins=numeric["bins"].take();let spectrum=numeric["spectrum"].take();let stereo=numeric["stereo"].take();
    let observation=json!({"kind":"observed-audio-envelope","rate":rate,"samples":n,"originalFrames":original_frames,"originalRate":source_rate,"sourceWindowStart":first,"sourceChannelOffset":channel,"sourceMetadata":known,"bins":bins,"spectrum":spectrum,"stereo":stereo,"observedSamples":numeric["observedSamples"],"rmsMilli":numeric["rmsMilli"],"semanticScoreObserved":false,"metadataIsObservedNotInferred":true});
    let compact=serde_json::to_string(&json!([first,original_frames,source_rate,channel,bins,spectrum["bandsPermille"],spectrum["centroidHz"]]))?;let brief=format!("{literal}Sound with measured relative envelope and timing; {n} samples at {rate} Hz, observed window within original of {original_frames} samples at {source_rate} Hz");
    Ok((brief,compact,observation))
}
/// Source-scale ordered acoustic form. Unlike the local codec crop, this
/// covers the entire actually decoded original packet window at its own rate.
/// A token budget chooses temporal resolution; it never cuts off the tail or
/// manufactures a complete form from a truncated serialization. Features are
/// intentionally non-invertible: energy, lag-one roughness, transient energy
/// change and stereo side balance, not melody or instrument labels.
pub(crate) fn observed_form(raw:&Tensor,valid:&Tensor,source:&Value,capacity:usize,b:&mut Budget<'_>)->Result<(String,Value)>{
    let(channels,extent)=dimensions(raw)?;
    if channels!=2||raw.shape!=valid.shape{return Err("E_SHAPE: Sound form source clock".into());}
    let count=source["window"]["validExtent"][1].as_u64().filter(|v|*v>0&&*v<=extent as u64).ok_or("E_CLOCK: Sound form source extent")? as usize;
    let actual_channels=source["window"]["validExtent"][0].as_u64().filter(|v|*v>0&&*v<=2).ok_or("E_CLOCK: Sound form source channels")? as usize;
    let rate=source["clock"]["sampleRate"].as_u64().filter(|v|*v>0).ok_or("E_CLOCK: Sound form source rate")?;
    // One byte per quantized feature plus delimiters, and reserve BOS/EOS.
    // The acquired byte-complete tokenizer may merge these bytes but cannot
    // expand them. A segment is at least 20 ms unless the original is shorter.
    let segments=capacity.checked_sub(5).map(|v|v/6).filter(|v|*v>0).ok_or("E_MODEL: admitted Sound form capacity")?
        .min((count as u128*50/rate as u128).max(1) as usize).min(count);
    let mut measurements=Vec::with_capacity(segments);
    let mut peak_power=0f64;
    let mut previous_power=None;
    for segment in 0..segments{
        let first=(segment as u128*count as u128/segments as u128) as usize;
        let end=((segment+1) as u128*count as u128/segments as u128) as usize;
        let(mut power,mut diff,mut pairs,mut stereo,mut joint)=(0f64,0f64,0usize,0f64,0f64);
        let mut observed=0usize;
        for t in first..end{
            b.charge(32,0)?;
            for ch in 0..actual_channels{
                let i=ch*extent+t;
                if valid.values[i]!=1.{return Err("E_EVIDENCE: Sound form includes unobserved samples".into());}
                let v=raw.values[i] as f64;
                power+=v*v;observed+=1;
                // Include true cross-segment continuity without touching
                // preceding or following unobserved source samples.
                if t>0&&valid.values[i-1]==1.{let delta=v-raw.values[i-1] as f64;diff+=delta*delta;pairs+=1;}
            }
            if actual_channels==2{
                let l=raw.values[t] as f64;let r=raw.values[extent+t] as f64;
                stereo+=(l-r)*(l-r);joint+=l*l+r*r;
            }
        }
        let energy=power/observed as f64;
        let roughness=if pairs>0&&energy>1e-20{(diff/pairs as f64/(4.*energy)).clamp(0.,1.)}else{0.};
        let transition=previous_power.map(|v:f64|if v+energy>1e-20{(energy-v)/(energy+v)}else{0.});
        previous_power=Some(energy);
        let side=if actual_channels==2&&joint>1e-20{Some((stereo/(2.*joint)).clamp(0.,1.))}else{None};
        peak_power=peak_power.max(energy);
        measurements.push((energy,roughness,transition,side));
    }
    let digit=|value:f64|char::from_digit((15.*value.clamp(0.,1.)).round() as u32,16).unwrap();
    let mut text=String::from("F1:");
    for(energy,roughness,transition,side) in measurements{
        if text.len()>3{text.push(';');}
        text.push(digit(if peak_power>1e-20{(energy/peak_power).sqrt()}else{0.}));
        text.push(digit(roughness.sqrt()));
        text.push(transition.map(|v|digit((v+1.)*0.5)).unwrap_or('?'));
        text.push(side.map(digit).unwrap_or('?'));
    }
    if text.len()+2>capacity{return Err("E_INVARIANT: complete ordered Sound form token budget".into());}
    let first=source["window"]["start"][1].as_u64().ok_or("E_CLOCK: Sound form original start")?;
    let original=source["window"]["sourceShape"][2].as_u64().ok_or("E_CLOCK: Sound form original extent")?;
    if first.checked_add(count as u64).is_none_or(|end|end>original){return Err("E_EVIDENCE: Sound form exceeds original extent".into());}
    Ok((text,json!({"schema":"asterion.observed-sound-form/1","sourceRate":rate,"sourceWindowStart":first,
        "sourceFrames":count,"originalFrames":original,"segments":segments,"channels":actual_channels,
        "features":["relativeRms","normalizedRoughness","signedEnergyTransition","stereoSideRatio"],
        "wholeDecodedWindow":true,"wholeOriginal":first==0&&count as u64==original,"semanticScoreObserved":false})))
}
/// Acquire hierarchical observed contrasts over the full decoded source
/// clock. Each parent is a duration-weighted merge of actual child samples;
/// no tail cropping or assumed beat/key is used.
pub(crate) fn observed_form_hierarchy(raw:&Tensor,valid:&Tensor,source:&Value,capacity:usize,b:&mut Budget<'_>)->Result<(String,Value)>{
    let(channels,extent)=dimensions(raw)?;
    if channels!=2||raw.shape!=valid.shape{return Err("E_SHAPE: Sound hierarchy source clock".into());}
    let count=source["window"]["validExtent"][1].as_u64().filter(|v|*v>0&&*v<=extent as u64).ok_or("E_CLOCK: Sound hierarchy source extent")? as usize;
    let actual_channels=source["window"]["validExtent"][0].as_u64().filter(|v|*v>0&&*v<=2).ok_or("E_CLOCK: Sound hierarchy source channels")? as usize;
    let rate=source["clock"]["sampleRate"].as_u64().filter(|v|*v>0).ok_or("E_CLOCK: Sound hierarchy rate")?;
    // Fine and coarse cells both consume the signed token grant. Full
    // temporal coverage is retained even at larger original resolutions.
    let segments=capacity.checked_sub(14).map(|v|v/14).filter(|v|*v>0).ok_or("E_MODEL: admitted Sound hierarchy capacity")?
        .min((count as u128*50/rate as u128).max(1) as usize).min(count);
    let scratch=(segments as u64).checked_mul(384).ok_or("E_LIMIT: Sound hierarchy cells")?;
    if scratch>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: Sound hierarchy cells".into());}
    let mut cells=Vec::with_capacity(segments);
    for segment in 0..segments{
        let first=(segment as u128*count as u128/segments as u128) as usize;
        let end=((segment+1) as u128*count as u128/segments as u128) as usize;
        let(mut power,mut derivative,mut pairs,mut stereo,mut joint)=(0f64,0f64,0u64,0f64,0f64);
        for t in first..end{
            b.charge(32,0)?;
            for ch in 0..actual_channels{
                let i=ch*extent+t;
                if valid.values[i]!=1.{return Err("E_EVIDENCE: hierarchy cannot include unobserved audio".into());}
                let v=raw.values[i] as f64;
                power+=v*v;
                if t>0&&valid.values[i-1]==1.{let delta=v-raw.values[i-1] as f64;derivative+=delta*delta;pairs+=1;}
            }
            if actual_channels==2{let l=raw.values[t] as f64;let r=raw.values[extent+t] as f64;
                stereo+=(l-r)*(l-r);joint+=l*l+r*r;}
        }
        let frames=(end-first)as u64;
        cells.push(hierarchy::Cell::leaf(frames,frames*actual_channels as u64,power,pairs,derivative,stereo,joint,actual_channels==2));
    }
    let levels=hierarchy::hierarchy_levels(cells);
    let total=levels.last().and_then(|v|v.first()).ok_or("E_INTEGRITY: Sound hierarchy root")?.frames;
    if total!=count as u64{return Err("E_INTEGRITY: Sound hierarchy lost original tail".into());}
    let used=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
    let text=hierarchy::encode(&levels,capacity,&|work|{
        b.check()?;let next=used.get().checked_add(work).ok_or("E_LIMIT: Sound form hierarchy work")?;
        if next>remaining{return Err("E_RESOURCE_EXHAUSTED: Sound form hierarchy".into());}
        used.set(next);Ok(())
    })?;
    b.charge(used.get(),0)?;
    let first=source["window"]["start"][1].as_u64().ok_or("E_CLOCK: Sound hierarchy original start")?;
    let original=source["window"]["sourceShape"][2].as_u64().ok_or("E_CLOCK: Sound hierarchy original extent")?;
    if first.checked_add(count as u64).is_none_or(|end|end>original){return Err("E_EVIDENCE: Sound hierarchy exceeds original extent".into());}
    Ok((text,json!({"schema":"asterion.observed-sound-form/2","sourceRate":rate,"sourceWindowStart":first,
        "sourceFrames":count,"originalFrames":original,"segments":segments,"levelCells":levels.iter().map(Vec::len).collect::<Vec<_>>(),
        "wholeDecodedWindow":true,"wholeOriginal":first==0&&count as u64==original,"semanticScoreObserved":false,
        "relationships":["relativeEnergy","roughness","signedTransition","stereoSide","withinParentContrast","withinParentContour","accentRecurrence"]})))
}
/// Causal context for the continuation stage. Only original raw samples
/// strictly before the first novel target sample are admitted. The closure
/// is trained on the same streaming representation used in production.
fn causal_training_history(raw:&Tensor,valid:&Tensor,source:&Value,projection:&Value,target_rate:usize,prefix:usize,
    capacity:usize,b:&mut Budget<'_>)->Result<(Option<String>,Value)>{
    let(_,extent)=dimensions(raw)?;
    let rate=source["clock"]["sampleRate"].as_u64().filter(|v|*v>0).ok_or("E_CLOCK: causal source rate")?;
    let count=source["window"]["validExtent"][1].as_u64().filter(|v|*v>0&&*v<=extent as u64).ok_or("E_CLOCK: causal source extent")? as usize;
    let channels=source["window"]["validExtent"][0].as_u64().filter(|v|*v>0&&*v<=2).ok_or("E_CLOCK: causal source channels")? as usize;
    let start=projection["sourceStart"].as_u64().ok_or("E_CLOCK: causal projection start")? as usize;
    let before=usize::try_from((prefix as u128*rate as u128)/target_rate as u128)?;
    let end=start.checked_add(before).ok_or("E_LIMIT: causal Sound boundary")?.min(count);
    let absolute=source["window"]["start"][1].as_u64().ok_or("E_CLOCK: causal original offset")?;
    let receipt=json!({"schema":"asterion.causal-sound-history/1","originalStart":absolute,
        "observedFrames":end,"novelTargetStart":absolute.checked_add(end as u64).ok_or("E_LIMIT: causal original boundary")?,
        "usesFutureTarget":false,"sourceRate":rate});
    if capacity<28||end==0{return Ok((None,receipt));}
    let mut history=CausalHistory::new(rate,channels,capacity)?;
    let work=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
    let charge=|w|{
        b.check()?;let next=work.get().checked_add(w).ok_or("E_LIMIT: causal Sound history work")?;
        if next>remaining{return Err("E_RESOURCE_EXHAUSTED: causal Sound history".into());}
        work.set(next);Ok(())
    };
    for t in 0..end{
        let mut frame=[0.;2];
        for ch in 0..channels{
            if valid.values[ch*extent+t]!=1.{return Err("E_EVIDENCE: causal Sound history unobserved sample".into());}
            frame[ch]=raw.values[ch*extent+t] as f64;
        }
        history.append(&frame[..channels],&charge)?;
    }
    let text=history.descriptor(capacity,&charge)?;
    b.charge(work.get(),0)?;
    Ok((text,receipt))
}
/// Independent next interval supervision at the actual source clock. Use
/// no resampled interpolation in the causal predictor's history.
fn observed_future(raw:&Tensor,valid:&Tensor,source:&Value,projection:&Value,target_rate:usize,prefix:usize,b:&mut Budget<'_>)->Result<Option<char>>{
    let (_,frames)=dimensions(raw)?;
    let channels=source["window"]["validExtent"][0].as_u64().filter(|v|*v>0&&*v<=2).ok_or("E_CLOCK: forecast channels")? as usize;
    let rate=source["clock"]["sampleRate"].as_u64().filter(|v|*v>0).ok_or("E_CLOCK: forecast original rate")?;
    let span=usize::try_from((prefix as u128*rate as u128)/target_rate as u128)?;
    let start=projection["sourceStart"].as_u64().ok_or("E_CLOCK: forecast original start")? as usize;
    let boundary=start.checked_add(span).ok_or("E_LIMIT: forecast source boundary")?;
    let extent=frames.checked_mul(channels).ok_or("E_LIMIT: forecast sample extent")?;
    let used=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
    let result=future_plan::observed(&raw.values[..extent],&valid.values[..extent],channels,frames,boundary,span,&|work|{
        b.check()?;let next=used.get().checked_add(work).ok_or("E_LIMIT: forecast evidence work")?;
        if next>remaining{return Err("E_RESOURCE_EXHAUSTED: forecast acoustic evidence".into());}used.set(next);Ok(())
    })?;
    b.charge(used.get(),0)?;Ok(result)
}
/// Source-clock macro lesson centered within the actual decoded window.
/// The long-form target follows history only; waveform supervision uses
/// this category only for local novel intervals genuinely within its span.
fn macro_lesson(raw:&Tensor,valid:&Tensor,source:&Value,projection:&Value,target_rate:usize,prefix:usize,
    target_frames:usize,capacity:usize,for_waveform:bool,language:bool,b:&mut Budget<'_>)->Result<Option<(String,char,Value)>>{
    let (_,frames)=dimensions(raw)?;
    let channels=source["window"]["validExtent"][0].as_u64().filter(|v|*v>0&&*v<=2).ok_or("E_CLOCK: macro source channels")? as usize;
    let observed=source["window"]["validExtent"][1].as_u64().filter(|n|*n>0&&*n<=frames as u64).ok_or("E_CLOCK: macro source frames")? as usize;
    let rate=source["clock"]["sampleRate"].as_u64().filter(|v|*v>0).ok_or("E_CLOCK: macro source rate")?;
    let span=usize::try_from(future_plan::macro_frames(rate)?)?;
    let origin=observed/2;
    if origin<span||origin.checked_add(span).is_none_or(|n|n>observed){return Ok(None)}
    if for_waveform{
        let start=projection["sourceStart"].as_u64().ok_or("E_CLOCK: macro actual projection start")? as usize;
        let local_start=start.checked_add(usize::try_from((prefix as u128*rate as u128)/target_rate as u128)?).ok_or("E_LIMIT: macro local start")?;
        let local_end=start.checked_add(usize::try_from((target_frames as u128*rate as u128).div_ceil(target_rate as u128))?).ok_or("E_LIMIT: macro local end")?;
        if local_start<origin||local_end>origin+span{return Ok(None)}
    }
    let extent=frames.checked_mul(channels).ok_or("E_LIMIT: macro actual sample extent")?;
    let used=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
    let label=future_plan::macro_observed(&raw.values[..extent],&valid.values[..extent],channels,frames,origin,rate,&|work|{
        b.check()?;let next=used.get().checked_add(work).ok_or("E_LIMIT: macro source work")?;
        if next>remaining{return Err("E_RESOURCE_EXHAUSTED: macro observed acoustic evidence".into());}used.set(next);Ok(())
    })?;
    b.charge(used.get(),0)?;
    let Some(label)=label else{return Ok(None)};
    let (history,pin)=causal_training_history(raw,valid,source,&json!({"sourceStart":origin}),target_rate,0,capacity,b)?;
    let prior=if language{
        let used=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
        let text=arrangement_language::prior_context(&raw.values,&valid.values,channels,frames,origin-span,origin,rate as usize,&|w|{
            b.check()?;let next=used.get().checked_add(w).ok_or("E_LIMIT: preceding Sound vocabulary work")?;
            if next>remaining{return Err("E_RESOURCE_EXHAUSTED: preceding Sound vocabulary".into());}used.set(next);Ok(())
        })?;b.charge(used.get(),0)?;Some(text)
    }else{None};
    Ok(history.map(|history|{let mut receipt=json!({"policy":future_plan::MACRO_POLICY,"history":pin,
        "sourceIntervalFrames":span,"sourceRate":rate,"category":label.to_string(),
        "targetInPredictorContext":false,"supervisedWaveformCondition":for_waveform});
        if let Some(text)=prior{receipt["priorLanguage"]=json!({"policy":macro_language::POLICY,"context":text,"sourceStart":origin-span,"sourceEnd":origin,"usesFutureTarget":false});}
        (history,label,receipt)
    }))
}
fn encoded(raw:&str,cap:usize,lex:&Value,b:&mut Budget<'_>)->Result<Vec<i64>>{
    let c=b.cancellation();let mut n=Numeric::new(b.limits.memory_bytes,b.limits.work.saturating_sub(b.work));
    let mut text=raw;let out=loop{let ids=crate::owned_decode::literal_observed_tokens(text.as_bytes(),lex,&mut n,c)?;if ids.len()<=cap{break ids;}let Some((i,_))=text.char_indices().last()else{return Err("E_CAPACITY: Sound observation tokens".into());};text=&text[..i];};
    b.record_observed(n.work,0,false)?;Ok(out.into_iter().map(|i|i as i64).collect())
}
fn put(fields:&mut serde_json::Map<String,Value>,key:&str,v:Value)->Result<()>{if fields.insert(key.into(),v).is_some(){return Err("E_EVIDENCE: source may not supply derived sound fields".into());}Ok(())}
pub(crate) fn admit(a:&Value,recipe:&Value,graphs:&BTreeMap<String,Value>,b:&mut Budget<'_>)->Result<()>{if !enabled(a){return Ok(());}let stages=recipe["stages"].as_array().filter(|r|r.len()==ROLES.len()).ok_or("E_MODEL: actual Sound curriculum")?;
    for(i,role)in ROLES.iter().enumerate(){b.branch()?;if stages[i]["graph"]!=*role||!graphs.contains_key(*role){return Err("E_MODEL: complete Sound curriculum ordering".into());}}
    let _=sound_encoder(&graphs["audio-codec"],&graphs["audio-flow"]["inputs"]["state"]["shape"])?;Ok(())}
pub(crate) fn slice_ceiling(a:&Value,r:&Value,cp:&Value,counts:&BTreeMap<String,u64>,b:&mut Budget<'_>)->Result<Option<u64>>{if !enabled(a){return Ok(None);}let stages=r["stages"].as_array().ok_or("E_MODEL: Sound stages")?;let total=stages.iter().map(|s|s["weight"].as_u64().unwrap_or(0)).sum::<u64>();if total==0{return Err("E_MODEL: Sound stage schedule".into());}let mut pos=cp["step"].as_u64().unwrap_or(0)%total;for s in stages{b.branch()?;let w=s["weight"].as_u64().unwrap_or(0);if pos<w{return Ok(Some((w-pos).min(*counts.get(operative::field(s,"name")?).ok_or("E_MODEL: Sound population")?)));}pos-=w;}Err("E_INVARIANT: Sound stage clock".into())}
/// Explicit acoustic instruction lesson grounded in the actual novel target
/// interval, never supplied to an ordinary under-specified continuation.
fn lexical_goal(raw:&Tensor,valid:&Tensor,source:&Value,projection:&Value,target_rate:usize,n:usize,prefix:usize,harmonic:bool,timbre:bool,b:&mut Budget<'_>)->Result<Option<(String,Value)>>{
    let (_,extent)=dimensions(raw)?;
    let channels=source["window"]["validExtent"][0].as_u64().filter(|v|*v>0&&*v<=2).ok_or("E_CLOCK: arrangement goal channels")? as usize;
    let count=source["window"]["validExtent"][1].as_u64().and_then(|v|usize::try_from(v).ok()).ok_or("E_CLOCK: arrangement goal source extent")?;
    let rate=source["clock"]["sampleRate"].as_u64().and_then(|v|usize::try_from(v).ok()).filter(|v|*v>0).ok_or("E_CLOCK: arrangement goal original rate")?;
    let project=projection["sourceStart"].as_u64().and_then(|v|usize::try_from(v).ok()).ok_or("E_CLOCK: arrangement goal source offset")?;
    let start=project.checked_add(usize::try_from(prefix as u128*rate as u128/target_rate as u128)?).ok_or("E_CLOCK: novel Sound goal origin")?;
    let end=project.checked_add(usize::try_from((n as u128*rate as u128).div_ceil(target_rate as u128))?).ok_or("E_CLOCK: novel Sound goal end")?.min(count);
    let used=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
    let charge=|work|{b.check()?;let next=used.get().checked_add(work).ok_or("E_LIMIT: arrangement goal work")?;
        if next>remaining{return Err("E_RESOURCE_EXHAUSTED: arrangement goal evidence".into());}used.set(next);Ok(())};
    let harmonic=harmonic&&harmonic_language::work_bound(rate,end.saturating_sub(start),channels)?<=remaining/2;
    let goal=if harmonic&&timbre{arrangement_language::goal_timbre(&raw.values,&valid.values,channels,extent,start,end,rate,b.limits.memory_bytes,&charge)?}
        else if harmonic{arrangement_language::goal_harmonic(&raw.values,&valid.values,channels,extent,start,end,rate,b.limits.memory_bytes,&charge)?}
        else{arrangement_language::goal(&raw.values,&valid.values,channels,extent,start,end,rate,&charge)?};
    b.charge(used.get(),0)?;
    let first=source["window"]["start"][1].as_u64().ok_or("E_CLOCK: arrangement goal original start")?;
    Ok(goal.map(|goal|(goal,json!({"policy":arrangement_language::POLICY,"sourceStart":first,"observedTargetStart":start,"observedTargetEnd":end,"sourceRate":rate,
        "explicitSupervisedGoal":true,"ordinaryCausalHistoryUsesFuture":false,"independentMusicalQualityAccepted":false}))))
}
/// A distinct owner-imported stem lesson enters the same real native
/// context encoder used by ordinary multi-role production. Metadata alone
/// cannot manufacture a lesson: exact verified target media/clock and actual
/// peer observation receipts are required in the captured native record.
/// The teacher target is always derived from the actual raw target below,
/// never copied from the preceding stems or their observations.
fn ensemble_lesson(row:&Value,source:&Value,projection:&Value,role:&str,target_rate:usize,n:usize)->Result<Option<(String,Value)>>{
    let meta=&row["fields"]["sound_metadata"]["payload"]["source"];
    let Some(lesson)=meta["provenance"].get("soundEnsembleObservation")else{return Ok(None)};
    let rate=source["clock"]["sampleRate"].as_u64().filter(|v|*v>0).ok_or("E_CLOCK: original aligned stem rate")?;
    let frames=source["window"]["sourceShape"][2].as_u64().ok_or("E_CLOCK: original aligned stem frames")?;
    if lesson["policy"]!="asterion.original-aligned-sound-stem-lesson/1"||lesson["sameObservedClock"]!=true||
        lesson["targetIncludedInContext"]!=false||lesson["independentQualityAccepted"]!=false||
        lesson["target"]["originalSha256"]!=source["sha256"]||lesson["target"]["assetId"]!=meta["assetId"]||
        lesson["target"]["assetRevision"]!=meta["assetRevision"]||meta["memoryRights"]["learn"]!=true||meta["memoryRights"]["remember"]!=true{
        return Err("E_EVIDENCE: actual owner-approved aligned stem lesson".into())
    }
    let from=source["window"]["start"][1].as_u64().ok_or("E_CLOCK: original aligned stem start")?;
    let available=source["window"]["validExtent"][1].as_u64().ok_or("E_CLOCK: actual aligned stem valid extent")?;
    let source_end=from.checked_add(available).filter(|x|*x<=frames).ok_or("E_CLOCK: exact aligned stem source extent")?;
    let (a,z)=if role=="long-form-sound"{(from,source_end)}else{
        let a=from.checked_add(projection["sourceStart"].as_u64().ok_or("E_CLOCK: aligned target origin")?).ok_or("E_LIMIT: aligned target origin")?;
        let width=u64::try_from((n as u128*rate as u128).div_ceil(target_rate as u128))?;
        (a,a.checked_add(width).ok_or("E_LIMIT: aligned target extent")?.min(source_end))
    };
    if a>=z{return Ok(None)}
    let sections=lesson["sections"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: aligned stem section roster")?;
    let mut at=0u64;let mut selected=None;
    let peers=lesson["priorRoles"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: independent companion stem roster")?;
    let mut ids=std::collections::BTreeSet::new();
    for peer in peers{
        let sha=operative::field(peer,"originalSha256")?;if sha==source["sha256"].as_str().unwrap_or("")||!ids.insert(sha)||
            peer["authority"].as_str().is_none_or(|v|v.len()!=64){return Err("E_EVIDENCE: independent companion source".into())}
    }
    for (i,s) in sections.iter().enumerate(){
        let ctx=&s["context"];let end=ctx["sectionEnd"].as_u64().ok_or("E_CLOCK: aligned stem section end")?;
        if ctx["section"]!=i||ctx["sectionStart"]!=at||end<=at||ctx["totalFrames"]!=frames||ctx["sampleRate"]!=rate||
            ctx["priorRoles"].as_array().is_none_or(|rows|rows.len()!=peers.len())||s["target"]["start"]!=at||s["target"]["end"]!=end{
            return Err("E_EVIDENCE: actual aligned stem section geometry".into())
        }
        for (prior,peer) in ctx["priorRoles"].as_array().unwrap().iter().zip(peers){
            if prior["source"]!=peer["originalSha256"]||prior["role"]!=peer["role"]{return Err("E_EVIDENCE: actual independent stem role mapping".into())}
        }
        let context=crate::native_session::sound_sequence::role_context::Context::lesson(ctx,rate)?;
        // A decoded target spanning two authored sections cannot be mislabeled
        // as a single-role lesson. It remains ordinary single-recording evidence.
        if a>=at&&z<=end{selected=Some((context.apply(operative::field(lesson,"brief")?),ctx.clone()));}
        at=end;
    }
    if at!=frames{return Err("E_CLOCK: aligned stem sections do not cover actual original".into())}
    Ok(selected)
}
pub(crate) fn derive(a:&Value,checked:&Checked,cp:&Value,store:&dyn CheckpointStorage,rows:&mut BTreeMap<(String,u64),Arc<Value>>,maximum:u64,b:&mut Budget<'_>)->Result<u64>{if !enabled(a){return Ok(0);}let mut held=0;let codec=&checked.graphs["audio-codec"];let n=codec["inputs"]["media"]["shape"][2].as_u64().ok_or("E_MODEL: Sound codec extent")? as usize;let rate=a["source"]["ownedArchitecture"]["sample_rate"].as_u64().ok_or("E_MODEL: Sound rate")? as usize;
    let lex=crate::native_session::artwork_corpus_tokenizer(a,b)?;
    for ((name,ordinal),shared) in rows.iter_mut(){b.check()?;let stage=checked.recipe["stages"].as_array().and_then(|r|r.iter().find(|s|s["name"]==*name)).ok_or("E_MODEL: Sound stage")?;let role=operative::field(stage,"graph")?;let graph=&checked.graphs[role];let row=Arc::get_mut(shared).ok_or("E_INVARIANT: Sound sample alias")?;let source=actual(row)?.clone();
        let raw=tensor_for(&row["fields"]["media"],&Value::Null)?;let raw_valid=tensor_for(&row["fields"]["valid"],&Value::Null)?;let (media,valid,projection)=normalize(&raw,&raw_valid,&source,rate,n,b)?;
        let (mut brief,mut structure,mut observation)=observed_terms(row,&source,&projection,&media,&valid,rate,b)?;
        let future_enabled=a["source"]["soundAcousticForecast"]==future_plan::POLICY;
        let macro_enabled=a["source"]["soundAcousticMacroForecast"]==future_plan::MACRO_POLICY;
        let prefix=a["source"]["soundProfile"]["long_form"]["prefixSamples"].as_u64().ok_or("E_MODEL: Sound prefix")? as usize;
        let score_cap=a["source"]["soundProfile"]["token_capacity"].as_u64().ok_or("E_MODEL: Sound score extent")? as usize;
        let causal_production=a["source"]["soundCausalProductionCurriculum"]==production_curriculum::POLICY;
        let arrangement=a["source"]["soundArrangementLanguage"]==arrangement_language::POLICY;
        let intent_edition=matches!(a["source"]["soundCapacityEdition"].as_str(),Some("nexus.sound.studio.v11"|"nexus.sound.concert.v11"|"nexus.sound.symphonic.v11"|"nexus.sound.orchestral.v11"));
        let compositional_intent=a["source"]["soundIntentCurriculum"]==production_curriculum::INTENT_POLICY;
        if compositional_intent!=intent_edition||a["source"].get("soundIntentCurriculum").is_some()&&!compositional_intent{
            return Err("E_MODEL: observed compositional Sound intent course".into());
        }
        let edition=intent_edition||matches!(a["source"]["soundCapacityEdition"].as_str(),Some("nexus.sound.studio.v5"|"nexus.sound.concert.v5"|"nexus.sound.symphonic.v5"|"nexus.sound.studio.v6"|"nexus.sound.concert.v6"|"nexus.sound.symphonic.v6"|"nexus.sound.studio.v7"|"nexus.sound.concert.v7"|"nexus.sound.symphonic.v7"|"nexus.sound.orchestral.v7"|"nexus.sound.studio.v8"|"nexus.sound.concert.v8"|"nexus.sound.symphonic.v8"|"nexus.sound.orchestral.v8"|"nexus.sound.studio.v9"|"nexus.sound.concert.v9"|"nexus.sound.symphonic.v9"|"nexus.sound.orchestral.v9"|"nexus.sound.studio.v10"|"nexus.sound.concert.v10"|"nexus.sound.symphonic.v10"|"nexus.sound.orchestral.v10"));
        if arrangement!=edition||a["source"].get("soundArrangementLanguage").is_some()&&!arrangement||arrangement&&(!causal_production||!macro_enabled||!future_enabled){return Err("E_MODEL: exact observed Sound arrangement-language edition".into());}
        let rhythm=a["source"]["soundRhythmicClock"]==rhythmic_clock::POLICY;
        let rhythm_edition=intent_edition||matches!(a["source"]["soundCapacityEdition"].as_str(),Some("nexus.sound.studio.v6"|"nexus.sound.concert.v6"|"nexus.sound.symphonic.v6"|"nexus.sound.studio.v7"|"nexus.sound.concert.v7"|"nexus.sound.symphonic.v7"|"nexus.sound.orchestral.v7"|"nexus.sound.studio.v8"|"nexus.sound.concert.v8"|"nexus.sound.symphonic.v8"|"nexus.sound.orchestral.v8"|"nexus.sound.studio.v9"|"nexus.sound.concert.v9"|"nexus.sound.symphonic.v9"|"nexus.sound.orchestral.v9"|"nexus.sound.studio.v10"|"nexus.sound.concert.v10"|"nexus.sound.symphonic.v10"|"nexus.sound.orchestral.v10"));
        if rhythm!=rhythm_edition||a["source"].get("soundRhythmicClock").is_some()&&!rhythm||rhythm&&!arrangement{return Err("E_MODEL: observed Sound accent clock edition".into())}
        let macro_language=a["source"]["soundObservedMacroLanguage"]==macro_language::POLICY;
        let language_edition=intent_edition||matches!(a["source"]["soundCapacityEdition"].as_str(),Some("nexus.sound.studio.v7"|"nexus.sound.concert.v7"|"nexus.sound.symphonic.v7"|"nexus.sound.orchestral.v7"|"nexus.sound.studio.v8"|"nexus.sound.concert.v8"|"nexus.sound.symphonic.v8"|"nexus.sound.orchestral.v8"|"nexus.sound.studio.v9"|"nexus.sound.concert.v9"|"nexus.sound.symphonic.v9"|"nexus.sound.orchestral.v9"|"nexus.sound.studio.v10"|"nexus.sound.concert.v10"|"nexus.sound.symphonic.v10"|"nexus.sound.orchestral.v10"));
        if macro_language!=language_edition||a["source"].get("soundObservedMacroLanguage").is_some()&&!macro_language||macro_language&&!rhythm{return Err("E_MODEL: observed Sound macro-language edition".into())}
        let harmonic=a["source"]["soundHarmonicLanguage"]==harmonic_language::POLICY;
        let harmonic_edition=intent_edition||matches!(a["source"]["soundCapacityEdition"].as_str(),Some("nexus.sound.studio.v8"|"nexus.sound.concert.v8"|"nexus.sound.symphonic.v8"|"nexus.sound.orchestral.v8"|"nexus.sound.studio.v9"|"nexus.sound.concert.v9"|"nexus.sound.symphonic.v9"|"nexus.sound.orchestral.v9"|"nexus.sound.studio.v10"|"nexus.sound.concert.v10"|"nexus.sound.symphonic.v10"|"nexus.sound.orchestral.v10"));
        if harmonic!=harmonic_edition||a["source"].get("soundHarmonicLanguage").is_some()&&!harmonic||harmonic&&!macro_language{return Err("E_MODEL: observed harmonic Sound source edition".into())}
        let global_form=a["source"]["soundWholeForm"]==whole_form::POLICY;
        let global_edition=intent_edition||matches!(a["source"]["soundCapacityEdition"].as_str(),Some("nexus.sound.studio.v9"|"nexus.sound.concert.v9"|"nexus.sound.symphonic.v9"|"nexus.sound.orchestral.v9"|"nexus.sound.studio.v10"|"nexus.sound.concert.v10"|"nexus.sound.symphonic.v10"|"nexus.sound.orchestral.v10"));
        if global_form!=global_edition||a["source"].get("soundWholeForm").is_some()&&!global_form||global_form&&!harmonic{return Err("E_MODEL: exact whole-form Sound source edition".into())}
        let timbre=a["source"]["soundTimbreLanguage"]==timbre_language::POLICY;
        let timbre_edition=intent_edition||matches!(a["source"]["soundCapacityEdition"].as_str(),Some("nexus.sound.studio.v10"|"nexus.sound.concert.v10"|"nexus.sound.symphonic.v10"|"nexus.sound.orchestral.v10"));
        if timbre!=timbre_edition||a["source"].get("soundTimbreLanguage").is_some()&&!timbre||timbre&&!global_form{return Err("E_MODEL: observed timbre Sound source edition".into())}
        let role_context=if global_form&&role!="audio-codec"{ensemble_lesson(row,&source,&projection,role,rate,n)?}else{None};
        let round=cp["step"].as_u64().unwrap_or(0)/(ROLES.len()as u64);
        if causal_production{
            // Every ordinary waveform lesson uses the same class of inputs
            // as production: a natural-language request, a separately
            // supplied aligned causal history, and optionally learned plan.
            // In particular, never feed future target timing, PCM envelope,
            // spectral features, title or recording identity into the score.
            let style=production_curriculum::style_lesson(*ordinal,round);
            let context_cap=a["source"]["soundProfile"]["context_capacity"].as_u64().ok_or("E_MODEL: Sound production context")? as usize;
            let room=context_cap.min(score_cap);
            let natural=production_curriculum::intent(&observation,room.saturating_sub(score_cap/3+16).max(8),style);
            let goals=production_curriculum::acoustic_target(&observation,&natural,score_cap+1);
            brief=natural.clone();
            structure=match role{
                "sound-structure"=>goals,
                "audio-flow"|"native-conditioning" if production_curriculum::acoustic_goal_lesson(*ordinal,round)=>goals,
                _=>natural,
            };
            let lexical=if arrangement&&matches!(role,"sound-structure"|"audio-flow"|"native-conditioning"|"audio-continuation")&&(role_context.is_some()||production_curriculum::acoustic_goal_lesson(*ordinal,round)){
                lexical_goal(&raw,&raw_valid,&source,&projection,rate,n,if role=="audio-continuation"{prefix}else{0},harmonic,timbre,b)?
            }else{None};
            let lexical_control=lexical.is_some();
            if let Some((goal,mut receipt))=lexical{
                if harmonic&&goal.contains("pitch-class energy"){receipt["harmonicLanguagePolicy"]=json!(harmonic_language::POLICY);}
                if timbre&&timbre_language::BANDS.iter().any(|v|goal.contains(*v)){receipt["timbreLanguagePolicy"]=json!(timbre_language::POLICY);}
                structure=goal;observation["explicitArrangementGoal"]=receipt;
            }
            observation["causalProductionCurriculum"]=json!({"policy":production_curriculum::POLICY,"genreFromVerifiedMetadata":style&&brief!="Sound",
                "explicitAcousticGoal":lexical_control||matches!(role,"audio-flow"|"native-conditioning")&&production_curriculum::acoustic_goal_lesson(*ordinal,round),
                "targetDescriptorInContinuationScore":role=="audio-continuation"&&lexical_control,"independentMusicalQualityAccepted":false});
            // On an explicitly controlled lesson, teach the actual
            // conditioning encoder a varying partial abstract request. A
            // continuation or forecast lesson never receives a descriptor
            // computed from its own future target.
            let explicit=role=="sound-structure"||matches!(role,"audio-flow"|"native-conditioning")&&
                (lexical_control||production_curriculum::acoustic_goal_lesson(*ordinal,round));
            if compositional_intent&&explicit&&role_context.is_none(){
                let room=context_cap.saturating_sub(24); // whole-form clock, BOS/EOS
                if let Some(intent)=production_curriculum::local_intent(&observation,&brief,room,*ordinal,round){
                    brief=intent;
                    observation["explicitIntentControl"]=json!({"policy":production_curriculum::INTENT_POLICY,
                        "scope":"observed-local-abstract-description","partialRequest":true,"orderedTargetInRequest":false,
                        "ordinaryCausalForecastUsed":false,"independentMusicalQualityAccepted":false});
                }
            }
        }
        // A requested rhythmic clock is a distinct controllable lesson,
        // never an inferred tempo in ordinary under-specified production.
        if rhythm&&matches!(role,"audio-flow"|"audio-continuation")&&ordinal.wrapping_add(round)%3!=0{
            let (_,extent)=dimensions(&raw)?;
            let channels=source["window"]["validExtent"][0].as_u64().filter(|v|*v>0&&*v<=2).ok_or("E_CLOCK: source rhythmic channels")? as usize;
            let count=source["window"]["validExtent"][1].as_u64().and_then(|v|usize::try_from(v).ok()).ok_or("E_CLOCK: source rhythmic extent")?;
            let original_rate=source["clock"]["sampleRate"].as_u64().and_then(|v|usize::try_from(v).ok()).filter(|v|*v>0).ok_or("E_CLOCK: source rhythmic rate")?;
            let local=projection["sourceStart"].as_u64().and_then(|v|usize::try_from(v).ok()).ok_or("E_CLOCK: rhythmic projection start")?;
            let position=local.checked_add(if role=="audio-continuation"{usize::try_from(prefix as u128*original_rate as u128/rate as u128)?}else{0}).ok_or("E_CLOCK: rhythmic target origin")?;
            if position<count{
                let used=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
                let pulse=rhythmic_clock::observed(&raw.values,&raw_valid.values,channels,extent,count,original_rate,position,&|work|{
                    b.check()?;let next=used.get().checked_add(work).ok_or("E_LIMIT: actual Sound pulse work")?;
                    if next>remaining{return Err("E_RESOURCE_EXHAUSTED: actual Sound pulse evidence".into());}used.set(next);Ok(())
                })?;b.charge(used.get(),0)?;
                if let Some(pulse)=pulse{
                    let token=pulse.clock.token();
                    if structure.len()+token.len()+3+score_cap/3+6<=score_cap{
                        structure.push('\n');structure.push_str(&token);
                        observation["explicitRhythmicClock"]=json!({"policy":rhythmic_clock::POLICY,"sourceStart":source["window"]["start"][1],
                            "sourceRate":original_rate,"observedPulseOrigin":pulse.origin,"observedPulseSpan":pulse.span,"intervals":pulse.intervals,
                            "targetOrigin":position,"tempoBin":pulse.clock.tempo,"phaseBin":pulse.clock.phase,"explicitSupervisedControl":true,
                            "claimsMusicalMeter":false,"ordinaryCausalHistoryUsesFuture":false});
                        if pulse.inferred_cycles!=pulse.intervals{observation["explicitRhythmicClock"]["inferredGridCycles"]=json!(pulse.inferred_cycles);}
                    }
                }
            }
        }
        let mut forecast_label=None;
        let form=if role=="long-form-sound"{
            let cap=graph["inputs"]["form"]["shape"][1].as_u64().ok_or("E_MODEL: Sound form extent")? as usize;
            let mode=ordinal.wrapping_add(round)%(if arrangement{4}else if macro_enabled{3}else{2});
            // Lexical arrangement lessons use the same section line syntax
            // consumed by native form-search. No source-specific title, score
            // or future descriptor enters the independently supplied brief.
            let lexical=if arrangement&&mode==3{
                let (_,extent)=dimensions(&raw)?;
                let channels=source["window"]["validExtent"][0].as_u64().filter(|v|*v>0&&*v<=2).ok_or("E_CLOCK: lexical Sound source channels")? as usize;
                let count=source["window"]["validExtent"][1].as_u64().and_then(|v|usize::try_from(v).ok()).ok_or("E_CLOCK: lexical Sound observed extent")?;
                let original_rate=source["clock"]["sampleRate"].as_u64().and_then(|v|usize::try_from(v).ok()).ok_or("E_CLOCK: lexical Sound source rate")?;
                let used=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
                let charge=|work|{b.check()?;let next=used.get().checked_add(work).ok_or("E_LIMIT: lexical Sound arrangement work")?;
                    if next>remaining{return Err("E_RESOURCE_EXHAUSTED: lexical Sound arrangement".into());}used.set(next);Ok(())};
                let use_harmonic=harmonic&&harmonic_language::work_bound(original_rate,count,channels)?<=remaining/2;
                let value=if use_harmonic&&timbre{arrangement_language::observe_timbre(&raw.values,&raw_valid.values,channels,extent,count,original_rate,cap+1,ordinal.wrapping_add(round)/4,b.limits.memory_bytes,&charge)?}
                    else if use_harmonic{arrangement_language::observe_harmonic(&raw.values,&raw_valid.values,channels,extent,count,original_rate,cap+1,ordinal.wrapping_add(round)/4,b.limits.memory_bytes,&charge)?}
                    else{arrangement_language::observe(&raw.values,&raw_valid.values,channels,extent,count,original_rate,cap+1,ordinal.wrapping_add(round)/4,&charge)?};
                b.charge(used.get(),0)?;
                if let Some(value)=value{
                    let first=source["window"]["start"][1].as_u64().ok_or("E_CLOCK: lexical Sound source start")?;
                    let original=source["window"]["sourceShape"][2].as_u64().ok_or("E_CLOCK: lexical Sound original extent")?;
                    if first.checked_add(count as u64).is_none_or(|end|end>original){return Err("E_EVIDENCE: lexical Sound source extent".into());}
                    observation["arrangementLanguage"]=json!({"policy":arrangement_language::POLICY,"sourceStart":first,
                        "sourceRate":original_rate,"sourceFrames":count,"spanBoundaries":value.boundaries,"semanticSectionBoundariesObserved":false,
                        "orderedContiguousObservedWindow":true,"futureDescriptorInBrief":false,"independentMusicalQualityAccepted":false});
                    if harmonic&&value.text.contains("pitch-class energy"){observation["arrangementLanguage"]["harmonicLanguagePolicy"]=json!(harmonic_language::POLICY);}
                    if timbre&&timbre_language::BANDS.iter().any(|v|value.text.contains(*v)){observation["arrangementLanguage"]["timbreLanguagePolicy"]=json!(timbre_language::POLICY);}
                    if compositional_intent&&role_context.is_none(){
                        let room=graph["inputs"]["brief_tokens"]["shape"][1].as_u64().ok_or("E_MODEL: actual Sound form brief extent")? as usize;
                        // The independently authored control is a coarse
                        // unordered relationship among measured sections.
                        // The actual ordered form stays a distinct decoder
                        // target. No extra decode, source visit or graph.
                        if let Some(intent)=production_curriculum::form_intent(&value.text,&brief,room.saturating_sub(24),*ordinal,round){
                            brief=intent;
                            observation["explicitIntentControl"]=json!({"policy":production_curriculum::INTENT_POLICY,
                                "scope":"observed-whole-window-abstract-relationships","partialRequest":true,"orderedTargetInRequest":false,
                                "ordinaryCausalForecastUsed":false,"independentMusicalQualityAccepted":false});
                        }
                    }
                    Some(value.text)
                }else{None}
            }else{None};
            if lexical.is_some(){lexical}else{
            let (text,receipt)=observed_form_hierarchy(&raw,&raw_valid,&source,cap.checked_add(1).ok_or("E_LIMIT: Sound form target")?,b)?;
            let first=receipt["sourceWindowStart"].as_u64().unwrap_or(0);
            let frames=receipt["originalFrames"].as_u64().unwrap_or(1).max(1);
            // Give the form head source position and length, not its targets.
            // Retain the same user-visible tokenizer/graph and local flow curriculum.
            if !causal_production{brief=format!("Observed Sound form position {} permille. {}",(1000u128*first as u128/frames as u128),brief);}
            observation["formWindow"]=receipt;
            // Alternate independently observed forecast lessons with complete
            // hierarchy lessons. Only the single new category is supervised
            // on a forecast lesson; historical tokens are causal inputs.
            if macro_enabled&&mode==1{
                if let Some((history,label,pin))=macro_lesson(&raw,&raw_valid,&source,&projection,rate,prefix,n,score_cap/3,false,macro_language,b)?{
                    let prefix=if let Some(language)=pin["priorLanguage"]["context"].as_str(){macro_language::prefix(&history,language)?}else{future_plan::macro_prefix(&history)?};
                    let plan_text=format!("{prefix}{label}");
                    if plan_text.len()+1<=cap{forecast_label=Some(label);observation["acousticMacroForecast"]=pin;Some(plan_text)}
                    else{Some(text)}
                }else{Some(text)}
            }else if future_enabled&&mode==0{
                let (history,pin)=causal_training_history(&raw,&raw_valid,&source,&projection,rate,prefix,score_cap/3,b)?;
                if let (Some(history),Some(label))=(history,observed_future(&raw,&raw_valid,&source,&projection,rate,prefix,b)?){
                    let plan_text=format!("{}{label}",future_plan::prefix(&history)?);
                    if plan_text.len()+1<=cap{
                        forecast_label=Some(label);
                        observation["acousticForecast"]=json!({"policy":future_plan::POLICY,"history":pin,
                            "nextCategory":label.to_string(),"targetInPredictorContext":false});
                        Some(plan_text)
                    }else{Some(text)}
                }else{Some(text)}
            }else{Some(text)}
            }
        }else{None};
        let score_text=if role=="audio-continuation"{
            let cap=graph["inputs"]["score_tokens"]["shape"][1].as_u64().ok_or("E_MODEL: Sound history score extent")? as usize;
            let prefix=a["source"]["soundProfile"]["long_form"]["prefixSamples"].as_u64().ok_or("E_MODEL: Sound prefix")? as usize;
            let (history,receipt)=causal_training_history(&raw,&raw_valid,&source,&projection,rate,prefix,cap/3,b)?;
            observation["causalHistory"]=receipt;
            let macro_observation=if macro_enabled{macro_lesson(&raw,&raw_valid,&source,&projection,rate,prefix,n,cap/3,true,macro_language,b)?}else{None};
            if let Some((_,label,pin))=macro_observation.as_ref(){
                if let Some(history)=&history{
                    observation["acousticMacroPlanCondition"]=pin.clone();
                    let base=future_plan::macro_conditioned(history,*label,&structure)?;
                    if let Some(language)=pin["priorLanguage"]["context"].as_str(){
                        let conditioned=macro_language::condition(&base,language)?;
                        if conditioned.len()+2<=cap{conditioned}else{base}
                    }else{base}
                }else{structure.clone()}
            }else if future_enabled{
                if let (Some(history),Some(label))=(&history,observed_future(&raw,&raw_valid,&source,&projection,rate,prefix,b)?){
                    let conditioned=future_plan::conditioned(history,label,&structure)?;
                    observation["acousticPlanCondition"]=json!({"policy":future_plan::POLICY,"observedCategory":label.to_string(),
                        "supervisedCondition":true,"futureUsedForCausalHistory":false});
                    conditioned
                }else{history.map(|form|format!("H:{form}\n{structure}")).unwrap_or_else(||structure.clone())}
            }else{history.map(|form|format!("H:{form}\n{structure}")).unwrap_or_else(||structure.clone())}
        }else{structure.clone()};
        if let Some((text,actual))=&role_context{
            brief=text.clone();
            observation["alignedStemRoleLesson"]=json!({"policy":"asterion.original-aligned-sound-stem-lesson/1","context":actual,
                "targetSha256":source["sha256"],"usesFutureTarget":false,"targetDescriptorInContext":false,"independentMusicalQualityAccepted":false});
        }
        if global_form&&role!="audio-codec"&&(role_context.is_some()||ordinal.wrapping_add(round)%4!=0){
            if let Some(clock)=whole_form::observed(&source,&projection,&observation,role,rate,prefix)?{
                let cap=graph["inputs"]["brief_tokens"]["shape"][1].as_u64().ok_or("E_MODEL: whole Sound brief extent")? as usize;
                let enriched=clock.context(&brief);
                // Same complete signed tokenizer budget as original generation.
                // Source metadata may not be silently shortened for the clock.
                let mut numeric=Numeric::new(b.limits.memory_bytes,b.limits.work.saturating_sub(b.work));
                let ids=crate::owned_decode::literal_observed_tokens(enriched.as_bytes(),&lex,&mut numeric,b.cancellation())?;
                b.record_observed(numeric.work,0,false)?;
                let applied=ids.len()<=cap;
                if role_context.is_some()&&!applied{return Err("E_CAPACITY: complete aligned original stem context exceeds signed encoder".into())}
                if applied{brief=enriched;}
                observation["wholeFormClock"]=clock.receipt(applied);
            }else if role_context.is_some(){return Err("E_CLOCK: aligned source lesson lacks actual whole-form observation".into())}
        }
        let fields=row["fields"].as_object_mut().ok_or("E_MODEL: actual Sound fields")?;fields.clear();
        if role=="audio-codec" {put(fields,"media",rec(&media.shape,media.values.clone()))?;put(fields,"media_valid",rec(&valid.shape,valid.values.clone()))?;}
        else{
            let cap=graph["inputs"]["brief_tokens"]["shape"][1].as_u64().ok_or("E_MODEL: Sound brief extent")? as usize;let mut ids=if role_context.is_some()||observation["explicitIntentControl"].is_object(){
                let mut numeric=Numeric::new(b.limits.memory_bytes,b.limits.work.saturating_sub(b.work));
                let ids=crate::owned_decode::literal_observed_tokens(brief.as_bytes(),&lex,&mut numeric,b.cancellation())?;
                b.record_observed(numeric.work,0,false)?;
                if ids.len()>cap{return Err("E_CAPACITY: complete original Sound conditioning tokens".into())}
                ids.into_iter().map(|id|id as i64).collect::<Vec<_>>()
            }else{encoded(&brief,cap,&lex,b)?};ids.resize(cap,0);put(fields,"brief_tokens",json!({"shape":[1,cap],"dtype":"int32","values":ids}))?;
            if role=="sound-structure"||role=="long-form-sound"{
                let key=if role=="sound-structure"{"tokens"}else{"form"};let cap=graph["inputs"][key]["shape"][1].as_u64().ok_or("E_MODEL: Sound structure extent")? as usize;let seq=if let Some(form)=&form{
                    let mut numeric=Numeric::new(b.limits.memory_bytes,b.limits.work.saturating_sub(b.work));
                    let ids=crate::owned_decode::literal_observed_tokens(form.as_bytes(),&lex,&mut numeric,b.cancellation())?;
                    b.record_observed(numeric.work,0,false)?;
                    if ids.len()>cap+1{return Err("E_INTEGRITY: Sound form must retain complete original observations".into());}
                    ids.into_iter().map(|id|id as i64).collect()
                }else{encoded(&structure,cap+1,&lex,b)?};if seq.len()<2{return Err("E_EVIDENCE: actual Sound observation sequence".into());}let mut x=seq[..seq.len()-1].to_vec();let mut y=seq[1..].to_vec();
                if let Some(label)=forecast_label{
                    // The byte-complete seed tokenizer must retain a single
                    // category token at the exact next-position objective.
                    let at=y.len().checked_sub(2).ok_or("E_MODEL: forecast target position")?;
                    let category=encoded(&label.to_string(),3,&lex,b)?;
                    if category.len()!=3||y[at]!=category[1]{return Err("E_MODEL: exact one-token acoustic forecast category".into());}
                    for (i,v) in y.iter_mut().enumerate(){if i!=at{*v=-100;}}
                }
                x.resize(cap,0);y.resize(cap,-100);put(fields,key,json!({"shape":[1,cap],"dtype":"int32","values":x}))?;put(fields,"targets",json!({"shape":[1,cap],"dtype":"int32","values":y}))?;
            }else{
                let token_count=graph["inputs"]["score_tokens"]["shape"][1].as_u64().ok_or("E_MODEL: Sound acoustic description extent")? as usize;let mut tokens=encoded(&score_text,token_count,&lex,b)?;tokens.resize(token_count,0);put(fields,"score_tokens",json!({"shape":[1,token_count],"dtype":"int32","values":tokens}))?;
                if cp["cursors"]["stage-2"].as_u64().unwrap_or(0)==0{return Err("E_INCOMPLETE: actual acquired audio codec required".into());}
                let shape=owned_inference::integers(&graph["inputs"]["state"]["shape"])?;let program=sound_encoder(codec,&graph["inputs"]["state"]["shape"])?;
                let mut numeric=Numeric::new(b.limits.memory_bytes.saturating_sub(held),b.limits.work.saturating_sub(b.work));let c=b.cancellation();let acquired=SoundAcquired{saved:cp,store};
                let result=(||{let latent=crate::owned_artwork_flow::cached_encoder(&program,&media,&acquired,cp,store,&mut numeric,c)?;coordinates(latent,&json!({"original":source["sha256"],"projection":projection,"ordinal":ordinal,"stage":name,"step":cp["step"],"seed":checked.recipe["seed"]}),&mut numeric,c)})();b.record_observed(numeric.work,0,false)?;let(state,time,velocity)=result?;
                put(fields,"state",rec(&shape,state.values))?;put(fields,"time",rec(&[1],vec![time]))?;put(fields,"target_velocity",rec(&shape,velocity.values))?;
                let [1,lc,lf]=shape.as_slice()else{return Err("E_SHAPE: sound latent clock".into());};let mut support=Vec::new();for t in 0..*lf{let begin=t*n/lf;let end=((t+1)*n).div_ceil(*lf).min(n);let sum=(begin..end).map(|k|valid.values[k].min(valid.values[n+k])).sum::<f32>();support.push(sum/(end-begin)as f32);}let mask=support.repeat(*lc);put(fields,"latent_valid",rec(&shape,mask))?;
                if role=="audio-continuation"{let prefix=a["source"]["soundProfile"]["long_form"]["prefixSamples"].as_u64().ok_or("E_MODEL: Sound prefix")? as usize;let mut prior=Vec::new();let mut prior_valid=Vec::new();let mut delta=Vec::new();let mut delta_valid=Vec::new();for ch in 0..2{prior.extend_from_slice(&media.values[ch*n..ch*n+prefix]);prior_valid.extend_from_slice(&valid.values[ch*n..ch*n+prefix]);for k in prefix-2..prefix+1{delta.push(media.values[ch*n+k+1]-media.values[ch*n+k]);delta_valid.push(valid.values[ch*n+k].min(valid.values[ch*n+k+1]));}}put(fields,"media",rec(&media.shape,media.values.clone()))?;put(fields,"prefix",rec(&[1,2,prefix],prior))?;put(fields,"prefix_valid",rec(&[1,2,prefix],prior_valid))?;put(fields,"boundary_delta",rec(&[1,2,3],delta))?;put(fields,"boundary_delta_valid",rec(&[1,2,3],delta_valid))?;}
                if role=="native-conditioning"{let profile=json!({"construction":a["source"]["soundProfile"]["construction"],"maximum_depth":8});let typed=crate::native_session::typed_geometry(&observation,&profile,&lex["merges"],b)?;for(k,v)in typed.as_object().ok_or("E_MODEL: observed Sound construction")?{put(fields,k,v.clone())?;}}
            }
        }
        row["soundObservation"]=observation;row["soundProjection"]=projection;let bytes=crate::native_program::value_bytes(row,maximum,0)?;held=held.checked_add(bytes).ok_or("E_LIMIT: actual Sound rows")?;if held>maximum||held>b.limits.memory_bytes/4{return Err("E_RESOURCE_EXHAUSTED: actual Sound prepared rows".into());}
    }Ok(held)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]
    fn repeated_authorized_acoustic_summary_is_exact_and_avoids_fft_work()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits{work:200_000_000,..Default::default()},&cancel);
        let n=8192usize;let raw=(0..n*2).map(|i|if i%17==0{0.25}else if i%7==0{-0.05}else{0.}).collect();
        let media=Tensor::new(vec![1,2,n],raw)?;let valid=Tensor::new(vec![1,2,n],vec![1.;n*2])?;
        let source=json!({"sha256":"sound-independent-numeric-cache-fixture"});
        let mut row=json!({"memoryRights":{"remember":true,"learn":true,"rightsReceipt":"original-scope"},"rightsReceipt":"course-scope","sampleDigest":"sample","sourceRevision":"revision"});
        observation_cache::revoke(source["sha256"].as_str().unwrap());
        let before=b.work;let first=reusable_numerical_observation(&row,&source,&media,&valid,48000,false,&mut b)?;let miss=b.work-before;
        let before=b.work;let second=reusable_numerical_observation(&row,&source,&media,&valid,48000,false,&mut b)?;let hit=b.work-before;
        assert_eq!(first,second);assert!(hit<miss);row["memoryRights"]["remember"]=json!(false);
        let before=b.work;let revoked=reusable_numerical_observation(&row,&source,&media,&valid,48000,false,&mut b)?;assert_eq!(first,revoked);assert!(b.work-before>hit);Ok(())
    }
    #[test]
    fn causal_continuation_does_not_observe_novel_future_samples()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let n=2000;
        let source=json!({"clock":{"sampleRate":1000},"window":{"start":[0,300],"sourceShape":[1,1,4000],"validExtent":[1,n]}});
        let projection=json!({"sourceStart":700});
        let mut raw=vec![0f32;n*2];let mut changed=raw.clone();
        let mut mask=vec![1.;n];mask.resize(n*2,0.);
        for t in 0..n{raw[t]=if t%200<20{0.7}else{0.15};changed[t]=if t<900{raw[t]}else{-0.9};}
        let valid=Tensor::new(vec![1,2,n],mask)?;
        let (a,receipt)=causal_training_history(&Tensor::new(vec![1,2,n],raw)?,&valid,&source,&projection,1000,200,128,&mut b)?;
        let (z,_)=causal_training_history(&Tensor::new(vec![1,2,n],changed)?,&valid,&source,&projection,1000,200,128,&mut b)?;
        assert_eq!(a,z);assert!(a.is_some());assert_eq!(receipt["observedFrames"],900);
        assert_eq!(receipt["novelTargetStart"],1200);assert_eq!(receipt["usesFutureTarget"],false);
        Ok(())
    }
    #[test]
    fn long_form_retains_temporal_order_and_complete_observed_tail()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&stop);
        let n=4000;
        let source=json!({"clock":{"sampleRate":1000},"window":{"start":[0,200],"sourceShape":[1,1,5000],"validExtent":[1,n]}});
        let signal=(0..n).map(|i|(if i<n/2{0.125}else{0.75})*(if i%2==0{1.}else{-1.})).collect::<Vec<f32>>();
        let mut raw=signal.clone();raw.resize(n*2,0.);
        let mut valid=vec![1.;n];valid.resize(n*2,0.);
        let valid=Tensor::new(vec![1,2,n],valid)?;
        let (form,receipt)=observed_form(&Tensor::new(vec![1,2,n],raw)?,&valid,&source,50,&mut b)?;
        let parts=form.strip_prefix("F1:").unwrap().split(';').collect::<Vec<_>>();
        assert_eq!(parts.len(),receipt["segments"].as_u64().unwrap() as usize);
        assert!(parts[0].starts_with('3'));assert!(parts.last().unwrap().starts_with('f'));
        assert!(parts.iter().all(|v|v.ends_with('?'))); // no unobserved stereo identity
        assert_eq!(receipt["sourceFrames"],n);assert_eq!(receipt["wholeOriginal"],false);
        assert!(form.len()+2<=50);
        let mut reverse=signal.into_iter().rev().collect::<Vec<_>>();reverse.resize(n*2,0.);
        let (other,_)=observed_form(&Tensor::new(vec![1,2,n],reverse)?,&valid,&source,50,&mut b)?;
        assert_ne!(form,other);
        Ok(())
    }
    #[test]
    fn rational_phase_reuse_matches_direct_filter_on_partial_source_edges()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&stop);
        let source=json!({"clock":{"sampleRate":44100},"window":{"sourceShape":[1,1,400],"validExtent":[1,400]},"nativeMetadata":{"packetClockDigest":"a".repeat(64)}});
        let signal=(0..400).map(|i|((i*37%113)as f32-56.)/64.).collect::<Vec<_>>();
        let mut raw=signal.clone();raw.resize(800,0.);
        let mut mask=vec![1.;400];mask.resize(800,0.);
        let(out,valid,_)=normalize(&Tensor::new(vec![1,2,400],raw)?,&Tensor::new(vec![1,2,400],mask)?,&source,48000,440,&mut b)?;
        assert!(b.work<440*33*24);
        for t in 0..440 {
            let time=t*44100;let whole=time/48000;
            if whole>=400{assert_eq!(valid.values[t],0.);continue;}
            let weights=phase_weights((time%48000)as f64/48000.,1.,16);
            let(mut w,mut sum)=(0.,0.);
            for(i,&v)in weights.iter().enumerate(){
                let at=whole as i32+i as i32-16;
                if (0..400).contains(&at){w+=v;sum+=v*signal[at as usize]as f64;}
            }
            assert_eq!(out.values[t],(sum/w).clamp(-1.,1.)as f32);
            assert_eq!(out.values[t],out.values[440+t]);
        }
        Ok(())
    }
    #[test]
    fn heldout_codec_projection_rejects_relabelled_source_and_observations(){
        let stop=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&stop);
        let sha="a".repeat(64);
        let observation=json!({"source":{"sha256":sha,"decodedSourceSha256":"a".repeat(64),"modality":"audio","interpretation":"actual-decoded-source","claimsCanonicalTruth":false,
            "clock":{"sampleRate":48000},"window":{"sourceShape":[1,2,4],"validExtent":[2,4],"paddingIsObserved":false},"nativeMetadata":{"packetClockDigest":"b".repeat(64)}},
            "fields":{"media":{"shape":[1,2,4],"values":[0.1,0.2,0.3,0.4,-0.1,-0.2,-0.3,-0.4]},"valid":{"shape":[1,2,4],"values":[1,1,1,1,1,1,1,1]}}});
        let (actual,mask,proof)=heldout_codec_input(&observation,48000,4,&mut b).unwrap();
        assert_eq!(actual.values,vec![0.1,0.2,0.3,0.4,-0.1,-0.2,-0.3,-0.4]);assert_eq!(mask.values,vec![1.;8]);
        assert_eq!(proof["inventedAudio"],false);assert_eq!(proof["sourcePacketClockDigest"],"b".repeat(64));
        let mut bad=observation.clone();bad["source"]["decodedSourceSha256"]=json!("c".repeat(64));assert!(heldout_codec_input(&bad,48000,4,&mut b).is_err());
        let mut bad=observation;bad["source"]["window"]["validExtent"]=json!([2,3]);assert!(heldout_codec_input(&bad,48000,4,&mut b).is_err());
    }
    #[test]
    fn acoustic_summary_is_measured_only_on_observed_source_samples()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&stop);
        let raw=Tensor::new(vec![1,2,1024],vec![0.;2048])?;
        let mask=Tensor::new(vec![1,2,1024],vec![1.;2048])?;
        let silent=spectral_observation(&raw,&mask,48000,&mut b)?;
        assert_eq!(silent["bandsPermille"],json!([0,0,0,0,0,0,0,0]));assert_eq!(silent["centroidHz"],0);assert_eq!(silent["measuredWindows"],2);
        let mask=Tensor::new(vec![1,2,1024],vec![0.;2048])?;
        assert_eq!(spectral_observation(&raw,&mask,48000,&mut b)?["measuredWindows"],0);Ok(())
    }
    #[test]
    fn each_complete_original_traversal_advances_to_a_new_actual_subwindow()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&stop);
        let mut source=json!({"clock":{"sampleRate":48000},"windows":2,"selection":{"soundVisit":0},"window":{"sourceShape":[1,2,16],"validExtent":[2,8]},"nativeMetadata":{"packetClockDigest":"a".repeat(64)}});
        let raw=Tensor::new(vec![1,2,8],vec![0.;16])?;
        let mask=Tensor::new(vec![1,2,8],vec![1.;16])?;
        for (epoch,expected) in [0,0,2,2,4,4,6,6,0].into_iter().enumerate(){
            source["selection"]["soundVisit"]=json!(epoch);
            let (_,_,receipt)=normalize(&raw,&mask,&source,48000,2,&mut b)?;
            assert_eq!(receipt["sourceStart"],expected);
        }
        Ok(())
    }
    #[test]
    fn observed_descriptor_retains_exact_original_subwindow_clock()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&stop);
        let source=json!({"sha256":"a".repeat(64),"clock":{"sampleRate":48000},"window":{"sourceShape":[1,2,100],"start":[0,32]}});
        let raw=Tensor::new(vec![1,2,8],vec![0.;16])?;
        let mask=Tensor::new(vec![1,2,8],vec![1.;16])?;
        let (_,_,obs)=observed_terms(&json!({"fields":{}}),&source,&json!({"sourceStart":3}),&raw,&mask,48000,&mut b)?;
        assert_eq!(obs["sourceWindowStart"],35);assert_eq!(obs["originalFrames"],100);Ok(())
    }
    #[test]
    fn original_mono_projection_masks_missing_samples_and_rejects_false_observation()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&stop);
        let source=json!({"clock":{"sampleRate":48000},"window":{"sourceShape":[1,1,3],"validExtent":[1,3]},"nativeMetadata":{"packetClockDigest":"a".repeat(64)}});
        // Numeric samples from a test fixture, not a composed audio work.
        let raw=Tensor::new(vec![1,2,4],vec![0.,0.25,-0.5,0.,0.,0.,0.,0.])?;
        let mask=Tensor::new(vec![1,2,4],vec![1.,1.,1.,0.,0.,0.,0.,0.])?;
        let (actual,valid,receipt)=normalize(&raw,&mask,&source,48000,4,&mut b)?;
        assert_eq!(actual.values,vec![0.,0.25,-0.5,0.,0.,0.25,-0.5,0.]);
        assert_eq!(valid.values,vec![1.,1.,1.,0.,1.,1.,1.,0.]);
        assert_eq!(receipt["unknownSamplesMasked"],true);
        let incorrect=Tensor::new(vec![1,2,4],vec![1.;8])?;
        assert!(normalize(&raw,&incorrect,&source,48000,4,&mut b).is_err());
        Ok(())
    }
}
