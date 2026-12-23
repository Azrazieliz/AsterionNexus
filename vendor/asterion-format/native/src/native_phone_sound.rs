//! E05 whole-production instrument. The direct produce/sound export is
//! necessary but not sufficient. Run the signed form/score heads and real
//! continuation operator, including reprise from previously emitted samples.
//! No reference audio, classification, target or evaluator signal is ever
//! supplied to those heads. The only retained PCM is a short prefix, the
//! unconsumed portion of one native window and (when requested) one motif
//! plus a rolling bar of its own PCM. No holdout data enters bar memory.
use super::*;
use crate::native_session::sound_sequence::controls;
use sha2::{Digest as _,Sha256};
use std::collections::{BTreeSet,VecDeque};

const RATE:usize=16000;
struct Plan<'p>{
    sections:Vec<Vec<&'p str>>, ends:Vec<usize>, recall:bool,
    bpm:usize, beats:usize, bars:usize, search:bool, memory:bool,
}
impl<'p> Plan<'p>{
    fn parse(score:&'p str,schedule:&str)->Result<Self>{
        let (search,memory,pattern)=match schedule.split_once(':'){
            Some(("search",p))=>(true,false,p),
            Some(("bars",p))=>(false,true,p),
            Some(("search-bars",p))=>(true,true,p),
            Some(_)=>return Err("E_TYPE: unknown arrangement mode".into()),
            None=>(false,false,schedule),
        };
        let mut clock=pattern.split('x');
        let mut field=|max:usize|->Result<usize>{
            Ok(clock.next().and_then(|v|v.parse::<usize>().ok()).filter(|v|*v>0&&*v<=max)
                .ok_or("E_TYPE: arrangement needs BPM x beats per bar x bars per section")?)
        };
        let (bpm,beats,bars)=(field(300)?,field(16)?,field(128)?);
        if bpm<30||memory&&bars<2||clock.next().is_some(){return Err("E_TYPE: arrangement tempo".into())}
        let mut sections=Vec::new();
        for line in score.split('/'){
            let options=line.split('|').take(5).map(str::trim).collect::<Vec<_>>();
            if sections.len()>=128||options.len()>4||options.iter().any(|o|o.is_empty()){
                return Err("E_TYPE: use 3–128 sections and 1–4 nonempty options per section".into())
            }
            sections.push(options);
        }
        let count=sections.len();
        if count<3||sections[0].len()!=1||sections[count-1].len()!=1||!sections.iter().any(|p|p.len()>1){
            return Err("E_INCOMPLETE: fixed opening, competing developments and fixed ending required".into())
        }
        let recall=sections[0]==sections[count-1];
        let mut seen=BTreeSet::new();
        for phrase in sections[..count-usize::from(recall)].iter().flatten(){
            if !seen.insert(*phrase){return Err("E_TYPE: only the closing section may reprise the opening".into())}
        }
        let ends=controls::ends(bpm,beats,bars,count,RATE as u32)?;
        controls::header(ends[count-1],RATE as u32,2)?;
        Ok(Self{sections,ends,recall,bpm,beats,bars,search,memory})
    }
    fn frames(&self)->usize{self.ends[self.ends.len()-1]}
    fn kind(&self)->&'static str{
        match (self.search,self.memory,self.recall){
            (false,false,false)=>"development",(false,false,true)=>"reprise",
            (true,false,false)=>"search-development",(true,false,true)=>"search-reprise",
            (false,true,false)=>"bars-development",(false,true,true)=>"bars-reprise",
            (true,true,false)=>"search-bars-development",(true,true,true)=>"search-bars-reprise",
        }
    }
    fn tick(&self,bar:usize)->usize{
        ((bar as u64*self.beats as u64*60*RATE as u64+self.bpm as u64/2)/self.bpm as u64)as usize
    }
    // Same independently rounded, absolute bar clock as Studio. A short
    // tail or an explicit reprise never gets a synthesized reference.
    fn span(&self,section:usize,position:usize,limit:usize)->(usize,Option<(usize,usize)>){
        let mut lo=section*self.bars;
        let mut hi=lo+self.bars;
        while hi-lo>1{
            let mid=(lo+hi)/2;
            if self.tick(mid)<=position{lo=mid}else{hi=mid}
        }
        let count=(self.tick(lo+1)-position).min(limit);
        if lo%self.bars==0||self.recall&&section+1==self.sections.len()||count<RATE.div_ceil(25){
            return (count,None);
        }
        let earlier=self.tick(lo-1)+(position-self.tick(lo));
        (count,(earlier+count<=self.tick(lo)).then_some((lo,earlier)))
    }
}
impl NativeSession{
    pub(crate) fn phone_sound_condition(case:&Value,schedule:&str,frames:u64)->Result<&'static str>{
        if schedule=="window"{return Ok("window")}
        let plan=Plan::parse(operative::field(case,"argument")?,schedule)?;
        if plan.frames() as u64!=frames{return Err("E_SHAPE: arrangement clock and reference disagree".into())}
        Ok(plan.kind())
    }
}

type Frame=[i32;2];
fn retained(count:usize,fetch:impl Fn(usize)->Frame)->Value{
    let mut values=Vec::with_capacity(count*2);
    for channel in 0..2{for i in 0..count{values.push(json!(fetch(i)[channel]));}}
    Value::Array(values)
}
fn size(row:&Value,key:&str)->Result<usize>{
    Ok(usize::try_from(row[key].as_u64().filter(|v|*v>0).ok_or("E_SHAPE: Sound sequence layout")?)?)
}
pub(super) fn observe(session:&NativeSession,q:&Value,pcm:std::fs::File,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
    let case=&q["case"];
    let schedule=operative::field(q,"soundSchedule")?;
    let plan=Plan::parse(operative::field(case,"argument")?,schedule)?;
    let brief=operative::field(case,"brief")?;
    let frames=plan.frames();
    if q["editionTarget"]!=plan.kind()||q["target"]["shape"]!=json!([1,2,frames]){
        return Err("E_INTEGRITY: Sound sequence condition or clock".into())
    }
    let invoke=|mut request:Value,b:&mut Budget<'_>|->Result<Value>{
        request["expected"]=q["expected"].clone();
        request["instruction"]=json!(brief);
        let result=session.sound_sequence(&request,b,cancel.clone())?;
        if result["revision"]!=q["expected"]{return Err("E_INTEGRITY: Sound sequence revision".into())}
        Ok(result)
    };
    let layout=invoke(json!({"mode":"inspect"}),b)?;
    let prefix=size(&layout,"prefix")?;
    let window=size(&layout,"frames")?;
    let score=size(&layout,"scoreCapacity")?;
    let form=size(&layout,"formCapacity")?;
    let motif=if plan.recall{plan.ends[0]}else{0};
    if layout["sampleRate"]!=RATE||layout["channels"]!=2||prefix<2||prefix>window/2||
        plan.ends[0]<prefix||frames<=window||score<3||plan.sections.iter().flatten().any(|v|v.len()>score-2||v.len()>=form){
        return Err("E_SHAPE: admitted phrase, sample clock and genuine continuation required".into())
    }
    // Reserve all concurrently live evaluator allocations before rendering.
    let rules=q.get("visualKnowledge");
    let ring=if plan.memory{plan.tick(1)+1}else{0};
    let stride=window-prefix-(prefix/4).min((window-prefix-2)/2);
    if plan.memory&&stride<RATE.div_ceil(25){return Err("E_SHAPE: bar memory needs 40 ms of new Sound".into())}
    let held=(motif as u64+ring as u64).checked_mul(8)
        .and_then(|n|n.checked_add((window as u64).checked_mul(512)?))
        .and_then(|n|n.checked_add(crate::native_program::value_bytes(q,b.limits.memory_bytes,0).ok()?.checked_mul(3)?))
        .ok_or("E_LIMIT: sequence observer storage")?;
    let free=b.limits.memory_bytes.checked_sub(held).filter(|n|*n>=1<<20)
        .ok_or("E_RESOURCE_EXHAUSTED: sequence prefix and motif")?;
    b.with_memory_cap(free,|b|{
        let mut selected=Vec::<String>::new();
        let mut decisions=0usize;
        if plan.search{
            let result=invoke(json!({"mode":"form-search","sections":plan.sections}),b)?;
            if result["policy"]!=controls::SEARCH||result["formSearch"]["schema"]!=controls::SEARCH||
                result["formSearch"]["qualityAccepted"]!=false||result["formSearch"]["frontier"]!=4{
                return Err("E_INTEGRITY: wrong arrangement frontier".into())
            }
            let choices=result["selected"].as_array().filter(|v|v.len()==plan.sections.len())
                .ok_or("E_INCOMPLETE: complete Sound plan")?;
            decisions=size(&result["formSearch"],"calls")?;
            if decisions<=choices.len(){return Err("E_INCOMPLETE: missing alternative scores".into())}
            for (choice,options) in choices.iter().zip(&plan.sections){
                let phrase=choice.as_str().filter(|s|options.contains(s)).ok_or("E_INTEGRITY: invented phrase")?;
                selected.push(phrase.to_owned());
            }
        }else{for options in &plan.sections{
            let section=invoke(json!({"mode":"section","previous":selected,"options":options}),b)?;
            let phrase=operative::field(&section,"selected")?;
            if section["policy"]!=controls::POLICY||!options.contains(&phrase){
                return Err("E_INTEGRITY: Sound alternative policy".into())
            }
            decisions+=section["comparisons"].as_array().ok_or("E_INCOMPLETE: Sound alternatives")?.len();
            selected.push(phrase.to_owned());
        }}
        let mut prior_bar=VecDeque::<Frame>::new();
        prior_bar.try_reserve_exact(ring)?;
        let mut pulse_count=0usize;
        let mut prefix_pcm=VecDeque::<Frame>::new();
        prefix_pcm.try_reserve_exact(prefix)?;
        let mut recall=Vec::<Frame>::new();
        recall.try_reserve_exact(motif)?;
        let mut pending=VecDeque::<Frame>::new();
        pending.try_reserve_exact(window)?;
        let (mut position,mut section,mut clipped,mut continuations,mut recalls)=(0usize,0usize,0usize,0usize,0usize);
        let mut peak_jump=0f64;
        let mut digest=Sha256::new();
        digest.update(controls::header(frames,RATE as u32,2)?);
        // Same user-visible seed (the string "0") in every arm. It carries
        // neither the producer digest nor its chosen arrangement.
        let root=format!("{:x}",Sha256::digest(b"0"));
        let mut errors=phone_pcm::sequence(&q["target"],frames,RATE,pcm,b,|start,n,b|{
            if start+pending.len()!=position{return Err("E_INTEGRITY: nonsequential sound delivery".into())}
            let mut block=vec![0.;n*2];
            for i in 0..n{
                if pending.is_empty(){
                    while section<plan.ends.len()&&position>=plan.ends[section]{section+=1;}
                    if section==plan.ends.len(){return Err("E_INCOMPLETE: arrangement ended early".into())}
                    let mut request=json!({"mode":"continue","score":selected[section],"stream":{
                        "policy":controls::POLICY,"root":root,"position":position,"remaining":plan.ends[section]-position}});
                    request["knowledge"]=rules.cloned().unwrap_or_else(||json!([]));
                    if position>0{
                        continuations+=1;
                        let pad=prefix-prefix_pcm.len();
                        request["prefix"]=retained(prefix,|j|if j<pad{[0,0]}else{prefix_pcm[j-pad]});
                    }
                    let reprise=plan.recall&&section+1==plan.sections.len();
                    if reprise{
                        if recall.len()!=motif{return Err("E_INCOMPLETE: retained opening".into())}
                        let at=(position-plan.ends[section-1]).min(motif-prefix);
                        request["motif"]=retained(prefix,|j|recall[at+j]);
                        recalls+=1;
                    }
                    let (remaining,reference)=if plan.memory{plan.span(section,position,stride)}
                        else{(plan.ends[section]-position,None)};
                    if remaining==0{return Err("E_CLOCK: empty bar".into())}
                    request["stream"]["remaining"]=json!(remaining);
                    let mut ref_digest=None;
                    if let Some((bar,earlier))=reference{
                        let oldest=position-prior_bar.len();
                        let from=earlier.checked_sub(oldest).ok_or("E_INCOMPLETE: prior bar samples")?;
                        if from+remaining>prior_bar.len(){return Err("E_INCOMPLETE: bar reaches future PCM".into())}
                        b.charge(remaining as u64*128,0)?;
                        let mut values=Vec::new();values.try_reserve_exact(remaining*2)?;
                        let mut hash=Sha256::new();
                        for i in from..from+remaining{
                            if i%1024==0{b.check()?;}
                            for code in prior_bar[i]{controls::append(&mut hash,code);values.push(code);}
                        }
                        let source=format!("{:x}",hash.finalize());
                        request["mode"]=json!("pulse");
                        request["pulse"]=json!({"policy":"asterion.sound-bar-memory/1","bar":bar,"start":earlier,
                            "beats":plan.beats,"bars":plan.bars,"bpm":plan.bpm,"sha256":source,"pcm24":values});
                        ref_digest=Some(source);
                    }
                    let result=invoke(request,b)?;
                    let available=size(&result,"frames")?;
                    if result["sampleRate"]!=RATE||result["channels"]!=2||result["prefixFrames"]!=prefix||
                        result["recalled"]!=reprise||available>window||result["splice"]!=window-available||
                        result["qualityAccepted"]!=false{
                        return Err("E_INTEGRITY: delivered Sound sequence layout".into())
                    }
                    let values=array(&result["pcm24"],window*2)?;
                    if values.len()!=available*2{return Err("E_INCOMPLETE: native PCM window".into())}
                    let take=available.min(remaining);
                    if plan.memory&&take!=remaining{return Err("E_INCOMPLETE: bar did not cover its planned span".into())}
                    if let Some((_,earlier))=reference{
                        let note=&result["pulse"];
                        let chosen=note["selected"].as_bool().ok_or("E_INCOMPLETE: prior bar decision")?;
                        if note["policy"]!="asterion.sound-bar-memory/1"||note["frames"]!=take||
                            note["start"]!=earlier||note["reference"].as_str()!=ref_digest.as_deref()||
                            note[if chosen{"guided"}else{"baseline"}]!=result["delivery"]["sha256"]||
                            note["independentQualification"]!=false||
                            chosen&&(note["guided"]==note["baseline"]||note["guided"]==note["reference"]){
                            return Err("E_INTEGRITY: bar comparison not bound to delivered samples".into())
                        }
                        pulse_count+=1;
                    }else if result.get("pulse").is_some(){return Err("E_SCOPE: unsolicited bar memory".into())}
                    b.charge(take as u64*128,0)?;
                    let mut chunk=Sha256::new();
                    for pair in values[..take*2].chunks_exact(2){
                        let mut frame=[0i32;2];
                        for ch in 0..2{
                            let code=pair[ch].as_i64().filter(|v|(-8388608..8388608).contains(v)).ok_or("E_RANGE: signed PCM24")? as i32;
                            if code.abs()>=8388607{clipped+=1;}
                            frame[ch]=code;
                            controls::append(&mut digest,code);controls::append(&mut chunk,code);
                            if let Some(prior)=prefix_pcm.back(){
                                peak_jump=peak_jump.max((code-prior[ch]).abs()as f64/8388608.);
                            }
                        }
                        if position<motif{recall.push(frame);}
                        if ring>0{
                            if prior_bar.len()==ring{prior_bar.pop_front();}
                            prior_bar.push_back(frame);
                        }
                        if prefix_pcm.len()==prefix{prefix_pcm.pop_front();}
                        prefix_pcm.push_back(frame);
                        pending.push_back(frame);
                        position+=1;
                    }
                    if result["delivery"]["frames"]!=take||result["delivery"]["policy"]!=controls::POLICY||
                        result["delivery"]["sha256"]!=format!("{:x}",chunk.finalize()){
                        return Err("E_INTEGRITY: Sound window bytes differ from Studio".into())
                    }
                }
                let frame=pending.pop_front().ok_or("E_INCOMPLETE: missing PCM frame")?;
                for ch in 0..2{block[ch*n+i]=frame[ch]as f64/8388608.;}
            }
            Ok(block)
        })?;
        if position!=frames||!pending.is_empty()||continuations==0||plan.recall!=(recalls>0)||
            decisions<2||plan.memory!=(pulse_count>0)||errors["durationSamples"]!=0||errors["recurrencePairs"].as_u64().is_none_or(|n|n==0){
            return Err("E_INCOMPLETE: full multisection path and structural evidence required".into())
        }
        errors["clippedFraction"]=json!(clipped as f64/(frames*2)as f64);
        errors["maxSampleJump"]=json!(peak_jump);
        errors["verifiedExport"]=json!(1);
        let mut response=json!({"revision":q["expected"],"outputDigest":format!("{:x}",digest.finalize()),
            "errors":errors,"scope":"stereo priority-policy arrangement, continuation and reprise at seed 0; excludes global search and subjective musical quality",
            "details":{"frames":frames,"sections":selected.len(),"comparisons":decisions,"continuations":continuations,"recalled":recalls},
            "qualityAccepted":false,"canonicalWrite":false});
        if plan.search||plan.memory{
            response["scope"]=json!("frozen searched form and/or matched previous-bar continuation at seed 0, not subjective acceptance");
            response["errors"]["formSearchCalls"]=json!(if plan.search{decisions}else{0});
            response["errors"]["previousBarDecisions"]=json!(pulse_count);
        }
        if rules.is_some(){response["jointProducerSha256"]=q["producerSha256"].clone();}
        b.output(&response)?;
        Ok(response)
    })
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn expanded_modes_are_separate_and_only_use_an_earlier_bar(){
        let score="A / B|C / A";
        let plan=Plan::parse(score,"search-bars:137x1x4").unwrap();
        assert_eq!(plan.kind(),"search-bars-reprise");
        assert_eq!(plan.span(0,0,1408),(1408,None));
        assert_eq!(plan.span(0,14015,1408),(1408,Some((2,7007))));
        assert_eq!(plan.span(0,plan.tick(2)-600,1408),(600,None));
        assert_eq!(plan.span(1,plan.tick(4),1408),(1408,None));
        assert_eq!(plan.span(2,plan.tick(9),1408),(1408,None));
        assert!(Plan::parse(score,"bars:120x4x1").is_err());
        assert!(Plan::parse(score,"other:120x4x2").is_err());
        assert_eq!(Plan::parse("A / B|C / D","search:120x4x1").unwrap().kind(),"search-development");
    }
    #[test]fn arrangement_clock_follows_each_rounded_public_boundary(){
        let score="A / B|C / A";
        let plan=Plan::parse(score,"117x4x1").unwrap();
        assert_eq!(plan.kind(),"reprise");
        assert_eq!(plan.ends,vec![32821,65641,98462]);
        assert_eq!(controls::header(plan.frames(),16000,2).unwrap().len(),44);
        assert!(NativeSession::phone_sound_condition(&json!({"argument":score}),"117x4x1",98461).is_err());
    }
    #[test]fn a_single_clip_cannot_stand_in_for_form_search_or_motif_return(){
        for score in ["A","A / B / A","A / B|B / A","A / A|C / A","A / B|C / C"]{
            assert!(Plan::parse(score,"120x4x1").is_err());
        }
        assert_eq!(Plan::parse("A / B|C / D","120x4x1").unwrap().kind(),"development");
    }
}
