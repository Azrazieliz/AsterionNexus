//! Compact closure between actual rendered phrases. Exact scalar moment bits
//! and the original chosen output hash survive the existing phrase journal;
//! cumulative voice state is never re-estimated from raw prior recordings.
use super::*;
use super::causal_moments::{VoiceMoments,VoiceTail,TAIL_POLICY};
pub(super) const POLICY:&str="asterion.voice-causal-continuity/1";
const DOMAIN:&str="native-voice-causal-history";
fn bits(v:f64)->String{format!("{:016x}",v.to_bits())}
fn number(v:&Value)->Result<f64>{
    let s=v.as_str().filter(|s|s.len()==16&&s.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')))
        .ok_or("E_TYPE: exact Voice continuity moment")?;
    let n=f64::from_bits(u64::from_str_radix(s,16)?);
    if !n.is_finite(){return Err("E_NUMERIC: Voice continuity moment".into());}Ok(n)
}
fn sha(s:&str)->bool{s.len()==64&&s.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f'))}
pub(super) struct State{
    moments:VoiceMoments,recent:Option<VoiceMoments>,tail:Option<VoiceTail>,tail_enabled:bool,root:String,revision:String,ordinal:u64,digest:Option<String>,knowledge_digest:Option<String>,
}
impl State{
    pub(super) fn open(q:&Value,revision:&str,rate:u32,tail_enabled:bool)->Result<Option<Self>>{
        let Some(stream)=q.get("continuity")else{return Ok(None);};
        if stream["policy"]!=POLICY{return Err("E_SCOPE: Voice continuity policy".into());}
        let root=operative::field(stream,"root")?;
        if !sha(root)||!sha(revision){return Err("E_TYPE: Voice continuity work binding".into());}
        let ordinal=stream["phrase"].as_u64().ok_or("E_CLOCK: Voice phrase continuity ordinal")?;
        let knowledge_digest=if q.get("knowledgeContinuityPolicy").is_some(){
            Some(operative::digest("voice-causal-selected-knowledge",&json!([q["requiredVocalSource"],q["knowledge"]]))?)
        }else{None};
        let lexical=q.get("lexicalContinuation");
        if let Some(row)=lexical{
            if row["policy"]!=super::lexical::POLICY||row.as_object().is_none_or(|v|v.len()!=2)||!row["previousText"].is_string(){return Err("E_SCOPE: exact prior-only lexical Voice context".into())}
        }
        let Some(previous)=stream.get("previous")else{
            if lexical.is_some_and(|v|v["previousText"]!=""){return Err("E_EVIDENCE: first phrase has no previous text".into())}
            if ordinal!=0{return Err("E_CLOCK: missing actual preceding Voice state".into());}
            return Ok(Some(Self{moments:VoiceMoments::new(rate)?,recent:None,tail:None,tail_enabled,root:root.into(),revision:revision.into(),ordinal,digest:None,knowledge_digest}));
        };
        let body=&previous["body"];
        if ordinal==0||body["schema"]!=POLICY||body["revision"]!=revision||body["root"]!=root||
            body["nextPhrase"]!=ordinal||body["rate"]!=rate||previous["digest"]!=operative::digest(DOMAIN,body)?||
            body["lastWavSha256"].as_str().is_none_or(|v|!sha(v))||body["measuredChannel"]!=0{
            return Err("E_INTEGRITY: exact preceding Voice state".into());
        }
        if body.get("selectedKnowledgeDigest").and_then(Value::as_str)!=knowledge_digest.as_deref(){
            return Err("E_INTEGRITY: exact preceding selected Voice Knowledge changed".into())
        }
        if let Some(row)=lexical{
            if body["lexicalContinuationPolicy"]!=super::lexical::POLICY||body["lastTextDigest"]!=operative::digest("voice-lexical-text",&row["previousText"])?{
                return Err("E_INTEGRITY: previous exact delivered lexical context changed".into())
            }
        }else if body.get("lexicalContinuationPolicy").is_some(){return Err("E_SCOPE: retained lexical Voice route changed".into())}
        let frames=body["observedFrames"].as_u64().filter(|n|*n>0).ok_or("E_CLOCK: actual preceding Voice samples")?;
        let values=body["moments"].as_array().filter(|a|a.len()==10).ok_or("E_TYPE: Voice moment extent")?;
        let mut moments=[0.;10];for(i,v)in values.iter().enumerate(){moments[i]=number(v)?;}
        // Old exact journal bodies have only cumulative statistics; retain
        // their original conditioning on resume. New bodies carry the most
        // recent independently delivered phrase's exact moments separately.
        let recent=if let Some(row)=body.get("recentPhrase"){
            if row["pcmSha256"]!=body["lastPcmSha256"]||row["pcmSha256"].as_str().is_none_or(|v|!sha(v)){
                return Err("E_INTEGRITY: actual recent Voice phrase binding".into());
            }
            let n=row["frames"].as_u64().filter(|n|*n>0&&*n<=frames).ok_or("E_CLOCK: recent observed Voice frames")?;
            let a=row["moments"].as_array().filter(|a|a.len()==10).ok_or("E_TYPE: recent Voice moment extent")?;
            let mut last=[0.;10];for(i,v)in a.iter().enumerate(){last[i]=number(v)?;}
            Some(VoiceMoments::restore(rate,n,last)?)
        }else{None};
        let tail=if tail_enabled{
            let recent=recent.as_ref().ok_or("E_INCOMPLETE: observed recent Voice tail phrase")?;
            let row=&body["recentTail"];
            if row["policy"]!=TAIL_POLICY||row["pcmSha256"]!=body["lastPcmSha256"]||row["frames"]!=recent.frames{
                return Err("E_INTEGRITY: exact recent Voice tail binding".into())
            }
            let a=row["values"].as_array().filter(|v|v.len()==8).ok_or("E_TYPE: actual causal Voice tail state")?;
            let mut values=[0.;8];for(i,v)in a.iter().enumerate(){values[i]=number(v)?;}
            Some(VoiceTail::restore(rate,recent.frames,values)?)
        }else{
            if body.get("recentTail").is_some(){return Err("E_SCOPE: historical Voice continuity contains a new tail".into())}None
        };
        Ok(Some(Self{moments:VoiceMoments::restore(rate,frames,moments)?,recent,tail,tail_enabled,root:root.into(),revision:revision.into(),ordinal,
            digest:Some(operative::field(previous,"digest")?.into()),knowledge_digest}))
    }
    pub(super) fn features(&self)->Option<Value>{
        // Training's real observed prefix has the temporal extent of an
        // original phrase. Never average an hours-long audiobook or song
        // into one immutable performance; its latest actual phrase supplies
        // the same eight-coordinate observation law. The cumulative prior
        // remains signed and available without reinterpreting a speaker.
        VoiceTail::combined(self.recent.as_ref().unwrap_or(&self.moments),self.tail.as_ref()).map(|v|json!(v))
    }
    pub(super) fn condition_receipt(&self)->Result<Option<Value>>{
        let Some(features)=self.features()else{return Ok(None);};
        let mut receipt=json!({"policy":POLICY,"observedFrames":self.moments.frames,"previousDigest":self.digest,
            "conditionDigest":operative::digest("voice-causal-condition",&features)?,
            "claimsCanonicalIdentity":false,"usesFutureTarget":false});
        if let Some(recent)=&self.recent{
            receipt["conditionScope"]=json!("most-recent-actual-phrase");
            receipt["conditionFrames"]=json!(recent.frames);
        }
        if self.tail_enabled{receipt["tailPolicy"]=json!(TAIL_POLICY);}
        if let Some(digest)=&self.knowledge_digest{receipt["selectedKnowledgeDigest"]=json!(digest);}
        Ok(Some(receipt))
    }
    pub(super) fn delivered(mut self,result:&Value,b:&mut Budget<'_>)->Result<Value>{
        let channels=usize::try_from(result["channels"].as_u64().filter(|v|*v>0).ok_or("E_SHAPE: causal Voice channels")?)?;
        let frames=usize::try_from(result["timeline"]["end"].as_u64().filter(|v|*v>0).ok_or("E_CLOCK: causal Voice delivered frames")?)?;
        let count=frames.checked_mul(channels).ok_or("E_LIMIT: causal Voice delivered PCM")?;
        let pcm=result["pcm24"].as_array().filter(|v|v.len()==count).ok_or("E_INTEGRITY: causal Voice actual delivered PCM")?;
        let wav=operative::field(result,"wavSha256")?;
        if !sha(wav)||result["sampleRate"]!=self.moments.rate{return Err("E_CLOCK: causal Voice delivered source".into());}
        let used=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
        let charge=|w|{
            b.check()?;let next=used.get().checked_add(w).ok_or("E_LIMIT: causal Voice readback work")?;
            if next>remaining{return Err("E_RESOURCE_EXHAUSTED: causal Voice readback".into());}used.set(next);Ok(())
        };
        let mut pcm_hash=Sha256::new();
        let mut recent=VoiceMoments::new(self.moments.rate)?;
        let mut tail=if self.tail_enabled{Some(VoiceTail::new(self.moments.rate)?)}else{None};
        for row in pcm.chunks_exact(channels){
            charge(channels as u64*4)?;
            let mut first=0.;
            for(i,v)in row.iter().enumerate(){
                let code=v.as_i64().filter(|n|(-8388608..8388608).contains(n)).ok_or("E_TYPE: causal Voice PCM24")? as i32;
                pcm_hash.update(&code.to_le_bytes()[..3]);
                if i==0{first=code as f64/8388608.;}
            }
            // Actual first channel is stable under chunking and avoids
            // destructive stereo folding. The independent physical identity
            // callback is never replaced by these anonymous moments.
            self.moments.append(first,&charge)?;
            recent.append(first,&charge)?;
            if let Some(state)=&mut tail{state.append(first,&recent,&charge)?;}
        }
        b.charge(used.get(),0)?;
        let last_hash=format!("{:x}",pcm_hash.finalize());
        let mut body=json!({"schema":POLICY,"root":self.root,"revision":self.revision,"nextPhrase":self.ordinal.checked_add(1).ok_or("E_LIMIT: Voice phrase ordinal")?,
            "rate":self.moments.rate,"observedFrames":self.moments.frames,"measuredChannel":0,
            "moments":self.moments.values().map(bits),"lastWavSha256":wav,"lastPcmSha256":last_hash,
            "recentPhrase":{"frames":recent.frames,"moments":recent.values().map(bits),"pcmSha256":last_hash},
            "claimsCanonicalIdentity":false});
        if let Some(digest)=&self.knowledge_digest{body["selectedKnowledgeDigest"]=json!(digest);}
        if let Some(lexical)=result.get("lexicalContinuation"){
            if lexical["policy"]!=super::lexical::POLICY||lexical["currentTextDigest"].as_str().is_none_or(|v|!sha(v))||lexical["usesFutureTarget"]!=false{return Err("E_INTEGRITY: selected delivered lexical receipt".into())}
            body["lexicalContinuationPolicy"]=json!(super::lexical::POLICY);body["lastTextDigest"]=lexical["currentTextDigest"].clone();
        }
        if let Some(state)=tail{body["recentTail"]=json!({"policy":TAIL_POLICY,"frames":state.frames,"values":state.values().map(bits),"pcmSha256":last_hash});}
        Ok(json!({"digest":operative::digest(DOMAIN,&body)?,"body":body}))
    }
}
