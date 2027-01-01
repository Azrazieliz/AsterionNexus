//! Ordinary original Voice can consume an already-owned K01 or K05 articulatory
//! law through the existing exact clipped cooperation authority. Never
//! accept a caller-manufactured handle, replay a source waveform, or infer
//! a speaker identity/quality from the presence of an export.
use super::*;
use serde_json::{json,Value};
pub(crate) const POLICY:&str="asterion.voice-owned-artist-articulation/1";
pub(super) struct Selection{pub source:Value,pub handle:Value}

fn c(v:Value)->Value{json!({"op":"const","value":v})}
fn v(name:&str)->Value{json!({"op":"var","name":name})}
fn mode()->Value{json!({"op":"get","value":v("vocal"),"path":"/mode"})}
fn guard()->Value{json!({"name":"ordinaryArticulationChecked","value":{"op":"if",
        "condition":{"op":"compare","operator":"eq","args":[v("ordinaryArticulation"),c(json!(true))]},
        "then":{"op":"assert","code":"ordinary-owned-voice-requires-articulatory-law",
            "condition":{"op":"compare","operator":"eq","args":[mode(),c(json!("articulatory-source-filter"))]},
            "value":c(json!(true))},"else":c(json!(true))}})}
fn marker()->Value{json!({"op":"get","value":{"op":"input","path":""},"path":"/voiceOwnedArticulation","default":c(json!(false))})}
/// Exact controller re-lowering only. An ordinary original articulation
/// request uses the existing physical filter arm, never the generic
/// source-waveform arm. Historical signed controllers remain untouched.
pub(crate) fn bind(program:&mut Value)->Result<()>{
    let function=program["functions"].get_mut("voice.character").ok_or("E_MODEL: actual owned Voice callback")?;
    let params=function["parameters"].as_array_mut().ok_or("E_MODEL: exact owned Voice callback parameters")?;
    if params.as_slice()!=[json!("binding"),json!("performance"),json!("seed")]{return Err("E_MODEL: exact owned Voice callback parameters".into())}
    params.push(json!("ordinaryArticulation"));
    let bindings=function["body"]["bindings"].as_array_mut().ok_or("E_MODEL: actual vocal law callback")?;
    let at=bindings.iter().position(|r|r["name"]=="rendered").ok_or("E_MODEL: actual vocal realization before rendering")?;
    if at==0||bindings[..at].iter().all(|r|r["name"]!="same_clock"){return Err("E_MODEL: exact owned vocal result clock".into())}
    bindings.insert(at,guard());
    let outer=program["body"]["value"]["bindings"].as_array_mut().ok_or("E_MODEL: exact Voice production bindings")?;
    let realized=outer.iter_mut().find(|row|row["name"]=="realized").ok_or("E_MODEL: actual voice identity invocation")?;
    let call=&mut realized["value"]["else"];
    if call["op"]!="call"||call["name"]!="voice.character"{return Err("E_MODEL: detached owned Voice callback".into())}
    call["args"].as_array_mut().filter(|a|a.len()==3).ok_or("E_MODEL: actual owned Voice callback arguments")?
        .push(marker());
    Ok(())
}
fn verify_program(program:&Value)->Result<()>{
    let function=&program["functions"]["voice.character"];
    if function["parameters"]!=json!(["binding","performance","seed","ordinaryArticulation"]){return Err("E_INCOMPATIBLE: signed ordinary original Voice callback binding".into())}
    let rows=function["body"]["bindings"].as_array().ok_or("E_MODEL: actual ordinary Voice callback")?;
    let at=rows.iter().position(|row|*row==guard()).ok_or("E_INTEGRITY: signed ordinary Voice original-articulation assertion")?;
    let rendered=rows.get(at+1).ok_or("E_MODEL: actual Voice realization after scope assertion")?;
    if rendered["name"]!="rendered"||rendered.pointer("/value/else/value/name").and_then(Value::as_str)!=Some("voice.character-filter"){
        return Err("E_INCOMPATIBLE: owned original Voice must render the actual physical law".into())
    }
    let outer=program["body"]["value"]["bindings"].as_array().ok_or("E_MODEL: exact ordinary Voice output bindings")?;
    let realized=outer.iter().find(|row|row["name"]=="realized").ok_or("E_MODEL: actual owned Voice invocation")?;
    let wave=outer.iter().find(|row|row["name"]=="wave").ok_or("E_MODEL: actual owned Voice output")?;
    if realized.pointer("/value/else/name").and_then(Value::as_str)!=Some("voice.character")||
        realized.pointer("/value/else/args/3")!=Some(&marker())||
        wave["value"]!=json!({"op":"get","value":v("realized"),"path":"/signal"}){
        return Err("E_INTEGRITY: signed ordinary vocal realization is not on the actual Voice output route".into())
    }Ok(())
}
// Keep the signed controller policy ID stable. The exact source profile and
// public operation determine which granted native vocal law is invoked.
fn source_operation(source:&Value)->Result<(Profile,&'static str)>{
    match source["profile"].as_str(){
        Some("K01")=>Ok((Profile::Knowledge(1),"character.voice")),
        Some("K05")=>Ok((Profile::Knowledge(5),"artist.voice")),
        _=>Err("E_SCOPE: exact Character or Artist vocal package required".into()),
    }
}
fn sha(v:&Value)->bool{v.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|c|c.is_ascii_digit()||(b'a'..=b'f').contains(&c)))}
pub(super) fn select(session:&NativeSession,config:&Value,q:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Selection>{
    let row=q.get("ownedVocalArticulation").ok_or("E_TYPE: exact selected vocal source")?;
    let source=&row["source"];let namespace=operative::field(source,"namespace")?;let revision=operative::field(source,"revision")?;
    let (profile,operation)=source_operation(source)?;
    if row.as_object().is_none_or(|a|a.len()!=2)||row["policy"]!=POLICY||source.as_object().is_none_or(|a|a.len()!=6)||
       !sha(&source["sha256"])||!sha(&source["manifestChunk"])||!sha(&source["revision"])||
       source["bytes"].as_u64().is_none_or(|n|n==0)||namespace==session.source.namespace()||
       config["ownedVocalArticulationPolicy"]!=POLICY{
        return Err("E_SCOPE: exact compatible signed ordinary vocal articulation route unavailable".into())
    }
    let actual=session.source_at(namespace,revision)?;let manifest=actual.manifest();
    if actual.authority()!=AuthorityState::Authorized||manifest.manifest.profile!=Some(profile)||
        manifest.chunk_digest()?.to_string()!=source["manifestChunk"].as_str().unwrap()||
        !manifest.manifest.exports.contains_key(operation){
        return Err("E_INTEGRITY: exact selected vocal law package".into())
    }
    let production=session.source.reader.manifest().manifest.exports.get("produce/voice").ok_or("E_INCOMPLETE: actual owned Voice production export")?.object.to_string();
    let mechanism=session.source.record("mechanisms",&production,b)?.ok_or("E_INCOMPLETE: actual owned Voice production mechanism")?;
    let program=session.source.record("objects",operative::field(&mechanism["payload"],"program")?,b)?.ok_or("E_INCOMPLETE: exact signed ordinary Voice callback program")?;
    verify_program(&program["payload"])?;
    let (_,slots)=session.action_cooperation(config,b,cancel)?;
    let mut matching=slots.iter().filter(|slot|slot["id"]=="voiceIdentity"&&slot["semanticRole"]=="asterion:voice/performance"&&
        slot["multiple"]==false&&!slot["requiredContract"].is_null());
    let slot=matching.next().ok_or("E_INCOMPLETE: signed ordinary Voice cooperation input")?;
    if matching.next().is_some(){return Err("E_CONFLICT: repeated ordinary Voice cooperation input".into())}
    let offers=slot["offers"].as_array().ok_or("E_INCOMPLETE: actual bound Voice cooperation offers")?;
    let mut matched=offers.iter().filter(|offer|offer["profile"]==source["profile"]&&offer["namespace"]==namespace&&offer["revision"]==revision&&
        offer["operation"]==operation&&offer["bindingStatus"]=="bound"&&offer["binding"]["requirement"]==slot["requiredFingerprint"]);
    let offer=matched.next().ok_or("E_INCOMPLETE: exact active compatible source-owner vocal grant is unavailable")?;
    if matched.next().is_some(){return Err("E_CONFLICT: ambiguous exact vocal binding".into())}
    Ok(Selection{source:source.clone(),handle:super::super::action_forms::cooperation_handle(offer)})
}
pub(super) fn readback(selection:&Selection,payload:&Value,dependencies:&Value,wav:&Value,rate:usize,frames:usize)->Result<Value>{
    let (_,operation)=source_operation(&selection.source)?;
    let realization=&payload["realization"];let vocal=&realization["vocalState"];let performance=&payload["typedPerformance"];
    if realization["source"]!=selection.handle||realization["canonicalAuthorityChanged"]!=false||realization["receiverAdaptation"]!=false||
        vocal["mode"]!="articulatory-source-filter"||vocal["sampleRate"]!=rate||vocal["sampleCount"]!=frames||
        performance["sampleRate"]!=rate||performance["sampleCount"]!=frames||
        realization["signal"]["shape"][2]!=frames||!sha(wav)||
        dependencies.as_array().is_none_or(|rows|!rows.iter().any(|row|row["namespace"]==selection.source["namespace"]&&
            row["revision"]==selection.source["revision"]&&row["lease"]==selection.handle["lease"]&&row["leaseOperation"]=="invoke")){
        return Err("E_INTEGRITY: actual vocal articulatory callback and complete performance clock".into())
    }
    Ok(json!({"policy":POLICY,"source":selection.source,"operation":operation,"mode":"articulatory-source-filter",
        "sampleRate":rate,"frames":frames,"wavSha256":wav,"boundNativeInvocation":true,"sourceWaveformReplayed":false,
        "claimsIdentity":false,"claimsIntelligibility":false,"claimsIndependentQuality":false}))
}
#[cfg(test)]mod tests{
 use super::*;
 #[test]fn original_guard_binds_only_existing_callback_before_render()->Result<()>{
    let template:Value=serde_json::from_str(include_str!("bootstrap_voice_identity.json"))?;
    let mut program=template["window"].clone();bind(&mut program)?;verify_program(&program)?;
    let function=&program["functions"]["voice.character"];
    let rows=function["body"]["bindings"].as_array().unwrap();let at=rows.iter().position(|r|r["name"]=="ordinaryArticulationChecked").unwrap();
    assert_eq!(rows[at+1]["name"],"rendered");assert_eq!(rows[at]["value"]["then"]["condition"]["args"][1]["value"],"articulatory-source-filter");
    assert!(bind(&mut program).is_err());Ok(())
 }
 #[test]fn actual_bound_original_law_readback_rejects_waveform_and_clock_mismatch()->Result<()>{
    let source=json!({"profile":"K05","namespace":"authored-test","revision":"test"});let handle=json!({"lease":"original","namespace":"authored-test"});
    let selected=Selection{source,handle:handle.clone()};
    let mut payload=json!({"realization":{"source":handle,"canonicalAuthorityChanged":false,"receiverAdaptation":false,
        "vocalState":{"mode":"articulatory-source-filter","sampleRate":16000,"sampleCount":640},"signal":{"shape":[1,1,640]}},
        "typedPerformance":{"sampleRate":16000,"sampleCount":640}});
    let deps=json!([{"namespace":"authored-test","revision":"test","lease":"original","leaseOperation":"invoke"}]);
    let wav=json!("a".repeat(64));let r=readback(&selected,&payload,&deps,&wav,16000,640)?;
    assert_eq!(r["operation"],"artist.voice");assert!(!r["claimsIdentity"].as_bool().unwrap());
    let k01=Selection{source:json!({"profile":"K01","namespace":"authored-test","revision":"test"}),handle:selected.handle.clone()};
    assert_eq!(readback(&k01,&payload,&deps,&wav,16000,640)?["operation"],"character.voice");
    let invalid=Selection{source:json!({"profile":"K02","namespace":"authored-test","revision":"test"}),handle:selected.handle.clone()};
    assert!(readback(&invalid,&payload,&deps,&wav,16000,640).is_err());assert!(readback(&selected,&payload,&deps,&wav,16000,639).is_err());
    payload["realization"]["vocalState"]["mode"]=json!("waveform");assert!(readback(&selected,&payload,&deps,&wav,16000,640).is_err());Ok(())
 }
}
