//! Source-observed arrangement vocabulary for the actual E05 long-form
//! sequence head. This is non-invertible acoustic evidence, not a musical
//! score, melody, instrument attribution, tempo, or human section boundary.
use crate::Result;
pub(crate) const POLICY:&str="asterion.sound-observed-arrangement-language/1";
#[derive(Debug)]pub(crate) struct Observation{pub text:String,pub boundaries:Vec<usize>}
/// Describe consecutive observed intervals with explicit level, dynamic
/// progression, accent behaviour and channel relationship. Adapt the number
/// of spans to the actual observed clock and tokenizer budget, never truncate
/// an interval or add padding. Adjacent level contrasts supply relationships
/// that cannot be learned from shuffled isolated clips.
pub(crate) fn observe(raw:&[f32],valid:&[f32],channels:usize,extent:usize,count:usize,rate:usize,room:usize,visit:u64,
    charge:&dyn Fn(u64)->Result<()>)->Result<Option<Observation>>{
    observe_inner(raw,valid,channels,extent,count,rate,room,visit,None,charge)
}
pub(crate) fn observe_harmonic(raw:&[f32],valid:&[f32],channels:usize,extent:usize,count:usize,rate:usize,room:usize,visit:u64,memory:u64,
    charge:&dyn Fn(u64)->Result<()>)->Result<Option<Observation>>{
    observe_inner(raw,valid,channels,extent,count,rate,room,visit,Some((memory,false)),charge)
}
pub(crate) fn observe_timbre(raw:&[f32],valid:&[f32],channels:usize,extent:usize,count:usize,rate:usize,room:usize,visit:u64,memory:u64,
    charge:&dyn Fn(u64)->Result<()>)->Result<Option<Observation>>{
    observe_inner(raw,valid,channels,extent,count,rate,room,visit,Some((memory,true)),charge)
}
fn observe_inner(raw:&[f32],valid:&[f32],channels:usize,extent:usize,count:usize,rate:usize,room:usize,visit:u64, harmonic:Option<(u64,bool)>,
    charge:&dyn Fn(u64)->Result<()>)->Result<Option<Observation>>{
    if !(1..=2).contains(&channels)||extent<count||count==0||rate==0||extent.checked_mul(channels).is_none_or(|n|n>raw.len()||n>valid.len()){
        return Err("E_SHAPE: observed arrangement source clock".into());
    }
    let desired=(if visit%2==0{rate/3}else{rate/5}).max(2);
    // All candidate phrases are at most 168 UTF-8 bytes, including newline.
    // This is a safe admission calculation for the exact byte tokenizer, not
    // a fixed number of arrangement intervals.
    let spans=(count/desired).min(room.saturating_sub(2)/if harmonic.is_some(){236}else{168});
    if spans<2{return Ok(None)}
    let mut previous=None;let mut text=String::new();let mut boundaries=Vec::with_capacity(spans+1);boundaries.push(0);
    for i in 0..spans{
        let start=(count as u128*i as u128/spans as u128)as usize;
        let end=(count as u128*(i+1)as u128/spans as u128)as usize;
        let (mut row,rms)=describe(raw,valid,channels,extent,start,end,rate,previous,harmonic,charge)?;
        if harmonic.is_some_and(|(_,timbre)|timbre){
            let allowance=(room.saturating_sub(2)/spans).saturating_sub(1);
            // Existing observation grammar orders actual timbre and harmonic
            // descriptors before optional tail descriptions, so retain whole
            // clauses only and preserve at least two observed sections.
            while row.len()>allowance{if let Some(i)=row.rfind(", "){row.truncate(i);}else{return Err("E_CAPACITY: complete observed timbre phrase".into())}}
        }
        previous=Some(rms);
        if !text.is_empty(){text.push('\n')}text.push_str(&row);boundaries.push(end);
    }
    if text.len()+2>room{return Err("E_INVARIANT: complete observed arrangement vocabulary token capacity".into());}
    Ok(Some(Observation{text,boundaries}))
}
/// Explicit target-goal lessons and lexical form acquisition share the same
/// observable vocabulary. This helper never supplies the target to an ordinary
/// continuation: the caller explicitly marks such rows as supervised controls.
fn describe(raw:&[f32],valid:&[f32],channels:usize,extent:usize,start:usize,end:usize,rate:usize,previous:Option<f64>,harmonic:Option<(u64,bool)>,charge:&dyn Fn(u64)->Result<()>)->Result<(String,f64)>{
    let step=(rate/50).max(1);let mut cells=Vec::new();let(mut sum,mut variation,mut pairs,mut stereo,mut joint)=(0f64,0f64,0usize,0f64,0f64);
    for at in (start..end).step_by(step){
        let stop=at.saturating_add(step).min(end);let mut local=0.;
        for t in at..stop{
            for ch in 0..channels{
                let k=ch*extent+t;let value=raw[k]as f64;
                if valid[k]!=1.||!value.is_finite()||value.abs()>1.{return Err("E_EVIDENCE: exact observed arrangement support".into())}
                local+=value*value;
                if t>start{variation+=(value-raw[k-1]as f64).powi(2);pairs+=1;}
            }
            if channels==2{let l=raw[t]as f64;let r=raw[extent+t]as f64;stereo+=(l-r).powi(2);joint+=l*l+r*r;}
        }
        charge((stop-at)as u64*40)?;
        sum+=local;cells.push((local/((stop-at)*channels)as f64).sqrt());
    }
    let rms=(sum/((end-start)*channels)as f64).sqrt();
    let relative=|a:f64,z:f64|if a+z>1e-10{(z-a)/(z+a)}else{0.};
    let levels=if rms<0.05{"very quiet"}else if rms<0.2{"quiet"}else if rms<0.5{"moderate level"}else{"high level"};
    let middle=cells.len()/2;
    let dynamic=if middle>0{let a=cells[..middle].iter().sum::<f64>()/middle as f64;let z=cells[middle..].iter().sum::<f64>()/(cells.len()-middle)as f64;
        match relative(a,z){d if d>0.15=>"rising dynamics",d if d< -0.15=>"falling dynamics",_=>"steady dynamics"}
    }else{"steady dynamics"};
    let change=previous.map(|old|match relative(old,rms){d if d>0.15=>", higher level than preceding",d if d< -0.15=>", lower level than preceding",_=>", similar level to preceding"}).unwrap_or("");
    let peak=cells.iter().copied().fold(0.,f64::max);let floor=cells.iter().copied().fold(f64::INFINITY,f64::min);
    let contrast=if relative(floor,peak)>0.4{", strong level contrast"}else{""};
    let attacks=cells.windows(2).filter(|p|relative(p[0],p[1])>0.2).count();
    let accent=if attacks>=2&&attacks*4>=cells.len().saturating_sub(1){", frequent level rises"}else if attacks>=1{", occasional level rises"}else{""};
    let rough=if sum>1e-12&&pairs>0{let mean=sum/((end-start)*channels)as f64;let r=(variation/pairs as f64/(4.*mean)).clamp(0.,1.).sqrt();
        if r>0.35{", rapid sample variation"}else if r<0.08{", smooth sample variation"}else{""}
    }else{""};
    let side=if joint>1e-12{let ratio=stereo/(2.*joint);if ratio<0.08{", narrow stereo difference"}else if ratio>0.35{", broad stereo difference"}else{""}}else{""};
    let harmonic=if let Some((memory,timbre))=harmonic{
        let (mut harmony,texture)=crate::owned_sound_corpus::harmonic_language::combined(raw,valid,channels,extent,start,end,rate,memory,timbre,charge)?;
        harmony.extend(texture);
        harmony.iter().map(|v|format!(", {v}")).collect::<String>()
    }else{String::new()};
    let row=format!("Sound, {levels}, {dynamic}{change}{harmonic}{contrast}{accent}{rough}{side}");
    Ok((row,rms))
}
/// Compact source-observed predecessor vocabulary. Keep complete clauses,
/// bounded by the signed lexical budget, not raw waveform or score content.
/// The same measured law is used for enrollment and delivered readback.
pub(crate) fn prior_context(raw:&[f32],valid:&[f32],channels:usize,extent:usize,start:usize,end:usize,rate:usize,charge:&dyn Fn(u64)->Result<()>)->Result<String>{
    if !(1..=2).contains(&channels)||extent.checked_mul(channels).is_none_or(|n|n>raw.len()||n>valid.len())||start>=end||end>extent||rate==0{
        return Err("E_CLOCK: exact preceding Sound lexical span".into());
    }
    let (row,_)=describe(raw,valid,channels,extent,start,end,rate,None,None,charge)?;
    let mut context=String::new();for clause in row.split(", "){
        if context.len()+clause.len()+2>96{break}
        if !context.is_empty(){context.push_str(", ");}context.push_str(clause);
    }
    Ok(context)
}
pub(crate) fn goal(raw:&[f32],valid:&[f32],channels:usize,extent:usize,start:usize,end:usize,rate:usize,charge:&dyn Fn(u64)->Result<()>)->Result<Option<String>>{
    goal_inner(raw,valid,channels,extent,start,end,rate,None,charge)
}
pub(crate) fn goal_harmonic(raw:&[f32],valid:&[f32],channels:usize,extent:usize,start:usize,end:usize,rate:usize,memory:u64,charge:&dyn Fn(u64)->Result<()>)->Result<Option<String>>{
    goal_inner(raw,valid,channels,extent,start,end,rate,Some((memory,false)),charge)
}
pub(crate) fn goal_timbre(raw:&[f32],valid:&[f32],channels:usize,extent:usize,start:usize,end:usize,rate:usize,memory:u64,charge:&dyn Fn(u64)->Result<()>)->Result<Option<String>>{
    goal_inner(raw,valid,channels,extent,start,end,rate,Some((memory,true)),charge)
}
fn goal_inner(raw:&[f32],valid:&[f32],channels:usize,extent:usize,start:usize,end:usize,rate:usize,harmonic:Option<(u64,bool)>,charge:&dyn Fn(u64)->Result<()>)->Result<Option<String>>{
    if !(1..=2).contains(&channels)||extent.checked_mul(channels).is_none_or(|n|n>raw.len()||n>valid.len())||end>extent||rate==0{return Err("E_SHAPE: observed arrangement goal clock".into())}
    if end<=start||end-start<(rate/20).max(2){return Ok(None)}
    let prior=(start>=end-start).then(||start-(end-start));
    let previous=if let Some(a)=prior{Some(describe(raw,valid,channels,extent,a,start,rate,None,None,charge)?.1)}else{None};
    Ok(Some(describe(raw,valid,channels,extent,start,end,rate,previous,harmonic,charge)?.0))
}
#[cfg(test)]mod tests{
 use super::*;
 #[test]fn ordered_natural_arrangement_depends_on_actual_source_clock_not_future_or_metadata()->Result<()>{
    // Generic numeric amplitude envelope, not a melody or recorded work.
    let rate=1000;let a=(0..1200).map(|i|if i<600{0.08}else{0.65}).collect::<Vec<_>>();
    let z=a.iter().copied().rev().collect::<Vec<_>>();let valid=vec![1.;a.len()];
    let one=observe(&a,&valid,1,a.len(),a.len(),rate,400,0,&|_|Ok(()))?.unwrap();
    let two=observe(&z,&valid,1,z.len(),z.len(),rate,400,0,&|_|Ok(()))?.unwrap();
    assert_eq!(one.boundaries,vec![0,600,1200]);assert_eq!(one.boundaries,two.boundaries);
    assert!(one.text.contains("higher level than preceding"));assert!(two.text.contains("lower level than preceding"));
    assert_ne!(one.text,two.text);
    assert_eq!(goal(&a,&valid,1,a.len(),600,1200,rate,&|_|Ok(()))?,one.text.lines().nth(1).map(str::to_owned));
    assert!(observe(&a,&valid,1,a.len(),200,rate,512,0,&|_|Ok(()))?.is_none());Ok(())
 }
 #[test]fn timbre_edition_reuses_actual_transform_and_retains_ordered_roles()->Result<()>{
    let rate=8192;let count=8192;
    // Generic stationary test tones, not a musical score or recording.
    let a=(0..count).map(|i|{
        let hz=if i<count/2{150.}else{3000.};
        (0.3*libm::sin(std::f64::consts::TAU*hz*i as f64/rate as f64))as f32
    }).collect::<Vec<_>>();
    let valid=vec![1.;count];let charge=|_|Ok(());
    let fresh=observe_timbre(&a,&valid,1,count,count,rate,512,0,1<<20,&charge)?.unwrap();
    assert_eq!(fresh.boundaries,vec![0,count/2,count]);
    let lines=fresh.text.lines().collect::<Vec<_>>();assert!(lines[0].contains("low-band energy")&&lines[1].contains("high-band energy"));
    let old=observe_harmonic(&a,&valid,1,count,count,rate,512,0,1<<20,&charge)?.unwrap();
    assert!(!old.text.contains("band energy"));
    let old_h=crate::owned_sound_corpus::harmonic_language::clauses(&a,&valid,1,count,0,count,rate,1<<20,&charge)?;
    let (shared,timbre)=crate::owned_sound_corpus::harmonic_language::combined(&a,&valid,1,count,0,count,rate,1<<20,true,&charge)?;
    assert_eq!(shared,old_h);assert!(!timbre.is_empty());Ok(())
 }
 #[test]fn harmonic_vocabulary_is_only_in_explicit_new_source_observations()->Result<()>{
    let rate=8192;let count=8192;
    // Generic constant-frequency nonmusical test signal. No score, note
    // sequence, recording or pitch labels are supplied.
    let a=(0..count).map(|i|(0.35*libm::sin(std::f64::consts::TAU*180.*i as f64/rate as f64))as f32).collect::<Vec<_>>();
    let mask=vec![1.;count];let charge=|_|Ok(());
    let old=observe(&a,&mask,1,count,count,rate,512,0,&charge)?.unwrap();
    let fresh=observe_harmonic(&a,&mask,1,count,count,rate,512,0,1<<20,&charge)?.unwrap();
    assert!(!old.text.contains("pitch-class energy"));
    assert!(fresh.text.contains("focused pitch-class energy")&&fresh.text.contains("stable pitch-class energy"));
    let goal=goal_harmonic(&a,&mask,1,count,count/2,count,rate,1<<20,&charge)?.unwrap();
    assert_eq!(goal,fresh.text.lines().nth(1).unwrap());
    // The ordinary historical prior is not silently changed by a new target.
    assert!(!prior_context(&a,&mask,1,count,0,count/2,rate,&charge)?.contains("pitch-class energy"));Ok(())
 }

}
