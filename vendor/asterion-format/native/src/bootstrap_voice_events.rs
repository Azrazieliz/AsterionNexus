//! Optional explicit nonverbal vocal tokens from source-bound Voice
//! supervision. A spelling or a feature label alone is never an event.
use super::*;

pub(super) fn recover(source:&Value,b:&mut Budget<'_>)->Result<Value>{
    let assets=&source["ownedAssets"];
    let rows=assets["phone_inventory"].as_array().ok_or("E_MODEL: acquired Voice inventory")?;
    let candidates=rows.iter().filter(|row|row["features"]["vocalEvent"]["schema"]=="asterion.vocal-event-observation/1")
        .collect::<Vec<_>>();
    if candidates.is_empty(){return Ok(json!([]))}
    let max=dimension(&source["voiceProfile"]["extent"][0])?;
    let hop=dimension(&assets["acoustic_hop_samples"])? as f64;
    let catalog=object(&assets["initialVoice"],"observations")?;
    let mut role_docs=BTreeMap::new();
    for (sha,raw) in catalog{
        if assets["initialVoice"]["spokenFlow"]["flow"].as_str()==Some(sha.as_str())||assets["initialVoice"]["spokenPerformance"]["performance"].as_str()==Some(sha.as_str()){continue}
        b.branch()?;
        let text=raw.as_str().ok_or("E_TYPE: original vocal observation")?;
        let doc=parse(text.as_bytes(),b)?;
        if let Some(role)=doc["component"].as_str(){
            if matches!(role,"phonology"|"performance"|"waveform-flow"){
                if role_docs.insert(role.to_owned(),(sha,doc)).is_some(){
                    return Err("E_INTEGRITY: duplicate acquired vocal event supervision".into())
                }
            }
        }
    }
    let (_,phonology)=role_docs.get("phonology").ok_or("E_EVIDENCE: event articulation source")?;
    let (performance_sha,performance)=role_docs.get("performance").ok_or("E_EVIDENCE: event performance source")?;
    let (flow_sha,flow)=role_docs.get("waveform-flow").ok_or("E_EVIDENCE: event waveform source")?;
    let timings=&flow["observations"];
    let named=timings["phones"].as_array().ok_or("E_EVIDENCE: event waveform phone roster")?;
    let performance_ids=performance["observations"]["phones"].as_array().ok_or("E_EVIDENCE: event performance roster")?;
    let units=phonology["value"]["units"].as_array().ok_or("E_EVIDENCE: event articulation roster")?;
    let mut results=Vec::new();
    for row in candidates{
        b.branch()?;
        let event=&row["features"]["vocalEvent"];
        exact(event,&["schema","label","recordingSha256","startSample","endSample"])?;
        let label=nonempty(event,"label")?;
        let id=dimension(&row["id"])?;
        let start=event["startSample"].as_u64().ok_or("E_EVIDENCE: event start frame")?;
        let end=event["endSample"].as_u64().ok_or("E_EVIDENCE: event end frame")?;
        let recording=nonempty(event,"recordingSha256")?;
        if start>=end||end>max||recording!=flow["waveSha256"]||recording!=performance["waveSha256"]||
            !units.iter().any(|u|u["phone"]==id)||!performance_ids.iter().enumerate().any(|(i,p)|
                *p==id&&(performance["schema"]=="asterion.voice-performance-source/1"||performance["observations"]["phone_valid"][i].as_f64()==Some(1.0))){
            return Err("E_EVIDENCE: vocal event is not bound to actual acquired articulation and performance".into())
        }
        let matches=named.iter().enumerate().any(|(i,p)|{
            *p==id&&timings["start"][i].as_f64().zip(timings["end"][i].as_f64()).is_some_and(|(a,z)|
                (a*hop-start as f64).abs()<0.0001&&(z*hop-end as f64).abs()<0.0001)
        });
        if !matches{return Err("E_EVIDENCE: vocal event interval differs from the actual waveform objective".into())}
        results.push(json!({"phoneId":id,"label":label,"language":row["language"],"symbol":row["symbol"],
            "recordingSha256":recording,"startSample":start,"endSample":end,
            "performanceEvidence":performance_sha,"waveformEvidence":flow_sha,"qualityVerified":false}));
    }
    Ok(json!(results))
}
