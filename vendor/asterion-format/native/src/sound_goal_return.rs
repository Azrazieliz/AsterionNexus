//! Native original recurrence. Candidate phrases are earlier *generated
//! acoustic directions*, never a recording, note, score or source melody.
use crate::Result;
use serde_json::{json,Value};
use std::collections::BTreeSet;
pub(super) const POLICY:&str="asterion.sound-acquired-original-return/1";
const LEVEL:[&str;4]=["very quiet","quiet","moderate level","high level"];
const DYNAMIC:[&str;3]=["rising dynamics","falling dynamics","steady dynamics"];
const ACCENT:[&str;2]=["frequent level rises","occasional level rises"];
const RELATION:[&str;3]=["lower level than preceding","similar level to preceding","higher level than preceding"];
fn clauses(s:&str)->Option<Vec<&str>>{
    let out=s.split(", ").collect::<Vec<_>>();
    (out.len()>=3&&out[0]=="Sound"&&LEVEL.contains(&out[1])&&DYNAMIC.contains(&out[2])).then_some(out)
}
fn gesture(s:&str)->Option<(&str,&str)>{
    let rows=clauses(s)?;let mut accents=rows[3..].iter().filter(|a|ACCENT.contains(a));
    let a=*accents.next()?;if accents.next().is_some(){return None}Some((rows[2],a))
}
/// Preserve the independently sampled contemporary context when returning
/// to an earlier original gesture. The gesture is separable from harmony,
/// density, timbre, stereo and contrast; those remain the current learned
/// proposal, so a recurrent gesture can develop through different contexts.
fn varied(source:&str,proposal:&str,prior:&str,replace_dynamic:bool,replace_accent:bool)->Option<String>{
    let new=clauses(proposal)?;let before=clauses(prior)?;
    let (dynamic,accent)=gesture(source)?;
    let current=LEVEL.iter().position(|v|*v==new[1])?;let previous=LEVEL.iter().position(|v|*v==before[1])?;
    let relation=RELATION[if current<previous{0}else if current>previous{2}else{1}];
    let mut parts=vec!["Sound",new[1],if replace_dynamic{dynamic}else{new[2]},relation];
    parts.extend(new[3..].iter().copied().filter(|v|!RELATION.contains(v)));
    if replace_accent{
        let at=parts.iter().position(|v|ACCENT.contains(v));
        if let Some(at)=at{parts[at]=accent;}
        else{
            // The vocabulary admits accent after contrast and before
            // roughness/stereo. Do not disturb current harmonic/timbral
            // clauses or invent any unspecified contextual category.
            let at=parts.iter().position(|v|matches!(*v,
                "rapid sample variation"|"smooth sample variation"|
                "narrow stereo difference"|"broad stereo difference")).unwrap_or(parts.len());
            parts.insert(at,accent);
        }
    }
    Some(parts.join(", "))
}
pub(super) struct Candidate{pub source:usize,pub goal:String,pub variant:&'static str}
pub(super) fn candidates(previous:&[String],proposal:&str,eligible:&Value,score:usize)->Result<Vec<Candidate>>{
    let ids=eligible.as_array().ok_or("E_TYPE: original Sound recurrence extent")?;
    let mut list=BTreeSet::new();for row in ids{
        let id=usize::try_from(row.as_u64().ok_or("E_TYPE: original Sound recurrence section")?)?;
        if id>=previous.len()||!list.insert(id){return Err("E_CLOCK: exact earlier original Sound recurrence sections".into())}
    }
    if previous.len()<2{return Ok(Vec::new())}
    let prior=previous.last().unwrap();let mut unique=BTreeSet::new();let mut out=Vec::new();
    // Only the two newest distinct gestures are needed to establish a later
    // contrasting section. Avoid quadratic scans of long original works.
    let mut newest=None;let mut contrast=None;
    for (i,row) in previous.iter().enumerate().rev(){
        let Some(g)=gesture(row)else{continue};
        if newest.is_none(){newest=Some((i,g));}
        else if newest.is_some_and(|(_,a)|a!=g){contrast=Some(i);break}
    }
    // Reverse order keeps the nearest eligible instance of exactly the same
    // original direction; each distinct relation remains available.
    for i in list.into_iter().rev(){
        let Some(shape)=gesture(&previous[i])else{continue};
        let later=newest.and_then(|(at,g)|if g!=shape{Some(at)}else{contrast});
        if later.is_none_or(|at|at<=i){continue}
        // Whole gesture and two independently transferable components
        // compete in the measured continuation head. Prioritize the
        // paired gesture first when the measured execution grant is small.
        for (dynamic,accent,variant) in [(true,true,"paired"),(true,false,"dynamics"),(false,true,"accent")]{
            let Some(goal)=varied(&previous[i],proposal,prior,dynamic,accent)else{continue};
            if goal==proposal||goal.len()+2>score||!unique.insert(goal.clone()){continue}
            out.push(Candidate{source:i,goal,variant});
        }
    }
    Ok(out)
}
/// Use the same complete suffix and acquired native continuation evaluator
/// on each alternative. If another measured call is not admitted, the
/// incumbent sampled goal (or best measured return) remains available.
pub(super) fn choose(previous:&[String],proposal:&str,eligible:&Value,score:usize,form:usize,
    evaluate:&mut dyn FnMut(&str,&str)->Result<Option<f64>>)->Result<(String,Value)>{
    let choices=candidates(previous,proposal,eligible,score)?;
    let mut receipt=json!({"policy":POLICY,"originalGoal":proposal,"selectedSource":Value::Null,"selectedMotifComponent":Value::Null,
        "eligibleAlternatives":choices.len(),"evaluatedAlternatives":0,"claimsObservedFuture":false,"rawAudioReused":false});
    if choices.is_empty(){return Ok((proposal.into(),receipt))}
    let longest=choices.iter().map(|c|c.goal.len()).max().unwrap_or(0).max(proposal.len());
    let mut first=previous.len();let mut used=longest+2;
    while first>0{
        let n=previous[first-1].len().checked_add(1).ok_or("E_LIMIT: prior original Sound goal")?;
        if used.checked_add(n).is_none_or(|x|x>form){break}
        used+=n;first-=1;
    }
    if first==previous.len(){return Ok((proposal.into(),receipt))}
    let prefix=previous[first..].join("\n");
    let Some(base)=evaluate(&prefix,proposal)?else{return Ok((proposal.into(),receipt))};
    if !base.is_finite()||base<0.{return Err("E_NUMERIC: acquired original Sound goal loss".into())}
    let mut loss=base;let mut selected=None;let mut count=0;
    for (at,candidate) in choices.iter().enumerate(){
        let Some(nll)=evaluate(&prefix,&candidate.goal)?else{break};
        if !nll.is_finite()||nll<0.{return Err("E_NUMERIC: acquired original Sound return loss".into())}
        count+=1;
        if nll+1e-9<loss{loss=nll;selected=Some(at);}
    }
    receipt["originalConditionalNll"]=json!(base);receipt["selectedConditionalNll"]=json!(loss);
    receipt["evaluatedAlternatives"]=json!(count);receipt["retainedPreviousSections"]=json!(previous.len()-first);
    let goal=if let Some(at)=selected{let c=&choices[at];receipt["selectedSource"]=json!(c.source);receipt["selectedMotifComponent"]=json!(c.variant);c.goal.clone()}else{proposal.to_owned()};
    Ok((goal,receipt))
}
#[cfg(test)]mod tests{
 use super::*;
 #[test]fn actual_acquired_comparison_distinguishes_return_from_new_phrase_and_preserves_level()->Result<()>{
    let a="Sound, quiet, rising dynamics, occasional level rises, narrow stereo difference";
    let b="Sound, moderate level, falling dynamics, frequent level rises, broad stereo difference";
    let z="Sound, high level, steady dynamics, higher level than preceding, broad stereo difference";
    let prior=vec![a.into(),b.into()];
    let (selected,receipt)=choose(&prior,z,&json!([0,1]),384,512,&mut|prefix,goal|{
        assert_eq!(prefix,format!("{a}\n{b}"));Ok(Some(if goal==z{1.2}else{0.5}))
    })?;
    assert_eq!(receipt["selectedSource"],0);
    assert_eq!(selected,"Sound, high level, rising dynamics, higher level than preceding, occasional level rises, broad stereo difference");
    assert_eq!(receipt["selectedMotifComponent"],"paired");
    let (original,receipt)=choose(&prior,z,&json!([0,1]),384,512,&mut|_,goal|Ok(Some(if goal==z{0.2}else{1.})))?;
    assert_eq!(original,z);assert!(receipt["selectedSource"].is_null());
    assert!(choose(&prior,z,&json!([2]),384,512,&mut|_,_|Ok(None)).is_err());Ok(())
 }
}
