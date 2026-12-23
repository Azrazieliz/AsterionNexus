//! Contextual stress/clock fitting for the literal words of an Artist vocal
//! part. This never introduces a speaker identity or generates new lyrics.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::collections::BTreeSet;
use std::sync::atomic::AtomicBool;

fn extent(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: exact vocal score extent")?)?)}
fn finite(v:&Value)->Result<f64>{v.as_f64().filter(|x|x.is_finite()).ok_or_else(||"E_NUMERIC: finite vocal styling control".into())}
fn array(v:&Value)->Result<&Vec<Value>>{v.as_array().ok_or_else(||"E_TYPE: literal lyric and score rows".into())}

pub(super) fn fit(input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let style=&input["style"];
    if style["schema"]!="asterion.artist-vocal-treatment/1"||style["independentVoiceProvider"]!=true{
        return Err("E_AUTHORITY: only source-owned Artist vocal roles may use a separate Voice performer".into());
    }
    let register=style["register"].as_str().filter(|r|!r.is_empty()&&r.len()<=256).ok_or("E_TYPE: source-owned vocal register")?;
    let tie_policy=style["tiePolicy"].as_str().filter(|p|matches!(*p,"earliest-admitted"|"require-selection"))
        .ok_or("E_TYPE: explicit Artist scansion ambiguity policy")?;
    let maximum=extent(&style["maximumNotesPerSyllable"])?;
    let stress_weight=finite(&style["stressTimingWeight"])?;
    let melisma_penalty=finite(&style["melismaPenalty"])?;
    let effort=finite(&style["effort"])?;
    let stress_effort=finite(&style["stressEffort"])?;
    let dynamics=finite(&style["dynamics"])?;
    let stress_dynamics=finite(&style["stressDynamics"])?;
    if maximum==0||stress_weight<0.||melisma_penalty<0.||
        !(0.0..=1.0).contains(&effort)||!(0.0..=1.0).contains(&dynamics)||
        !(-1.0..=1.0).contains(&stress_effort)||!(-1.0..=1.0).contains(&stress_dynamics){
        return Err("E_RANGE: admitted vocal styling controls".into());
    }
    let text=input["text"].as_str().filter(|s|!s.is_empty()).ok_or("E_TYPE: exact supplied lyric text")?;
    let syllables=array(&input["syllables"])?;let notes=array(&input["notes"])?;
    if notes.len()>extent(&style["maximumNotes"])?||syllables.is_empty()||syllables.len()>notes.len()||
        text.len()>extent(&style["maximumTextBytes"])?{
        return Err("E_LIMIT: admitted literal lyric and actual Artist score extents".into());
    }
    let width=notes.len().checked_add(1).ok_or("E_LIMIT: scansion note frontier")?;
    let cells=syllables.len().checked_add(1).and_then(|n|n.checked_mul(width)).ok_or("E_LIMIT: scansion state population")?;
    let scratch=(cells as u64).checked_mul(24).and_then(|n|n.checked_add((notes.len()as u64)*64))
        .and_then(|n|n.checked_add((text.len()as u64)*8)).ok_or("E_LIMIT: scansion workspace")?;
    b.reserve(scratch)?;
    let literal=text.chars().collect::<Vec<_>>();
    let mut stresses=Vec::with_capacity(syllables.len());let mut past=0;
    for syllable in syllables{
        let a=extent(&syllable["start"])?;let z=extent(&syllable["end"])?;
        let stress=finite(&syllable["stress"])?;
        if a<past||z<=a||z>literal.len()||!(0.0..=1.0).contains(&stress){
            return Err("E_SCOPE: exact ordered nonoverlapping lyric syllable spans".into());
        }
        b.charge((z-past)as u64+10,c)?;
        if literal[past..a].iter().any(|ch|!ch.is_whitespace())||literal[a..z].iter().any(|ch|ch.is_whitespace()){
            return Err("E_SCOPE: syllables must cover every supplied nonspace lyric scalar without crossing word breaks".into());
        }
        past=z;stresses.push((a,z,stress));
    }
    b.charge((literal.len()-past)as u64,c)?;
    if literal[past..].iter().any(|ch|!ch.is_whitespace()){
        return Err("E_SCOPE: complete supplied lyric coverage".into());
    }
    let mut identities=BTreeSet::new();let mut times=vec![0usize];let mut rest_before=Vec::with_capacity(notes.len());let mut end=0;
    for note in notes{
        let id=note["event"].as_str().filter(|e|!e.is_empty()&&e.len()<=256).ok_or("E_IDENTITY: actual scoped vocal note")?;
        let start=extent(&note["startTick"])?;let duration=extent(&note["durationTicks"])?;
        if duration==0||start<end||!identities.insert(id){return Err("E_SCOPE: actual Artist vocal notes must be monophonic and ordered".into());}
        rest_before.push(start>end);
        end=start.checked_add(duration).ok_or("E_LIMIT: vocal note extent")?;
        let total=*times.last().ok_or("E_INTERNAL: actual musical clock")?;
        times.push(total.checked_add(duration).ok_or("E_LIMIT: vocal note duration sum")?);
        b.charge(16,c)?;
    }
    let total=*times.last().ok_or("E_INTERNAL: actual vocal duration")?as f64;
    let stress_mass=stresses.iter().map(|(_,_,s)|1.+stress_weight*s).sum::<f64>();
    if !stress_mass.is_finite(){return Err("E_NUMERIC: total actual syllabic stress duration".into());}
    let mut dp=vec![f64::INFINITY;cells];let mut previous=vec![usize::MAX;cells];let mut ties=vec![false;cells];dp[0]=0.;
    for (s,&(_,_,stress)) in stresses.iter().enumerate(){
        let target=(1.+stress_weight*stress)/stress_mass;
        for start in 0..notes.len(){
            let parent=s*width+start;
            b.charge(2,c)?;
            if !dp[parent].is_finite(){continue;}
            for stop in start+1..=notes.len().min(start.saturating_add(maximum)){
                b.charge(13,c)?;
                if stop>start+1&&rest_before[stop-1]{break;}
                let realized=(times[stop]-times[start])as f64/total;
                let energy=(realized-target).powi(2)+melisma_penalty*(stop-start-1)as f64*(1.-stress);
                let node=(s+1)*width+stop;
                let cost=dp[parent]+energy;
                if cost<dp[node]{
                    dp[node]=cost;previous[node]=start;ties[node]=ties[parent];
                }else if cost==dp[node]{ties[node]=true;}
            }
        }
    }
    let final_index=syllables.len()*width+notes.len();
    if !dp[final_index].is_finite(){return Err("E_UNSUPPORTED: literal lyric and actual note durations have no complete scansion".into());}
    if ties[final_index]&&tie_policy!="earliest-admitted"{
        return Err("E_AMBIGUOUS: Artist lyric fit has materially tied placements".into());
    }
    b.reserve((notes.len()as u64).checked_mul(512).ok_or("E_LIMIT: retained scansion note rows")?)?;
    let mut cursor=notes.len();let mut reverse=Vec::with_capacity(notes.len());
    for (index,&(a,z,stress)) in stresses.iter().enumerate().rev(){
        let from=previous[(index+1)*width+cursor];
        if from>=cursor{return Err("E_INTEGRITY: actual scansion predecessor".into());}
        for at in (from..cursor).rev(){
            b.charge(16,c)?;
            let velocity=finite(&notes[at]["velocity"])?.clamp(0.,1.);
            reverse.push(json!({"event":notes[at]["event"],"text_start":a,"text_end":z,
                "register":register,"effort":(effort+stress_effort*stress).clamp(0.,1.),
                "dynamics":(dynamics*velocity+stress_dynamics*stress).clamp(0.,1.)}));
        }
        cursor=from;
    }
    reverse.reverse();
    let result=json!({"lyrics":reverse,"timingLoss":dp[final_index],"materiallyTied":ties[final_index],
        "pitchTimeChanged":false,"speakerIdentityAsserted":false,"scope":"Artist stress-and-duration audition on actual scoped notes"});
    drop((dp,previous,ties,literal,stresses,identities,times,rest_before));
    b.release(scratch);
    Ok(result)
}

#[cfg(test)]
mod tests{
    use super::*;

    fn case()->Value{json!({
        "style":{"schema":"asterion.artist-vocal-treatment/1","independentVoiceProvider":true,
            "register":"center","maximumNotesPerSyllable":2,"maximumNotes":12,"maximumTextBytes":256,
            "stressTimingWeight":2.,"melismaPenalty":0.04,"effort":0.4,"stressEffort":0.2,"dynamics":0.8,
            "stressDynamics":0.1,"tiePolicy":"require-selection"},
        "text":"é no","syllables":[{"start":0,"end":1,"stress":1.},{"start":2,"end":4,"stress":0.}],
        "notes":[{"event":"one","startTick":0,"durationTicks":20,"velocity":0.7},
            {"event":"two","startTick":20,"durationTicks":40,"velocity":0.8},
            {"event":"three","startTick":72,"durationTicks":20,"velocity":0.6}]
    })}

    #[test]
    fn exact_sources_yield_stressed_melisma_and_literal_unicode(){
        let out=fit(&case(),&mut Budget::new(1_000_000,100_000),&AtomicBool::new(false)).unwrap();
        assert_eq!(out["lyrics"].as_array().unwrap().len(),3);
        assert_eq!(out["lyrics"][1]["event"],"two");
        assert_eq!(out["lyrics"][1]["text_end"],1);
        assert_eq!(out["lyrics"][2]["text_start"],2);
        assert_eq!(out["pitchTimeChanged"],false);
        assert_eq!(out["speakerIdentityAsserted"],false);
    }

    #[test]
    fn gaps_and_uncovered_actual_lyrics_do_not_invent_performance(){
        let mut input=case();
        input["notes"][1]["startTick"]=json!(21);
        assert!(fit(&input,&mut Budget::new(1_000_000,100_000),&AtomicBool::new(false)).is_err());
        input=case();
        input["text"]=json!("é no𐐷");
        assert!(fit(&input,&mut Budget::new(1_000_000,100_000),&AtomicBool::new(false)).is_err());
        assert!(fit(&case(),&mut Budget::new(1_000_000,100_000),&AtomicBool::new(true)).is_err());
    }
}
