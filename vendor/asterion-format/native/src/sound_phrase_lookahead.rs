//! Original acoustic form planning in the acquired non-invertible language.
//! Only generic relative level, dynamics and contrast goals are predicted.
//! No notes, pitch-class ordering, imported score, source waveform or future
//! target is accepted. A rolling two-section horizon allows the present
//! proposal to reconsider a locally plausible but less coherent successor.
use crate::Result;
use serde_json::{json,Value};
use super::{goal_reconsider,ensemble_goal,role_context};
use crate::owned_sound_corpus::whole_form::Clock;
pub(super) const POLICY:&str="asterion.sound-acquired-phrase-lookahead/1";
pub(super) const LEVELS:&[&str]=&["very quiet","quiet","moderate level","high level"];
pub(super) const DYNAMICS:&[&str]=&["rising dynamics","falling dynamics","steady dynamics"];
const RELATION:[&str;3]=["lower level than preceding","similar level to preceding","higher level than preceding"];
#[derive(Clone,Copy)]pub(super) struct Measure{pub current:f64,pub future:f64}
pub(super) struct Request<'a>{pub next:u64,pub clock:Clock,pub role:Option<&'a Value>,pub companion:Option<ensemble_goal::Companion<'a>>}
impl<'a> Request<'a>{
    pub(super) fn open(q:&'a Value,rate:u64,section:usize)->Result<Option<Self>>{
        let Some(row)=q.get("phraseLookahead")else{return Ok(None)};
        let keys=2+usize::from(row.get("nextRole").is_some())+usize::from(row.get("nextCompanion").is_some());
        if row.as_object().is_none_or(|v|v.len()!=keys)||row["policy"]!=POLICY||q["mode"]!="compose-acoustic-goal"{
            return Err("E_SCOPE: exact original Sound phrase horizon".into());
        }
        let at=q["wholeForm"]["position"].as_u64().ok_or("E_CLOCK: current original phrase origin")?;
        let total=q["wholeForm"]["totalFrames"].as_u64().ok_or("E_CLOCK: complete original phrase extent")?;
        let next=row["nextPosition"].as_u64().filter(|v|*v>at&&*v<total).ok_or("E_CLOCK: actual next original section boundary")?;
        let role=row.get("nextRole");
        if role.is_some()!=q.get("originalRoleContext").is_some()||row.get("nextCompanion").is_some()!=q.get("ensembleCompanion").is_some(){
            return Err("E_SCOPE: same independent role and ensemble in original phrase horizon".into());
        }
        if let Some(role)=role{
            let current=&q["originalRoleContext"];
            role_context::Context::lesson(role,rate)?;
            if role["authoredForm"]!=current["authoredForm"]||role["role"]!=current["role"]||role["section"]!=section+1||
                current["sectionEnd"]!=next||role["sectionStart"]!=next||role["totalFrames"]!=total{
                return Err("E_CLOCK: next original role does not follow current authored section".into());
            }
        }
        // The ensemble companion is a real already materialized other
        // original layer, never the current role's future audio. Use the
        // same peer-space cost at the exact next section.
        let companion=if let Some(v)=row.get("nextCompanion"){
            Some(ensemble_goal::Companion::from_row(v,section+1)?)
        }else{None};
        Ok(Some(Self{next,clock:Clock::new(next,total,rate)?,role,companion}))
    }
}
/// A fair conditional comparison must retain exactly the same complete
/// previous-section suffix, even when present alternatives differ in width.
/// The lookahead's mandatory next direction is measured in its own clock.
fn generic(goal:&str)->bool{
    let rows=goal.split(", ").collect::<Vec<_>>();if rows.len()<3||rows[0]!="Sound"||!LEVELS.contains(&rows[1])||!DYNAMICS.contains(&rows[2]){return false;}
    let mut seen=std::collections::BTreeSet::new();
    let groups:&[&[&str]]=&[&RELATION,&["strong level contrast"],&["frequent level rises","occasional level rises"],
        &["rapid sample variation","smooth sample variation"],&["narrow stereo difference","broad stereo difference"],
        crate::owned_sound_corpus::harmonic_language::FOCUS,crate::owned_sound_corpus::harmonic_language::CHANGE,
        crate::owned_sound_corpus::timbre_language::BANDS,crate::owned_sound_corpus::timbre_language::DENSITY];
    rows[3..].iter().all(|clause|groups.iter().position(|g|g.contains(clause)).is_some_and(|i|seen.insert(i)))
}
pub(super) fn common(previous:&[String],a:&str,z:&str,form:usize)->Option<String>{
    // The prospective native path consumes only its own closed generic
    // vocabulary. Never let a foreign score, transcript, note sequence or
    // arbitrary earlier text enter this learned form lookahead.
    if !generic(a)||!generic(z)||previous.last().is_some_and(|s|!generic(s)){return None;}
    let next="Sound, moderate level, falling dynamics, higher level than preceding".len()+2;
    let mut used=a.len().max(z.len()).checked_add(next)?.checked_add(1)?;
    if used>form{return None;}
    let mut first=previous.len();while first>0{
        let n=previous[first-1].len().checked_add(1)?;
        let Some(total)=used.checked_add(n).filter(|v|*v<=form)else{break};
        used=total;first-=1;
    }
    if previous[first..].iter().any(|s|!generic(s)){return None;}
    Some(previous[first..].join("\n"))
}
pub(super) fn join(prefix:&str,phrase:&str)->String{if prefix.is_empty(){phrase.to_owned()}else{format!("{prefix}\n{phrase}")}}
pub(super) fn next_phrase(current:&str,level:usize,dynamic:usize)->Result<String>{
    let prior=current.split(", ").nth(1).and_then(|v|LEVELS.iter().position(|x|*x==v)).ok_or("E_TYPE: actual original current acoustic level")?;
    let next=LEVELS.get(level).ok_or("E_MODEL: acquired next acoustic level")?;let direction=DYNAMICS.get(dynamic).ok_or("E_MODEL: acquired next acoustic dynamic")?;
    Ok(format!("Sound, {next}, {direction}, {}",RELATION[if level<prior{0}else if level>prior{2}else{1}]))
}
pub(super) fn alternative(previous:&[String],original:&str,seed:&str,capacity:usize,ensemble:bool)->Option<String>{
    // Same non-invertible grammar already used for original generation.
    // No earlier recording or exact musical event becomes a candidate.
    let seed=format!("{seed}/{POLICY}");
    if ensemble{goal_reconsider::rival_preserving_ensemble(original,previous,&seed,capacity)}else{goal_reconsider::rival(original,previous,&seed,capacity)}
}
pub(super) fn decision(original:&str,alternate:&str,base:Option<(Measure,String)>,challenger:Option<(Measure,String)>,next:u64)->Result<(String,Value)>{
    for (m,_) in base.iter().chain(challenger.iter()){
        if !m.current.is_finite()||m.current<0.||!m.future.is_finite()||m.future<0.{return Err("E_NUMERIC: finite acquired phrase path likelihood".into())}
    }
    let selected=base.as_ref().zip(challenger.as_ref()).is_some_and(|((a,_),(z,_))|z.future+1e-9<a.future&&
        z.current+z.future+1e-9<a.current+a.future);
    // Independent future *possibility*, not a scheduled commitment. The
    // next ordinary section still takes its own acquired seeded decision.
    let goal=if selected{alternate}else{original};let wire=|p:&Option<(Measure,String)>|p.as_ref().map(|(m,f)|json!({"currentNll":m.current,"nextNll":m.future,"abstractNextGoal":f}));
    Ok((goal.into(),json!({"policy":POLICY,"nextPosition":next,"originalGoal":original,"alternateGoal":alternate,
        "originalPath":wire(&base),"alternatePath":wire(&challenger),"selectedGoal":goal,"alternateSelected":selected,
        "claimsObservedFuture":false,"nextGoalCommitted":false,"sourceMusicUsed":false,"sourceEventsTransferred":false,"independentMusicalQualityAccepted":false})))
}
