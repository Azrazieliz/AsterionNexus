//! Compact closure between actual rendered phrases. Exact scalar moment bits
//! and the original chosen output hash survive the existing phrase journal;
//! cumulative voice state is never re-estimated from raw prior recordings.
use super::*;
use super::causal_moments::{VoiceMoments,VoiceTail,TAIL_POLICY};
pub(super) const POLICY:&str="asterion.voice-causal-continuity/1";
pub(super) const PAUSE_POLICY:&str="asterion.voice-observed-pause-conditioning/1";
pub(super) const DIALOGUE_JOIN:&str="asterion.voice-global-dialogue-boundary/1";
const DOMAIN:&str="native-voice-causal-history";
fn bits(v:f64)->String{format!("{:016x}",v.to_bits())}
fn number(v:&Value)->Result<f64>{
    let s=v.as_str().filter(|s|s.len()==16&&s.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')))
        .ok_or("E_TYPE: exact Voice continuity moment")?;
    let n=f64::from_bits(u64::from_str_radix(s,16)?);
    if !n.is_finite(){return Err("E_NUMERIC: Voice continuity moment".into());}Ok(n)
}
fn sha(s:&str)->bool{s.len()==64&&s.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f'))}
/// The immediately adjacent *delivered* dialogue phrase may belong to a
/// different actor. Only its endpoint moments participate in this comparison;
/// the actor's independent voice conditioning remains unchanged.
fn global_join(q:&Value,stream:&Value,root:&str,revision:&str,rate:u32)->Result<Option<(u64,Option<super::phrase_join::Tail>,Value)>>{
    let Some(row)=stream.get("dialogueJoin")else{return Ok(None)};
    let context=&q["dialogueContext"];
    let ordinal=context["ordinal"].as_u64().ok_or("E_CLOCK: global dialogue join ordinal")?;
    let pause=row["pauseFrames"].as_u64().ok_or("E_CLOCK: actual global dialogue pause")?;
    let dialogue=operative::field(context,"root")?;
    if row["policy"]!=DIALOGUE_JOIN||stream.get("join").is_some()||context["policy"]!=super::lexical::DIALOGUE_POLICY||
        context["speakerRoot"]!=root||context["speakerOrdinal"]!=stream["phrase"]||!sha(dialogue)||!sha(operative::field(context,"previousChain")?)||
        row.as_object().is_none_or(|v|v.len()!=if ordinal==0{2}else{3}){return Err("E_SCOPE: exact global dialogue join".into())}
    let mut stamp=json!({"policy":DIALOGUE_JOIN,"dialogueRoot":dialogue,"ordinal":ordinal,"entryChain":context["previousChain"],"pauseFrames":pause});
    if ordinal==0{
        if pause!=0||row.get("previous").is_some()||stream.get("previous").is_some(){return Err("E_CLOCK: first global dialogue boundary".into())}
        return Ok(Some((0,None,stamp)))
    }
    let prior=row.get("previous").ok_or("E_CLOCK: actual adjacent dialogue phrase")?;
    let body=&prior["body"];let previous=&body["dialogueBoundary"];
    if prior["digest"]!=operative::digest(DOMAIN,body)?||body["schema"]!=POLICY||body["revision"]!=revision||body["rate"]!=rate||
        previous["policy"]!=DIALOGUE_JOIN||previous["dialogueRoot"]!=dialogue||
        previous["ordinal"].as_u64().and_then(|v|v.checked_add(1))!=Some(ordinal)||
        body["root"].as_str().is_none_or(|s|!sha(s))||body["lastPcmSha256"].as_str().is_none_or(|s|!sha(s)){
        return Err("E_INTEGRITY: immediately preceding delivered dialogue endpoint".into())
    }
    if body["root"]==root&&stream.get("previous")!=Some(prior){return Err("E_INTEGRITY: same actor adjacent endpoint differs".into())}
    let recent=&body["recentPhrase"];
    let frames=recent["frames"].as_u64().filter(|v|*v>0).ok_or("E_CLOCK: previous dialogue phrase frames")?;
    if recent["pcmSha256"]!=body["lastPcmSha256"]{return Err("E_INTEGRITY: previous dialogue PCM endpoint".into())}
    let tail=super::phrase_join::restore(&body["joinTail"],rate,frames,operative::field(body,"lastPcmSha256")?)?;
    stamp["previousStateDigest"]=prior["digest"].clone();
    Ok(Some((pause,Some(tail),stamp)))
}
pub(super) struct State{
    moments:VoiceMoments,recent:Option<VoiceMoments>,tail:Option<VoiceTail>,tail_enabled:bool,root:String,revision:String,ordinal:u64,digest:Option<String>,knowledge_digest:Option<String>,lexical_history:Option<(String,String)>,join_pause:Option<u64>,join_tail:Option<super::phrase_join::Tail>,acoustic_pause:Option<u64>,dialogue_join:Option<Value>,
}
impl State{
    pub(super) fn open(q:&Value,revision:&str,rate:u32,tail_enabled:bool)->Result<Option<Self>>{
        let Some(stream)=q.get("continuity")else{return Ok(None);};
        if stream["policy"]!=POLICY{return Err("E_SCOPE: Voice continuity policy".into());}
        let root=operative::field(stream,"root")?;
        if !sha(root)||!sha(revision){return Err("E_TYPE: Voice continuity work binding".into());}
        let ordinal=stream["phrase"].as_u64().ok_or("E_CLOCK: Voice phrase continuity ordinal")?;
        let global=global_join(q,stream,root,revision,rate)?;
        let join_pause=if let Some((pause,_,_))=&global{Some(*pause)}else if let Some(join)=stream.get("join"){
            if join["policy"]!=super::phrase_join::POLICY||join.as_object().is_none_or(|v|v.len()!=2){return Err("E_SCOPE: exact Voice join policy".into())}
            let pause=join["pauseFrames"].as_u64().ok_or("E_CLOCK: actual Voice join pause")?;
            if ordinal==0&&pause!=0{return Err("E_CLOCK: first Voice phrase has no preceding pause".into())}
            Some(pause)
        }else{None};
        let acoustic_pause=if let Some(row)=stream.get("acousticPause"){
            if row["policy"]!=PAUSE_POLICY||row.as_object().is_none_or(|v|v.len()!=2){return Err("E_SCOPE: exact Voice observed pause policy".into())}
            let n=row["frames"].as_u64().ok_or("E_CLOCK: exact delivered Voice pause")?;
            if global.is_none()&&join_pause.is_some_and(|v|v!=n){return Err("E_CLOCK: Voice join and acoustic pause disagree".into())}
            Some(n)
        }else{None};
        let knowledge_digest=if q.get("knowledgeContinuityPolicy").is_some(){
            Some(operative::digest("voice-causal-selected-knowledge",&json!([q["requiredVocalSource"],q["knowledge"]]))?)
        }else{None};
        let lexical=q.get("lexicalContinuation");
        let history=lexical.is_some_and(|row|row["policy"]==super::lexical::HISTORY_POLICY);
        if let Some(row)=lexical{
            if !matches!(row["policy"].as_str(),Some(super::lexical::POLICY|super::lexical::HISTORY_POLICY))||row.as_object().is_none_or(|v|v.len()!=2)||!row["previousText"].is_string(){return Err("E_SCOPE: exact prior-only lexical Voice context".into())}
        }
        let lexical_history=if history{Some((operative::field(lexical.unwrap(),"previousText")?.to_owned(),operative::field(q,"text")?.to_owned()))}else{None};
        let Some(previous)=stream.get("previous")else{
            if lexical.is_some_and(|v|v["previousText"]!=""){return Err("E_EVIDENCE: first phrase has no previous text".into())}
            if ordinal!=0{return Err("E_CLOCK: missing actual preceding Voice state".into());}
            let (join_tail,dialogue_join)=if let Some((_,tail,stamp))=global{(tail,Some(stamp))}else{(None,None)};
            return Ok(Some(Self{moments:VoiceMoments::new(rate)?,recent:None,tail:None,tail_enabled,root:root.into(),revision:revision.into(),ordinal,digest:None,knowledge_digest,lexical_history,join_pause,join_tail,acoustic_pause,dialogue_join}));
        };
        let body=&previous["body"];
        if acoustic_pause.is_some()!=(body["pauseConditioningPolicy"]==PAUSE_POLICY)||
            acoustic_pause.is_some()&&body["pauseBeforeFrames"].as_u64().is_none(){
            return Err("E_SCOPE: retained Voice pause conditioning route changed".into())
        }
        if ordinal==0||body["schema"]!=POLICY||body["revision"]!=revision||body["root"]!=root||
            body["nextPhrase"]!=ordinal||body["rate"]!=rate||previous["digest"]!=operative::digest(DOMAIN,body)?||
            body["lastWavSha256"].as_str().is_none_or(|v|!sha(v))||body["measuredChannel"]!=0{
            return Err("E_INTEGRITY: exact preceding Voice state".into());
        }
        if body.get("selectedKnowledgeDigest").and_then(Value::as_str)!=knowledge_digest.as_deref(){
            return Err("E_INTEGRITY: exact preceding selected Voice Knowledge changed".into())
        }
        if let Some(row)=lexical{
            if body["lexicalContinuationPolicy"]!=row["policy"]{return Err("E_SCOPE: retained lexical Voice route changed".into())}
            if history{
                let prior=&body["lexicalHistory"];
                if prior["policy"]!=super::lexical::HISTORY_POLICY||prior["through"]!=ordinal||prior["text"]!=row["previousText"]||
                    prior["digest"]!=operative::digest("voice-lexical-history",&row["previousText"])?||
                    prior["capacity"].as_u64().is_none_or(|n|n==0)||prior.as_object().is_none_or(|v|v.len()!=5){
                    return Err("E_INTEGRITY: previous exact delivered lexical history changed".into())
                }
            }else if body.get("lexicalHistory").is_some()||body["lastTextDigest"]!=operative::digest("voice-lexical-text",&row["previousText"])?{
                return Err("E_INTEGRITY: previous exact delivered lexical context changed".into())
            }
        }else if body.get("lexicalContinuationPolicy").is_some()||body.get("lexicalHistory").is_some(){return Err("E_SCOPE: retained lexical Voice route changed".into())}
        let frames=body["observedFrames"].as_u64().filter(|n|*n>0).ok_or("E_CLOCK: actual preceding Voice samples")?;
        let values=body["moments"].as_array().filter(|a|a.len()==10).ok_or("E_TYPE: Voice moment extent")?;
        let mut moments=[0.;10];for(i,v)in values.iter().enumerate(){moments[i]=number(v)?;}
        // Old exact journal bodies have only cumulative statistics; retain
        // their original conditioning on resume. New bodies carry the most
        // recent independently delivered phrase's exact moments separately.
        let mut recent=if let Some(row)=body.get("recentPhrase"){
            if row["pcmSha256"]!=body["lastPcmSha256"]||row["pcmSha256"].as_str().is_none_or(|v|!sha(v)){
                return Err("E_INTEGRITY: actual recent Voice phrase binding".into());
            }
            let n=row["frames"].as_u64().filter(|n|*n>0&&*n<=frames).ok_or("E_CLOCK: recent observed Voice frames")?;
            let a=row["moments"].as_array().filter(|a|a.len()==10).ok_or("E_TYPE: recent Voice moment extent")?;
            let mut last=[0.;10];for(i,v)in a.iter().enumerate(){last[i]=number(v)?;}
            Some(VoiceMoments::restore(rate,n,last)?)
        }else{None};
        let mut tail=if tail_enabled{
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
        if global.is_some()!=body.get("dialogueBoundary").is_some(){return Err("E_SCOPE: retained dialogue boundary route changed".into())}
        if let Some((_,_,stamp))=&global{let old=&body["dialogueBoundary"];if old["dialogueRoot"]!=stamp["dialogueRoot"]||
            old["ordinal"].as_u64().zip(stamp["ordinal"].as_u64()).is_none_or(|(a,z)|a>=z){return Err("E_INTEGRITY: independent prior actor dialogue boundary".into())}}
        let own_join_tail=if join_pause.is_some(){
            let recent=recent.as_ref().ok_or("E_INCOMPLETE: actual previous Voice join phrase")?;
            Some(super::phrase_join::restore(&body["joinTail"],rate,recent.frames,operative::field(body,"lastPcmSha256")?)?)
        }else{if body.get("joinTail").is_some(){return Err("E_SCOPE: retained Voice join route changed".into())}None};
        let (join_tail,dialogue_join)=if let Some((_,tail,stamp))=global{(tail,Some(stamp))}else{(own_join_tail,None)};
        if let Some(n)=acoustic_pause{
            recent.as_mut().ok_or("E_INCOMPLETE: actual preceding Voice phrase for pause")?.silence(n,tail.as_mut())?;
        }
        Ok(Some(Self{moments:VoiceMoments::restore(rate,frames,moments)?,recent,tail,tail_enabled,root:root.into(),revision:revision.into(),ordinal,
            digest:Some(operative::field(previous,"digest")?.into()),knowledge_digest,lexical_history,join_pause,join_tail,acoustic_pause,dialogue_join}))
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
        if let Some(pause)=self.acoustic_pause{
            receipt["pauseConditioningPolicy"]=json!(PAUSE_POLICY);
            receipt["observedSilenceFrames"]=json!(pause);
            receipt["conditionScope"]=json!("most-recent-actual-phrase-and-exact-delivered-pause");
        }
        if self.tail_enabled{receipt["tailPolicy"]=json!(TAIL_POLICY);}
        if let Some(digest)=&self.knowledge_digest{receipt["selectedKnowledgeDigest"]=json!(digest);}
        Ok(Some(receipt))
    }
    pub(super) fn join_fit(&self,pcm:&[i32],channels:usize,wav:&str,b:&mut Budget<'_>)->Result<Option<Value>>{
        let Some(pause)=self.join_pause else{return Ok(None)};
        if channels==0||pcm.len()%channels!=0{return Err("E_SHAPE: actual Voice join samples".into())}
        Ok(Some(super::phrase_join::score(self.join_tail.as_ref(),pause,self.moments.rate,pcm.len()/channels,channels,wav,
            |i|Ok(i64::from(*pcm.get(i).ok_or("E_SHAPE: voice join sample")?)),b)?))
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
        if let Some(stamp)=self.dialogue_join{body["dialogueBoundary"]=stamp;}
        if let Some(pause)=self.acoustic_pause{body["pauseConditioningPolicy"]=json!(PAUSE_POLICY);body["pauseBeforeFrames"]=json!(pause);}
        if let Some(digest)=&self.knowledge_digest{body["selectedKnowledgeDigest"]=json!(digest);}
        if let Some(lexical)=result.get("lexicalContinuation"){
            if lexical["currentTextDigest"].as_str().is_none_or(|v|!sha(v))||lexical["usesFutureTarget"]!=false{return Err("E_INTEGRITY: selected delivered lexical receipt".into())}
            if let Some((prior,current))=&self.lexical_history{
                let capacity=usize::try_from(lexical["historyCapacity"].as_u64().filter(|n|*n>0).ok_or("E_MODEL: delivered Voice history capacity")?)?;
                let digest=operative::digest("voice-lexical-history",&json!(prior))?;
                let next=super::lexical::retain_history(prior,current,capacity)?;
                let next_digest=operative::digest("voice-lexical-history",&json!(next))?;
                if lexical["policy"]!=super::lexical::HISTORY_POLICY||lexical["previousTextDigest"]!=digest||
                    lexical["currentTextDigest"]!=operative::digest("voice-lexical-text",&json!(current))?||
                    lexical["nextHistoryDigest"]!=next_digest||lexical["nextHistoryBytes"]!=next.len(){
                    return Err("E_INTEGRITY: selected exact delivered lexical history".into())
                }
                body["lexicalHistory"]=json!({"policy":super::lexical::HISTORY_POLICY,"through":self.ordinal.checked_add(1).ok_or("E_LIMIT: Voice lexical history ordinal")?,
                    "capacity":capacity,"text":next,"digest":next_digest});
            }else if lexical["policy"]!=super::lexical::POLICY{return Err("E_SCOPE: original Voice lexical continuation".into())}
            body["lexicalContinuationPolicy"]=lexical["policy"].clone();body["lastTextDigest"]=lexical["currentTextDigest"].clone();
        }else if self.lexical_history.is_some(){return Err("E_INTEGRITY: missing selected lexical history receipt".into())}
        if let Some(state)=tail{body["recentTail"]=json!({"policy":TAIL_POLICY,"frames":state.frames,"values":state.values().map(bits),"pcmSha256":last_hash});}
        if let Some(pause)=self.join_pause{
            let sample=|i:usize|pcm.get(i).and_then(Value::as_i64).ok_or_else(||"E_TYPE: delivered Voice join PCM24".into());
            let fit=super::phrase_join::score(self.join_tail.as_ref(),pause,self.moments.rate,frames,channels,wav,sample,b)?;
            if result["phraseJoinFit"]!=fit{return Err("E_INTEGRITY: selected Voice phrase join readback".into())}
            body["joinTail"]=super::phrase_join::tail(self.moments.rate,frames,channels,&last_hash,sample,b)?;
        }
        Ok(json!({"digest":operative::digest(DOMAIN,&body)?,"body":body}))
    }
}
#[cfg(test)]
mod history_tests{
    use super::*;
    #[test]fn actual_pause_only_changes_condition_not_observed_phrase_history()->Result<()>{
        let stop=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let revision="b".repeat(64);let root="a".repeat(64);let wav="c".repeat(64);
        let q=json!({"continuity":{"policy":POLICY,"root":root,"phrase":0,"acousticPause":{"policy":PAUSE_POLICY,"frames":0}}});
        let state=State::open(&q,&revision,16000,true)?.unwrap();
        let pcm=(0..3200).map(|i|(2000000.*libm::sin(i as f64*0.11))as i32).collect::<Vec<_>>();
        let result=json!({"channels":1,"sampleRate":16000,"timeline":{"end":3200},"pcm24":pcm,"wavSha256":wav});
        let prior=state.delivered(&result,&mut b)?;
        let second=|pause|json!({"continuity":{"policy":POLICY,"root":root,"phrase":1,"previous":prior,"acousticPause":{"policy":PAUSE_POLICY,"frames":pause}}});
        let a=State::open(&second(0),&revision,16000,true)?.unwrap();
        let z=State::open(&second(16000),&revision,16000,true)?.unwrap();
        assert_eq!(a.moments.values().map(f64::to_bits),z.moments.values().map(f64::to_bits));
        let x=a.features().unwrap();let y=z.features().unwrap();
        assert!(y[6].as_f64().unwrap()<x[6].as_f64().unwrap()*0.01);
        assert_eq!(z.condition_receipt()?.unwrap()["observedSilenceFrames"],16000);
        assert_eq!(z.condition_receipt()?,State::open(&second(16000),&revision,16000,true)?.unwrap().condition_receipt()?);
        let next=z.delivered(&result,&mut b)?;assert_eq!(next["body"]["observedFrames"],6400);
        assert_eq!(next["body"]["recentPhrase"]["frames"],3200);
        let mut tampered=second(16000);tampered["continuity"].as_object_mut().unwrap().remove("acousticPause");
        assert!(State::open(&tampered,&revision,16000,true).is_err());Ok(())
    }
    #[test]fn join_uses_only_selected_delivered_pcm_and_restores_exact_endpoint()->Result<()>{
        let stop=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let revision="b".repeat(64);let root="a".repeat(64);let wav="c".repeat(64);
        let q=json!({"continuity":{"policy":POLICY,"root":root,"phrase":0,"join":{"policy":super::super::phrase_join::POLICY,"pauseFrames":0}}});
        let state=State::open(&q,&revision,16_000,false)?.unwrap();
        let pcm=vec![2_000_000i32;120];
        let fit=state.join_fit(&pcm,1,&wav,&mut b)?.unwrap();
        let result=json!({"channels":1,"sampleRate":16000,"timeline":{"end":120},"pcm24":pcm,"wavSha256":wav,"phraseJoinFit":fit});
        let mut changed=result.clone();changed["phraseJoinFit"]["error"]=json!(99.);
        assert!(State::open(&q,&revision,16000,false)?.unwrap().delivered(&changed,&mut b).is_err());
        let prior=state.delivered(&result,&mut b)?;
        let mut second=json!({"continuity":{"policy":POLICY,"root":root,"phrase":1,"previous":prior,"join":{"policy":super::super::phrase_join::POLICY,"pauseFrames":0}}});
        let state=State::open(&second,&revision,16000,false)?.unwrap();
        let fit=state.join_fit(&pcm,1,&wav,&mut b)?.unwrap();
        assert_eq!(fit["error"],0.);assert_eq!(fit["mode"],"direct");
        second["continuity"].as_object_mut().unwrap().remove("join");
        assert!(State::open(&second,&revision,16000,false).is_err());Ok(())
    }
    #[test]fn real_delivered_lexical_suffix_survives_multiple_phrases_and_rejects_changed_context()->Result<()>{
        let stop=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let revision="b".repeat(64);let root="a".repeat(64);let capacity=128;let mut prior=String::new();let mut retained:Option<Value>=None;
        for (ordinal,text) in ["First original phrase.","Second original phrase.","Final original phrase."].iter().enumerate(){
            let mut q=json!({"text":text,"continuity":{"policy":POLICY,"root":root,"phrase":ordinal},
                "lexicalContinuation":{"policy":super::super::lexical::HISTORY_POLICY,"previousText":prior}});
            if let Some(previous)=&retained{q["continuity"]["previous"]=previous.clone();}
            let state=State::open(&q,&revision,16_000,false)?.unwrap();
            let next=super::super::lexical::retain_history(&prior,text,capacity)?;
            let result=json!({"channels":1,"sampleRate":16000,"timeline":{"end":3},"pcm24":[100,200,-100],
                "wavSha256":"d".repeat(64),"lexicalContinuation":{
                    "policy":super::super::lexical::HISTORY_POLICY,"historyCapacity":capacity,"usesFutureTarget":false,
                    "currentTextDigest":operative::digest("voice-lexical-text",&json!(text))?,
                    "previousTextDigest":operative::digest("voice-lexical-history",&json!(prior))?,
                    "nextHistoryDigest":operative::digest("voice-lexical-history",&json!(next))?,"nextHistoryBytes":next.len()
                }});
            retained=Some(state.delivered(&result,&mut b)?);
            let history=&retained.as_ref().unwrap()["body"]["lexicalHistory"];
            assert_eq!(history["text"],next);assert_eq!(history["through"],ordinal+1);
            prior=next;
        }
        assert!(prior.contains("First original phrase."));assert!(prior.contains("Second original phrase."));
        let q=json!({"text":"Another","continuity":{"policy":POLICY,"root":root,"phrase":3,"previous":retained},
            "lexicalContinuation":{"policy":super::super::lexical::HISTORY_POLICY,"previousText":"unobserved"}});
        assert!(State::open(&q,&revision,16000,false).is_err());
        let limited=super::super::lexical::retain_history("earlier words","été fin",66)?;
        assert!("earlier words\nété fin".ends_with(&limited));
        assert!(super::super::lexical::instruction(&limited,"", &Value::Null,66)?==limited);
        Ok(())
    }
    #[test]fn global_dialogue_boundary_is_actual_adjacent_actor_not_voice_condition()->Result<()>{
        let stop=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let revision="b".repeat(64);let first="a".repeat(64);let second="c".repeat(64);let dialogue="d".repeat(64);
        let wav="e".repeat(64);let chain="f".repeat(64);
        let q=json!({"dialogueContext":{"policy":super::super::lexical::DIALOGUE_POLICY,"root":dialogue,"ordinal":0,"speakerRoot":first,"speakerOrdinal":0,"previousChain":dialogue},
            "continuity":{"policy":POLICY,"root":first,"phrase":0,"dialogueJoin":{"policy":DIALOGUE_JOIN,"pauseFrames":0}}});
        let state=State::open(&q,&revision,16000,false)?.unwrap();
        let pcm=vec![2_000_000i32;120];let fit=state.join_fit(&pcm,1,&wav,&mut b)?.unwrap();
        let prior=state.delivered(&json!({"channels":1,"sampleRate":16000,"timeline":{"end":120},"pcm24":pcm,"wavSha256":wav,"phraseJoinFit":fit}),&mut b)?;
        let mut q=json!({"dialogueContext":{"policy":super::super::lexical::DIALOGUE_POLICY,"root":dialogue,"ordinal":1,"speakerRoot":second,"speakerOrdinal":0,"previousChain":chain},
            "continuity":{"policy":POLICY,"root":second,"phrase":0,"dialogueJoin":{"policy":DIALOGUE_JOIN,"pauseFrames":0,"previous":prior}}});
        let state=State::open(&q,&revision,16000,false)?.unwrap();
        assert!(state.features().is_none(),"adjacent actor must never condition a new voice");
        let zero=vec![0i32;120];let bad=state.join_fit(&zero,1,&wav,&mut b)?.unwrap();let good=state.join_fit(&pcm,1,&wav,&mut b)?.unwrap();
        assert_eq!(good["mode"],"direct");assert_eq!(good["priorPcmSha256"],prior["body"]["lastPcmSha256"]);
        assert_eq!(super::super::phrase_join::comparison(Some(&bad),Some(&good)),(true,true));
        q["continuity"]["dialogueJoin"]["pauseFrames"]=json!(100);
        let after=State::open(&q,&revision,16000,false)?.unwrap().join_fit(&zero,1,&wav,&mut b)?.unwrap();
        assert_eq!(after["mode"],"after-pause");assert_eq!(after["error"],0.);
        q["dialogueContext"]["ordinal"]=json!(2);assert!(State::open(&q,&revision,16000,false).is_err());
        Ok(())
    }

}
