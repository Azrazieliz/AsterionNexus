//! Private synthetic supervision only, no speaker or identity qualification.
use super::super::voice;
use super::*;
use std::sync::atomic::AtomicBool;

fn observe(role: &str, context: Value, target: Value) -> Result<(Value, Value)> {
    let raw = serde_json::to_string(
        &json!({"captured_context":context,"component":role,"value":target}),
    )?;
    let digest = format!("{:x}", Sha256::digest(raw.as_bytes()));
    let mut request = json!({"profile":"E06","proposal":{
        "architecture":{"source":{"purpose":"initial-owned-acquisition",
        "voiceProfile":{"extent":[24],"phone_capacity":3,"token_capacity":512,"context_capacity":1024},
        "ownedArchitecture":{"vocabulary":264,"sample_rate":8000},
        "ownedAssets":{"tokenizer":{"merges":[]},"phone_inventory":[{"id":1,"language":"fr"}],
        "initialVoice":{"observations":{}}}}},
        "acquisition":{"maximum_sample_bytes":16384,"stages":[{"entry":role,"corpus":role}]}}});
    request["proposal"]["architecture"]["source"]["ownedAssets"]["initialVoice"]["observations"]
        [&digest] = json!(raw);
    let literal = |v: &Value| -> Result<Vec<i32>> {
        Ok(serde_json::to_vec(v)?
            .into_iter()
            .map(|x| i32::from(x) + 8)
            .collect())
    };
    let mut brief = vec![1];
    brief.extend(literal(&context)?);
    brief.push(2);
    brief.resize(1024, 0);
    let mut labels = literal(&target)?;
    let mut tokens = vec![1];
    tokens.extend(&labels);
    tokens.resize(512, 0);
    labels.push(2);
    labels.resize(512, -100);
    let field = |row: Vec<i32>| json!({"shape":[1,row.len()],"dtype":"int32","values":row});
    let page = json!({"stage":"stage-0","evidence":[digest],"fields":{
        "brief_tokens":field(brief),"tokens":field(tokens),"targets":field(labels)}});
    Ok((request, page))
}

fn check(req: &Value, page: &Value, ok: bool) -> Result<()> {
    let stop = AtomicBool::new(false);
    let mut b = Budget::new(operative::Limits::default(), &stop);
    let role = operative::field(&req["proposal"]["acquisition"]["stages"][0], "corpus")?;
    let fit = voice::project(req, role, &mut page.clone(), &mut b);
    assert_eq!(fit.is_ok(), ok, "fit {role}: {fit:?}");
    let reopen = voice::verify(req, page, &serde_json::to_vec(page)?, &mut b);
    assert_eq!(reopen.is_ok(), ok, "reopen {role}: {reopen:?}");
    Ok(())
}

fn pronunciation() -> Value {
    json!({"language":"fr","units":[
        {"phone":1,"boundary":"word","stress":0.5,"start":0,"end":1},
        {"phone":1,"boundary":"word","stress":0.25,"start":2,"end":3}
    ]})
}
fn score() -> Value {
    let note = |id: &str, start: i32, left: i32| {
        json!({"id":id,"start":{"numerator":start,"denominator":8000},
        "duration":{"numerator":12,"denominator":8000},"frequency_hz":220,
        "text_start":left,"text_end":left+1,"register":"r1","effort":0.75,"dynamics":0.5})
    };
    json!({"kind":"singing","notes":[note("a",0,0),note("b",12,2)]})
}

#[test]
fn literal_exact_bytes_inventory_and_unicode_support() -> Result<()> {
    let ctx = json!({"transcript":"é é","instruction":"","sourceScore":null});
    let (q, page) = observe("phonology", ctx.clone(), pronunciation())?;
    check(&q, &page, true)?;
    let mut changed = page.clone();
    // A space is semantically no change to JSON, but it changes the
    // enrolled literal token sequence and must not enter the optimizer.
    let tokens = changed["fields"]["brief_tokens"]["values"]
        .as_array_mut()
        .unwrap();
    tokens.insert(2, json!(8 + 32));
    tokens.pop();
    check(&q, &changed, false)?;
    for (field, new) in [
        ("phone", json!(2)),
        ("end", json!(2)),
        ("boundary", json!("invented")),
        ("stress", json!(1.125)),
    ] {
        let mut p = pronunciation();
        p["units"][1][field] = new;
        let (req, row) = observe("phonology", ctx.clone(), p)?;
        check(&req, &row, false)?;
    }
    let mut french = ctx;
    french["locale"] = json!("foreign");
    let (req, row) = observe("phonology", french, pronunciation())?;
    check(&req, &row, false)
}

#[test]
fn singing_samples_pitch_and_text_clock() -> Result<()> {
    let ctx = json!({"transcript":"é é","instruction":"","pronunciation":pronunciation()});
    let (q, page) = observe("singing-score", ctx.clone(), score())?;
    check(&q, &page, true)?;
    for (pointer, value) in [
        ("/notes/1/start/numerator", json!(11)),
        ("/notes/0/start/denominator", json!(0)),
        ("/notes/1/duration/numerator", json!(13)),
        ("/notes/0/duration/denominator", json!(7999)),
        ("/notes/0/id", json!("b")),
        ("/notes/0/frequency_hz", json!(4000)),
        ("/notes/1/text_end", json!(4)),
    ] {
        let mut s = score();
        *s.pointer_mut(pointer).unwrap() = value;
        let (req, row) = observe("singing-score", ctx.clone(), s)?;
        check(&req, &row, false)?;
    }
    Ok(())
}

#[test]
fn alignment_requires_complete_ordered_grounding() -> Result<()> {
    let ctx = json!({"transcript":"é é","score":score(),"pronunciation":pronunciation()});
    let first = json!({"phone_index":0,"note_id":"a","weight":1});
    let last = json!({"phone_index":1,"note_id":"b","weight":0.5});
    for (segments, ok) in [
        (json!([first, last]), true),
        (json!([last]), false),
        (json!([first]), false),
        (json!([last, first]), false),
        (
            json!([first,{"phone_index":0,"note_id":"b","weight":1},last]),
            false,
        ),
        (
            json!([first,{"phone_index":1,"note_id":"b","weight":0}]),
            false,
        ),
    ] {
        let (req, page) = observe(
            "singing-alignment",
            ctx.clone(),
            json!({"segments":segments}),
        )?;
        check(&req, &page, ok)?;
    }
    Ok(())
}

#[test]
fn independent_label_and_fresh_paired_content() -> Result<()> {
    let target = json!({"observed":{"f0":220}});
    for (capture, ok) in [
        (json!({"transcript":"a"}), true),
        (json!({"nested":[{"result":target}]}), false),
    ] {
        let (q, mut page) = observe("vocal-identity-construction", capture, target.clone())?;
        check(&q, &page, ok)?;
        page["fields"]["targets"]["values"][0] = json!(9);
        check(&q, &page, false)?;
        page["evidence"][0] = json!("0".repeat(64));
        check(&q, &page, false)?;
    }
    Ok(())
}

#[test]
fn detached_controls_keep_masks_and_recording_binding() -> Result<()> {
    let wave = "a".repeat(64);
    let role = "performance";
    let mut req = json!({"profile":"E06","proposal":{
        "architecture":{"source":{"purpose":"initial-owned-acquisition",
        "voiceProfile":{"extent":[24],"phone_capacity":2},
        "ownedArchitecture":{"context_width":2,"region_classes":3},
        "ownedAssets":{"tokenizer":{"merges":[]},"phone_inventory":[{"id":1}],
        "acoustic_hop_samples":1,"initialVoice":{"observations":{}}}},
        "programs":{"performance":{"inputs":{"phones":{"shape":[1,2]},"brief_tokens":{"shape":[1,3]}}}}},
        "acquisition":{"maximum_sample_bytes":4096,"stages":[
            {"entry":role,"corpus":role,"objectives":[{"output":"hz","validity":"voiced"}]},{"entry":"waveform-codec","corpus":"waveform-codec"}]}},
        "samples":[{"stage":"stage-1","evidence":[wave]}]});
    let measured = json!({"phones":[1,0],"brief_tokens":[1,105,2],"acoustic":[0.2,0.1,0,0],
        "acoustic_valid":[1,1,0,0],"log_duration":[0.7,0],"phone_valid":[1,0],"log_hz":[5,0],
        "voiced":[1,0],"effort":[0.5,0],"register":[2,-100],"observed_log_note_ratio":[0.01,0],"note_valid":[1,0]});
    for (field, at, value, accept) in [
        ("acoustic_valid", 0, 1, true),
        ("note_valid", 1, 1, false),
        ("phone_valid", 1, 1, false),
        ("acoustic_valid", 2, 1, false),
        ("register", 1, 0, false),
        ("register", 0, 3, false),
        ("voiced", 0, 0, false),
        ("effort", 0, -1, false),
    ] {
        let mut observations = measured.clone();
        observations[field][at] = json!(value);
        let raw = serde_json::to_string(
            &json!({"schema":"asterion.voice-controls/1","component":role,
            "waveSha256":wave,"observations":observations}),
        )?;
        let digest = format!("{:x}", Sha256::digest(raw.as_bytes()));
        req["proposal"]["architecture"]["source"]["ownedAssets"]["initialVoice"]["observations"]
            [&digest] = json!(raw);
        let mut row = json!({"stage":"stage-0","evidence":[digest],"fields":{}});
        for (k, v) in observations.as_object().unwrap() {
            let shape = match k.as_str() {
                "brief_tokens" => json!([1, 3]),
                "acoustic_valid" | "acoustic" => json!([1, 2, 2]),
                _ => json!([1, 2]),
            };
            let dtype = match k.as_str() {
                "brief_tokens" | "phones" | "register" => "int32",
                _ => "f32le",
            };
            row["fields"][k] = json!({"shape":shape,"dtype":dtype,"values":v});
        }
        check(&req, &row, accept)?;
        if accept {
            let mut swapped = req.clone();
            swapped["samples"][0]["evidence"][0] = json!("b".repeat(64));
            check(&swapped, &row, false)?;
            row["fields"]["log_hz"]["values"][0] = json!(6);
            check(&req, &row, false)?;
        }
    }
    Ok(())
}

#[test]
fn compact_voice_supervision_cannot_supply_latent_or_pitch_targets() -> Result<()> {
    let wave="a".repeat(64);let ids=json!([1,0]);let brief=json!([1,105,2]);
    for (role,schema,obs,objective) in [
        ("performance","asterion.voice-performance-source/1",json!({"phones":ids,"brief_tokens":brief,"start":[0,0],"end":[24,0],"voiced":[1,0],"effort":[0.5,0],"register":[2,-100],"note_hz":[200,0]}),json!([{"output":"hz","validity":"pitch_valid"}])),
        ("waveform-flow","asterion.voice-flow-source/1",json!({"phones":ids,"brief_tokens":brief,"start":[0,0],"end":[24,0],"identity":[0.2,0.1,0,0]}),json!([]))]{
        let mut req=json!({"profile":"E06","proposal":{"architecture":{"source":{"purpose":"initial-owned-acquisition",
            "voiceProfile":{"id":"nexus.voice.library48k.v2","extent":[24],"phone_capacity":2},"ownedArchitecture":{"context_width":2,"region_classes":3,"sample_rate":48000},
            "ownedAssets":{"tokenizer":{"merges":[]},"phone_inventory":[{"id":1}],"acoustic_hop_samples":1,"initialVoice":{"observations":{}}}},
            "programs":{}},"acquisition":{"maximum_sample_bytes":4096,"stages":[{"entry":role,"corpus":role,"objectives":objective},{"entry":"waveform-codec","corpus":"waveform-codec"}]}},
            "samples":[{"stage":"stage-1","evidence":[wave]}]});
        let mut graph=json!({"inputs":{"phones":{"shape":[1,2]},"brief_tokens":{"shape":[1,3]}}});
        if role=="waveform-flow"{for (k,shape) in [("start",json!([1,2])),("end",json!([1,2])),("identity",json!([1,2,2])),("source",json!([1,1,12])),("state",json!([1,1,12])),("time",json!([1]))]{graph["inputs"][k]=json!({"shape":shape});}}
        req["proposal"]["architecture"]["programs"][role]=graph;
        let raw=serde_json::to_string(&json!({"schema":schema,"component":role,"waveSha256":wave,"observations":obs}))?;
        let digest=format!("{:x}",Sha256::digest(raw.as_bytes()));
        req["proposal"]["architecture"]["source"]["ownedAssets"]["initialVoice"]["observations"][&digest]=json!(raw);
        let mut page=json!({"stage":"stage-0","evidence":[digest],"fields":{}});
        for (k,v) in obs.as_object().unwrap(){let shape=match k.as_str(){"brief_tokens"=>json!([1,3]),"identity"=>json!([1,2,2]),_=>json!([1,2])};
            page["fields"][k]=json!({"shape":shape,"dtype":if matches!(k.as_str(),"brief_tokens"|"phones"|"register"){"int32"}else{"f32le"},"values":v});}
        check(&req,&page,true)?;
        page["fields"]["target_velocity"]=json!({"shape":[1,1,12],"dtype":"f32le","values":vec![0.0;12]});
        check(&req,&page,false)?;
    }
    Ok(())
}
