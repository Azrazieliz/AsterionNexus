//! New source-edition Sound conditioning law. A waveform target is not an
//! authored instruction. The continuation predictor receives only independently
//! retained descriptive genre and causal history/plan. Synthetic acoustic
//! language is an observed *target* for the lexical structure head, never a
//! hidden future waveform input; supervised requested acoustic goals remain
//! available as separate explicit source-free exercises.
use serde_json::Value;
pub(crate) const POLICY:&str="asterion.sound-causal-production-curriculum/1";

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
/// A deterministic curriculum interleaves source-free observed acoustic
/// goals with the ordinary under-specified production route. Continuation
/// never conditions on its own observed target descriptor.
pub(crate) fn style_lesson(ordinal:u64,round:u64)->bool{ordinal.wrapping_add(round)%4!=0}
pub(crate) fn acoustic_goal_lesson(ordinal:u64,round:u64)->bool{ordinal.wrapping_add(round)%4==3}

#[cfg(test)]mod tests{
 use super::*;use serde_json::json;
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
