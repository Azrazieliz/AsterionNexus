//! Prior-only lexical context for acquired Voice pronunciation/performance/
//! flow. Derive new teacher rows only from a genuinely enrolled literal
//! suffix and matching independently observed acoustic phone clock.
use super::singing;
use crate::Result;
use serde_json::{json,Value};
use sha2::{Sha256,Digest};
use std::collections::BTreeMap;
pub(crate) const POLICY:&str="asterion.voice-acquired-lexical-continuation/1";
pub(crate) const HISTORY_POLICY:&str="asterion.voice-delivered-lexical-history/1";
pub(crate) const PLANNING_POLICY:&str="asterion.voice-contextual-preflight/1";
pub(crate) const DIALOGUE_POLICY:&str="asterion.voice-dialogue-prior-context/1";
/// The preceding conversation belongs to the dialogue journal, not to the
/// current speaker's acoustic identity. Its exact prior literal suffix may
/// condition the acquired lexical encoder without replaying another voice.
pub(super) fn dialogue(row:&Value,text:&str,capacity:usize,continuity:&Value)->Result<(String,Value)>{
    let prior=row["previousText"].as_str().filter(|v|v.len()<=capacity).ok_or("E_CAPACITY: exact prior dialogue suffix")?;
    let ordinal=row["ordinal"].as_u64().ok_or("E_CLOCK: exact dialogue ordinal")?;
    let local=row["speakerOrdinal"].as_u64().ok_or("E_CLOCK: exact speaker ordinal")?;
    let sha=|v:&Value|v.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|v|v.is_ascii_digit()||matches!(v,b'a'..=b'f')));
    if row["policy"]!=DIALOGUE_POLICY||row.as_object().is_none_or(|v|v.len()!=7)||local>ordinal||
        row["speakerRoot"]!=continuity["root"]||row["speakerOrdinal"]!=continuity["phrase"]||
        !sha(&row["root"])||!sha(&row["speakerRoot"])||!sha(&row["previousChain"])||
        ordinal==0&&(!prior.is_empty()||row["previousChain"]!=row["root"]){
        return Err("E_SCOPE: dialogue prior and independent acquired speaker track".into())
    }
    let instruction=instruction(prior,text,&Value::Null,capacity)?;
    let next=retain_history(prior,text,capacity)?;
    Ok((instruction.clone(),json!({"policy":DIALOGUE_POLICY,"root":row["root"],"ordinal":ordinal,
        "speakerRoot":row["speakerRoot"],"speakerOrdinal":local,"previousChain":row["previousChain"],"historyCapacity":capacity,
        "previousTextDigest":crate::operative::digest("voice-dialogue-prior",&json!(prior))?,
        "instructionDigest":crate::operative::digest("voice-dialogue-context",&json!(instruction))?,
        "currentTextDigest":crate::operative::digest("voice-dialogue-turn",&json!(text))?,
        "priorUsedBytes":instruction.len(),"nextHistory":next,"usesFutureTarget":false,"claimsSpeakerIdentity":false})))
}

/// Exactly one native brief binding is shared by production and planning,
/// so acquired phonology/performance/timing see the same literal context.
pub(crate) fn bind_instruction(program:&mut Value)->Result<Value>{
    let prior=json!({"op":"get","value":{"op":"input","path":""},"path":"/voicePriorText","default":{"op":"const","value":""}});
    let brief=program["body"]["value"]["bindings"].as_array_mut().and_then(|v|v.iter_mut().find(|r|r["name"]=="brief"))
        .ok_or("E_MODEL: acquired contextual Voice brief")?;
    let port=brief.pointer_mut("/value/value/request/fields/inputs/fields/captured_context/fields/instruction")
        .ok_or("E_MODEL: exact prior-literal Voice input")?;
    if *port!=json!({"op":"const","value":""}){return Err("E_MODEL: original Voice lexical capture changed".into())}
    *port=prior.clone();Ok(prior)
}
/// Preflight observes the owner's already-planned literal text, not a
/// delivered waveform. The actual production and planner consume the same
/// prior-only suffix projector; successful planning can retain its literal
/// history while failed candidate cuts cannot advance it.
pub(super) fn planning(row:&Value,text:&str,capacity:usize)->Result<(String,Value)>{
    let previous=row["previousText"].as_str().filter(|v|v.len()<=capacity).ok_or("E_CAPACITY: complete prior planned Voice history")?;
    let ordinal=row["ordinal"].as_u64().ok_or("E_CLOCK: planned Voice ordinal")?;
    if row["policy"]!=PLANNING_POLICY||row.as_object().is_none_or(|v|v.len()!=3)||ordinal==0&&!previous.is_empty(){
        return Err("E_SCOPE: exact prior planned Voice text".into())
    }
    let prior=instruction(previous,text,&Value::Null,capacity)?;
    let next=retain_history(previous,text,capacity)?;
    Ok((prior.clone(),json!({"policy":PLANNING_POLICY,"ordinal":ordinal,"historyCapacity":capacity,
        "priorUsedBytes":prior.len(),"previousTextDigest":crate::operative::digest("voice-lexical-history",&json!(previous))?,
        "instructionDigest":crate::operative::digest("voice-lexical-instruction",&json!(prior))?,
        "nextHistoryDigest":crate::operative::digest("voice-lexical-history",&json!(next))?,
        "nextHistory":next,"usesFutureTarget":false,"claimsDeliveredAudio":false})))
}
fn bytes(text:&str,prior:&str,score:&Value)->Result<String>{Ok(serde_json::to_string(&json!({"instruction":prior,"sourceScore":score,"transcript":text}))?)}
pub(crate) fn instruction(previous:&str,text:&str,score:&Value,capacity:usize)->Result<String>{
    // Keep literal prior context, with Unicode line-break opportunities as
    // well as whitespace. Japanese and other scripts without spaces must
    // not lose an entire preceding turn just because its whole UTF-8 form
    // no longer fits. Do not split an unbreakable grapheme or invent words.
    // Account for JSON escaping in one pass instead of serializing every
    // progressively shorter suffix (quadratic on long histories).
    let overhead=bytes(text,"",score)?.len().saturating_add(2);
    let Some(available)=capacity.checked_sub(overhead)else{return Ok(String::new())};
    let escaped=|c:char|match c{'"'|'\\'|'\u{0008}'|'\u{000c}'|'\n'|'\r'|'\t'=>2, c if c<'\u{0020}'=>6, c=>c.len_utf8()};
    let mut remaining=previous.chars().try_fold(0usize,|sum,c|sum.checked_add(escaped(c)).ok_or("E_LIMIT: encoded Voice lexical prior"))?;
    if remaining<=available{return Ok(previous.to_owned())}
    use unicode_segmentation::UnicodeSegmentation;
    let mut breaks=unicode_linebreak::linebreaks(previous).peekable();
    let mut prior_end=0;
    for (offset,grapheme) in previous.grapheme_indices(true){
        let end=offset+grapheme.len();
        remaining-=grapheme.chars().map(escaped).sum::<usize>();
        let mut allowed=false;
        while breaks.peek().is_some_and(|(at,_)|*at<=end){
            allowed|=breaks.next().unwrap().0==end;
        }
        // Preserve the established whitespace opportunities too, including
        // whitespace that Unicode may treat as a nonbreaking separator.
        if (allowed||grapheme.chars().all(char::is_whitespace))&&remaining<=available {
            prior_end=end;break;
        }
    }
    if prior_end==0{return Ok(String::new())}
    let rest=&previous[prior_end..];
    if bytes(text,rest,score)?.len().saturating_add(2)>capacity{return Err("E_INVARIANT: encoded Voice prior fit".into())}
    Ok(rest.to_owned())
}
/// Retain only a complete suffix that can fit the actual acquired byte
/// tokenizer. A newline preserves each delivered phrase boundary without
/// inventing a summary/word. The next phrase may need a smaller exact suffix.
pub(crate) fn retain_history(previous:&str,current:&str,capacity:usize)->Result<String>{
    let mut joined=String::new();
    if !previous.is_empty(){joined.push_str(previous);joined.push('\n');}
    joined.push_str(current);
    instruction(&joined,"",&Value::Null,capacity)
}
pub(crate) fn brief(text:&str,prior:&str,score:&Value,capacity:usize)->Result<Option<Value>>{
    let instruction=instruction(prior,text,score,capacity)?;
    if instruction.is_empty(){return Ok(None)}
    let raw=bytes(text,&instruction,score)?;let mut values=vec![1u64];
    values.extend(raw.bytes().map(|b|u64::from(b)+8));values.push(2);values.resize(capacity,0);
    Ok(Some(json!({"shape":[1,capacity],"dtype":"int32","values":values})))
}
struct Lesson{cut:usize,text:String,previous:String,target:Value}
fn raw<'a>(source:&'a Value,component:&str)->Result<Option<Value>>{
    let Some(rows)=source["ownedAssets"]["initialVoice"]["observations"].as_object()else{return Ok(None)};
    let mut found=None;
    for(k,v)in rows{
        if source["ownedAssets"]["initialVoice"]["spokenFlow"]["flow"].as_str()==Some(k.as_str())||source["ownedAssets"]["initialVoice"]["spokenPerformance"]["performance"].as_str()==Some(k.as_str()){continue}
        let Some(w)=v.as_str()else{continue};if !w.contains(&format!("\"component\":\"{component}\"")){continue}
        if format!("{:x}",Sha256::digest(w.as_bytes()))!=*k{return Err("E_INTEGRITY: exact Voice lexical observation".into())}
        let d:Value=serde_json::from_str(w)?;if d["component"]==component&&found.replace(d).is_some(){return Ok(None)}
    }Ok(found)
}
fn lessons(source:&Value,physical:&Value)->Result<Vec<Lesson>>{
    if source["voiceLexicalContinuation"]!=POLICY{return Ok(vec![])}
    let Some(doc)=raw(source,"phonology")?else{return Ok(vec![])};
    let Some(text)=doc["captured_context"]["transcript"].as_str()else{return Ok(vec![])};
    let pronunciation=&doc["value"];let Some(units)=pronunciation["units"].as_array()else{return Ok(vec![])};
    let capacity=source["voiceProfile"]["phone_capacity"].as_u64().unwrap_or(0) as usize;
    let context=source["voiceProfile"]["context_capacity"].as_u64().unwrap_or(0) as usize;
    let tokens=source["voiceProfile"]["token_capacity"].as_u64().unwrap_or(0) as usize;
    let maximum=source["voiceProfile"]["extent"][0].as_u64().unwrap_or(0) as usize;
    let hop=source["ownedAssets"]["acoustic_hop_samples"].as_f64().unwrap_or(0.);
    let inventory=source["ownedAssets"]["phone_inventory"].as_array().into_iter().flatten().filter_map(|v|Some((v["id"].as_u64()?,v["language"].as_str()?))).collect::<BTreeMap<_,_>>();
    if hop<=0.||singing::pronunciation(pronunciation,text,&inventory,capacity).is_err(){return Ok(vec![])}
    let (Some(phones),Some(starts),Some(ends))=(physical["phones"].as_array(),physical["start"].as_array(),physical["end"].as_array())else{return Ok(vec![])};
    if phones.len()!=capacity||starts.len()!=capacity||ends.len()!=capacity||units.len()<2||units.len()>capacity||
        units.iter().zip(phones).any(|(u,v)|u["phone"]!=*v)||phones[units.len()..].iter().any(|v|v!=0){return Ok(vec![])}
    let sample=|v:&Value|->Option<usize>{let x=v.as_f64()?*hop;let n=x.round();(x>=0.&&n<=maximum as f64&&(x-n).abs()<=1e-5).then_some(n as usize)};
    let chars=text.chars().collect::<Vec<_>>();let mut boundary=0;let mut result=Vec::new();let mut previous_end=0;
    for(i,u)in units.iter().enumerate(){
        let a=u["start"].as_u64().unwrap_or(u64::MAX)as usize;let z=u["end"].as_u64().unwrap_or(u64::MAX)as usize;
        let(Some(start),Some(end))=(sample(&starts[i]),sample(&ends[i]))else{return Ok(vec![])};
        if a>z||z>chars.len()||start<previous_end||end<=start{return Ok(vec![])}
        if i>0&&a>=boundary&&a>0&&a<chars.len()&&start>0{
            let previous=chars[..a].iter().collect::<String>();let suffix=chars[a..].iter().collect::<String>();
            let mut observed=Vec::new();
            for member in &units[i..]{
                let Some(first)=member["start"].as_u64().and_then(|n|n.checked_sub(a as u64))else{break};
                let Some(last)=member["end"].as_u64().and_then(|n|n.checked_sub(a as u64))else{break};
                let mut row=member.clone();row["start"]=json!(first);row["end"]=json!(last);observed.push(row);
            }
            let target=json!({"language":pronunciation["language"],"units":observed});
            if !previous.trim().is_empty()&&!suffix.trim().is_empty()&&target["units"].as_array().unwrap().len()==units.len()-i&&
                singing::pronunciation(&target,&suffix,&inventory,capacity).is_ok()&&serde_json::to_vec(&target)?.len()+1<=tokens&&
                brief(&suffix,&previous,&Value::Null,context)?.is_some(){
                result.push(Lesson{cut:i,text:suffix,previous,target});
            }
        }
        boundary=boundary.max(z);previous_end=end;
    }Ok(result)
}
fn physical_pair(source:&Value)->Result<Option<(Value,Value)>>{
    let(Some(a),Some(z))=(raw(source,"performance")?,raw(source,"waveform-flow")?)else{return Ok(None)};
    if a["schema"]!="asterion.voice-performance-source/1"||z["schema"]!="asterion.voice-flow-source/1"||a["waveSha256"].as_str().is_none_or(|v|v.len()!=64||!v.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')))||a["waveSha256"]!=z["waveSha256"]{return Ok(None)}
    if ["phones","start","end"].iter().any(|k|a["observations"][*k]!=z["observations"][*k]){return Ok(None)}
    Ok(Some((a,z)))
}
pub(crate) fn admitted(source:&Value)->Result<bool>{
    if source["voiceLexicalContinuation"]!=POLICY{return Ok(false)}
    let Some((a,_))=physical_pair(source)?else{return Ok(false)};
    Ok(!lessons(source,&a["observations"])?.is_empty())
}
pub(crate) fn project(source:&Value,fields:&mut Value,role:&str,visit:u64)->Result<bool>{
    if source["voiceLexicalContinuation"]!=POLICY||visit%2!=0||!matches!(role,"phonology"|"performance"){return Ok(false)}
    let Some((a,_))=physical_pair(source)?else{return Ok(false)};
    let rows=lessons(source,&a["observations"])?;
    if rows.is_empty(){return Ok(false)}
    let lesson=&rows[((visit/2)%rows.len()as u64)as usize];
    let capacity=source["voiceProfile"]["phone_capacity"].as_u64().unwrap_or(0) as usize;
    let context=source["voiceProfile"]["context_capacity"].as_u64().unwrap_or(0) as usize;
    let tokens=source["voiceProfile"]["token_capacity"].as_u64().unwrap_or(0) as usize;
    let brief=brief(&lesson.text,&lesson.previous,&Value::Null,context)?.ok_or("E_INVARIANT: contextual Voice lesson fit")?;
    if role=="phonology"{
        let raw=serde_json::to_vec(&lesson.target)?;
        let mut input=vec![json!(1)];input.extend(raw.iter().map(|b|json!(u64::from(*b)+8)));input.resize(tokens,json!(0));
        let mut target=raw.iter().map(|b|json!(u64::from(*b)+8)).collect::<Vec<_>>();target.push(json!(2));target.resize(tokens,json!(-100));
        fields["tokens"]=json!({"shape":[1,tokens],"dtype":"int32","values":input});
        fields["targets"]=json!({"shape":[1,tokens],"dtype":"int32","values":target});
    }else{
        // Already independently measured regular performance lesson. Shift
        // actual per-phone supervision as one aligned row, preserve masks.
        let map=fields.as_object_mut().ok_or("E_TYPE: contextual performance fields")?;
        for(k,v)in map{
            if k=="brief_tokens"{continue}
            let shape=v["shape"].as_array().ok_or("E_SHAPE: contextual performance axes")?;
            if shape.len()<2||shape[0]!=1||shape[1]!=capacity{return Err("E_SHAPE: detached contextual performance control".into())}
            let stride=shape[2..].iter().try_fold(1usize,|n,v|n.checked_mul(v.as_u64()? as usize)).ok_or("E_LIMIT: contextual performance row width")?;
            let values=v["values"].as_array_mut().ok_or("E_SHAPE: contextual performance values")?;
            if values.len()!=capacity.checked_mul(stride).ok_or("E_LIMIT: contextual performance extent")?{return Err("E_SHAPE: contextual performance extent".into())}
            let shifted=values[lesson.cut*stride..].to_vec();let pad=if k=="register"{json!(-100)}else{json!(0)};
            values.clear();values.extend(shifted);values.resize(capacity*stride,pad);
        }
    }
    fields["brief_tokens"]=brief;Ok(true)
}
#[cfg(test)]mod tests{
 #[test]fn actual_dialogue_lexical_prior_is_separate_from_speaker_acoustic_identity()->Result<()>{
    let root="a".repeat(64);let actor="b".repeat(64);let chain="c".repeat(64);
    let own=json!({"root":actor,"phrase":0});
    let row=json!({"policy":DIALOGUE_POLICY,"root":root,"ordinal":1,"speakerRoot":actor,"speakerOrdinal":0,
        "previousText":"The door is open.","previousChain":chain});
    let (prior,proof)=dialogue(&row,"Then enter.",128,&own)?;
    assert_eq!(prior,"The door is open.");assert_eq!(proof["speakerOrdinal"],0);
    assert_eq!(proof["nextHistory"],"The door is open.\nThen enter.");
    assert_eq!(proof["claimsSpeakerIdentity"],false);assert_eq!(proof["usesFutureTarget"],false);
    assert!(dialogue(&row,"Then enter.",128,&json!({"root":"d".repeat(64),"phrase":0})).is_err());
    Ok(())
 }

    use super::*;
    #[test]fn native_plan_and_delivery_share_identical_prior_bound_phonology_and_clock(){
        for source in [include_str!("bootstrap_voice.json"),include_str!("bootstrap_voice_identity.json")]{
            let template:Value=serde_json::from_str(source).unwrap();
            let mut production=template["window"].clone();let mut planner=production.clone();
            let rows=planner["body"]["value"]["bindings"].as_array_mut().unwrap();
            let end=rows.iter().position(|r|r["name"]=="timeline").unwrap();rows.truncate(end+1);
            let prior=bind_instruction(&mut production).unwrap();
            assert_eq!(bind_instruction(&mut planner).unwrap(),prior);
            assert_eq!(planner["body"]["value"]["bindings"].as_array().unwrap(),&production["body"]["value"]["bindings"].as_array().unwrap()[..end+1]);
            assert_ne!(template["window"]["body"]["value"]["bindings"],production["body"]["value"]["bindings"]);
        }
    }
    #[test]fn contextual_preflight_uses_same_actual_literal_projection_as_delivery()->Result<()>{
        let first=json!({"policy":PLANNING_POLICY,"ordinal":0,"previousText":""});
        let (opening,a)=planning(&first,"First original words.",99)?;
        assert_eq!(opening,"");assert_eq!(a["nextHistory"],"First original words.");
        let second=json!({"policy":PLANNING_POLICY,"ordinal":1,"previousText":a["nextHistory"]});
        let text="次の原文";
        let (prior,z)=planning(&second,text,99)?;
        assert_eq!(prior,instruction("First original words.",text,&Value::Null,99)?);
        assert_eq!(z["nextHistory"],retain_history("First original words.",text,99)?);
        assert!(!z["claimsDeliveredAudio"].as_bool().unwrap());
        let mut changed=first;changed["previousText"]=json!("No prior");assert!(planning(&changed,text,99).is_err());Ok(())
    }
    #[test]fn unspaced_context_is_retained_on_real_byte_token_boundary()->Result<()>{
        let text="新しい質問ですか。";
        let previous="昨日は雨でした。今日は晴れました。";
        let suffix="今日は晴れました。";
        let capacity=bytes(text,suffix,&Value::Null)?.len()+2;
        let selected=instruction(previous,text,&Value::Null,capacity)?;
        assert_eq!(selected,suffix);
        assert_eq!(brief(text,previous,&Value::Null,capacity)?.unwrap()["shape"],json!([1,capacity]));
        let joined=retain_history(previous,text,capacity)?;
        assert!(format!("{previous}\n{text}").ends_with(&joined));
        let escaped="先の話。\"題\\材\u{0001}。";
        let tail="\"題\\材\u{0001}。";
        let cap=bytes(text,tail,&Value::Null)?.len()+2;
        let result=instruction(escaped,text,&Value::Null,cap)?;
        assert!(escaped.ends_with(&result));
        assert!(!result.is_empty());
        assert!(bytes(text,&result,&Value::Null)?.len()+2<=cap);
        assert_eq!(instruction("unbreakableword",text,&Value::Null,bytes(text,"ord",&Value::Null)?.len()+2)?,"");
        Ok(())
    }
    #[test]fn observed_suffix_teaches_exact_prior_only_support_and_measured_performance()->Result<()>{
        let text="ab cd";
        let target=json!({"language":"en","units":[{"phone":1,"start":0,"end":2,"stress":0.2,"boundary":"word"},{"phone":2,"start":3,"end":4,"stress":0.5,"boundary":"none"},{"phone":3,"start":4,"end":5,"stress":0.7,"boundary":"word"}]});
        let physical=json!({"phones":[1,2,3,0],"start":[0,20,40,0],"end":[20,40,60,0]});
        let mut catalog=serde_json::Map::new();let sha="a".repeat(64);
        for doc in [json!({"component":"phonology","captured_context":{"transcript":text},"value":target}),
            json!({"schema":"asterion.voice-performance-source/1","component":"performance","waveSha256":sha,"observations":physical}),
            json!({"schema":"asterion.voice-flow-source/1","component":"waveform-flow","waveSha256":sha,"observations":physical})]{
            let w=serde_json::to_string(&doc)?;catalog.insert(format!("{:x}",Sha256::digest(w.as_bytes())),json!(w));
        }
        let source=json!({"voiceLexicalContinuation":POLICY,"voiceProfile":{"phone_capacity":4,"context_capacity":256,"token_capacity":512,"extent":[100]},
            "ownedAssets":{"acoustic_hop_samples":1,"phone_inventory":[{"id":1,"language":"en"},{"id":2,"language":"en"},{"id":3,"language":"en"}],"initialVoice":{"observations":catalog}}});
        assert!(admitted(&source)?);
        let mut x=json!({});assert!(project(&source,&mut x,"phonology",0)?);
        let tokens=x["brief_tokens"]["values"].as_array().unwrap();let e=tokens.iter().position(|v|v==2).unwrap();
        let data=tokens[1..e].iter().map(|v|(v.as_u64().unwrap()-8)as u8).collect::<Vec<_>>();
        let context:Value=serde_json::from_slice(&data)?;
        assert_eq!(context,json!({"instruction":"ab ","sourceScore":null,"transcript":"cd"}));
        let y=x.clone();assert!(!project(&source,&mut x,"phonology",1)?);assert_eq!(x,y);
        let mut performance=json!({"phones":{"shape":[1,4],"dtype":"int32","values":[1,2,3,0]},"register":{"shape":[1,4],"dtype":"int32","values":[2,3,4,-100]},
            "acoustic":{"shape":[1,4,2],"dtype":"f32le","values":[1.,2.,3.,4.,5.,6.,0.,0.]}});
        assert!(project(&source,&mut performance,"performance",0)?);
        assert_eq!(performance["phones"]["values"],json!([2,3,0,0]));assert_eq!(performance["register"]["values"],json!([3,4,-100,-100]));
        assert_eq!(performance["acoustic"]["values"],json!([3.,4.,5.,6.,0.,0.,0,0]));
        assert_eq!(performance["brief_tokens"],y["brief_tokens"]);
        let mut wrong=physical.clone();wrong["phones"][1]=json!(1);assert!(lessons(&source,&wrong)?.is_empty());
        let mut old=source.clone();old.as_object_mut().unwrap().remove("voiceLexicalContinuation");
        assert!(!admitted(&old)?);assert!(!project(&old,&mut performance,"performance",0)?);
        assert_eq!(instruction("éé abc ","def",&Value::Null,bytes("def","abc ",&Value::Null)?.len()+2)?,"abc ");
        Ok(())
    }
}
