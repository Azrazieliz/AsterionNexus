//! Reverse the Voice Join compiler on *acquired* edges. No stored target,
//! transcript, training mask or role label becomes an inference tensor.
use super::super::finish::{at, edge, extract, key};
use super::*;

type Heads = BTreeMap<&'static str, Value>;

fn nodes(g: &Value) -> Result<&[Value]> {
    g["nodes"]
        .as_array()
        .filter(|v| !v.is_empty())
        .map(Vec::as_slice)
        .ok_or_else(|| "E_MODEL: Voice graph nodes".into())
}

fn brief(h: &mut Heads, g: &Value, root: &str, b: &mut Budget<'_>) -> Result<usize> {
    let n = nodes(g)?;
    let cut = at(n, "embedding", &format!("parameter/{root}.tokens.weight"))?;
    let before = cut.checked_sub(3).ok_or("E_MODEL: short voice brief")?;
    if n[before + 1]["op"] != "not_equal"
        || n[before + 1]["inputs"] != json!(["brief_tokens"])
        || n[before + 1]["attrs"]["scalar"] != 0
        || n[before + 2]["op"] != "reshape"
        || n[before + 2]["inputs"] != json!([edge(before + 1)])
    {
        return Err("E_MODEL: Voice brief lost its actual padding support".into());
    }
    extract(
        h,
        g,
        "context",
        "intent",
        0,
        before + 1,
        &[("tokens", "brief_tokens")],
        &[("context", &edge(before))],
        b,
    )?;
    Ok(cut)
}

// A source-free trajectory omits the learned source projection and addition,
// including its bias. Injecting fabricated zeros into this affine branch is
// not the same operation. Keep its independent, source-conditioned sibling.
fn standalone(src: &Value) -> Result<Value> {
    let n = nodes(src)?;
    if n.len() < 4
        || n[0]["op"] != "conv"
        || key(&n[0], 0)? != "state"
        || n[1]["op"] != "conv"
        || n[1]["inputs"]
            != json!([
                "source",
                "parameter/waveform.source.weight",
                "parameter/waveform.source.bias"
            ])
        || n[2]["op"] != "add"
        || n[2]["inputs"] != json!([edge(0), edge(1)])
        || n[3]["inputs"] != json!([edge(2)])
    {
        return Err("E_MODEL: unexpected vocal source projection".into());
    }
    let mut out = src.clone();
    let map = |wire: &str| -> Result<Value> {
        if !wire.starts_with("value/") {
            return Ok(json!(wire));
        }
        let i = super::super::finish::producer(n, wire)?;
        Ok(json!(edge(i.checked_sub(2).ok_or(
            "E_MODEL: source projection has another consumer"
        )?)))
    };
    let mut body = vec![n[0].clone()];
    for node in &n[3..] {
        let mut v = node.clone();
        v["id"] = json!(edge(body.len()));
        for e in v["inputs"]
            .as_array_mut()
            .ok_or("E_MODEL: Voice velocity inputs")?
        {
            *e = map(e.as_str().ok_or("E_MODEL: Voice velocity edge")?)?;
        }
        body.push(v);
    }
    out["nodes"] = Value::Array(body);
    out["outputs"]["velocity"] = map(nonempty(&src["outputs"], "velocity")?)?;
    out["inputs"]
        .as_object_mut()
        .ok_or("E_MODEL: source port")?
        .remove("source");
    let table = out["parameters"]
        .as_object_mut()
        .ok_or("E_MODEL: source branch")?;
    for k in [
        "parameter/waveform.source.weight",
        "parameter/waveform.source.bias",
    ] {
        table
            .remove(k)
            .ok_or("E_MODEL: missing source projection")?;
    }
    Ok(out)
}

/// Compact recorded-source acquisition constructs this branch's source tensor
/// as exact zeros, but its learned affine bias remains part of every velocity
/// evaluation. A true zero-source producer must retain that bias. Broadcasting
/// the verified per-channel row is algebraically identical to convolution on
/// zeros and avoids loading the unused learned kernel on every flow stage.
/// Legacy explicitly source-free curricula keep the earlier branch omission.
pub(super) fn compact_zero_source(src:&Value)->Result<Value>{
    let n=nodes(src)?;
    if n.len()<4||n[0]["op"]!="conv"||key(&n[0],0)?!="state"||n[1]["op"]!="conv"||
        n[1]["inputs"]!=json!(["source","parameter/waveform.source.weight","parameter/waveform.source.bias"])||
        n[1]["attrs"]!=json!({"padding":[0],"stride":[1]})||n[2]["op"]!="add"||
        n[2]["inputs"]!=json!([edge(0),edge(1)])||n[0]["shape"]!=n[1]["shape"]||
        n[2]["shape"]!=n[1]["shape"]||src["inputs"]["source"]["shape"]!=src["inputs"]["state"]["shape"]{
        return Err("E_MODEL: compact Voice zero-source affine topology".into());
    }
    let shape=n[1]["shape"].as_array().filter(|a|a.len()==3&&a.iter().all(|v|v.as_u64().is_some_and(|n|n>0)))
        .ok_or("E_MODEL: compact Voice affine output shape")?;
    let channels=shape[1].as_u64().unwrap();
    let input=&src["inputs"]["source"]["shape"];
    if shape[0]!=input[0]||shape[2]!=input[2]||
        src["parameters"]["parameter/waveform.source.weight"]["shape"]!=json!([channels,input[1],1])||
        src["parameters"]["parameter/waveform.source.bias"]["shape"]!=json!([channels]){
        return Err("E_MODEL: compact Voice zero-source projection must be pointwise".into());
    }
    // The source is not an inference port. Prove neither it nor its omitted
    // kernel has any other consumer; reject a topology where it does.
    if n.iter().enumerate().any(|(i,node)|i!=1&&node["inputs"].as_array().is_some_and(|a|
        a.iter().any(|arg|arg=="source"||arg=="parameter/waveform.source.weight"))){
        return Err("E_MODEL: compact Voice source projection has another consumer".into());
    }
    let mut out=src.clone();
    out["nodes"][1]=json!({"id":edge(1),"op":"reshape","inputs":["parameter/waveform.source.bias"],
        "attrs":{"shape":[1,channels,1]},"shape":[1,channels,1]});
    out["inputs"].as_object_mut().ok_or("E_MODEL: compact Voice input table")?.remove("source");
    out["parameters"].as_object_mut().ok_or("E_MODEL: compact Voice parameter table")?.remove("parameter/waveform.source.weight");
    Ok(out)
}

// The score controls note frames and pitch center. Preserve the observed
// log-ratio head (trained separately from the free-speech pitch estimate).
// Rebuild only the same unweighted port wiring as portable.voice.performance.
fn scored(plain: &Value, training: &Value, p: u64) -> Result<Value> {
    let src = nodes(plain)?;
    let pos = at(src, "linear", "parameter/duration.weight")?;
    if src.len() != pos + 17
        || src[pos + 3]["inputs"][1] != "parameter/pitch.weight"
        || src[pos + 7]["attrs"]["start"] != json!([0, 0, 1])
    {
        return Err("E_MODEL: Voice performance variant".into());
    }
    let teach = nodes(training)?;
    let delta = at(teach, "linear", "parameter/note_pitch_delta.weight")?;
    let tail = teach
        .get(delta..delta + 4)
        .ok_or("E_MODEL: missing sung pitch supervision")?;
    if key(&tail[0], 0)? != key(&teach[at(teach, "linear", "parameter/pitch.weight")?], 0)?
        || tail[1]["op"] != "tanh"
        || tail[1]["inputs"] != json!([edge(delta)])
        || tail[2]["op"] != "mul"
        || tail[2]["inputs"] != json!([edge(delta + 1)])
        || tail[2]["attrs"]["scalar"].as_f64() != Some(std::f64::consts::LN_2 / 12.)
        || tail[3]["op"] != "reshape"
        || tail[3]["inputs"] != json!([edge(delta + 2)])
        || training["outputs"]["note_delta"] != edge(delta + 3)
    {
        return Err("E_MODEL: incorrect sung pitch residual path".into());
    }
    let mut out = plain.clone();
    for k in ["note_hz", "note_frames"] {
        out["inputs"][k] = json!({"dtype":"f32le","shape":[1,p]});
    }
    let params = out["parameters"]
        .as_object_mut()
        .ok_or("E_MODEL: performance slots")?;
    for k in ["weight", "bias"] {
        params
            .remove(&format!("parameter/duration.{k}"))
            .ok_or("E_MODEL: duration slot")?;
        let key = format!("parameter/note_pitch_delta.{k}");
        let d = &training["parameters"][&key];
        if d["owned_name"] != key.trim_start_matches("parameter/") {
            return Err("E_MODEL: unbound note residual".into());
        }
        params.insert(key, d.clone());
    }
    let mut body = src[..pos].to_vec();
    let new = |op: &str, inputs: Value, attrs: Value| json!({"op":op,"inputs":inputs,"shape":[1,p,1],"attrs":attrs});
    let mut next = |mut row: Value| {
        let id = edge(body.len());
        row["id"] = json!(id);
        body.push(row);
        id
    };
    let frames = next(new(
        "reshape",
        json!(["note_frames"]),
        json!({"shape":[1,p,1]}),
    ));
    let pitch = next(src[pos + 3].clone());
    let mut diff = tail[0].clone();
    diff["inputs"][0] = src[pos + 3]["inputs"][0].clone();
    let diff = next(diff);
    let scaled = next(new("tanh", json!([diff]), json!({})));
    let scaled = next(new("mul", json!([scaled]), tail[2]["attrs"].clone()));
    let ratio = next(new("exp", json!([scaled]), json!({})));
    let note = next(new("reshape", json!(["note_hz"]), json!({"shape":[1,p,1]})));
    let hz = next(new("mul", json!([note, ratio]), json!({})));
    let mut aliases = BTreeMap::from([
        (edge(pos + 2), frames),
        (edge(pos + 3), pitch),
        (edge(pos + 6), hz),
    ]);
    for row in &src[pos + 7..] {
        let mut v = row.clone();
        for arg in v["inputs"]
            .as_array_mut()
            .ok_or("E_MODEL: singing inputs")?
        {
            if let Some(new) = aliases.get(arg.as_str().ok_or("E_MODEL: sung edge")?) {
                *arg = json!(new);
            }
        }
        aliases.insert(nonempty(row, "id")?.to_owned(), next(v));
    }
    out["nodes"] = Value::Array(body);
    for o in out["outputs"]
        .as_object_mut()
        .ok_or("E_MODEL: singing outputs")?
        .values_mut()
    {
        *o = json!(aliases
            .get(o.as_str().ok_or("E_MODEL: sung output")?)
            .ok_or("E_MODEL: sung alias")?);
    }
    Ok(out)
}

pub(super) fn recover(arch: &Value, b: &mut Budget<'_>) -> Result<Heads> {
    let s = &arch["source"]["ownedArchitecture"];
    let profile = &arch["source"]["voiceProfile"];
    let p = dimension(&profile["phone_capacity"])?;
    let t = dimension(&profile["token_capacity"])?;
    let count = dimension(&profile["context_capacity"])?;
    let frames = dimension(&profile["extent"][0])?;
    let width = dimension(&s["context_width"])?;
    let levels = s["codec_widths"]
        .as_array()
        .filter(|a| (1..=16).contains(&a.len()))
        .ok_or("E_MODEL: Voice codec hierarchy")?
        .len();
    let latent = json!([1, s["latent_channels"], frames.div_ceil(1u64 << levels)]);
    let media = json!([1, s["input_channels"], frames]);
    let feats = frames.div_ceil(1u64 << (levels * 2));
    let g = &arch["programs"];
    let mut h = Heads::new();
    for (name, root) in [
        ("phonology", "frontend"),
        ("singing-score", "voice_score"),
        ("singing-alignment", "singing_alignment"),
        ("vocal-identity-construction", "identity_structure"),
    ] {
        let graph = &g[name];
        let cut = brief(&mut h, graph, root, b)?;
        extract(
            &mut h,
            graph,
            name,
            "sequence",
            cut,
            nodes(graph)?.len(),
            &[
                ("tokens", "tokens"),
                ("native", &edge(cut - 3)),
                ("native_mask", &edge(cut - 1)),
            ],
            &[("logits", nonempty(&graph["outputs"], "logits")?)],
            b,
        )?;
        if h[name]["inputs"]["native"]["shape"] != json!([1, count, width])
            || h[name]["inputs"]["native_mask"]["shape"] != json!([1, 1, 1, count])
            || h[name]["inputs"]["tokens"]["shape"] != json!([1, t])
        {
            return Err("E_MODEL: Voice lexical specialization".into());
        }
    }
    let speech = &g["speech-transcription"];
    let enc = at(
        nodes(speech)?,
        "linear",
        "parameter/transcription_context.weight",
    )? + 1;
    extract(
        &mut h,
        speech,
        "speech-context",
        "voice.transcription.context",
        0,
        enc,
        &[("media", "media")],
        &[("context", &edge(enc - 1))],
        b,
    )?;
    extract(
        &mut h,
        speech,
        "speech-transcription",
        "sequence",
        enc,
        nodes(speech)?.len(),
        &[
            ("tokens", "tokens"),
            ("native", &edge(enc - 1)),
            ("native_mask", "speech_mask"),
        ],
        &[("logits", nonempty(&speech["outputs"], "logits")?)],
        b,
    )?;
    let align = &g["acoustic-alignment"];
    extract(
        &mut h,
        align,
        "acoustic-alignment",
        "voice.alignment",
        0,
        nodes(align)?.len(),
        &[("media", "media")],
        &[("logits", nonempty(&align["outputs"], "logits")?)],
        b,
    )?;
    let codec = &g["waveform-codec"];
    let dec = at(
        nodes(codec)?,
        "conv",
        "parameter/waveform.codec.decoder.0.weight",
    )?;
    let encoded = key(&nodes(codec)?[dec], 0)?;
    extract(
        &mut h,
        codec,
        "source-encode",
        "codec.encode",
        0,
        dec,
        &[("media", "media")],
        &[("latent", encoded)],
        b,
    )?;
    extract(
        &mut h,
        codec,
        "decode",
        "codec.decode",
        dec,
        nodes(codec)?.len(),
        &[("latent", encoded)],
        &[("media", nonempty(&codec["outputs"], "reconstruction")?)],
        b,
    )?;
    let f = &g["waveform-flow"];
    let n = nodes(f)?;
    let start = brief(&mut h, f, "linguistic", b)?;
    let train = &g["performance"];
    let start_train = brief(&mut h, train, "linguistic", b)?;
    let perf_end = at(n, "linear", "parameter/register.weight")? + 1;
    let ctx = perf_end + 2;
    let flow = at(n, "conv", "parameter/waveform.input.weight")?;
    let learned = at(n, "linear", "parameter/duration.weight")?;
    let trained = at(nodes(train)?, "linear", "parameter/pitch.weight")?;
    if n.get(start..learned).is_none_or(|rows| {
        Some(rows) != nodes(train).ok().and_then(|v| v.get(start_train..trained))
    }) || perf_end != learned + 17
        || flow <= ctx + 2
        || flow >= n.len()
        || n[perf_end]["op"] != "not_equal"
        || n[perf_end]["inputs"] != json!(["phones"])
        || n[perf_end]["attrs"]["scalar"] != 0
        || n[perf_end + 1]["op"] != "reshape"
        || n[perf_end + 1]["inputs"] != json!([edge(perf_end)])
        || n[flow - 2]["op"] != "concat"
        || n[flow - 1]["op"] != "concat"
    {
        return Err("E_MODEL: wrong Voice linguistic, timeline or attention path".into());
    }
    let brief_ports = [
        ("native", edge(start - 3)),
        ("native_mask", edge(start - 1)),
    ];
    let outputs = [
        ("duration", edge(learned + 9)),
        ("hz", edge(learned + 10)),
        ("voiced", edge(learned + 11)),
        ("acoustic", edge(learned + 12)),
        ("effort", edge(learned + 15)),
        ("register_logits", edge(learned + 16)),
    ];
    let as_ports = |row: &(&'static str, String)| (row.0, row.1.clone());
    let mut perf_inputs = brief_ports.iter().map(as_ports).collect::<Vec<_>>();
    perf_inputs.push(("tokens", "phones".to_owned()));
    fn pairs<'a>(rows: &'a [(&str, String)]) -> Vec<(&'a str, &'a str)> {
        rows.iter().map(|(k, v)| (*k, v.as_str())).collect()
    }
    extract(
        &mut h,
        f,
        "performance",
        "voice.performance",
        start,
        perf_end,
        &pairs(&perf_inputs),
        &pairs(&outputs),
        b,
    )?;
    h.insert("singing-performance", scored(&h["performance"], train, p)?);
    let mut ports = brief_ports.to_vec();
    ports.extend(outputs);
    ports.extend([
        ("identity", "identity".to_owned()),
        ("start", "start".to_owned()),
        ("end", "end".to_owned()),
        ("phone_mask", edge(ctx - 1)),
    ]);
    extract(
        &mut h,
        f,
        "performance-context",
        "voice.context",
        ctx,
        flow,
        &pairs(&ports),
        &[("context", &edge(flow - 2)), ("mask", &edge(flow - 1))],
        b,
    )?;
    extract(
        &mut h,
        f,
        "flow-source",
        "media.velocity",
        flow,
        n.len(),
        &[
            ("state", "state"),
            ("time", "time"),
            ("source", "source"),
            ("native", &edge(flow - 2)),
            ("native_mask", &edge(flow - 1)),
        ],
        &[("velocity", nonempty(&f["outputs"], "velocity")?)],
        b,
    )?;
    h.insert("flow", standalone(&h["flow-source"])?);
    let shape = |head: &str, port: &str| &h[head]["inputs"][port]["shape"];
    if h.len() != 15
        || *shape("context", "tokens") != json!([1, count])
        || ["source-encode", "speech-context", "acoustic-alignment"]
            .iter()
            .any(|m| *shape(m, "media") != media)
        || *shape("speech-transcription", "native") != json!([1, feats, width])
        || *shape("speech-transcription", "native_mask") != json!([1, 1, 1, feats])
        || *shape("speech-transcription", "tokens") != json!([1, t])
        || *shape("performance", "tokens") != json!([1, p])
        || *shape("performance-context", "acoustic") != json!([1, p, width])
        || *shape("performance-context", "identity") != json!([1, p, width])
        || *shape("performance-context", "phone_mask") != json!([1, 1, 1, p])
        || *shape("flow", "native") != json!([1, count + p, width])
        || *shape("flow", "native_mask") != json!([1, 1, 1, count + p])
        || *shape("flow", "state") != latent
        || *shape("flow", "time") != json!([1])
        || *shape("flow-source", "source") != latent
        || *shape("decode", "latent") != latent
    {
        return Err("E_MODEL: acquired Voice heads do not match the owned specialization".into());
    }
    Ok(h)
}

#[cfg(test)]
mod exact_nexus_voice_topology_tests{
    use super::*;
    #[test]
    fn zero_source_affine_matches_the_native_reference_and_keeps_nonzero_bias()->Result<()>{
        use crate::owned_inference::{primitive_reference,Tensor,Budget as Numeric};
        use std::sync::atomic::AtomicBool;
        let stop=AtomicBool::new(false);let mut b=Numeric::new(1<<20,1<<20);
        let state=Tensor::new(vec![1,3,4],vec![0.13;12])?;
        let zero=Tensor::new(vec![1,2,4],vec![0.;8])?;
        let weight=Tensor::new(vec![3,2,1],vec![0.5,-0.4,0.3,-1.2,0.7,0.9])?;
        let bias=Tensor::new(vec![3],vec![0.1,-0.8,0.4])?;
        let original=primitive_reference("conv",&[&zero,&weight,&bias],&json!({"padding":[0],"stride":[1]}),&mut b,&stop)?;
        let legacy=primitive_reference("add",&[&state,&original],&json!({}),&mut b,&stop)?;
        let compact=primitive_reference("reshape",&[&bias],&json!({"shape":[1,3,1]}),&mut b,&stop)?;
        let exact=primitive_reference("add",&[&state,&compact],&json!({}),&mut b,&stop)?;
        assert_eq!(legacy.values,exact.values);assert_ne!(exact.values,state.values);
        assert!(compact.values.len()<original.values.len());Ok(())
    }
    #[test]
    #[ignore="requires the Nexus application checkout and exact authored Voice asset"]
    fn recover_all_fifteen_heads_from_the_actual_studio_graph()->Result<()>{
        use std::{path::Path,sync::atomic::AtomicBool};
        let path=Path::new(env!("CARGO_MANIFEST_DIR")).join("../../../app/src/main/assets/asterion/voice-graphs-studio48k-v3.json");
        let raw=std::fs::read(path)?;
        let graph:Value=serde_json::from_slice(&raw)?;
        let stop=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{memory_bytes:512<<20,work:10_000_000_000,..Default::default()},&stop);
        let architecture=&graph["architecture"];
        assert_eq!(architecture["source"]["voiceProfile"]["id"],"nexus.voice.library48k.v2");
        assert_eq!(architecture["source"]["voiceCapacityEdition"],"nexus.voice.studio48k.v3");
        let heads=recover(architecture,&mut b)?;
        assert_eq!(heads.len(),15);
        let zero=compact_zero_source(&heads["flow-source"])?;
        assert_eq!(zero["parameters"]["parameter/waveform.source.bias"],heads["flow-source"]["parameters"]["parameter/waveform.source.bias"]);
        assert!(zero["parameters"].get("parameter/waveform.source.weight").is_none());
        assert!(zero["inputs"].get("source").is_none());
        assert_eq!(zero["nodes"][1]["shape"],json!([1,384,1]));
        assert_eq!(&zero["nodes"].as_array().unwrap()[2..],&heads["flow-source"]["nodes"].as_array().unwrap()[2..]);
        assert_eq!(heads["decode"]["inputs"]["latent"]["shape"],json!([1,16,1500]));
        assert_eq!(heads["performance-context"]["inputs"]["identity"]["shape"],json!([1,32,128]));
        assert_eq!(heads["performance"]["parameters"]["parameter/duration.weight"]["shape"],json!([1,768]));
        let total=architecture["parameters"].as_object().unwrap().values().map(|p|{
            p["shape"].as_array().unwrap().iter().map(|v|v.as_u64().unwrap()).product::<u64>()
        }).sum::<u64>();
        assert_eq!(total,387980750);
        Ok(())
    }
    #[test]
    #[ignore="requires the Nexus application checkout and exact authored Voice asset"]
    fn recover_all_fifteen_heads_from_the_actual_installed_library_graph()->Result<()>{
        use std::{path::Path,sync::atomic::AtomicBool};
        let path=Path::new(env!("CARGO_MANIFEST_DIR")).join("../../../app/src/main/assets/asterion/voice-graphs-library48k-v2.json");
        let raw=std::fs::read(path)?;
        let graph:Value=serde_json::from_slice(&raw)?;
        let stop=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits::default(),&stop);
        let architecture=&graph["architecture"];
        assert_eq!(architecture["source"]["voiceProfile"]["id"],"nexus.voice.library48k.v2");
        assert_eq!(architecture["source"]["ownedArchitecture"]["sample_rate"],48000);
        let heads=recover(architecture,&mut b)?;
        assert_eq!(heads.len(),15);
        assert_eq!(heads["decode"]["inputs"]["latent"]["shape"],json!([1,4,24000]));
        assert_eq!(heads["performance-context"]["inputs"]["phone_mask"]["shape"],json!([1,1,1,32]));
        Ok(())
    }
    #[test]
    #[ignore="requires the Nexus application checkout and exact authored Voice asset"]
    fn actual_deep_voice_specialists_reach_the_production_heads()->Result<()>{
        use std::{path::Path,sync::atomic::AtomicBool};
        let path=Path::new(env!("CARGO_MANIFEST_DIR")).join("../../../app/src/main/assets/asterion/voice-graphs-studio48k-v3.json");
        let graph:Value=serde_json::from_slice(&std::fs::read(path)?)?;
        let a=&graph["architecture"];
        let plans=[
            ("linguistic",vec!["performance","waveform-flow"],vec!["performance","singing-performance"],false,8_920_832u64),
            ("frontend",vec!["phonology"],vec!["phonology"],true,8_134_016u64),
            ("voice_score",vec!["singing-score"],vec!["singing-score"],true,8_396_288u64),
        ];
        for (root,roles,expected,causal,count) in plans{
            let key=format!("parameter/{root}.norm.weight");
            let targets=roles.iter().map(|role|{
                let n=a["programs"][*role]["nodes"].as_array().unwrap().iter().find(|n|n["op"]=="rms_norm"&&n["inputs"][1]==key).unwrap();
                json!({"graph":role,"edge":n["id"]})
            }).collect::<Vec<_>>();
            let mut spec=targets[0].clone();
            for (field,v) in [("id",json!("voice-specialist")),("width",json!(1024)),("depth",json!(8)),
                ("attentionHeads",json!(8)),("causal",json!(causal)),("deepResidual",json!(true)),
                ("optionalSpecialist",json!(true)),("mirrors",json!(&targets[1..]))]{spec[field]=v;}
            let stop=AtomicBool::new(false);let mut b=Budget::new(operative::Limits{work:10_000_000_000,read_bytes:128<<20,output_bytes:128<<20,memory_bytes:512<<20,..Default::default()},&stop);
            let plan=json!({"schema":"asterion.native-component-expansion-plan/1","components":[spec]});
            let expanded=crate::native_session::initial_acquisition::construct_architecture(&json!({"architecture":a}),&plan,&mut b)?;
            let next=&expanded["architecture"];
            assert_eq!(next["source"]["nativeEvolution"]["newLearnedParameters"],count);
            for (name,row) in a["parameters"].as_object().unwrap(){assert_eq!(&next["parameters"][name],row)}
            let h=recover(next,&mut b)?;assert_eq!(h.len(),15);
            let added=next["source"]["nativeEvolution"]["newParameters"].as_array().unwrap();
            for name in expected{assert!(added.iter().all(|v|h[name]["parameters"].get(v.as_str().unwrap()).is_some()));}
            assert_eq!(next["parameters"]["parameter/evolution.voice-specialist.deep.project.weight"]["initializer"]["value"],0.0);
        }
        Ok(())
    }

    #[test]
    #[ignore="requires the Nexus application checkout and exact authored Voice asset"]
    fn orchestral_source_recovers_fifteen_real_heads_without_changing_codec()->Result<()>{
        use std::{io::Read,path::Path,sync::atomic::AtomicBool};
        let load=|name:&str|->Result<Value>{
            let path=Path::new(env!("CARGO_MANIFEST_DIR")).join("../../../app/src/main/assets/asterion").join(name);
            let mut bytes=Vec::new();flate2::read::GzDecoder::new(std::fs::File::open(path)?).read_to_end(&mut bytes)?;
            Ok(serde_json::from_slice::<Value>(&bytes)?["architecture"].clone())
        };
        let a=load("voice-graphs-orchestral48k-v1.json.gz")?;
        let prior=load("voice-graphs-symphonic48k-v8.json.gz")?;
        assert_eq!(a["programs"]["waveform-codec"],prior["programs"]["waveform-codec"]);
        let total=a["parameters"].as_object().unwrap().values().map(|p|p["shape"].as_array().unwrap().iter().map(|v|v.as_u64().unwrap()).product::<u64>()).sum::<u64>();
        assert_eq!(total,8_946_476_622);assert_eq!(a["source"]["specialistCapacityLedger"]["totalElements"],total);
        let stop=AtomicBool::new(false);let mut b=Budget::new(operative::Limits{work:10_000_000_000,memory_bytes:2<<30,..Default::default()},&stop);
        let h=recover(&a,&mut b)?;assert_eq!(h.len(),15);
        assert_eq!(h["singing-score"]["parameters"]["parameter/voice_score.tokens.weight"]["shape"],json!([264,2048]));
        assert_eq!(h["singing-alignment"]["parameters"]["parameter/singing_alignment.tokens.weight"]["shape"],json!([264,1536]));
        Ok(())
    }

}
