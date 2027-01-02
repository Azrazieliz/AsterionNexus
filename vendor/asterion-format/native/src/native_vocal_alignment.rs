//! Bounded exact CTC Viterbi alignment and fit-side acoustic margin.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;
#[path="vocal_acoustic_model.rs"]mod acquired;
#[path="vocal_ordered_acoustic.rs"]mod ordered;

fn extent(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: actual vocal alignment extent")?)?)}
fn rows(v:&Value)->Result<&Vec<Value>>{v.as_array().ok_or_else(||"E_TYPE: actual vocal alignment array".into())}

/// Observe the acoustic alphabet alone, without a supplied text, label path,
/// lexicon or speaker identity. Collapse repeats only across consecutive frames.
pub(super) fn observe(input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if input["policy"]==ordered::POLICY{return match input["mode"].as_str(){
        Some("project")=>ordered::project(input,b,c),Some("fit")=>ordered::fit(input,b,c),Some("observe")=>ordered::observe(input,b,c),
        _=>Err("E_SCOPE: experimental ordered acoustic operation".into())};}
    if input["policy"]==acquired::POLICY{return match input["mode"].as_str(){
        Some("fit")=>acquired::fit(input,b,c),Some("observe")=>acquired::observe(input,b,c),
        _=>Err("E_SCOPE: exact fitted acoustic Voice operation".into())};}

    let tensors=&input["logits"];let shape=rows(&tensors["shape"])?;
    if shape.len()!=3||shape[0]!=1{return Err("E_SHAPE: actual batch-time-phone logits".into());}
    let time=extent(&shape[1])?;let classes=extent(&shape[2])?;let pcm=extent(&input["samples"])?;
    let factor=extent(&input["sourceFeatureFactor"])?;
    let rate=extent(&input["sampleRate"])?;
    let maximum=extent(&input["maximumUnits"])?;
    let margin=input["minimumMargin"].as_f64().filter(|n|n.is_finite()&&*n>=0.)
        .ok_or("E_RANGE: admitted acoustic discrimination margin")?;
    let raw=rows(&tensors["values"])?;
    if factor==0||rate==0||maximum==0||classes<2||pcm==0||time.checked_mul(classes)!=Some(raw.len()){
        return Err("E_SHAPE: exact observed phone alphabet and original sample clock".into());
    }
    let frames=pcm.div_ceil(factor);
    if frames>time{return Err("E_LIMIT: actual vocal frame evidence".into());}
    #[derive(Clone,Copy)]
    struct Phone{id:usize,start:usize,end:usize,minimum:f64}
    let bytes=(maximum.min(frames)as u64).checked_mul(640).ok_or("E_LIMIT: observed phone trajectory capacity")?;
    b.reserve(bytes)?;
    let mut result=Vec::<Phone>::new();let mut active:Option<Phone>=None;let mut ambiguous=0usize;
    for (index,frame) in raw.chunks_exact(classes).take(frames).enumerate(){
        b.charge(classes as u64*7+18,c)?;
        let(mut best,mut next,mut id)=(f64::NEG_INFINITY,f64::NEG_INFINITY,0);
        for (phone,value) in frame.iter().enumerate(){
            let score=value.as_f64().filter(|n|n.is_finite()).ok_or("E_NUMERIC: finite observed phone contrast")?;
            if score>best{next=best;best=score;id=phone;}else if score>next{next=score;}
        }
        let confidence=best-next;
        if !confidence.is_finite(){return Err("E_NUMERIC: finite observed phonological margin".into());}
        let known=confidence>margin;
        if !known{ambiguous+=1;}
        if active.is_some_and(|past|!known||past.id!=id||id==0){
            result.push(active.take().ok_or("E_INTEGRITY: active acoustic phone extent")?);
        }
        if known&&id!=0{
            if let Some(phone)=active.as_mut(){phone.end=index+1;phone.minimum=phone.minimum.min(confidence);}
            else{
                if result.len()>=maximum{return Err("E_LIMIT: complete observed phone population".into());}
                active=Some(Phone{id,start:index,end:index+1,minimum:confidence});
            }
        }
    }
    if let Some(phone)=active{result.push(phone);}
    // The encoder has a fixed source feature stride. A partial final
    // frame must only shorten that last interval; distributing it over all
    // prior frames drifts every phoneme and dependent utterance clock.
    let sample=|frame:usize|->usize{(frame as u128*factor as u128).min(pcm as u128)as usize};
    Ok(json!({"state":if ambiguous>0{"ambiguous-frame-evidence"}else if result.is_empty(){"no-observed-phone"}else{"observed"},
        "uncertainFrames":ambiguous,"observedFrames":frames,"samples":pcm,"sampleRate":rate,
        "sequence":result.iter().map(|phone|phone.id).collect::<Vec<_>>(),
        "units":result.iter().map(|phone|json!({"phone":phone.id,"startSample":sample(phone.start),"endSample":sample(phone.end),
            "minimumMargin":phone.minimum})).collect::<Vec<_>>(),"scope":"unconditioned-Ctc-acoustic-contrast-not-identity"}))
}

pub(super) fn align(input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let tensors=&input["logits"];let shape=rows(&tensors["shape"])?;
    if shape.len()!=3||shape[0]!=1{return Err("E_SHAPE: actual batch-time-phone logits".into());}
    let time=extent(&shape[1])?;let classes=extent(&shape[2])?;let pcm=extent(&input["samples"])?;
    let factor=extent(&input["sourceFeatureFactor"])?;let rate=extent(&input["sampleRate"])?;
    let raw=rows(&tensors["values"])?;let phones=rows(&input["phones"])?;
    if pcm==0||factor==0||rate==0||classes<2||time.checked_mul(classes)!=Some(raw.len())||phones.is_empty(){
        return Err("E_SHAPE: exact vocal logit, phone and sample clock".into());
    }
    let frames=pcm.div_ceil(factor);
    if frames>time||phones.len()>frames{return Err("E_BUDGET: actual original vocal frames do not cover the phoneme trajectory".into());}
    let states=phones.len().checked_mul(2).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: vocal CTC states")?;
    let cells=states.checked_mul(frames).ok_or("E_LIMIT: vocal CTC frontier")?;
    let retained=(cells as u64).checked_add((states as u64).checked_mul(32).ok_or("E_LIMIT: rolling vocal scores")?)
        .and_then(|n|n.checked_add((frames as u64).checked_mul(48)?))
        .and_then(|n|n.checked_add((phones.len()as u64).checked_mul(512)?)).ok_or("E_LIMIT: vocal trajectory memory")?;
    b.reserve(retained)?;
    let mut symbols=vec![0usize;states];
    for (index,id) in phones.iter().enumerate(){
        b.charge(1,c)?;let id=extent(id)?;
        if id==0||id>=classes{return Err("E_SCOPE: owned original phone id is outside acoustic logit inventory".into());}
        symbols[index*2+1]=id;
    }
    let mut prior=vec![f64::NEG_INFINITY;states];let mut next=vec![f64::NEG_INFINITY;states];
    prior[0]=0.;
    let mut flags=vec![u8::MAX;cells];
    let numeric=|frame:usize,phone:usize|raw[frame*classes+phone].as_f64().filter(|n|n.is_finite())
        .ok_or("E_NUMERIC: finite actual acoustic phone score");
    for t in 0..frames{
        b.charge((states as u64).checked_mul(16).ok_or("E_LIMIT: actual vocal alignment state work")?,c)?;
        for s in 0..states {
            let mut last=s;
            if s>0&&prior[s-1]>prior[last]{last=s-1;}
            if s>1&&symbols[s]!=0&&symbols[s]!=symbols[s-2]&&prior[s-2]>prior[last]{last=s-2;}
            if prior[last].is_finite(){
                next[s]=prior[last]+numeric(t,symbols[s])?;
                if !next[s].is_finite(){return Err("E_NUMERIC: finite actual phonetic path score".into());}
                flags[t*states+s]=(s-last)as u8;
            }else{next[s]=f64::NEG_INFINITY;}
        }
        std::mem::swap(&mut prior,&mut next);
    }
    let mut state=if prior[states-2]>=prior[states-1]{states-2}else{states-1};
    let path_score=prior[state];
    if !path_score.is_finite(){return Err("E_EVIDENCE: original vocal source has no complete legal CTC path".into());}
    let mut path=vec![0usize;frames];
    let mut support=vec![(usize::MAX,0usize,0f64,0usize);phones.len()];
    for t in (0..frames).rev(){
        b.charge(12,c)?;path[t]=state;
        if state%2==1{
            let unit=state/2;let phone=symbols[state];
            let expected=numeric(t,phone)?;
            b.charge(classes as u64*4+1,c)?;
            let mut other=f64::NEG_INFINITY;
            for rival in 0..classes{if rival!=phone{other=other.max(numeric(t,rival)?);}}
            let cell=&mut support[unit];
            cell.0=t;cell.1=cell.1.max(t+1);cell.2+=expected-other;cell.3+=1;
            if !cell.2.is_finite(){return Err("E_NUMERIC: finite observed acoustic contrast".into());}
        }
        let step=flags[t*states+state];
        if step>2{return Err("E_INTEGRITY: incomplete retained vocal path".into());}
        state=state.checked_sub(step as usize).ok_or("E_INTEGRITY: vocal path predecessor")?;
    }
    if state!=0{return Err("E_INTEGRITY: vocal path crossed its first state".into());}
    // The encoder has a fixed source feature stride. A partial final
    // frame must only shorten that last interval; distributing it over all
    // prior frames drifts every phoneme and dependent utterance clock.
    let sample=|frame:usize|->usize{(frame as u128*factor as u128).min(pcm as u128)as usize};
    let mut aligned=Vec::with_capacity(phones.len());
    for (index,(start,end,sum,n)) in support.into_iter().enumerate(){
        b.charge(12,c)?;
        if n==0||end<=start||sample(start)>=sample(end){return Err("E_EVIDENCE: aligned phone lacks actual original sample support".into());}
        aligned.push(json!({"phone_index":index,"start_sample":sample(start),"end_sample":sample(end),
            "frameStart":start,"frameEnd":end,"meanLogitMargin":sum/n as f64}));
    }
    let report=json!({"units":aligned,"samples":pcm,"sampleRate":rate,"path":path,"rawPathScore":path_score,
        "normalizedProbability":null,"state":"inferred-requires-independent-evidence"});
    // Drop the exact table and temporaries, leaving only metered output.
    drop((flags,prior,next,path,symbols,aligned));
    b.release((cells as u64).checked_add((states as u64)*32).and_then(|n|n.checked_add((frames as u64)*8))
        .ok_or("E_LIMIT: retired vocal CTC state")?);
    Ok(report)
}

#[cfg(test)]
mod deferred{
    use super::*;
    #[test]
    fn final_partial_encoder_frame_does_not_shift_earlier_phonetic_clock()->Result<()>{
        let cancel=AtomicBool::new(false);
        let raw=json!({"logits":{"shape":[1,5,3],"values":[
            4.,0.,0.,0.,5.,1.,4.,0.,1.,0.,1.,6.,0.,1.,6.]},
            "phones":[1,2],"samples":437,"sourceFeatureFactor":100,"sampleRate":16000,
            "minimumMargin":0.2,"maximumUnits":5});
        let aligned=align(&raw,&mut Budget::new(1<<20,100_000),&cancel)?;
        let blind=observe(&raw,&mut Budget::new(1<<20,100_000),&cancel)?;
        assert_eq!(aligned["units"][0]["start_sample"],100);
        assert_eq!(aligned["units"][0]["end_sample"],200);
        assert_eq!(aligned["units"][1]["start_sample"],300);
        assert_eq!(aligned["units"][1]["end_sample"],437);
        assert_eq!(blind["units"][0]["startSample"],100);
        assert_eq!(blind["units"][0]["endSample"],200);
        assert_eq!(blind["units"][1]["startSample"],300);
        assert_eq!(blind["units"][1]["endSample"],437);
        Ok(())
    }
    #[test]
    fn vocal_path_respects_repeated_phone_blank_and_reports_actual_margin()->Result<()>{
        let cancel=AtomicBool::new(false);
        let input=json!({"logits":{"shape":[1,5,3],"values":[
            4.,0.,0.,0.,5.,1.,4.,0.,1.,0.,6.,1.,3.,1.,0.]},
            "phones":[1,1],"samples":500,"sourceFeatureFactor":100,"sampleRate":16000});
        let aligned=align(&input,&mut Budget::new(1<<20,100_000),&cancel)?;
        assert_eq!(aligned["path"],json!([0,1,2,3,4]));
        assert_eq!(aligned["units"][0]["start_sample"],100);
        assert_eq!(aligned["units"][1]["meanLogitMargin"],5.);
        Ok(())
    }
}
