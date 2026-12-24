//! E05 acquisition from actual permission-scoped decoded audio. This is
//! source preparation and learning supervision, not a composed sample,
//! score transcription or claim of artistic quality.
use crate::{Result,operative::{self,Budget},owned_graph::Checked,owned_artwork_flow::{SoundAcquired,sound_encoder,coordinates},owned_inference::{self,Budget as Numeric,Tensor},owned_training::CheckpointStorage,native_kernels::tensor_for};
use serde_json::{json,Value};
use std::{collections::BTreeMap,sync::Arc};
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
/// Windowed bandlimited rate adaptation uses only recorded source samples.
/// Missing source intervals remain unobserved, not generated audio. A mono
/// recording can condition both output channels, explicitly as a mono copy.
fn normalize(media:&Tensor,valid:&Tensor,source:&Value,target_rate:usize,n:usize,b:&mut Budget<'_>)->Result<(Tensor,Tensor,Value)>{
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
    let mut out=vec![0f32;2*n];let mut mask=vec![0f32;2*n];
    for t in 0..n{b.check()?;let numerator=t as u128*rate as u128;let whole=start+usize::try_from(numerator/target_rate as u128)?;if whole>=count{continue;}
        let frac=(numerator%target_rate as u128)as f64/target_rate as f64;
        if rate==target_rate{b.charge(4,0)?;for ch in 0..2{let from=if mono{0}else{ch};if from<channels{out[ch*n+t]=media.values[from*raw+whole];mask[ch*n+t]=1.;}}continue;}
        b.charge((2*radius+1)as u64*24,0)?;let mut weight=0.;let mut sum=[0.;2];
        for d in -radius..=radius{let at=whole as i128+d as i128;if at<0||at>=count as i128{continue;}let x=frac-d as f64;let a=std::f64::consts::PI*x*cutoff;let sinc=if a.abs()<1e-14{1.}else{libm::sin(a)/a};let win=if x.abs()<radius as f64{0.5+0.5*libm::cos(std::f64::consts::PI*x/radius as f64)}else{0.};let v=cutoff*sinc*win;weight+=v;
            for ch in 0..2{let from=if mono{0}else{ch};if from<channels{sum[ch]+=v*media.values[from*raw+at as usize]as f64;}}}
        if weight.abs()>1e-12{for ch in 0..2{if mono||ch<channels{out[ch*n+t]=(sum[ch]/weight).clamp(-1.,1.)as f32;mask[ch*n+t]=1.;}}}
    }
    if !mask.contains(&1.){return Err("E_EVIDENCE: no actual audio samples on target clock".into());}
    Ok((Tensor::new(vec![1,2,n],out)?,Tensor::new(vec![1,2,n],mask)?,json!({"schema":"asterion.observed-sound-rate-projection/1","sourcePacketClockDigest":source["nativeMetadata"]["packetClockDigest"],"sourceRate":rate,"targetRate":target_rate,"windowStart":source["window"]["start"],"sourceStart":start,"subwindowVisit":subvisit,"subwindowCount":subwindows,"sourceMonoMirrored":mono,"unknownSamplesMasked":true,"inventedAudio":false})))
}
/// Coarse acoustic features from observed samples only. Aggregate broad
/// bands rather than retaining a reconstructible score or wave representation.
fn spectral_observation(media:&Tensor,valid:&Tensor,rate:usize,b:&mut Budget<'_>)->Result<Value>{
    use std::cell::Cell;
    let n=dimensions(media)?.1;let size=1024usize;let step=1024usize;
    let mut bands=[0f64;8];let mut sum=0.;let mut centroid=0.;let mut windows=0usize;
    let borders=[100.,250.,500.,1000.,2000.,4000.,8000.];
    for ch in 0..2{for start in (0..n).step_by(step){
        let stop=(start+size).min(n);let observed=(start..stop).take_while(|i|valid.values[ch*n+i]>0.).count();
        if observed<2{continue;}b.check()?;
        let values=(start..start+observed).map(|i|media.values[ch*n+i]as f64).collect::<Vec<_>>();
        let used=Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
        let power=crate::neutral_view::observed_acoustic_power(&values,size,u32::try_from(rate)?,&|work|{
            b.check()?;let next=used.get().checked_add(work).ok_or("E_LIMIT: observed acoustic work")?;
            if next>remaining{return Err("E_RESOURCE_EXHAUSTED: observed acoustic spectrum".into());}used.set(next);Ok(())
        })?;
        b.charge(used.get(),0)?;windows+=1;
        for (i,p) in power.into_iter().enumerate(){b.charge(12,0)?;let hz=i as f64*rate as f64/size as f64;let band=borders.partition_point(|edge|hz>=*edge);bands[band]+=p;sum+=p;centroid+=hz*p;}
    }}
    Ok(json!({"bandsPermille":if sum>0.{bands.map(|v|(1000.*v/sum).round()as u32)}else{[0;8]},"centroidHz":if sum>0.{(centroid/sum).round()as u32}else{0},"measuredWindows":windows,"sourceOnly":true}))
}
fn observed_terms(row:&Value,source:&Value,projection:&Value,media:&Tensor,valid:&Tensor,rate:usize,b:&mut Budget<'_>)->Result<(String,String,Value)>{
    let n=dimensions(media)?.1;let mut bins=Vec::new();let mut overall=0.;let mut total=0usize;
    for i in 0..8{let a=i*n/8;let z=(i+1)*n/8;let mut energy=0.;let mut peak=0f32;let mut crossings=0;let mut count=0;
        for ch in 0..2{for t in a..z{b.charge(8,0)?;if valid.values[ch*n+t]==0.{continue;}let v=media.values[ch*n+t];energy+=(v as f64).powi(2);peak=peak.max(v.abs());count+=1;if t>a&&valid.values[ch*n+t-1]>0.&&v.signum()!=media.values[ch*n+t-1].signum(){crossings+=1;}}}
        overall+=energy;total+=count;bins.push(if count>0{json!([((energy/count as f64).sqrt()*1000.).round() as u32,(peak*1000.).round() as u32,crossings])}else{Value::Null});
    }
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
    let spectrum=spectral_observation(media,valid,rate,b)?;
    let observation=json!({"kind":"observed-audio-envelope","rate":rate,"samples":n,"originalFrames":original_frames,"originalRate":source_rate,"sourceWindowStart":first,"sourceChannelOffset":channel,"sourceMetadata":known,"bins":bins,"spectrum":spectrum,"observedSamples":total,"rmsMilli":if total>0{(overall/total as f64).sqrt()*1000.}else{0.},"semanticScoreObserved":false,"metadataIsObservedNotInferred":true});
    let compact=serde_json::to_string(&json!([first,original_frames,source_rate,channel,bins,spectrum["bandsPermille"],spectrum["centroidHz"]]))?;let brief=format!("{literal}Sound with measured relative envelope and timing; {n} samples at {rate} Hz, observed window within original of {original_frames} samples at {source_rate} Hz");
    Ok((brief,compact,observation))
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
pub(crate) fn derive(a:&Value,checked:&Checked,cp:&Value,store:&dyn CheckpointStorage,rows:&mut BTreeMap<(String,u64),Arc<Value>>,maximum:u64,b:&mut Budget<'_>)->Result<u64>{if !enabled(a){return Ok(0);}let mut held=0;let codec=&checked.graphs["audio-codec"];let n=codec["inputs"]["media"]["shape"][2].as_u64().ok_or("E_MODEL: Sound codec extent")? as usize;let rate=a["source"]["ownedArchitecture"]["sample_rate"].as_u64().ok_or("E_MODEL: Sound rate")? as usize;
    let lex=crate::native_session::artwork_corpus_tokenizer(a,b)?;
    for ((name,ordinal),shared) in rows.iter_mut(){b.check()?;let stage=checked.recipe["stages"].as_array().and_then(|r|r.iter().find(|s|s["name"]==*name)).ok_or("E_MODEL: Sound stage")?;let role=operative::field(stage,"graph")?;let graph=&checked.graphs[role];let row=Arc::get_mut(shared).ok_or("E_INVARIANT: Sound sample alias")?;let source=actual(row)?.clone();
        let raw=tensor_for(&row["fields"]["media"],&Value::Null)?;let valid=tensor_for(&row["fields"]["valid"],&Value::Null)?;let (media,valid,projection)=normalize(&raw,&valid,&source,rate,n,b)?;
        let (brief,structure,observation)=observed_terms(row,&source,&projection,&media,&valid,rate,b)?;let fields=row["fields"].as_object_mut().ok_or("E_MODEL: actual Sound fields")?;fields.clear();
        if role=="audio-codec" {put(fields,"media",rec(&media.shape,media.values.clone()))?;put(fields,"media_valid",rec(&valid.shape,valid.values.clone()))?;}
        else{
            let cap=graph["inputs"]["brief_tokens"]["shape"][1].as_u64().ok_or("E_MODEL: Sound brief extent")? as usize;let mut ids=encoded(&brief,cap,&lex,b)?;ids.resize(cap,0);put(fields,"brief_tokens",json!({"shape":[1,cap],"dtype":"int32","values":ids}))?;
            if role=="sound-structure"||role=="long-form-sound"{
                let key=if role=="sound-structure"{"tokens"}else{"form"};let cap=graph["inputs"][key]["shape"][1].as_u64().ok_or("E_MODEL: Sound structure extent")? as usize;let seq=encoded(&structure,cap+1,&lex,b)?;if seq.len()<2{return Err("E_EVIDENCE: actual Sound observation sequence".into());}let mut x=seq[..seq.len()-1].to_vec();let mut y=seq[1..].to_vec();x.resize(cap,0);y.resize(cap,-100);put(fields,key,json!({"shape":[1,cap],"dtype":"int32","values":x}))?;put(fields,"targets",json!({"shape":[1,cap],"dtype":"int32","values":y}))?;
            }else{
                let token_count=graph["inputs"]["score_tokens"]["shape"][1].as_u64().ok_or("E_MODEL: Sound acoustic description extent")? as usize;let mut tokens=encoded(&structure,token_count,&lex,b)?;tokens.resize(token_count,0);put(fields,"score_tokens",json!({"shape":[1,token_count],"dtype":"int32","values":tokens}))?;
                if cp["cursors"]["stage-2"].as_u64().unwrap_or(0)==0{return Err("E_INCOMPLETE: actual acquired audio codec required".into());}
                let shape=owned_inference::integers(&graph["inputs"]["state"]["shape"])?;let program=sound_encoder(codec,&graph["inputs"]["state"]["shape"])?;
                let mut numeric=Numeric::new(b.limits.memory_bytes.saturating_sub(held),b.limits.work.saturating_sub(b.work));let c=b.cancellation();let acquired=SoundAcquired{saved:cp,store};
                let result=(||{let latent=owned_inference::execute(&program,&BTreeMap::from([("media".into(),media.clone())]),&acquired,&mut numeric,c)?.remove("latent").ok_or("E_INTEGRITY: actual Sound latent")?;coordinates(latent,&json!({"original":source["sha256"],"projection":projection,"ordinal":ordinal,"stage":name,"step":cp["step"],"seed":checked.recipe["seed"]}),&mut numeric,c)})();b.record_observed(numeric.work,0,false)?;let(state,time,velocity)=result?;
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
        let source=json!({"clock":{"sampleRate":48000},"window":{"sourceShape":[1,2,100],"start":[0,32]}});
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
