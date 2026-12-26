//! Deployment-matched E06 compact observed continuation. Crop only at an
//! enrolled, compatible phone/text boundary. Target/source clocks are exact
//! source PCM; prior acoustic moments come from strictly earlier samples and
//! are broadcast to all actual suffix phones, as in ordinary next-phrase
//! production. The source annotation is never rewritten or stored as a new
//! signed original; unobserved padding is explicitly identified.
use crate::Result;
use serde_json::{json,Value};
use crate::native_session::voice_phrase::causal_moments::{VoiceMoments,VoiceTail,TAIL_POLICY};
pub(super) const POLICY:&str="asterion.voice-observed-suffix-continuation/1";
pub(super) struct Projection{pub media:Vec<f32>,pub fields:Value,pub receipt:Value}

/// Logical observed sample coverage for each codec clock cell. Unobserved
/// suffix padding contributes no velocity objective. Receptive-field and
/// global normalization context may still reach padding, as in production.
pub(super) fn coverage(frames:usize,observed:usize,channels:usize,latent:usize)->Result<Vec<f32>>{
    if frames==0||observed==0||observed>frames||latent==0||latent>frames||channels==0{return Err("E_CLOCK: observed Voice latent coverage".into())}
    let rows=(0..latent).map(|i|{
        let begin=(i as u128*frames as u128/latent as u128)as usize;
        let end=(((i+1)as u128*frames as u128).div_ceil(latent as u128)as usize).min(frames);
        observed.min(end).saturating_sub(begin)as f32/(end-begin).max(1)as f32
    }).collect::<Vec<_>>();Ok(rows.repeat(channels))
}

pub(super) fn project(source:&Value,fields:&Value,media:&[f32],channels:usize,frames:usize,visit:u64,charge:&dyn Fn(u64)->Result<()>)->Result<Option<Projection>>{
    if source["voiceDeployableContinuation"]!=POLICY||visit%2==1{return Ok(None)}
    let profile=&source["voiceProfile"];
    if profile["id"]!="nexus.voice.library48k.v2"||source["ownedAssets"]["tokenizer"]["merges"]!=json!([])||channels!=1{return Ok(None)}
    let rate=u32::try_from(source["ownedArchitecture"]["sample_rate"].as_u64().ok_or("E_CLOCK: observed Voice suffix rate")?)?;
    let hop=source["ownedAssets"]["acoustic_hop_samples"].as_f64().filter(|v|*v>0.).ok_or("E_CLOCK: observed Voice suffix hop")?;
    let width=usize::try_from(source["ownedArchitecture"]["context_width"].as_u64().filter(|n|*n>=8).ok_or("E_MODEL: observed Voice suffix width")?)?;
    let tail_enabled=source["voiceCausalTail"]==TAIL_POLICY;
    if tail_enabled&&width<16{return Err("E_MODEL: causal Voice suffix tail width".into())}
    let capacity=usize::try_from(profile["phone_capacity"].as_u64().filter(|n|*n>0).ok_or("E_MODEL: observed Voice suffix phones")?)?;
    let context=usize::try_from(profile["context_capacity"].as_u64().filter(|n|*n>2).ok_or("E_MODEL: observed Voice suffix context")?)?;
    if media.len()!=frames||fields["phones"]["shape"]!=json!([1,capacity])||fields["identity"]["shape"]!=json!([1,capacity,width])||
        fields["start"]["shape"]!=json!([1,capacity])||fields["end"]["shape"]!=json!([1,capacity])||fields["brief_tokens"]["shape"]!=json!([1,context]){
        return Err("E_SHAPE: observed Voice suffix source topology".into())
    }
    let Some(catalog)=source["ownedAssets"]["initialVoice"]["observations"].as_object()else{return Ok(None)};
    let mut lexical=None;
    for (digest,raw) in catalog.iter().filter_map(|(k,v)|v.as_str().map(|s|(k,s))){
        if !raw.contains("\"component\":\"phonology\""){continue}
        charge(raw.len()as u64*4)?;let doc:Value=serde_json::from_str(raw)?;
        if doc["component"]=="phonology"{if lexical.is_some(){return Err("E_INTEGRITY: duplicate observed Voice phonology".into())}lexical=Some((digest,doc));}
    }
    let Some((phonology_digest,lexical))=lexical else{return Ok(None)};
    let Some(text)=lexical["captured_context"]["transcript"].as_str()else{return Ok(None)};
    let Some(units)=lexical["value"]["units"].as_array()else{return Ok(None)};
    let phones=fields["phones"]["values"].as_array().filter(|v|v.len()==capacity).ok_or("E_EVIDENCE: actual observed suffix phones")?;
    let active=phones.iter().take_while(|v|v.as_u64().is_some_and(|n|n>0)).count();
    // Do not assume that a speech pronunciation describes the selected sung
    // recording. Exact equality with the separately enrolled flow phones is
    // required before deriving any suffix transcript or waveform supervision.
    if active<2||units.len()!=active||units.iter().zip(phones).any(|(u,v)|u["phone"]!=*v)||phones[active..].iter().any(|v|v!=0){return Ok(None)}
    let starts=fields["start"]["values"].as_array().filter(|v|v.len()==capacity).ok_or("E_EVIDENCE: actual observed suffix starts")?;
    let ends=fields["end"]["values"].as_array().filter(|v|v.len()==capacity).ok_or("E_EVIDENCE: actual observed suffix ends")?;
    let identity=fields["identity"]["values"].as_array().filter(|v|v.len()==capacity.checked_mul(width).unwrap_or(0)).ok_or("E_EVIDENCE: actual observed suffix identities")?;
    let chars=text.chars().collect::<Vec<_>>();let mut boundaries=Vec::new();let mut previous_end=0usize;
    let sample=|v:&Value|->Option<usize>{let x=v.as_f64()?*hop;let n=x.round();if x>=0.&&n<=frames as f64&&(x-n).abs()<=1e-5{Some(n as usize)}else{None}};
    for (i,u) in units.iter().enumerate(){
        charge(32)?;
        let Some(first)=u["start"].as_u64().and_then(|n|usize::try_from(n).ok())else{return Ok(None)};
        let Some(last)=u["end"].as_u64().and_then(|n|usize::try_from(n).ok())else{return Ok(None)};
        if first>last||last>chars.len(){return Ok(None)}
        // Split text only between complete character spans; avoid creating
        // a new partial grapheme/phone sequence from coarticulated units.
        if i>0&&first>=previous_end&&first>0&&first<chars.len()&&chars[first..].iter().any(|c|!c.is_whitespace()){
            if let Some(at)=sample(&starts[i]).filter(|n|*n>0&&*n<frames){
                // Every suffix phone clock must be exactly sample-aligned.
                if (i..active).all(|j|sample(&starts[j]).zip(sample(&ends[j])).is_some_and(|(a,z)|a>=at&&z>a)){
                    boundaries.push((i,first,at));
                }
            }
        }
        previous_end=previous_end.max(last);
    }
    if boundaries.is_empty(){return Ok(None)}
    let (cut,char_at,start)=boundaries[((visit/2)%boundaries.len()as u64)as usize];
    let transcript=chars[char_at..].iter().collect::<String>();
    // Match the exact ordinary production controller's captured-context shape.
    // No original transcript text before the selected suffix or original
    // waveform-derived target descriptors are inserted into this input.
    let prior_text=if source["voiceLexicalContinuation"]==crate::native_session::voice_phrase::lexical::POLICY{
        crate::native_session::voice_phrase::lexical::instruction(&chars[..char_at].iter().collect::<String>(),&transcript,&Value::Null,context)?
    }else{String::new()};
    let brief=serde_json::to_string(&json!({"instruction":prior_text,"sourceScore":null,"transcript":transcript}))?;
    if brief.len()+2>context{return Ok(None)}
    let mut tokens=Vec::with_capacity(context);tokens.push(1u64);tokens.extend(brief.bytes().map(|b|u64::from(b)+8));tokens.push(2);tokens.resize(context,0);
    let mut prior=VoiceMoments::new(rate)?;
    let mut tail=if tail_enabled{Some(VoiceTail::new(rate)?)}else{None};
    for &v in &media[..start]{prior.append(v as f64,charge)?;if let Some(state)=&mut tail{state.append(v as f64,&prior,charge)?;}}
    let Some(features)=VoiceTail::combined(&prior,tail.as_ref())else{return Ok(None)};
    let mut cropped=vec![0f32;frames];cropped[..frames-start].copy_from_slice(&media[start..]);charge(frames as u64*4)?;
    let mut rows=vec![json!(0.);capacity*width];let mut new_phones=vec![json!(0);capacity];let mut new_start=vec![0.;capacity];let mut new_end=vec![0.;capacity];
    for (i,j) in (cut..active).enumerate(){
        charge(width as u64*8)?;new_phones[i]=phones[j].clone();new_start[i]=(sample(&starts[j]).unwrap()-start)as f64/hop;
        new_end[i]=(sample(&ends[j]).unwrap()-start)as f64/hop;
        rows[i*width..(i+1)*width].clone_from_slice(&identity[j*width..(j+1)*width]);
        for (k,v) in features.iter().enumerate(){rows[i*width+k]=json!(*v as f32);}
    }
    let out=json!({"phones":{"shape":[1,capacity],"dtype":"int32","values":new_phones},
        "start":{"shape":[1,capacity],"dtype":"f32le","values":new_start},"end":{"shape":[1,capacity],"dtype":"f32le","values":new_end},
        "identity":{"shape":[1,capacity,width],"dtype":"f32le","values":rows},"brief_tokens":{"shape":[1,context],"dtype":"int32","values":tokens}});
    let mut receipt=json!({"policy":POLICY,"observedPhonologySha256":phonology_digest,"sourceStartFrame":start,
        "sourceEndFrame":frames,"precedingObservedFrames":start,"originalPhoneStart":cut,"observedSuffixPhones":active-cut,
        "targetPaddingFrames":start,"paddingClaimedObserved":false,"broadcastActualPrior":true,"usesFutureTarget":false,"claimsCanonicalIdentity":false});
    if tail_enabled{receipt["tailPolicy"]=json!(TAIL_POLICY);}
    if !prior_text.is_empty(){receipt["lexicalPolicy"]=json!(crate::native_session::voice_phrase::lexical::POLICY);}
    Ok(Some(Projection{media:cropped,fields:out,receipt}))
}

#[cfg(test)]mod tests{
 use super::*;
 #[test]fn suffix_crop_preserves_clock_and_broadcast_prior_is_future_invariant()->Result<()>{
    let doc=json!({"component":"phonology","captured_context":{"transcript":"ab cd"},"value":{"units":[{"phone":1,"start":0,"end":2},{"phone":2,"start":3,"end":4},{"phone":3,"start":4,"end":5}]}});
    let source=json!({"voiceDeployableContinuation":POLICY,"voiceProfile":{"id":"nexus.voice.library48k.v2","phone_capacity":4,"context_capacity":128},
        "ownedArchitecture":{"sample_rate":1000,"context_width":8},"ownedAssets":{"tokenizer":{"merges":[]},"acoustic_hop_samples":1,
            "initialVoice":{"observations":{"digest":serde_json::to_string(&doc)?}}}});
    let fields=json!({"phones":{"shape":[1,4],"values":[1,2,3,0]},"identity":{"shape":[1,4,8],"values":vec![0.1;32]},
        "start":{"shape":[1,4],"values":[0,20,40,0]},"end":{"shape":[1,4],"values":[20,40,60,0]},"brief_tokens":{"shape":[1,128]}});
    let mut data=vec![0.1f32;60];data[20..].fill(0.7);
    let a=project(&source,&fields,&data,1,60,0,&|_|Ok(()))?.unwrap();
    data[20..].fill(-0.9);let z=project(&source,&fields,&data,1,60,0,&|_|Ok(()))?.unwrap();
    assert_eq!(a.fields,z.fields);assert_ne!(a.media,z.media);assert_eq!(a.fields["phones"]["values"],json!([2,3,0,0]));
    assert_eq!(a.fields["start"]["values"],json!([0.,20.,0.,0.]));assert_eq!(a.fields["end"]["values"],json!([20.,40.,0.,0.]));
    assert_eq!(&a.fields["identity"]["values"].as_array().unwrap()[..8],&a.fields["identity"]["values"].as_array().unwrap()[8..16]);
    assert!(a.media[40..].iter().all(|v|*v==0.));assert_eq!(a.receipt["sourceStartFrame"],20);assert_eq!(a.receipt["paddingClaimedObserved"],false);
    assert!(project(&source,&fields,&data,1,60,1,&|_|Ok(()))?.is_none());
    let support=coverage(60,40,2,6)?;assert_eq!(support,vec![1.,1.,1.,1.,0.,0.,1.,1.,1.,1.,0.,0.]);
    assert_eq!(coverage(60,35,1,6)?,vec![1.,1.,1.,0.5,0.,0.]);
    let mut expanded=source.clone();expanded["voiceCausalTail"]=json!(TAIL_POLICY);expanded["ownedArchitecture"]["context_width"]=json!(16);
    let mut wider=fields.clone();wider["identity"]=json!({"shape":[1,4,16],"values":vec![0.1;64]});
    let x=project(&expanded,&wider,&data,1,60,0,&|_|Ok(()))?.unwrap();data[20..].fill(0.9);
    let y=project(&expanded,&wider,&data,1,60,0,&|_|Ok(()))?.unwrap();
    assert_eq!(x.fields,y.fields);assert_eq!(x.receipt["tailPolicy"],TAIL_POLICY);
    assert_eq!(&x.fields["identity"]["values"].as_array().unwrap()[..16],&x.fields["identity"]["values"].as_array().unwrap()[16..32]);Ok(())
 }
}
