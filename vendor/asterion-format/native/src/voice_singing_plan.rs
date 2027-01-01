//! Validate an independently constructed original vocal score and its
//! acquired literal alignment before lowering to the exact native singing
//! renderer. No score retrieval, melody transcription or performer identity.
use crate::Result;
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
pub(crate) const POLICY:&str="asterion.voice-acquired-original-singing-plan/1";
fn uint(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_EVIDENCE: integral singing plan index")?)?)}
fn text(v:&Value)->Result<&str>{v.as_str().filter(|v|!v.is_empty()).ok_or_else(||"E_EVIDENCE: literal original singing plan field".into())}
fn exact(v:&Value,keys:&[&str])->bool{v.as_object().is_some_and(|o|o.len()==keys.len()&&keys.iter().all(|k|o.contains_key(*k)))}
fn unit(v:&Value)->bool{v.as_f64().is_some_and(|v|v.is_finite()&&(0.0..=1.0).contains(&v))}
fn clock(v:&Value,rate:usize)->Result<usize>{
    if !exact(v,&["numerator","denominator"]){return Err("E_EVIDENCE: exact singing rational clock".into())}
    let n=uint(&v["numerator"])? as u128*rate as u128;let d=uint(&v["denominator"])? as u128;
    if d==0||n%d!=0{return Err("E_EVIDENCE: singing plan has a sub-sample clock".into())}Ok(usize::try_from(n/d)?)
}
/// Verify the independently acquired pronunciation covers the entire original
/// text, not an arbitrary sequence of learned phone IDs.
pub(crate) fn pronunciation(value:&Value,transcript:&str,inventory:&BTreeMap<u64,&str>,cap:usize)->Result<()> {
    if !exact(value,&["language","units"]){return Err("E_EVIDENCE: exact acquired singing pronunciation".into())}
    let language=text(&value["language"])?;let chars=transcript.chars().collect::<Vec<_>>();let mut support=vec![false;chars.len()];let mut prev=0;
    let units=value["units"].as_array().filter(|a|!a.is_empty()&&a.len()<=cap).ok_or("E_CAPACITY: original singing pronunciation units")?;
    for row in units{
        if !exact(row,&["phone","start","end","stress","boundary"]){return Err("E_EVIDENCE: exact singing phone fields".into())}
        let a=uint(&row["start"])?;let z=uint(&row["end"])?;let id=row["phone"].as_u64().ok_or("E_EVIDENCE: exact singing phone ID")?;
        if a<prev||z<a||z>chars.len()||inventory.get(&id).copied()!=Some(language)||!unit(&row["stress"])||!matches!(text(&row["boundary"])?,"none"|"syllable"|"word"|"phrase"|"sentence"){
            return Err("E_EVIDENCE: unbound singing phone or literal text span".into())}
        support[a..z].fill(true);prev=a;
    }
    if chars.iter().zip(support).any(|(c,covered)|!covered&&!c.is_whitespace()){return Err("E_EVIDENCE: incomplete acquired singing text".into())}Ok(())
}
#[derive(Debug)]struct Note{start:usize,frames:usize,hz:f64,a:usize,z:usize,id:String}
fn notes(value:&Value,transcript:&str,rate:usize,capacity:usize,maximum:usize)->Result<Vec<Note>>{
    if !exact(value,&["kind","notes"])||value["kind"]!="singing"{return Err("E_INCOMPLETE: original sung score not constructed".into())}
    let length=transcript.chars().count();let rows=value["notes"].as_array().filter(|a|!a.is_empty()&&a.len()<=capacity).ok_or("E_CAPACITY: original singing note count")?;
    let mut ids=BTreeSet::new();let mut result=Vec::new();let mut end=0;
    for row in rows{
        if !exact(row,&["id","start","duration","frequency_hz","text_start","text_end","register","effort","dynamics"]){return Err("E_EVIDENCE: exact original note fields".into())}
        let start=clock(&row["start"],rate)?;let frames=clock(&row["duration"],rate)?;let a=uint(&row["text_start"])?;let z=uint(&row["text_end"])?;let id=text(&row["id"])?;
        let hz=row["frequency_hz"].as_f64().filter(|v|v.is_finite()&&*v>=1.&&*v<rate as f64/2.).ok_or("E_EVIDENCE: actual planned note frequency")?;
        // Gaps are exact original rests, not phone durations. Reject only
        // overlapping scores; native waveform runs are split at the gaps.
        if start<end||frames==0||start.checked_add(frames).is_none_or(|v|v>maximum)||a>=z||z>length||!ids.insert(id)||text(&row["register"])?.is_empty()||!unit(&row["effort"])||!unit(&row["dynamics"]){
            return Err("E_INCOMPLETE: original singing plan overlaps or exceeds supported phrase clock".into())}
        result.push(Note{start,frames,hz,a,z,id:id.into()});end=start+frames;
    }Ok(result)
}
pub(crate) fn score(value:&Value,transcript:&str,rate:usize,capacity:usize,maximum:usize)->Result<()>{notes(value,transcript,rate,capacity,maximum).map(|_|())}
/// Select an unchanged acquired second lane against a generated original
/// first lane. This is a transparent interval/clock admission, not a learned
/// polyphonic score model or a claim of artistic quality.
pub(crate) const PARTNER_POLICY:&str="asterion.voice-native-original-paired-score/1";
pub(crate) fn paired_score(first:&Value,first_text:&str,second:&Value,second_text:&str,rate:usize,capacity:usize,maximum:usize)->Result<Value>{
    pair(first,first_text,second,second_text,rate,capacity,maximum,false)
}
pub(crate) fn conditioned_pair(first:&Value,first_text:&str,second:&Value,second_text:&str,rate:usize,capacity:usize,maximum:usize)->Result<Value>{
    pair(first,first_text,second,second_text,rate,capacity,maximum,true)
}
fn pair(first:&Value,first_text:&str,second:&Value,second_text:&str,rate:usize,capacity:usize,maximum:usize,conditioned:bool)->Result<Value>{
    let a=notes(first,first_text,rate,capacity,maximum)?;let z=notes(second,second_text,rate,capacity,maximum)?;
    if !conditioned&&first_text==second_text{return Err("E_EVIDENCE: legacy paired original roles need distinct lyrics".into())}
    let extent=a.last().unwrap().start+a.last().unwrap().frames;
    if z.last().unwrap().start+z.last().unwrap().frames!=extent{return Err("E_CLOCK: paired original voices lack a shared extent".into())}
    if conditioned{
        let ctx=crate::voice_ensemble_context::project_score(first,rate,capacity,maximum)?;
        crate::voice_ensemble_context::independent_target(&ctx,second,rate,capacity,maximum)?;
    }
    let(mut i,mut j,mut overlap,mut distinct)=(0,0,0usize,0usize);let mut intervals=Vec::new();
    while i<a.len()&&j<z.len(){let x=&a[i];let y=&z[j];let end=x.start+x.frames;let end2=y.start+y.frames;
        let first=x.start.max(y.start);let last=end.min(end2);
        if first<last{let cents=1200.*libm::log2(y.hz/x.hz).abs();let pc=(cents/100.).round() as i64%12;
            // Low-order tempered consonance only; do not claim independent
            // counterpoint or musical excellence from this narrow admission.
            if !conditioned&&((cents/100.-(cents/100.).round()).abs()>0.35||![0,3,4,5,7,8,9].contains(&pc)){return Err("E_EVIDENCE: unsupported simultaneous original harmonic interval".into())}
            overlap+=last-first;if if conditioned{cents>1e-5}else{pc!=0}{distinct+=last-first;}
            intervals.push(json!({"first":first,"end":last,"aHz":x.hz,"bHz":y.hz,"pitchClass":pc}));
        }
        if end<=end2{i+=1}if end2<=end{j+=1}
    }
    if overlap==0||distinct==0{return Err("E_EVIDENCE: no distinct simultaneous original harmonic support".into())}
    Ok(json!({"policy":if conditioned{crate::voice_ensemble_context::POLICY}else{PARTNER_POLICY},"sampleRate":rate,"frames":extent,"overlapFrames":overlap,"distinctFrames":distinct,"intervals":intervals,
        "firstScore":crate::operative::digest("original-paired-first-score",first)?,"secondScore":crate::operative::digest("original-paired-second-score",second)?,
        "learnedPolyphonicComposer":false,"independentMusicalQualityAccepted":false}))
}
/// Allocate each independently acquired note's exact sample count across
/// its aligned phone segments. Largest remainder preserves the full literal
/// score clock including nonintegral weights; no phone disappears.
fn allocate(weights:&[f64],frames:usize)->Result<Vec<usize>>{
    if weights.is_empty()||frames<weights.len()||weights.iter().any(|v|!v.is_finite()||*v<1e-12){return Err("E_EVIDENCE: original note phone timing support".into())}
    let max=weights.iter().copied().fold(0.,f64::max);let normalized=weights.iter().map(|v|v/max).collect::<Vec<_>>();let sum=normalized.iter().sum::<f64>();
    let remaining=frames-weights.len();let mut fractions=Vec::new();let mut out=Vec::new();let mut used=0usize;
    for(i,v)in normalized.into_iter().enumerate(){let ideal=v/sum*remaining as f64;let base=ideal.floor() as usize;used=used.checked_add(base).ok_or("E_LIMIT: original note timing")?;out.push(base+1);fractions.push((i,ideal-base as f64));}
    let left=remaining.checked_sub(used).ok_or("E_NUMERIC: original note allocation")?;if left>fractions.len(){return Err("E_NUMERIC: original note remainder".into())}
    fractions.sort_by(|a,z|z.1.total_cmp(&a.1).then_with(||a.0.cmp(&z.0)));
    for &(i,_)in fractions.iter().take(left){out[i]+=1;}if out.iter().sum::<usize>()!=frames{return Err("E_CLOCK: original note allocation lost frames".into())}Ok(out)
}
pub(crate) fn lower(pronunciation:&Value,score:&Value,alignment:&Value,transcript:&str,rate:usize,capacity:usize,maximum:usize)->Result<Value>{
    let notes=notes(score,transcript,rate,capacity,maximum)?;
    let units=pronunciation["units"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: acquired original singing units")?;
    if !exact(alignment,&["segments"]){return Err("E_EVIDENCE: exact acquired singing alignment".into())}
    let segments=alignment["segments"].as_array().filter(|v|!v.is_empty()&&v.len()<=capacity).ok_or("E_CAPACITY: actual native singing segment count")?;
    let ids=notes.iter().enumerate().map(|(i,n)|(n.id.as_str(),i)).collect::<BTreeMap<_,_>>();
    let mut previous=(0usize,0usize);let mut by_note=vec![Vec::<(usize,f64)>::new();notes.len()];
    for s in segments{
        if !exact(s,&["phone_index","note_id","weight"]){return Err("E_EVIDENCE: exact singing alignment segment fields".into())}
        let i=uint(&s["phone_index"])?;let j=*ids.get(text(&s["note_id"])?).ok_or("E_EVIDENCE: unknown original singing note")?;
        let u=units.get(i).ok_or("E_EVIDENCE: unknown original singing phone")?;let n=&notes[j];
        if i+1<previous.0||i>previous.0||j+1<previous.1||j>previous.1||uint(&u["start"])?.max(n.a)>=uint(&u["end"])?.min(n.z){return Err("E_EVIDENCE: detached or reordered singing alignment".into())}
        let weight=s["weight"].as_f64().filter(|v|v.is_finite()&&*v>=1e-12).ok_or("E_EVIDENCE: positive acquired singing alignment weight")?;
        by_note[j].push((i,weight));previous=(i+1,j+1);
    }
    if previous!=(units.len(),notes.len()){return Err("E_INCOMPLETE: acquired singing alignment omitted literal material".into())}
    let mut phones=Vec::new();let mut rendered=Vec::new();let mut rests=Vec::new();let mut start=0;
    for (n,segments)in notes.iter().zip(by_note){
        let gap=n.start.checked_sub(start).ok_or("E_CLOCK: overlapping original sung phrase")?;start=n.start;
        let durations=allocate(&segments.iter().map(|(_,w)|*w).collect::<Vec<_>>(),n.frames)?;
        for (i,((phone,_),frames))in segments.into_iter().zip(durations).enumerate(){
            rests.push(if i==0{gap}else{0});phones.push(units[phone]["phone"].clone());rendered.push(json!({"frequency_hz":n.hz,"samples":frames}));start+=frames;
        }
    }
    let mut result=json!({"policy":POLICY,"language":text(&pronunciation["language"])?,"phones":phones,"notes":rendered,"frames":start,
        "independentOriginalityAccepted":false,"independentMusicalQualityAccepted":false});
    if rests.iter().any(|v|*v>0){result["restsBefore"]=json!(rests);}
    Ok(result)
}
#[cfg(test)]mod tests{
 use super::*;
 #[test]fn paired_score_preserves_two_distinct_native_candidates_and_exact_overlap()->Result<()>{
    let score=|hz:f64,n:usize|json!({"kind":"singing","notes":[{"id":"n","start":{"numerator":0,"denominator":1000},"duration":{"numerator":n,"denominator":1000},"frequency_hz":hz,"text_start":0,"text_end":1,"register":"generic","effort":0.5,"dynamics":0.5}]});
    // Structural values only, no generated melody or recording.
    let a=score(200.,80);let b=score(300.,80);let pair=paired_score(&a,"a",&b,"b",1000,8,100)?;
    assert_eq!(pair["distinctFrames"],80);assert_eq!(pair["intervals"][0]["pitchClass"],7);
    assert!(paired_score(&a,"a",&a,"b",1000,8,100).is_err());
    assert!(paired_score(&a,"a",&score(300.,70),"b",1000,8,100).is_err());
    assert!(paired_score(&a,"a",&b,"a",1000,8,100).is_err());Ok(())
 }
 #[test]fn conditioned_shared_lyrics_require_independent_overlapping_pitch()->Result<()>{
    let score=|hz:f64,n:usize|json!({"kind":"singing","notes":[{"id":"n","start":{"numerator":0,"denominator":1000},"duration":{"numerator":n,"denominator":1000},"frequency_hz":hz,"text_start":0,"text_end":1,"register":"generic","effort":0.5,"dynamics":0.5}]});
    let a=score(200.,80);let b=score(271.19,80);let pair=conditioned_pair(&a,"a",&b,"a",1000,8,100)?;
    assert_eq!(pair["policy"],crate::voice_ensemble_context::POLICY);
    assert_eq!(pair["distinctFrames"],80);assert_eq!(pair["frames"],80);
    assert!(conditioned_pair(&a,"a",&a,"a",1000,8,100).is_err());
    assert!(conditioned_pair(&a,"a",&score(271.19,70),"a",1000,8,100).is_err());
    assert!(paired_score(&a,"a",&b,"a",1000,8,100).is_err());Ok(())
 }
 #[test]fn exact_weighted_alignment_retains_all_clock_and_refuses_omissions()->Result<()>{
    let p=json!({"language":"en","units":[{"phone":1,"start":0,"end":1,"stress":0.5,"boundary":"none"},{"phone":2,"start":0,"end":1,"stress":0.5,"boundary":"word"}]});
    pronunciation(&p,"a",&BTreeMap::from([(1,"en"),(2,"en")]),8)?;
    let note=json!({"id":"n","start":{"numerator":0,"denominator":1000},"duration":{"numerator":11,"denominator":1000},"frequency_hz":200.,"text_start":0,"text_end":1,"register":"generic","effort":0.5,"dynamics":0.5});
    let score=json!({"kind":"singing","notes":[note]});let a=json!({"segments":[{"phone_index":0,"note_id":"n","weight":1.},{"phone_index":1,"note_id":"n","weight":2.}]});
    let r=lower(&p,&score,&a,"a",1000,8,100)?;assert_eq!(r["phones"],json!([1,2]));assert_eq!(r["frames"],11);assert_eq!(r["notes"][0]["samples"],4);assert_eq!(r["notes"][1]["samples"],7);
    let mut incomplete=a.clone();incomplete["segments"].as_array_mut().unwrap().pop();assert!(lower(&p,&score,&incomplete,"a",1000,8,100).is_err());
    let mut gap=score.clone();gap["notes"][0]["start"]["numerator"]=json!(1);let with_gap=lower(&p,&gap,&a,"a",1000,8,100)?;assert_eq!(with_gap["restsBefore"],json!([1,0]));assert_eq!(with_gap["frames"],12);
    let mut repeated=score.clone();let mut second=repeated["notes"][0].clone();second["id"]=json!("m");second["start"]["numerator"]=json!(11);second["duration"]["numerator"]=json!(6);
    repeated["notes"].as_array_mut().unwrap().push(second);let alignment=json!({"segments":[{"phone_index":0,"note_id":"n","weight":1.},{"phone_index":0,"note_id":"m","weight":1.},{"phone_index":1,"note_id":"m","weight":1.}]});
    let plan=lower(&p,&repeated,&alignment,"a",1000,8,100)?;assert_eq!(plan["phones"],json!([1,1,2]));assert_eq!(plan["frames"],17);assert!(plan.get("restsBefore").is_none());
    repeated["notes"][1]["start"]["numerator"]=json!(15);let plan=lower(&p,&repeated,&alignment,"a",1000,8,100)?;assert_eq!(plan["restsBefore"],json!([0,4,0]));assert_eq!(plan["frames"],21);
    repeated["notes"][1]["start"]["numerator"]=json!(10);assert!(lower(&p,&repeated,&alignment,"a",1000,8,100).is_err());Ok(())
 }
}
