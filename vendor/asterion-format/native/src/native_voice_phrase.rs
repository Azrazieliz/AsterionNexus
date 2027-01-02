//! Produce and read back one exact E06 phrase. Host concatenation can cross
//! language boundaries only at explicit phrase breaks. No universal locale,
//! speaker identity, intelligibility or correct pronunciation is inferred.
use crate::native_program::{voice_pronunciation_choice as pronunciation_choice,voice_spectral_realization as spectral_realization,voice_pitch_realization as pitch_realization};
use super::*;
use sha2::{Sha256,Digest as _};
#[path="native_voice_condition_proof.rs"] mod condition_proof;
#[path="native_voice_artist_fit.rs"]mod artist_fit;
#[path="voice_prosody_hierarchy.rs"]pub(super) mod prosody;
#[path="voice_causal_moments.rs"]pub(super) mod causal_moments;
#[path="native_voice_continuity.rs"]mod continuity;
#[path="voice_phrase_join.rs"]mod phrase_join;
#[path="voice_articulation_readback.rs"]mod articulation;
#[path="voice_intra_phrase.rs"]mod intra;
#[path="voice_singing_plan.rs"]mod singing;
#[path="voice_original_form.rs"]mod original_form;
#[path="voice_score_condition.rs"]pub(crate) mod score_condition;
#[path="voice_lexical_continuity.rs"]pub(crate) mod lexical;
#[path="voice_score_dynamics.rs"]mod score_dynamics;
#[path="voice_actor_performance.rs"]mod actor_performance;
#[path="voice_owned_articulation.rs"]pub(crate) mod owned_articulation;
#[path="voice_delivery_control.rs"]pub(crate) mod delivery_control;

const PRONUNCIATION_READBACK:&str="asterion.voice-pronunciation-timeline-readback/1";
/// Bind the actual verified selected literal and its emitted phonetic roster
/// to ordinary production. This adds no authority, recognition, or identity
/// claim: the signed pronunciation selection was already independently
/// checked against the actual native timeline before this receipt is built.
fn pronunciation_readback(text:&str,proof:&Value,segments:&[Value],b:&mut Budget<'_>)->Result<Value>{
    b.charge((text.len()as u64).checked_mul(4).and_then(|n|n.checked_add((segments.len()as u64).checked_mul(128)?)).ok_or("E_LIMIT: pronunciation literal readback")?,0)?;
    let phones=segments.iter().map(|row|row["phone"].as_u64().filter(|v|*v>0).ok_or("E_INTEGRITY: exact emitted phonetic roster")).collect::<std::result::Result<Vec<_>,_>>()?;
    Ok(json!({"policy":PRONUNCIATION_READBACK,"rawLiteralSha256":format!("{:x}",Sha256::digest(text.as_bytes())),
        "transcriptDigest":proof["transcriptDigest"],"pronunciationDigest":proof["pronunciationDigest"],
        "phoneSequenceDigest":operative::digest("voice-selected-pronunciation-phones",&json!(phones))?,"phoneCount":phones.len(),
        "claimsIdentity":false,"claimsIntelligibility":false}))
}

// A measured phrase and the reviewer must hear exactly the same
// quantized samples, even when the producer emits a signed 32-bit WAV.
pub(super) fn pcm24(sample:i32,bits:u16)->Result<i32>{
    match bits{16=>Ok(sample<<8),24=>Ok(sample),32=>Ok(sample>>8),_=>Err("E_SHAPE: unsupported vocal sample format".into())}
}

const KNOWLEDGE_ARTICULATION:&str="asterion.voice-knowledge-articulation-correction/1";
const KNOWLEDGE_CONTINUITY:&str="asterion.voice-knowledge-causal-continuity/1";
const PERFORMANCE_POLICY:&str="asterion.voice-measured-performance/1";
/// Quantized output readback against the acquired performance head's actual
/// training columns (RMS, peak, centered sign changes, lag-one correlation,
/// early/late RMS difference). No phonetic or speaker identity is asserted.
fn observed_acoustics(pcm:&[i32],channels:usize,first:usize,end:usize,b:&mut Budget<'_>)->Result<([f64;5],usize)>{
    if first>=end||channels==0||end.checked_mul(channels).is_none_or(|n|n>pcm.len()){
        return Err("E_SHAPE: measured Voice segment extent".into());
    }
    let frames=end-first;
    let mut energies=vec![0f64;channels];
    let mut sums=vec![0f64;channels];
    let mut peaks=vec![0f64;channels];
    let mut early=vec![0f64;channels];let mut late=vec![0f64;channels];
    let split=frames/2;
    for (i,frame) in pcm[first*channels..end*channels].chunks_exact(channels).enumerate(){
        if i%1024==0{b.check()?;}
        b.charge(channels as u64*12,0)?;
        for (c,&sample) in frame.iter().enumerate(){
            let v=sample as f64/8388608.;
            let sq=v*v;energies[c]+=sq;sums[c]+=v;peaks[c]=peaks[c].max(v.abs());
            if i<split{early[c]+=sq;}else{late[c]+=sq;}
        }
    }
    // A real stereo realization may carry different channel levels. Observe
    // the dominant actual channel instead of folding anti-phase energy away.
    let channel=(0..channels).max_by(|&a,&z|energies[a].total_cmp(&energies[z])).ok_or("E_SHAPE: Voice channel")?;
    let mean=sums[channel]/frames as f64;
    let mut crosses=0usize;let(mut aa,mut zz,mut az)=(0f64,0f64,0f64);
    for f in first+1..end{
        b.charge(12,0)?;
        let a=pcm[(f-1)*channels+channel] as f64/8388608.-mean;
        let z=pcm[f*channels+channel] as f64/8388608.-mean;
        if (a>=0.)!=(z>=0.){crosses+=1;}
        aa+=a*a;zz+=z*z;az+=a*z;
    }
    let rms=(energies[channel]/frames as f64).sqrt();
    let zcr=crosses as f64/frames.saturating_sub(1).max(1) as f64;
    let lag=if aa>0.&&zz>0.{(az/(aa*zz).sqrt()).clamp(-1.,1.)}else{0.};
    let trajectory=if split>0{(late[channel]/(frames-split) as f64).sqrt()-(early[channel]/split as f64).sqrt()}else{0.};
    Ok(([rms,peaks[channel],zcr,lag,trajectory],channel))
}
fn performance_fit(performance:&Value,pcm:&[i32],channels:usize,segments:&[Value],saturated:usize,prosodic:bool,pitch_policy:&str,spectral:bool,rate:usize,observe_actor:bool,b:&mut Budget<'_>)->Result<Option<Value>>{
    let pitch_contour=prosody::pitch_policy(pitch_policy);
    let acoustic=&performance["acoustic"];
    let rows=acoustic["shape"][1].as_u64().and_then(|n|usize::try_from(n).ok()).unwrap_or(0);
    let width=acoustic["shape"][2].as_u64().and_then(|n|usize::try_from(n).ok()).unwrap_or(0);
    if rows<segments.len()||width<8||acoustic["shape"]!=json!([1,rows,width]){return Ok(None);}
    if spectral&&(!prosodic||!pitch_contour||width<prosody::SPECTRAL_END){return Err("E_MODEL: acquired Voice spectral envelope bank".into())}
    if pitch_contour&&(!prosodic||width<prosody::PITCH_END){return Err("E_MODEL: acquired Voice expressive pitch feature bank".into())}
    let Some(count)=rows.checked_mul(width)else{return Ok(None);};
    if prosodic&&(count as u64).checked_mul(24).is_none_or(|bytes|bytes>b.limits.memory_bytes){
        return Err("E_RESOURCE_EXHAUSTED: Voice prosody targets".into());
    }
    let Some(values)=acoustic["values"].as_array().filter(|v|v.len()==count)else{return Ok(None);};
    let(mut sums,mut counts)=([0f64;5],[0usize;5]);let mut target=Vec::new();
    let(mut extra_error,mut extra_count)=(0f64,0usize);
    let(mut pitch_error,mut periodicity_error)=(0f64,0f64);
    let(mut pitch_slots,mut periodicity_slots)=(Vec::<usize>::new(),Vec::<usize>::new());
    let(mut spectral_error,mut spectral_slots)=(0f64,Vec::<usize>::new());
    let mut extra_target=Vec::new();
    let(mut learned_contour,mut observed_contour)=(Vec::new(),Vec::new());
    let mut actor_rows=actor_performance::Observation::new();
    for(i,segment)in segments.iter().enumerate(){
        let first=usize::try_from(segment["start"].as_u64().ok_or("E_CLOCK: learned Voice segment")?)?;
        let end=usize::try_from(segment["end"].as_u64().ok_or("E_CLOCK: learned Voice segment")?)?;
        let (observed,channel)=observed_acoustics(pcm,channels,first,end,b)?;
        let mut row=[None;5];
        for(j,k)in [0,1,3,4,6].into_iter().enumerate(){
            // The learner is not an oracle. Reject numerically impossible
            // target dimensions, not audio content or the production itself.
            let lo=if j<3{0.}else{-1.};
            if let Some(v)=values[i*width+k].as_f64().filter(|x|x.is_finite()&&*x>=lo&&*x<=1.){
                row[j]=Some(v);sums[j]+=(v-observed[j]).abs()/(1.-lo);counts[j]+=1;
            }
        }
        target.push(row);
        if prosodic{
            if let Some(level)=row[0]{
                learned_contour.push((level+1e-6).ln());observed_contour.push((observed[0]+1e-6).ln());
            }
            if width>8{
                let scratch=((end-first)as u64).checked_mul(16).and_then(|v|v.checked_add((width as u64).checked_mul(16)?)).ok_or("E_LIMIT: Voice prosody readback workspace")?;
                if scratch>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: Voice prosody readback workspace".into());}
                let samples=(first..end).map(|f|pcm[f*channels+channel]as f64/8388608.).collect::<Vec<_>>();
                let used=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
                let charge=|work|{
                    b.check()?;let next=used.get().checked_add(work).ok_or("E_LIMIT: Voice prosody readback work")?;
                    if next>remaining{return Err("E_RESOURCE_EXHAUSTED: Voice prosody readback".into());}used.set(next);Ok(())
                };
                let voiced=performance["voiced"]["values"][i].as_f64().filter(|v|v.is_finite()&&(0.0..=1.0).contains(v));
                let actual=if pitch_policy==prosody::RELATIVE_PITCH_POLICY{
                    prosody::project_relative_pitch(&samples,width,u32::try_from(rate)?,voiced.is_some_and(|v|v>=0.5),&charge).and_then(|(actual,center,_)|{
                        if observe_actor{if let Some(center)=center{
                            actor_performance::observe(&mut actor_rows,segment["phone"].as_u64().ok_or("E_TYPE: actual actor phone")?,center,observed[2],observed[3])?;
                        }}Ok(actual)
                    })}else if pitch_contour{prosody::project_pitch(&samples,width,u32::try_from(rate)?,voiced.is_some_and(|v|v>=0.5),&charge)}
                    else{prosody::project(&samples,width,&charge)};
                let mut actual=actual?;
                if spectral{prosody::spectral_envelope(&mut actual,&samples,width,u32::try_from(rate)?,b.limits.memory_bytes.saturating_sub(scratch),&charge)?;}
                b.charge(used.get(),0)?;
                let mut row=Vec::with_capacity(actual.len());
                for(j,observed)in actual.into_iter().enumerate(){
                    let column=8+j;let desired=values[i*width+column].as_f64().filter(|v|v.is_finite()&&*v>=0.&&*v<=1.);
                    if pitch_contour&&(prosody::PITCH_START..prosody::PITCH_END).contains(&column){
                        // The learned target is retained regardless of whether
                        // this take resolved the actual pitch. A retake may
                        // improve observed support, but never erase slots to
                        // manufacture a lower pitch trajectory error.
                        if let Some((a,z))=desired.zip(observed){
                            if column<prosody::PERIODICITY_START{pitch_error+=(a-z).abs();pitch_slots.push(i*width+column);}
                            else{periodicity_error+=(a-z).abs();periodicity_slots.push(i*width+column);}
                        }
                        row.push(desired);
                    }else if spectral&&(prosody::SPECTRAL_START..prosody::SPECTRAL_END).contains(&column){
                        if let Some((a,z))=desired.zip(observed){spectral_error+=(a-z).abs();spectral_slots.push(i*width+column);}
                        row.push(desired);
                    }else if let Some((a,z))=desired.zip(observed){extra_error+=(a-z).abs();extra_count+=1;row.push(Some(a));}else{row.push(None);}
                }
                extra_target.push(row);
            }
        }
    }
    if counts.iter().sum::<usize>()==0{return Ok(None);}
    let errors=(0..5).map(|i|if counts[i]>0{Some(sums[i]/counts[i] as f64)}else{None}).collect::<Vec<_>>();
    let basic=sums.iter().sum::<f64>()/counts.iter().sum::<usize>() as f64;
    let mut result=json!({"policy":PERFORMANCE_POLICY,"targetDigest":operative::digest("measured-voice-performance-target",&json!(target))?,
        "dimensions":["rms","peak","zeroCrossing","lagOne","envelopeChange"],"errors":errors,"counts":counts,
        "error":basic,"saturated":saturated,"claimsIntelligibility":false,"claimsIdentity":false});
    if prosodic{
        let extra=if extra_count>0{Some(extra_error/extra_count as f64)}else{None};
        let contour=if learned_contour.len()==segments.len()&&learned_contour.len()>1{
            let used=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
            let d=crate::owned_sound_corpus::acoustic_contour_distance(&learned_contour,&observed_contour,&|work|{
                b.check()?;let next=used.get().checked_add(work).ok_or("E_LIMIT: Voice macro-prosody work")?;
                if next>remaining{return Err("E_RESOURCE_EXHAUSTED: Voice macro-prosody".into());}used.set(next);Ok(())
            })?;b.charge(used.get(),0)?;
            Some(d/(1.+d))
        }else{None};
        let mut numerator=basic+extra.unwrap_or(0.)+contour.unwrap_or(0.);
        let mut axes=1+extra.is_some()as usize+contour.is_some()as usize;
        result["targetDigest"]=json!(operative::digest("measured-voice-hierarchical-performance-target",&json!([target,extra_target]))?);
        result["prosody"]=json!({"policy":"asterion.voice-prosody-hierarchy/1","extraError":extra,"contourError":contour,"observedCoordinates":extra_count});
        if pitch_contour{
            let pitch=(!pitch_slots.is_empty()).then(||pitch_error/pitch_slots.len()as f64);
            let periodicity=(!periodicity_slots.is_empty()).then(||periodicity_error/periodicity_slots.len()as f64);
            numerator+=pitch.unwrap_or(0.)+periodicity.unwrap_or(0.);axes+=pitch.is_some()as usize+periodicity.is_some()as usize;
            result["prosody"]["pitchContour"]=json!({"policy":pitch_policy,"pitchError":pitch,"periodicityError":periodicity,
                "observedPitchSlots":pitch_slots,"observedPeriodicitySlots":periodicity_slots,
                "claimsIntelligibility":false,"claimsIdentity":false});
        }
        if spectral{
            let error=(!spectral_slots.is_empty()).then(||spectral_error/spectral_slots.len()as f64);
            numerator+=error.unwrap_or(0.);axes+=error.is_some()as usize;
            result["prosody"]["spectralEnvelope"]=json!({"policy":prosody::SPECTRAL_POLICY,"error":error,"observedSlots":spectral_slots,
                "claimsIntelligibility":false,"claimsIdentity":false});
        }
        result["error"]=json!(numerator/axes as f64);
    }
    if observe_actor{result["actorObservation"]=actor_performance::observation(&actor_rows);}
    Ok(Some(result))
}
fn comparable_retake(a:&Value,z:&Value)->bool{
    comparable_actor_retake(a,z,false)
}
fn comparable_actor_retake(a:&Value,z:&Value,actor_improved:bool)->bool{
    let x=&a["performanceFit"];let y=&z["performanceFit"];
    if x["policy"]!=PERFORMANCE_POLICY||y["policy"]!=PERFORMANCE_POLICY||x["targetDigest"]!=y["targetDigest"]||
        a["dialogueContext"]!=z["dialogueContext"]||
        a["knowledgeArticulationPolicy"]!=z["knowledgeArticulationPolicy"]||a["voiceDelivery"]!=z["voiceDelivery"]||
        a["pronunciationChoice"]["pronunciationDigest"]!=z["pronunciationChoice"]["pronunciationDigest"]||
        (a["knowledgeArticulationPolicy"]==KNOWLEDGE_ARTICULATION&&
            (a["vocalConditionReadback"]!=z["vocalConditionReadback"]||a.get("articulationFit").is_none()||z.get("articulationFit").is_none()))||
        a["timeline"]!=z["timeline"]||a["language"]!=z["language"]||a["channels"]!=z["channels"]||a["sampleRate"]!=z["sampleRate"]||
        a["wavSha256"]==z["wavSha256"]||x["saturated"].as_u64().is_none_or(|n|y["saturated"].as_u64().is_none_or(|m|m>n)){
        return false;
    }
    let note_ok=match(a["noteObservations"].as_array(),z["noteObservations"].as_array()){
        (Some(a),Some(z)) if a.len()==z.len()=>a.iter().zip(z).all(|(x,y)|{
            match(x["errorCents"].as_f64(),y["errorCents"].as_f64()){
                (Some(a),Some(z))=>z.abs()<=a.abs()+1e-6,
                (None,None)|(None,Some(_))=>true,
                (Some(_),None)=>false
            }
        }),_=>false
    };
    let extra_ok=if x.get("prosody").is_some()||y.get("prosody").is_some(){
        x["prosody"]["policy"]=="asterion.voice-prosody-hierarchy/1"&&x["prosody"]["policy"]==y["prosody"]["policy"]&&
            x["prosody"]["observedCoordinates"]==y["prosody"]["observedCoordinates"]&&["extraError","contourError"].iter().all(|key|{
                match(x["prosody"][*key].as_f64(),y["prosody"][*key].as_f64()){
                    (Some(a),Some(z))=>z<=a+1e-6,(None,None)=>true,_=>false}
            })
    }else{true};
    let pitch_ok=if x["prosody"].get("pitchContour").is_some()||y["prosody"].get("pitchContour").is_some(){
        let (p,q)=(&x["prosody"]["pitchContour"],&y["prosody"]["pitchContour"]);
        let support=|key:&str|p[key].as_array().zip(q[key].as_array()).is_some_and(|(a,z)|a.iter().all(|v|z.contains(v)));
        let error=|key:&str|match(p[key].as_f64(),q[key].as_f64()){
            (Some(a),Some(z))=>z<=a+1e-6,(None,Some(_))|(None,None)=>true,_=>false};
        p["policy"].as_str().is_some_and(prosody::pitch_policy)&&p["policy"]==q["policy"]&&support("observedPitchSlots")&&support("observedPeriodicitySlots")&&error("pitchError")&&error("periodicityError")
    }else{true};
    let spectrum_ok=if x["prosody"].get("spectralEnvelope").is_some()||y["prosody"].get("spectralEnvelope").is_some(){
        let(p,q)=(&x["prosody"]["spectralEnvelope"],&y["prosody"]["spectralEnvelope"]);
        p["policy"]==prosody::SPECTRAL_POLICY&&p["policy"]==q["policy"]&&
            p["observedSlots"].as_array().zip(q["observedSlots"].as_array()).is_some_and(|(a,z)|a.iter().all(|v|z.contains(v)))&&
            match(p["error"].as_f64(),q["error"].as_f64()){
                (Some(a),Some(z))=>z<=a+1e-6,(None,Some(_))|(None,None)=>true,_=>false}
    }else{true};
    let (phones_ok,phones_improved)=articulation::comparison(a.get("articulationFit"),z.get("articulationFit"));
    let (dynamics_ok,dynamics_improved)=score_dynamics::comparison(a.get("scoreDynamicsFit"),z.get("scoreDynamicsFit"));
    let (join_ok,join_improved)=phrase_join::comparison(a.get("phraseJoinFit"),z.get("phraseJoinFit"));
    note_ok&&extra_ok&&pitch_ok&&spectrum_ok&&phones_ok&&dynamics_ok&&join_ok&&x["error"].as_f64().zip(y["error"].as_f64()).is_some_and(|(a,z)|
        z+1e-6<a||((phones_improved||dynamics_improved||join_improved||actor_improved)&&z<=a+1e-6))&&
        // No measured acoustic axis can get worse to lower an aggregate.
        x["errors"].as_array().zip(y["errors"].as_array()).is_some_and(|(a,z)|a.len()==z.len()&&a.iter().zip(z).all(|(x,y)|{
            match(x.as_f64(),y.as_f64()){(Some(x),Some(y))=>y<=x+1e-6,(None,None)=>true,_=>false}
        }))
}

const VOICE_ROUTE_HEADS:&[&str]=&["context","phonology","performance","singing-performance","performance-context","flow","decode"];
fn validate_voice_route(config:&Value,route:&Value,revision:&str)->Result<()>{
    use super::sound_sequence::specialists;
    if config["audioSpecialistPolicy"]!=specialists::POLICY||route["policy"]!=specialists::POLICY||route["revision"]!=revision||route["competenceVerified"]!=false{
        return Err("E_INTEGRITY: acquired Voice exact specialist route revision".into());
    }
    let ids=|v:&Value|->Result<BTreeSet<String>>{
        let rows=v.as_array().ok_or("E_TYPE: Voice specialist selection")?;
        let mut out=BTreeSet::new();for row in rows{
            if !out.insert(row.as_str().ok_or("E_TYPE: exact Voice specialist identity")?.to_owned()){
                return Err("E_CONFLICT: repeated Voice specialist identity".into());
            }
        }Ok(out)
    };
    let selected=ids(&route["selected"])?;
    let mut union=BTreeSet::new();let mut used=BTreeSet::new();
    for key in VOICE_ROUTE_HEADS{
        if let Some(head)=config["audioSpecialistHeads"].get(*key){
            let available=ids(&head["declared"])?;
            union.extend(available.iter().cloned());
            let expected=available.intersection(&selected).cloned().collect::<BTreeSet<_>>();
            if ids(&route["heads"][*key]["selected"])?!=expected{return Err("E_INTEGRITY: mirrored Voice head selection changed".into())}
            used.insert(*key);
        }
    }
    if !selected.is_subset(&union)||route["heads"].as_object().is_none_or(|rows|rows.keys().map(String::as_str).collect::<BTreeSet<_>>()!=used){
        return Err("E_SCOPE: Voice route includes a head or optional residual not used by the actual producer".into());
    }Ok(())
}
impl NativeSession{
    fn voice_specialist_plan(&self,config:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
        use super::sound_sequence::specialists;
        if config["audioSpecialistPolicy"]!=specialists::POLICY{return Ok(None)}
        let manifest=&self.source.reader.manifest().manifest;
        let mut heads=BTreeMap::new();
        for key in VOICE_ROUTE_HEADS{
            let Some(card)=config["audioSpecialistHeads"].get(*key)else{continue};
            let operation=operative::field(card,"operation")?;
            let id=manifest.exports.get(operation).ok_or("E_MODEL: acquired Voice specialty export")?.object.to_string();
            if card["mechanism"]!=id{return Err("E_INTEGRITY: signed Voice specialty mechanism identity".into())}
            let mechanism=self.source.record("mechanisms",&id,b)?.ok_or("E_INCOMPLETE: acquired Voice specialty mechanism")?;
            if mechanism["payload"]["acquisitionState"]!="trained_candidate"{return Err("E_UNAVAILABLE: actual learned Voice specialist required".into())}
            let program=operative::field(&mechanism["payload"],"program")?;
            let graph=self.source.record("objects",program,b)?.ok_or("E_INCOMPLETE: acquired Voice specialty graph")?["payload"].clone();
            let declared=specialists::declared(specialists::graph(&graph))?;
            if card["declared"]!=json!(declared){return Err("E_INTEGRITY: Voice specialty roster differs from actual graph".into())}
            let multiplier=if graph["field"].is_object(){graph["integration"]["steps"].as_u64().unwrap_or(1).saturating_mul(2)}
                // Full-extent operator estimates already include all admitted
                // token positions and attention. The acquired causal decoder
                // can reuse prefix computation; count a full sequence per beam
                // here, while its actual runtime still checks the real budget.
                else if graph["forward"].is_object(){graph["policy"]["beam_width"].as_u64().unwrap_or(1)}else{1};
            heads.insert((*key).to_owned(),(graph,multiplier));
        }
        let working=self.available_memory()?.min(b.limits.memory_bytes);
        let picked=specialists::select(self.source.revision(),&heads,working,b)?;
        if let Some(route)=&picked{validate_voice_route(config,route,self.source.revision())?;}
        Ok(picked)
    }
    /// Select separate actual planning heads. Do not spend the acoustic
    /// output grant on unused waveform banks or count a graph declaration as
    /// activation. The context encoder executes once per planning stage.
    fn singing_specialist_plan(&self,config:&Value,operations:&BTreeMap<&str,String>,b:&mut Budget<'_>)->Result<Option<Value>>{
        use super::sound_sequence::specialists;
        if config["audioSpecialistPolicy"]!=specialists::POLICY{return Ok(None)}
        let manifest=&self.source.reader.manifest().manifest;
        let mut heads=BTreeMap::new();
        for(&role,operation)in operations{
            let raw_role=match role{"score"=>"singing-score","alignment"=>"singing-alignment",other=>other};
            let Some(card)=config["audioSpecialistHeads"].get(raw_role)else{continue};
            let id=manifest.exports.get(operation).ok_or("E_MODEL: acquired singing planning export")?.object.to_string();
            let mechanism=self.source.record("mechanisms",&id,b)?.ok_or("E_INCOMPLETE: actual singing planning mechanism")?;
            if mechanism["payload"]["acquisitionState"]!="trained_candidate"{return Err("E_UNAVAILABLE: actual learned singing planner required".into())}
            let program=operative::field(&mechanism["payload"],"program")?;
            let graph=self.source.record("objects",program,b)?.ok_or("E_INCOMPLETE: acquired singing planning graph")?["payload"].clone();
            let expected=if role=="context"{"encoder"}else{"forward"};
            if !graph[expected]["nodes"].is_array(){return Err("E_MODEL: signed singing planner actual encoder or decoder".into())}
            let declared=specialists::declared(specialists::graph(&graph))?;
            if declared.is_empty()||card["declared"]!=json!(declared){return Err("E_INTEGRITY: acquired singing planner alias differs from the signed raw specialty roster".into())}
            let multiplier=if role=="context"{3}else{graph["policy"]["beam_width"].as_u64().unwrap_or(1)};
            heads.insert(role.to_owned(),(graph,multiplier));
        }
        let working=self.available_memory()?.min(b.limits.memory_bytes);
        specialists::select(self.source.revision(),&heads,working,b)
    }
    /// Reobserve only the just-delivered PCM via the signed, acquired CTC
    /// acoustic observer. The exact expected phone sequence is not an input
    /// to the observer; it enters the independent numerical comparison later.
    fn articulation_fit(&self,config:&Value,pcm:&[i32],channels:usize,rate:usize,frames:usize,segments:&[Value],wav:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Option<Value>>{
        let card=&config["articulationReadback"];
        if card["policy"]!=articulation::POLICY{return Ok(None)}
        let shape=&card["mediaShape"];
        let extent=shape[2].as_u64().and_then(|n|usize::try_from(n).ok()).filter(|n|*n>=frames).ok_or("E_MODEL: acquired Voice observation extent")?;
        if *shape!=json!([1,channels,extent])||pcm.len()!=frames.checked_mul(channels).ok_or("E_LIMIT: observed Voice PCM")?{return Ok(None)}
        let stride=card["frameStride"].as_u64().and_then(|n|usize::try_from(n).ok()).filter(|n|*n>0).ok_or("E_CLOCK: acquired Voice articulation stride")?;
        let op=operative::field(card,"operation")?;
        let id=self.source.reader.manifest().manifest.exports.get(op).ok_or("E_MODEL: signed Voice acoustic alignment export")?.object.to_string();
        if card["mechanism"]!=id{return Err("E_INTEGRITY: signed Voice observer changed".into())}
        let mechanism=self.source.record("mechanisms",&id,b)?.ok_or("E_MODEL: acquired Voice acoustic observer")?;
        if mechanism["payload"]["acquisitionState"]!="trained_candidate"{return Ok(None)}
        let program=operative::field(&mechanism["payload"],"program")?;
        let graph=self.source.record("objects",program,b)?.ok_or("E_MODEL: Voice acoustic observer graph")?;
        if graph["payload"]["inputs"]["media"]["shape"]!=*shape{return Err("E_MODEL: exact Voice observer input shape".into())}
        let logits=graph["payload"]["outputs"]["logits"].as_str().ok_or("E_MODEL: actual Voice observer output")?;
        let output=graph["payload"]["nodes"].as_array().and_then(|nodes|nodes.iter().find(|row|row["id"]==logits)).ok_or("E_MODEL: actual Voice logit shape")?;
        if output["shape"][0]!=1||output["shape"][1]!=extent.div_ceil(stride){return Err("E_CLOCK: actual Voice CTC topology does not match signed stride".into())}
        let classes=output["shape"][2].as_u64().filter(|n|*n>1).ok_or("E_MODEL: actual Voice articulation classes")?;
        drop(graph);drop(mechanism);
        let phones=segments.iter().map(|s|s["phone"].as_u64().and_then(|n|usize::try_from(n).ok()).filter(|n|*n>0&&(*n as u64)<classes).ok_or("E_EVIDENCE: exact Voice phone target"))
            .collect::<std::result::Result<Vec<_>,_>>()?;
        let valid=frames.div_ceil(stride);
        if valid<phones.len()+phones.windows(2).filter(|p|p[0]==p[1]).count(){return Ok(None)}
        let samples=extent.checked_mul(channels).ok_or("E_LIMIT: actual Voice observation samples")?;
        let workspace=(samples as u64).checked_mul(64).and_then(|v|v.checked_add(classes.checked_mul(extent.div_ceil(stride)as u64)?.checked_mul(64)?)).ok_or("E_LIMIT: Voice alignment readback workspace")?;
        // An optional observer must never consume the ordinary output or
        // retained causal receipt's remaining resource grant.
        let required_work=workspace.div_ceil(16).saturating_add((frames as u64).saturating_mul((if config["causalTailProjection"]==causal_moments::TAIL_POLICY{132}else{100})+channels as u64*8));
        if workspace>b.limits.memory_bytes/3||required_work>=b.limits.work.saturating_sub(b.work){return Ok(None)}
        let Ok(_hold)=self.reserve_external(workspace)else{return Ok(None)};
        let mut media=vec![0f32;samples];
        b.charge((frames as u64).saturating_mul(channels as u64*4),0)?;
        for ch in 0..channels{for i in 0..frames{media[ch*extent+i]=pcm[i*channels+ch]as f32/8388608.;}}
        let limits=b.limits.clone();
        b.limits.work=limits.work-required_work;
        // Reserve actual phrase and receipt output, including the logits
        // JSON that is consumed internally and never published as audio.
        let reserve=(pcm.len()as u64).saturating_mul(14).saturating_add(16384);
        if limits.output_bytes.saturating_sub(b.output_bytes)<=reserve{b.limits=limits;return Ok(None)}
        b.limits.output_bytes=limits.output_bytes-reserve;
        let reply=self.invoke_metered(&json!({"operation":op,"inputs":{"media":{"shape":shape,"values":media}}}),b,cancel.clone());
        b.limits=limits;
        let response=match reply{Ok(v)=>v,Err(error) if ["E_RESOURCE_EXHAUSTED","E_BUDGET","E_CAPACITY","E_INCONCLUSIVE"].iter().any(|e|error.to_string().contains(e))=>return Ok(None),Err(error)=>return Err(error)};
        if response["revision"]!=self.source.revision()||response["namespace"]!=self.source.namespace(){return Err("E_STALE: Voice articulation observer".into())}
        self.check_output_retention(&response["dependencies"],"export",&cancel)?;
        let used=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work).saturating_sub(required_work);
        let result=articulation::evaluate(&response["result"]["outputs"]["logits"],valid,&phones,&|w|{
            b.check()?;let next=used.get().checked_add(w).ok_or("E_LIMIT: articulation readback work")?;
            if next>remaining{return Err("E_RESOURCE_EXHAUSTED: Voice articulation readback".into());}used.set(next);Ok(())
        });
        b.charge(used.get(),0)?;
        let mut observation=match result{Ok(Some(v))=>v,Ok(None)=>return Ok(None),Err(e) if e.to_string().contains("E_RESOURCE_EXHAUSTED")=>return Ok(None),Err(e)=>return Err(e)};
        observation["policy"]=json!(articulation::POLICY);observation["observer"]=json!(id);
        observation["targetDigest"]=json!(operative::digest("voice-articulation-target",&json!([rate,stride,phones,segments]))?);
        observation["wavSha256"]=wav.clone();observation["frameStride"]=json!(stride);
        Ok(Some(observation))
    }
    pub(super) fn voice_phrase(&self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let actor=actor_performance::Context::open(q,self.source.revision())?;
        let mut baseline=self.voice_phrase_attempt(q,None,b,cancel.clone())?;
        let observe_actor=|row:&Value|->Result<Option<Value>>{if let (Some(actor),Some(observation))=(&actor,row["performanceFit"].get("actorObservation")){actor.score(observation)}else{Ok(None)}};
        let actor_baseline=observe_actor(&baseline)?;
        let mut actor_seed=q["seed"].clone();
        if q["mode"]!="produce"{return Ok(baseline);}
        // Deliberate fixed-seed review and actual selected identity routes
        // retain their exact prior meaning. A free vocal phrase may attempt
        // one independently compared retake, not an exhaustive search.
        let tail_enabled=baseline["causalTailProjection"]==causal_moments::TAIL_POLICY;
        let refinement_capacity=baseline["intraPhraseCausalCapacity"].as_u64().and_then(|n|usize::try_from(n).ok())
            .filter(|_|baseline["intraPhraseCausalPolicy"]==intra::POLICY&&baseline["timeline"]["segments"].as_array().is_some_and(|v|v.len()>1));
        let join_retry=baseline["phraseJoinFit"]["error"].as_f64().is_some_and(|v|v>1e-9);
        let retry=q.get("ownedVocalArticulation").is_none()&&baseline["performanceFit"]["error"].as_f64().is_some_and(|e|e>0.04||refinement_capacity.is_some()||
            baseline["articulationFit"]["phoneEditDistance"].as_u64().is_some_and(|n|n>0)||
            baseline["scoreDynamicsFit"]["error"].as_f64().is_some_and(|v|v>0.)||join_retry||actor_baseline.is_some())
            &&q["reviewTransition"]!=true&&(q.get("requiredVocalSource").is_none()||
                baseline["knowledgeArticulationPolicy"]==KNOWLEDGE_ARTICULATION&&baseline.get("articulationFit").is_some());
        if retry{
            let held=crate::native_program::value_bytes(&baseline,b.limits.memory_bytes,0)?;
            // Retake is an optional optimization, never a new generation
            // prerequisite. If the first execution consumed the operation
            // grant, publish its intact output instead of starting another.
            let (_,wire)=crate::native_program::canonical_extent(&baseline,b.limits.memory_bytes,0)?;
            let reserve=wire.saturating_add(4096);
            let continuity_work=if baseline["continuityPolicy"]==continuity::POLICY{
                baseline["timeline"]["end"].as_u64().unwrap_or(0).saturating_mul((if tail_enabled{112}else{64})+baseline["channels"].as_u64().unwrap_or(1)*4)
            }else{0};
            let join_work=if baseline.get("phraseJoinFit").is_some(){baseline["sampleRate"].as_u64().unwrap_or(0)/100*baseline["channels"].as_u64().unwrap_or(1)*48}else{0};
            let work_reserve=reserve.div_ceil(64).saturating_add(continuity_work).saturating_add(join_work);
            if held<=b.limits.memory_bytes/3&&b.limits.output_bytes.saturating_sub(b.output_bytes)>reserve
                &&b.limits.work.saturating_sub(b.work)>work_reserve{
                if let Ok(_hold)=self.reserve_external(held){
                let limits=b.limits.clone();
                b.limits.memory_bytes=limits.memory_bytes.saturating_sub(held);
                b.limits.work=limits.work-work_reserve;
                b.limits.output_bytes=limits.output_bytes-reserve;
                let mut next=q.clone();
                // The first phone has no earlier *current-phrase* prefix.
                // If its actual boundary is abnormal, a deterministic new
                // acoustic draw under the identical prior context can
                // improve its starting phase, unlike a purely later-phone
                // refinement. Keep one bounded alternative either way.
                let measured_rows=if let Some(capacity)=refinement_capacity.filter(|_|!join_retry&&actor_baseline.is_none()){
                    let used=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
                    let rows=intra::measure_tail(&baseline,capacity,tail_enabled,&|w|{b.check()?;let next=used.get().checked_add(w).ok_or("E_LIMIT: causal Voice refinement work")?;
                        if next>remaining{return Err("E_RESOURCE_EXHAUSTED: causal Voice refinement".into());}used.set(next);Ok(())});
                    b.charge(used.get(),0)?;match rows{Ok(v)=>v,Err(e) if e.to_string().contains("E_RESOURCE_EXHAUSTED")=>None,Err(e)=>return Err(e)}
                }else{None};
                // Keep the original seed for exact causal conditioning; a
                // stochastic retake would confound this learned correction.
                if measured_rows.is_none(){let mut hash=Sha256::new();hash.update(b"asterion.voice-acoustic-retake/1");
                    hash.update(baseline["wavSha256"].as_str().unwrap_or("").as_bytes());next["seed"]=json!(hash.finalize().to_vec());}
                let alternative=self.voice_phrase_attempt(&next,measured_rows.as_ref(),b,cancel);
                // Reobserve the candidate's actual prefix independently,
                // within the same optional retake budget. Never compare a
                // changed phone clock or claim the provisional rows are the
                // final selected waveform's own causal observation.
                let observed_candidate=if let (Ok(candidate),Some(rows),Some(capacity))=(&alternative,&measured_rows,refinement_capacity){
                    if candidate["timeline"]==baseline["timeline"]{
                        let used=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
                        let actual=intra::measure_tail(candidate,capacity,tail_enabled,&|w|{b.check()?;let next=used.get().checked_add(w).ok_or("E_LIMIT: causal Voice candidate work")?;
                            if next>remaining{return Err("E_RESOURCE_EXHAUSTED: causal Voice candidate observation".into());}used.set(next);Ok(())});
                        b.charge(used.get(),0)?;match actual{Ok(Some(actual))=>Some((operative::digest("voice-intra-phrase-rows",&actual["rows"])?,intra::drift(rows,&actual)?)),
                            Ok(None)=>None,Err(e) if e.to_string().contains("E_RESOURCE_EXHAUSTED")=>None,Err(e)=>return Err(e)}
                    }else{None}
                }else{None};
                b.limits=limits;
                match alternative{
                    Ok(candidate)=>{
                        let actor_candidate=observe_actor(&candidate)?;
                        let (actor_ok,actor_improved)=actor_performance::comparison(actor_baseline.as_ref(),actor_candidate.as_ref());
                        let selected=actor_ok&&(if actor.is_some(){comparable_actor_retake(&baseline,&candidate,actor_improved)}else{comparable_retake(&baseline,&candidate)})&&(measured_rows.is_none()||observed_candidate.is_some());
                        let mut proof=json!({"policy":PERFORMANCE_POLICY,"baseline":baseline["wavSha256"],"candidate":candidate["wavSha256"],
                            "baselineError":baseline["performanceFit"]["error"],"candidateError":candidate["performanceFit"]["error"],
                            "selected":selected,"claimsIndependentAcceptance":false});
                        if actor.is_some(){proof["genericActorPerformance"]=json!({"policy":actor_performance::POLICY,"baseline":actor_baseline,"candidate":actor_candidate,"nonregressive":actor_ok,"improved":actor_improved,"claimsIdentity":false});}
                        if baseline.get("articulationFit").is_some(){
                            let (comparable,improved)=articulation::comparison(baseline.get("articulationFit"),candidate.get("articulationFit"));
                            proof["articulation"]=json!({"policy":articulation::POLICY,"baseline":baseline["articulationFit"],
                                "candidate":candidate["articulationFit"],"nonregressive":comparable,"improved":improved,
                                "claimsIndependentIntelligibility":false});
                        }
                        if baseline.get("scoreDynamicsFit").is_some(){
                            let (comparable,improved)=score_dynamics::comparison(baseline.get("scoreDynamicsFit"),candidate.get("scoreDynamicsFit"));
                            proof["scoreDynamics"]=json!({"policy":score_dynamics::POLICY,"baseline":baseline["scoreDynamicsFit"],
                                "candidate":candidate["scoreDynamicsFit"],"nonregressive":comparable,"improved":improved,"claimsMusicalQuality":false});
                        }
                        if baseline.get("phraseJoinFit").is_some(){
                            let (comparable,improved)=phrase_join::comparison(baseline.get("phraseJoinFit"),candidate.get("phraseJoinFit"));
                            proof["phraseJoin"]=json!({"policy":phrase_join::POLICY,"baseline":baseline["phraseJoinFit"],
                                "candidate":candidate["phraseJoinFit"],"nonregressive":comparable,"improved":improved});
                        }
                        if let Some(rows)=&measured_rows{
                            let source_digest=operative::digest("voice-intra-phrase-rows",&rows["rows"])?;
                            proof["causalRefinement"]=json!({"policy":intra::POLICY,"conditioningDigest":source_digest,
                                "observedRows":rows["observedRows"],"sourceWavSha256":baseline["wavSha256"],"candidateWavSha256":candidate["wavSha256"],
                                "candidateObservationDigest":observed_candidate.as_ref().map(|v|&v.0),"meanNormalizedPrefixDrift":observed_candidate.as_ref().map(|v|v.1),
                                "sameSeed":true,"usesFutureTarget":false,"claimsCanonicalIdentity":false});
                            if tail_enabled{proof["causalRefinement"]["tailPolicy"]=json!(causal_moments::TAIL_POLICY);}
                        }
                        if selected{baseline=candidate;if actor.is_some(){actor_seed=next["seed"].clone();}}
                        baseline["performanceRetake"]=proof;
                    },
                    Err(error) if error.to_string().contains("E_RESOURCE_EXHAUSTED")||error.to_string().contains("E_BUDGET")=>{
                        baseline["performanceRetake"]=json!({"policy":PERFORMANCE_POLICY,"state":"insufficient-operation-resources","selected":false,"claimsIndependentAcceptance":false});
                    },
                    Err(error) if ["E_INCONCLUSIVE","E_CAPACITY","E_INCOMPLETE"].iter().any(|e|error.to_string().contains(e))=>{
                        baseline["performanceRetake"]=json!({"policy":PERFORMANCE_POLICY,"state":"alternative-unresolved","selected":false,"claimsIndependentAcceptance":false});
                    },
                    Err(error)=>return Err(error),
                }
                }else{baseline["performanceRetake"]=json!({"policy":PERFORMANCE_POLICY,"state":"insufficient-operation-resources","selected":false,"claimsIndependentAcceptance":false});}
            }
        }
        if baseline["continuityPolicy"]==continuity::POLICY{
            if let Some(state)=continuity::State::open(q,self.source.revision(),u32::try_from(baseline["sampleRate"].as_u64().ok_or("E_CLOCK: causal Voice output rate")?)?,tail_enabled)?{
                let proof=state.condition_receipt()?;
                if proof.as_ref()!=baseline.get("continuityConditioning"){return Err("E_INTEGRITY: causal Voice selected conditioning changed".into());}
                let mut delivered=state.delivered(&baseline,b)?;
                if let Some(actor)=&actor{
                    let profile=actor.retain(baseline["performanceFit"].get("actorObservation"),&delivered["body"]["lastPcmSha256"],&actor_seed)?;
                    delivered["body"]["actorPerformanceProfile"]=profile;
                    delivered["digest"]=json!(operative::digest("native-voice-causal-history",&delivered["body"])?);
                    let score=observe_actor(&baseline)?.unwrap_or(Value::Null);baseline["actorPerformanceScore"]=score;
                    baseline["actorPerformancePolicy"]=json!(actor_performance::POLICY);
                }
                baseline["voiceContinuity"]=delivered;
            }
        }
        if q.get("artistVoiceEnvelopePolicy").is_some(){
            if q["artistVoiceEnvelopePolicy"]!=artist_fit::POLICY||q["reviewTransition"]==true||
                q["requiredVocalSource"]["profile"]!="K05"{
                return Err("E_SCOPE: exact selected Artist voice periodic envelope readback".into())
            }
            // Only the selected final take is observed. Do not repeat the
            // work for a rejected retake or reopen any source recording.
            let limits=b.limits.clone();
            let reserve=(baseline["timeline"]["end"].as_u64().unwrap_or(0)).saturating_mul(12).saturating_add(16384);
            if reserve<b.limits.work.saturating_sub(b.work){
                b.limits.work=limits.work-reserve;
                let result=artist_fit::observe(&baseline,&q["requiredVocalSource"],&q["knowledge"],b);
                b.limits=limits;
                match result{
                    Ok(Some(fit))=>baseline["artistVoiceEnvelopeObservation"]=fit,
                    Ok(None)=>{},
                    // Diagnostic inability is not a production refusal. An
                    // interrupted owner run still propagates cancellation.
                    Err(_)=>{b.check()?;}
                }
            }
        }
        b.output(&baseline)?;Ok(baseline)
    }
    fn voice_phrase_attempt(&self,q:&Value,refinement:Option<&Value>,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let manifest=&self.source.reader.manifest().manifest;
        if self.output_only||!self.compute||self.source.reader.authority()!=AuthorityState::Authorized||
            q["expected"]!=self.source.revision()||manifest.profile!=Some(Profile::Executable(6))||!manifest.dependencies.is_empty(){
            return Err("E_PERMISSION: current signed self-contained Voice required".into())
        }
        let profile_id=manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: Voice profile")?.object.to_string();
        let profile=self.source.record("objects",&profile_id,b)?.ok_or("E_INCOMPLETE: missing Voice profile")?;
        let production=profile["payload"]["content"]["executable.production"][0].as_str().ok_or("E_INCOMPLETE: Voice production")?;
        let source=self.source.record("objects",production,b)?.ok_or("E_INCOMPLETE: signed vocal interface")?;
        let config=&source["payload"];
        let positive=|key:&str|->Result<usize>{Ok(usize::try_from(config[key].as_u64().filter(|v|*v>0).ok_or("E_SHAPE: Voice capacity")?)?)};
        let rate=positive("sampleRate")?;
        let samples=positive("maximumSamples")?;
        let capacity=positive("phoneCapacity")?;
        let bytes=positive("contextCapacity")?.checked_sub(56).filter(|v|*v>0).ok_or("E_SHAPE: Voice text capacity")?;
        let inventory=config["phoneInventory"].as_array().filter(|v|!v.is_empty()).ok_or("E_INCOMPLETE: signed phone inventory")?;
        let mut languages=BTreeMap::new();let mut entries=Vec::new();
        for row in inventory{
            b.charge(128,0)?;
            let id=row["id"].as_u64().filter(|id|*id>0).ok_or("E_TYPE: voiced identifier")?;
            let language=operative::field(row,"language")?;
            if languages.insert(id,language).is_some(){return Err("E_AMBIGUOUS: repeated phone".into())}
            entries.push(json!({"id":id,"language":language,"symbol":operative::field(row,"symbol")?}));
        }
        let delivery=q.get("voiceDelivery");
        if let Some(value)=delivery{
            delivery_control::verify(value)?;
            if config["deliveryControlPolicy"]!=delivery_control::POLICY||q["reviewTransition"]==true||
                !matches!(q["mode"].as_str(),Some("produce"|"plan")){
                return Err("E_SCOPE: acquired Voice delivery control unavailable".into())
            }
        }
        let condition=q.get("requiredVocalSource");
        let knowledge_continuity=q["knowledgeContinuityPolicy"]==KNOWLEDGE_CONTINUITY;
        let knowledge_articulation=q["knowledgeArticulationPolicy"]==KNOWLEDGE_ARTICULATION;
        let articulation_port=config["performanceReadbackPolicy"]==PERFORMANCE_POLICY&&
            config["articulationReadback"]["policy"]==articulation::POLICY;
        if q.get("knowledgeArticulationPolicy").is_some()&&(!knowledge_articulation||condition.is_none()||
            q["reviewTransition"]==true||!articulation_port){
            return Err("E_SCOPE: original selected-Knowledge articulation correction route".into())
        }
        if q.get("knowledgeContinuityPolicy").is_some()&&(!knowledge_continuity||condition.is_none()||
            q["reviewTransition"]==true||config["causalContinuityPolicy"]!=continuity::POLICY){
            return Err("E_SCOPE: original selected-Knowledge causal Voice route".into())
        }
        if let Some(selected)=condition{
            condition_proof::selected(selected,&q["knowledge"])?;
            let operation=manifest.exports.get("produce/voice").ok_or("E_INCOMPLETE: acquired Voice production")?.object.to_string();
            let mechanism=self.source.record("mechanisms",&operation,b)?.ok_or("E_INCOMPLETE: acquired Voice mechanism")?;
            // The owned outer controller is a creative program closure;
            // it invokes the acquired protected acoustic operators.
            if mechanism["payload"]["mode"]!="creative"{
                return Err("E_INCOMPATIBLE: the acquired Voice production controller is required".into());
            }
            let name=operative::field(&mechanism["payload"],"program")?;
            let program=self.source.record("objects",name,b)?.ok_or("E_INCOMPLETE: exact Voice program")?;
            let (owner,id)=condition_proof::program(&program["payload"],rate)?;
            if owner!=self.source.namespace(){return Err("E_SCOPE: the Voice WAV encoder must be in the exact admitted edition".into());}
            let encoding=self.source.record("mechanisms",id,b)?.ok_or("E_INCOMPLETE: owned Voice WAV encoder")?;
            let codec=operative::field(&encoding["payload"],"program")?;
            let codec=self.source.record("objects",codec,b)?.ok_or("E_INCOMPLETE: owned Voice WAV codec")?;
            condition_proof::codec(&codec,rate)?;
        }
        let owned=if q.get("ownedVocalArticulation").is_some(){
            if condition.is_some()||q.get("audioSpecialistRoute").is_some()||q["reviewTransition"]==true||
                q.get("pitchRealizationPolicy").is_some()||q.get("scorePitchRealizationPolicy").is_some()||q.get("spectralRealizationPolicy").is_some()||
                !matches!(q["mode"].as_str(),Some("inspect"|"produce"))||
                q["knowledge"].as_array().is_some_and(|rows|!rows.is_empty()){
                return Err("E_SCOPE: owned original vocal articulation is independent of envelope or unrelated routes".into());
            }
            Some(owned_articulation::select(self,config,q,b,&cancel)?)
        }else{None};
        if q["mode"]=="inspect"{
            let mut result=json!({"revision":self.source.revision(),"sampleRate":rate,"maximumSamples":samples,
                "phoneCapacity":capacity,"textBytes":bytes,"inventory":entries,"independentAcceptance":false,
                "nativePlanner":manifest.exports.contains_key("plan/voice")});
            if q["describeOwnedVocalArticulation"]==true||owned.is_some(){
                result["ownedVocalArticulationPolicy"]=config["ownedVocalArticulationPolicy"].clone();
                result["ownedVocalArticulationActive"]=json!(owned.is_some());
                if let Some(selection)=&owned{result["ownedVocalArticulationSource"]=selection.source.clone();}
            }
            if config["pronunciationChoicePolicy"]==pronunciation_choice::POLICY{
                result["pronunciationChoicePolicy"]=json!(pronunciation_choice::POLICY);
                result["pronunciationReadbackPolicy"]=json!(PRONUNCIATION_READBACK);
            }
            if config["pitchRealizationPolicy"]==pitch_realization::POLICY{result["pitchRealizationPolicy"]=json!(pitch_realization::POLICY);}
            if config["scorePitchRealizationPolicy"]==pitch_realization::SCORE_POLICY{result["scorePitchRealizationPolicy"]=json!(pitch_realization::SCORE_POLICY);}
            if config["spectralRealizationPolicy"]==spectral_realization::POLICY{result["spectralRealizationPolicy"]=json!(spectral_realization::POLICY);}
            if config["spectralResidualPolicy"]==spectral_realization::RESIDUAL_POLICY{result["spectralResidualPolicy"]=json!(spectral_realization::RESIDUAL_POLICY);}
            if config["deliveryControlPolicy"]==delivery_control::POLICY{result["deliveryControlPolicy"]=json!(delivery_control::POLICY);}
            if config["acousticStressPolicy"]==delivery_control::ACOUSTIC_STRESS_POLICY{result["acousticStressPolicy"]=json!(delivery_control::ACOUSTIC_STRESS_POLICY);}
            if config["balancedDeliveryClockPolicy"]==delivery_control::BALANCED_CLOCK_POLICY{result["balancedDeliveryClockPolicy"]=json!(delivery_control::BALANCED_CLOCK_POLICY);}
            if config["lexicalContinuationPolicy"]==lexical::POLICY&&manifest.exports.contains_key("plan/voice-contextual"){
                result["contextualPlanningPolicy"]=json!(lexical::PLANNING_POLICY);
                result["dialogueContextPolicy"]=json!(lexical::DIALOGUE_POLICY);
                if config["prosodyPitchProjection"]==prosody::RELATIVE_PITCH_POLICY&&config["performanceReadbackPolicy"]==PERFORMANCE_POLICY&&config["causalContinuityPolicy"]==continuity::POLICY{
                    result["actorPerformancePolicy"]=json!(actor_performance::POLICY);
                    result["actorGeneralizationPolicy"]=json!(actor_performance::GENERALIZATION);
                }
            }
            if config["automaticSinging"]["policy"]==singing::POLICY{result["automaticSingingPolicy"]=json!(singing::POLICY);result["originalFormPolicy"]=json!(original_form::RELATIONAL_POLICY);result["originalPairedScorePolicy"]=json!(singing::PARTNER_POLICY);}
            if config["automaticSinging"]["ensembleContext"]["policy"]==crate::voice_ensemble_context::POLICY{
                result["originalEnsembleContext"]=config["automaticSinging"]["ensembleContext"].clone();
            }
            if config["lexicalContinuationPolicy"]==lexical::POLICY&&(condition.is_none()||knowledge_continuity){
                result["lexicalContinuationPolicy"]=json!(lexical::POLICY);result["lexicalHistoryPolicy"]=json!(lexical::HISTORY_POLICY);
            }
            if let Some(events)=config["vocalEvents"].as_array(){result["vocalEvents"]=json!(events);}
            if config["causalContinuityPolicy"]==continuity::POLICY&&(condition.is_none()||knowledge_continuity){result["continuityPolicy"]=json!(continuity::POLICY);result["phraseJoinPolicy"]=json!(phrase_join::POLICY);result["pauseConditioningPolicy"]=json!(continuity::PAUSE_POLICY);if result["dialogueContextPolicy"]==lexical::DIALOGUE_POLICY{result["dialogueJoinPolicy"]=json!(continuity::DIALOGUE_JOIN);}
                if config["causalTailProjection"]==causal_moments::TAIL_POLICY{result["causalTailProjection"]=json!(causal_moments::TAIL_POLICY);}}
            if knowledge_continuity{result["knowledgeContinuityPolicy"]=json!(KNOWLEDGE_CONTINUITY);}
            if articulation_port{result["knowledgeArticulationAvailable"]=json!(true);}
            if knowledge_articulation{result["knowledgeArticulationPolicy"]=json!(KNOWLEDGE_ARTICULATION);}
            if condition.is_some(){result["vocalConditionReadbackPolicy"]=json!(condition_proof::POLICY);}
            if condition.is_some_and(|v|v["profile"]=="K05"){result["artistVoiceEnvelopePolicy"]=json!(artist_fit::POLICY);}
            if q["chooseSpecialistRoute"]==true&&condition.is_none()&&q["reviewTransition"]!=true{
                if let Some(route)=self.voice_specialist_plan(config,b)?{result["audioSpecialistRoute"]=route;}
            }
            b.output(&result)?;return Ok(result)
        }
        if q["mode"]=="plan-singing"{
            // Deliberately separate construction from rendering: actual
            // acquired linguistic, score and alignment heads must complete
            // independent original planning before the native Voice decoder
            // is allowed to receive a concrete per-phone performance clock.
            if condition.is_some()||q.get("audioSpecialistRoute").is_some()||q["reviewTransition"]==true||config["automaticSinging"]["policy"]!=singing::POLICY{return Err("E_SCOPE: acquired original singing planner unavailable".into())}
            let text=operative::field(q,"text")?;let instruction=operative::field(q,"instruction")?;
            if text.trim().is_empty()||text.len()>bytes||instruction.len()>bytes{return Err("E_CAPACITY: original singing plan text".into())}
            let card=&config["automaticSinging"];
            let context=operative::field(card,"context")?;let phonology=operative::field(card,"phonology")?;
            let operation=|role:&str|->Result<String>{let row=&card[role];let op=operative::field(row,"operation")?;
                if manifest.exports.get(op).is_none_or(|v|row["mechanism"]!=v.object.to_string()){return Err("E_INTEGRITY: signed original singing planning head".into())}Ok(op.to_owned())};
            let score=operation("score")?;let align=operation("alignment")?;
            let operations=BTreeMap::from([("context",context.to_owned()),("phonology",phonology.to_owned()),("score",score.clone()),("alignment",align.clone())]);
            let route=self.singing_specialist_plan(config,&operations,b)?;
            let invoke=|role:&str,mut inputs:Value,b:&mut Budget<'_>|->Result<Value>{
                use super::sound_sequence::specialists;
                let op=operations.get(role).ok_or("E_MODEL: acquired singing exact head role")?;
                let chosen=route.as_ref().and_then(|r|r["heads"].get(role));
                if let Some(head)=chosen{inputs["controls"]=json!({"activeSpecialists":head["selected"]});}
                let mut reply=self.invoke_metered(&json!({"operation":op,"inputs":inputs}),b,cancel.clone())?;
                if reply["revision"]!=self.source.revision()||reply["namespace"]!=self.source.namespace(){return Err("E_STALE: original singing planning source".into())}
                self.check_output_retention(&reply["dependencies"],"export",&cancel)?;
                if chosen.is_some(){specialists::receipt(route.as_ref().ok_or("E_MODEL: actual singing specialist selection")?,role,&reply["result"]["specialistRouting"])?;}
                Ok(reply["result"].take())
            };
            let decode_rows=|role:&str,captured:Value,b:&mut Budget<'_>|->Result<Vec<Value>>{
                let c=invoke("context",json!({"captured_context":captured}),b)?;
                let d=invoke(role,json!({"context_tensor":c["context"],"context_mask":c["mask"]}),b)?;
                if d["complete"]!=true{return Err("E_INCONCLUSIVE: acquired original singing decoder frontier".into())}
                Ok(d["values"].as_array().ok_or("E_MODEL: actual original singing interpretations")?.clone())
            };
            let decode=|role:&str,captured:Value,b:&mut Budget<'_>|->Result<Vec<Value>>{
                Ok(decode_rows(role,captured,b)?.into_iter().filter_map(|v|v.get("value").cloned()).collect())
            };
            let form=original_form::Form::open(q,self.source.revision())?;
            let partner=q.get("originalPairedScore");
            let conditioned=partner.is_some_and(|p|p["policy"]==crate::voice_ensemble_context::POLICY);
            if conditioned&&card["ensembleContext"]["policy"]!=crate::voice_ensemble_context::POLICY{
                return Err("E_SCOPE: no acquired ensemble context on selected producer".into())
            }
            if let Some(peer)=partner{if (!conditioned&&peer["policy"]!=singing::PARTNER_POLICY)||peer["revision"]!=self.source.revision()||peer["sampleRate"]!=rate||form.is_none(){return Err("E_SCOPE: exact acquired original paired score source".into())}
                singing::pronunciation(&peer["pronunciation"],operative::field(peer,"text")?,&languages,capacity)?;
                singing::lower(&peer["pronunciation"],&peer["originalScore"],&peer["alignment"],operative::field(peer,"text")?,rate,capacity,samples)?;
            }
            let pronunciation=decode("phonology",json!({"transcript":text,"instruction":"","sourceScore":null}),b)?.into_iter()
                .find(|v|singing::pronunciation(v,text,&languages,capacity).is_ok()).ok_or("E_INCONCLUSIVE: complete original singing pronunciation")?;
            let mut captured=json!({"transcript":text,"instruction":instruction,"pronunciation":pronunciation});
            if card["scoreDeliveryMode"]==true{captured["deliveryMode"]=json!("singing");}
            // This changes the actual signed encoder input BEFORE the
            // acquired decoder runs. No generated note is rewritten later.
            let ensemble=if conditioned{
                let context=crate::voice_ensemble_context::project_score(&partner.unwrap()["originalScore"],rate,capacity,samples)?;
                captured["ensembleContext"]=context.clone();
                Some(json!({"policy":crate::voice_ensemble_context::POLICY,"context":context,
                    "enrolledAnnotation":card["ensembleContext"]["enrolledAnnotation"],
                    "encoderInput":operative::digest("original-ensemble-encoder-input",&captured)?,"actualInput":true}))
            }else{None};
            let rows=decode_rows("score",captured,b)?;
            let ranks=if let Some(form)=&form{form.rank(&rows,text,rate,capacity,samples)?}else{
                rows.iter().position(|v|singing::score(&v["value"],text,rate,capacity,samples).is_ok())
                    .map(|i|vec![(i,0.,0.)]).unwrap_or_default()
            };
            if ranks.is_empty(){return Err("E_INCONCLUSIVE: complete original singing score on supported phrase clock".into())}
            let mut selected=None;let mut tried=0usize;
            'scores: for rank in ranks{
                b.check()?;
                let score=&rows[rank.0]["value"];
                let pairing=if let Some(peer)=partner{
                    let pair=if conditioned{singing::conditioned_pair}else{singing::paired_score};
                    match pair(&peer["originalScore"],operative::field(peer,"text")?,score,text,rate,capacity,samples){Ok(v)=>Some(v),Err(_)=>continue}
                }else{None};
                tried+=1;
                let candidates=match decode("alignment",json!({"transcript":text,"pronunciation":pronunciation,"score":score}),b){
                    Ok(v)=>v,Err(e) if form.is_some()&&e.to_string().contains("E_INCONCLUSIVE: acquired original singing decoder frontier")=>continue,
                    Err(e)=>return Err(e)
                };
                for alignment in candidates{if let Ok(mut plan)=singing::lower(&pronunciation,score,&alignment,text,rate,capacity,samples){
                if let Some(route)=&route{plan["actualPlanningSpecialistSelection"]=route.clone();}
                if config["scoreConditioningPolicy"]==score_condition::POLICY{
                    plan["scoreConditioningPolicy"]=json!(score_condition::POLICY);
                    // A new plan explicitly opts into independent dynamic
                    // readback. Retained older scores keep exact receipts.
                    plan["scoreDynamicsReadbackPolicy"]=json!(score_dynamics::POLICY);
                }
                plan["revision"]=json!(self.source.revision());plan["sampleRate"]=json!(rate);plan["pronunciation"]=pronunciation.clone();plan["originalScore"]=score.clone();plan["alignment"]=alignment;
                if let Some(form)=&form{plan["originalForm"]=form.receipt(score,rank,tried)?;}
                if let Some(pairing)=&pairing{plan["originalPairedScore"]=pairing.clone();}
                if let Some(ensemble)=&ensemble{plan["originalEnsembleContext"]=ensemble.clone();}
                selected=Some(plan);break 'scores;
            }}}
            let output=selected.ok_or("E_INCONCLUSIVE: acquired original singing alignment and clock")?;b.output(&output)?;return Ok(output);
        }
        let learned_route=q.get("audioSpecialistRoute");
        if let Some(route)=learned_route{
            if condition.is_some()||q["reviewTransition"]==true{return Err("E_SCOPE: optional Voice routing is not an independently reviewed identity route".into())}
            validate_voice_route(config,route,self.source.revision())?;
        }
        let planning=q["mode"]=="plan";
        if q["mode"]!="produce"&&!planning{return Err("E_TYPE: phrase mode".into())}
        let selected_vocal_planning=q["describeSelectedVocalPlanning"]==true;
        if selected_vocal_planning&&(!planning||condition.is_some()||learned_route.is_some()||q["reviewTransition"]==true){
            return Err("E_SCOPE: selected vocal front-end requires the actual full ordinary Voice graph".into())
        }
        if planning&&(condition.is_some()||!manifest.exports.contains_key("plan/voice")){
            return Err("E_UNSUPPORTED: exact acquired Voice planner not retained".into())
        }
        let text=operative::field(q,"text")?;
        let phones=q["phones"].as_array().filter(|v|v.len()<=capacity).ok_or("E_SHAPE: phrase corrections")?;
        let notes=q["notes"].as_array().filter(|v|v.len()<=capacity).ok_or("E_SHAPE: phrase notes")?;
        let seed=q["seed"].as_array().filter(|v|v.len()==32&&v.iter().all(|n|n.as_u64().is_some_and(|x|x<=255))).ok_or("E_TYPE: phrase seed")?;
        if text.trim().is_empty()||text.len()>bytes||!notes.is_empty()&&notes.len()!=phones.len(){
            return Err("E_CAPACITY: split the utterance at an explicit phrase boundary or align each sung phone".into())
        }
        let locale=q["language"].as_str().ok_or("E_SCOPE: explicit or automatic phrase language")?;
        if !locale.is_empty()&&!languages.values().any(|v|*v==locale){return Err("E_SCOPE: language outside acquired inventory".into())}
        for id in phones{
            let lang=languages.get(&id.as_u64().ok_or("E_TYPE: explicit phone")?).ok_or("E_SCOPE: phone outside acquired inventory")?;
            if locale.is_empty()||*lang!=locale{return Err("E_SCOPE: corrections require one matching inventory language".into())}
        }
        if delivery.is_some()&&!notes.is_empty(){return Err("E_SCOPE: exact authored singing durations remain independent".into())}
        let realize_pitch=q["pitchRealizationPolicy"]==pitch_realization::POLICY;
        if q.get("pitchRealizationPolicy").is_some()&&(!realize_pitch||config["pitchRealizationPolicy"]!=pitch_realization::POLICY||
            config["prosodyPitchProjection"]!=prosody::RELATIVE_PITCH_POLICY||q["reviewTransition"]==true||planning||!phones.is_empty()||!notes.is_empty()){
            return Err("E_SCOPE: acquired own-wave expressive pitch realization unavailable".into())
        }
        let realize_score_pitch=q["scorePitchRealizationPolicy"]==pitch_realization::SCORE_POLICY;
        if q.get("scorePitchRealizationPolicy").is_some()&&(!realize_score_pitch||
            config["scorePitchRealizationPolicy"]!=pitch_realization::SCORE_POLICY||q["reviewTransition"]==true||
            planning||phones.is_empty()||notes.is_empty()||condition.is_some()||owned.is_some()||realize_pitch){
            return Err("E_SCOPE: own-wave authored score pitch correction unavailable".into())
        }
        let realize_spectrum=q["spectralRealizationPolicy"]==spectral_realization::POLICY;
        if q.get("spectralRealizationPolicy").is_some()&&(!realize_spectrum||config["spectralRealizationPolicy"]!=spectral_realization::POLICY||
            config["prosodySpectralProjection"]!=prosody::SPECTRAL_POLICY||q["reviewTransition"]==true||planning||!phones.is_empty()||!notes.is_empty()){
            return Err("E_SCOPE: acquired own-wave Voice spectral realization unavailable".into())
        }
        let spectral_residual=q["spectralResidualPolicy"]==spectral_realization::RESIDUAL_POLICY;
        if q.get("spectralResidualPolicy").is_some()&&(!spectral_residual||!realize_spectrum||config["spectralResidualPolicy"]!=spectral_realization::RESIDUAL_POLICY){
            return Err("E_SCOPE: exact signed own-wave residual realization unavailable".into());
        }
        let select_pronunciation=q["pronunciationChoicePolicy"]==pronunciation_choice::POLICY;
        if q.get("pronunciationChoicePolicy").is_some()&&(!select_pronunciation||config["pronunciationChoicePolicy"]!=pronunciation_choice::POLICY||
            q["reviewTransition"]==true||!phones.is_empty()||!notes.is_empty()){
            return Err("E_SCOPE: acquired automatic literal Voice pronunciation unavailable".into())
        }
        let pronunciation_witness=q["pronunciationReadbackPolicy"]==PRONUNCIATION_READBACK;
        if q.get("pronunciationReadbackPolicy").is_some()&&(!pronunciation_witness||!select_pronunciation){
            return Err("E_SCOPE: exact literal readback requires actual acquired pronunciation selection".into());
        }
        let verify_pronunciation=|receipt:&Value,pronunciation:&Value,segments:&[Value],b:&mut Budget<'_>|->Result<()>{
            let used=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
            let memory=(b.limits.memory_bytes/2).min(self.available_memory()?/2);
            let resources=pronunciation_choice::CompositionResources{memory,work:remaining,cancel:&cancel,peak:std::cell::Cell::new(0)};
            // Recompute the same signed lattice under actual live resource
            // authority rather than trusting source digests supplied by PCM.
            let _reservation=if receipt["method"]=="observed-grapheme-composition"{Some(self.reserve_external(memory)?)}else{None};
            let result=pronunciation_choice::verify_with_memory(receipt,pronunciation,text,locale,&config["phoneInventory"],capacity,segments,&config["observedPronunciationMemory"],Some(&resources),&|n|{
                b.check()?;let next=used.get().checked_add(n).ok_or("E_LIMIT: selected Voice pronunciation work")?;
                if next>remaining{return Err("E_RESOURCE_EXHAUSTED: selected Voice pronunciation verification".into())}used.set(next);Ok(())
            });b.charge(used.get(),0)?;result
        };
        let mut duration=0usize;
        for note in notes{
            let _hz=note["frequency_hz"].as_f64().filter(|v|v.is_finite()&&*v>=1.&&*v<=rate as f64/2.).ok_or("E_RANGE: pitched note")?;
            let n=usize::try_from(note["samples"].as_u64().filter(|n|*n>0).ok_or("E_RANGE: pitched duration")?)?;
            duration=duration.checked_add(n).filter(|v|*v<=samples).ok_or("E_CAPACITY: phrase note timeline")?;
        }
        if planning{
            let contextual=if let Some(row)=q.get("planningPrior"){
                if config["lexicalContinuationPolicy"]!=lexical::POLICY||!manifest.exports.contains_key("plan/voice-contextual")||
                    !phones.is_empty()||!notes.is_empty()||q["reviewTransition"]==true{
                    return Err("E_SCOPE: exact acquired contextual Voice preflight unavailable".into())
                }
                Some(lexical::planning(row,text,positive("contextCapacity")?)?)
            }else{None};
            let mut input=json!({"instruction":text,"revision":self.source.revision(),"seed":seed,"phones":phones,"notes":notes});
            if select_pronunciation{input["voicePronunciationChoice"]=json!(pronunciation_choice::POLICY);input["voicePronunciationLanguage"]=json!(locale);}
            if let Some(value)=delivery{input["voiceDelivery"]=value.clone();}
            if let Some(route)=learned_route{input["audioSpecialistRoute"]=route.clone();}
            if let Some((prior,_))=&contextual{input["voicePriorText"]=json!(prior);}
            let operation=if contextual.is_some(){"plan/voice-contextual"}else{"plan/voice"};
            let reply=self.invoke_metered(&json!({"operation":operation,"seed":seed,"inputs":input}),b,cancel.clone())?;
            if reply["revision"]!=self.source.revision()||reply["namespace"]!=self.source.namespace(){
                return Err("E_STALE: Voice plan revision".into())
            }
            let plan=&reply["result"];
            if let Some((prior,_))=&contextual{if plan["voicePriorText"]!=*prior{return Err("E_INTEGRITY: acquired contextual Voice planner changed literal prior".into())}}
            if let Some(value)=delivery{if plan["voiceDelivery"]!=*value{return Err("E_INTEGRITY: actual planned Voice delivery control".into())}}
            if let Some(route)=learned_route{if plan["audioSpecialistSelection"]!=*route{return Err("E_INTEGRITY: acquired Voice planner did not retain the selected route".into())}}
            let clock=&plan["timeline"];
            let end=clock["end"].as_u64().filter(|n|*n>0&&*n<=samples as u64).ok_or("E_CAPACITY: acquired Voice plan clock")?;
            let units=clock["segments"].as_array().filter(|v|!v.is_empty()&&v.len()<=capacity).ok_or("E_CAPACITY: acquired Voice plan inventory")?;
            let mut cursor=0;
            for segment in units{
                let next=segment["end"].as_u64().filter(|n|*n>cursor&&*n<=end).ok_or("E_INTEGRITY: acquired Voice plan timing")?;
                if segment["start"]!=cursor||!segment["phone"].as_u64().is_some_and(|id|languages.get(&id).is_some_and(|language|locale.is_empty()||*language==locale)){
                    return Err("E_INTEGRITY: acquired Voice plan coverage".into())
                }
                cursor=next;
            }
            if cursor!=end{return Err("E_INCOMPLETE: acquired Voice plan coverage".into())}
            if select_pronunciation{verify_pronunciation(&plan["pronunciationChoice"],&plan["pronunciation"],units,b)?;}
            let mut output=json!({"revision":self.source.revision(),"sampleRate":rate,"frames":end,
                "phoneCount":units.len(),"planOnly":true,"speechQualityVerified":false});
            if select_pronunciation{output["pronunciationChoice"]=plan["pronunciationChoice"].clone();}
            if pronunciation_witness{output["pronunciationReadback"]=pronunciation_readback(text,&plan["pronunciationChoice"],units,b)?;}
            if selected_vocal_planning{
                if plan.get("audioSpecialistSelection").is_some()&&!plan["audioSpecialistSelection"].is_null(){
                    return Err("E_INTEGRITY: selected vocal planning invoked a different specialist route".into())
                }
                // The selected source's exact acoustic envelope is used
                // only by the ordinary production controller, after audio
                // decoding. This receipt asserts only the identical full
                // acquired phonology and timing frontend.
                output["selectedVocalPlanning"]=json!({"policy":"asterion.voice-selected-vocal-full-planning/1",
                    "fullGraphExecuted":true,"acousticEnvelopeApplied":false,"claimsIdentity":false});
            }
            if let Some(route)=learned_route{output["audioSpecialistSelection"]=route.clone();}
            if let Some(value)=delivery{
            output["voiceDelivery"]=value.clone();
            if config["balancedDeliveryClockPolicy"]==delivery_control::BALANCED_CLOCK_POLICY{
                output["balancedDeliveryClockPolicy"]=json!(delivery_control::BALANCED_CLOCK_POLICY);
            }
            if config["acousticStressPolicy"]==delivery_control::ACOUSTIC_STRESS_POLICY&&phones.is_empty()&&notes.is_empty()&&value["emphasis"].as_f64().is_some_and(|v|v>0.){
                output["acousticStressPolicy"]=json!(delivery_control::ACOUSTIC_STRESS_POLICY);
            }
        }
            if let Some((_,receipt))=contextual{output["contextualPlanning"]=receipt;}
            b.output(&output)?;return Ok(output)
        }
        let tail_enabled=config["causalTailProjection"]==causal_moments::TAIL_POLICY&&(condition.is_none()||knowledge_continuity||knowledge_articulation)&&q["reviewTransition"]!=true;
        let causal=if config["causalContinuityPolicy"]==continuity::POLICY&&(condition.is_none()||knowledge_continuity)&&q["reviewTransition"]!=true{
            continuity::State::open(q,self.source.revision(),u32::try_from(rate)?,tail_enabled)?
        }else{None};
        let features=causal.as_ref().and_then(continuity::State::features);
        let mut input=json!({"instruction":text,"revision":self.source.revision(),"seed":seed,"phones":phones,"notes":notes,
            "visualKnowledge":q["knowledge"]});
        if let Some(selection)=&owned{
            input["visualKnowledge"]=json!([]);
            input["voiceIdentity"]=selection.handle.clone();
            input["voiceOwnedArticulation"]=json!(true);
        }
        if realize_pitch{input["voicePitchRealizationPolicy"]=json!(pitch_realization::POLICY);}
        if realize_score_pitch{input["voiceScorePitchRealizationPolicy"]=json!(pitch_realization::SCORE_POLICY);}
        if realize_spectrum{input["voiceSpectralRealizationPolicy"]=json!(spectral_realization::POLICY);}
        if spectral_residual{input["voiceSpectralResidualPolicy"]=json!(spectral_realization::RESIDUAL_POLICY);}
        if select_pronunciation{input["voicePronunciationChoice"]=json!(pronunciation_choice::POLICY);input["voicePronunciationLanguage"]=json!(locale);}
        if let Some(value)=delivery{input["voiceDelivery"]=value.clone();}
        let actual_score=if let Some(source)=q.get("originalSingingSource"){
            if config["scoreConditioningPolicy"]!=score_condition::POLICY||q["reviewTransition"]==true{return Err("E_SCOPE: exact acquired score performance route unavailable".into())}
            let score=score_condition::run_score(source,text,phones,notes,&languages,rate,capacity,samples)?;
            input["voiceSourceScore"]=score.clone();Some(score)
        }else{None};
        let dialogue_context=if let Some(row)=q.get("dialogueContext"){
            if config["lexicalContinuationPolicy"]!=lexical::POLICY||causal.is_none()||q["reviewTransition"]==true||
                q.get("lexicalContinuation").is_some()||!phones.is_empty()||!notes.is_empty(){
                return Err("E_SCOPE: acquired dialogue context on independent speaker continuity".into())
            }
            let (prior,receipt)=lexical::dialogue(row,text,positive("contextCapacity")?,&q["continuity"])?;
            input["voicePriorText"]=json!(prior);Some((prior,receipt))
        }else{None};
        if q.get("actorPerformanceContext").is_some()&&(dialogue_context.is_none()||config["prosodyPitchProjection"]!=prosody::RELATIVE_PITCH_POLICY||
            config["performanceReadbackPolicy"]!=PERFORMANCE_POLICY||condition.is_some()){
            return Err("E_SCOPE: acquired generic actor periodic performance unavailable".into())
        }
        let prior_text=if let Some(row)=q.get("lexicalContinuation"){
            if config["lexicalContinuationPolicy"]!=lexical::POLICY||causal.is_none()||q["reviewTransition"]==true{return Err("E_SCOPE: acquired prior-only lexical Voice continuation unavailable".into())}
            let prior=operative::field(row,"previousText")?;
            let context_capacity=positive("contextCapacity")?;
            if row["policy"]==lexical::HISTORY_POLICY&&prior.len()>context_capacity{return Err("E_CAPACITY: exact retained Voice history exceeded its acquired context".into())}
            if row["policy"]==lexical::HISTORY_POLICY&&q["continuity"].get("previous").is_some()&&
                q["continuity"]["previous"]["body"]["lexicalHistory"]["capacity"]!=context_capacity{
                return Err("E_INTEGRITY: retained lexical history capacity changed".into())
            }
            let instruction=lexical::instruction(prior,text,actual_score.as_ref().unwrap_or(&Value::Null),context_capacity)?;
            input["voicePriorText"]=json!(instruction);Some(instruction)
        }else{None};
        if let Some(features)=&features{input["voiceContinuity"]=features.clone();}
        let intra_available=config["intraPhraseCausalPolicy"]==intra::POLICY&&(condition.is_none()||knowledge_articulation)&&q["reviewTransition"]!=true;
        if let Some(rows)=refinement{
            if !intra_available||rows["policy"]!=intra::POLICY||rows["rows"].as_array().is_none_or(|v|v.len()!=capacity)||tail_enabled!=(rows["tailPolicy"]==causal_moments::TAIL_POLICY){return Err("E_SCOPE: actual native causal Voice refinement rows".into())}
            input["voiceCausalRows"]=rows["rows"].clone();
        }
        if let Some(route)=learned_route{input["audioSpecialistRoute"]=route.clone();}
        let response=self.invoke_metered(&json!({"operation":"produce/voice","seed":seed,"inputs":input}),b,cancel.clone())?;
        if response["revision"]!=self.source.revision()||response["namespace"]!=self.source.namespace(){return Err("E_STALE: Voice source".into())}
        self.check_output_retention(&response["dependencies"],"export",&cancel)?;
        let result=&response["result"];
        let payload=&result["objects"][1]["payload"];
        if let Some(value)=delivery{if payload["voiceDelivery"]!=*value{return Err("E_INTEGRITY: actual native Voice delivery control".into())}}
        if let Some(score)=&actual_score{if payload["voiceSourceScore"]!=*score{return Err("E_INTEGRITY: acquired controller omitted score conditioning".into())}}
        if let Some(prior)=&prior_text{if payload["voicePriorText"]!=*prior{return Err("E_INTEGRITY: acquired controller omitted exact lexical continuity".into())}}
        if let Some((prior,_))=&dialogue_context{if payload["voicePriorText"]!=*prior{return Err("E_INTEGRITY: acquired controller omitted exact dialogue context".into())}}

        if let Some(route)=learned_route{if payload["audioSpecialistSelection"]!=*route{return Err("E_INTEGRITY: acquired Voice producer did not retain the selected route".into())}}
        if intra_available&&payload["causalVoiceRows"]!=refinement.map(|v|v["rows"].clone()).unwrap_or(Value::Null){return Err("E_INTEGRITY: acquired Voice controller omitted actual per-phone continuity".into());}
        if causal.is_some()&&payload["causalVoiceContinuity"]!=features.clone().unwrap_or(Value::Null){
            return Err("E_INTEGRITY: acquired Voice continuity port did not retain actual input".into());
        }
        let conditioning=condition.map(|pin|condition_proof::receipt(pin,&q["knowledge"],&payload["knowledge"])).transpose()?;
        let timeline=&payload["timeline"];
        let end=usize::try_from(timeline["end"].as_u64().ok_or("E_INCOMPLETE: phrase clock")?)?;
        let segments=timeline["segments"].as_array().filter(|v|!v.is_empty()&&v.len()<=capacity).ok_or("E_SHAPE: phrase timeline")?;
        if end==0||end>samples||(!notes.is_empty()&&end!=duration)||payload["instruction"]!=text||
            !phones.is_empty()&&segments.len()!=phones.len()||result["objects"][0]["payload"]["sampleRate"]!=rate{
            return Err("E_INTEGRITY: completed vocal phrase changed instruction, duration or clock".into())
        }
        let language=if phones.is_empty(){operative::field(&payload["pronunciation"],"language")?}else{locale};
        if !locale.is_empty()&&locale!=language{return Err("E_INCONCLUSIVE: acquired pronunciation returned a different language".into())}
        let mut cursor=0;
        for (i,segment) in segments.iter().enumerate(){
            b.charge(64,0)?;
            let id=segment["phone"].as_u64().ok_or("E_TYPE: timed phone")?;
            let next=usize::try_from(segment["end"].as_u64().ok_or("E_SHAPE: segment end")?)?;
            if segment["start"]!=cursor||next<=cursor||next>end||languages.get(&id).copied()!=Some(language)||
                !phones.is_empty()&&phones[i]!=id||!notes.is_empty()&&notes[i]["samples"]!=next-cursor{
                return Err("E_INTEGRITY: rendered segment language, timing or phone correction".into())
            }
            cursor=next;
        }
        if cursor!=end{return Err("E_INCOMPLETE: uncovered vocal frames".into())}
        if select_pronunciation{verify_pronunciation(&payload["pronunciationChoice"],&payload["pronunciation"],segments,b)?;}
        let artifact=&result["artifacts"][0];
        let raw=artifact["bytes"].get("nativeBytes").unwrap_or(&artifact["bytes"]).as_array().filter(|v|artifact["mime"]=="audio/wav"&&v.len()>=44)
            .ok_or("E_TYPE: actual exported vocal WAV required")?;
        let held=(raw.len()as u64).checked_mul(64).and_then(|n|n.checked_add(65536))
            .filter(|n|*n<=b.limits.memory_bytes/2).ok_or("E_RESOURCE_EXHAUSTED: voiced phrase readback")?;
        let _held=self.reserve_external(held)?;
        b.charge(raw.len()as u64*24,0)?;
        let wave=raw.iter().map(|v|v.as_u64().filter(|n|*n<=255).map(|v|v as u8).ok_or("E_TYPE: phrase byte")).collect::<std::result::Result<Vec<_>,_>>()?;
        if artifact["sha256"]!=format!("{:x}",Sha256::digest(&wave)){return Err("E_INTEGRITY: changed phrase WAV".into())}
        let mut reader=hound::WavReader::new(std::io::Cursor::new(wave))?;
        let spec=reader.spec();let channels=spec.channels as usize;
        if spec.sample_format!=hound::SampleFormat::Int||!matches!(spec.bits_per_sample,16|24|32)||
            spec.sample_rate as usize!=rate||!(1..=8).contains(&channels)||reader.duration()as usize!=end{
            return Err("E_INTEGRITY: exported vocal PCM and timed phrase differ".into())
        }
        let mut pcm=Vec::new();let mut power=vec![0.;segments.len()];let mut k=0;
        let mut saturated=0usize;
        let review=q["reviewTransition"]==true;
        let measured=config["performanceReadbackPolicy"]==PERFORMANCE_POLICY&&!review;
        if review&&payload["notes"]!=q["notes"]{return Err("E_INTEGRITY: changed Voice notes".into())}
        for (i,item) in reader.samples::<i32>().enumerate(){
            if i%1024==0{b.check()?;}
            let sample=item?;
            let code=pcm24(sample,spec.bits_per_sample)?;
            if (review||measured)&&(i64::from(sample).abs()>=(1i64<<(spec.bits_per_sample-1))-1||code.abs()>=8388607){saturated+=1;}
            if i/channels>=end{return Err("E_SHAPE: extra phrase data".into())}
            if segments[k]["end"]==i/channels{k+=1;}
            power[k]+=(code as f64/8388608.).powi(2);pcm.push(code);
        }
        if pcm.len()!=end*channels{return Err("E_INCOMPLETE: vocal waveform truncated".into())}
        if realize_pitch{pitch_realization::verify(&payload["pitchRealization"],end,channels)?;}
        if realize_score_pitch{pitch_realization::verify_score(&payload["pitchRealization"],end,channels)?;}
        if realize_spectrum{spectral_realization::verify(&payload["spectralRealization"],end,channels)?;
            if spectral_residual&&payload["spectralRealization"]["residualPolicy"]!=spectral_realization::RESIDUAL_POLICY{return Err("E_INTEGRITY: actual own-wave residual receipt missing".into())}
        }
        let rms=power.into_iter().zip(segments).map(|(x,s)|{
            let frames=s["end"].as_u64().unwrap_or(0)-s["start"].as_u64().unwrap_or(0);
            libm::sqrt(x/(frames as f64*channels as f64))
        }).collect::<Vec<_>>();
        let pitches=observe_notes(&pcm,rate,channels,segments,notes,b)?;
        let dynamics=if let Some(source)=q.get("originalSingingSource").filter(|v|v["plan"]["scoreDynamicsReadbackPolicy"]==score_dynamics::POLICY){
            let score=actual_score.as_ref().ok_or("E_SCOPE: score dynamics require actual acquired conditioning")?;
            let spent=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
            let proof=score_dynamics::evaluate(score,source,segments,&rms,&pitches,&artifact["sha256"],&|w|{
                b.check()?;let next=spent.get().checked_add(w).ok_or("E_LIMIT: score dynamics readback work")?;
                if next>remaining/4{return Err("E_RESOURCE_EXHAUSTED: score dynamics readback".into())}spent.set(next);Ok(())
            });
            b.charge(spent.get(),0)?;
            match proof{Ok(v)=>Some(v),Err(e) if e.to_string().contains("E_RESOURCE_EXHAUSTED")=>None,Err(e)=>return Err(e)}
        }else{None};
        let pitch_policy=config["prosodyPitchProjection"].as_str().unwrap_or("");
        let pitch_contour=prosody::pitch_policy(pitch_policy);
        let spectral=config["prosodySpectralProjection"]==prosody::SPECTRAL_POLICY;
        let fit=if measured{
            let limit=b.limits.work;
            let reserve=(end as u64).saturating_mul((if tail_enabled{112}else{80})+channels as u64*8).saturating_add(16384);
            let observed=if pitch_contour&&reserve>=limit.saturating_sub(b.work){Ok(None)}else{
                if pitch_contour{b.limits.work=limit-reserve;}
                performance_fit(&payload["performance"],&pcm,channels,segments,saturated,config["prosodyProjection"]=="asterion.voice-prosody-hierarchy/1",pitch_policy,spectral,rate,q.get("actorPerformanceContext").is_some(),b)
            };
            b.limits.work=limit;
            match observed{
                Ok(v)=>v,
                // Additional expressive readback is not a new output gate.
                // If its actual metered operation cannot be completed, leave
                // this take acoustically unqualified instead of rejecting it.
                Err(error) if pitch_contour&&(error.to_string().contains("E_RESOURCE_EXHAUSTED")||error.to_string().contains("E_BUDGET"))=>None,
                Err(error)=>return Err(error),
            }
        }else{None};
        let articulation_fit=if measured&&(condition.is_none()||knowledge_articulation){
            match self.articulation_fit(config,&pcm,channels,rate,end,segments,&artifact["sha256"],b,cancel.clone()){
                Ok(v)=>v,
                Err(error) if ["E_RESOURCE_EXHAUSTED","E_BUDGET","E_CAPACITY","E_INCONCLUSIVE"].iter().any(|e|error.to_string().contains(e))=>None,
                Err(error)=>return Err(error),
            }
        }else{None};
        let join_fit=if let Some(state)=&causal{state.join_fit(&pcm,channels,operative::field(artifact,"sha256")?,b)?}else{None};
        let mut output=json!({"revision":self.source.revision(),"sampleRate":rate,"channels":channels,
            "noteObservations":pitches,
            "language":language,"explicitCorrection":!phones.is_empty(),"timeline":timeline,"segmentRms":rms,
            "wavSha256":artifact["sha256"],"pcm24":pcm,"intelligibility":"unverified","canonicalIdentity":null});
        if select_pronunciation{output["pronunciationChoice"]=payload["pronunciationChoice"].clone();}
        if pronunciation_witness{output["pronunciationReadback"]=pronunciation_readback(text,&payload["pronunciationChoice"],segments,b)?;}
        if let Some(selection)=&owned{
            output["ownedVocalArticulation"]=owned_articulation::readback(selection,payload,&response["dependencies"],&artifact["sha256"],rate,end)?;
        }
        if realize_pitch{output["pitchRealization"]=payload["pitchRealization"].clone();}
        if realize_score_pitch{output["scorePitchRealization"]=payload["pitchRealization"].clone();}
        if realize_spectrum{output["spectralRealization"]=payload["spectralRealization"].clone();}
        if let Some(route)=learned_route{output["audioSpecialistSelection"]=route.clone();}
        if let Some(value)=delivery{
            output["voiceDelivery"]=value.clone();
            if config["balancedDeliveryClockPolicy"]==delivery_control::BALANCED_CLOCK_POLICY{
                output["balancedDeliveryClockPolicy"]=json!(delivery_control::BALANCED_CLOCK_POLICY);
            }
            if config["acousticStressPolicy"]==delivery_control::ACOUSTIC_STRESS_POLICY&&phones.is_empty()&&notes.is_empty()&&value["emphasis"].as_f64().is_some_and(|v|v>0.){
                output["acousticStressPolicy"]=json!(delivery_control::ACOUSTIC_STRESS_POLICY);
            }
        }
        if let Some(receipt)=conditioning{output["vocalConditionReadback"]=receipt;}
        if knowledge_continuity&&causal.is_some(){output["knowledgeContinuityPolicy"]=json!(KNOWLEDGE_CONTINUITY);}
        if knowledge_articulation{output["knowledgeArticulationPolicy"]=json!(KNOWLEDGE_ARTICULATION);}
        if review{output["saturated"]=json!(saturated);}
        if let Some(fit)=fit{output["performanceFit"]=fit;}
        if let Some(fit)=join_fit{output["phraseJoinFit"]=fit;}
        if let Some(proof)=dynamics{output["scoreDynamicsFit"]=proof;}
        if let Some(observation)=articulation_fit{output["articulationFit"]=observation;}
        if tail_enabled{output["causalTailProjection"]=json!(causal_moments::TAIL_POLICY);}
        if intra_available{
            output["intraPhraseCausalPolicy"]=json!(intra::POLICY);output["intraPhraseCausalCapacity"]=json!(capacity);
            if let Some(rows)=refinement{output["intraPhraseConditioningDigest"]=json!(operative::digest("voice-intra-phrase-rows",&rows["rows"])?) }
        }
        if let Some((_,receipt))=dialogue_context{output["dialogueContext"]=receipt;}
        if let Some(prior)=prior_text{
            let history=q["lexicalContinuation"]["policy"]==lexical::HISTORY_POLICY;
            output["lexicalContinuation"]=json!({"policy":if history{lexical::HISTORY_POLICY}else{lexical::POLICY},
                "currentTextDigest":operative::digest("voice-lexical-text",&json!(text))?,
                "previousTextDigest":operative::digest(if history{"voice-lexical-history"}else{"voice-lexical-text"},&q["lexicalContinuation"]["previousText"])?,
                "instructionDigest":operative::digest("voice-lexical-instruction",&json!(prior))?,"instructionBytes":prior.len(),"usesFutureTarget":false,"claimsIdentity":false});
            if history{
                let context_capacity=positive("contextCapacity")?;
                let next=lexical::retain_history(operative::field(&q["lexicalContinuation"],"previousText")?,text,context_capacity)?;
                output["lexicalContinuation"]["historyCapacity"]=json!(context_capacity);
                output["lexicalContinuation"]["nextHistoryDigest"]=json!(operative::digest("voice-lexical-history",&json!(next))?);
                output["lexicalContinuation"]["nextHistoryBytes"]=json!(next.len());
            }
        }
        if let Some(score)=actual_score{output["scoreConditioningPolicy"]=json!(score_condition::POLICY);output["scoreConditioningDigest"]=json!(operative::digest("voice-source-score",&score)?);}
        if let Some(state)=causal{
            output["continuityPolicy"]=json!(continuity::POLICY);
            if let Some(receipt)=state.condition_receipt()?{output["continuityConditioning"]=receipt;}
        }
        Ok(output)
    }
}

// Observe a fixed central window independently of the intended frequency.
// Abstain on short segments, silence, irregular periods and exhausted work.
// A correct pitch cannot certify the lyric or the singer.
fn observe_notes(pcm:&[i32],rate:usize,channels:usize,segments:&[Value],notes:&[Value],b:&mut Budget<'_>)->Result<Vec<Value>>{
    let mut report=Vec::new();
    if notes.is_empty(){return Ok(report)}
    let start_work=b.work;
    let allowance=b.limits.work.saturating_sub(start_work)/4;
    for (segment,note) in segments.iter().zip(notes){
        b.charge(96,0)?;
        let target=note["frequency_hz"].as_f64().ok_or("E_TYPE: requested note")?;
        let start=usize::try_from(segment["start"].as_u64().ok_or("E_TYPE: initial frame")?)?;
        let end=usize::try_from(segment["end"].as_u64().ok_or("E_TYPE: final frame")?)?;
        let n=(end-start).min(rate.saturating_mul(60)/1000);
        let offset=start+(end-start-n)/2;
        let mut row=json!({"targetHz":target,"start":offset,"frames":n,"observedHz":null,"errorCents":null});
        let needed=64u64.saturating_mul(n as u64).saturating_add((rate as u64/65).saturating_mul(4*n as u64+12));
        if !(8000..=48000).contains(&rate)||!(65.0..=1200.0).contains(&target){
            row["state"]=json!("outside-search-range");
        }else if n/2<=rate/65{
            row["state"]=json!("too-short");
        }else if b.work.saturating_sub(start_work).saturating_add(needed)>allowance{
            row["state"]=json!("insufficient-work");
        }else{
            b.charge(n as u64*(4*channels as u64+6),0)?;
            let window=&pcm[offset*channels..(offset+n)*channels];
            let mut energy=[0f64;8];
            for frame in window.chunks_exact(channels){
                for (i,sample) in frame.iter().enumerate(){energy[i]+=(*sample as f64).powi(2);}
            }
            let ch=(0..channels).max_by(|a,z|energy[*a].total_cmp(&energy[*z])).ok_or("E_TYPE: Voice channel")?;
            let samples=window.chunks_exact(channels).map(|frame|frame[ch]as f64/8388608.).collect::<Vec<_>>();
            row["channel"]=json!(ch);
            if let Some(hz)=crate::native_independent_metrics::vocal_period(&samples,rate as u64,b)?{
                row["state"]=json!("periodic");row["observedHz"]=json!(hz);
                row["errorCents"]=json!(1200.*libm::log2(hz/target));
            }else{row["state"]=json!("no-clear-period");}
        }
        report.push(row);
    }
    Ok(report)
}

#[cfg(test)]
mod performance_fit_tests{
    use super::*;
    #[test]
    fn literal_readback_binds_actual_native_phone_roster_without_identity_claim()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let text="明日は雨です。";let proof=json!({"transcriptDigest":operative::digest("voice-selected-pronunciation-transcript",&json!(text))?,"pronunciationDigest":"b".repeat(64)});
        let segments=vec![json!({"phone":12}),json!({"phone":37}),json!({"phone":9})];
        let receipt=pronunciation_readback(text,&proof,&segments,&mut b)?;
        assert_eq!(receipt["transcriptDigest"],"03e5e622b947c8a85d756eb331ab2fa7f213b18fe1a08db191d5d7f91fbe6992");
        assert_eq!(receipt["phoneSequenceDigest"],"3ad03c0e241bf5e73c2c6931e01bd4dab5af442c9f87ddc53e75a543cfdfa6fd");
        assert_eq!(receipt["claimsIdentity"],false);assert_eq!(receipt["claimsIntelligibility"],false);
        let changed=pronunciation_readback("明日は雪です。",&proof,&segments,&mut b)?;assert_ne!(changed["rawLiteralSha256"],receipt["rawLiteralSha256"]);
        let mut reordered=segments.clone();reordered.swap(0,1);assert_ne!(pronunciation_readback(text,&proof,&reordered,&mut b)?["phoneSequenceDigest"],receipt["phoneSequenceDigest"]);
        assert!(pronunciation_readback(text,&proof,&[json!({"phone":0})],&mut b).is_err());Ok(())
    }
    #[test]
    fn acquired_acoustic_columns_survive_wider_specialists_and_compare_real_pcm()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits::default(),&cancel);
        let n=96;
        let ideal=(0..n).map(|i|if i%2==0{2097152}else{-2097152}).collect::<Vec<i32>>();
        let distant=ideal.iter().map(|x|x/2).collect::<Vec<_>>();
        let (features,_)=observed_acoustics(&ideal,1,0,n,&mut b)?;
        let mut row=vec![99.;16]; // unrelated latent specialist coordinates
        for(i,k)in [0,1,3,4,6].into_iter().enumerate(){row[k]=features[i];}
        let performance=json!({"acoustic":{"shape":[1,1,16],"values":row}});
        let segments=vec![json!({"start":0,"end":n,"phone":7})];
        let good=performance_fit(&performance,&ideal,1,&segments,0,false,"",false,48000,false,&mut b)?.unwrap();
        let bad=performance_fit(&performance,&distant,1,&segments,0,false,"",false,48000,false,&mut b)?.unwrap();
        assert_eq!(good["error"],0.);assert!(bad["error"].as_f64().unwrap()>0.);
        let take=|fit:Value,hash:&str|json!({"performanceFit":fit,"wavSha256":hash,"timeline":{"segments":segments},"language":"test","channels":1,"sampleRate":48000,"noteObservations":[]});
        let a=take(bad,"a");let mut z=take(good,"z");
        assert!(comparable_retake(&a,&z));
        // Selected K01 ordinary correction is admissible only with
        // matching learned acoustic-observer evidence and exact envelope.
        let mut conditioned=a.clone();let mut corrected=z.clone();
        for v in [&mut conditioned,&mut corrected]{
            v["knowledgeArticulationPolicy"]=json!(KNOWLEDGE_ARTICULATION);
            v["vocalConditionReadback"]=json!({"source":"exact-character"});
        }
        assert!(!comparable_retake(&conditioned,&corrected));
        let observed=|edit,nll|json!({"policy":articulation::POLICY,"targetDigest":"target","observer":"actual",
            "validAcousticFrames":4,"targetPhones":[7],"phoneEditDistance":edit,"ctcNll":nll});
        conditioned["articulationFit"]=observed(1,2.);
        corrected["articulationFit"]=observed(0,1.);
        assert!(comparable_retake(&conditioned,&corrected));
        corrected["vocalConditionReadback"]["source"]=json!("changed");
        assert!(!comparable_retake(&conditioned,&corrected));
        corrected["vocalConditionReadback"]["source"]=json!("exact-character");
        corrected["articulationFit"]=observed(2,1.);
        assert!(!comparable_retake(&conditioned,&corrected));
        z["performanceFit"]["saturated"]=json!(1);
        assert!(!comparable_retake(&a,&z));
        z["performanceFit"]["saturated"]=json!(0);z["timeline"]["segments"][0]["phone"]=json!(8);
        assert!(!comparable_retake(&a,&z));
        Ok(())
    }
}
