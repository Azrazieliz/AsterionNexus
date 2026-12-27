//! Native causal state for actual streamed E05 outputs. No raw history crosses
//! the normal host boundary: each delivered PCM window updates bounded,
//! progressively coarsened measured cells. The host can replay exact retained
//! bytes after interruption. Digests bind the stream/clock, not creative authority.
use super::*;
use crate::owned_sound_corpus::{CausalHistory,SoundHistoryCell as Cell,macro_realization as realization,macro_reprise as reprise,rhythmic_clock as rhythm};
use sha2::{Sha256,Digest as _};

pub(super) const POLICY:&str="asterion.causal-sound-history/1";
#[path="sound_section_relation.rs"]mod section_relation;
const DOMAIN:&str="native-causal-sound-history";
// Host journals transport exact moment bits, not decimal JSON floats.
// Android/JS/V8 number formatting must never perturb a resumed native sum
// or its digest by one ULP.
fn bits(v:f64)->String{format!("{:016x}",v.to_bits())}
fn number(v:&Value)->Result<f64>{
    let s=v.as_str().filter(|s|s.len()==16&&s.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')))
        .ok_or("E_TYPE: exact causal history moment bits")?;
    let value=f64::from_bits(u64::from_str_radix(s,16)?);
    if !value.is_finite(){return Err("E_NUMERIC: causal Sound history moment".into());}Ok(value)
}
fn cell(c:&Cell)->Value{json!([c.frames,c.samples,bits(c.power),c.derivative_pairs,bits(c.derivative_power),bits(c.stereo_side),bits(c.stereo_joint),c.stereo_known,
    bits(c.first_energy),bits(c.last_energy),bits(c.lowest_energy),bits(c.highest_energy)])}
fn read_cell(v:&Value,channels:usize)->Result<Cell>{
    if v.as_array().is_none_or(|a|a.len()!=12){return Err("E_TYPE: causal Sound history cell".into());}
    let u=|i:usize|v[i].as_u64().ok_or("E_TYPE: causal history sample count");
    let f=|i:usize|->Result<f64>{let n=number(&v[i])?;if n<0.{return Err("E_NUMERIC: negative causal moment".into());}Ok(n)};
    let c=Cell{frames:u(0)?,samples:u(1)?,power:f(2)?,derivative_pairs:u(3)?,derivative_power:f(4)?,stereo_side:f(5)?,stereo_joint:f(6)?,
        stereo_known:v[7].as_bool().ok_or("E_TYPE: causal history channel state")?,first_energy:f(8)?,last_energy:f(9)?,lowest_energy:f(10)?,highest_energy:f(11)?};
    if c.samples!=c.frames.checked_mul(channels as u64).ok_or("E_LIMIT: causal history sample count")?||
        c.derivative_pairs>c.samples||c.power>c.samples as f64+1e-6||c.derivative_power>4.*c.samples as f64+1e-6||
        c.stereo_side>4.*c.frames as f64+1e-6||c.stereo_joint>2.*c.frames as f64+1e-6||
        [c.first_energy,c.last_energy,c.lowest_energy,c.highest_energy].iter().any(|e|*e>1.+1e-6)||
        c.lowest_energy>c.highest_energy||c.stereo_known!=(channels==2&&c.frames>0) {
        return Err("E_EVIDENCE: inconsistent causal Sound history moments".into());
    }
    Ok(c)
}
fn stream(q:&Value)->Result<(&str,u64)>{
    let s=&q["stream"];
    if s["policy"]!=controls::POLICY{return Err("E_SCOPE: causal Sound stream policy".into());}
    let root=operative::field(s,"root")?;
    let _=super::super::canvas::bytes(root,32)?;
    let position=s["position"].as_u64().ok_or("E_CLOCK: causal Sound stream position")?;
    Ok((root,position))
}
pub(super) fn capacity(layout:&Layout)->usize{layout.score/3}
pub(super) fn supported(session:&NativeSession,layout:&Layout)->bool{
    layout.channels==2&&capacity(layout)>=28&&session.source.reader.manifest().manifest.exports.contains_key(&format!("owned/{}/causal-history-score-context",layout.label))
}
fn validate_macro(row:&Value,position:u64,rate:u64)->Result<Value>{
    use crate::owned_sound_corpus::future_plan as plan;
    let start=row["plannedAt"].as_u64().ok_or("E_CLOCK: macro plan origin")?;
    let end=row["expiresAt"].as_u64().ok_or("E_CLOCK: macro plan horizon")?;
    let label=row["category"].as_str().filter(|s|s.len()==1&&plan::LABELS.contains(&s.as_bytes()[0])).ok_or("E_TYPE: macro plan category")?;
    if row["policy"]!=plan::MACRO_POLICY||start>position||end<=position||end-start!=plan::macro_frames(rate)?{
        return Err("E_CLOCK: macro plan must bind an actual observed stream interval".into());
    }
    for key in ["contextDigest","prefixDigest","historyStateDigest"]{let _=super::super::canvas::bytes(operative::field(row,key)?,32)?;}
    let support=row["relativeCategorySupport"].as_f64().filter(|v|v.is_finite()&&*v>0.&&*v<=1.).ok_or("E_NUMERIC: macro category support")?;
    if row["usesFutureTarget"]!=false{return Err("E_EVIDENCE: macro plan must remain causal".into())}
    let mut result=json!({"policy":plan::MACRO_POLICY,"plannedAt":start,"expiresAt":end,"category":label,
        "contextDigest":row["contextDigest"],"prefixDigest":row["prefixDigest"],"historyStateDigest":row["historyStateDigest"],
        "relativeCategorySupport":support,"usesFutureTarget":false,"independentQualityAccepted":false});
    if let Some(reference)=row.get("reprise"){result["reprise"]=reference.clone();}
    if let Some(draw)=row.get("transitionDraw"){result["transitionDraw"]=draw.clone();}
    if let Some(companion)=row.get("ensembleMacroCompanion"){
        super::ensemble_goal::macro_offset(companion,start,end-start)?;result["ensembleMacroCompanion"]=companion.clone();
    }
    if let Some(artist)=row.get("artistMacro"){
        result["artistMacro"]=artist.clone();
    }
    if let Some(language)=row.get("acousticPrior"){crate::owned_sound_corpus::macro_language::verify(language,rate,start)?;result["acousticPrior"]=language.clone();}
    Ok(result)
}
fn verify_artist_macro(plan:&Value,q:&Value)->Result<()>{
    let Some(artist)=plan.get("artistMacro")else{return Ok(())};
    use crate::knowledge_audio::macro_grammar as grammar;
    let knowledge=&q["knowledge"];
    let (prior,strength,fields)=if artist["policy"]==grammar::TRANSITION_POLICY{
        let previous=artist["previousActualCategory"].as_str().filter(|s|s.len()==1&&matches!(s.as_bytes()[0],b'a'..=b'i')).ok_or("E_TYPE: previous actual Sound transition")?;
        let (prior,strength)=grammar::conditioned_prior(knowledge,previous.as_bytes()[0]as char)?.ok_or("E_SCOPE: retained Artist conditional transition")?;
        (prior,strength,6)
    }else{
        if artist["policy"]!=grammar::POLICY{return Err("E_SCOPE: exact Artist macro policy".into())}
        let (prior,strength)=grammar::prior(knowledge)?.ok_or("E_SCOPE: retained Artist macro relation")?;
        (prior,strength,5)
    };
    let label=plan["category"].as_str().and_then(|s|s.as_bytes().first()).copied().filter(|c|(b'a'..=b'i').contains(c)).ok_or("E_TYPE: retained Artist macro category")?;
    if artist.as_object().is_none_or(|v|v.len()!=fields)||
        artist["knowledgeDigest"]!=operative::digest("sound-accent-knowledge",knowledge)?||
        artist["selectedLogPrior"].as_f64().is_none_or(|v|(v-strength*prior[(label-b'a')as usize]).abs()>1e-12)||
        artist["nativeProbabilityUnadjusted"]!=true||artist["rawAudioReused"]!=false{
        return Err("E_INTEGRITY: exact selected Artist macro relative prior".into())
    }
    Ok(())
}
fn verify_transition_draw(plan:&Value,q:&Value,root:&str,enabled:bool)->Result<()>{
    if enabled!=plan.get("transitionDraw").is_some(){return Err("E_SCOPE: retained original Sound transition draw changed".into())}
    if !enabled{if plan.get("ensembleMacroCompanion").is_some(){return Err("E_SCOPE: original ensemble macro requires original learned transition draw".into())}return Ok(())}
    use crate::knowledge_audio::macro_grammar as grammar;
    let prior=if let Some(artist)=plan.get("artistMacro"){
        if artist["policy"]==grammar::TRANSITION_POLICY{
            let previous=operative::field(artist,"previousActualCategory")?.chars().next().ok_or("E_TYPE: previous Sound category")?;
            grammar::conditioned_prior(&q["knowledge"],previous)?
        }else{grammar::prior(&q["knowledge"])?}
    }else{
        if grammar::prior(&q["knowledge"])?.is_some(){return Err("E_INTEGRITY: missing selected Artist transition prior".into())}
        None
    };
    let reference=plan.get("reprise").map(|r|->Result<char>{operative::field(r,"actualCategory")?.chars().next().ok_or_else(||"E_TYPE: reprise actual category".into())}).transpose()?;
    let origin=plan["plannedAt"].as_u64().ok_or("E_CLOCK: original transition origin")?;
    let span=plan["expiresAt"].as_u64().and_then(|v|v.checked_sub(origin)).ok_or("E_CLOCK: original transition span")?;
    let ensemble=plan.get("ensembleMacroCompanion").map(|v|super::ensemble_goal::macro_offset(v,origin,span)).transpose()?;
    super::transition_draw::verify_with_ensemble(plan,root,origin,prior,reference,ensemble)
}
#[derive(Clone)]
pub(super) struct State{
    history:CausalHistory,
    root:String,
    revision:String,
    digest:String,
    macro_plan:Option<Value>,
    feedback:bool,reprise:bool,draw:bool,progress:Option<realization::Progress>,outcome:Option<Value>,
    rate:u64,section:Option<section_relation::Section>,rhythm:Option<rhythm::Tracker>,
}
impl State{
    pub(super) fn open(q:&Value,layout:&Layout,revision:&str,b:&mut Budget<'_>)->Result<Option<Self>>{
        if q.get("stream").is_none(){return Ok(None);}
        let(root,position)=stream(q)?;
        let feedback=q["macroRealizationPolicy"]==realization::POLICY;
        let reprise=q["macroReprisePolicy"]==reprise::POLICY;
        if q.get("macroRealizationPolicy").is_some()&&!feedback{return Err("E_SCOPE: macro realization policy".into());}
        if q.get("macroReprisePolicy").is_some()&&(!feedback||!reprise){return Err("E_SCOPE: actual macro reprise policy".into());}
        let draw=q["transitionDrawPolicy"]==super::transition_draw::POLICY;
        if q.get("transitionDrawPolicy").is_some()&&!draw{return Err("E_SCOPE: exact original Sound transition draw policy".into())}
        let emergent=q["emergentRhythmPolicy"]==rhythm::EMERGENT_POLICY;
        if q.get("emergentRhythmPolicy").is_some()&&(!emergent||q.get("rhythmicClock").is_some()){
            return Err("E_SCOPE: emergent Sound rhythm and explicit clock are distinct".into())
        }
        let mut history=CausalHistory::new(layout.rate as u64,layout.channels,capacity(layout))?;
        let Some(raw)=q.get("history")else{
            // Older host clients remain functional. Only a genuinely new
            // stream can start a complete history; never invent past frames.
            if position!=0{return Ok(None);}
            let section=section_relation::Section::open(q,None,0,layout.channels)?;
            return Ok(Some(Self{history,root:root.into(),revision:revision.into(),digest:String::new(),macro_plan:None,feedback,reprise,draw,progress:None,outcome:None,rate:layout.rate as u64,section,rhythm:emergent.then(||rhythm::Tracker::new(layout.rate as usize,layout.channels)).transpose()?}));
        };
        let body=&raw["body"];
        let _=super::super::canvas::bytes(operative::field(body,"lastPcmSha256")?,32)?;
        if body["last"].as_array().is_none_or(|a|a.len()!=2){return Err("E_TYPE: causal last sample state".into());}
        if body["schema"]!=POLICY||body["root"]!=root||body["revision"]!=revision||body["position"]!=position||
            body["channels"]!=history.channels||body["cellFrames"]!=history.cell_frames||body["maximumCells"]!=history.maximum_cells||
            position==0||raw["digest"]!=operative::digest(DOMAIN,body)?{
            return Err("E_INTEGRITY: causal Sound stream history binding".into());
        }
        let cells=body["cells"].as_array().filter(|a|a.len()<=history.maximum_cells).ok_or("E_EVIDENCE: causal history extent")?;
        for c in cells{b.charge(32,0)?;let c=read_cell(c,history.channels)?;if c.frames==0||c.frames%history.cell_frames!=0{return Err("E_CLOCK: completed causal cell".into());}history.cells.push(c);}
        history.partial=read_cell(&body["partial"],history.channels)?;
        if history.partial.frames>=history.cell_frames{return Err("E_CLOCK: partial causal cell".into());}
        history.frames=history.cells.iter().try_fold(history.partial.frames,|n,c|n.checked_add(c.frames).ok_or("E_LIMIT: causal history clock"))?;
        if history.frames!=position{return Err("E_CLOCK: causal history omitted retained time".into());}
        for ch in 0..history.channels{
            let last=number(&body["last"][ch])?;
            if last.abs()>1.{return Err("E_EVIDENCE: causal last sample".into());}
            history.last[ch]=last;
        }
        let section=section_relation::Section::open(q,body.get("sectionState"),position,layout.channels)?;
        if emergent!=body.get("emergentRhythm").is_some(){return Err("E_SCOPE: retained emergent Sound rhythm changed".into())}
        let rhythm=body.get("emergentRhythm").map(|row|->Result<_>{
            b.charge(row["levels"].as_array().map_or(0,Vec::len)as u64*32,0)?;
            rhythm::Tracker::restore(row,layout.rate as usize,layout.channels,position)
        }).transpose()?;
        let macro_plan=body.get("macroPlan").map(|v|validate_macro(v,position,layout.rate as u64)).transpose()?;
        if feedback!=(body["macroRealizationPolicy"]==realization::POLICY)||reprise!=(body["macroReprisePolicy"]==reprise::POLICY)||draw!=(body["transitionDrawPolicy"]==super::transition_draw::POLICY){return Err("E_INTEGRITY: retained macro realization route changed".into())}
        if let Some(plan)=&macro_plan{
            verify_artist_macro(plan,q)?;
            verify_transition_draw(plan,q,root,draw)?;
            if let Some(reference)=plan.get("reprise"){
                if !reprise{return Err("E_SCOPE: retained Sound reprise requires its actual route".into())}
                let context=operative::field(plan,"contextDigest")?;
                reprise::verify_plan(reference,root,revision,context,plan["plannedAt"].as_u64().unwrap(),layout.rate as u64,&plan["category"],&operative::digest)?;
            }
        }
        let progress=if feedback {
            match (macro_plan.as_ref(),body.get("macroProgress")){
                (Some(plan),Some(progress))=>Some(realization::Progress::restore(progress,layout.rate as u64,layout.channels,
                    position-plan["plannedAt"].as_u64().unwrap())?),
                (None,None)=>None,
                _=>return Err("E_INTEGRITY: incomplete macro realization progress".into())
            }
        }else{None};
        let outcome=if feedback{body.get("macroRealization").map(|row|->Result<Value>{
            use crate::owned_sound_corpus::future_plan as plan;
            let start=row["plannedAt"].as_u64().ok_or("E_CLOCK: realized macro origin")?;
            let span=plan::macro_frames(layout.rate as u64)?;
            let category=|key:&str|->Result<char>{row[key].as_str().filter(|s|s.len()==1&&plan::LABELS.contains(&s.as_bytes()[0]))
                .map(|s|s.as_bytes()[0] as char).ok_or_else(||"E_TYPE: realized macro category".into())};
            let distance=plan::distance(category("predictedCategory")?,category("actualCategory")?)?;
            let _=super::super::canvas::bytes(operative::field(row,"priorPcmSha256")?,32)?;
            if row["policy"]!=realization::POLICY||row["measuredThrough"]!=position||start.checked_add(span)!=Some(position)||
                row["measuredPrefixFrames"]!=span||row["measuredDeliveredFrames"]!=span||row["axisDistance"]!=distance||
                row["replanLocally"]!=(distance>=2)||row["independentMusicalQualityAccepted"]!=false||progress.is_some(){
                return Err("E_INTEGRITY: actual macro realization receipt".into());
            }
            if let Some(link)=row.get("artistMacro"){
                use crate::knowledge_audio::macro_grammar as grammar;
                if !draw||link["policy"]!=realization::ARTIST_LINK_POLICY||link["knowledgeDigest"]!=operative::digest("sound-accent-knowledge",&q["knowledge"])?{
                    return Err("E_INTEGRITY: realized Artist exact Knowledge link".into())
                }
                let prior=if link["grammarPolicy"]==grammar::TRANSITION_POLICY{
                    let previous_text=operative::field(link,"previousActualCategory")?;
                    if previous_text.len()!=1{return Err("E_TYPE: realized preceding Artist category".into())}
                    let previous=previous_text.chars().next().ok_or("E_TYPE: realized preceding Artist category")?;
                    if link.as_object().is_none_or(|v|v.len()!=4){return Err("E_TYPE: realized conditional Artist link".into())}
                    grammar::conditioned_prior(&q["knowledge"],previous)?
                }else{
                    if link["grammarPolicy"]!=grammar::POLICY||link.as_object().is_none_or(|v|v.len()!=3){return Err("E_SCOPE: realized Artist macro link".into())}
                    grammar::prior(&q["knowledge"])?
                };
                if prior.is_none(){return Err("E_EVIDENCE: realized Artist link has no acquired prior".into())}
            }
            Ok(row.clone())
        }).transpose()?}else{None};
        if body.get("macroRealization").is_some()&&outcome.is_none(){return Err("E_INTEGRITY: actual macro realization receipt".into())}
        match (reprise,outcome.as_ref(),body.get("macroRepriseWitness")){
            (true,Some(outcome),Some(witness))=>reprise::verify_witness(witness,outcome,root,revision,operative::field(body,"lastPcmSha256")?,&operative::digest)?,
            (true,None,None)|(false,_,None)=>{},
            _=>return Err("E_INTEGRITY: incomplete actual Sound reprise witness".into()),
        }
        Ok(Some(Self{history,root:root.into(),revision:revision.into(),digest:operative::field(raw,"digest")?.into(),macro_plan,feedback,reprise,draw,progress,outcome,rate:layout.rate as u64,section,rhythm}))
    }
    pub(super) fn emergent_clock(&self,phrase:&str,capacity:usize,b:&mut Budget<'_>)->Result<Option<(String,Value)>>{
        let Some(tracker)=&self.rhythm else{return Ok(None)};
        let work=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
        let measured=tracker.condition(&|w|{
            b.check()?;let next=work.get().checked_add(w).ok_or("E_LIMIT: emergent Sound work")?;
            if next>remaining{return Err("E_RESOURCE_EXHAUSTED: actual emergent Sound rhythm".into());}work.set(next);Ok(())
        });
        b.charge(work.get(),0)?;
        let value=measured?;
        // Never sacrifice the actual authored direction to optional pulse
        // conditioning. This check is repeated during journal recovery.
        Ok(value.filter(|(token,_)|phrase.len().checked_add(token.len()+3).is_some_and(|v|v<=capacity)))
    }
    pub(super) fn section_condition(&self,goal:&str,score:usize)->Result<(String,Option<Value>)>{
        if let Some(section)=&self.section{section.condition(goal,score)}else{Ok((goal.to_owned(),None))}
    }
    pub(super) fn macro_plan(&self,context:&str,maximum_delivery:u64)->Option<Value>{
        if self.section.as_ref().is_some_and(section_relation::Section::boundary){return None}
        let row=self.macro_plan.as_ref()?;
        if row["contextDigest"]!=context||self.history.frames.checked_add(maximum_delivery)? > row["expiresAt"].as_u64()?{return None}
        Some(row.clone())
    }
    pub(super) fn position(&self)->u64{self.history.frames}
    /// The exact mono folded energy in the retained delivered cells.
    /// For stereo, (L+R)^2/4 = (L^2+R^2)/2 - (L-R)^2/4.
    /// This avoids normalizing a wide/opposed stereo work against its
    /// unrelated per-channel power.
    pub(super) fn artist_reference(&self)->Option<(f64,u64)> {
        if self.history.frames==0{return None}
        let mut power=0.;
        for cell in self.history.cells.iter().chain(std::iter::once(&self.history.partial)){
            power+=if self.history.channels==2{(0.5*cell.stereo_joint-0.25*cell.stereo_side).max(0.)}else{cell.power};
        }
        (power.is_finite()&&power>0.).then_some((power,self.history.frames))
    }
    // A materially contradicted completed macro plan cannot immediately be
    // reused as reliable long-span guidance. The next local predictor sees
    // the actual updated history, then macro planning can resume normally.
    pub(super) fn actual_transition(&self)->Option<char>{
        let row=self.outcome.as_ref()?;
        if row["measuredThrough"]!=self.history.frames{return None}
        row["actualCategory"].as_str().filter(|s|s.len()==1&&matches!(s.as_bytes()[0],b'a'..=b'i')).map(|s|s.as_bytes()[0]as char)
    }
    pub(super) fn local_replan(&self)->bool{self.feedback&&self.outcome.as_ref().is_some_and(|r|r["replanLocally"]==true)}
    pub(super) fn reprise_reference(&self,q:&Value,context:&str)->Result<Option<char>>{
        let Some(reference)=q.get("macroReprise")else{return Ok(None)};
        if !self.reprise{return Err("E_SCOPE: actual Sound reprise requires its retained policy".into())}
        reprise::verify(reference,&self.root,&self.revision,context,self.history.frames,self.rate,&operative::digest).map(Some)
    }
    /// Preserve the user's complete score. Reduce history resolution before
    /// sacrificing score tokens. The acquired byte-complete tokenizer cannot
    /// expand the conservative UTF-8 byte budget.
    pub(super) fn condition(&self,phrase:&str,layout:&Layout,b:&mut Budget<'_>)->Result<(String,Option<Value>)>{
        if self.history.frames==0{return Ok((phrase.to_owned(),None));}
        let available=layout.score.saturating_sub(phrase.len()).saturating_sub(3);
        let capacity=capacity(layout).min(available);
        if capacity<28{return Ok((phrase.to_owned(),None));}
        let work=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
        let text=self.history.descriptor(capacity,&|w|{
            b.check()?;let next=work.get().checked_add(w).ok_or("E_LIMIT: causal history condition")?;
            if next>remaining{return Err("E_RESOURCE_EXHAUSTED: causal history condition".into());}work.set(next);Ok(())
        })?;
        b.charge(work.get(),0)?;
        let Some(form)=text else{return Ok((phrase.to_owned(),None));};
        let conditioned=format!("H:{form}\n{phrase}");
        if conditioned.len()+2>layout.score{return Err("E_INVARIANT: causal history condition token budget".into());}
        Ok((conditioned,Some(json!({"policy":POLICY,"observedFrames":self.history.frames,
            "stateDigest":self.digest,"descriptorDigest":operative::digest("causal-sound-form",&json!(form))?,"usesFutureTarget":false}))))
    }
    fn append_samples(&mut self,values:impl Iterator<Item=Result<i32>>,frames:usize,b:&mut Budget<'_>)->Result<String>{
        if self.feedback&&self.macro_plan.as_ref().is_some_and(|p|self.history.frames.checked_add(frames as u64).is_none_or(|end|end>p["expiresAt"].as_u64().unwrap())){
            return Err("E_CLOCK: macro realization delivery crosses its exact planned horizon".into());
        }
        let mut iter=values;let mut digest=Sha256::new();
        let work=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
        let charge=|w|{
            b.check()?;let next=work.get().checked_add(w).ok_or("E_LIMIT: causal history append")?;
            if next>remaining{return Err("E_RESOURCE_EXHAUSTED: causal history append".into());}work.set(next);Ok(())
        };
        for _ in 0..frames{
            let mut frame=[0f64;2];let mut actual=[0i32;2];
            for (i,v) in frame.iter_mut().take(self.history.channels).enumerate(){
                let code=iter.next().ok_or("E_SHAPE: causal actual PCM extent")??;
                if !(-8388608..8388608).contains(&code){return Err("E_RANGE: signed causal PCM24".into());}
                controls::append(&mut digest,code);*v=code as f64/8388608.;actual[i]=code;
            }
            self.history.append(&frame[..self.history.channels],&charge)?;
            if let Some(tracker)=self.rhythm.as_mut(){charge(self.history.channels as u64*8)?;tracker.append(&frame[..self.history.channels])?;}
            if let Some(section)=self.section.as_mut(){charge(self.history.channels as u64*4)?;section.append(&frame[..self.history.channels])?;}
            if let Some(progress)=self.progress.as_mut(){
                charge(8*self.history.channels as u64)?;
                if !progress.future.full(){progress.future.append(&actual[..self.history.channels])?;}
                if progress.future.full(){
                    let plan=self.macro_plan.as_ref().ok_or("E_INTEGRITY: delivered macro plan")?;
                    if self.history.frames!=plan["expiresAt"].as_u64().unwrap(){return Err("E_CLOCK: complete macro realization horizon".into())}
                    self.outcome=Some(progress.outcome(plan)?);self.progress=None;
                }
            }
        }
        b.charge(work.get(),0)?;
        Ok(format!("{:x}",digest.finalize()))
    }
    fn sealed(&self,last_sha:&str)->Result<Value>{
        let h=&self.history;
        let mut body=json!({"schema":POLICY,"root":self.root,"revision":self.revision,"position":h.frames,"channels":h.channels,
            "cellFrames":h.cell_frames,"maximumCells":h.maximum_cells,"cells":h.cells.iter().map(cell).collect::<Vec<_>>(),
            "partial":cell(&h.partial),"last":h.last.map(bits),"lastPcmSha256":last_sha});
        if let Some(section)=&self.section{body["sectionState"]=section.wire();}
        if let Some(tracker)=&self.rhythm{body["emergentRhythm"]=tracker.wire();}
        if self.draw{body["transitionDrawPolicy"]=json!(super::transition_draw::POLICY);}
        if let Some(plan)=&self.macro_plan{
            if plan["expiresAt"].as_u64().is_some_and(|end|end>h.frames){body["macroPlan"]=plan.clone();}
        }
        if self.feedback{
            body["macroRealizationPolicy"]=json!(realization::POLICY);
            if let Some(progress)=&self.progress{body["macroProgress"]=progress.wire();}
            if let Some(outcome)=&self.outcome{if outcome["measuredThrough"]==h.frames{body["macroRealization"]=outcome.clone();}}
        }
        if self.reprise{
            body["macroReprisePolicy"]=json!(reprise::POLICY);
            if let Some(outcome)=&self.outcome{if outcome["measuredThrough"]==h.frames{
                let plan=self.macro_plan.as_ref().ok_or("E_INTEGRITY: actual macro plan for reprise")?;
                body["macroRepriseWitness"]=reprise::witnessed(outcome,plan,&self.root,&self.revision,last_sha,&operative::digest)?;
            }}
        }
        Ok(json!({"digest":operative::digest(DOMAIN,&body)?,"body":body}))
    }
    fn bind_macro(&mut self,raw:Option<&Value>,q:&Value,b:&mut Budget<'_>)->Result<()>{
        // A prior completed receipt is consumed by the next causal decision.
        let prior_actual=self.actual_transition();
        self.outcome=None;
        if let Some(raw)=raw{
            let plan=validate_macro(raw,self.history.frames,self.rate)?;
            verify_artist_macro(&plan,q)?;
            verify_transition_draw(&plan,q,&self.root,self.draw)?;
            let origin=plan["plannedAt"].as_u64().unwrap();
            if origin==self.history.frames{
                if plan.get("ensembleMacroCompanion")!=q.get("ensembleMacroCompanion"){
                    return Err("E_INTEGRITY: exact prior original ensemble macro witness changed".into())}
                let artist=&plan["artistMacro"];
                if artist["policy"]==crate::knowledge_audio::macro_grammar::TRANSITION_POLICY&&
                    prior_actual.map(|c|c.to_string()).as_deref()!=artist["previousActualCategory"].as_str(){
                    return Err("E_INTEGRITY: conditional Artist grammar must follow actual completed macro".into())
                }
                if let Some(reference)=plan.get("reprise"){
                    if !self.reprise{return Err("E_SCOPE: actual Sound reprise requires retained policy".into())}
                    let context=operative::field(&plan,"contextDigest")?;
                    reprise::verify_plan(reference,&self.root,&self.revision,context,origin,self.rate,&plan["category"],&operative::digest)?;
                }
                if plan["historyStateDigest"]!=self.digest{return Err("E_INTEGRITY: macro plan did not use this observed history".into())}
                if plan.get("acousticPrior").is_some()&&!self.feedback{return Err("E_SCOPE: preceding Sound language needs actual macro readback".into())}
                if self.feedback{
                    let span=crate::owned_sound_corpus::future_plan::macro_frames(self.rate)?;
                    let bytes=usize::try_from(span)?.checked_mul(3*self.history.channels).ok_or("E_LIMIT: actual prior macro PCM")?;
                    if (bytes as u64).checked_mul(3).is_none_or(|n|n>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: exact macro prior workspace".into());}
                    b.charge((bytes as u64).checked_mul(12).ok_or("E_LIMIT: macro prior work")?,0)?;
                    let raw=super::super::canvas::bytes(operative::field(q,"macroPriorPcm24Hex")?,bytes)?;
                    let sha=format!("{:x}",Sha256::digest(&raw));
                    if let Some(witness)=plan.get("acousticPrior"){
                        if witness["pcmSha256"]!=sha{return Err("E_INTEGRITY: previous Sound lexical bytes changed".into())}
                        // Production constructed the witness directly from
                        // these bytes; replay must independently reobserve it
                        // rather than accept a changed lexical plan sidecar.
                        if q["mode"]=="history-observe"{
                            let used=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
                            let actual=crate::owned_sound_corpus::macro_language::observed(&raw,self.rate,self.history.channels,origin,&|w|{
                                b.check()?;let next=used.get().checked_add(w).ok_or("E_LIMIT: restored macro language work")?;
                                if next>remaining{return Err("E_RESOURCE_EXHAUSTED: restored preceding Sound vocabulary".into());}used.set(next);Ok(())
                            })?;b.charge(used.get(),0)?;
                            if actual!=*witness{return Err("E_INTEGRITY: restored Sound macro vocabulary differs from actual PCM".into())}
                        }
                    }
                    self.progress=Some(realization::Progress::new(self.rate,self.history.channels,&raw,sha)?);
                }
            }else if self.macro_plan.as_ref()!=Some(&plan){
                return Err("E_INTEGRITY: retained macro plan changed before its actual horizon".into())
            }
            self.macro_plan=Some(plan);
        }else{self.macro_plan=None;self.progress=None;}
        Ok(())
    }
    pub(super) fn from_delivery(mut self,result:&Value,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        let delivery=&result["delivery"];
        let frames=dimension(&delivery["frames"])?;
        let extent=frames.checked_mul(self.history.channels).ok_or("E_LIMIT: causal delivered PCM")?;
        let values=result["pcm24"].as_array().and_then(|v|v.get(..extent)).ok_or("E_EVIDENCE: causal exact delivered PCM")?;
        self.bind_macro(result.get("acousticMacroPlan"),q,b)?;
        let hash=self.append_samples(values.iter().map(|v|Ok(v.as_i64().filter(|n|(-8388608..8388608).contains(n)).ok_or("E_TYPE: causal PCM24")? as i32)),frames,b)?;
        if delivery["sha256"]!=hash{return Err("E_INTEGRITY: causal history disagrees with delivered bytes".into());}
        self.sealed(&hash)
    }
    pub(super) fn replay(mut self,q:&Value,layout:&Layout,b:&mut Budget<'_>)->Result<Value>{
        let frames=dimension(&q["stream"]["remaining"])?;
        if frames>layout.frames{return Err("E_CLOCK: causal history replay window".into());}
        let bytes=frames.checked_mul(self.history.channels).and_then(|v|v.checked_mul(3)).ok_or("E_LIMIT: causal replay bytes")?;
        b.charge(bytes as u64*4,0)?;
        let raw=super::super::canvas::bytes(operative::field(q,"pcm24Hex")?,bytes)?;
        self.bind_macro(q.get("acousticMacroPlan"),q,b)?;
        let hash=self.append_samples(raw.chunks_exact(3).map(|p|{
            let code=i32::from_le_bytes([p[0],p[1],p[2],if p[2]&0x80!=0{255}else{0}]);Ok(code)
        }),frames,b)?;
        if q["sha256"]!=hash{return Err("E_INTEGRITY: causal replay byte digest".into());}
        self.sealed(&hash)
    }
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn exact_wire_preserves_moment_bits_and_rejects_bad_clock()->Result<()>{
        let mut history=CausalHistory::new(1000,2,128)?;
        for i in 0..127{let a=(i as f64/128.)*(if i%3==0{-1.}else{1.});history.append(&[a,0.2],&|_|Ok(()))?;}
        for c in history.cells.iter().chain(std::iter::once(&history.partial)){
            let wire=serde_json::to_string(&cell(c))?;
            let round=read_cell(&serde_json::from_str(&wire)?,2)?;
            assert_eq!(round.power.to_bits(),c.power.to_bits());assert_eq!(round.derivative_power.to_bits(),c.derivative_power.to_bits());
        }
        let mut wrong=cell(&history.partial);
        wrong[0]=json!(100000);
        assert!(read_cell(&wrong,2).is_err());
        Ok(())
    }
}
