//! New source-edition Sound conditioning law. A waveform target is not an
//! authored instruction. The continuation predictor receives only independently
//! retained descriptive genre and causal history/plan. Synthetic acoustic
//! language is an observed *target* for the lexical structure head, never a
//! hidden future waveform input; supervised requested acoustic goals remain
//! available as separate explicit source-free exercises.
use serde_json::Value;
pub(crate) const POLICY:&str="asterion.sound-causal-production-curriculum/1";
pub(crate) const INTENT_POLICY:&str="asterion.sound-compositional-intent-course/1";

/// The source metadata was separately read and verified by observed_terms.
/// Do not use identifying title, artist or album as automatic generation cues.
/// Genre is an optional admittedly coarse style term; no inferred genre is
/// asserted. Retain complete owner-facing text within the actual token room.
pub(crate) fn intent(observation:&Value,room:usize,style:bool)->String{
    let generic="Sound";
    if style{
        if let Some(genre)=observation["sourceMetadata"]["genre"].as_str().filter(|s|!s.trim().is_empty()&&!s.chars().any(char::is_control)){
            let description=format!("Sound, genre: {}",genre.trim());
            if description.len()+2<=room{return description;}
        }
    }
    generic.to_owned()
}
/// Natural-language descriptions with independently observed acoustic terms.
/// These are vocabulary supervision, not a reconstruction, score, or inferred
/// creative intent. No melody, notes, lyrics, existing title or artist name.
pub(crate) fn acoustic_target(observation:&Value,base:&str,room:usize)->String{
    let mut out=base.to_owned();
    let mut add=|text:&str|{if out.len()+text.len()+4<=room{out.push_str(", ");out.push_str(text);}};
    let rms=observation["rmsMilli"].as_f64().filter(|v|v.is_finite()&&*v>=0.);
    if let Some(rms)=rms{add(if rms<50.{"very quiet"}else if rms<200.{"quiet"}else if rms<500.{"moderate level"}else{"high level"});}
    let levels:Vec<f64>=observation["bins"].as_array().into_iter().flatten().filter_map(|row|row[0].as_f64().filter(|v|v.is_finite()&&*v>=0.)).collect();
    if levels.len()>=4{
        let early=levels[..levels.len()/2].iter().sum::<f64>()/(levels.len()/2)as f64;
        let late=levels[levels.len()/2..].iter().sum::<f64>()/(levels.len()-levels.len()/2)as f64;
        if early+late>1e-8{
            let trend=(late-early)/(late+early);
            add(if trend>0.15{"rising dynamics"}else if trend< -0.15{"falling dynamics"}else{"steady dynamics"});
        }
        let maximum=levels.iter().copied().fold(0.,f64::max);let minimum=levels.iter().copied().fold(f64::INFINITY,f64::min);
        if maximum+minimum>1e-8&&(maximum-minimum)/(maximum+minimum)>0.4{add("strong level contrast");}
    }
    if observation["spectrum"]["measuredWindows"].as_u64().is_some_and(|n|n>0){
        if let Some(hz)=observation["spectrum"]["centroidHz"].as_u64(){
            add(if hz<500{"low spectral center"}else if hz<3000{"mid spectral center"}else{"high spectral center"});
        }
    }
    out
}
/// Learn how a partial, independently editable acoustic request changes
/// the actual generated form. The controls are generic noninvertible
/// descriptions measured from the selected original, never a sequence
/// of notes, words, performer attributes, or original identity. Varying
/// the observed axes and linguistic form prevents teaching the same
/// fixed complete target description every visit.
pub(crate) fn intent_lesson(ordinal:u64,round:u64)->bool{
    // Do not collapse free original invention into fully controlled
    // reconstruction. Every source retains control-free lessons.
    ordinal.wrapping_add(round.wrapping_mul(3))%5!=0
}
fn partial(base:&str,axes:&[&str],room:usize,ordinal:u64,round:u64)->Option<String>{
    if axes.is_empty()||!intent_lesson(ordinal,round){return None}
    let seed=ordinal.wrapping_add(round.wrapping_mul(7));
    let offset=(seed%axes.len()as u64)as usize;
    // At least one axis when space permits, with single-axis and
    // combinatorial lessons on later observations. No unobserved label.
    let requested=1+((seed/axes.len()as u64)%axes.len()as u64)as usize;
    let mut out=match seed%3{
        0=>format!("{base} with "),
        1=>format!("{base}; direction: "),
        _=>format!("Create {base} with "),
    };
    let initial=out.len();let mut used=0usize;
    for step in 0..axes.len(){
        let term=axes[(step+offset)%axes.len()];
        let delimiter=if used==0{""}else{", "};
        if out.len()+delimiter.len()+term.len()+2>room{continue}
        out.push_str(delimiter);out.push_str(term);used+=1;
        if used==requested{break}
    }
    (out.len()>initial).then_some(out)
}
pub(crate) fn local_intent(observation:&Value,base:&str,room:usize,ordinal:u64,round:u64)->Option<String>{
    let measured=acoustic_target(observation,base,usize::MAX);
    // Existing broad vocabulary is explicitly measured on the decoded
    // interval. Preserve whole phrases rather than exposing numeric targets.
    let prefix=format!("{base}, ");
    let mut axes=measured.strip_prefix(&prefix).map(|s|s.split(", ").collect::<Vec<_>>()).unwrap_or_default();
    if let Some(side)=observation["stereo"]["sideEnergyPermille"].as_f64().filter(|v|v.is_finite()&&(0.0..=1000.0).contains(v)){
        if side<80.{axes.push("narrow stereo difference")}else if side>350.{axes.push("broad stereo difference")}
    }
    partial(base,&axes,room,ordinal,round)
}
/// Cover the actual arrangement's global relationships without carrying
/// its ordered section sequence into the instruction encoder. Its final
/// section and all other independently observed ordinal targets remain
/// held by the native causal form objective, not embedded in the brief.
pub(crate) fn form_intent(form:&str,base:&str,room:usize,ordinal:u64,round:u64)->Option<String>{
    let rows=form.lines().filter(|s|s.starts_with("Sound, ")).collect::<Vec<_>>();
    if rows.len()<2{return None}
    let levels=["very quiet","quiet","moderate level","high level"];
    let dynamics=["rising dynamics","falling dynamics","steady dynamics"];
    let mut seen_levels=[0usize;4];let mut seen_dynamics=[0usize;3];
    let mut smooth=0usize;let mut rapid=0usize;let mut frequent=0usize;let mut broad=0usize;let mut narrow=0usize;
    for row in &rows{
        for clause in row.split(", "){
            if let Some(i)=levels.iter().position(|v|*v==clause){seen_levels[i]+=1;}
            if let Some(i)=dynamics.iter().position(|v|*v==clause){seen_dynamics[i]+=1;}
            match clause{"smooth sample variation"=>smooth+=1,"rapid sample variation"=>rapid+=1,
                "frequent level rises"=>frequent+=1,"broad stereo difference"=>broad+=1,"narrow stereo difference"=>narrow+=1,_=>{}}
        }
    }
    let mut axes=Vec::new();
    if seen_levels.iter().filter(|n|**n>0).count()>1{axes.push("contrasting section levels")}
    else if let Some(i)=seen_levels.iter().position(|n|*n==rows.len()){axes.push(levels[i]);}
    if seen_dynamics[0]>0&&seen_dynamics[1]>0{axes.push("contrasting rising and falling dynamics")}
    else if let Some(i)=seen_dynamics.iter().position(|n|*n==rows.len()){axes.push(dynamics[i]);}
    if smooth>0&&rapid>0{axes.push("contrasting smooth and rapid textures")}
    else if smooth>rows.len()/2{axes.push("mostly smooth sample variation")}
    else if rapid>rows.len()/2{axes.push("mostly rapid sample variation")}
    if frequent>rows.len()/2{axes.push("frequent level rises")}
    if broad>0&&narrow>0{axes.push("changing stereo width")}
    else if broad>rows.len()/2{axes.push("broad stereo difference")}
    else if narrow>rows.len()/2{axes.push("narrow stereo difference")}
    partial(base,&axes,room,ordinal,round)
}

/// A deterministic curriculum interleaves source-free observed acoustic
/// goals with the ordinary under-specified production route. Continuation
/// never conditions on its own observed target descriptor.
pub(crate) fn style_lesson(ordinal:u64,round:u64)->bool{ordinal.wrapping_add(round)%4!=0}
pub(crate) fn acoustic_goal_lesson(ordinal:u64,round:u64)->bool{ordinal.wrapping_add(round)%4==3}

#[cfg(test)]mod tests{
 use super::*;use serde_json::json;
 #[test]fn coarse_intent_conditions_new_combinations_without_ordered_source(){
    let a="Sound, quiet, rising dynamics, smooth sample variation\nSound, high level, falling dynamics, rapid sample variation";
    let z="Sound, high level, falling dynamics, rapid sample variation\nSound, quiet, rising dynamics, smooth sample variation";
    let mut seen=std::collections::BTreeSet::new();
    for visit in 0..20{
        let first=form_intent(a,"Sound",256,visit,0);let reversed=form_intent(z,"Sound",256,visit,0);
        assert_eq!(first,reversed); // ordered target is never in the request
        if let Some(text)=first{assert!(!text.contains('\n'));assert!(text.len()+2<=256);seen.insert(text);}
    }
    assert!(seen.len()>3);
    assert!(form_intent(a,"Sound",8,1,1).is_none());
    assert!(form_intent("Sound","Sound",256,1,1).is_none());
 }
 #[test]fn ordinary_goal_is_invariant_to_future_samples_but_target_changes(){
    let a=json!({"sourceMetadata":{"genre":"ambient","title":"private title","artist":"example"},"rmsMilli":10,
        "bins":[[10],[15],[80],[90]],"spectrum":{"measuredWindows":2,"centroidHz":150}});
    let z=json!({"sourceMetadata":a["sourceMetadata"],"rmsMilli":650,
        "bins":[[900],[650],[15],[10]],"spectrum":{"measuredWindows":4,"centroidHz":6000}});
    let base=intent(&a,128,true);assert_eq!(base,intent(&z,128,true));
    assert_eq!(base,"Sound, genre: ambient");assert_ne!(acoustic_target(&a,&base,128),acoustic_target(&z,&base,128));
    assert!(acoustic_target(&z,&base,128).contains("falling dynamics"));assert_eq!(intent(&a,10,true),"Sound");
    assert_eq!(intent(&a,128,false),"Sound");
 }
}
