//! Strict readback for the existing acquired voice.envelope waveform path.
//! Not speaker identification, consent, or an assessment of intelligibility.
use crate::Result;
use serde_json::{json,Value};

pub(super) const POLICY:&str="asterion.e06.vocal-condition-readback/1";
const IDENTITY:&[&str]=&["profile","namespace","revision","sha256","manifestChunk"];

fn find<'a>(rows:&'a [Value],name:&str)->Result<&'a Value>{
    let mut matching=rows.iter().filter(|row|row["name"]==name);
    let value=matching.next().and_then(|row|row.get("value")).ok_or("E_INCOMPLETE: signed vocal conditioning binding")?;
    if matching.next().is_some(){return Err("E_CONFLICT: repeated vocal conditioning binding".into());}
    Ok(value)
}
fn named(name:&str)->Value{json!({"op":"var","name":name})}
fn get(input:Value,path:&str)->Value{json!({"op":"get","value":input,"path":path})}
fn models()->Value{
    json!({"op":"get","value":{"op":"input","path":""},"path":"/visualKnowledge","default":{"op":"const","value":[]}})
}

fn constant(value:Value)->Value{json!({"op":"const","value":value})}
/// Exact optional learned own-wave refinements are part of the signed
/// production data flow. Verify both the active and disabled arms, and
/// remove only the two known wrappers in their fixed native order.
fn own_decoded_route(rows:&[Value],audio:&Value,rate:usize)->Result<bool>{
    let mut route=audio;
    let wrappers=[
        ("spectralRealization","voiceSpectralRealizationPolicy","voice.realize-learned-spectrum",crate::native_program::voice_spectral_realization::POLICY),
        ("pitchRealization","voicePitchRealizationPolicy","voice.realize-learned-pitch",crate::native_program::voice_pitch_realization::POLICY),
    ];
    let mut consumer=rows.iter().position(|v|v["name"]=="audio").ok_or("E_INCOMPLETE: actual vocal audio")?;
    for (name,port,operation,policy) in wrappers{
        if *route!=get(named(name),"/audio"){continue}
        let index=rows.iter().position(|v|v["name"]==name).ok_or("E_INCOMPLETE: acquired own-wave refinement")?;
        if index>=consumer{return Ok(false)}
        let actual=find(rows,name)?;
        let score=name=="pitchRealization"&&actual.pointer("/then/request/fields/policy/value")
            .is_some_and(|p|p==crate::native_program::voice_pitch_realization::SCORE_POLICY);
        let speech=if score{&actual["else"]}else{actual};
        let dry=speech.pointer("/else/fields/audio").ok_or("E_INCOMPATIBLE: exact own-wave disabled arm")?;
        let marker=json!({"op":"get","value":{"op":"input","path":""},"path":format!("/{port}"),"default":constant(Value::Null)});
        let correct=json!({"op":operation,"request":{"op":"record","fields":{
            "policy":constant(json!(policy)),"tensor":dry,"performance":named("performance"),"timeline":named("timeline"),"sampleRate":constant(json!(rate))
        }}});
        let default=json!({"op":"record","fields":{"audio":dry,"proof":constant(Value::Null)}});
        let expected=json!({"op":"if","condition":{"op":"compare","operator":"eq","args":[marker,constant(json!(policy))]},"then":correct,"else":default});
        let expected=if score{crate::native_program::voice_pitch_realization::score_wrapper(dry.clone(),rate as u64,expected)}else{expected};
        if *actual!=expected{
            // Exactly the new optional residual input is accepted; old signed
            // spectral wrappers remain unchanged and reopen normally.
            if name!="spectralRealization"{return Ok(false)}
            let mut residual=expected.clone();residual["then"]["request"]["fields"]["residualPolicy"]=json!({"op":"get","value":{"op":"input","path":""},"path":"/voiceSpectralResidualPolicy","default":constant(Value::Null)});
            if *actual!=residual{return Ok(false)}
        }
        consumer=index;route=dry;
    }
    Ok(*route==json!({"op":"call","name":"voice.crop","args":[named("wave"),get(named("timeline"),"/end")]}))
}
/// The consumed operator must lie on the acquired WAV dataflow. An unused
/// voice.envelope node or a copied provenance field is not accepted.
pub(super) fn program(program:&Value,rate:usize)->Result<(&str,&str)>{
    let body=&program["body"]["value"];
    let rows=body["bindings"].as_array().filter(|_|body["op"]=="let"&&program["body"]["op"]=="assert")
        .ok_or("E_INCOMPATIBLE: acquired Voice conditioning graph required")?;
    let audio=find(rows,"audio")?;
    let condition=models();
    let pcm=json!({"op":"record","fields":{"shape":get(named("audio"),"/shape"),
        "values":{"op":"map","value":get(named("audio"),"/values"),"itemName":"x",
            "body":{"op":"arithmetic","operator":"mul","args":[named("x"),named("gain")]}}}});
    let encoded=find(rows,"encoded")?;
    let encoder=&encoded["value"]["request"];
    let fields=&encoder["fields"];
    let exact_const=|key:&str|{
        let v=&fields[key];
        v.as_object().filter(|o|o.len()==2&&v["op"]=="const")
            .and_then(|_|v["value"].as_str()).ok_or("E_INCOMPATIBLE: exact owned Voice encoder")
    };
    let codec_namespace=exact_const("namespace")?;
    let codec_id=exact_const("operation")?;
    let gain=json!({"op":"arithmetic","operator":"div","args":[{"op":"const","value":1},
        {"op":"arithmetic","operator":"max","args":[{"op":"const","value":1},named("peak")]}]});
    let peak=json!({"op":"fold","value":get(named("audio"),"/values"),"initial":{"op":"const","value":0},
        "itemName":"x","body":{"op":"arithmetic","operator":"max","args":[named("acc"),
            {"op":"arithmetic","operator":"abs","args":[named("x")]}]}});
    let output=&body["body"];
    let result=&output["body"]["fields"];
    let artifacts=result["artifacts"]["items"].as_array().filter(|v|v.len()==1)
        .ok_or("E_INCOMPATIBLE: one exact native Voice waveform artifact required")?;
    let artifact=&artifacts[0]["fields"];
    let tails=output["bindings"].as_array().filter(|_|output["op"]=="let"&&output["body"]["op"]=="record")
        .ok_or("E_INCOMPATIBLE: acquired Voice result graph required")?;
    let roles=["audio","gain","pcm","encoded"];
    if audio["op"]!="voice.envelope"||audio["models"]!=condition||
        audio["rate"]!=json!({"op":"const","value":rate})||
        !own_decoded_route(rows,&audio["tensor"],rate)?||
        *find(rows,"pcm")?!=pcm||*find(rows,"gain")?!=gain||*find(rows,"peak")?!=peak||
        exact_const("revision")?!="self"||encoded["op"]!="get"||encoded["path"]!="/result"||
        encoded["value"]["op"]!="native.invoke"||encoder["op"]!="record"||
        encoder["fields"]["inputs"]!=json!({"op":"record","fields":{"media":named("pcm")}})||
        tails.iter().any(|row|roles.iter().any(|name|row["name"]==*name))||
        artifacts[0]["op"]!="record"||artifact["bytes"]!=get(named("encoded"),"/bytes")||
        artifact["sha256"]!=get(named("encoded"),"/sha256")||
        result["objects"]["items"][1]["fields"]["payload"]["fields"]["knowledge"]!=condition{
        return Err("E_INCOMPATIBLE: this Voice edition cannot prove that the selected envelope conditions its saved PCM".into());
    }
    Ok((codec_namespace,codec_id))
}

pub(super) fn codec(value:&Value,rate:usize)->Result<()>{
    if value["kind"]!="Object"||value["type"]!="owned:tensor-program"||
        value["payload"]!=json!({"schema":"asterion.codec/1","format":"wav","layout":"NCT","sampleDomain":"signed-unit",
            "sampleRate":rate,"bitDepth":24,"input":"media"}){
        return Err("E_INCOMPATIBLE: the selected Voice pipeline must use its exact owned WAV codec".into());
    }
    Ok(())
}

pub(super) fn selected<'a>(pin:&Value,knowledge:&'a Value)->Result<&'a Value>{
    let fields=pin.as_object().ok_or("E_TYPE: exact designated vocal source")?;
    let observed=knowledge.as_array().filter(|v|v.len()==1).ok_or("E_SCOPE: one admitted vocal envelope required")?;
    let row=&observed[0];let artist=pin["profile"]=="K05";
    if fields.len()!=6||(!artist&&pin["profile"]!="K01")||!pin["bytes"].as_u64().is_some_and(|n|n>0)||
        IDENTITY.iter().any(|name|!fields.get(*name).is_some_and(Value::is_string)||pin[*name]!=row[*name])||
        row["model"]["kind"]!="VocalEnvelope"||row["strength"].as_f64()!=Some(1.)||row["canonicalOutput"]!=false||
        !row["evidence"].as_array().is_some_and(|v|v.len()>=2&&(artist||v.len()<=32)&&v.iter().all(Value::is_string)){
        return Err("E_SCOPE: exact separately approved vocal envelope required".into());
    }
    if artist{
        let proof=&row["artistAcousticEvidence"];let evidence=row["evidence"].as_array().unwrap();
        let samples=proof["observations"].as_array().ok_or("E_INCOMPLETE: actual Artist acoustic source observations")?;
        let expected=evidence.iter().filter_map(Value::as_str).collect::<std::collections::BTreeSet<_>>();
        let accepted=samples.iter().filter_map(|s|s["sha256"].as_str()).collect::<std::collections::BTreeSet<_>>();
        let unique=|field:&str|samples.iter().filter_map(|s|s[field].as_str()).collect::<std::collections::BTreeSet<_>>().len()==samples.len();
        let source_digest=|v:&Value|v.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|x|x.is_ascii_digit()||matches!(x,b'a'..=b'f')));
        if proof["schema"]!="asterion.artist-vocal-envelope-evidence/1"||proof["exactOwnedSources"]!=true||
            proof["operativeVoiceIdentityClaimed"]!=false||row["attributedArtist"].as_str().is_none_or(str::is_empty)||
            proof["identityMechanism"].as_str().is_none_or(str::is_empty)||proof["availabilityObject"].as_str().is_none_or(str::is_empty)||
            proof["distinctDecodedSources"].as_u64()!=Some(samples.len()as u64)||
            proof["retainedSourceGroups"].as_u64().is_none_or(|n|n<samples.len()as u64)||
            samples.len()!=evidence.len()||accepted.len()!=evidence.len()||accepted!=expected||
            samples.iter().any(|s|["sha256","originalSha256","decodedWitness"].iter().any(|k|!source_digest(&s[*k])))||
            !unique("originalSha256")||!unique("decodedWitness")||!unique("sample"){
            return Err("E_EVIDENCE: actual Artist acoustic conditioning evidence required".into());
        }
    }
    Ok(row)
}

pub(super) fn receipt(pin:&Value,knowledge:&Value,actual:&Value)->Result<Value>{
    let row=selected(pin,knowledge)?;
    if actual!=knowledge{return Err("E_INTEGRITY: acquired Voice did not return the exact applied vocal evidence".into());}
    Ok(json!({"schema":POLICY,"source":pin,"evidence":row["evidence"],"canonicalIdentity":null}))
}

#[cfg(test)]
mod tests{
    use super::*;
    fn conditioned()->Value{
        let template:Value=serde_json::from_str(include_str!("bootstrap_voice.json")).unwrap();
        let mut window=template["window"].clone();
        let bindings=window["body"]["value"]["bindings"].as_array_mut().unwrap();
        let audio=bindings.iter_mut().find(|row|row["name"]=="audio").unwrap();
        audio["value"]=json!({"op":"voice.envelope","tensor":audio["value"],"models":models(),"rate":{"op":"const","value":16000}});
        window["body"]["value"]["body"]["body"]["fields"]["objects"]["items"][1]["fields"]["payload"]["fields"]["knowledge"]=models();
        window
    }
    #[test] fn only_the_consumed_voice_envelope_can_attest(){
        let exact=conditioned();
        assert_eq!(program(&exact,16000).unwrap(),("@owner","@wav"));
        let codec_record=json!({"kind":"Object","type":"owned:tensor-program","payload":{"schema":"asterion.codec/1",
            "format":"wav","layout":"NCT","sampleDomain":"signed-unit","sampleRate":16000,"bitDepth":24,"input":"media"}});
        codec(&codec_record,16000).unwrap();
        assert!(codec(&codec_record,48000).is_err());
        let mut relabel=codec_record.clone();relabel["payload"]["input"]=json!("other");
        assert!(codec(&relabel,16000).is_err());
        assert!(program(&exact,48000).is_err());
        let mut dormant=exact.clone();
        let rows=dormant["body"]["value"]["bindings"].as_array_mut().unwrap();
        let pcm=rows.iter_mut().find(|row|row["name"]=="pcm").unwrap();
        pcm["value"]["fields"]["values"]["value"]["value"]=named("wave");
        assert!(program(&dormant,16000).is_err());
        let mut relabel=exact.clone();
        relabel["body"]["value"]["body"]["bindings"].as_array_mut().unwrap().push(json!({"name":"encoded","value":{}}));
        assert!(program(&relabel,16000).is_err());
        let invalid:Value=serde_json::from_str(include_str!("bootstrap_voice.json")).unwrap();
        assert!(program(&invalid["window"],16000).is_err());
    }
    #[test] fn selected_knowledge_proves_actual_acquired_pitch_and_spectral_controller_chain()->Result<()>{
        let template:Value=serde_json::from_str(include_str!("bootstrap_voice.json"))?;
        let mut window=template["window"].clone();
        crate::native_program::voice_pitch_realization::bind(&mut window,16000)?;
        crate::native_program::voice_spectral_realization::bind(&mut window,16000)?;
        let bindings=window["body"]["value"]["bindings"].as_array_mut().unwrap();
        let audio=bindings.iter_mut().find(|row|row["name"]=="audio").unwrap();
        audio["value"]=json!({"op":"voice.envelope","tensor":audio["value"],"models":models(),"rate":{"op":"const","value":16000}});
        window["body"]["value"]["body"]["body"]["fields"]["objects"]["items"][1]["fields"]["payload"]["fields"]["knowledge"]=models();
        assert_eq!(program(&window,16000)?,("@owner","@wav"));
        let mut forged=window.clone();let rows=forged["body"]["value"]["bindings"].as_array_mut().unwrap();
        rows.iter_mut().find(|v|v["name"]=="pitchRealization").unwrap()["value"]["then"]["request"]["fields"]["tensor"]=named("replacement");
        assert!(program(&forged,16000).is_err());
        Ok(())
    }
    #[test] fn exact_artist_envelope_is_consumed_without_claiming_artist_identity(){
        let pin=json!({"profile":"K05","bytes":5,"namespace":"artist","revision":"r","sha256":"p","manifestChunk":"m"});
        let mut row=pin.clone();row["model"]=json!({"kind":"VocalEnvelope"});row["strength"]=json!(1.);
        row["canonicalOutput"]=json!(false);row["attributedArtist"]=json!("owner-authorized-artist");
        row["evidence"]=json!(["a".repeat(64),"b".repeat(64)]);
        let bare=json!([row.clone()]);assert!(selected(&pin,&bare).is_err());
        row["artistAcousticEvidence"]=json!({"schema":"asterion.artist-vocal-envelope-evidence/1",
            "identityMechanism":"artist.voice","availabilityObject":"status","retainedSourceGroups":2,"distinctDecodedSources":2,
            "exactOwnedSources":true,"operativeVoiceIdentityClaimed":false,
            "observations":[{"sample":"1","sha256":"a".repeat(64),"originalSha256":"c".repeat(64),"decodedWitness":"e".repeat(64)},
                {"sample":"2","sha256":"b".repeat(64),"originalSha256":"d".repeat(64),"decodedWitness":"f".repeat(64)}]});
        let valid=json!([row.clone()]);assert_eq!(receipt(&pin,&valid,&valid).unwrap()["canonicalIdentity"],Value::Null);
        let mut invalid=valid.clone();invalid[0]["artistAcousticEvidence"]["observations"][1]["decodedWitness"]=json!("e".repeat(64));
        assert!(selected(&pin,&invalid).is_err());
        invalid=valid.clone();invalid[0]["artistAcousticEvidence"]["operativeVoiceIdentityClaimed"]=json!(true);
        assert!(selected(&pin,&invalid).is_err());
    }
    #[test] fn exact_evidence_must_also_read_back_from_the_producer(){
        let source=json!({"profile":"K01","bytes":1024,"namespace":"n","revision":"r","sha256":"a","manifestChunk":"m"});
        let mut one=source.clone();
        one["model"]=json!({"kind":"VocalEnvelope"});one["strength"]=json!(1.);
        one["canonicalOutput"]=json!(false);one["evidence"]=json!(["original-one","original-two"]);
        let input=json!([one]);
        assert_eq!(receipt(&source,&input,&input).unwrap()["source"],source);
        assert!(receipt(&source,&input,&json!([])).is_err());
        let mut other=input.clone();other[0]["sha256"]=json!("another");
        assert!(receipt(&source,&other,&other).is_err());
    }
}
