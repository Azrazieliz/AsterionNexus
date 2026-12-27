//! Private stored E06 acquisition: replay signed originals, not caller-
//! provided PCM, masks, CTC clocks, or teacher-forcing tensors. Both the
//! original and paired annotation live in the existing immutable sample;
//! no path, device, model, key or network capability is introduced here.
use super::{check_fields, exact, json, operative, parse, Budget, Result, Value};
use crate::native_session::audio_resource;
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap,BTreeSet};

#[path = "initial_voice_flow.rs"]
pub(super) mod flow;
#[path="initial_voice_spoken_flow.rs"]
pub(super) mod spoken_flow;
pub(super) const FLOW_SOURCE: &str = "asterion.voice-flow-source/1";
pub(super) const PERFORMANCE_SOURCE: &str = "asterion.voice-performance-source/1";
pub(crate) const MIXED_CODEC: &str = "asterion.voice-observed-speech-and-song-codec/1";
#[path = "initial_voice_performance.rs"]
pub(super) mod performance;

// The compact source is an exact signed observation, not an unrestricted
// numerical tensor input. Old signed numeric-control studies remain intact.
pub(super) fn compact_source_wave(request:&Value,role:&str,sample:&Value,b:&mut Budget<'_>)->Result<Option<String>> {
    if !recording(request) || !retained(request) {return Ok(None)}
    let digest=sample["evidence"][0].as_str().ok_or("E_EVIDENCE: selected Voice flow observation")?;
    let raw=operative::field(&request["proposal"]["architecture"]["source"]["ownedAssets"]["initialVoice"]["observations"],digest)?;
    b.with_memory_cap(b.limits.memory_bytes,|b|{
        let doc=parse(raw.as_bytes(),b)?;
        let schema=match role{"waveform-flow"=>FLOW_SOURCE,"performance"=>PERFORMANCE_SOURCE,_=>return Ok(None)};
        if doc["schema"]!=schema{return Ok(None)}
        if doc["component"]!=role{return Err("E_EVIDENCE: compact Voice source role".into())}
        Ok(Some(operative::field(&doc,"waveSha256")?.to_owned()))
    })
}


fn recording(request: &Value) -> bool {
    request["profile"] == "E06"
        && request["proposal"]["architecture"]["source"]["purpose"] == "initial-owned-acquisition"
}

fn retained(request: &Value) -> bool {
    request["proposal"]["architecture"]["source"]["ownedAssets"]
        .get("initialVoice")
        .is_some()
}

fn measured(corpus: &str) -> bool {
    matches!(
        corpus,
        "acoustic-alignment" | "speech-transcription" | "waveform-codec"
    )
}

fn integer(value: &Value, max: usize) -> Result<usize> {
    let n = usize::try_from(
        value
            .as_u64()
            .ok_or("E_EVIDENCE: exact voice clock or identity")?,
    )?;
    if n > max {
        return Err("E_LIMIT: actual voice observation outside selected capacity".into());
    }
    Ok(n)
}

fn extent(value: &Value) -> Result<usize> {
    let n = integer(value, 1 << 20)?;
    if n == 0 {
        return Err("E_MODEL: positive observed voice extent".into());
    }
    Ok(n)
}

fn digest(bytes: &[u8]) -> String {
    format!("{:x}", Sha256::digest(bytes))
}

fn phone_ids(assets: &Value, vocabulary: usize, b: &mut Budget<'_>) -> Result<BTreeSet<usize>> {
    let rows = assets["phone_inventory"]
        .as_array()
        .filter(|a| !a.is_empty() && a.len() <= vocabulary)
        .ok_or("E_MODEL: required phonetic inventory")?;
    if rows.len() as u64 * 256 > b.limits.memory_bytes / 8 {
        return Err("E_RESOURCE_EXHAUSTED: phonetic inventory index".into());
    }
    let mut ids = BTreeSet::new();
    for row in rows {
        b.charge(32, 0)?;
        let phone = integer(&row["id"], vocabulary - 1)?;
        let features = &row["features"];
        if phone == 0
            || !ids.insert(phone)
            || operative::field(row, "language")?.trim().is_empty()
            || operative::field(row, "symbol")?.trim().is_empty()
            || !(features.as_object().is_some_and(|m| !m.is_empty())
                || features.as_array().is_some_and(|a| !a.is_empty()))
        {
            return Err("E_MODEL: distinct nonblank articulated phonemes required".into());
        }
    }
    Ok(ids)
}

// Same event and literal support checks as owned/speech.validate_transcription.
// Only the independently permitted annotation contributes labels. Neither
// the transcript nor its event descriptors enter acoustic attention.
fn transcript(
    observed: &Value,
    frames: usize,
    tokens: usize,
    b: &mut Budget<'_>,
) -> Result<Vec<u8>> {
    exact(observed, &["text", "language", "uncertainty", "events"])?;
    if operative::field(observed, "language")?.trim().is_empty() {
        return Err("E_EVIDENCE: language observation".into());
    }
    let uncertainty = |v: &Value| -> Result<()> {
        if v.as_f64().is_none_or(|x| !(0.0..=1.0).contains(&x)) {
            return Err("E_EVIDENCE: voice observation uncertainty".into());
        }
        Ok(())
    };
    uncertainty(&observed["uncertainty"])?;
    let text = operative::field(observed, "text")?;
    let count = text.chars().count();
    let mut support = vec![false; count];
    let mut previous = 0;
    for event in observed["events"]
        .as_array()
        .filter(|a| !a.is_empty())
        .ok_or("E_EVIDENCE: measured speech events")?
    {
        exact(
            event,
            &[
                "kind",
                "startSample",
                "endSample",
                "startCharacter",
                "endCharacter",
                "uncertainty",
            ],
        )?;
        uncertainty(&event["uncertainty"])?;
        let start = integer(&event["startSample"], frames)?;
        let end = integer(&event["endSample"], frames)?;
        let first = integer(&event["startCharacter"], count)?;
        let last = integer(&event["endCharacter"], count)?;
        if start >= end || previous > start || first > last {
            return Err("E_EVIDENCE: unordered or empty voice clock".into());
        }
        previous = start;
        b.charge(16 + (last - first) as u64, 0)?;
        match operative::field(event, "kind")? {
            "speech" | "singing" if first < last => support[first..last].fill(true),
            "music" | "noise" | "silence" | "unknown" if first == last => (),
            _ => return Err("E_EVIDENCE: event differs from vocal text support".into()),
        }
    }
    if text
        .chars()
        .zip(support)
        .any(|(c, seen)| !c.is_whitespace() && !seen)
    {
        return Err("E_EVIDENCE: unobserved speech characters".into());
    }
    let raw = serde_json::to_vec(observed)?;
    if raw.len() >= tokens {
        return Err("E_LIMIT: complete Voice transcript and EOS must fit".into());
    }
    Ok(raw)
}

/// A short-lived decoded source bank belongs to exactly one authenticated
/// Voice sample window (or one complete readback). It is never a cross-job
/// source capability. The original bytes and SHA are still verified for
/// every stage, including hits, with labels independently checked below.
#[derive(Default)]
pub(super) struct ObservationMemo{
    rows:BTreeMap<(String,usize,usize,u64,usize),(Value,usize)>,
    capacity:u64,used:u64,
    #[cfg(test)] misses:u64,
    #[cfg(test)] hits:u64,
}
impl ObservationMemo{
    pub(super) fn reserve(request:&Value,b:&mut Budget<'_>)->Result<Self>{
        if !recording(request){return Ok(Self::default())}
        let source=&request["proposal"]["architecture"]["source"];
        let frames=extent(&source["voiceProfile"]["extent"][0])?;
        let channels=extent(&source["ownedArchitecture"]["input_channels"])?;
        // Two independent recorded windows can feed several compatible
        // actual roles. Reserve only their conservative JSON ownership and
        // an available fraction of the current native resource grant.
        let elements=(frames as u64).checked_mul(channels as u64).ok_or("E_LIMIT: decoded Voice memo extent")?;
        let useful=elements.checked_mul(128).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: decoded Voice memo extent")?;
        let capacity=useful.min(b.limits.memory_bytes/16);
        let capacity=if capacity<elements.saturating_mul(32) {0}else{capacity};
        b.limits.memory_bytes=b.limits.memory_bytes.checked_sub(capacity).ok_or("E_RESOURCE_EXHAUSTED: exact Voice memo reservation")?;
        Ok(Self{capacity,..Self::default()})
    }
    pub(super) fn release(self,b:&mut Budget<'_>)->Result<()>{let capacity=self.capacity;drop(self);
        b.limits.memory_bytes=b.limits.memory_bytes.checked_add(capacity).ok_or("E_LIMIT: decoded Voice memo release")?;Ok(())}
    fn decode(&mut self,raw:&[u8],pin:&str,channels:usize,frames:usize,rate:u64,maximum:usize,codec:bool,remaining:u64,b:&mut Budget<'_>)->Result<(Value,usize)>{
        let key=(pin.to_owned(),channels,frames,rate,maximum);
        if let Some((media,actual))=self.rows.get(&key){
            // Live source authority and exact verified byte digest were
            // checked by the caller. A full codec must still reject a short
            // speech recording even if its other observation was cached.
            if codec&&*actual!=frames{return Err("E_EVIDENCE: original Voice channel or sample clock differs".into())}
            let bytes=crate::native_program::value_bytes(media,remaining,0)?;b.charge(bytes.div_ceil(8),0)?;
            #[cfg(test)]{self.hits+=1;}
            return Ok((media.clone(),*actual));
        }
        #[cfg(test)]{self.misses+=1;}
        let q=json!({"mode":"window","origin":[0,0],"conditioningExtent":[channels,frames],"track":0,
            "maximumSourceBytes":maximum,"maximumFrames":frames,"maximumChannels":channels,"maximumPacketFrames":4096});
        let info=json!({"size":raw.len(),"sha256":pin,"mime":"audio/wav"});
        let mut decoded=b.with_memory_cap(remaining,|b|audio_resource::condition(&q,&info,b,|a,z,b|{
            b.charge(z-a,z-a)?;Ok(raw.get(usize::try_from(a)?..usize::try_from(z)?).ok_or("E_INTEGRITY: retained waveform interval")?.to_vec())
        }))?;
        let actual=extent(&decoded["native"]["sourceShape"][2])?;
        if actual>frames||(codec&&actual!=frames)||decoded["native"]["sourceShape"]!=json!([1,channels,actual])||
            decoded["sampleRate"]!=rate||decoded["native"]["conditioning"]["validExtent"]!=json!([channels,actual]){
            return Err("E_EVIDENCE: original Voice channel or sample clock differs".into());
        }
        let mut media=decoded["audio"].take();media["dtype"]=json!("f32le");drop(decoded);
        // Allocation is optional: exact original decoding remains the
        // fallback when a device has insufficient scratch or work grant.
        let free=self.capacity.saturating_sub(self.used);
        if let Ok(bytes)=crate::native_program::value_bytes(&media,free.saturating_sub(512),0){
            if bytes.div_ceil(8)<=b.limits.work.saturating_sub(b.work){
                b.charge(bytes.div_ceil(8),0)?;
                self.used=self.used.checked_add(bytes+512).ok_or("E_LIMIT: decoded Voice memo footprint")?;
                self.rows.insert(key,(media.clone(),actual));
            }
        }
        Ok((media,actual))
    }
}

fn codec_support(channels:usize,frames:usize,actual:usize)->Result<Value>{
    if channels==0||actual==0||actual>frames{return Err("E_EVIDENCE: actual Voice codec support clock".into())}
    let extent=channels.checked_mul(frames).ok_or("E_LIMIT: Voice codec support extent")?;
    let mut values=Vec::new();values.try_reserve_exact(extent)?;
    for _ in 0..channels{values.extend(std::iter::repeat_n(1f32,actual));values.extend(std::iter::repeat_n(0f32,frames-actual));}
    Ok(json!({"shape":[1,channels,frames],"dtype":"f32le","values":values}))
}

fn observe(request: &Value, corpus: &str, sample: &Value, memo:&mut ObservationMemo,b: &mut Budget<'_>) -> Result<Value> {
    exact(sample, &["stage", "evidence", "voice"])?;
    let source = &request["proposal"]["architecture"]["source"];
    let topology = &source["ownedArchitecture"];
    let profile = &source["voiceProfile"];
    let assets = &source["ownedAssets"];
    let codec = corpus == "waveform-codec";
    let mixed_codec=codec&&source["voiceMixedCodec"]==MIXED_CODEC;
    let obs = &sample["voice"];
    if codec {
        exact(obs, &["waveHex"])?;
    } else {
        exact(obs, &["waveHex", "annotationUtf8"])?;
    }
    let maximum = extent(&profile["maximum_source_bytes"])?;
    let channels = extent(&topology["input_channels"])?;
    let frames = extent(&profile["extent"][0])?;
    let levels = topology["codec_widths"]
        .as_array()
        .filter(|a| (1..=16).contains(&a.len()))
        .ok_or("E_MODEL: acoustic feature strides")?
        .len();
    let feature_count = |n: usize| (0..levels).fold(n, |t, _| t.div_ceil(4));
    let phones = extent(&profile["phone_capacity"])?;
    let tokens = extent(&profile["token_capacity"])?;
    let vocabulary = extent(&topology["vocabulary"])?;
    let elements = channels
        .checked_mul(frames)
        .ok_or("E_LIMIT: waveform topology")?;
    let signed = extent(&request["proposal"]["acquisition"]["maximum_sample_bytes"])?;
    let needed = elements as u64
        + match corpus {
            "speech-transcription" => 2 * tokens as u64 + feature_count(frames) as u64,
            "acoustic-alignment" => phones as u64 + 2,
            "waveform-codec" if mixed_codec=>elements as u64,
            _ => 0,
        };
    if needed * 4 > signed as u64 || vocabulary < 264 || profile["extent"] != json!([frames]) {
        return Err("E_LIMIT: measured Voice row exceeds the signed numerical grant".into());
    }
    let wave = operative::field(obs, "waveHex")?;
    if wave.is_empty()
        || wave.len() % 2 != 0
        || wave.len() / 2 > maximum
        || !wave
            .bytes()
            .all(|c| c.is_ascii_digit() || matches!(c, b'a'..=b'f'))
    {
        return Err("E_INTEGRITY: bounded original WAVE bytes".into());
    }
    b.charge(wave.len() as u64 * 4 + needed * 4, 0)?;
    let held = needed * 96 + wave.len() as u64 + (2 << 20);
    let remaining = b
        .limits
        .memory_bytes
        .checked_sub(held)
        .ok_or("E_RESOURCE_EXHAUSTED: voice observation projection")?;
    let raw = (0..wave.len())
        .step_by(2)
        .map(|i| u8::from_str_radix(&wave[i..i + 2], 16))
        .collect::<std::result::Result<Vec<_>, _>>()?;
    let pin = digest(&raw);
    let evidence = &sample["evidence"];
    if evidence[0] != pin
        || evidence
            .as_array()
            .is_none_or(|a| a.len() != if codec { 1 } else { 2 })
    {
        return Err("E_INTEGRITY: recording differs from enrolled Voice source".into());
    }
    let rate=topology["sample_rate"].as_u64().ok_or("E_MODEL: observed Voice source clock")?;
    let (media,actual)=memo.decode(&raw,&pin,channels,frames,rate,maximum,codec&&!mixed_codec,remaining,b)?;
    let mut fields=json!({"media":media});
    if codec {
        if mixed_codec{
            // Every source-valid sample, including actual silence, is a
            // reconstruction target. Padding outside the exact original
            // clock is not observed and cannot train artificial silence.
            fields["media_valid"]=codec_support(channels,frames,actual)?;
        }
        return Ok(fields);
    }
    let paired = operative::field(obs, "annotationUtf8")?;
    if paired.is_empty() || paired.len() > 65536 || evidence[1] != digest(paired.as_bytes()) {
        return Err("E_INTEGRITY: paired Voice annotation differs from enrollment".into());
    }
    let data = b.with_memory_cap(remaining, |b| parse(paired.as_bytes(), b))?;
    if data["waveSha256"] != pin || data["schema"] != "asterion.voice-observation/1" {
        return Err("E_EVIDENCE: annotation refers to another original".into());
    }
    let valid = feature_count(actual);
    if corpus == "acoustic-alignment" {
        exact(&data, &["schema", "waveSha256", "phones"])?;
        let labels = data["phones"]
            .as_array()
            .filter(|v| !v.is_empty() && v.len() <= phones)
            .ok_or("E_EVIDENCE: observed Voice phoneme count")?;
        let ids = phone_ids(assets, vocabulary, b)?;
        let mut packed = vec![0; phones + 2];
        packed[0] = valid;
        packed[1] = labels.len();
        let mut required = labels.len();
        for (i, label) in labels.iter().enumerate() {
            b.charge(32, 0)?;
            let id = integer(label, vocabulary - 1)?;
            if !ids.contains(&id) {
                return Err("E_EVIDENCE: noninventory or blank Voice phoneme".into());
            }
            if i > 0 && id == packed[i + 1] {
                required += 1;
            }
            packed[i + 2] = id;
        }
        if required > valid {
            return Err(
                "E_EVIDENCE: phoneme sequence cannot fit the observed CTC frame clock".into(),
            );
        }
        fields["ctcLabels"] = json!({"dtype":"int32","shape":[1,phones+2],"values":packed});
    } else {
        exact(&data, &["schema", "waveSha256", "transcription"])?;
        if assets["tokenizer"] != json!({"merges":[]}) {
            return Err(
                "E_MODEL: this Voice intake requires the selected literal byte tokenizer".into(),
            );
        }
        let target = transcript(&data["transcription"], actual, tokens, b)?;
        let mut input = vec![0; tokens];
        let mut targets = vec![-100; tokens];
        input[0] = 1;
        for (i, byte) in target.iter().enumerate() {
            input[i + 1] = 8 + i32::from(*byte);
            targets[i] = input[i + 1];
        }
        targets[target.len()] = 2;
        let mut mask = vec![0; feature_count(frames)];
        mask[..valid].fill(1);
        fields["tokens"] = json!({"dtype":"int32","shape":[1,tokens],"values":input});
        fields["targets"] = json!({"dtype":"int32","shape":[1,tokens],"values":targets});
        fields["speech_mask"] = json!({"dtype":"f32le","shape":[1,1,1,mask.len()],"values":mask});
    }
    Ok(fields)
}

pub(super) fn project(
    request: &Value,
    corpus: &str,
    sample: &mut Value,
    b: &mut Budget<'_>,
) -> Result<()> {
    project_cached(request,corpus,sample,&mut ObservationMemo::default(),b)
}
pub(super) fn project_cached(request:&Value,corpus:&str,sample:&mut Value,memo:&mut ObservationMemo,b:&mut Budget<'_>)->Result<()> {
    if !recording(request) {
        return Ok(());
    }
    if !measured(corpus) {
        // Preserve unbound component studies as such. Once a retained
        // first-edition source is selected, check the literal supervision
        // before any optimizer step, not just during final lowering.
        if retained(request) {
            b.with_memory_cap(b.limits.memory_bytes, |b| {
                super::voice_labels::verify(request, corpus, sample, b)?;
                Ok(())
            })?;
        }
        return Ok(());
    }
    let fields = observe(request, corpus, sample, memo,b)?;
    let held = crate::native_program::value_bytes(&fields, b.limits.memory_bytes, 0)?;
    b.limits.memory_bytes = b
        .limits
        .memory_bytes
        .checked_sub(held)
        .ok_or("E_RESOURCE_EXHAUSTED: retained Voice observation")?;
    sample
        .as_object_mut()
        .ok_or("E_TYPE: Voice sample")?
        .remove("voice");
    sample["fields"] = fields;
    Ok(())
}

// A mixed codec recipe must actually receive the two authenticated domains.
// This verifies only their existing enrollment identities. It does not infer
// speech, singing, performer identity or any label from the codec output.
fn verify_mixed_roster(request:&Value,b:&mut Budget<'_>)->Result<()>{
    let source=&request["proposal"]["architecture"]["source"];
    if source["voiceMixedCodec"]!=MIXED_CODEC{return Ok(())}
    let schedule=request["proposal"]["acquisition"]["stages"].as_array().ok_or("E_MODEL: mixed Voice codec stages")?;
    let samples=request["samples"].as_array().ok_or("E_EVIDENCE: mixed Voice codec sample roster")?;
    let members=|role:&str|->Result<Vec<&Value>>{
        let index=schedule.iter().position(|s|s["corpus"]==role).ok_or("E_MODEL: mixed Voice codec role")?;
        let stage=format!("stage-{index}");
        Ok(samples.iter().filter(|s|s["stage"]==stage).collect())
    };
    let speech=members("speech-transcription")?;let alignment=members("acoustic-alignment")?;
    if speech.len()!=1||alignment.len()!=1||speech[0]["evidence"][0]!=alignment[0]["evidence"][0]{return Err("E_EVIDENCE: shared actual spoken source".into())}
    let spoken=spoken_flow::verify(request,b)?;
    spoken_flow::verify_performance(request,b)?;
    let all_flow=members("waveform-flow")?;
    let sung=all_flow.iter().filter(|r|spoken.as_ref().is_none_or(|pin|r["evidence"]!=json!([pin]))).collect::<Vec<_>>();
    if sung.len()!=1||all_flow.len()!=1+usize::from(spoken.is_some()){return Err("E_EVIDENCE: exact selected sung controls".into())}
    let hash=sung[0]["evidence"][0].as_str().ok_or("E_EVIDENCE: sung controls digest")?;
    let raw=operative::field(&source["ownedAssets"]["initialVoice"]["observations"],hash)?;
    if digest(raw.as_bytes())!=hash{return Err("E_INTEGRITY: exact sung controls".into())}
    let controls=parse(raw.as_bytes(),b)?;
    let selected=members("waveform-codec")?;
    let expected=BTreeSet::from([speech[0]["evidence"][0].as_str().ok_or("E_EVIDENCE: spoken original digest")?,operative::field(&controls,"waveSha256")?]);
    let found=selected.iter().map(|s|s["evidence"].as_array().filter(|v|v.len()==1).and_then(|v|v[0].as_str()).ok_or("E_EVIDENCE: exact codec original")).collect::<std::result::Result<BTreeSet<_>,_>>()?;
    if expected.len()!=2||expected.contains("")||selected.len()!=2||found!=expected{return Err("E_EVIDENCE: mixed codec must cover exact spoken and sung originals".into())}
    // The flow encoder reads the previous committed codec state. Merely
    // listing a second source or training it in the same uncommitted slice
    // is not evidence that either flow domain ever saw the mixed codec.
    let acquisition=&request["proposal"]["acquisition"];
    let steps=acquisition["steps"].as_u64().filter(|n|*n>0).ok_or("E_MODEL: signed mixed Voice training length")?;
    let checkpoint=acquisition["checkpoint_every"].as_u64().filter(|n|*n>0).ok_or("E_MODEL: signed mixed Voice checkpoint interval")?;
    mixed_course(schedule,steps,checkpoint,all_flow.len(),b)?;
    Ok(())
}

fn mixed_course(schedule:&[Value],steps:u64,checkpoint:u64,flow_count:usize,b:&mut Budget<'_>)->Result<()>{
    if checkpoint==0||steps==0||!(1..=2).contains(&flow_count){return Err("E_MODEL: exact mixed Voice course".into())}
    let mut stages=Vec::new();let mut total=0u64;
    for row in schedule{
        let weight=row["weight"].as_u64().filter(|n|*n>0).ok_or("E_MODEL: mixed Voice schedule weight")?;
        total=total.checked_add(weight).ok_or("E_LIMIT: mixed Voice schedule weight")?;
        stages.push((total,row["corpus"].as_str().ok_or("E_MODEL: mixed Voice curriculum role")?));
    }
    if total==0{return Err("E_MODEL: empty mixed Voice schedule".into())}
    let mut codec=0u64;let mut committed=0u64;let mut flow=0usize;let mut delivered=vec![false;flow_count];
    for step in 0..steps{
        b.charge(stages.len()as u64,0)?;
        if step%checkpoint==0{committed=codec;}
        let role=stages.iter().find(|(z,_)|step%total<*z).ok_or("E_MODEL: mixed Voice schedule")?.1;
        if role=="waveform-codec"{codec=codec.checked_add(1).ok_or("E_LIMIT: mixed Voice codec visits")?;}
        if role=="waveform-flow"{
            if committed==0{return Err("E_INCOMPLETE: first flow requires committed Voice codec".into())}
            if committed>=2{delivered[flow%flow_count]=true;}
            flow=flow.checked_add(1).ok_or("E_LIMIT: mixed Voice flow visits")?;
        }
        if delivered.iter().all(|v|*v){return Ok(())}
    }
    Err("E_INCOMPLETE: each selected Voice flow original requires a visit after the mixed codec sources are committed".into())
}

// Reproduce the same observation on every read-only reopen. A hash-valid
// numeric page from another study is not proof of measured acoustic support.
pub(super) fn verify(request: &Value, row: &Value, raw: &[u8], b: &mut Budget<'_>) -> Result<()> {
    verify_cached(request,row,raw,&mut ObservationMemo::default(),b)
}
pub(super) fn verify_cached(request:&Value,row:&Value,raw:&[u8],memo:&mut ObservationMemo,b:&mut Budget<'_>)->Result<()> {
    if !recording(request) {
        return Ok(());
    }
    let stage = operative::field(row, "stage")?;
    let index = stage
        .strip_prefix("stage-")
        .ok_or("E_TYPE: Voice stage")?
        .parse::<usize>()?;
    let schedule = &request["proposal"]["acquisition"]["stages"];
    let corpus = operative::field(&schedule[index], "corpus")?;
    if corpus=="waveform-codec"{verify_mixed_roster(request,b)?;}
    if !measured(corpus) && !retained(request) {
        return Ok(());
    }
    let available = b
        .limits
        .memory_bytes
        .checked_sub(raw.len() as u64)
        .ok_or("E_RESOURCE_EXHAUSTED: retained Voice page")?;
    b.with_memory_cap(available, |b| {
        let mut sample = parse(raw, b)?;
        if sample["stage"] != stage || sample["evidence"] != row["evidence"] {
            return Err("E_INTEGRITY: reopened Voice page index".into());
        }
        project_cached(request, corpus, &mut sample, memo,b)?;
        let maximum = extent(&request["proposal"]["acquisition"]["maximum_sample_bytes"])?;
        check_fields(&sample, maximum as u64, b)
    })
}

#[cfg(test)]
mod observation_memo_tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    fn pcm(frames:usize)->Vec<u8>{
        let n=(frames*2)as u32;let mut wav=Vec::new();
        wav.extend_from_slice(b"RIFF");wav.extend_from_slice(&(36+n).to_le_bytes());wav.extend_from_slice(b"WAVEfmt ");
        wav.extend_from_slice(&16u32.to_le_bytes());wav.extend_from_slice(&1u16.to_le_bytes());wav.extend_from_slice(&1u16.to_le_bytes());
        wav.extend_from_slice(&8000u32.to_le_bytes());wav.extend_from_slice(&16000u32.to_le_bytes());wav.extend_from_slice(&2u16.to_le_bytes());wav.extend_from_slice(&16u16.to_le_bytes());wav.extend_from_slice(b"data");wav.extend_from_slice(&n.to_le_bytes());
        for i in 0..frames{wav.extend_from_slice(&((i as i16%13-6)*100).to_le_bytes());}wav
    }
    #[test]fn mixed_codec_observes_short_and_complete_actual_samples_without_padding_truth()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&stop);
        let request=json!({"profile":"E06","proposal":{"architecture":{"source":{
            "purpose":"initial-owned-acquisition","voiceMixedCodec":MIXED_CODEC,
            "voiceProfile":{"extent":[512],"maximum_source_bytes":4096,"phone_capacity":4,"token_capacity":384},
            "ownedArchitecture":{"input_channels":1,"sample_rate":8000,"codec_widths":[4],"vocabulary":264},
            "ownedAssets":{"initialVoice":{}}}},"acquisition":{"maximum_sample_bytes":8192}}});
        let mut memo=ObservationMemo::reserve(&request,&mut b)?;
        let source=|frames|{let wave=pcm(frames);json!({"stage":"stage-7","evidence":[digest(&wave)],"voice":{
            "waveHex":wave.iter().map(|v|format!("{v:02x}")).collect::<String>()}})};
        let spoken=source(257);let sung=source(512);
        let observed=observe(&request,"waveform-codec",&spoken,&mut memo,&mut b)?;
        let repeated=observe(&request,"waveform-codec",&spoken,&mut memo,&mut b)?;
        assert_eq!(observed,repeated);
        let support=observed["media_valid"]["values"].as_array().unwrap();
        assert!(support[..257].iter().all(|v|v.as_f64()==Some(1.)));
        assert!(support[257..].iter().all(|v|v.as_f64()==Some(0.)));
        let complete=observe(&request,"waveform-codec",&sung,&mut memo,&mut b)?;
        assert!(complete["media_valid"]["values"].as_array().unwrap().iter().all(|v|v.as_f64()==Some(1.)));
        let mut old=request.clone();old["proposal"]["architecture"]["source"].as_object_mut().unwrap().remove("voiceMixedCodec");
        assert!(observe(&old,"waveform-codec",&spoken,&mut memo,&mut b).is_err());
        assert!(observe(&old,"waveform-codec",&sung,&mut memo,&mut b)?.get("media_valid").is_none());
        let mut tampered=spoken;tampered["evidence"][0]=json!("a".repeat(64));
        assert!(observe(&request,"waveform-codec",&tampered,&mut memo,&mut b).is_err());
        Ok(())
    }
    #[test]fn mixed_course_requires_real_committed_encoder_for_every_flow_domain()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&stop);
        let roles=["phonology","singing-score","singing-alignment","vocal-identity-construction","speech-transcription","acoustic-alignment","performance","waveform-codec","waveform-flow"];
        let stages=roles.iter().map(|v|json!({"corpus":v,"weight":1})).collect::<Vec<_>>();
        assert!(mixed_course(&stages,16,4,1,&mut b).is_err());
        assert!(mixed_course(&stages,18,4,1,&mut b).is_err());
        mixed_course(&stages,27,4,1,&mut b)?;
        assert!(mixed_course(&stages,27,4,2,&mut b).is_err());
        mixed_course(&stages,36,4,2,&mut b)?;
        mixed_course(&stages,27,1,2,&mut b)?;
        assert!(mixed_course(&stages,36,3,2,&mut b).is_err());
        let mut ten=stages.clone();ten.push(json!({"corpus":"performance","weight":1}));
        assert!(mixed_course(&ten,38,4,2,&mut b).is_err());
        mixed_course(&ten,39,4,2,&mut b)?;
        mixed_course(&ten,29,1,2,&mut b)?;
        Ok(())
    }
    #[test]fn one_original_clock_feeds_several_exact_voice_roles()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&stop);
        let req=json!({"profile":"E06","proposal":{"architecture":{"source":{"purpose":"initial-owned-acquisition","voiceProfile":{"extent":[512]},"ownedArchitecture":{"input_channels":1}}}}});
        let original=b.limits.memory_bytes;let mut memo=ObservationMemo::reserve(&req,&mut b)?;
        let wav=pcm(512);let pin=digest(&wav);let cap=b.limits.memory_bytes;
        let (first,actual)=memo.decode(&wav,&pin,1,512,8000,4096,true,cap,&mut b)?;
        let (again,next)=memo.decode(&wav,&pin,1,512,8000,4096,false,cap,&mut b)?;
        assert_eq!((actual,next,memo.hits,memo.misses),(512,512,1,1));assert_eq!(first,again);
        let short=pcm(256);let key=digest(&short);
        let (_,got)=memo.decode(&short,&key,1,512,8000,4096,false,cap,&mut b)?;assert_eq!(got,256);
        assert!(memo.decode(&short,&key,1,512,8000,4096,true,cap,&mut b).is_err());
        assert_eq!(memo.misses,2);memo.release(&mut b)?;assert_eq!(b.limits.memory_bytes,original);Ok(())
    }
}
