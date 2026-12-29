//! A complete acquired lexical comparison improves original acoustic
//! direction without any source recording or note sequence. The existing
//! first-token branches propose; one seeded whole-phrase competitor is
//! admitted to the same actual native conditional form head when resources
//! permit. No extra sample acquisition or externally prescribed art score.
use crate::Result;
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
pub(super) const POLICY:&str="asterion.sound-acquired-complete-direction/1";
const LEVEL:[&str;4]=["very quiet","quiet","moderate level","high level"];
const DYNAMIC:[&str;3]=["rising dynamics","falling dynamics","steady dynamics"];
const RELATION:[&str;3]=["lower level than preceding","similar level to preceding","higher level than preceding"];
const OPTIONAL:&[&[&str]]=&[
    &["frequent level rises","occasional level rises"],
    &["rapid sample variation","smooth sample variation"],
    &["narrow stereo difference","broad stereo difference"],
    crate::owned_sound_corpus::harmonic_language::FOCUS,
    crate::owned_sound_corpus::harmonic_language::CHANGE,
    crate::owned_sound_corpus::timbre_language::BANDS,
    crate::owned_sound_corpus::timbre_language::DENSITY,
];
fn clauses(goal:&str)->Option<Vec<&str>>{
    let rows=goal.split(", ").collect::<Vec<_>>();
    (rows.len()>=3&&rows[0]=="Sound"&&LEVEL.contains(&rows[1])&&DYNAMIC.contains(&rows[2])).then_some(rows)
}
/// Vary one dimension actually present in the learned original grammar.
/// Preserve all remaining clauses, correcting the mandatory relationship
/// to the preceding section if the level changes. This is a new candidate,
/// not an assertion that the changed direction is artistic improvement.
pub(super) fn rival(goal:&str,previous:&[String],seed:&str,capacity:usize)->Option<String>{
    rival_mode(goal,previous,seed,capacity,false)
}
pub(super) fn rival_preserving_ensemble(goal:&str,previous:&[String],seed:&str,capacity:usize)->Option<String>{
    rival_mode(goal,previous,seed,capacity,true)
}
fn rival_mode(goal:&str,previous:&[String],seed:&str,capacity:usize,ensemble:bool)->Option<String>{
    let rows=clauses(goal)?;
    let prior=previous.last().and_then(|s|clauses(s)).and_then(|r|LEVEL.iter().position(|v|*v==r[1]));
    let mut candidates=Vec::new();
    let mut consider=|parts:Vec<&str>|{
        let text=parts.join(", ");
        if text!=goal&&text.len()+2<=capacity&&!candidates.contains(&text){candidates.push(text);}
    };
    for (i,&level) in LEVEL.iter().enumerate().filter(|_|!ensemble){
        let mut next=rows.clone();next[1]=level;
        if let Some(prior)=prior{
            let at=next.iter().position(|v|RELATION.contains(v))?;
            next[at]=RELATION[if i<prior{0}else if i>prior{2}else{1}];
        }
        consider(next);
    }
    for &d in DYNAMIC.iter().filter(|_|!ensemble){let mut next=rows.clone();next[2]=d;consider(next);}
    for i in 3..rows.len(){
        if let Some(group)=OPTIONAL.iter().find(|group|group.contains(&rows[i])&&(!ensemble||!group.iter().any(|v|crate::owned_sound_corpus::timbre_language::BANDS.contains(v)))){
            for &clause in *group{let mut next=rows.clone();next[i]=clause;consider(next);}
        }
    }
    if candidates.is_empty(){return None}
    let mut h=Sha256::new();h.update(POLICY.as_bytes());h.update(seed.as_bytes());h.update((previous.len()as u64).to_le_bytes());h.update(goal.as_bytes());
    let digest=h.finalize();let at=u64::from_le_bytes(digest[..8].try_into().ok()?)%(candidates.len()as u64);
    Some(candidates.swap_remove(at as usize))
}
/// Compact suffix of the same original prior directions. Both proposals
/// receive identical complete history, not different truncated contexts.
pub(super) fn common_prefix(previous:&[String],a:&str,z:&str,form:usize)->Option<String>{
    let mut used=a.len().max(z.len()).checked_add(2)?;
    if used>form{return None}
    let mut first=previous.len();
    while first>0{
        let n=previous[first-1].len().checked_add(1)?;
        let Some(next)=used.checked_add(n).filter(|v|*v<=form)else{break};
        used=next;first-=1;
    }
    Some(previous[first..].join("\n"))
}
pub(super) fn choose(original:&str,alternate:&str,base:Option<f64>,challenger:Option<f64>)->Result<(String,Value)>{
    for loss in [base,challenger].into_iter().flatten(){if !loss.is_finite()||loss<0.{return Err("E_NUMERIC: original direction complete conditional loss".into())}}
    // Use this measured lexical comparison only when both candidates really
    // ran. It is not a statement of musical quality or subjective taste.
    let selected=base.zip(challenger).is_some_and(|(a,z)|z+1e-9<a);
    Ok(((if selected{alternate}else{original}).to_owned(),json!({"policy":POLICY,
        "sampledDirectionSha256":hex(original),"competingDirectionSha256":hex(alternate),
        "sampledCompleteTokenNll":base,"competingCompleteTokenNll":challenger,"competitorSelected":selected,
        "independentMusicalQualityAccepted":false,"sourceRecordingUsed":false})))
}
fn hex(s:&str)->String{format!("{:x}",Sha256::digest(s.as_bytes()))}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn complete_candidate_comparison_preserves_unmeasured_incumbent()->Result<()>{
        let previous=vec!["Sound, quiet, falling dynamics".into()];
        let original="Sound, high level, steady dynamics, higher level than preceding, narrow stereo difference";
        let alternate=rival(original,&previous,&"a".repeat(64),512).unwrap();
        assert_ne!(alternate,original);assert_eq!(Some(alternate.clone()),rival(original,&previous,&"a".repeat(64),512));
        let current=clauses(&alternate).unwrap();let at=LEVEL.iter().position(|v|*v==current[1]).unwrap();
        assert!(current.contains(&RELATION[if at<1{0}else if at>1{2}else{1}]));
        assert_eq!(common_prefix(&previous,original,&alternate,512),Some(previous[0].clone()));
        assert_eq!(choose(original,&alternate,Some(0.7),None)?.0,original);
        assert_eq!(choose(original,&alternate,Some(0.7),Some(0.4))?.0,alternate);
        Ok(())
    }
}
