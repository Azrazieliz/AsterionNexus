//! Produce and read back one exact E06 phrase. Host concatenation can cross
//! language boundaries only at explicit phrase breaks. No universal locale,
//! speaker identity, intelligibility or correct pronunciation is inferred.
use super::*;
use sha2::{Sha256,Digest as _};
#[path="native_voice_condition_proof.rs"] mod condition_proof;

// A measured phrase and the reviewer must hear exactly the same
// quantized samples, even when the producer emits a signed 32-bit WAV.
pub(super) fn pcm24(sample:i32,bits:u16)->Result<i32>{
    match bits{16=>Ok(sample<<8),24=>Ok(sample),32=>Ok(sample>>8),_=>Err("E_SHAPE: unsupported vocal sample format".into())}
}

impl NativeSession{
    pub(super) fn voice_phrase(&self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let manifest=&self.source.reader.manifest().manifest;
        if self.output_only||!self.compute||self.source.reader.authority()!=AuthorityState::Authorized||
            q["expected"]!=self.source.revision()||manifest.profile!=Some(Profile::Executable(6))||!manifest.dependencies.is_empty(){
            return Err("E_PERMISSION: current signed self-contained Voice required".into())
        }
        let profile_id=manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: Voice profile")?.object.to_string();
        let profile=self.source.record("objects",&profile_id,b)?.ok_or("E_INCOMPLETE: missing Voice profile")?;
        let production=profile["payload"]["content"]["executable.production"][0].as_str().ok_or("E_INCOMPLETE: Voice production")?;
        let source=self.source.record("objects",production,b)?.ok_or("E_INCOMPLETE: signed vocal interface")?;
        let config=&source["payload"];
        let positive=|key:&str|->Result<usize>{Ok(usize::try_from(config[key].as_u64().filter(|v|*v>0).ok_or("E_SHAPE: Voice capacity")?)?)};
        let rate=positive("sampleRate")?;
        let samples=positive("maximumSamples")?;
        let capacity=positive("phoneCapacity")?;
        let bytes=positive("contextCapacity")?.checked_sub(56).filter(|v|*v>0).ok_or("E_SHAPE: Voice text capacity")?;
        let inventory=config["phoneInventory"].as_array().filter(|v|!v.is_empty()).ok_or("E_INCOMPLETE: signed phone inventory")?;
        let mut languages=BTreeMap::new();let mut entries=Vec::new();
        for row in inventory{
            b.charge(128,0)?;
            let id=row["id"].as_u64().filter(|id|*id>0).ok_or("E_TYPE: voiced identifier")?;
            let language=operative::field(row,"language")?;
            if languages.insert(id,language).is_some(){return Err("E_AMBIGUOUS: repeated phone".into())}
            entries.push(json!({"id":id,"language":language,"symbol":operative::field(row,"symbol")?}));
        }
        let condition=q.get("requiredVocalSource");
        if let Some(selected)=condition{
            condition_proof::selected(selected,&q["knowledge"])?;
            let operation=manifest.exports.get("produce/voice").ok_or("E_INCOMPLETE: acquired Voice production")?.object.to_string();
            let mechanism=self.source.record("mechanisms",&operation,b)?.ok_or("E_INCOMPLETE: acquired Voice mechanism")?;
            // The owned outer controller is a creative program closure;
            // it invokes the acquired protected acoustic operators.
            if mechanism["payload"]["mode"]!="creative"{
                return Err("E_INCOMPATIBLE: the acquired Voice production controller is required".into());
            }
            let name=operative::field(&mechanism["payload"],"program")?;
            let program=self.source.record("objects",name,b)?.ok_or("E_INCOMPLETE: exact Voice program")?;
            let (owner,id)=condition_proof::program(&program["payload"],rate)?;
            if owner!=self.source.namespace(){return Err("E_SCOPE: the Voice WAV encoder must be in the exact admitted edition".into());}
            let encoding=self.source.record("mechanisms",id,b)?.ok_or("E_INCOMPLETE: owned Voice WAV encoder")?;
            let codec=operative::field(&encoding["payload"],"program")?;
            let codec=self.source.record("objects",codec,b)?.ok_or("E_INCOMPLETE: owned Voice WAV codec")?;
            condition_proof::codec(&codec,rate)?;
        }
        if q["mode"]=="inspect"{
            let mut result=json!({"revision":self.source.revision(),"sampleRate":rate,"maximumSamples":samples,
                "phoneCapacity":capacity,"textBytes":bytes,"inventory":entries,"independentAcceptance":false,
                "nativePlanner":manifest.exports.contains_key("plan/voice")});
            if let Some(events)=config["vocalEvents"].as_array(){result["vocalEvents"]=json!(events);}
            if condition.is_some(){result["vocalConditionReadbackPolicy"]=json!(condition_proof::POLICY);}
            b.output(&result)?;return Ok(result)
        }
        let planning=q["mode"]=="plan";
        if q["mode"]!="produce"&&!planning{return Err("E_TYPE: phrase mode".into())}
        if planning&&(condition.is_some()||!manifest.exports.contains_key("plan/voice")){
            return Err("E_UNSUPPORTED: exact acquired Voice planner not retained".into())
        }
        let text=operative::field(q,"text")?;
        let phones=q["phones"].as_array().filter(|v|v.len()<=capacity).ok_or("E_SHAPE: phrase corrections")?;
        let notes=q["notes"].as_array().filter(|v|v.len()<=capacity).ok_or("E_SHAPE: phrase notes")?;
        let seed=q["seed"].as_array().filter(|v|v.len()==32&&v.iter().all(|n|n.as_u64().is_some_and(|x|x<=255))).ok_or("E_TYPE: phrase seed")?;
        if text.trim().is_empty()||text.len()>bytes||!notes.is_empty()&&notes.len()!=phones.len(){
            return Err("E_CAPACITY: split the utterance at an explicit phrase boundary or align each sung phone".into())
        }
        let locale=q["language"].as_str().ok_or("E_SCOPE: explicit or automatic phrase language")?;
        if !locale.is_empty()&&!languages.values().any(|v|*v==locale){return Err("E_SCOPE: language outside acquired inventory".into())}
        for id in phones{
            let lang=languages.get(&id.as_u64().ok_or("E_TYPE: explicit phone")?).ok_or("E_SCOPE: phone outside acquired inventory")?;
            if locale.is_empty()||*lang!=locale{return Err("E_SCOPE: corrections require one matching inventory language".into())}
        }
        let mut duration=0usize;
        for note in notes{
            let _hz=note["frequency_hz"].as_f64().filter(|v|v.is_finite()&&*v>=1.&&*v<=rate as f64/2.).ok_or("E_RANGE: pitched note")?;
            let n=usize::try_from(note["samples"].as_u64().filter(|n|*n>0).ok_or("E_RANGE: pitched duration")?)?;
            duration=duration.checked_add(n).filter(|v|*v<=samples).ok_or("E_CAPACITY: phrase note timeline")?;
        }
        if planning{
            let reply=self.invoke_metered(&json!({"operation":"plan/voice","seed":seed,"inputs":{
                "instruction":text,"revision":self.source.revision(),"seed":seed,"phones":phones,"notes":notes}}),b,cancel.clone())?;
            if reply["revision"]!=self.source.revision()||reply["namespace"]!=self.source.namespace(){
                return Err("E_STALE: Voice plan revision".into())
            }
            let plan=&reply["result"];
            let clock=&plan["timeline"];
            let end=clock["end"].as_u64().filter(|n|*n>0&&*n<=samples as u64).ok_or("E_CAPACITY: acquired Voice plan clock")?;
            let units=clock["segments"].as_array().filter(|v|!v.is_empty()&&v.len()<=capacity).ok_or("E_CAPACITY: acquired Voice plan inventory")?;
            let mut cursor=0;
            for segment in units{
                let next=segment["end"].as_u64().filter(|n|*n>cursor&&*n<=end).ok_or("E_INTEGRITY: acquired Voice plan timing")?;
                if segment["start"]!=cursor||!segment["phone"].as_u64().is_some_and(|id|languages.contains_key(&id)){
                    return Err("E_INTEGRITY: acquired Voice plan coverage".into())
                }
                cursor=next;
            }
            if cursor!=end{return Err("E_INCOMPLETE: acquired Voice plan coverage".into())}
            let output=json!({"revision":self.source.revision(),"sampleRate":rate,"frames":end,
                "phoneCount":units.len(),"planOnly":true,"speechQualityVerified":false});
            b.output(&output)?;return Ok(output)
        }
        let input=json!({"instruction":text,"revision":self.source.revision(),"seed":seed,"phones":phones,"notes":notes,
            "visualKnowledge":q["knowledge"]});
        let response=self.invoke_metered(&json!({"operation":"produce/voice","seed":seed,"inputs":input}),b,cancel.clone())?;
        if response["revision"]!=self.source.revision()||response["namespace"]!=self.source.namespace(){return Err("E_STALE: Voice source".into())}
        self.check_output_retention(&response["dependencies"],"export",&cancel)?;
        let result=&response["result"];
        let payload=&result["objects"][1]["payload"];
        let conditioning=condition.map(|pin|condition_proof::receipt(pin,&q["knowledge"],&payload["knowledge"])).transpose()?;
        let timeline=&payload["timeline"];
        let end=usize::try_from(timeline["end"].as_u64().ok_or("E_INCOMPLETE: phrase clock")?)?;
        let segments=timeline["segments"].as_array().filter(|v|!v.is_empty()&&v.len()<=capacity).ok_or("E_SHAPE: phrase timeline")?;
        if end==0||end>samples||(!notes.is_empty()&&end!=duration)||payload["instruction"]!=text||
            !phones.is_empty()&&segments.len()!=phones.len()||result["objects"][0]["payload"]["sampleRate"]!=rate{
            return Err("E_INTEGRITY: completed vocal phrase changed instruction, duration or clock".into())
        }
        let language=if phones.is_empty(){operative::field(&payload["pronunciation"],"language")?}else{locale};
        if !locale.is_empty()&&locale!=language{return Err("E_INCONCLUSIVE: acquired pronunciation returned a different language".into())}
        let mut cursor=0;
        for (i,segment) in segments.iter().enumerate(){
            b.charge(64,0)?;
            let id=segment["phone"].as_u64().ok_or("E_TYPE: timed phone")?;
            let next=usize::try_from(segment["end"].as_u64().ok_or("E_SHAPE: segment end")?)?;
            if segment["start"]!=cursor||next<=cursor||next>end||languages.get(&id).copied()!=Some(language)||
                !phones.is_empty()&&phones[i]!=id||!notes.is_empty()&&notes[i]["samples"]!=next-cursor{
                return Err("E_INTEGRITY: rendered segment language, timing or phone correction".into())
            }
            cursor=next;
        }
        if cursor!=end{return Err("E_INCOMPLETE: uncovered vocal frames".into())}
        let artifact=&result["artifacts"][0];
        let raw=artifact["bytes"].get("nativeBytes").unwrap_or(&artifact["bytes"]).as_array().filter(|v|artifact["mime"]=="audio/wav"&&v.len()>=44)
            .ok_or("E_TYPE: actual exported vocal WAV required")?;
        let held=(raw.len()as u64).checked_mul(64).and_then(|n|n.checked_add(65536))
            .filter(|n|*n<=b.limits.memory_bytes/2).ok_or("E_RESOURCE_EXHAUSTED: voiced phrase readback")?;
        let _held=self.reserve_external(held)?;
        b.charge(raw.len()as u64*24,0)?;
        let wave=raw.iter().map(|v|v.as_u64().filter(|n|*n<=255).map(|v|v as u8).ok_or("E_TYPE: phrase byte")).collect::<std::result::Result<Vec<_>,_>>()?;
        if artifact["sha256"]!=format!("{:x}",Sha256::digest(&wave)){return Err("E_INTEGRITY: changed phrase WAV".into())}
        let mut reader=hound::WavReader::new(std::io::Cursor::new(wave))?;
        let spec=reader.spec();let channels=spec.channels as usize;
        if spec.sample_format!=hound::SampleFormat::Int||!matches!(spec.bits_per_sample,16|24|32)||
            spec.sample_rate as usize!=rate||!(1..=8).contains(&channels)||reader.duration()as usize!=end{
            return Err("E_INTEGRITY: exported vocal PCM and timed phrase differ".into())
        }
        let mut pcm=Vec::new();let mut power=vec![0.;segments.len()];let mut k=0;
        let mut saturated=0usize;
        let review=q["reviewTransition"]==true;
        if review&&payload["notes"]!=q["notes"]{return Err("E_INTEGRITY: changed Voice notes".into())}
        for (i,item) in reader.samples::<i32>().enumerate(){
            if i%1024==0{b.check()?;}
            let sample=item?;
            let code=pcm24(sample,spec.bits_per_sample)?;
            if review&&(i64::from(sample).abs()>=(1i64<<(spec.bits_per_sample-1))-1||code.abs()>=8388607){saturated+=1;}
            if i/channels>=end{return Err("E_SHAPE: extra phrase data".into())}
            if segments[k]["end"]==i/channels{k+=1;}
            power[k]+=(code as f64/8388608.).powi(2);pcm.push(code);
        }
        if pcm.len()!=end*channels{return Err("E_INCOMPLETE: vocal waveform truncated".into())}
        let rms=power.into_iter().zip(segments).map(|(x,s)|{
            let frames=s["end"].as_u64().unwrap_or(0)-s["start"].as_u64().unwrap_or(0);
            libm::sqrt(x/(frames as f64*channels as f64))
        }).collect::<Vec<_>>();
        let pitches=observe_notes(&pcm,rate,channels,segments,notes,b)?;
        let mut output=json!({"revision":self.source.revision(),"sampleRate":rate,"channels":channels,
            "noteObservations":pitches,
            "language":language,"explicitCorrection":!phones.is_empty(),"timeline":timeline,"segmentRms":rms,
            "wavSha256":artifact["sha256"],"pcm24":pcm,"intelligibility":"unverified","canonicalIdentity":null});
        if let Some(receipt)=conditioning{output["vocalConditionReadback"]=receipt;}
        if review{output["saturated"]=json!(saturated);}
        b.output(&output)?;Ok(output)
    }
}

// Observe a fixed central window independently of the intended frequency.
// Abstain on short segments, silence, irregular periods and exhausted work.
// A correct pitch cannot certify the lyric or the singer.
fn observe_notes(pcm:&[i32],rate:usize,channels:usize,segments:&[Value],notes:&[Value],b:&mut Budget<'_>)->Result<Vec<Value>>{
    let mut report=Vec::new();
    if notes.is_empty(){return Ok(report)}
    let start_work=b.work;
    let allowance=b.limits.work.saturating_sub(start_work)/4;
    for (segment,note) in segments.iter().zip(notes){
        b.charge(96,0)?;
        let target=note["frequency_hz"].as_f64().ok_or("E_TYPE: requested note")?;
        let start=usize::try_from(segment["start"].as_u64().ok_or("E_TYPE: initial frame")?)?;
        let end=usize::try_from(segment["end"].as_u64().ok_or("E_TYPE: final frame")?)?;
        let n=(end-start).min(rate.saturating_mul(60)/1000);
        let offset=start+(end-start-n)/2;
        let mut row=json!({"targetHz":target,"start":offset,"frames":n,"observedHz":null,"errorCents":null});
        let needed=64u64.saturating_mul(n as u64).saturating_add((rate as u64/65).saturating_mul(4*n as u64+12));
        if !(8000..=48000).contains(&rate)||!(65.0..=1200.0).contains(&target){
            row["state"]=json!("outside-search-range");
        }else if n/2<=rate/65{
            row["state"]=json!("too-short");
        }else if b.work.saturating_sub(start_work).saturating_add(needed)>allowance{
            row["state"]=json!("insufficient-work");
        }else{
            b.charge(n as u64*(4*channels as u64+6),0)?;
            let window=&pcm[offset*channels..(offset+n)*channels];
            let mut energy=[0f64;8];
            for frame in window.chunks_exact(channels){
                for (i,sample) in frame.iter().enumerate(){energy[i]+=(*sample as f64).powi(2);}
            }
            let ch=(0..channels).max_by(|a,z|energy[*a].total_cmp(&energy[*z])).ok_or("E_TYPE: Voice channel")?;
            let samples=window.chunks_exact(channels).map(|frame|frame[ch]as f64/8388608.).collect::<Vec<_>>();
            row["channel"]=json!(ch);
            if let Some(hz)=crate::native_independent_metrics::vocal_period(&samples,rate as u64,b)?{
                row["state"]=json!("periodic");row["observedHz"]=json!(hz);
                row["errorCents"]=json!(1200.*libm::log2(hz/target));
            }else{row["state"]=json!("no-clear-period");}
        }
        report.push(row);
    }
    Ok(report)
}
