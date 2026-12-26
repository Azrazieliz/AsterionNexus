//! Original high-level acoustic direction, not a score transcription or a
//! reconstruction. The acquired form head decides actual lexical branches
//! from the same observation vocabulary used for enrolled acoustic goals.
use crate::Result;
use serde_json::{json,Value};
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
#[cfg(test)]mod tests{
 use super::*;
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
}
