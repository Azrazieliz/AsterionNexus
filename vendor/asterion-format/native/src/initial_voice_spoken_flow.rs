//! Independent spoken Voice flow lessons. The optional source annotation
//! contains actual phone intervals, not inferred CTC alignment. No score,
//! waveform reference, speaker identity embedding or invented timing is
//! introduced. The original spoken recording and its separately enrolled
//! transcript/phone roster already belong to the same signed acquisition.
use super::super::{json,operative,parse,Budget,Result,Value};
use sha2::{Digest,Sha256};
const POLICY:&str="asterion.voice-observed-spoken-flow/1";
pub(in super::super::super) const PERFORMANCE_POLICY:&str="asterion.voice-observed-spoken-performance/1";
fn source(request:&Value)->&Value{&request["proposal"]["architecture"]["source"]}
pub(in super::super) fn selected(request:&Value,row:&Value)->bool{
    let s=source(request);let marker=&s["ownedAssets"]["initialVoice"]["spokenFlow"];
    marker["policy"]==POLICY&&row["evidence"]==json!([marker["flow"]])
}
fn document(catalog:&Value,pin:&str,b:&mut Budget<'_>)->Result<Value>{
    let raw=operative::field(catalog,pin)?;
    if format!("{:x}",Sha256::digest(raw.as_bytes()))!=pin{return Err("E_INTEGRITY: exact spoken flow annotation".into())}
    parse(raw.as_bytes(),b)
}
pub(in super::super::super) fn verify(request:&Value,b:&mut Budget<'_>)->Result<Option<String>>{
    let s=source(request);let initial=&s["ownedAssets"]["initialVoice"];
    let Some(marker)=initial.get("spokenFlow")else{return Ok(None)};
    if s["voiceMixedCodec"]!=super::MIXED_CODEC||marker["policy"]!=POLICY||marker.as_object().is_none_or(|v|v.len()!=4){
        return Err("E_SCOPE: exact spoken flow curriculum requires mixed codec".into())
    }
    let catalog=&initial["observations"];let flow_pin=operative::field(marker,"flow")?;
    let transcript_pin=operative::field(marker,"transcription")?;let alignment_pin=operative::field(marker,"alignment")?;
    let flow=document(catalog,flow_pin,b)?;let transcription=document(catalog,transcript_pin,b)?;let alignment=document(catalog,alignment_pin,b)?;
    let wave=operative::field(&flow,"waveSha256")?;
    if flow["component"]!="waveform-flow"||flow["schema"]!=super::FLOW_SOURCE||
        transcription["schema"]!="asterion.voice-observation/1"||alignment["schema"]!="asterion.voice-observation/1"||
        transcription["waveSha256"]!=wave||alignment["waveSha256"]!=wave{
        return Err("E_EVIDENCE: spoken transcript, phones and observed flow must share the exact source".into())
    }
    let text=operative::field(&transcription["transcription"],"text")?;
    let labels=alignment["phones"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: independently enrolled spoken phone list")?;
    let fields=&flow["observations"];
    let ids=fields["phones"].as_array().filter(|v|v.len()>=labels.len()).ok_or("E_SHAPE: observed spoken phones")?;
    if ids[..labels.len()]!=labels[..]||ids[labels.len()..].iter().any(|v|v!=0)||
        fields["identity"].as_array().is_none_or(|v|v.iter().any(|x|x.as_f64()!=Some(0.))){
        return Err("E_EVIDENCE: exact spoken phones and neutral identity context".into())
    }
    let brief=fields["brief_tokens"].as_array().filter(|v|v.first()==Some(&json!(1))).ok_or("E_EVIDENCE: spoken flow captured text")?;
    let end=brief.iter().position(|v|v==2).ok_or("E_EVIDENCE: spoken flow context EOS")?;
    if end==0||brief[end+1..].iter().any(|v|v!=0){return Err("E_EVIDENCE: exact spoken context padding".into())}
    let bytes=brief[1..end].iter().map(|v|v.as_u64().and_then(|n|n.checked_sub(8)).and_then(|n|u8::try_from(n).ok()).ok_or("E_EVIDENCE: spoken context literal")).collect::<std::result::Result<Vec<_>,_>>()?;
    if parse(&bytes,b)?!=json!({"instruction":"","sourceScore":null,"transcript":text}){
        return Err("E_EVIDENCE: flow context must be the actual spoken text without a sung score".into())
    }
    let schedule=request["proposal"]["acquisition"]["stages"].as_array().ok_or("E_MODEL: spoken stage roster")?;
    let samples=request["samples"].as_array().ok_or("E_EVIDENCE: spoken source roster")?;
    for (role,expected) in [
        ("speech-transcription",json!([wave,transcript_pin])),
        ("acoustic-alignment",json!([wave,alignment_pin])),
        ("waveform-flow",json!([flow_pin])),
        ("waveform-codec",json!([wave])),
    ]{
        let stage=format!("stage-{}",schedule.iter().position(|r|r["corpus"]==role).ok_or("E_MODEL: spoken source role")?);
        if samples.iter().filter(|row|row["stage"]==stage&&row["evidence"]==expected).count()!=1{
            return Err("E_INTEGRITY: independently enrolled spoken source is detached".into())
        }
    }
    Ok(Some(flow_pin.to_owned()))
}
pub(in super::super) fn selected_performance(request:&Value,row:&Value)->bool{
    let marker=&source(request)["ownedAssets"]["initialVoice"]["spokenPerformance"];
    marker["policy"]==PERFORMANCE_POLICY&&row["evidence"]==json!([marker["performance"]])
}
pub(in super::super::super) fn performance_options(source:&Value)->Result<Option<(bool,bool)>>{
    let Some(marker)=source["ownedAssets"]["initialVoice"].get("spokenPerformance")else{return Ok(None)};
    if source["voiceMixedCodec"]!=super::MIXED_CODEC||marker["policy"]!=PERFORMANCE_POLICY||
        source["ownedAssets"]["initialVoice"]["spokenFlow"]["policy"]!=POLICY||
        marker.as_object().is_none_or(|v|v.len()!=4){
        return Err("E_SCOPE: exact independent spoken performance policy".into())
    }
    Ok(Some((marker["pitch"].as_bool().ok_or("E_TYPE: spoken pitch support claim")?,
        marker["register"].as_bool().ok_or("E_TYPE: spoken register annotation support")?)))
}
pub(in super::super::super) fn verify_performance(request:&Value,b:&mut Budget<'_>)->Result<Option<(bool,bool)>>{
    let source=source(request);let Some((pitch,register))=performance_options(source)?else{return Ok(None)};
    let flow_pin=verify(request,b)?.ok_or("E_EVIDENCE: independent spoken flow must bind spoken performance")?;
    let initial=&source["ownedAssets"]["initialVoice"];let catalog=&initial["observations"];
    let pin=operative::field(&initial["spokenPerformance"],"performance")?;
    let controls=document(catalog,pin,b)?;let flow=document(catalog,&flow_pin,b)?;
    if controls["component"]!="performance"||controls["schema"]!=super::PERFORMANCE_SOURCE||controls["waveSha256"]!=flow["waveSha256"]{
        return Err("E_EVIDENCE: spoken acoustic performance must share exact waveform flow source".into())
    }
    let observations=&controls["observations"];let expected=&flow["observations"];
    if ["phones","brief_tokens","start","end"].iter().any(|k|observations[*k]!=expected[*k])||
        observations["note_hz"].as_array().is_none_or(|v|v.iter().any(|x|x.as_f64()!=Some(0.))){
        return Err("E_EVIDENCE: spoken performance may not invent a score or change the observed articulation".into())
    }
    let voiced=observations["voiced"].as_array().ok_or("E_EVIDENCE: actual spoken voicing labels")?;
    let registers=observations["register"].as_array().ok_or("E_EVIDENCE: actual spoken register labels")?;
    if pitch&&!voiced.iter().any(|v|v.as_f64()==Some(1.))||register!=registers.iter().any(|v|v.as_i64().is_some_and(|n|n>=0)){
        return Err("E_EVIDENCE: observed spoken objective support must match signed annotations".into())
    }
    let stages=request["proposal"]["acquisition"]["stages"].as_array().ok_or("E_MODEL: spoken performance stages")?;
    if stages.len()!=10||stages[9]["corpus"]!="performance"||stages[9]["entry"]!="performance"||
        request["samples"].as_array().is_none_or(|rows|rows.iter().filter(|v|v["stage"]=="stage-9").count()!=1||
            !rows.iter().any(|v|v["stage"]=="stage-9"&&v["evidence"]==json!([pin]))){
        return Err("E_EVIDENCE: exact independently supervised spoken performance stage".into())
    }
    let objectives=stages[9]["objectives"].as_array().ok_or("E_MODEL: spoken performance objectives")?;
    let mut outputs=vec!["acoustic","duration","voiced_logits","effort_logits"];
    if pitch{outputs.push("hz")}if register{outputs.push("register_logits")}
    if objectives.len()!=outputs.len()||outputs.iter().any(|name|objectives.iter().filter(|r|r["output"]==*name).count()!=1)||
        objectives.iter().any(|r|r["output"]=="hz"&&r["validity"]!="pitch_valid"){
        return Err("E_EVIDENCE: only observed non-score spoken objectives may train this stage".into())
    }
    Ok(Some((pitch,register)))
}

/// PCM support is measured from the already verified original codec row.
/// A signed articulation interval outside actual captured audio cannot teach
/// the model. Zero padding is never claimed as observed time.
pub(in super::super) fn actual_frames(fields:&Value,frames:usize,hop:f64)->Result<usize>{
    let support=fields["media_valid"]["values"].as_array().filter(|v|v.len()==frames).ok_or("E_EVIDENCE: actual spoken codec sample support")?;
    let actual=support.iter().take_while(|v|v.as_f64()==Some(1.)).count();
    if actual==0||support[actual..].iter().any(|v|v.as_f64()!=Some(0.))||!hop.is_finite()||hop<=0.{
        return Err("E_CLOCK: exact spoken source prefix".into())
    }
    let ids=fields["phones"]["values"].as_array().ok_or("E_EVIDENCE: actual spoken phones")?;
    let starts=fields["start"]["values"].as_array().filter(|v|v.len()==ids.len()).ok_or("E_CLOCK: spoken phone starts")?;
    let ends=fields["end"]["values"].as_array().filter(|v|v.len()==ids.len()).ok_or("E_CLOCK: spoken phone ends")?;
    let mut last=0.;
    for i in 0..ids.len(){
        if ids[i]==0{continue}
        let a=starts[i].as_f64().ok_or("E_CLOCK: spoken phone start")?*hop;
        let z=ends[i].as_f64().ok_or("E_CLOCK: spoken phone end")?*hop;
        if a<last||z<=a||z.round()>actual as f64||(a-a.round()).abs()>1e-5||(z-z.round()).abs()>1e-5{
            return Err("E_EVIDENCE: spoken articulation outside captured sample clock".into())
        }
        last=z;
    }
    Ok(actual)
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn explicit_spoken_source_clock_is_never_guessed_from_ctc_or_padding()->Result<()>{
        let stop=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let wave="a".repeat(64);
        let brief=serde_json::to_vec(&json!({"instruction":"","sourceScore":null,"transcript":"ab"}))?;
        let tokens=std::iter::once(1u64).chain(brief.iter().map(|x|u64::from(*x)+8)).chain([2,0,0]).collect::<Vec<_>>();
        let observations=json!({"phones":[1,2,0],"brief_tokens":tokens,"identity":[0.,0.,0.],
            "start":[0,2,0],"end":[2,4,0]});
        let mut catalog=serde_json::Map::new();
        let mut add=|doc:Value|->Result<String>{
            let text=serde_json::to_string(&doc)?;let pin=format!("{:x}",Sha256::digest(text.as_bytes()));
            catalog.insert(pin.clone(),json!(text));Ok(pin)
        };
        let flow=add(json!({"schema":super::super::FLOW_SOURCE,"component":"waveform-flow","waveSha256":wave,"observations":observations}))?;
        let transcript=add(json!({"schema":"asterion.voice-observation/1","waveSha256":wave,"transcription":{"text":"ab"}}))?;
        let align=add(json!({"schema":"asterion.voice-observation/1","waveSha256":wave,"phones":[1,2]}))?;
        let request=json!({"proposal":{"architecture":{"source":{"voiceMixedCodec":super::super::MIXED_CODEC,
            "ownedAssets":{"initialVoice":{"observations":catalog,"spokenFlow":{"policy":POLICY,"flow":flow,"transcription":transcript,"alignment":align}}}}},
            "acquisition":{"stages":[{"corpus":"speech-transcription"},{"corpus":"acoustic-alignment"},{"corpus":"waveform-flow"},{"corpus":"waveform-codec"}]}},
            "samples":[{"stage":"stage-0","evidence":[wave,transcript]},{"stage":"stage-1","evidence":[wave,align]},
                {"stage":"stage-2","evidence":[flow]},{"stage":"stage-3","evidence":[wave]}]});
        assert_eq!(verify(&request,&mut b)?,Some(flow.clone()));
        // A genuinely annotated spoken performance has no score. Its
        // independently signed course permits known duration/articulation
        // even when a separate absolute pitch target cannot be supported.
        let mut performance=request.clone();
        let mut controls=observations.clone();
        controls["note_hz"]=json!([0.,0.,0.]);controls["voiced"]=json!([1.,0.,0.]);
        controls["register"]=json!([-100,-100,-100]);controls["effort"]=json!([0.4,0.2,0.]);
        let document=json!({"schema":super::super::PERFORMANCE_SOURCE,"component":"performance","waveSha256":wave,"observations":controls});
        let raw=serde_json::to_string(&document)?;let perf=format!("{:x}",Sha256::digest(raw.as_bytes()));
        let initial=&mut performance["proposal"]["architecture"]["source"]["ownedAssets"]["initialVoice"];
        initial["observations"][&perf]=json!(raw);
        initial["spokenPerformance"]=json!({"policy":PERFORMANCE_POLICY,"performance":perf,"pitch":false,"register":false});
        let roles=["phonology","singing-score","singing-alignment","vocal-identity-construction","speech-transcription","acoustic-alignment","performance","waveform-codec","waveform-flow","performance"];
        let stages=roles.iter().map(|r|json!({"corpus":r,"entry":r})).collect::<Vec<_>>();
        performance["proposal"]["acquisition"]["stages"]=json!(stages);
        performance["proposal"]["acquisition"]["stages"][9]["objectives"]=json!([{"output":"acoustic"},{"output":"duration"},{"output":"voiced_logits"},{"output":"effort_logits"}]);
        performance["samples"]=json!([{"stage":"stage-4","evidence":[wave,transcript]},{"stage":"stage-5","evidence":[wave,align]},
            {"stage":"stage-8","evidence":[flow]},{"stage":"stage-7","evidence":[wave]},{"stage":"stage-9","evidence":[perf]}]);
        assert_eq!(verify_performance(&performance,&mut b)?,Some((false,false)));
        let mut invented=performance.clone();
        invented["proposal"]["acquisition"]["stages"][9]["objectives"].as_array_mut().unwrap().push(json!({"output":"note_delta"}));
        assert!(verify_performance(&invented,&mut b).is_err());
        let mut invented_note=document;invented_note["observations"]["note_hz"][0]=json!(220.);
        let raw=serde_json::to_string(&invented_note)?;let new_pin=format!("{:x}",Sha256::digest(raw.as_bytes()));
        let initial=&mut performance["proposal"]["architecture"]["source"]["ownedAssets"]["initialVoice"];
        initial["observations"][&new_pin]=json!(raw);initial["spokenPerformance"]["performance"]=json!(new_pin);
        performance["samples"][4]["evidence"]=json!([new_pin]);
        assert!(verify_performance(&performance,&mut b).is_err());
        let mut detached=request.clone();detached["samples"][1]["evidence"][0]=json!("z");
        assert!(verify(&detached,&mut b).is_err());
        let mut timing=json!({"media_valid":{"values":[1.,1.,1.,1.,0.,0.]},
            "phones":{"values":[1,2,0]},"start":{"values":[0,2,0]},"end":{"values":[2,4,0]}});
        assert_eq!(actual_frames(&timing,6,1.)?,4);
        timing["end"]["values"][1]=json!(5);
        assert!(actual_frames(&timing,6,1.).is_err());Ok(())
    }
}
