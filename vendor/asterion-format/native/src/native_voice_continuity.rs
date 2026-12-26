//! Compact closure between actual rendered phrases. Exact scalar moment bits
//! and the original chosen output hash survive the existing phrase journal;
//! cumulative voice state is never re-estimated from raw prior recordings.
use super::*;
use super::causal_moments::VoiceMoments;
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
    moments:VoiceMoments,recent:Option<VoiceMoments>,root:String,revision:String,ordinal:u64,digest:Option<String>,
}
impl State{
    pub(super) fn open(q:&Value,revision:&str,rate:u32)->Result<Option<Self>>{
        let Some(stream)=q.get("continuity")else{return Ok(None);};
        if stream["policy"]!=POLICY{return Err("E_SCOPE: Voice continuity policy".into());}
        let root=operative::field(stream,"root")?;
        if !sha(root)||!sha(revision){return Err("E_TYPE: Voice continuity work binding".into());}
        let ordinal=stream["phrase"].as_u64().ok_or("E_CLOCK: Voice phrase continuity ordinal")?;
        let Some(previous)=stream.get("previous")else{
            if ordinal!=0{return Err("E_CLOCK: missing actual preceding Voice state".into());}
            return Ok(Some(Self{moments:VoiceMoments::new(rate)?,recent:None,root:root.into(),revision:revision.into(),ordinal,digest:None}));
        };
        let body=&previous["body"];
        if ordinal==0||body["schema"]!=POLICY||body["revision"]!=revision||body["root"]!=root||
            body["nextPhrase"]!=ordinal||body["rate"]!=rate||previous["digest"]!=operative::digest(DOMAIN,body)?||
            body["lastWavSha256"].as_str().is_none_or(|v|!sha(v))||body["measuredChannel"]!=0{
            return Err("E_INTEGRITY: exact preceding Voice state".into());
        }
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
        Ok(Some(Self{moments:VoiceMoments::restore(rate,frames,moments)?,recent,root:root.into(),revision:revision.into(),ordinal,
            digest:Some(operative::field(previous,"digest")?.into())}))
    }
    pub(super) fn features(&self)->Option<Value>{
        // Training's real observed prefix has the temporal extent of an
        // original phrase. Never average an hours-long audiobook or song
        // into one immutable performance; its latest actual phrase supplies
        // the same eight-coordinate observation law. The cumulative prior
        // remains signed and available without reinterpreting a speaker.
        self.recent.as_ref().unwrap_or(&self.moments).features().map(|v|json!(v))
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
        }
        b.charge(used.get(),0)?;
        let last_hash=format!("{:x}",pcm_hash.finalize());
        let body=json!({"schema":POLICY,"root":self.root,"revision":self.revision,"nextPhrase":self.ordinal.checked_add(1).ok_or("E_LIMIT: Voice phrase ordinal")?,
            "rate":self.moments.rate,"observedFrames":self.moments.frames,"measuredChannel":0,
            "moments":self.moments.values().map(bits),"lastWavSha256":wav,"lastPcmSha256":last_hash,
            "recentPhrase":{"frames":recent.frames,"moments":recent.values().map(bits),"pcmSha256":last_hash},
            "claimsCanonicalIdentity":false});
        Ok(json!({"digest":operative::digest(DOMAIN,&body)?,"body":body}))
    }
}
