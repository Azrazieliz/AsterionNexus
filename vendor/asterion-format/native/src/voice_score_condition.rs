//! Exact score-conditioned acoustic supervision. Never infer semantic
//! register/effort/dynamics from unannotated PCM or substitute a reference.
use super::singing;
use crate::Result;
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::collections::BTreeMap;
pub(crate) const POLICY:&str="asterion.voice-source-score-conditioned-performance/1";
fn sample(v:&Value,rate:usize)->Option<usize>{
    let a=v["numerator"].as_u64()? as u128*rate as u128;
    let d=v["denominator"].as_u64()? as u128;
    if d==0||a%d!=0{return None}usize::try_from(a/d).ok()
}
fn interval(v:&Value,hop:f64)->Option<usize>{let n=v.as_f64()?*hop;
    (n.is_finite()&&n>=0.&&n<=usize::MAX as f64&&(n-n.round()).abs()<1e-5).then_some(n.round() as usize)}
fn context_tokens(text:&str,score:&Value,cap:usize)->Result<Vec<u64>>{
    let bytes=serde_json::to_string(&json!({"instruction":"","sourceScore":score,"transcript":text}))?;
    if bytes.len()+2>cap{return Err("E_CAPACITY: complete score-conditioned Voice context".into())}
    let mut tokens=Vec::with_capacity(cap);tokens.push(1);tokens.extend(bytes.bytes().map(|b|u64::from(b)+8));tokens.push(2);tokens.resize(cap,0);Ok(tokens)
}
fn source_pair(source:&Value)->Result<Option<(Value,Value)>>{
    let Some(rows)=source["ownedAssets"]["initialVoice"]["observations"].as_object()else{return Ok(None)};
    let(mut score,mut align)=(None,None);
    for(k,v)in rows{
        if source["ownedAssets"]["initialVoice"]["spokenFlow"]["flow"].as_str()==Some(k.as_str())||source["ownedAssets"]["initialVoice"]["spokenPerformance"]["performance"].as_str()==Some(k.as_str()){continue}
        let Some(raw)=v.as_str()else{continue};
        if !raw.contains("\"component\":\"singing-score\"")&&!raw.contains("\"component\":\"singing-alignment\""){continue}
        if format!("{:x}",Sha256::digest(raw.as_bytes()))!=*k{return Err("E_INTEGRITY: score-conditioned observed source".into())}
        let doc:Value=serde_json::from_str(raw)?;
        let slot=match doc["component"].as_str(){Some("singing-score")=>&mut score,Some("singing-alignment")=>&mut align,_=>continue};
        if slot.replace(doc).is_some(){return Ok(None)}
    }
    let(Some(s),Some(a))=(score,align)else{return Ok(None)};
    let sc=&s["captured_context"];let ac=&a["captured_context"];
    if sc["transcript"]!=ac["transcript"]||sc["pronunciation"]!=ac["pronunciation"]||s["value"]!=ac["score"]{return Ok(None)}
    Ok(Some((s,a)))
}
fn observed_tokens(source:&Value,fields:&Value)->Result<Option<Vec<u64>>>{
    if source["voiceScoreConditioning"]!=POLICY{return Ok(None)}
    let Some((score,alignment))=source_pair(source)? else{return Ok(None)};
    let ctx=&alignment["captured_context"];let Some(text)=ctx["transcript"].as_str()else{return Ok(None)};
    let rate=source["ownedArchitecture"]["sample_rate"].as_u64().unwrap_or(0) as usize;
    let capacity=source["voiceProfile"]["phone_capacity"].as_u64().unwrap_or(0) as usize;
    let maximum=source["voiceProfile"]["extent"][0].as_u64().unwrap_or(0) as usize;
    let cap=source["voiceProfile"]["context_capacity"].as_u64().unwrap_or(0) as usize;
    let Some(hop)=source["ownedAssets"]["acoustic_hop_samples"].as_f64().filter(|v|*v>0.)else{return Ok(None)};
    let inventory=source["ownedAssets"]["phone_inventory"].as_array().into_iter().flatten().filter_map(|v|Some((v["id"].as_u64()?,v["language"].as_str()?))).collect::<BTreeMap<_,_>>();
    if singing::pronunciation(&ctx["pronunciation"],text,&inventory,capacity).is_err(){return Ok(None)}
    let Ok(lower)=singing::lower(&ctx["pronunciation"],&score["value"],&alignment["value"],text,rate,capacity,maximum)else{return Ok(None)};
    let Some(ids)=lower["phones"].as_array()else{return Ok(None)};
    let Some(notes)=score["value"]["notes"].as_array()else{return Ok(None)};
    let Some(segments)=alignment["value"]["segments"].as_array()else{return Ok(None)};
    let (Some(phones),Some(starts),Some(ends))=(fields["phones"].as_array(),fields["start"].as_array(),fields["end"].as_array())else{return Ok(None)};
    if phones.len()!=capacity||starts.len()!=capacity||ends.len()!=capacity||phones[..ids.len()]!=ids[..]||phones[ids.len()..].iter().any(|v|v.as_u64()!=Some(0)){return Ok(None)}
    let mut prior_end=0usize;let mut previous="";
    for(i,seg)in segments.iter().enumerate(){
        let Some(id)=seg["note_id"].as_str()else{return Ok(None)};
        let Some(note)=notes.iter().find(|n|n["id"]==id)else{return Ok(None)};
        let Some(a)=sample(&note["start"],rate)else{return Ok(None)};
        let Some(z)=sample(&note["duration"],rate).and_then(|d|a.checked_add(d))else{return Ok(None)};
        let(Some(u),Some(v))=(interval(&starts[i],hop),interval(&ends[i],hop))else{return Ok(None)};
        if u<v&&u>=a&&v<=z&&u==if previous==id{prior_end}else{a}{}else{return Ok(None)}
        if segments.get(i+1).is_none_or(|next|next["note_id"]!=id)&&v!=z{return Ok(None)}
        if let Some(hz)=fields.get("note_hz").and_then(|v|v[i].as_f64()){
            if hz>0.&&(hz-note["frequency_hz"].as_f64().unwrap_or(0.)).abs()>1e-5{return Ok(None)}
        }
        prior_end=v;previous=id;
    }
    match context_tokens(text,&score["value"],cap){Ok(v)=>Ok(Some(v)),Err(_)=>Ok(None)}
}
pub(crate) fn apply(source:&Value,fields:&mut serde_json::Map<String,Value>)->Result<bool>{
    if source["voiceScoreConditioning"]!=POLICY{return Ok(false)}
    let compact=json!({"phones":fields["phones"]["values"],"start":fields["start"]["values"],"end":fields["end"]["values"],"note_hz":fields.get("note_hz").map(|v|v["values"].clone())});
    let Some(tokens)=observed_tokens(source,&compact)?else{return Ok(false)};
    let field=fields.get_mut("brief_tokens").ok_or("E_EVIDENCE: owned scored Voice brief")?;
    if field["shape"]!=json!([1,tokens.len()]){return Err("E_SHAPE: scored Voice context width".into())}
    field["values"]=json!(tokens);Ok(true)
}
pub(crate) fn admitted(source:&Value)->Result<bool>{
    if source["voiceScoreConditioning"]!=POLICY{return Ok(false)}
    let Some(rows)=source["ownedAssets"]["initialVoice"]["observations"].as_object()else{return Ok(false)};
    let(mut performance,mut flow)=(None,None);
    for(k,v)in rows{
        if source["ownedAssets"]["initialVoice"]["spokenFlow"]["flow"].as_str()==Some(k.as_str())||source["ownedAssets"]["initialVoice"]["spokenPerformance"]["performance"].as_str()==Some(k.as_str()){continue}
        let Some(raw)=v.as_str()else{continue};
        if !raw.contains("\"component\":\"performance\"")&&!raw.contains("\"component\":\"waveform-flow\""){continue}
        if format!("{:x}",Sha256::digest(raw.as_bytes()))!=*k{return Err("E_INTEGRITY: scored Voice observed control".into())}
        let row:Value=serde_json::from_str(raw)?;
        if observed_tokens(source,&row["observations"])?.is_some(){match row["schema"].as_str(){
            Some("asterion.voice-performance-source/1")=>performance=row["waveSha256"].as_str().map(str::to_owned),
            Some("asterion.voice-flow-source/1")=>flow=row["waveSha256"].as_str().map(str::to_owned),_=>{}}}
    }Ok(performance.is_some()&&performance==flow)
}
pub(crate) fn run_score(q:&Value,text:&str,phones:&[Value],notes:&[Value],inventory:&BTreeMap<u64,&str>,rate:usize,cap:usize,maximum:usize)->Result<Value>{
    let plan=&q["plan"];let a=q["segmentStart"].as_u64().and_then(|v|usize::try_from(v).ok()).ok_or("E_EVIDENCE: scored run begin")?;
    let z=q["segmentEnd"].as_u64().and_then(|v|usize::try_from(v).ok()).ok_or("E_EVIDENCE: scored run end")?;
    singing::pronunciation(&plan["pronunciation"],text,inventory,cap)?;
    let lowered=singing::lower(&plan["pronunciation"],&plan["originalScore"],&plan["alignment"],text,rate,cap,maximum)?;
    let all=lowered["phones"].as_array().ok_or("E_EVIDENCE: scored run phones")?;
    if a>=z||z>all.len()||&all[a..z]!=phones||&lowered["notes"].as_array().ok_or("E_EVIDENCE: scored run notes")?[a..z]!=notes{return Err("E_EVIDENCE: scored run changed actual phone or note clock".into())}
    let rests=lowered["restsBefore"].as_array();
    if rests.is_some_and(|r|r[a+1..z].iter().any(|v|v!=0))||
        a>0&&rests.is_none_or(|r|r[a]==0)||z<all.len()&&rests.is_none_or(|r|r[z]==0){
        return Err("E_CLOCK: scored run must cover complete notes between original rests".into())
    }
    let segments=plan["alignment"]["segments"].as_array().ok_or("E_EVIDENCE: scored run alignment")?;
    let ids=segments[a..z].iter().map(|s|&s["note_id"]).collect::<Vec<_>>();
    let mut selected=Vec::new();let mut offset=None;
    for n in plan["originalScore"]["notes"].as_array().ok_or("E_EVIDENCE: scored run original score")?{
        if !ids.contains(&&n["id"]){continue}
        let start=sample(&n["start"],rate).ok_or("E_CLOCK: score left boundary")?;
        let base=*offset.get_or_insert(start);let mut row=n.clone();if base!=0{row["start"]=json!({"numerator":start-base,"denominator":rate});}selected.push(row);
    }
    Ok(json!({"kind":"singing","notes":selected}))
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn observed_score_requires_exact_clock_and_both_physical_roles()->Result<()>{
        let text="a";let p=json!({"language":"en","units":[{"phone":1,"start":0,"end":1,"stress":0.5,"boundary":"word"}]});
        let note=json!({"id":"n","start":{"numerator":0,"denominator":1000},"duration":{"numerator":20,"denominator":1000},"frequency_hz":200.,"text_start":0,"text_end":1,"register":"generic","effort":0.3,"dynamics":0.7});
        let score=json!({"kind":"singing","notes":[note]});
        let alignment=json!({"segments":[{"phone_index":0,"note_id":"n","weight":1.}]});
        let controls=json!({"phones":[1,0],"start":[0,0],"end":[20,0],"note_hz":[200.,0.]});
        let mut rows=serde_json::Map::new();
        for row in [json!({"component":"singing-score","captured_context":{"transcript":text,"pronunciation":p},"value":score}),
            json!({"component":"singing-alignment","captured_context":{"transcript":text,"pronunciation":p,"score":score},"value":alignment}),
            json!({"schema":"asterion.voice-performance-source/1","component":"performance","waveSha256":"same","observations":controls}),
            json!({"schema":"asterion.voice-flow-source/1","component":"waveform-flow","waveSha256":"same","observations":controls})]{
            let raw=serde_json::to_string(&row)?;rows.insert(format!("{:x}",Sha256::digest(raw.as_bytes())),json!(raw));
        }
        let source=json!({"voiceScoreConditioning":POLICY,"ownedArchitecture":{"sample_rate":1000},"voiceProfile":{"phone_capacity":2,"extent":[100],"context_capacity":1024},
            "ownedAssets":{"acoustic_hop_samples":1,"phone_inventory":[{"id":1,"language":"en"}],"initialVoice":{"observations":rows}}});
        assert!(admitted(&source)?);
        let tokens=observed_tokens(&source,&controls)?.unwrap();
        assert_eq!(tokens,context_tokens(text,&score,1024)?);
        let mut shifted=controls.clone();shifted["end"][0]=json!(19);assert!(observed_tokens(&source,&shifted)?.is_none());
        let mut changed=controls.clone();changed["note_hz"][0]=json!(220.);assert!(observed_tokens(&source,&changed)?.is_none());
        let mut old=source.clone();old.as_object_mut().unwrap().remove("voiceScoreConditioning");assert!(!admitted(&old)?);assert!(observed_tokens(&old,&controls)?.is_none());
        let plan=json!({"plan":{"pronunciation":p,"originalScore":score,"alignment":alignment},"segmentStart":0,"segmentEnd":1});
        let rendered=run_score(&plan,text,&[json!(1)],&[json!({"frequency_hz":200.,"samples":20})],&BTreeMap::from([(1,"en")]),1000,2,100)?;
        assert_eq!(rendered,score);
        let mut stronger=rendered.clone();stronger["notes"][0]["effort"]=json!(0.9);assert_ne!(context_tokens(text,&stronger,1024)?,tokens);
        let mut quieter=rendered.clone();quieter["notes"][0]["dynamics"]=json!(0.1);assert_ne!(context_tokens(text,&quieter,1024)?,tokens);
        assert!(run_score(&plan,text,&[json!(1)],&[json!({"frequency_hz":200.,"samples":19})],&BTreeMap::from([(1,"en")]),1000,2,100).is_err());
        Ok(())
    }
}
