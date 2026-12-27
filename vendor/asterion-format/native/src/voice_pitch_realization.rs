//! Actual learned expressive excitation refinement, for automatic speech.
//! Reschedule local pitch-synchronous grains of the generator's *own* voiced
//! waveform without changing the utterance clock, inventing voiced sound in
//! unvoiced phones, or shifting a selected singer/identity/note.
use crate::Result;
use serde_json::{json,Value};
#[path="voice_prosody_hierarchy.rs"]mod prosody;
pub(crate) const POLICY:&str="asterion.voice-acquired-pitch-realization/1";
/// Separate exact-score controller. Not an identity/pitch assumption about
/// source media: the only target is the already selected timed note input.
pub(crate) const SCORE_POLICY:&str="asterion.voice-own-wave-score-pitch/1";
const SLOTS:usize=16;
const START:usize=64;
const END:usize=96;
fn dimensions(q:&Value)->Result<(usize,usize,usize)>{
    if q["policy"]!=POLICY&&q["policy"]!=SCORE_POLICY{return Err("E_SCOPE: acquired Voice pitch realization policy".into())}
    let dim=|v:&Value|->Result<usize>{Ok(usize::try_from(v.as_u64().filter(|n|*n>0).ok_or("E_SHAPE: actual Voice pitch tensor extent")?)?)};
    let shape=&q["tensor"]["shape"];let channels=dim(&shape[1])?;let frames=dim(&shape[2])?;let rate=dim(&q["sampleRate"])?;
    if *shape!=json!([1,channels,frames])||rate>u32::MAX as usize||q["timeline"]["end"]!=frames||
        q["tensor"]["values"].as_array().is_none_or(|v|channels.checked_mul(frames)!=Some(v.len())){
        return Err("E_SHAPE: exact own decoded Voice pitch extent".into())
    }Ok((channels,frames,rate))
}
pub(crate) fn requirements(q:&Value)->Result<(u64,u64)>{
    let(ch,frames,rate)=dimensions(q)?;let rows=q["timeline"]["segments"].as_array().ok_or("E_CLOCK: actual Voice pitch intervals")?;
    let mut cursor=0usize;let mut work=0u64;
    let down=(rate/12000).max(1);let reduced_rate=rate as f64/down as f64;
    for row in rows{
        let a=usize::try_from(row["start"].as_u64().ok_or("E_CLOCK: Voice pitch start")?)?;
        let z=usize::try_from(row["end"].as_u64().ok_or("E_CLOCK: Voice pitch end")?)?;
        if a!=cursor||z<=a||z>frames{return Err("E_CLOCK: exact Voice pitch intervals".into())}cursor=z;
        let reduced=(z-a)/down;let size=((reduced_rate*0.06).round()as usize).min(reduced);
        let high=((reduced_rate/45.).floor()as usize).min(size/2);
        let windows=if size>=4{((reduced-size).div_ceil((size/2).max(1))+1).min(SLOTS)}else{0};
        work=work.saturating_add((windows as u64).saturating_mul(high as u64).saturating_mul((size-high)as u64).saturating_mul(8))
            .saturating_add((z-a)as u64*(240+ch as u64*96));
    }
    if cursor!=frames{return Err("E_CLOCK: complete Voice pitch interval extent".into())}
    let factor=if q["policy"]==SCORE_POLICY{4}else{1};
    Ok(((frames as u64).saturating_mul(96+ch as u64*96).saturating_add(65536),work.saturating_mul(factor).saturating_add(8192)))
}
pub(crate) fn fallback(q:&Value,reason:&str)->Value{
    json!({"audio":q["tensor"],"proof":{"policy":q["policy"],"applied":false,"reason":reason,"sourceOwnDecodedWave":true,
        "stage":"own-pitch-synchronous-before-knowledge","preservesExactClock":true,"claimsIdentity":false,"claimsIntelligibility":false}})
}
fn energy(x:&[f64])->f64{x.iter().map(|v|v*v).sum::<f64>()}
fn decode(x:f64)->f64{libm::tan(std::f64::consts::PI*(x.clamp(0.01,0.99)-0.5))}
fn median(mut values:Vec<f64>)->f64{values.sort_by(f64::total_cmp);values[(values.len()-1)/2]}
fn interpolate(points:&[(f64,f64)],at:f64)->f64{
    let k=points.partition_point(|p|p.0<at);if k==0{return points[0].1}if k==points.len(){return points[k-1].1}
    let (a,z)=(points[k-1],points[k]);a.1+(z.1-a.1)*(at-a.0)/(z.0-a.0)
}
fn project(x:&[f64],rate:usize,charge:&dyn Fn(u64)->Result<()>)->Result<(Vec<Option<f64>>,Option<f64>)>{
    let peak=x.iter().map(|v|v.abs()).fold(1.,f64::max);
    let normalized=if peak>1.{Some(x.iter().map(|v|v/peak).collect::<Vec<_>>())}else{None};
    let (row,center,_)=prosody::project_relative_pitch(normalized.as_deref().unwrap_or(x),END,rate as u32,true,charge)?;
    Ok((row[START-8..END-8].to_vec(),center))
}
/// Track phase-consistent source pulse epochs from actual periodic waveform.
/// Choose the local expected-period peak with consistent polarity; no
/// generated excitation or repeated sample time enters the physical clock.
fn epochs(x:&[f64],rate:usize,track:&[(f64,f64)],charge:&dyn Fn(u64)->Result<()>)->Result<Vec<usize>>{
    let period=|at:f64|rate as f64/interpolate(track,at);
    let first_end=(period(0.).ceil()as usize).min(x.len()).max(1);
    let start=(0..first_end).max_by(|&a,&z|x[a].total_cmp(&x[z])).ok_or("E_EVIDENCE: own voiced pulse")?;
    let mut out=vec![start];let mut previous=start;
    while previous+1<x.len(){
        let lag=period(previous as f64);let expect=previous as f64+lag;
        if expect>=x.len()as f64{break}
        let radius=(lag*0.22).max(1.);
        let left=((expect-radius).floor().max((previous+1)as f64)as usize).min(x.len()-1);
        let right=((expect+radius).ceil()as usize).min(x.len()-1);
        if right<=left{break}
        charge((right-left+1)as u64*12)?;
        let local_peak=x[left..=right].iter().map(|v|v.abs()).fold(1e-8,f64::max);
        let next=(left..=right).max_by(|&a,&z|{
            let score=|i:usize|x[i]/local_peak-0.25*((i as f64-expect)/radius).abs();
            score(a).total_cmp(&score(z))
        }).unwrap();
        if next<=previous{break}out.push(next);previous=next;
    }
    Ok(out)
}
/// Pitch-synchronous overlap-add: local waveform grains are never resampled,
/// so excitation spacing changes independently of their local tract detail.
fn render(raw:&[f64],channels:usize,frames:usize,a:usize,z:usize,channel:usize,rate:usize,actual:&[(f64,f64)],target:&[(f64,f64)],
    charge:&dyn Fn(u64)->Result<()>)->Result<Option<Vec<f64>>>{
    let n=z-a;let marks=epochs(&raw[channel*frames+a..channel*frames+z],rate,actual,charge)?;
    if marks.len()<4{return Ok(None)}
    let mut data=vec![0.;n*channels];let mut weight=vec![0.;n];let mut center=marks[0]as f64;
    let mut source_index=0usize;
    while center<n as f64{
        while source_index+1<marks.len()&&((marks[source_index+1]as f64-center).abs()<(marks[source_index]as f64-center).abs()){source_index+=1;}
        let source=marks[source_index];let radius=(rate as f64/interpolate(actual,source as f64)).round().max(2.)as usize;
        let center_i=center.round()as i64;
        let r=radius as i64;
        charge((radius as u64*2+1)*(12+channels as u64*8))?;
        for offset in -r..=r{
            let at=center_i+offset;let from=source as i64+offset;
            if at<0||at>=n as i64||from<0||from>=n as i64{continue}
            let taper=0.5+0.5*libm::cos(std::f64::consts::PI*offset as f64/radius as f64);
            weight[at as usize]+=taper;
            for ch in 0..channels{data[ch*n+at as usize]+=raw[ch*frames+a+from as usize]*taper;}
        }
        let next=center+rate as f64/interpolate(target,center);
        if !next.is_finite()||next<=center{return Err("E_NUMERIC: acquired Voice pitch synthesis clock".into())}center=next;
    }
    let edge=(rate as f64/interpolate(actual,0.)*2.).max(1.);
    for i in 0..n{
        let fade=(i.min(n-1-i)as f64/edge).clamp(0.,1.);let fade=fade*fade*(3.-2.*fade);
        for ch in 0..channels{
            let original=raw[ch*frames+a+i];
            data[ch*n+i]=if weight[i]>1e-8{original*(1.-fade)+data[ch*n+i]/weight[i]*fade}else{original};
        }
    }charge((n*channels)as u64*12)?;
    Ok(Some(data))
}
pub(crate) fn realize(q:&Value,_memory:u64,charge:&dyn Fn(u64)->Result<()>)->Result<Value>{
    if q["policy"]==SCORE_POLICY{return realize_score(q,charge)}
    let(ch,frames,rate)=dimensions(q)?;
    let raw=q["tensor"]["values"].as_array().unwrap().iter().map(|v|v.as_f64().filter(|x|x.is_finite()).ok_or("E_NUMERIC: own Voice pitch samples")).collect::<std::result::Result<Vec<_>,_>>()?;
    let perf=&q["performance"]["acoustic"];let rows=usize::try_from(perf["shape"][1].as_u64().ok_or("E_SHAPE: acquired pitch rows")?)?;
    let width=usize::try_from(perf["shape"][2].as_u64().ok_or("E_SHAPE: acquired pitch width")?)?;
    if width<END||perf["shape"]!=json!([1,rows,width]){return Err("E_MODEL: acquired Voice pitch bank".into())}
    let targets=perf["values"].as_array().filter(|v|rows.checked_mul(width)==Some(v.len())).ok_or("E_SHAPE: acquired Voice pitch values")?;
    let segments=q["timeline"]["segments"].as_array().filter(|x|x.len()<=rows).ok_or("E_CLOCK: exact Voice pitch segments")?;
    let mut output=raw.clone();let mut cursor=0usize;let(mut wins,mut observed_slots)=(0usize,0usize);
    let(mut before_total,mut after_total,mut worst_center,mut worst_periodicity,mut worst_level)=(0.,0.,0f64,0f64,0f64);
    for(i,row)in segments.iter().enumerate(){
        let a=usize::try_from(row["start"].as_u64().ok_or("E_CLOCK: Voice pitch start")?)?;
        let z=usize::try_from(row["end"].as_u64().ok_or("E_CLOCK: Voice pitch end")?)?;
        if a!=cursor||z<=a||z>frames{return Err("E_CLOCK: exact Voice pitch timeline".into())}cursor=z;
        let channel=(0..ch).max_by(|&x,&y|energy(&raw[x*frames+a..x*frames+z]).total_cmp(&energy(&raw[y*frames+a..y*frames+z]))).unwrap();
        let source=&raw[channel*frames+a..channel*frames+z];charge((z-a)as u64*ch as u64*4)?;
        let (baseline,Some(center))=project(source,rate,charge)?else{continue};
        // Mixed/unvoiced phones stay entirely dry. Do not make a consonant
        // periodic simply because the acquired target predicts a pitch.
        if baseline[SLOTS..].iter().flatten().any(|v|*v<0.75){continue}
        let slots=(0..SLOTS).filter_map(|j|{
            let v=baseline[j]?;let t=targets[i*width+START+j].as_f64().filter(|v|v.is_finite()&&(0.0..=1.).contains(v))?;
            Some((j,v,t))
        }).collect::<Vec<_>>();
        if slots.len()<3||slots.iter().any(|r|targets[i*width+START+SLOTS+r.0].as_f64().is_some_and(|v|v<0.5)){continue}
        let target_center=median(slots.iter().map(|r|decode(r.2)).collect());
        let mut actual=Vec::new();let mut desired=Vec::new();let mut expected=Vec::new();
        for &(j,b,t) in &slots{
            let at=(j as f64+0.5)*(z-a)as f64/SLOTS as f64;
            let base_semitone=decode(b);let target_semitone=decode(t)-target_center;
            // A local trust region, not a permanent expressiveness ceiling.
            // Preserve the actual register center and admit only a modest
            // independently verified refinement of this delivered take.
            let refined=base_semitone+(target_semitone-base_semitone).clamp(-3.,3.);
            actual.push((at,center*libm::exp2(base_semitone/12.)));
            desired.push((at,center*libm::exp2(refined/12.)));
            expected.push((j,libm::atan(target_semitone)/std::f64::consts::PI+0.5));
        }
        if actual.iter().chain(&desired).any(|r|!(45.0..=1200.).contains(&r.1)){continue}
        let Some(candidate)=render(&raw,ch,frames,a,z,channel,rate,&actual,&desired,charge)?else{continue};
        let made=&candidate[channel*(z-a)..(channel+1)*(z-a)];
        let (after,Some(after_center))=project(made,rate,charge)?else{continue};
        let mut before=0.;let mut error=0.;let mut support=true;let mut periodicity=0f64;
        for &(j,t) in &expected{
            if let (Some(b),Some(n),Some(p),Some(q))=(baseline[j],after[j],baseline[SLOTS+j],after[SLOTS+j]){
                before+=(b-t).abs();error+=(n-t).abs();periodicity=periodicity.max((p-q).max(0.));
            }else{support=false;break}
        }
        // Preserve every actually observed voiced-support slot, including
        // those without a supervised predicted goal; changing fewer target
        // coordinates must never manufacture a numerical win.
        for j in 0..SLOTS{
            if baseline[j].is_some()&&after[j].is_none(){support=false;}
            if let Some(p)=baseline[SLOTS+j]{
                if let Some(q)=after[SLOTS+j]{periodicity=periodicity.max((p-q).max(0.));}
                else{support=false;}
            }
        }
        let center_error=(12.*libm::log2(after_center/center)).abs();
        let level=(libm::sqrt(energy(made)/energy(source).max(1e-20))-1.).abs();
        let peak=candidate.iter().map(|v|v.abs()).fold(0.,f64::max);
        let old_peak=(0..ch).flat_map(|c|raw[c*frames+a..c*frames+z].iter()).map(|v|v.abs()).fold(1.,f64::max);
        if !support||error+1e-8>=before||center_error>0.75||periodicity>0.08||level>0.15||peak>old_peak{continue}
        for c in 0..ch{output[c*frames+a..c*frames+z].copy_from_slice(&candidate[c*(z-a)..(c+1)*(z-a)]);}
        wins+=1;observed_slots+=expected.len();before_total+=before;after_total+=error;
        worst_center=worst_center.max(center_error);worst_periodicity=worst_periodicity.max(periodicity);worst_level=worst_level.max(level);
    }
    if cursor!=frames{return Err("E_CLOCK: complete Voice expressive pitch clock".into())}
    if wins==0{return Ok(fallback(q,"no-supported-acquired-voiced-trajectory-improvement"))}
    let mut audio=q["tensor"].clone();audio["values"]=json!(output);
    Ok(json!({"audio":audio,"proof":{"policy":POLICY,"applied":true,"frames":frames,"channels":ch,"changedVoicedPhones":wins,
        "observedSlots":observed_slots,"baselineError":before_total/observed_slots as f64,"candidateError":after_total/observed_slots as f64,
        "worstCenterSemitones":worst_center,"worstPeriodicityRegression":worst_periodicity,"worstRelativePhoneLevelChange":worst_level,
        "sourceOwnDecodedWave":true,"stage":"own-pitch-synchronous-before-knowledge","preservesExactClock":true,
        "claimsIdentity":false,"claimsIntelligibility":false}}))
}
/// Keep the generator's own tract grains and relative F0 movement, while
/// moving its independently measured register centre toward the authored
/// note. Every trial is reobserved, and unvoiced/ambiguous segments stay dry.
fn realize_score(q:&Value,charge:&dyn Fn(u64)->Result<()>)->Result<Value>{
    let(ch,frames,rate)=dimensions(q)?;
    let raw=q["tensor"]["values"].as_array().unwrap().iter().map(|v|v.as_f64()
        .filter(|x|x.is_finite()).ok_or("E_NUMERIC: original score Voice samples"))
        .collect::<std::result::Result<Vec<_>,_>>()?;
    let segments=q["timeline"]["segments"].as_array().ok_or("E_CLOCK: exact score phone intervals")?;
    let notes=q["scoreNotes"].as_array().filter(|v|!v.is_empty()&&v.len()==segments.len())
        .ok_or("E_CLOCK: exact selected note per phone")?;
    let mut output=raw.clone();let mut cursor=0usize;
    let(mut observed,mut changed)=(0usize,0usize);
    let(mut before_sum,mut after_sum)=(0.,0.);
    let(mut worst_periodicity,mut worst_level,mut worst_contour,mut worst_peak)=(0f64,0f64,0f64,0f64);
    for(segment,note)in segments.iter().zip(notes){
        let a=usize::try_from(segment["start"].as_u64().ok_or("E_CLOCK: score phone start")?)?;
        let z=usize::try_from(segment["end"].as_u64().ok_or("E_CLOCK: score phone end")?)?;
        let goal=note["frequency_hz"].as_f64().filter(|x|x.is_finite()&&*x>=1.&&*x<=rate as f64/2.)
            .ok_or("E_CLOCK: selected score note frequency")?;
        if a!=cursor||z<=a||z>frames||note["samples"]!=z-a{return Err("E_CLOCK: unchanged selected score note duration".into())}cursor=z;
        // The current observer can establish evidence only inside this
        // physical frequency band. It does not constrain the score or output.
        if !(45.0..=1200.).contains(&goal){continue}
        let n=z-a;charge(n as u64*ch as u64*4)?;
        let channel=(0..ch).max_by(|&x,&y|energy(&raw[x*frames+a..x*frames+z]).total_cmp(&energy(&raw[y*frames+a..y*frames+z]))).unwrap();
        let source=&raw[channel*frames+a..channel*frames+z];
        let (baseline,Some(center))=project(source,rate,charge)?else{continue};
        let support=(0..SLOTS).filter_map(|j|{
            let f=baseline[j]?;let periodicity=baseline[SLOTS+j]?;
            (periodicity>=0.75).then_some((j,f))
        }).collect::<Vec<_>>();
        if support.len()<3||baseline[SLOTS..].iter().flatten().any(|v|*v<0.75){continue}
        let actual=support.iter().map(|&(j,v)|((j as f64+0.5)*n as f64/SLOTS as f64,center*libm::exp2(decode(v)/12.))).collect::<Vec<_>>();
        let before=(1200.*libm::log2(center/goal)).abs();
        if !before.is_finite(){continue}observed+=1;before_sum+=before;
        let mut best=None;let mut best_error=before;
        // No absolute correction or register cap. The second trial is a
        // smaller corrective step if the exact goal is not viable for this
        // waveform; selection depends on measured evidence, not likelihood.
        for strength in [1.0,0.5]{
            let ratio=libm::exp2(libm::log2(goal/center)*strength);
            let desired=actual.iter().map(|&(at,hz)|(at,hz*ratio)).collect::<Vec<_>>();
            if actual.iter().chain(&desired).any(|p|!(45.0..=1200.).contains(&p.1)){continue}
            let Some(candidate)=render(&raw,ch,frames,a,z,channel,rate,&actual,&desired,charge)?else{continue};
            let made=&candidate[channel*n..(channel+1)*n];
            let (after,Some(after_center))=project(made,rate,charge)?else{continue};
            let error=(1200.*libm::log2(after_center/goal)).abs();
            let(mut periodicity,mut contour)=(0f64,0f64);let mut valid=true;
            for j in 0..SLOTS{
                if let Some(v)=baseline[j]{
                    if let Some(w)=after[j]{contour=contour.max((decode(v)-decode(w)).abs());}else{valid=false;}
                }
                if let Some(v)=baseline[SLOTS+j]{
                    if let Some(w)=after[SLOTS+j]{periodicity=periodicity.max((v-w).max(0.));}else{valid=false;}
                }
            }
            // Avoid losing energy in another channel of a stereo take.
            let mut level=0f64;
            for c in 0..ch {
                let dry=energy(&raw[c*frames+a..c*frames+z]);
                let wet=energy(&candidate[c*n..(c+1)*n]);
                level=level.max(if dry>1e-20{(libm::sqrt(wet/dry)-1.).abs()}else{libm::sqrt(wet)});
            }
            let peak=candidate.iter().map(|v|v.abs()).fold(0.,f64::max);
            let peak0=(0..ch).flat_map(|c|raw[c*frames+a..c*frames+z].iter()).map(|v|v.abs()).fold(1.,f64::max);
            let peak_growth=(peak-peak0).max(0.);
            // These are local take-preservation comparisons, not global
            // expressive constraints. Keep the unaltered candidate whenever
            // the score correction damages the actual measured speech signal.
            if !valid||!error.is_finite()||error+1e-6>=best_error||periodicity>0.08||level>0.15||contour>2.0||peak_growth>0.{continue}
            best_error=error;best=Some((candidate,periodicity,level,contour,peak_growth));
            if error<1.0{break}
        }
        after_sum+=best_error;
        if let Some((candidate,periodicity,level,contour,peak))=best{
            for c in 0..ch{output[c*frames+a..c*frames+z].copy_from_slice(&candidate[c*n..(c+1)*n]);}
            changed+=1;worst_periodicity=worst_periodicity.max(periodicity);worst_level=worst_level.max(level);
            worst_contour=worst_contour.max(contour);worst_peak=worst_peak.max(peak);
        }
    }
    if cursor!=frames{return Err("E_CLOCK: complete score pitch clock".into())}
    if changed==0{return Ok(fallback(q,"no-supported-score-register-improvement"))}
    let mut audio=q["tensor"].clone();audio["values"]=json!(output);
    Ok(json!({"audio":audio,"proof":{"policy":SCORE_POLICY,"applied":true,"frames":frames,"channels":ch,
        "observedNotes":observed,"changedVoicedNotes":changed,
        "baselineMeanAbsoluteCents":before_sum/observed as f64,"candidateMeanAbsoluteCents":after_sum/observed as f64,
        "worstPeriodicityRegression":worst_periodicity,"worstRelativePhoneLevelChange":worst_level,
        "worstRelativeContourSemitones":worst_contour,"worstPeakGrowth":worst_peak,
        "sourceOwnDecodedWave":true,"stage":"own-pitch-synchronous-before-knowledge","preservesExactClock":true,
        "claimsIdentity":false,"claimsIntelligibility":false}}))
}
pub(crate) fn verify_score(proof:&Value,frames:usize,channels:usize)->Result<()>{
    if proof["policy"]!=SCORE_POLICY||proof["sourceOwnDecodedWave"]!=true||proof["stage"]!="own-pitch-synchronous-before-knowledge"||
        proof["preservesExactClock"]!=true||proof["claimsIdentity"]!=false||proof["claimsIntelligibility"]!=false{
        return Err("E_INTEGRITY: actual own-wave score pitch correction".into())
    }
    if proof["applied"]==true{
        let a=proof["baselineMeanAbsoluteCents"].as_f64().filter(|v|v.is_finite()).ok_or("E_EVIDENCE: original note error")?;
        let z=proof["candidateMeanAbsoluteCents"].as_f64().filter(|v|v.is_finite()).ok_or("E_EVIDENCE: revised note error")?;
        let n=proof["observedNotes"].as_u64().filter(|v|*v>0).ok_or("E_EVIDENCE: measured notes")?;
        if z<0.||z>=a||proof["frames"]!=frames||proof["channels"]!=channels||
            proof["changedVoicedNotes"].as_u64().is_none_or(|v|v==0||v>n)||
            proof["worstPeriodicityRegression"].as_f64().is_none_or(|v|!(0.0..=0.08).contains(&v))||
            proof["worstRelativePhoneLevelChange"].as_f64().is_none_or(|v|!(0.0..=0.15).contains(&v))||
            proof["worstRelativeContourSemitones"].as_f64().is_none_or(|v|!(0.0..=2.0).contains(&v))||proof["worstPeakGrowth"]!=0.0{
            return Err("E_INTEGRITY: measured score correction receipt".into())
        }
    }else if proof["applied"]!=false||proof["reason"].as_str().is_none_or(str::is_empty){
        return Err("E_EVIDENCE: retained original score Voice waveform".into())
    }Ok(())
}
pub(crate) fn verify(proof:&Value,frames:usize,channels:usize)->Result<()>{
    if proof["policy"]!=POLICY||proof["sourceOwnDecodedWave"]!=true||proof["stage"]!="own-pitch-synchronous-before-knowledge"||
        proof["claimsIdentity"]!=false||proof["claimsIntelligibility"]!=false||proof["preservesExactClock"]!=true{
        return Err("E_INTEGRITY: actual acquired Voice pitch realization".into())
    }
    if proof["applied"]==true{
        let a=proof["baselineError"].as_f64().ok_or("E_EVIDENCE: original pitch contour error")?;
        let z=proof["candidateError"].as_f64().ok_or("E_EVIDENCE: revised pitch contour error")?;
        if !a.is_finite()||!z.is_finite()||z<0.||z>=a||proof["frames"]!=frames||proof["channels"]!=channels||
            proof["changedVoicedPhones"].as_u64().is_none_or(|v|v==0)||proof["observedSlots"].as_u64().is_none_or(|v|v<3)||
            proof["worstCenterSemitones"].as_f64().is_none_or(|v|!(0.0..=0.75).contains(&v))||
            proof["worstPeriodicityRegression"].as_f64().is_none_or(|v|!(0.0..=0.08).contains(&v))||
            proof["worstRelativePhoneLevelChange"].as_f64().is_none_or(|v|!(0.0..=0.15).contains(&v)){
            return Err("E_INTEGRITY: exact Voice pitch realization clock and independent evidence".into())
        }
    }else if proof["applied"]!=false||proof["reason"].as_str().is_none_or(|v|v.is_empty()){
        return Err("E_EVIDENCE: retained original Voice pitch".into())
    }Ok(())
}
fn c(value:Value)->Value{json!({"op":"const","value":value})}
fn v(name:&str)->Value{json!({"op":"var","name":name})}
/// Shared exact graph expression for both authoring and the independent
/// selected-knowledge dataflow validator. Signed legacy speech-only graphs
/// are still accepted by that validator.
pub(crate) fn score_wrapper(dry:Value,rate:u64,speech:Value)->Value{
    let marker=json!({"op":"get","value":{"op":"input","path":""},"path":"/voiceScorePitchRealizationPolicy","default":c(Value::Null)});
    let notes=json!({"op":"get","value":{"op":"input","path":""},"path":"/notes","default":c(json!([]))});
    let correct=json!({"op":"voice.realize-learned-pitch","request":{"op":"record","fields":{
        "policy":c(json!(SCORE_POLICY)),"tensor":dry,"timeline":v("timeline"),"sampleRate":c(json!(rate)),"scoreNotes":notes
    }}});
    json!({"op":"if","condition":{"op":"compare","operator":"eq","args":[marker,c(json!(SCORE_POLICY))]},"then":correct,"else":speech})
}
pub(crate) fn bind(program:&mut Value,rate:u64)->Result<()>{
    let bindings=program["body"]["value"]["bindings"].as_array_mut().ok_or("E_MODEL: Voice pitch realization bindings")?;
    let at=bindings.iter().position(|r|r["name"]=="audio").ok_or("E_MODEL: actual decoded Voice pitch audio")?;
    let dry=bindings[at]["value"].take();bindings[at]["value"]=json!({"op":"get","value":v("pitchRealization"),"path":"/audio"});
    let marker=json!({"op":"get","value":{"op":"input","path":""},"path":"/voicePitchRealizationPolicy","default":c(Value::Null)});
    let correct=json!({"op":"voice.realize-learned-pitch","request":{"op":"record","fields":{
        "policy":c(json!(POLICY)),"tensor":dry.clone(),"performance":v("performance"),"timeline":v("timeline"),"sampleRate":c(json!(rate))
    }}});
    let default=json!({"op":"record","fields":{"audio":dry,"proof":c(Value::Null)}});
    let previous=json!({"op":"if","condition":{"op":"compare","operator":"eq","args":[marker,c(json!(POLICY))]},"then":correct,"else":default});
    let full=score_wrapper(previous.pointer("/else/fields/audio").ok_or("E_MODEL: dry score waveform")?.clone(),rate,previous.clone());
    bindings.insert(at,json!({"name":"pitchRealization","value":full}));
    let fields=program.pointer_mut("/body/value/body/body/fields/objects/items/1/fields/payload/fields").and_then(Value::as_object_mut).ok_or("E_MODEL: Voice acquired pitch proof")?;
    fields.insert("pitchRealization".into(),json!({"op":"get","value":v("pitchRealization"),"path":"/proof"}));Ok(())
}
#[cfg(test)]mod tests{
 use super::*;
 #[test]fn authored_note_correction_preserves_clock_and_unvoiced_pcm()->Result<()>{
    let rate=16000;let n=16000;let rest=4000;let total=n+rest;
    let mut raw=(0..n).map(|i|{
        let p=std::f64::consts::TAU*180.*i as f64/rate as f64;
        0.35*libm::sin(p)+0.08*libm::sin(2.*p)
    }).collect::<Vec<_>>();
    raw.extend((0..rest).map(|i|if i%2==0{0.1}else{-0.1}));
    let q=json!({"policy":SCORE_POLICY,"tensor":{"shape":[1,1,total],"values":raw},"sampleRate":rate,
        "timeline":{"end":total,"segments":[{"start":0,"end":n},{"start":n,"end":total}]},
        "scoreNotes":[{"frequency_hz":220.0,"samples":n},{"frequency_hz":220.0,"samples":rest}]});
    let r=realize(&q,1<<24,&|_|Ok(()))?;
    assert_eq!(r["proof"]["applied"],true,"{}",r["proof"]);verify_score(&r["proof"],total,1)?;
    assert_eq!(r["proof"]["changedVoicedNotes"],1);
    assert_eq!(r["audio"]["shape"],q["tensor"]["shape"]);
    assert_eq!(r["audio"]["values"].as_array().unwrap()[n..],q["tensor"]["values"].as_array().unwrap()[n..]);
    let samples=r["audio"]["values"].as_array().unwrap()[..n].iter().map(|x|x.as_f64().unwrap()).collect::<Vec<_>>();
    let (_,center)=project(&samples,rate,&|_|Ok(()))?;
    assert!((1200.*libm::log2(center.unwrap()/220.)).abs()<(1200.*libm::log2(180./220.)).abs());
    let mut wrong=q.clone();wrong["scoreNotes"][0]["samples"]=json!(n-1);
    assert!(realize(&wrong,1<<24,&|_|Ok(())).is_err());
    Ok(())
 }
 #[test]fn score_correction_fallback_is_non_destructive_and_has_distinct_policy()->Result<()>{
    let q=json!({"policy":SCORE_POLICY,"tensor":{"shape":[1,1,16000],"values":vec![0.0;16000]},"sampleRate":16000,
        "timeline":{"end":16000,"segments":[{"start":0,"end":16000}]},"scoreNotes":[{"frequency_hz":200.0,"samples":16000}]});
    let r=realize(&q,1<<24,&|_|Ok(()))?;
    assert_eq!(r["proof"]["applied"],false);verify_score(&r["proof"],16000,1)?;
    assert_eq!(r["audio"],q["tensor"]);assert!(verify(&r["proof"],16000,1).is_err());Ok(())
 }
 #[test]fn own_periodic_excitation_realizes_learned_relative_trajectory_and_preserves_unvoiced()->Result<()>{
    let rate=16000;let n=16000;let total=n+4000;
    let source=(0..n).map(|i|{let p=std::f64::consts::TAU*180.*i as f64/rate as f64;0.35*libm::sin(p)+0.08*libm::sin(2.*p)}).collect::<Vec<_>>();
    let mut phase=0.;let target=(0..n).map(|i|{let t=i as f64/n as f64;
        phase+=std::f64::consts::TAU*180.*libm::exp2((3.*t-1.5)/12.)/rate as f64;0.35*libm::sin(phase)+0.08*libm::sin(2.*phase)}).collect::<Vec<_>>();
    let (projection,_)=project(&target,rate,&|_|Ok(()))?;
    let mut ac=vec![Value::Null;192];for(i,x)in projection.iter().enumerate(){ac[START+i]=json!(x);}
    let mut raw=source.clone();raw.extend((0..4000).map(|i|if i%2==0{0.1}else{-0.1}));
    let q=json!({"policy":POLICY,"tensor":{"shape":[1,1,total],"values":raw},"sampleRate":rate,
        "timeline":{"end":total,"segments":[{"start":0,"end":n},{"start":n,"end":total}]},"performance":{"acoustic":{"shape":[1,2,96],"values":ac}}});
    let r=realize(&q,1<<24,&|_|Ok(()))?;
    assert_eq!(r["proof"]["applied"],true,"{}",r["proof"]);verify(&r["proof"],total,1)?;
    assert_eq!(r["audio"]["shape"],q["tensor"]["shape"]);
    assert_eq!(r["audio"]["values"].as_array().unwrap()[n..],q["tensor"]["values"].as_array().unwrap()[n..]);
    assert!(r["proof"]["candidateError"].as_f64().unwrap()<r["proof"]["baselineError"].as_f64().unwrap());
    println!("{}",r["proof"]);Ok(())
 }
}
