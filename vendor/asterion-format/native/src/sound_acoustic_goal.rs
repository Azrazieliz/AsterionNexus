//! Original high-level acoustic direction, not a score transcription or a
//! reconstruction. The acquired form head decides actual lexical branches
//! from the same observation vocabulary used for enrolled acoustic goals.
use crate::Result;
use serde_json::{json,Value};
pub(crate) const EXTENDED_POLICY:&str="asterion.sound-acquired-expressive-goal/1";
pub(crate) const POLICY:&str="asterion.sound-acquired-acoustic-goal/1";
const LEVELS:&[&str]=&["very quiet","quiet","moderate level","high level"];
const DYNAMICS:&[&str]=&["rising dynamics","falling dynamics","steady dynamics"];
/// Distinct first byte at each branch allows one actual decoder pass, rather
/// than repeatedly evaluating all combinations of complete phrases.
pub(crate) fn compose(previous:&[String],form:usize,score:usize,
    choose:&mut dyn FnMut(&str,&[&str])->Result<(usize,Value)>)->Result<Value>{
    let prior=previous.last().and_then(|v|LEVELS.iter().position(|l|v.starts_with(&format!("Sound, {l}, "))));
    // Keep complete previous sections only. Reserve exact worst-case new goal
    // suffix so both lexical branches use the same retained history.
    let reserve=96usize;
    if form<=reserve+2||score<=reserve+2{return Err("E_CAPACITY: acquired acoustic goal vocabulary".into())}
    let mut first=previous.len();let mut used=reserve;
    while first>0{
        let n=previous[first-1].len().checked_add(1).ok_or("E_LIMIT: acoustic goal context")?;
        if used.checked_add(n).is_none_or(|v|v+2>form){break}
        used+=n;first-=1;
    }
    let history=previous[first..].join("\n");let prefix=if history.is_empty(){"Sound, ".to_owned()}else{format!("{history}\nSound, ")};
    let (a,level_proof)=choose(&prefix,LEVELS)?;
    let level=LEVELS.get(a).ok_or("E_MODEL: acquired goal level selection")?;
    let (z,dynamic_proof)=choose(&format!("{prefix}{level}, "),DYNAMICS)?;
    let dynamic=DYNAMICS.get(z).ok_or("E_MODEL: acquired goal dynamic selection")?;
    // This is an original intended relationship, not an observation of
    // future generated samples. Actual macro readback remains independent.
    let relation=prior.map(|p|if a>p{", higher level than preceding"}else if a<p{", lower level than preceding"}else{", similar level to preceding"}).unwrap_or("");
    let goal=format!("Sound, {level}, {dynamic}{relation}");
    if goal.len()+2>score{return Err("E_CAPACITY: complete acquired acoustic goal".into())}
    Ok(json!({"policy":POLICY,"goal":goal,"retainedPreviousSections":previous.len()-first,
        "levelDecision":level_proof,"dynamicDecision":dynamic_proof,"claimsObservedFuture":false,
        "independentMusicalQualityAccepted":false}))
}
/// The enrolled language includes texture, accent, contrast and space,
/// yet earlier ordinary composition never asked the actual learned decoder
/// for these clauses. Select a grammatical continuation from real next-token
/// logits (including EOS). Every optional clause is learned, not a fixed
/// genre label, imposed accent or borrowed musical pattern.
pub(crate) fn compose_extended(previous:&[String],form:usize,score:usize,
    choose:&mut dyn FnMut(&str,&[&str])->Result<(usize,Value)>)->Result<Value>{
    compose_vocabulary(previous,form,score,false,false,choose)
}
pub(crate) fn compose_harmonic(previous:&[String],form:usize,score:usize,
    choose:&mut dyn FnMut(&str,&[&str])->Result<(usize,Value)>)->Result<Value>{
    compose_vocabulary(previous,form,score,true,false,choose)
}
pub(crate) fn compose_timbre(previous:&[String],form:usize,score:usize,
    choose:&mut dyn FnMut(&str,&[&str])->Result<(usize,Value)>)->Result<Value>{
    compose_vocabulary(previous,form,score,true,true,choose)
}
fn compose_vocabulary(previous:&[String],form:usize,score:usize,harmonic:bool,timbre:bool,
    choose:&mut dyn FnMut(&str,&[&str])->Result<(usize,Value)>)->Result<Value>{
    use crate::owned_sound_corpus::harmonic_language as music;
    const GROUPS:&[&[&str]]=&[
        &["strong level contrast"],&["frequent level rises","occasional level rises"],
        &["rapid sample variation","smooth sample variation"],&["narrow stereo difference","broad stereo difference"],
    ];
    let mut groups=Vec::new();
    if harmonic{groups.push(music::FOCUS);groups.push(music::CHANGE);}
    if timbre{groups.push(crate::owned_sound_corpus::timbre_language::BANDS);groups.push(crate::owned_sound_corpus::timbre_language::DENSITY);}
    groups.extend_from_slice(GROUPS);
    let mandatory="Sound, moderate level, falling dynamics, similar level to preceding".len();
    let maximum=mandatory+groups.iter().map(|g|g.iter().map(|s|s.len()+2).max().unwrap_or(0)).sum::<usize>();
    // Retain room for the actual causal hierarchy input, rather than
    // spending the whole score tensor on adjectives.
    let capacity=score.saturating_sub(2+31+4).min(form.saturating_sub(2)).min(maximum);
    if capacity<mandatory{return compose(previous,form,score,choose)}
    let mut first=previous.len();let mut used=capacity;
    while first>0{
        let n=previous[first-1].len().checked_add(1).ok_or("E_LIMIT: expressive goal context")?;
        if used.checked_add(n).is_none_or(|v|v+2>form){break}
        used+=n;first-=1;
    }
    let history=previous[first..].join("\n");let base=if history.is_empty(){String::new()}else{format!("{history}\n")};
    let prefix=format!("{base}Sound, ");
    let (a,level_proof)=choose(&prefix,LEVELS)?;
    let level=*LEVELS.get(a).ok_or("E_MODEL: acquired expressive level")?;
    let (z,dynamic_proof)=choose(&format!("{prefix}{level}, "),DYNAMICS)?;
    let dynamic=*DYNAMICS.get(z).ok_or("E_MODEL: acquired expressive dynamics")?;
    let prior=previous.last().and_then(|v|LEVELS.iter().position(|l|v.starts_with(&format!("Sound, {l}, "))));
    let relation=prior.map(|p|if a>p{", higher level than preceding"}else if a<p{", lower level than preceding"}else{", similar level to preceding"}).unwrap_or("");
    let mut goal=format!("Sound, {level}, {dynamic}{relation}");
    let mut proofs=Vec::new();let mut group=0usize;
    'clauses: loop{
        let options=groups.iter().enumerate().skip(group).flat_map(|(i,g)|g.iter().map(move|&s|(i,s)))
            .filter(|(_,s)|goal.len()+2+s.len()<=capacity).collect::<Vec<_>>();
        if options.is_empty(){break}
        // Compare EOS/new section with comma at the learned next-token row.
        // An absent clause is legitimate; no mandatory texture or rhythm.
        let (continuation,proof)=match choose(&format!("{base}{goal}"),&["","\n",","]){
            Ok(v)=>v,Err(e) if e.to_string().contains("E_BUDGET: optional expressive Sound goal")=>break 'clauses,Err(e)=>return Err(e)
        };
        proofs.push(proof);
        if continuation<=1{break}if continuation!=2{return Err("E_MODEL: acquired goal continuation".into())}
        let mut candidates=options;let mut common=String::new();
        while candidates.len()>1{
            let mut chars=candidates.iter().map(|(_,s)|s.as_bytes()[common.len()]as char).collect::<Vec<_>>();
            chars.sort_unstable();chars.dedup();
            let alternatives=chars.iter().map(char::to_string).collect::<Vec<_>>();
            let refs=alternatives.iter().map(String::as_str).collect::<Vec<_>>();
            let selected=if refs.len()==1{0}else{
                let (index,proof)=match choose(&format!("{base}{goal}, {common}"),&refs){
                    Ok(v)=>v,Err(e) if e.to_string().contains("E_BUDGET: optional expressive Sound goal")=>break 'clauses,Err(e)=>return Err(e)
                };
                proofs.push(proof);index
            };
            let c=*chars.get(selected).ok_or("E_MODEL: acquired expressive clause branch")?;
            common.push(c);candidates.retain(|(_,s)|s.starts_with(&common));
        }
        let (index,clause)=candidates[0];
        goal.push_str(", ");goal.push_str(clause);group=index+1;
    }
    Ok(json!({"policy":POLICY,"expressiveVocabularyPolicy":if timbre{crate::owned_sound_corpus::timbre_language::GOAL_POLICY}else if harmonic{music::GOAL_POLICY}else{EXTENDED_POLICY},"goal":goal,"retainedPreviousSections":previous.len()-first,
        "levelDecision":level_proof,"dynamicDecision":dynamic_proof,"expressiveDecisions":proofs,
        "claimsObservedFuture":false,"independentMusicalQualityAccepted":false}))
}
#[cfg(test)]mod tests{
 use super::*;
 #[test]fn expressive_goal_uses_real_optional_grammar_and_termination()->Result<()>{
    let mut calls=0usize;
    let out=compose_extended(&[],512,384,&mut|prefix,choices|{
        calls+=1;
        let selected=if choices==LEVELS{1}else if choices==DYNAMICS{0}
            else if choices==["","\n",","]{if prefix.contains("rapid sample variation"){0}else{2}}
            else if choices.contains(&"f"){choices.iter().position(|v|*v=="f").unwrap()}
            else if choices.contains(&"r"){choices.iter().position(|v|*v=="r").unwrap()}
            else{0};
        Ok((selected,json!({"selected":selected})))
    })?;
    assert_eq!(out["goal"],"Sound, quiet, rising dynamics, frequent level rises, rapid sample variation");
    assert!(calls>=6);
    let quiet=compose_extended(&[],512,384,&mut|_,_|Ok((0,json!({}))))?;
    assert_eq!(quiet["goal"],"Sound, very quiet, rising dynamics");
    let bounded=compose_extended(&[],512,384,&mut|_,options|{
        if options==["","\n",","]{Err("E_BUDGET: optional expressive Sound goal".into())}else{Ok((0,json!({})))}
    })?;
    assert_eq!(bounded["goal"],quiet["goal"]);Ok(())
 }
 #[test]fn learned_branches_keep_literal_previous_context_and_distinct_goal_choices()->Result<()>{
    let previous=vec!["Sound, quiet, steady dynamics".to_owned()];
    let mut prefixes=Vec::new();let out=compose(&previous,512,384,&mut|prefix,choices|{
        prefixes.push(prefix.to_owned());let i=if choices.len()==4{3}else{0};Ok((i,json!({"selected":i})))
    })?;
    assert_eq!(out["goal"],"Sound, high level, rising dynamics, higher level than preceding");
    assert_eq!(prefixes,vec!["Sound, quiet, steady dynamics\nSound, ","Sound, quiet, steady dynamics\nSound, high level, "]);
    let other=compose(&previous,512,384,&mut|_,choices|Ok((if choices.len()==4{0}else{1},json!({}))))?;
    assert_ne!(other["goal"],out["goal"]);assert_eq!(other["claimsObservedFuture"],false);
    Ok(())
 }
 #[test]fn new_source_goal_can_select_generic_observed_harmonic_clause_from_actual_branch_callback()->Result<()>{
    let out=compose_harmonic(&[],512,384,&mut|prefix,options|{
        let i=if options==LEVELS {2} else if options==DYNAMICS {2}
            else if options==["","\n",","]{if prefix.contains("stable pitch-class energy"){0}else{2}}
            else if options.contains(&"f"){options.iter().position(|v|*v=="f").unwrap()}
            else if options.contains(&"s"){options.iter().position(|v|*v=="s").unwrap()}
            else if options.contains(&"t"){options.iter().position(|v|*v=="t").unwrap()}
            else {0};
        Ok((i,json!({"selected":i})))
    })?;
    assert_eq!(out["expressiveVocabularyPolicy"],crate::owned_sound_corpus::harmonic_language::GOAL_POLICY);
    assert!(out["goal"].as_str().unwrap().contains("focused pitch-class energy"));
    assert!(!out["claimsObservedFuture"].as_bool().unwrap());Ok(())
 }

}
