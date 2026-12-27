//! E06 fit-side rectified flow. A compact, signed original observation owns
//! the phonetic/timing conditions. The target is computed from the exact
//! recorded waveform using the previous *learned* native codec checkpoint.
//! No generated media, caller latents, arbitrary weights or audio export.
use super::super::{check_fields,json,Budget,Result,Value};
use crate::{native_kernels::tensor_for,native_program::value_bytes,owned_graph::Checked,
    owned_inference::{self,Budget as Numeric,Tensor},
    owned_artwork_flow::{VoiceAcquired,voice_encoder,coordinates},
    owned_training::{CheckpointStorage,SampleBatch}};
use std::{collections::BTreeMap,sync::Arc};
#[path="voice_suffix_curriculum.rs"]mod suffix;

/// Rebind only the compact acquisition's free realization conditioning
/// coordinates to actual preceding source samples. Current articulation and
/// signed current performance supervision remain separate and unchanged.
fn causal_identity_projection(request:&Value,row:&Value,media:&Tensor,b:&mut Budget<'_>)->Result<(Value,Value)>{
    use crate::native_session::voice_phrase::causal_moments::{VoiceMoments,VoiceTail,TAIL_POLICY};
    let source=&request["proposal"]["architecture"]["source"];
    let rate=u32::try_from(source["ownedArchitecture"]["sample_rate"].as_u64().ok_or("E_CLOCK: causal Voice source rate")?)?;
    let width=source["ownedArchitecture"]["context_width"].as_u64().and_then(|v|usize::try_from(v).ok()).filter(|v|*v>=8)
        .ok_or("E_MODEL: causal Voice conditioning width")?;
    let tail_enabled=source["voiceCausalTail"]==TAIL_POLICY;
    if tail_enabled&&width<16{return Err("E_MODEL: observed Voice tail conditioning width".into())}
    let phones=source["voiceProfile"]["phone_capacity"].as_u64().and_then(|v|usize::try_from(v).ok()).ok_or("E_MODEL: causal Voice phone capacity")?;
    let hop=source["ownedAssets"]["acoustic_hop_samples"].as_f64().filter(|v|*v>0.).ok_or("E_CLOCK: causal Voice acoustic hop")?;
    let [1,channels,frames]=media.shape.as_slice()else{return Err("E_SHAPE: causal Voice observed audio".into());};
    if *channels==0||*frames==0{return Err("E_SHAPE: causal Voice observed source clock".into());}
    let fields=&row["fields"];
    let identity=tensor_for(&fields["identity"],&Value::Null)?;
    if identity.shape!=vec![1,phones,width]{return Err("E_MODEL: causal Voice identity conditioning shape".into());}
    let mut values=identity.values;
    let mut observed=VoiceMoments::new(rate)?;
    let mut tail=if tail_enabled{Some(VoiceTail::new(rate)?)}else{None};
    let mut position=0usize;let mut clocks=vec![None;phones];let mut fitted=0usize;
    let work=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
    let charge=|w|{
        b.check()?;let next=work.get().checked_add(w).ok_or("E_LIMIT: causal Voice projection work")?;
        if next>remaining{return Err("E_RESOURCE_EXHAUSTED: causal Voice projection".into());}work.set(next);Ok(())
    };
    for phone in 0..phones{
        let id=fields["phones"]["values"][phone].as_f64().ok_or("E_EVIDENCE: causal phone identity")?;
        if id==0.{continue;}
        let start=fields["start"]["values"][phone].as_f64().filter(|v|*v>=0.).ok_or("E_CLOCK: causal phone start")?*hop;
        if !start.is_finite()||start.round() > *frames as f64{return Err("E_CLOCK: causal phone source interval".into());}
        let at=start.round() as usize;
        if at<position{return Err("E_CLOCK: causal source phone order".into());}
        // No current or future articulated sample contributes to this row.
        for t in position..at{let sample=media.values[t] as f64;observed.append(sample,&charge)?;if let Some(state)=&mut tail{state.append(sample,&observed,&charge)?;}}
        position=at;
        if let Some(feature)=VoiceTail::combined(&observed,tail.as_ref()){
            for(j,v)in feature.into_iter().enumerate(){values[phone*width+j]=v as f32;}
            clocks[phone]=Some(position);fitted+=1;
        }
    }
    b.charge(work.get(),0)?;
    let mut receipt=json!({"schema":"asterion.voice-causal-continuity/1","prefixFrames":clocks,"observedRows":fitted,
            "originalIdentityEvidenceRetained":true,"claimsCanonicalIdentity":false,"usesFutureTarget":false});
    if tail_enabled{receipt["tailPolicy"]=json!(TAIL_POLICY);}
    Ok((json!({"shape":[1,phones,width],"dtype":"f32le","values":values}),receipt))
}
pub(in super::super) fn derive(request:&Value,checked:&Checked,saved:&Value,store:&dyn CheckpointStorage,
    samples:&mut SampleBatch,b:&mut Budget<'_>)->Result<()> {
    if request["profile"]!="E06" {return Ok(())}
    for ((stage,ordinal),page) in &mut samples.rows {
        if matches!(page["corpus"].as_str(),Some("phonology"|"performance"))&&!super::spoken_flow::selected_performance(request,page){
            let source=&request["proposal"]["architecture"]["source"];
            if source["voiceLexicalContinuation"]==crate::native_session::voice_phrase::lexical::POLICY{
                let visit=saved["cursors"][stage.as_str()].as_u64().unwrap_or(0).wrapping_add(*ordinal);
                if visit%2==0{let bytes=value_bytes(&source["ownedAssets"]["initialVoice"]["observations"],b.limits.memory_bytes,0)?;b.charge(bytes.saturating_mul(4),0)?;}
                let row=Arc::get_mut(page).ok_or("E_INVARIANT: aliased Voice context lesson")?;
                let role=row["corpus"].as_str().ok_or("E_MODEL: contextual Voice role")?.to_owned();
                crate::native_session::voice_phrase::lexical::project(source,&mut row["fields"],&role,visit)?;
            }
        }
        if page["corpus"]!="waveform-flow"||page["fields"].get("media").is_none(){continue}
        // The extra media field can only have been introduced by storage's
        // verified compact-source path. The earlier codec stage must be
        // committed before a detached target is formed.
        if saved["step"].as_u64().unwrap_or(0)==0||saved["cursors"]["stage-7"].as_u64().unwrap_or(0)==0{
            return Err("E_INCOMPLETE: learned Voice codec checkpoint required before flow target derivation".into())
        }
        let row=Arc::get_mut(page).ok_or("E_INVARIANT: aliased Voice training source")?;
        let codec=checked.graphs.get("waveform-codec").ok_or("E_MODEL: actual Voice codec")?;
        let graph=checked.graphs.get("waveform-flow").ok_or("E_MODEL: actual Voice flow")?;
        let shape=&graph["inputs"]["state"]["shape"];
        if graph["inputs"]["source"]["shape"]!=*shape{return Err("E_MODEL: Voice source and flow state differ".into())}
        let dims=owned_inference::integers(shape)?;
        let n=owned_inference::extent(&dims)? as u64;
        let voice_source=&request["proposal"]["architecture"]["source"];
        let deployable=voice_source["voiceDeployableContinuation"]==suffix::POLICY;
        let maximum=request["proposal"]["acquisition"]["maximum_sample_bytes"].as_u64().ok_or("E_MODEL: signed Voice sample extent")?;
        if n==0||n>maximum.saturating_sub(16384)/(if deployable{16}else{12}){return Err("E_LIMIT: actual Voice flow coordinates".into())}
        let held=16384+n*(if deployable{4}else{3})*(std::mem::size_of::<Value>() as u64+16);
        let scratch=value_bytes(codec,b.limits.memory_bytes,0)?.checked_add(maximum+65536).ok_or("E_LIMIT: Voice encoder workspace")?;
        let numeric=b.limits.memory_bytes.checked_sub(scratch+held).ok_or("E_RESOURCE_EXHAUSTED: Voice codec workspace")?;
        let program=voice_encoder(codec,shape)?;
        let mut input=tensor_for(&row["fields"]["media"],&program["inputs"]["media"])?;
        let spoken=super::spoken_flow::selected(request,row);
        let mut observed_frames=input.shape[2];
        if spoken{
            super::spoken_flow::verify(request,b)?.ok_or("E_EVIDENCE: spoken flow source admission")?;
            observed_frames=super::spoken_flow::actual_frames(&row["fields"],observed_frames,
                voice_source["ownedAssets"]["acoustic_hop_samples"].as_f64().ok_or("E_CLOCK: spoken source hop")?)?;
        }
        let measured=voice_source["ownedAssets"]["initialVoice"]["observations"].as_object().is_some_and(|observations|observations.values().any(|v|
            v.as_str().is_some_and(|text|text.contains("\"component\":\"performance\"")&&text.contains("\"schema\":\"asterion.voice-performance-source/1\""))));
        let continuity=if measured&&voice_source["voiceProfile"]["id"]=="nexus.voice.library48k.v2"&&
            voice_source["ownedArchitecture"]["context_width"].as_u64().is_some_and(|n|n>=8){
            let visit=saved["cursors"][stage.as_str()].as_u64().unwrap_or(0).wrapping_add(*ordinal);
            let (channels,frames)=(input.shape[1],input.shape[2]);
            let used=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
            let observed=if spoken{None}else{suffix::project(voice_source,&row["fields"],&input.values,channels,frames,visit,&|w|{
                b.check()?;let next=used.get().checked_add(w).ok_or("E_LIMIT: actual Voice suffix work")?;
                if next>remaining{return Err("E_RESOURCE_EXHAUSTED: actual Voice suffix projection".into());}used.set(next);Ok(())})?};
            b.charge(used.get(),0)?;
            if let Some(projected)=observed{
                let start=projected.receipt["sourceStartFrame"].as_u64().and_then(|v|usize::try_from(v).ok()).ok_or("E_CLOCK: actual Voice suffix origin")?;
                observed_frames=observed_frames.checked_sub(start).ok_or("E_CLOCK: actual Voice suffix support")?;
                input=Tensor::new(input.shape.clone(),projected.media)?;
                let source_fields=row["fields"].as_object_mut().ok_or("E_EVIDENCE: actual Voice suffix fields")?;
                for (key,value) in projected.fields.as_object().ok_or("E_MODEL: actual Voice suffix projection")?{source_fields.insert(key.clone(),value.clone());}
                row["voiceCausalContinuity"]=projected.receipt;None
            }else{
                let (projection,receipt)=causal_identity_projection(request,row,&input,b)?;
                row["voiceCausalContinuity"]=receipt;Some(projection)
            }
        }else{None};
        // Whole observed score evidence matches the original phone clock.
        // A cropped suffix has its own null-score context and must not be relabeled.
        if !spoken&&row["voiceCausalContinuity"]["policy"]!=suffix::POLICY{
            crate::native_session::voice_phrase::score_condition::apply(voice_source,row["fields"].as_object_mut().ok_or("E_MODEL: observed score conditioning fields")?)?;
        }
        let actual_frames=input.shape[2];
        let cancel=b.cancellation();let mut budget=Numeric::new(numeric,b.limits.work.saturating_sub(b.work));
        let encoder=VoiceAcquired{saved,store};
        let target=crate::owned_artwork_flow::cached_encoder(&program,&input,&encoder,saved,store,&mut budget,cancel)?;
        if target.values.len() as u64!=n||target.shape!=dims{return Err("E_MODEL: detached Voice latent shape".into())}
        let seed=json!({"domain":"asterion.initial-owned-vocal-codec-flow/1","request":saved["sourceRevision"],
            "step":saved["step"],"stage":stage,"ordinal":ordinal,"seed":checked.recipe["seed"]});
        let (state,time,velocity)=coordinates(target,&seed,&mut budget,cancel)?;
        // Source-free fit uses no reference segment; the zero conditioning
        // tensor is internal and is never presented as observed audio.
        let source=Tensor::new(dims.clone(),vec![0.0;n as usize])?;
        b.record_observed(budget.work,0,false)?;
        b.limits.memory_bytes-=held;
        let fields=row["fields"].as_object_mut().ok_or("E_MODEL: Voice fields")?;
        fields.remove("media");
        if spoken{fields.remove("media_valid");}
        if let Some(continuity)=continuity{fields.insert("identity".into(),continuity);}
        if deployable{
            let [1,channels,latent_frames]=dims.as_slice()else{return Err("E_MODEL: observed Voice latent clock".into())};
            // Weight only actual source-clock support at each latent position.
            // This is a logical sample coverage mask, not a claim that the
            // acquired codec's normalization/receptive field ignores padding.
            let coverage=suffix::coverage(actual_frames,observed_frames,*channels,*latent_frames)?;
            fields.insert("latent_valid".into(),json!({"shape":dims,"dtype":"f32le","values":coverage}));
        }
        for (name,t) in [("state",state),("source",source),("target_velocity",velocity)]{
            fields.insert(name.into(),json!({"shape":t.shape,"dtype":"f32le","values":t.values}));
        }
        fields.insert("time".into(),json!({"shape":[1],"dtype":"f32le","values":[time]}));
        check_fields(row,maximum,b)?;
    }
    Ok(())
}

#[cfg(test)]mod continuity_projection_tests{
    use super::*;
    #[test]fn future_wave_changes_cannot_change_prior_phone_continuity()->Result<()>{
        use std::sync::atomic::AtomicBool;
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let request=json!({"proposal":{"architecture":{"source":{"ownedArchitecture":{"sample_rate":1000,"context_width":8},
            "voiceProfile":{"phone_capacity":3},"ownedAssets":{"acoustic_hop_samples":1}}}}});
        let row=json!({"fields":{"phones":{"shape":[1,3],"values":[1,2,3]},"start":{"shape":[1,3],"values":[0,20,40]},
            "identity":{"shape":[1,3,8],"dtype":"f32le","values":vec![0.125;24]}}});
        let original=(0..60).map(|i|if i%3==0{0.6}else{-0.2}).collect::<Vec<f32>>();
        let mut future=original.clone();future[40..].fill(-0.9);
        let (a,receipt)=causal_identity_projection(&request,&row,&Tensor::new(vec![1,1,60],original)?,&mut b)?;
        let (z,_)=causal_identity_projection(&request,&row,&Tensor::new(vec![1,1,60],future)?,&mut b)?;
        assert_eq!(a,z);assert_eq!(receipt["prefixFrames"],json!([null,20,40]));
        assert_eq!(receipt["usesFutureTarget"],false);assert_eq!(&a["values"].as_array().unwrap()[..8],&row["fields"]["identity"]["values"].as_array().unwrap()[..8]);
        Ok(())
    }
}
