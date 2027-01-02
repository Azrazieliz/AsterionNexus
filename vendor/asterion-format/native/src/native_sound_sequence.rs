//! Restartable acoustic windows from the actually admitted E05 architecture.
//! Every dimension comes from its signed profile and is checked against the
//! exported learned graphs; a caller cannot substitute weights or a decoder.
use super::*;
#[path="native_sound_controls.rs"]pub(super) mod controls;
#[path="native_sound_pulse.rs"]mod pulse;
#[path="native_sound_history.rs"]mod history;
#[path="audio_specialist_plan.rs"]pub(crate) mod specialists;
#[path="sound_acoustic_goal.rs"]mod acoustic_goal;
#[path="sound_goal_draw.rs"]mod goal_draw;
#[path="sound_form_memory.rs"]mod form_memory;
#[path="sound_ensemble_goal.rs"]mod ensemble_goal;
#[path="sound_role_context.rs"]pub(crate) mod role_context;
#[path="sound_goal_return.rs"]mod goal_return;
#[path="sound_goal_reconsider.rs"]mod goal_reconsider;
#[path="sound_phrase_lookahead.rs"]mod phrase_lookahead;
#[path="sound_transition_draw.rs"]mod transition_draw;
#[path="sound_harmonic_join.rs"]mod harmonic_join;
#[path="sound_harmonic_continuity.rs"]mod harmonic_continuity;
#[path="sound_headroom_bridge.rs"]mod headroom_bridge;
#[path="sound_timbre_retake.rs"]mod timbre_retake;
use sha2::{Sha256,Digest as _};

struct Layout{
    label:String,frames:usize,prefix:usize,rate:u32,channels:usize,
    latent_channels:usize,latent_frames:usize,context:usize,width:usize,score:usize,form:usize,
}
fn dimension(v:&Value)->Result<usize>{
    Ok(usize::try_from(v.as_u64().filter(|v|*v>0).ok_or("E_SHAPE: positive admitted Sound dimension")?)?)
}
// The conditioned context includes slots for other learned inputs. Only the
// signed text encoder's own input determines how much of a brief it can hold.
// With byte-pair merges, a byte count is a safe floor, not a hard text limit.
fn brief_room(program:&Value,context:usize)->Result<(usize,bool)> {
    let contract=&program["context_encode"];
    if contract["input"]!="text"||contract["textOnly"]!=true||program["encode_only"]==true {
        return Err("E_INCOMPATIBLE: Sound text encoder contract".into())
    }
    let input=operative::field(contract,"token_input")?;
    let shape=&program["encoder"]["inputs"][input]["shape"];
    let tokens=dimension(&shape[1])?;
    if *shape!=json!([1,tokens])||tokens<3||tokens>context {
        return Err("E_SHAPE: Sound brief token capacity".into())
    }
    let merged=program["tokenizer"]["merges"].as_array().is_some_and(|pairs|!pairs.is_empty());
    Ok((tokens-2,merged)) // BOS and EOS
}
struct TextOnly;
impl crate::owned_inference::ParameterSource for TextOnly{
    fn load(&self,_:&str,_:&Value,_:&mut crate::owned_inference::Budget,_:&AtomicBool)->Result<crate::owned_inference::Tensor>{
        Err("E_PERMISSION: token projection cannot read learned parameters".into())
    }
}
struct Encoded{input:Value,targets:Vec<usize>}
fn evidence(logits:&Value,targets:&[usize],capacity:usize,skip:usize,b:&mut Budget<'_>)->Result<f64>{
    let classes=dimension(&logits["shape"][2])?;
    if skip>=targets.len()||targets.iter().any(|id|*id>=classes){return Err("E_SHAPE: acquired Sound token outside decoder vocabulary".into())}
    let extent=capacity.checked_mul(classes).ok_or("E_LIMIT: Sound logits extent")?;
    let v=logits["values"].as_array().filter(|v|logits["shape"]==json!([1,capacity,classes])&&v.len()==extent)
        .ok_or("E_SHAPE: arranged sequence")?;
    let mut loss=0.;
    for (i,&id) in targets.iter().enumerate().skip(skip){
        if i>=capacity{return Err("E_CAPACITY: complete arrangement cannot be measured in this head".into())}
        b.charge((classes as u64).checked_mul(24).ok_or("E_LIMIT: Sound logit work")?,0)?;
        let row=&v[i*classes..(i+1)*classes];let mut max=f64::NEG_INFINITY;
        for x in row{max=max.max(x.as_f64().filter(|n|n.is_finite()).ok_or("E_NUMERIC: arrangement")?)}
        let mut norm=0.;for x in row{norm+=libm::exp(x.as_f64().ok_or("E_NUMERIC: arrangement")?-max);}
        loss+=libm::log(norm)+max-row[id].as_f64().ok_or("E_NUMERIC: arrangement")?;
    }
    if !loss.is_finite(){return Err("E_NUMERIC: arrangement likelihood".into())}
    Ok(loss/(targets.len()-skip)as f64)
}
fn normalized_pcm(wave:Value,channels:usize,frames:usize,samples:usize,b:&mut Budget<'_>)->Result<Vec<Vec<f64>>>{
    let values=wave["values"].as_array().filter(|v|v.len()==samples&&wave["shape"]==json!([1,channels,frames])).ok_or("E_SHAPE: acquired Sound decoder")?;
    let mut pcm=vec![vec![0f64;frames];channels];let mut peak=1f64;
    for (i,x) in values.iter().enumerate(){b.charge(4,0)?;
        let v=x.as_f64().filter(|v|v.is_finite()).ok_or("E_NUMERIC: Sound output")?;
        pcm[i/frames][i%frames]=v;peak=peak.max(v.abs());
    }
    for row in &mut pcm{for x in row{*x/=peak;}}
    Ok(pcm)
}
fn context(mut brief:Value,layout:&Layout)->Result<Value>{
    let count=dimension(&brief["context"]["shape"][1])?;
    if count>layout.context||brief["context"]["shape"]!=json!([1,count,layout.width])||
        brief["mask"]["shape"]!=json!([1,1,1,count]){
        return Err("E_SHAPE: Sound context differs from admitted producer".into())
    }
    for (key,n,shape) in [("context",layout.width,json!([1,layout.context,layout.width])),
        ("mask",1,json!([1,1,1,layout.context]))]{
        let before=count.checked_mul(n).ok_or("E_LIMIT: Sound context extent")?;
        let after=layout.context.checked_mul(n).ok_or("E_LIMIT: Sound context extent")?;
        let v=brief[key]["values"].as_array_mut().filter(|v|v.len()==before).ok_or("E_SHAPE: Sound prompt")?;
        v.resize(after,json!(0));brief[key]["shape"]=shape;
    }
    Ok(json!({"native":brief["context"],"native_mask":brief["mask"]}))
}
impl NativeSession{
    fn sound_sequence_owned_program(&self,op:&str,acquired:bool,b:&mut Budget<'_>)->Result<Value>{
        let id=self.source.reader.manifest().manifest.exports.get(op).ok_or("E_INCOMPLETE: signed Sound head")?.object.to_string();
        let mechanism=self.source.record("mechanisms",&id,b)?.ok_or("E_INCOMPLETE: Sound mechanism")?;
        if acquired&&mechanism["payload"]["acquisitionState"]!="trained_candidate"{
            return Err("E_UNAVAILABLE: acquired Sound graph required".into())
        }
        let program=operative::field(&mechanism["payload"],"program")?;
        Ok(self.source.record("objects",program,b)?.ok_or("E_INCOMPLETE: Sound graph")?["payload"].clone())
    }
    fn sound_sequence_program(&self,op:&str,b:&mut Budget<'_>)->Result<Value>{
        self.sound_sequence_owned_program(op,true,b)
    }
    fn sound_sequence_tokens(&self,layout:&Layout,text:&str,capacity:usize,complete:bool,b:&mut Budget<'_>)->Result<Encoded>{
        if text.trim().is_empty(){return Err("E_TYPE: complete nonempty Sound phrase required".into())}
        let mut program=self.sound_sequence_owned_program(&format!("owned/{}/score-tokens",layout.label),false,b)?;
        if program["encode_only"]!=true||program["context_encode"]["textOnly"]!=true||program["context_encode"]["input"]!="text"{
            return Err("E_INCOMPATIBLE: actual signed Sound tokenizer projection required".into())
        }
        // A causal prefix omits EOS; allocate its one extra target position
        // only for deterministic tokenization, never for a learned graph.
        let encoding_capacity=capacity.checked_add(usize::from(!complete)).ok_or("E_LIMIT: Sound token projection")?;
        program["token_capacity"]=json!(encoding_capacity);
        let pad=usize::try_from(program["tokenizer"]["pad"].as_u64().ok_or("E_MODEL: admitted tokenizer pad identity")?)?;
        let eos=usize::try_from(program["tokenizer"]["eos"].as_u64().ok_or("E_MODEL: admitted tokenizer EOS identity")?)?;
        let held=crate::native_program::value_bytes(&program,b.limits.memory_bytes,0)?.checked_add(text.len()as u64)
            .and_then(|v|v.checked_mul(4)).and_then(|v|v.checked_add(65536)).ok_or("E_LIMIT: Sound tokenizer metadata")?;
        let available=b.limits.memory_bytes.checked_sub(held).ok_or("E_RESOURCE_EXHAUSTED: Sound token projection scratch")?;
        let mut numeric=crate::owned_inference::Budget::new(available,b.limits.work.saturating_sub(b.work));
        let encoded=crate::owned_decode::encode(&program,&json!({"text":text}),&TextOnly,&mut numeric,b.cancellation());
        b.record_observed(numeric.work,0,false)?;
        let encoded=encoded?;let used=dimension(&encoded["tokenCount"])?;
        let values=encoded["tokens"]["values"].as_array().filter(|v|v.len()==encoding_capacity&&used<=v.len()&&used>=2)
            .ok_or("E_SHAPE: actual signed Sound tokenization")?;
        let mut ids=Vec::new();ids.try_reserve_exact(used)?;
        for value in &values[..used]{ids.push(usize::try_from(value.as_u64().ok_or("E_TYPE: acquired Sound token identity")?)?);}
        if ids.last()!=Some(&eos){return Err("E_INTEGRITY: Sound tokenizer omitted its actual EOS".into())}
        let targets=ids[1..].to_vec();
        if !complete{ids.pop();}
        if ids.len()>capacity{return Err("E_CAPACITY: complete phrase exceeds admitted Sound lexical head".into())}
        ids.resize(capacity,pad);
        Ok(Encoded{input:json!({"shape":[1,capacity],"dtype":"int32","values":ids}),targets})
    }
    /// Conditional lexical loss on the complete independently proposed
    /// abstract section. Never score a target supplied by a source song.
    fn original_phrase_loss(&self,layout:&Layout,ctx:&Value,prefix:&str,phrase:&str,b:&mut Budget<'_>,
        call:&mut dyn FnMut(&str,Value,&mut Budget<'_>)->Result<Value>)->Result<f64>{
        let full=self.sound_sequence_tokens(layout,&phrase_lookahead::join(prefix,phrase),layout.form,false,b)?;
        let skip=if prefix.is_empty(){0}else{let prior=self.sound_sequence_tokens(layout,prefix,layout.form,false,b)?;
            let n=prior.targets.len().saturating_sub(1);if full.targets.get(..n)!=Some(&prior.targets[..n]){return Err("E_CAPACITY: exact original phrase tokenizer prefix".into())}n};
        let end=full.targets.len().checked_sub(1).filter(|n|*n>skip).ok_or("E_CAPACITY: complete original phrase suffix")?;
        let mut input=ctx.clone();input["tokens"]=full.input;
        let output=call("long-form",input,b)?;
        evidence(&output["outputs"]["logits"],&full.targets[..end],layout.form,skip,b)
    }
    fn original_phrase_branch(&self,layout:&Layout,ctx:&Value,prefix:&str,options:&[&str],companion:Option<&ensemble_goal::Companion<'_>>,b:&mut Budget<'_>,
        call:&mut dyn FnMut(&str,Value,&mut Budget<'_>)->Result<Value>)->Result<usize>{
        let encoded=self.sound_sequence_tokens(layout,prefix,layout.form,false,b)?;
        let row=encoded.targets.len().checked_sub(1).ok_or("E_MODEL: original next phrase prefix")?;
        let mut inputs=ctx.clone();inputs["tokens"]=encoded.input;
        let output=call("long-form",inputs,b)?;let logits=&output["outputs"]["logits"];let classes=dimension(&logits["shape"][2])?;
        let start=row.checked_mul(classes).ok_or("E_LIMIT: original phrase logits")?;let end=start.checked_add(classes).ok_or("E_LIMIT: original phrase logits")?;
        let values=logits["values"].as_array().and_then(|v|v.get(start..end)).filter(|_|logits["shape"]==json!([1,layout.form,classes])).ok_or("E_SHAPE: acquired next phrase logits")?;
        let mut alternatives=Vec::new();let mut unique=std::collections::BTreeSet::new();
        for (i,option) in options.iter().enumerate(){
            let first=option.chars().next().ok_or("E_MODEL: abstract next phrase option")?;
            let next=self.sound_sequence_tokens(layout,&format!("{prefix}{first}"),layout.form,false,b)?;
            if next.targets.len()!=encoded.targets.len()+1||next.targets[..row]!=encoded.targets[..row]{return Err("E_CAPACITY: exact next phrase token branch".into())}
            let id=next.targets[row];if !unique.insert(id){return Err("E_MODEL: next phrase branches share token".into())}
            alternatives.push((i,values.get(id).and_then(Value::as_f64).filter(|v|v.is_finite()).ok_or("E_NUMERIC: original next branch score")?));
        }
        if let Some(companion)=companion{alternatives=companion.adjust(options,&alternatives)?.0;}
        Ok(alternatives.iter().max_by(|a,z|a.1.total_cmp(&z.1).then(z.0.cmp(&a.0))).ok_or("E_MODEL: acquired next phrase possibilities")?.0)
    }
    fn sound_sequence_layout(&self,b:&mut Budget<'_>)->Result<Layout>{
        let manifest=&self.source.reader.manifest().manifest;
        let id=manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: signed E05 profile")?.object.to_string();
        let profile=self.source.record("objects",&id,b)?.ok_or("E_INCOMPLETE: E05 profile")?;
        let mut heads=manifest.exports.keys().filter_map(|s|s.strip_prefix("owned/")?.strip_suffix("/flow-continuation"));
        let label=heads.next().ok_or("E_INCOMPLETE: Sound continuation head")?.to_owned();
        if heads.next().is_some(){return Err("E_AMBIGUOUS: multiple admitted Sound continuation families".into())}
        let descriptor=&profile["payload"]["data"]["soundSequence"];
        let legacy;
        let d=if descriptor.is_null(){
            // Legacy editions encoded one specific stereo curriculum. Keep
            // that compatibility only after verifying all its actual graphs.
            if label!="nexus.sound.stereo.v1"{return Err("E_INCOMPLETE: signed Sound continuation dimensions required".into())}
            legacy=json!({"schema":"asterion.sound-sequence/1","frames":2048,"prefix":512,"rate":16000,
                "channels":2,"latentChannels":2,"latentFrames":256,"context":100,"width":profile["payload"]["data"]["ownedArchitecture"]["context_width"],
                "score":128,"form":96});&legacy
        }else{descriptor};
        if d["schema"]!="asterion.sound-sequence/1"{return Err("E_INCOMPATIBLE: Sound continuation protocol".into())}
        let layout=Layout{label,frames:dimension(&d["frames"])?,prefix:dimension(&d["prefix"])?,
            rate:u32::try_from(dimension(&d["rate"])?)?,channels:dimension(&d["channels"])?,
            latent_channels:dimension(&d["latentChannels"])?,latent_frames:dimension(&d["latentFrames"])?,
            context:dimension(&d["context"])?,width:dimension(&d["width"])?,score:dimension(&d["score"])?,form:dimension(&d["form"])?};
        if layout.prefix<2||layout.prefix>layout.frames/2||layout.frames-layout.prefix<4||layout.score<3||layout.form<3{
            return Err("E_SHAPE: continuation needs complete retained and generated intervals".into())
        }
        let latent=json!([1,layout.latent_channels,layout.latent_frames]);
        for(key,port,expected)in [
            ("source-audio-context","media",json!([1,layout.channels,layout.frames])),("decode","latent",latent.clone()),
            ("structure","tokens",json!([1,layout.score])),("long-form","tokens",json!([1,layout.form])),
            ("score-context","tokens",json!([1,layout.score]))]{
            let graph=self.sound_sequence_program(&format!("owned/{}/{key}",layout.label),b)?;
            if graph["inputs"][port]["shape"]!=expected{return Err("E_INTEGRITY: Sound sequence dimensions differ from signed graph".into())}
            if matches!(key,"structure"|"long-form"|"score-context")&&
                (graph["inputs"]["native"]["shape"]!=json!([1,layout.context,layout.width])||
                 graph["inputs"]["native_mask"]["shape"]!=json!([1,1,1,layout.context])){
                return Err("E_INTEGRITY: Sound sequence conditioning dimensions differ".into())
            }
        }
        let flow_context=layout.context.checked_add(layout.score).ok_or("E_LIMIT: Sound conditioned slots")?;
        for key in ["flow","flow-continuation"]{
            let graph=self.sound_sequence_program(&format!("owned/{}/{key}",layout.label),b)?;
            let inputs=&graph["field"]["inputs"];
            if inputs["state"]["shape"]!=latent||inputs["native"]["shape"]!=json!([1,flow_context,layout.width])||
                inputs["native_mask"]["shape"]!=json!([1,1,1,flow_context])||
                key=="flow-continuation"&&inputs["source"]["shape"]!=latent{
                return Err("E_INTEGRITY: Sound flow continuation dimensions differ".into())
            }
        }
        let codec=self.sound_sequence_owned_program(&format!("owned/{}/wav",layout.label),false,b)?;
        if codec["sampleRate"]!=layout.rate as u64||codec["layout"]!="NCT"||codec["sampleDomain"]!="signed-unit"||
            profile["payload"]["data"]["ownedArchitecture"]["sample_rate"]!=layout.rate as u64{
            return Err("E_INTEGRITY: retained Sound clock differs from signed architecture or codec".into())
        }
        Ok(layout)
    }
    fn sound_specialist_plan(&self,layout:&Layout,b:&mut Budget<'_>)->Result<Option<Value>>{
        let mut heads=BTreeMap::new();
        for key in ["context","structure","long-form","score-context","source-audio-context","flow","flow-continuation","decode",
            "acoustic-form-likelihood","acoustic-form-hierarchy-likelihood","causal-history-score-context","acoustic-transition-forecast","acoustic-macro-forecast","rhythmic-clock-score-context","acoustic-macro-language-forecast","harmonic-goal-score-context","timbre-goal-score-context","whole-form-context"]{
            let op=format!("owned/{}/{key}",layout.label);
            if !self.source.reader.manifest().manifest.exports.contains_key(&op){continue}
            let graph=self.sound_sequence_program(&op,b)?;
            let multiplier=if graph["field"].is_object(){graph["integration"]["steps"].as_u64().unwrap_or(1).saturating_mul(2)}else{1};
            if !specialists::declared(specialists::graph(&graph))?.is_empty(){heads.insert(key.to_owned(),(graph,multiplier));}
        }
        let working=self.available_memory()?.min(b.limits.memory_bytes);
        specialists::select(self.source.revision(),&heads,working,b)
    }
    fn routed_sound_inputs(&self,layout:&Layout,key:&str,mut inputs:Value,route:&Value,b:&mut Budget<'_>)->Result<(Value,bool)>{
        if route.is_null(){return Ok((inputs,false))}
        let program=self.sound_sequence_program(&format!("owned/{}/{key}",layout.label),b)?;
        let Some(active)=specialists::for_head(route,self.source.revision(),key,specialists::graph(&program))? else{return Ok((inputs,false))};
        if program["encoder"].is_object()||program["forward"].is_object(){inputs["controls"]=json!({"activeSpecialists":active});}
        else{inputs=json!({"tensors":inputs,"controls":{"activeSpecialists":active}});}
        Ok((inputs,true))
    }
    /// Score actual rendered PCM using the same ordered acoustic-form
    /// representation used during source acquisition. This does not claim
    /// that text describes a score or that the output is artistically good.
    fn acoustic_form_context(&self,q:&Value,layout:&Layout,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let prompt=operative::field(q,"instruction")?;
        let (inputs,routed)=self.routed_sound_inputs(layout,"context",json!({"text":prompt}),&q["specialistRoute"],b)?;
        let native_context=self.invoke_metered(&json!({"operation":format!("owned/{}/context",layout.label),"inputs":inputs}),b,cancel.clone())?;
        if routed{specialists::receipt(&q["specialistRoute"],"context",&native_context["result"]["specialistRouting"])?;}
        if native_context["revision"]!=self.source.revision()||native_context["namespace"]!=self.source.namespace(){return Err("E_STALE: acoustic form context".into());}
        self.check_output_retention(&native_context["dependencies"],"export",&cancel)?;
        context(native_context["result"].clone(),layout)
    }
    fn acoustically_score_form(&self,mut ctx:Value,layout:&Layout,pcm:&[i32],hierarchical:bool,route:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<f64>{
        use crate::owned_inference::Tensor;
        if layout.channels!=2||pcm.is_empty()||pcm.len()%2!=0{return Err("E_SHAPE: stereo acoustic form readback".into());}
        let n=pcm.len()/2;
        let scratch=(pcm.len() as u64).checked_mul(8).ok_or("E_LIMIT: acoustic form PCM scratch")?;
        let _held=self.reserve_external(scratch)?;
        if scratch>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: acoustic form PCM scratch".into());}
        b.charge(pcm.len() as u64*4,0)?;
        let mut planar=Vec::with_capacity(pcm.len());
        for ch in 0..2{
            for sample in pcm.iter().skip(ch).step_by(2){
                planar.push(*sample as f32/8388608.);
            }
        }
        let raw=Tensor::new(vec![1,2,n],planar)?;
        let valid=Tensor::new(vec![1,2,n],vec![1.;pcm.len()])?;
        // These are actual candidate samples, not source acquisition records.
        // The helper measures local structure only and reads no stored music.
        let source=json!({"clock":{"sampleRate":layout.rate},"window":{"start":[0,0],"sourceShape":[1,2,n],"validExtent":[2,n]}});
        let capacity=layout.form.checked_add(1).ok_or("E_LIMIT: Sound form readback extent")?;
        let (form,_)=if hierarchical{crate::owned_sound_corpus::observed_form_hierarchy(&raw,&valid,&source,capacity,b)?}
            else{crate::owned_sound_corpus::observed_form(&raw,&valid,&source,capacity,b)?};
        let encoded=self.sound_sequence_tokens(layout,&form,layout.form,false,b)?;
        ctx["tokens"]=encoded.input;
        let head=if hierarchical{"acoustic-form-hierarchy-likelihood"}else{"acoustic-form-likelihood"};
        let (inputs,routed)=self.routed_sound_inputs(layout,head,ctx,route,b)?;
        let result=self.invoke_metered(&json!({"operation":format!("owned/{}/{head}",layout.label),"inputs":inputs}),b,cancel.clone())?;
        if routed{specialists::receipt(route,head,&result["result"]["specialistRouting"])?;}
        if result["revision"]!=self.source.revision()||result["namespace"]!=self.source.namespace(){return Err("E_STALE: acoustic form readback".into());}
        self.check_output_retention(&result["dependencies"],"export",&cancel)?;
        evidence(&result["result"]["outputs"]["logits"],&encoded.targets,layout.form,0,b)
    }
    pub(super) fn sound_sequence(&self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let m=&self.source.reader.manifest().manifest;
        if !self.compute||self.output_only||self.source.reader.authority()!=AuthorityState::Authorized||
            q["expected"]!=self.source.revision()||!m.dependencies.is_empty()||m.profile!=Some(Profile::Executable(5)){
            return Err("E_PERMISSION: current signed E05 required".into())
        }
        let layout=self.sound_sequence_layout(b)?;
        match q["mode"].as_str(){
            Some("history-observe")=>{
                if q["acousticMacroPlan"].get("acousticPrior").is_some()&&!m.exports.contains_key(&format!("owned/{}/acoustic-macro-language-forecast",layout.label)){return Err("E_SCOPE: acquired Sound macro language unavailable".into());}
                if !history::supported(self,&layout){return Err("E_UNSUPPORTED: causal Sound history head".into());}
                if q.get("transitionDrawPolicy").is_some()&&!m.exports.contains_key(&format!("owned/{}/acoustic-macro-forecast",layout.label)){
                    return Err("E_SCOPE: acquired original Sound transition head unavailable".into())
                }
                if q.get("emergentRhythmPolicy").is_some()&&!m.exports.contains_key(&format!("owned/{}/rhythmic-clock-score-context",layout.label)){
                    return Err("E_SCOPE: acquired emergent Sound clock unavailable".into())
                }
                let state=history::State::open(q,&layout,self.source.revision(),b)?.ok_or("E_INCOMPLETE: causal replay must start at actual stream origin")?;
                let section_receipt=if q.get("sectionClock").is_some(){
                    let room=if let Some(clock)=q.get("rhythmicClock"){
                        let token=crate::owned_sound_corpus::rhythmic_clock::layer_request(clock,layout.rate as u64,state.position())?.0.token();
                        layout.score.saturating_sub(token.len()+1)
                    }else if let Some((token,_))=state.emergent_clock(operative::field(q,"score")?,layout.score,b)?{
                        layout.score.saturating_sub(token.len()+1)
                    }else{layout.score};
                    state.section_condition(operative::field(q,"score")?,room)?.1
                }else{None};
                let mut result=json!({"revision":self.source.revision(),"history":state.replay(q,&layout,b)?});
                if let Some(receipt)=section_receipt{result["sectionRelationConditioning"]=receipt;}
                b.output(&result)?;return Ok(result)
            },
            Some("pulse")=>return pulse::render(self,q,&layout,b,cancel),
            Some("form-search")=>return controls::search(self,q,&layout,b,cancel),
            Some("section")=>return controls::choose(self,q,&layout,b,cancel),
            Some("grid")=>return controls::grid(q,&layout,operative::field(q,"expected")?,b),
            _=>{}
        }
        if q.get("pulse").is_some(){return Err("E_TYPE: bar memory requires a matched Sound operation".into())}
        self.sound_window(q,&layout,None,b,cancel)
    }
    fn sound_window(&self,q:&Value,layout:&Layout,guide:Option<&pulse::Reference>,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let Layout{frames,prefix,rate,channels,latent_channels,latent_frames,..}=*layout;
        let samples=frames.checked_mul(channels).ok_or("E_LIMIT: Sound sample extent")?;
        let latent=latent_channels.checked_mul(latent_frames).ok_or("E_LIMIT: Sound latent extent")?;
        let slots=layout.context.checked_add(layout.score).and_then(|n|n.checked_mul(layout.width)).ok_or("E_LIMIT: Sound conditioned extent")?;
        let reserve=(samples as u64).checked_mul(256).and_then(|n|n.checked_add((latent as u64).checked_mul(192)?))
            .and_then(|n|n.checked_add((slots as u64).checked_mul(192)?))
            .and_then(|n|n.checked_add((layout.form.max(layout.score)as u64).checked_mul(192)?))
            .and_then(|n|n.checked_add(1<<20)).ok_or("E_LIMIT: Sound workspace")?;
        let _held=self.reserve_external(reserve)?;
        let route=&q["specialistRoute"];
        let mut route_receipts=serde_json::Map::new();
        let mut call=|key:&str,inputs:Value,b:&mut Budget<'_>|->Result<Value>{
            let op=format!("owned/{}/{key}",layout.label);
            let (inputs,routed)=self.routed_sound_inputs(layout,key,inputs,route,b)?;
            let mut r=self.invoke_metered(&json!({"operation":op,"inputs":inputs}),b,cancel.clone())?;
            if routed{
                let actual=&r["result"]["specialistRouting"];specialists::receipt(route,key,actual)?;
                route_receipts.insert(key.into(),json!({"active":actual["active"],"activeParameterElements":actual["activeParameterElements"],
                    "omittedParameterElements":actual["omittedParameterElements"],"competenceVerified":false}));
            }
            if r["revision"]!=self.source.revision()||r["namespace"]!=self.source.namespace(){return Err("E_STALE: sound source".into())}
            self.check_output_retention(&r["dependencies"],"export",&cancel)?;Ok(r["result"].take())
        };
        if q["mode"]=="inspect"{
            let mut result=json!({"revision":self.source.revision(),"frames":frames,"prefix":prefix,"sampleRate":rate,"channels":channels,
                "scoreCapacity":layout.score,"formCapacity":layout.form,"contextCapacity":layout.context,"workspaceBytes":reserve});
            if history::supported(self,layout){
                result["causalHistoryPolicy"]=json!(history::POLICY);
                if self.source.reader.manifest().manifest.exports.contains_key(&format!("owned/{}/acoustic-macro-forecast",layout.label)){
                    result["acousticMacroForecastPolicy"]=json!(crate::owned_sound_corpus::future_plan::MACRO_POLICY);
                }
            }
            if self.source.reader.manifest().manifest.exports.contains_key(&format!("owned/{}/rhythmic-clock-score-context",layout.label)){
                result["rhythmicClockPolicy"]=json!(crate::owned_sound_corpus::rhythmic_clock::POLICY);
                if q["describeSharedRhythm"]==true{result["sharedRhythmPolicy"]=json!(crate::owned_sound_corpus::rhythmic_clock::SHARED_POLICY);}
            }
            if self.source.reader.manifest().manifest.exports.contains_key(&format!("owned/{}/acoustic-macro-language-forecast",layout.label)){
                result["acousticMacroLanguagePolicy"]=json!(crate::owned_sound_corpus::macro_language::POLICY);
            }
            if q["describeHarmonicGoals"]==true&&self.source.reader.manifest().manifest.exports.contains_key(&format!("owned/{}/harmonic-goal-score-context",layout.label)){
                result["harmonicGoalPolicy"]=json!(crate::owned_sound_corpus::harmonic_language::GOAL_POLICY);
            }
            if q["describeTimbreGoals"]==true&&self.source.reader.manifest().manifest.exports.contains_key(&format!("owned/{}/timbre-goal-score-context",layout.label)){
                result["timbreGoalPolicy"]=json!(crate::owned_sound_corpus::timbre_language::GOAL_POLICY);
            }
            if q["describeWholeForm"]==true&&self.source.reader.manifest().manifest.exports.contains_key(&format!("owned/{}/whole-form-context",layout.label)){
                result["wholeFormPolicy"]=json!(crate::owned_sound_corpus::whole_form::POLICY);
            }
            // The default inspection response participates in existing journal
            // identities. Only the prospective UI asks for these extra fields.
            if q["describePrompt"]==true {
                let program=self.sound_sequence_program(&format!("owned/{}/context",layout.label),b)?;
                let (room,merged)=brief_room(&program,layout.context)?;
                result["briefUtf8Floor"]=json!(room);
                result["briefHasMerges"]=json!(merged);
            }
            if q["chooseSpecialistRoute"]==true{
                if let Some(plan)=self.sound_specialist_plan(layout,b)?{result["specialistRoute"]=plan;}
            }
            b.output(&result)?;return Ok(result)
        }
        if q["mode"]=="evaluate-heldout-codec"{
            let observed=&q["sourceObservation"];
            if channels!=2||q["originalSha256"]!=observed["source"]["sha256"]{return Err("E_EVIDENCE: heldout Sound original binding".into());}
            let (source,valid,projection)=crate::owned_sound_corpus::heldout_codec_input(observed,rate as usize,frames,b)?;
            let encoded=call("source-audio-context",json!({"media":{"shape":[1,channels,frames],"values":source.values}}),b)?;
            let decoded=call("decode",json!({"latent":encoded["outputs"]["latent"]}),b)?;
            let reconstructed=crate::native_kernels::tensor_for(&decoded["outputs"]["media"],&Value::Null)?;
            if reconstructed.shape!=source.shape{return Err("E_SHAPE: heldout Sound reconstruction".into());}
            let(mut count,mut square,mut energy,mut absolute,mut zero_absolute,mut dot,mut output_energy)=(0u64,0f64,0f64,0f64,0f64,0f64,0f64);
            for ((&expected,&actual),&v) in source.values.iter().zip(&reconstructed.values).zip(&valid.values){
                b.check()?;b.charge(16,0)?;if v!=1.{continue;}
                if !actual.is_finite(){return Err("E_RANGE: nonfinite Sound reconstruction".into());}
                let a=expected as f64;let z=actual as f64;let d=a-z;
                count+=1;square+=d*d;energy+=a*a;absolute+=d.abs();zero_absolute+=a.abs();dot+=a*z;output_energy+=z*z;
            }
            if count==0||energy<=1e-12{return Err("E_EVIDENCE: heldout Sound window has no observed signal energy".into());}
            let correlation=if output_energy>1e-12{dot/(energy*output_energy).sqrt()}else{0.};
            let result=json!({"schema":"asterion.heldout-sound-codec-observation/1","revision":self.source.revision(),"originalSha256":q["originalSha256"],
                "sampleRate":rate,"validSamples":count,"projection":projection,"meanSquareError":square/count as f64,"zeroMeanSquareError":energy/count as f64,
                "meanAbsoluteError":absolute/count as f64,"zeroMeanAbsoluteError":zero_absolute/count as f64,"normalizedDot":correlation,
                "beatsSilence":square<energy&&absolute<zero_absolute&&correlation>0.,"generalMusicalQualityEstablished":false});
            b.output(&result)?;return Ok(result);
        }
        let prompt=operative::field(q,"instruction")?;
        let whole_clock=if let Some(row)=q.get("wholeForm"){
            if !self.source.reader.manifest().manifest.exports.contains_key(&format!("owned/{}/whole-form-context",layout.label))||
                !matches!(q["mode"].as_str(),Some("compose-acoustic-goal"|"continue"|"evaluate-original-role")){
                return Err("E_SCOPE: acquired whole Sound form clock unavailable".into())
            }
            let expected=if q["mode"]=="continue"{
                let at=q["stream"]["position"].as_u64().ok_or("E_CLOCK: whole form delivery origin")?;
                let remaining=q["stream"]["remaining"].as_u64().filter(|n|*n>0).ok_or("E_CLOCK: whole form delivery extent")?;
                if row["totalFrames"].as_u64().is_none_or(|total|at.checked_add(remaining).is_none_or(|end|end>total)){
                    return Err("E_CLOCK: Sound delivery beyond complete original form".into())
                }Some(at)
            }else{None};
            Some(crate::owned_sound_corpus::whole_form::Clock::request(row,rate as u64,expected)?)
        }else{None};
        let original_role=role_context::Context::open(q,rate as u64)?;
        if original_role.is_some()&&whole_clock.is_none(){return Err("E_SCOPE: original role context requires whole form clock".into())}
        let authored_prompt=original_role.as_ref().map(|r|r.apply(prompt));
        let effective_prompt=authored_prompt.as_deref().unwrap_or(prompt);
        let mut whole_applied=false;
        let mut whole_prompt=None;
        if let Some(clock)=whole_clock{
            let proposed=clock.context(effective_prompt);
            let program=self.sound_sequence_program(&format!("owned/{}/whole-form-context",layout.label),b)?;
            let (floor,merges)=brief_room(&program,layout.context)?;
            let fits=if proposed.len()<=floor{true}else if merges{
                // A real BPE tokenizer may fit more text than its
                // conservative byte floor. Preserve all authored words.
                let mut numeric=crate::owned_inference::Budget::new(b.limits.memory_bytes,b.limits.work.saturating_sub(b.work));
                let ids=crate::owned_decode::literal_observed_tokens(proposed.as_bytes(),&program["tokenizer"],&mut numeric,b.cancellation())?;
                b.record_observed(numeric.work,0,false)?;
                ids.len()<=floor+2
            }else{false};
            if fits{whole_applied=true;whole_prompt=Some(proposed);}
        }
        if original_role.is_some()&&!whole_applied{return Err("E_CAPACITY: complete authored role and preceding role context must fit signed native encoder".into())}
        let actual_prompt=whole_prompt.as_deref().unwrap_or(effective_prompt);
        let role_receipt=original_role.as_ref().map(|r|r.receipt(actual_prompt,q["wholeForm"]["position"].as_u64().unwrap_or(0))).transpose()?;
        let mut ctx=context(call(if whole_applied{"whole-form-context"}else{"context"},json!({"text":actual_prompt}),b)?,&layout)?;
        if q["mode"]=="evaluate-original-role"{
            if role_receipt.is_none()||original_role.is_none()||guide.is_some(){return Err("E_SCOPE: independently reserved role likelihood".into())}
            let observed=operative::field(q,"observedGoal")?;
            if !observed.starts_with("Sound, ")||observed.len()+2>layout.score{return Err("E_EVIDENCE: exact observed heldout acoustic goal".into())}
            // Target is never fed to the encoder. Measure the same actual
            // lexical target under the complete prior-role context and its
            // matched no-peer/no-role baseline. Do not select or synthesize.
            let tokens=self.sound_sequence_tokens(layout,observed,layout.score,false,b)?;
            // The independently read-back target covers coarse acoustic
            // level/dynamics only, not an asserted complete musical phrase.
            // Compare its observed literal prefix without rewarding EOS.
            let count=tokens.targets.len().checked_sub(1).filter(|n|*n>0).ok_or("E_EVIDENCE: heldout observed acoustic goal tokens")?;
            let observed_targets=&tokens.targets[..count];
            ctx["tokens"]=tokens.input.clone();
            let conditioned=call("structure",ctx,b)?;
            let conditional=evidence(&conditioned["outputs"]["logits"],observed_targets,layout.score,0,b)?;
            let baseline_text=whole_clock.ok_or("E_CLOCK: heldout original role form")?.context(prompt);
            let mut plain=context(call("whole-form-context",json!({"text":baseline_text}),b)?,&layout)?;
            plain["tokens"]=tokens.input.clone();
            let baseline=call("structure",plain,b)?;
            let unconditioned=evidence(&baseline["outputs"]["logits"],observed_targets,layout.score,0,b)?;
            let mut own=q["originalRoleContext"].clone();own["priorRoles"]=json!([]);
            let own_prompt=role_context::Context::lesson(&own,rate as u64)?.apply(prompt);
            let own_text=whole_clock.ok_or("E_CLOCK: heldout role-only form")?.context(&own_prompt);
            let mut own_context=context(call("whole-form-context",json!({"text":own_text}),b)?,&layout)?;
            own_context["tokens"]=tokens.input;
            let own_result=call("structure",own_context,b)?;
            let own_only=evidence(&own_result["outputs"]["logits"],observed_targets,layout.score,0,b)?;
            let result=json!({"revision":self.source.revision(),"policy":"asterion.original-aligned-role-likelihood/1",
                "originalRoleContext":role_receipt,"observedGoalDigest":operative::digest("heldout-role-observed-goal",&json!(observed))?,
                "conditionalNll":conditional,"ownRoleOnlyNll":own_only,"unconditionedNll":unconditioned,"observedTokens":count,"comparesObservedPrefixWithoutEos":true,
                "targetUsedInEncoder":false,"trainingPerformed":false,"productionPerformed":false,"independentMusicalQualityAccepted":false});
            b.output(&result)?;return Ok(result)
        }
        if q["mode"]=="compose-acoustic-goal"{
            if !self.source.reader.manifest().manifest.exports.contains_key(&format!("owned/{}/acoustic-macro-language-forecast",layout.label)){
                return Err("E_SCOPE: acquired acoustic goal vocabulary unavailable".into())
            }
            let previous=q["previous"].as_array().ok_or("E_TYPE: previous acoustic goals")?.iter().map(|v|v.as_str().filter(|v|!v.is_empty()&&v.len()+2<=layout.score).map(str::to_owned).ok_or("E_CAPACITY: previous acoustic goal")).collect::<std::result::Result<Vec<_>,_>>()?;
            let timbre=q["goalVocabularyPolicy"]==crate::owned_sound_corpus::timbre_language::GOAL_POLICY;
            if timbre&&!self.source.reader.manifest().manifest.exports.contains_key(&format!("owned/{}/timbre-goal-score-context",layout.label)){return Err("E_SCOPE: acquired Sound timbre language unavailable".into())}
            let harmonic=timbre||q["goalVocabularyPolicy"]==crate::owned_sound_corpus::harmonic_language::GOAL_POLICY;
            if harmonic&&!self.source.reader.manifest().manifest.exports.contains_key(&format!("owned/{}/harmonic-goal-score-context",layout.label)){
                return Err("E_SCOPE: acquired original harmonic goal unavailable".into())
            }
            let expressive=harmonic||q["goalVocabularyPolicy"]==acoustic_goal::EXTENDED_POLICY;
            if q.get("goalVocabularyPolicy").is_some()&&!expressive{return Err("E_SCOPE: exact acquired expressive Sound goal vocabulary".into())}
            let original_draw=goal_draw::Draw::open(q,previous.len())?;
            if q.get("goalFormMemory").is_some(){
                b.charge((previous.len()as u64).checked_mul(64).and_then(|n|n.checked_add(1800)).ok_or("E_LIMIT: original direction history")?,0)?;
            }
            let form_memory=form_memory::Memory::open(q,&previous,original_draw.is_some())?;
            let companion=ensemble_goal::Companion::open(q,previous.len())?;
            let lookahead=phrase_lookahead::Request::open(q,rate as u64,previous.len())?;
            if lookahead.is_some()&&(!harmonic||original_draw.is_none()){return Err("E_SCOPE: acquired whole-form original phrase lookahead".into());}
            if companion.is_some()&&(!expressive||original_draw.is_none()){return Err("E_SCOPE: ensemble companion requires seeded acquired expressive goals".into())}
            if original_draw.is_some()&&!expressive{return Err("E_SCOPE: seeded original Sound goals require expressive vocabulary".into())}
            let mut branch_calls=0usize;let mut observed_branch_work=0u64;let mut observed_branch_wire=0u64;
            let mut choice=|prefix:&str,options:&[&str]|->Result<(usize,Value)>{
                let optional=expressive&&branch_calls>=2;
                if optional&&(observed_branch_work.saturating_mul(3)>b.limits.work.saturating_sub(b.work)||
                    observed_branch_wire.saturating_mul(3).saturating_add(4096)>b.limits.output_bytes.saturating_sub(b.output_bytes)){
                    return Err("E_BUDGET: optional expressive Sound goal".into())
                }
                let limits=b.limits.clone();
                if optional{
                    b.limits.work=limits.work.saturating_sub(observed_branch_work);
                    b.limits.output_bytes=limits.output_bytes.saturating_sub(observed_branch_wire.saturating_add(4096));
                }
                let before=b.work;let before_wire=b.output_bytes;
                let outcome=(||->Result<(usize,Value)>{
                let encoded=self.sound_sequence_tokens(layout,prefix,layout.form,false,b)?;
                let row=encoded.targets.len().checked_sub(1).ok_or("E_MODEL: learned acoustic goal prefix")?;
                let mut inputs=ctx.clone();inputs["tokens"]=encoded.input;
                let output=call("long-form",inputs,b)?;
                let logits=&output["outputs"]["logits"];let classes=dimension(&logits["shape"][2])?;
                let start=row.checked_mul(classes).ok_or("E_LIMIT: acoustic goal logits")?;
                let end=start.checked_add(classes).ok_or("E_LIMIT: acoustic goal logits")?;
                let values=logits["values"].as_array().and_then(|v|v.get(start..end)).filter(|_|logits["shape"]==json!([1,layout.form,classes])).ok_or("E_MODEL: exact learned acoustic goal logits")?;
                let mut candidates=Vec::new();let mut tokens=std::collections::BTreeSet::new();
                for (i,option)in options.iter().enumerate(){
                    let id=if option.is_empty()&&expressive{encoded.targets[row]}else{
                        let first=option.chars().next().ok_or("E_MODEL: acoustic goal alternative")?;
                        let next=self.sound_sequence_tokens(layout,&format!("{prefix}{first}"),layout.form,false,b)?;
                        if next.targets.len()!=encoded.targets.len()+1||next.targets[..row]!=encoded.targets[..row]{return Err("E_INTEGRITY: learned goal branch tokenizer prefix changed".into())}
                        next.targets[row]
                    };
                    if !tokens.insert(id){return Err("E_MODEL: acoustic goal branches share next token".into())}
                    let logit=values.get(id).and_then(Value::as_f64).filter(|v|v.is_finite()).ok_or("E_NUMERIC: learned acoustic goal branch score")?;
                    candidates.push((i,logit));
                }
                let mut proof=json!({"prefixDigest":operative::digest("acoustic-goal-branch",&json!(prefix))?,"logits":candidates});
                let adjusted=if let Some(companion)=&companion{let (adjusted,receipt)=companion.adjust(options,&candidates)?;
                    if let Some(receipt)=receipt{proof["ensembleCompanion"]=receipt;}adjusted}else{candidates.clone()};
                let adjusted=if let Some((values,receipt))=form_memory.as_ref().and_then(|m|m.adjust(prefix,options,&adjusted)){
                    proof["originalDirectionMemory"]=receipt;values
                }else{adjusted};
                let selected=if let Some(draw)=&original_draw{
                    let (selected,receipt)=draw.choose(prefix,options,&adjusted,expressive&&options==["","\n",","])?;
                    proof["acquiredDraw"]=receipt;selected
                }else if expressive&&options==["","\n",","]{
                    let (end,new,more)=(candidates[0].1,candidates[1].1,candidates[2].1);
                    let high=end.max(new);let stop=high+libm::log(libm::exp(end-high)+libm::exp(new-high));
                    proof["terminationLogMass"]=json!(stop);
                    if stop>=more{0}else{2}
                }else{candidates.iter().max_by(|a,z|a.1.total_cmp(&z.1).then_with(||z.0.cmp(&a.0))).ok_or("E_INCOMPLETE: learned acoustic goal candidate")?.0};
                proof["selected"]=json!(selected);
                Ok((selected,proof))
                })();
                if optional{b.limits=limits;}
                match outcome{
                    Ok(value)=>{branch_calls+=1;observed_branch_work=observed_branch_work.max(b.work.saturating_sub(before));
                        observed_branch_wire=observed_branch_wire.max(b.output_bytes.saturating_sub(before_wire));Ok(value)},
                    Err(error) if optional&&[ "E_RESOURCE_EXHAUSTED","E_BUDGET","E_CAPACITY" ].iter().any(|v|error.to_string().contains(v))=>
                        Err("E_BUDGET: optional expressive Sound goal".into()),
                    Err(error)=>Err(error),
                }
            };
            let mut result=if timbre{acoustic_goal::compose_timbre(&previous,layout.form,layout.score,&mut choice)?}else if harmonic{acoustic_goal::compose_harmonic(&previous,layout.form,layout.score,&mut choice)?}else if expressive{acoustic_goal::compose_extended(&previous,layout.form,layout.score,&mut choice)?}else{acoustic_goal::compose(&previous,layout.form,layout.score,&mut choice)?};
            // If the learned grammar actually chose a timbral band, compare
            // all native lexical band alternatives at that exact accrued
            // prefix with the independently observed preceding ensemble
            // occupancy. No mandatory band or fabricated instrument role.
            if timbre&&companion.as_ref().is_some_and(|v|v.has_bands()){
                let goal=operative::field(&result,"goal")?.to_owned();let bands=crate::owned_sound_corpus::timbre_language::BANDS;
                if let Some(selected)=bands.iter().find(|v|goal.split(", ").any(|clause|clause==**v)){
                    if let Some(at)=goal.find(*selected){
                        let retained=result["retainedPreviousSections"].as_u64().unwrap_or(0)as usize;
                        let history=previous[previous.len().saturating_sub(retained)..].join("\n");
                        let prefix=if history.is_empty(){goal[..at].to_owned()}else{format!("{history}\n{}",&goal[..at])};
                        match choice(&prefix,bands){
                            Ok((next,proof))=>{
                                let candidate=format!("{}{}{}",&goal[..at],bands[next],&goal[at+selected.len()..]);
                                if candidate.len()+2+35<=layout.score{result["goal"]=json!(candidate);result["ensembleTimbreDecision"]=proof;}
                            },Err(e) if e.to_string().contains("E_BUDGET: optional expressive Sound goal")=>{},Err(e)=>return Err(e)
                        }
                    }
                }
            }
            drop(choice);
            if let Some(draw)=&original_draw{result["goalSampling"]=draw.receipt();}
            if let Some(memory)=&form_memory{result["goalFormMemory"]=memory.receipt();}
            if let Some(companion)=&companion{result["ensembleCompanion"]=companion.receipt();}
            let mut lookahead_measured=false;
            if let Some(request)=&lookahead{
                let proposal=operative::field(&result,"goal")?.to_owned();
                let seed=operative::field(&q["goalSampling"],"seed")?;
                if whole_applied&&self.source.reader.manifest().manifest.exports.contains_key(&format!("owned/{}/complete-original-direction-likelihood",layout.label)){
                    if let Some(alternate)=phrase_lookahead::alternative(&previous,&proposal,seed,layout.score.saturating_sub(35),companion.is_some()){
                        if let Some(suffix)=phrase_lookahead::common(&previous,&proposal,&alternate,layout.form){
                            let reserve=if q.get("goalReturn").is_some()&&previous.len()>=2{3u64}else{1u64};
                            // Two current complete losses, four next-level
                            // and dynamics branches, two complete future
                            // losses and one acquired next-period encoder.
                            // Do not sacrifice the mandatory final score.
                            let required=9u64.saturating_add(reserve);
                            if observed_branch_work>0&&observed_branch_work.saturating_mul(required)<=b.limits.work.saturating_sub(b.work)&&
                                observed_branch_wire.saturating_mul(required).saturating_add(8192)<=b.limits.output_bytes.saturating_sub(b.output_bytes){
                                let limits=b.limits.clone();b.limits.work=limits.work.saturating_sub(observed_branch_work.saturating_mul(reserve));
                                b.limits.output_bytes=limits.output_bytes.saturating_sub(observed_branch_wire.saturating_mul(reserve).saturating_add(8192));
                                let attempt=(||->Result<((phrase_lookahead::Measure,String),(phrase_lookahead::Measure,String))>{
                                    let next_role=request.role.map(|row|role_context::Context::lesson(row,rate as u64)).transpose()?;
                                    let authored=next_role.as_ref().map(|role|role.apply(prompt));
                                    let text=request.clock.context(authored.as_deref().unwrap_or(prompt));
                                    let program=self.sound_sequence_program(&format!("owned/{}/whole-form-context",layout.label),b)?;
                                    let (floor,merges)=brief_room(&program,layout.context)?;
                                    if text.len()>floor{
                                        if !merges{return Err("E_CAPACITY: complete original next phrase context".into());}
                                        let mut numeric=crate::owned_inference::Budget::new(b.limits.memory_bytes,b.limits.work.saturating_sub(b.work));
                                        let ids=crate::owned_decode::literal_observed_tokens(text.as_bytes(),&program["tokenizer"],&mut numeric,b.cancellation())?;
                                        b.record_observed(numeric.work,0,false)?;if ids.len()>floor+2{return Err("E_CAPACITY: complete original next phrase context".into());}
                                    }
                                    let next_ctx=context(call("whole-form-context",json!({"text":text}),b)?,layout)?;
                                    let mut arm=|goal:&str|->Result<(phrase_lookahead::Measure,String)>{
                                        let current=self.original_phrase_loss(layout,&ctx,&suffix,goal,b,&mut call)?;
                                        let prefix=phrase_lookahead::join(&suffix,goal);let opening=phrase_lookahead::join(&prefix,"Sound, ");
                                        let level=self.original_phrase_branch(layout,&next_ctx,&opening,phrase_lookahead::LEVELS,request.companion.as_ref(),b,&mut call)?;
                                        let dynamics_prefix=format!("{opening}{}, ",phrase_lookahead::LEVELS[level]);
                                        let dynamic=self.original_phrase_branch(layout,&next_ctx,&dynamics_prefix,phrase_lookahead::DYNAMICS,request.companion.as_ref(),b,&mut call)?;
                                        let next=phrase_lookahead::next_phrase(goal,level,dynamic)?;
                                        let future=self.original_phrase_loss(layout,&next_ctx,&prefix,&next,b,&mut call)?;
                                        Ok((phrase_lookahead::Measure{current,future},next))
                                    };
                                    let base=arm(&proposal)?;let candidate=arm(&alternate)?;Ok((base,candidate))
                                })();b.limits=limits;
                                let (base,challenger)=match attempt{Ok((a,z))=>{lookahead_measured=true;(Some(a),Some(z))},
                                    Err(e) if ["E_RESOURCE","E_BUDGET","E_CAPACITY"].iter().any(|v|e.to_string().contains(v))=>{b.check()?;(None,None)},Err(e)=>return Err(e)};
                                let (goal,proof)=phrase_lookahead::decision(&proposal,&alternate,base,challenger,request.next)?;
                                result["goal"]=json!(goal);result["phraseLookahead"]=proof;
                            }
                        }
                    }
                }
                if result.get("phraseLookahead").is_none(){result["phraseLookahead"]=json!({"policy":phrase_lookahead::POLICY,"nextPosition":request.next,"state":"not-admitted","selectedGoal":proposal,"claimsObservedFuture":false,"nextGoalCommitted":false,"sourceMusicUsed":false,"sourceEventsTransferred":false,"independentMusicalQualityAccepted":false});}
            }
            // First-token branching proposes a whole native acoustic goal.
            // For an independently invented v11 direction, compare one
            // complete alternate clause under the same signed context when
            // the actual measured phone budget can support both forwards.
            // Multi-role companion decisions retain their own live costs.
            if !lookahead_measured&&original_draw.is_some()&&companion.is_none()&&original_role.is_none()&&
                self.source.reader.manifest().manifest.exports.contains_key(&format!("owned/{}/complete-original-direction-likelihood",layout.label)){
                let proposal=operative::field(&result,"goal")?.to_owned();
                let seed=operative::field(&q["goalSampling"],"seed")?;
                if let Some(alternate)=goal_reconsider::rival(&proposal,&previous,seed,layout.score.saturating_sub(35)){
                    if let Some(prefix)=goal_reconsider::common_prefix(&previous,&proposal,&alternate,layout.form){
                        let reserve=if q.get("goalReturn").is_some()&&previous.len()>=2{3u64}else{1u64};
                        let mut remaining_calls=2u64;
                        let mut observed_work=observed_branch_work;let mut observed_wire=observed_branch_wire;
                        let mut evaluate=|goal:&str|->Result<Option<f64>>{
                            // Reserve the ordinary final structure score and
                            // existing recurrence comparison instead of
                            // spending the complete native production grant.
                            let needed=reserve.saturating_add(remaining_calls);
                            if remaining_calls==0||observed_work==0||observed_work.saturating_mul(needed)>b.limits.work.saturating_sub(b.work)||
                                observed_wire.saturating_mul(needed).saturating_add(8192)>b.limits.output_bytes.saturating_sub(b.output_bytes){
                                return Ok(None)
                            }
                            remaining_calls-=1;
                            let limits=b.limits.clone();
                            b.limits.work=limits.work.saturating_sub(observed_work.saturating_mul(reserve));
                            b.limits.output_bytes=limits.output_bytes.saturating_sub(observed_wire.saturating_mul(reserve).saturating_add(8192));
                            let before=b.work;let before_wire=b.output_bytes;
                            let measured=(||->Result<f64>{
                                let full_text=if prefix.is_empty(){goal.to_owned()}else{format!("{prefix}\n{goal}")};
                                let full=self.sound_sequence_tokens(layout,&full_text,layout.form,false,b)?;
                                let skip=if prefix.is_empty(){0}else{
                                    let prior=self.sound_sequence_tokens(layout,&prefix,layout.form,false,b)?;
                                    let count=prior.targets.len().saturating_sub(1);
                                    if full.targets.get(..count)!=Some(&prior.targets[..count]){
                                        return Err("E_CAPACITY: exact complete direction tokenizer prefix".into());
                                    }
                                    count
                                };
                                let targets=&full.targets[..full.targets.len().checked_sub(1).ok_or("E_MODEL: original direction tokens")?];
                                if skip>=targets.len(){return Err("E_CAPACITY: actual complete direction suffix".into());}
                                let mut input=ctx.clone();input["tokens"]=full.input;
                                // Same signed acquired form parameters and
                                // specialist route as the proposal decoder.
                                let output=call("long-form",input,b)?;
                                evidence(&output["outputs"]["logits"],targets,layout.form,skip,b)
                            })();
                            b.limits=limits;
                            match measured{
                                Ok(loss)=>{observed_work=observed_work.max(b.work.saturating_sub(before));observed_wire=observed_wire.max(b.output_bytes.saturating_sub(before_wire));Ok(Some(loss))},
                                Err(e) if ["E_RESOURCE_EXHAUSTED","E_BUDGET","E_CAPACITY"].iter().any(|v|e.to_string().contains(v))=>Ok(None),
                                Err(e)=>Err(e),
                            }
                        };
                        let base=evaluate(&proposal)?;
                        let challenger=if base.is_some(){evaluate(&alternate)?}else{None};
                        drop(evaluate);
                        observed_branch_work=observed_branch_work.max(observed_work);
                        observed_branch_wire=observed_branch_wire.max(observed_wire);
                        let (goal,witness)=goal_reconsider::choose(&proposal,&alternate,base,challenger)?;
                        result["goal"]=json!(goal);result["completeDirectionComparison"]=witness;
                    }
                }
            }
            if let Some(request)=q.get("goalReturn"){
                if request["policy"]!=goal_return::POLICY||!harmonic||whole_clock.is_none()||original_draw.is_none(){
                    return Err("E_SCOPE: learned original Sound return needs the acquired whole-form route".into())
                }
                let proposal=operative::field(&result,"goal")?.to_owned();
                let mut measured_work=observed_branch_work;let mut measured_wire=observed_branch_wire;
                let mut evaluate=|prefix:&str,phrase:&str|->Result<Option<f64>>{
                    let remaining=b.limits.work.saturating_sub(b.work);let wire=b.limits.output_bytes.saturating_sub(b.output_bytes);
                    // Keep enough measured work for the mandatory final
                    // structure score and the result itself.
                    if measured_work.saturating_mul(3)>remaining||
                        measured_wire.saturating_mul(3).saturating_add(8192)>wire{return Ok(None)}
                    let old=b.limits.clone();
                    b.limits.work=old.work.saturating_sub(measured_work);
                    b.limits.output_bytes=old.output_bytes.saturating_sub(measured_wire.saturating_add(8192));
                    let before=b.work;let before_wire=b.output_bytes;
                    let evaluated=(||->Result<f64>{
                        let prior=self.sound_sequence_tokens(layout,prefix,layout.form,false,b)?;
                        let full=self.sound_sequence_tokens(layout,&format!("{prefix}\n{phrase}"),layout.form,false,b)?;
                        let skip=prior.targets.len().checked_sub(1).ok_or("E_MODEL: original recurrence prefix")?;
                        // Score complete candidate tokens only under the
                        // identical tokenized causal history. A merge that
                        // changes that history is incomparable, not better.
                        if full.targets.get(..skip)!=Some(&prior.targets[..skip]){
                            return Err("E_CAPACITY: exact original recurrence tokenizer prefix".into());
                        }
                        let end=full.targets.len().checked_sub(1).filter(|n|*n>skip).ok_or("E_CAPACITY: complete original recurrence suffix")?;
                        let mut input=ctx.clone();input["tokens"]=full.input;
                        let output=call("long-form",input,b)?;
                        evidence(&output["outputs"]["logits"],&full.targets[..end],layout.form,skip,b)
                    })();
                    b.limits=old;
                    match evaluated{
                        Ok(value)=>{measured_work=measured_work.max(b.work.saturating_sub(before));measured_wire=measured_wire.max(b.output_bytes.saturating_sub(before_wire));Ok(Some(value))}
                        Err(e) if ["E_RESOURCE_EXHAUSTED","E_BUDGET","E_CAPACITY"].iter().any(|v|e.to_string().contains(v))=>Ok(None),
                        Err(e)=>Err(e)
                    }
                };
                let (goal,receipt)=goal_return::choose(&previous,&proposal,&request["eligibleSections"],layout.score.saturating_sub(35),layout.form,&mut evaluate)?;
                drop(evaluate);result["goal"]=json!(goal);result["originalReturn"]=receipt;
            }
            if let Some(proof)=result.get("phraseLookahead"){
                let survived=proof["selectedGoal"]==result["goal"];
                result["phraseLookahead"]["finalGoalSurvived"]=json!(survived);
            }
            let tokens=self.sound_sequence_tokens(layout,operative::field(&result,"goal")?,layout.score,false,b)?;
            ctx["tokens"]=tokens.input;
            let response=call("structure",ctx,b)?;
            result["scoreNll"]=json!(evidence(&response["outputs"]["logits"],&tokens.targets,layout.score,0,b)?);
            result["revision"]=json!(self.source.revision());
            if let Some(clock)=whole_clock{result["wholeFormClock"]=clock.receipt(whole_applied);}
            if let Some(receipt)=&role_receipt{result["originalRoleContext"]=receipt.clone();}
            if !route_receipts.is_empty(){result["specialistRouteReceipts"]=json!(route_receipts);}
            b.output(&result)?;return Ok(result)
        }
        let phrase=operative::field(q,"score")?;
        if q["mode"]=="arrange"{
            let form=operative::field(q,"form")?;
            let form_tokens=self.sound_sequence_tokens(&layout,form,layout.form,false,b)?;ctx["tokens"]=form_tokens.input;
            // Score only the continuation for whole-form search. Re-encode
            // the retained prefix to locate a possible token merge spanning
            // the join. The prefix EOS is never an observed continuation.
            let common=if let Some(value)=q.get("previousForm"){
                let previous=value.as_str().ok_or("E_TYPE: previous form text")?;
                if previous.is_empty(){
                    if form!=phrase{return Err("E_INTEGRITY: opening section changed".into())}
                    0
                }else{
                    if form.strip_prefix(previous).and_then(|s|s.strip_prefix('\n'))!=Some(phrase){
                        return Err("E_INTEGRITY: requested section not appended to observed history".into())
                    }
                    let prior=self.sound_sequence_tokens(&layout,previous,layout.form,false,b)?;
                    prior.targets.iter().take(prior.targets.len().saturating_sub(1)).zip(&form_tokens.targets)
                        .take_while(|(a,z)|a==z).count()
                }
            }else{0};
            let sequence=call("long-form",ctx.clone(),b)?;
            let form_loss=evidence(&sequence["outputs"]["logits"],&form_tokens.targets,layout.form,common,b)?;
            drop(sequence);let score_tokens=self.sound_sequence_tokens(&layout,phrase,layout.score,false,b)?;ctx["tokens"]=score_tokens.input;
            let score=call("structure",ctx,b)?;let score_loss=evidence(&score["outputs"]["logits"],&score_tokens.targets,layout.score,0,b)?;
            let mut result=json!({"revision":self.source.revision(),"formNll":form_loss,"scoreNll":score_loss});
            if q.get("previousForm").is_some(){
                result["contextTokens"]=json!(common);result["formTargets"]=json!(form_tokens.targets.len()-common);
                result["scoreTargets"]=json!(score_tokens.targets.len());
            }
            if !route_receipts.is_empty(){result["specialistRouteReceipts"]=json!(route_receipts);}
            b.output(&result)?;return Ok(result)
        }
        if q["mode"]!="continue"&&q["mode"]!="pulse"{return Err("E_TYPE: Sound operation".into())}
        // A selected musical clock is genuine external performance control,
        // never a fabricated beat claim about generated PCM. The signed alias
        // must come from the curriculum trained on actual accent-clock rows.
        let requested_clock=if let Some(row)=q.get("rhythmicClock"){
            use crate::owned_sound_corpus::rhythmic_clock as rhythm;
            if !self.source.reader.manifest().manifest.exports.contains_key(&format!("owned/{}/rhythmic-clock-score-context",layout.label)){
                return Err("E_SCOPE: acquired Sound rhythmic control unavailable".into());
            }
            let position=q["stream"]["position"].as_u64().ok_or("E_CLOCK: requested Sound rhythmic phase needs retained absolute sample position")?;
            let (clock,receipt)=rhythm::layer_request(row,rate as u64,position)?;
            Some((clock.token(),receipt))
        }else{None};
        let state=if history::supported(self,layout){history::State::open(q,layout,self.source.revision(),b)?}else{None};
        if q.get("transitionDrawPolicy").is_some()&&(state.is_none()||
            !self.source.reader.manifest().manifest.exports.contains_key(&format!("owned/{}/acoustic-macro-forecast",layout.label))){
            return Err("E_SCOPE: acquired original Sound transition and causal history unavailable".into())
        }
        if q.get("emergentRhythmPolicy").is_some()&&(state.is_none()||
            !self.source.reader.manifest().manifest.exports.contains_key(&format!("owned/{}/rhythmic-clock-score-context",layout.label))){
            return Err("E_SCOPE: acquired emergent Sound clock and causal history unavailable".into())
        }
        let requested_clock=if requested_clock.is_none(){state.as_ref().map(|state|state.emergent_clock(phrase,layout.score,b)).transpose()?.flatten()}else{requested_clock};
        if q.get("sectionClock").is_some()&&state.is_none(){return Err("E_SCOPE: actual Sound section context requires admitted causal history".into())}
        let relation_room=if let Some((token,_))=&requested_clock{layout.score.saturating_sub(token.len()+1)}else{layout.score};
        let (section_phrase,section_receipt)=if let Some(state)=&state{state.section_condition(phrase,relation_room)?}else{(phrase.to_owned(),None)};
        let conditioning_phrase=if let Some((token,_))=&requested_clock{format!("{section_phrase}\n{token}")}else{section_phrase};
        if conditioning_phrase.len()+2>layout.score&&requested_clock.is_some(){return Err("E_CAPACITY: complete Sound phrase and selected rhythmic clock".into());}
        let (mut conditioned,history_receipt)=if let Some(state)=&state{state.condition(&conditioning_phrase,layout,b)?}else{(conditioning_phrase.clone(),None)};
        let mut forecast_receipt=None;
        let mut macro_receipt=None;
        // A newly acquired, explicitly forecast-supervised edition can plan
        // a transition from actual previous PCM before synthesizing samples.
        // No prospective descriptor is taken from a future rendered target.
        let macro_op=format!("owned/{}/acoustic-macro-forecast",layout.label);
        let macro_supported=self.source.reader.manifest().manifest.exports.contains_key(&macro_op)&&q.get("prefix").is_some();
        let language_supported=self.source.reader.manifest().manifest.exports.contains_key(&format!("owned/{}/acoustic-macro-language-forecast",layout.label));
        let forecast_op=format!("owned/{}/acoustic-transition-forecast",layout.label);
        if history_receipt.is_some()&&self.source.reader.manifest().manifest.exports.contains_key(&forecast_op){
            if let Some(history)=conditioned.strip_prefix("H:").and_then(|s|s.split_once('\n')).map(|(h,_)|h){
                if conditioned.len()+4+2<=layout.score{
                    let context_digest=operative::digest("acoustic-macro-plan-context",&if original_role.is_some(){
                        json!([effective_prompt,phrase,q["originalRoleContext"]])
                    }else{json!([prompt,phrase])})?;
                    let maximum_delivery=frames-prefix+(rate as usize*3/1000).min(prefix/4).min((frames-prefix-2)/2);
                    let maximum_delivery=maximum_delivery.min(q["stream"]["remaining"].as_u64().and_then(|n|usize::try_from(n).ok()).unwrap_or(maximum_delivery)) as u64;
                    let origin=state.as_ref().map(history::State::position).unwrap_or(0);
                    let horizon=crate::owned_sound_corpus::future_plan::macro_frames(rate as u64)?;
                    let local_replan=state.as_ref().is_some_and(history::State::local_replan);
                    let macro_eligible=macro_supported&&!local_replan&&origin>=horizon&&horizon>=maximum_delivery;
                    let cached=if macro_eligible{state.as_ref().and_then(|state|state.macro_plan(&context_digest,maximum_delivery))}else{None};
                    if let Some(mut plan)=cached{
                        let label=operative::field(&plan,"category")?.chars().next().ok_or("E_MODEL: retained macro category")?;
                        let base=crate::owned_sound_corpus::future_plan::macro_conditioned(history,label,&conditioning_phrase)?;
                        let next=if let Some(language)=plan["acousticPrior"]["context"].as_str(){
                            if !language_supported{return Err("E_SCOPE: retained Sound macro language head".into())}
                            crate::owned_sound_corpus::macro_language::condition(&base,language)?
                        }else{base};
                        if next.len()+2>layout.score{return Err("E_CAPACITY: exact retained Sound macro lexical condition".into())}
                        plan["reused"]=json!(true);
                        conditioned=next;macro_receipt=Some(plan);
                    }else{
                    let limits=b.limits.clone();
                    b.limits.work=b.work+limits.work.saturating_sub(b.work)/3;
                    b.limits.read_bytes=b.read_bytes+limits.read_bytes.saturating_sub(b.read_bytes)/3;
                    b.limits.output_bytes=b.output_bytes+limits.output_bytes.saturating_sub(b.output_bytes)/3;
                    let result=(||->Result<(String,Value)>{
                        use crate::owned_sound_corpus::future_plan as plan;
                        // A fresh learned macro can consume the independently
                        // observed preceding language only if its full score
                        // and the retained numeric history fit together.
                        let lexical=if language_supported&&macro_eligible&&q.get("macroPriorPcm24Hex").is_some(){
                            let extent=usize::try_from(horizon)?.checked_mul(3*channels).ok_or("E_LIMIT: preceding Sound macro bytes")?;
                            let workspace=(extent as u64).checked_mul(6).ok_or("E_LIMIT: preceding Sound macro workspace")?;
                            if workspace>b.limits.memory_bytes{None}else{
                                b.charge((extent as u64).saturating_mul(8),0)?;
                                let raw=super::canvas::bytes(operative::field(q,"macroPriorPcm24Hex")?,extent)?;
                                let work=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
                                let witness=crate::owned_sound_corpus::macro_language::observed(&raw,rate as u64,channels,origin,&|w|{
                                    b.check()?;let next=work.get().checked_add(w).ok_or("E_LIMIT: preceding Sound language work")?;
                                    if next>remaining{return Err("E_RESOURCE_EXHAUSTED: preceding Sound macro language".into());}work.set(next);Ok(())
                                })?;b.charge(work.get(),0)?;
                                let description=operative::field(&witness,"context")?;
                                if conditioning_phrase.len()+layout.score/3+description.len()+12<=layout.score{Some(witness)}else{None}
                            }
                        }else{None};
                        let prefix=if let Some(witness)=&lexical{crate::owned_sound_corpus::macro_language::prefix(history,operative::field(witness,"context")?)?}else if macro_eligible{plan::macro_prefix(history)?}else{plan::prefix(history)?};
                        let encoded=self.sound_sequence_tokens(layout,&prefix,layout.form,false,b)?;
                        let row=encoded.targets.len().checked_sub(1).ok_or("E_MODEL: causal forecast next token")?;
                        let mut inputs=ctx.clone();inputs["tokens"]=encoded.input;
                        let response=call(if lexical.is_some(){"acoustic-macro-language-forecast"}else if macro_eligible{"acoustic-macro-forecast"}else{"acoustic-transition-forecast"},inputs,b)?;
                        let logits=&response["outputs"]["logits"];let classes=dimension(&logits["shape"][2])?;
                        let start=row.checked_mul(classes).ok_or("E_LIMIT: acoustic forecast logits row")?;
                        let end=start.checked_add(classes).ok_or("E_LIMIT: acoustic forecast logits extent")?;
                        let values=logits["values"].as_array().and_then(|v|v.get(start..end))
                            .filter(|_|logits["shape"]==json!([1,layout.form,classes])).ok_or("E_MODEL: acquired forecast logits")?;
                        let mut candidates=Vec::new();
                        for byte in plan::LABELS{
                            let label=*byte as char;
                            let candidate=self.sound_sequence_tokens(layout,&format!("{prefix}{label}"),layout.form,false,b)?;
                            if candidate.targets.len()!=encoded.targets.len()+1||candidate.targets[..row]!=encoded.targets[..row]{
                                return Err("E_INTEGRITY: forecast tokens changed their observed causal prefix".into());
                            }
                            let token=candidate.targets[row];
                            let score=values.get(token).and_then(Value::as_f64).ok_or("E_MODEL: actual forecast category score")?;
                            candidates.push((label,score));
                        }
                        let reference=if macro_eligible{state.as_ref().map(|state|state.reprise_reference(q,&context_digest)).transpose()?.flatten()}else{None};
                        let preceding=if macro_eligible{state.as_ref().and_then(history::State::actual_transition)}else{None};
                        let prefix_digest=operative::digest("acoustic-forecast-prefix",&json!(prefix))?;
                        let ensemble=if macro_eligible&&q["transitionDrawPolicy"]==transition_draw::POLICY{
                            q.get("ensembleMacroCompanion").map(|v|ensemble_goal::macro_offset(v,origin,horizon)).transpose()?
                        }else{None};
                        let (label,support,artist,conditional_artist,draw)=if q["transitionDrawPolicy"]==transition_draw::POLICY{
                            use crate::knowledge_audio::macro_grammar as grammar;
                            let conditional=preceding.map(|previous|grammar::conditioned_prior(&q["knowledge"],previous)).transpose()?.flatten();
                            let prior=if conditional.is_some(){conditional}else if macro_eligible{grammar::prior(&q["knowledge"])?}else{None};
                            let root=operative::field(&q["stream"],"root")?;
                            let history_digest=operative::field(history_receipt.as_ref().ok_or("E_EVIDENCE: prior Sound history")?,"stateDigest")?;
                            let (label,support,draw)=transition_draw::choose_with_ensemble(&candidates,prior,reference,root,origin,history_digest,&prefix_digest,ensemble)?;
                            let artist=prior.map(|(v,strength)|(label,support,v[(label as u8-b'a')as usize]*strength));
                            (label,support,artist,conditional.is_some(),Some(draw))
                        }else{
                            let conditioned_artist=preceding.map(|previous|crate::knowledge_audio::macro_grammar::choose_conditioned(&candidates,reference,&q["knowledge"],previous)).transpose()?.flatten();
                            let artist=if conditioned_artist.is_some(){conditioned_artist}else if macro_eligible{crate::knowledge_audio::macro_grammar::choose(&candidates,reference,&q["knowledge"])?}else{None};
                            let (label,support)=if let Some((label,support,_))=artist{(label,support)}
                                else if let Some(reference)=reference{crate::owned_sound_corpus::macro_reprise::choose(&candidates,reference)?}else{plan::choose(&candidates)?};
                            (label,support,artist,conditioned_artist.is_some(),None)
                        };
                        let base=if macro_eligible{plan::macro_conditioned(history,label,&conditioning_phrase)?}else{plan::conditioned(history,label,&conditioning_phrase)?};
                        let next=if let Some(witness)=&lexical{crate::owned_sound_corpus::macro_language::condition(&base,operative::field(witness,"context")?)?}else{base};
                        let mut proof=json!({"policy":if macro_eligible{plan::MACRO_POLICY}else{plan::POLICY},
                            "category":label.to_string(),"relativeCategorySupport":support,
                            "historyStateDigest":history_receipt.as_ref().and_then(|r|r.get("stateDigest")),
                            "prefixDigest":prefix_digest,
                            "usesFutureTarget":false,"independentQualityAccepted":false});
                        if let Some(draw)=draw{proof["transitionDraw"]=draw;}
                        if ensemble.is_some(){proof["ensembleMacroCompanion"]=q["ensembleMacroCompanion"].clone();}
                        if local_replan{proof["replannedAfterMacroRealization"]=json!(true);}
                        if let Some((_,_,offset))=artist{
                            proof["artistMacro"]=json!({"policy":crate::knowledge_audio::macro_grammar::POLICY,
                                "knowledgeDigest":operative::digest("sound-accent-knowledge",&q["knowledge"])?,"selectedLogPrior":offset,
                                "nativeProbabilityUnadjusted":true,"rawAudioReused":false});
                            if conditional_artist{
                                proof["artistMacro"]["policy"]=json!(crate::knowledge_audio::macro_grammar::TRANSITION_POLICY);
                                proof["artistMacro"]["previousActualCategory"]=json!(preceding.unwrap().to_string());
                            }
                        }
                        if let Some(reference)=reference{
                            proof["reprise"]=json!({"policy":crate::owned_sound_corpus::macro_reprise::POLICY,"request":q["macroReprise"],
                                "actualCategory":reference.to_string(),"chosenCategory":label.to_string(),"axisDistance":plan::distance(reference,label)?,
                                "rawAudioReused":false,"independentMusicalQualityAccepted":false});
                        }
                        if macro_eligible{
                            proof["plannedAt"]=json!(origin);proof["expiresAt"]=json!(origin.checked_add(plan::macro_frames(rate as u64)?).ok_or("E_LIMIT: macro forecast end")?);
                            proof["contextDigest"]=json!(context_digest);proof["reused"]=json!(false);
                            if let Some(witness)=lexical{proof["acousticPrior"]=witness;}
                        }
                        Ok((next,proof))
                    })();
                    b.limits=limits;
                    match result{
                        Ok((next,proof))=>{conditioned=next;if macro_eligible{macro_receipt=Some(proof);}else{forecast_receipt=Some(proof);}}
                        Err(error) if error.to_string().contains("E_RESOURCE_EXHAUSTED")||error.to_string().contains("E_BUDGET")=>{
                            forecast_receipt=Some(json!({"policy":crate::owned_sound_corpus::future_plan::POLICY,"state":"insufficient-operation-resources"}));
                        }
                        Err(error)=>return Err(error),
                    }
                    }
                }
            }
        }
        ctx["tokens"]=self.sound_sequence_tokens(&layout,&conditioned,layout.score,true,b)?.input;
        let harmonic=q["harmonicGoalPolicy"]==crate::owned_sound_corpus::harmonic_language::GOAL_POLICY;
        if q.get("harmonicGoalPolicy").is_some()&&(!harmonic||!self.source.reader.manifest().manifest.exports.contains_key(&format!("owned/{}/harmonic-goal-score-context",layout.label))){
            return Err("E_SCOPE: acquired harmonic score context unavailable".into())
        }
        // The trained score context receives the complete chosen original
        // goal along with any causal history/clock already retained. No
        // future source descriptor is supplied to this ordinary synthesis.
        let timbre=q["timbreGoalPolicy"]==crate::owned_sound_corpus::timbre_language::GOAL_POLICY;
        if q.get("timbreGoalPolicy").is_some()&&(!timbre||!harmonic||!self.source.reader.manifest().manifest.exports.contains_key(&format!("owned/{}/timbre-goal-score-context",layout.label))){
            return Err("E_SCOPE: acquired timbre score context unavailable".into())
        }
        let head=if timbre{"timbre-goal-score-context"}else if harmonic{"harmonic-goal-score-context"}else if requested_clock.is_some(){"rhythmic-clock-score-context"}else if history_receipt.is_some(){"causal-history-score-context"}else{"score-context"};
        let mut condition=call(head,ctx,b)?;
        let mut args=json!({"native":condition["outputs"]["context"].take(),"native_mask":condition["outputs"]["mask"].take(),
            "time":{"shape":[1],"values":[0]}});
        let mut seed=Sha256::new();seed.update(b"asterion.sound-continuation/1");
        seed.update(controls::seed(q)?);
        let mut noise=Vec::new();noise.try_reserve_exact(latent)?;
        for ch in 0..latent_channels{for i in 0..latent_frames{b.charge(32,0)?;noise.push(super::canvas::gaussian(&seed,ch,i,0)as f32);}}
        args["state"]=json!({"shape":[1,latent_channels,latent_frames],"values":noise});
        let mut prior=vec![vec![0f64;prefix];channels];
        let continued=q.get("prefix").is_some();let recalled=q.get("motif").is_some();
        if recalled&&q["macroReprisePolicy"]==crate::owned_sound_corpus::macro_reprise::POLICY{return Err("E_SCOPE: observed macro reprise uses only the acquired zero-tail continuation".into())}
        if recalled&&!continued{return Err("E_TYPE: recurrence requires retained sound".into())}
        if continued{
            let retained=q["prefix"].as_array().filter(|v|v.len()==prefix*channels).ok_or("E_SHAPE: exact retained prefix")?;
            let mut padded=vec![0f32;samples];
            for ch in 0..channels{for i in 0..prefix{
                b.charge(8,0)?;
                let x=retained[ch*prefix+i].as_i64().filter(|v|(-8388608..8388608).contains(v)).ok_or("E_RANGE: prefix PCM")? as f64/8388608.;
                prior[ch][i]=x;padded[ch*frames+i]=x as f32;
            }}
            if recalled{
                let motif=q["motif"].as_array().filter(|v|v.len()==prefix*channels).ok_or("E_SHAPE: retained motif channels and duration")?;
                let mut level=0.;let mut energy=0.;
                for ch in 0..channels{for i in 0..prefix{
                    b.charge(16,0)?;
                    let x=motif[ch*prefix+i].as_i64().filter(|v|(-8388608..8388608).contains(v)).ok_or("E_RANGE: recalled PCM")? as f64/8388608.;
                    level+=prior[ch][i].powi(2);energy+=x*x;padded[ch*frames+prefix+i]=x as f32;
                }}
                let gain=(0.45*libm::sqrt((level+0.001)/(energy+0.001))).min(0.65);
                let taper=(rate as usize/250).max(1).min(prefix);
                for i in 0..prefix{let t=i.min(prefix-1-i).min(taper)as f64/taper as f64;
                    for ch in 0..channels{padded[ch*frames+prefix+i]*=(gain*t*t*(3.-2.*t))as f32;}}
            }
            if let Some(reference)=guide{reference.condition(&mut padded,&prior,layout,b)?;}
            let mut src=call("source-audio-context",json!({"media":{"shape":[1,channels,frames],"values":padded}}),b)?;
            args["source"]=src["outputs"]["latent"].take();
        }
        let requested_retune=q.get("harmonicContinuityPolicy");
        if requested_retune.is_some_and(|v|v!=harmonic_continuity::POLICY){
            return Err("E_SCOPE: exact original Sound harmonic continuity policy".into())
        }
        let at=q["stream"]["position"].as_u64();
        let section_start=q["sectionClock"]["start"].as_u64();
        let remaining=q["stream"]["remaining"].as_u64().and_then(|v|usize::try_from(v).ok()).unwrap_or(0);
        // Only a stable acquired goal inside the same authored original
        // section may use the preceding own-wave tonal evidence. Deliberate
        // contrasting section changes and authored/manual scores are untouched.
        let possible_retune=requested_retune.is_some()&&harmonic&&continued&&!recalled&&guide.is_none()&&
            phrase.split(", ").any(|v|v=="stable pitch-class energy")&&
            phrase.split(", ").all(|v|v!="changing pitch-class energy")&&
            at.zip(section_start).is_some_and(|(a,z)|a>z)&&
            at.zip(q["sectionClock"]["end"].as_u64()).is_some_and(|(a,z)|a.checked_add(remaining as u64).is_some_and(|e|e<=z));
        let song_witness=if q.get("songHarmonyWitness").is_some(){
            if !harmonic||!continued||recalled||guide.is_some(){return Err("E_SCOPE: original song harmonic comparison requires independent original Sound continuation".into())}
            harmonic_continuity::SongWitness::open(q,at.ok_or("E_CLOCK: performed song position")?,remaining,frames)?
        }else{None};
        let bridge_radius=(rate as usize*3/1000).min(prefix/4).min((frames-prefix-2)/2);
        let bridge_taper=(rate as usize*3/1000).max(1).min(frames-prefix-bridge_radius);
        if q.get("timbreRetakePolicy").is_some()&&q["timbreRetakePolicy"]!=timbre_retake::POLICY{
            return Err("E_SCOPE: exact acquired Sound timbre retake policy".into())
        }
        // A separate tonal continuity or vocal consonance comparison has
        // priority. Otherwise an intended instrumental spectral role can
        // actively choose another original draw, including the first window.
        let possible_timbre=q["timbreRetakePolicy"]==timbre_retake::POLICY&&timbre&&!possible_retune&&song_witness.is_none()&&
            !recalled&&guide.is_none()&&timbre_retake::wanted(phrase);
        let interior_start=if continued{prefix.saturating_add(bridge_radius).saturating_add(bridge_taper)}else{0};
        let interior_end=if continued{frames.min(prefix.saturating_sub(bridge_radius).saturating_add(remaining))}else{frames.min(remaining)};
        let mut alternative_args=None;let mut _alternative_hold=None;
        if (possible_retune||song_witness.is_some()||possible_timbre)&&interior_end>interior_start&&interior_end-interior_start>=rate as usize/16{
            // Retain identical acquired conditioning only when the live
            // physical resource authority grants room for the extra arm.
            if let Ok(bytes)=crate::native_program::value_bytes(&args,b.limits.memory_bytes,0){
                let extra=bytes.saturating_mul(2).saturating_add(samples as u64*96).saturating_add(65536);
                // Prefer the ordinary flow's working allowance, never reserve
                // its last memory for a speculative alternative.
                if extra<=self.available_memory().unwrap_or(0).min(b.limits.memory_bytes)/8{
                    if let Ok(hold)=self.reserve_external(extra){_alternative_hold=Some(hold);alternative_args=Some(args.clone());}
                }
            }
        }
        let baseline_work=b.work;let baseline_wire=b.output_bytes;
        let artist_policy=q.get("artistDynamicsPolicy");
        if artist_policy.is_some_and(|v|v!=crate::knowledge_audio::CAUSAL_ARTIST_DYNAMICS){
            return Err("E_SCOPE: exact causal Artist dynamics policy".into())
        }
        let artist_model=&q["knowledge"][0];
        let artist_dynamic=artist_model["model"]["levelExponent"].as_f64().is_some_and(|v|v!=0.)&&artist_model["strength"].as_f64().is_some_and(|v|v!=0.);
        let artist_reference=if artist_policy.is_some()&&artist_dynamic{state.as_ref().and_then(history::State::artist_reference)}else{None};
        let mut render=|inputs:Value,b:&mut Budget<'_>|->Result<Vec<Vec<f64>>>{
            let mut flow=call(if continued{"flow-continuation"}else{"flow"},inputs,b)?;
            let mut decoded=call("decode",json!({"latent":flow["outputs"]["state"].take()}),b)?;
            let wave=crate::knowledge_audio::apply_causal_artist(decoded["outputs"]["media"].take(),&q["knowledge"],rate,false,artist_reference,b)?;
            normalized_pcm(wave,channels,frames,samples,b)
        };
        let mut pcm=match render(args,b){
            Ok(pcm)=>pcm,
            Err(e) if alternative_args.is_some()&&e.to_string().contains("E_RESOURCE_EXHAUSTED")=>{
                // If the retained optional input did interfere with the
                // ordinary draw, release it and retry exactly the same
                // already-conditioned baseline. Never require a retake.
                drop(_alternative_hold.take());
                render(alternative_args.take().unwrap(),b)?
            }
            Err(e)=>return Err(e)
        };
        let native_work=b.work.saturating_sub(baseline_work);let native_wire=b.output_bytes.saturating_sub(baseline_wire);
        let mut continuity_retake=None;let mut song_retake=None;let mut timbre_receipt=None;
        if let Some(mut alternate)=alternative_args{
            let limits=b.limits.clone();
            // Keep the mandatory splice, output, and causal-history grant
            // intact. A second full native draw is never required.
            let reserved_work=(native_work/4).saturating_add((samples as u64).saturating_mul(512)).saturating_add(
                crate::owned_sound_corpus::harmonic_language::work_bound(rate as usize,frames,channels)?).saturating_add(1<<20);
            let reserved_wire=(samples as u64).saturating_mul(24)+65536;
            if native_work.saturating_add(reserved_work)<=limits.work.saturating_sub(b.work)&&
                native_wire.saturating_add(reserved_wire)<=limits.output_bytes.saturating_sub(b.output_bytes){
                b.limits.work=limits.work-reserved_work;
                b.limits.output_bytes=limits.output_bytes-reserved_wire;
                let checked=(||->Result<Option<(Vec<Vec<f64>>,Value)>>{
                    if possible_timbre{
                        let measure=|pcm:&[Vec<f64>],b:&mut Budget<'_>|->Result<Option<timbre_retake::Observation>>{
                            let used=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work)/4;
                            let observation=timbre_retake::observe(pcm,interior_start,interior_end,rate as usize,b.limits.memory_bytes/8,&|n|{
                                b.check()?;let k=used.get().checked_add(n).ok_or("E_LIMIT: actual Sound timbre observation")?;
                                if k>remaining{return Err("E_RESOURCE_EXHAUSTED: optional Sound timbre observation".into())}used.set(k);Ok(())
                            });b.charge(used.get(),0)?;observation
                        };
                        let Some(base)=measure(&pcm,b)?else{return Ok(None)};
                        if !timbre_retake::needs_alternative(&base,phrase)||native_work>b.limits.work.saturating_sub(b.work)||
                            native_wire>b.limits.output_bytes.saturating_sub(b.output_bytes){return Ok(None)}
                        let mut seed=Sha256::new();seed.update(timbre_retake::POLICY.as_bytes());seed.update(controls::seed(q)?);
                        let mut noise=Vec::new();noise.try_reserve_exact(latent)?;
                        for ch in 0..latent_channels{for i in 0..latent_frames{b.charge(32,0)?;noise.push(super::canvas::gaussian(&seed,ch,i,0)as f32);}}
                        alternate["state"]=json!({"shape":[1,latent_channels,latent_frames],"values":noise});
                        let candidate=render(alternate,b)?;
                        let Some(observed)=measure(&candidate,b)?else{return Ok(None)};
                        let (selected,mut proof)=timbre_retake::compare(&base,&observed,phrase);
                        proof["observedThrough"]=json!(at);proof["comparedFrames"]=json!(interior_end-interior_start);
                        proof["decodedOffset"]=json!(interior_start);
                        return if selected{Ok(Some((candidate,proof)))}else{Ok(Some((Vec::new(),proof)))}
                    }
                    let used=std::cell::Cell::new(0u64);let budget=b.limits.work.saturating_sub(b.work)/4;
                    let observe=|n:u64|->Result<()>{b.check()?;let k=used.get().checked_add(n).ok_or("E_LIMIT: Sound harmonic continuity work")?;
                        if k>budget{return Err("E_RESOURCE_EXHAUSTED: optional Sound harmonic observation".into())}used.set(k);Ok(())};
                    let observed=(||->Result<Option<_>>{
                        let Some(mut observer)=harmonic_continuity::Observer::new(rate as usize,if possible_retune{prefix}else{interior_end-interior_start},interior_end-interior_start,b.limits.memory_bytes/8,&observe)?else{return Ok(None)};
                        let reference=if possible_retune{observer.observe(&prior,0,prefix,&observe)?}else{None};
                        let Some(base)=observer.observe(&pcm,interior_start,interior_end,&observe)?else{return Ok(None)};
                        let song=if let Some(witness)=&song_witness{
                            let size=(rate as usize/16).max(2).checked_next_power_of_two().ok_or("E_LIMIT: original song local spectrum")?;
                            if let Some(mut local)=harmonic_continuity::Observer::new(rate as usize,size,size,b.limits.memory_bytes/8,&observe)?{
                                local.song_fit(&pcm,interior_start,interior_end,at.unwrap(),prefix,bridge_radius,witness,&observe)?.map(|fit|(local,fit))
                            }else{None}
                        }else{None};
                        Ok(Some((observer,reference,base,song)))
                    })();drop(observe);b.charge(used.get(),0)?;
                    let Some((mut observer,reference,base,mut song))=observed?else{return Ok(None)};
                    let song_priority=song.as_ref().is_some_and(|(_,fit)|harmonic_continuity::song_needs_alternative(fit));
                    if !song_priority&&!reference.as_ref().is_some_and(|reference|harmonic_continuity::needs_alternative(reference,&base)){return Ok(None)}
                    if native_work>b.limits.work.saturating_sub(b.work)||native_wire>b.limits.output_bytes.saturating_sub(b.output_bytes){return Ok(None)}
                    let mut seed=Sha256::new();seed.update((if song_priority{harmonic_continuity::SONG_POLICY}else{harmonic_continuity::POLICY}).as_bytes());seed.update(controls::seed(q)?);
                    let mut noise=Vec::new();noise.try_reserve_exact(latent)?;
                    for ch in 0..latent_channels{for i in 0..latent_frames{b.charge(32,0)?;noise.push(super::canvas::gaussian(&seed,ch,i,0)as f32);}}
                    alternate["state"]=json!({"shape":[1,latent_channels,latent_frames],"values":noise});
                    let candidate=render(alternate,b)?;
                    let work=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
                    let measured=observer.observe(&candidate,interior_start,interior_end,&|n|{
                        b.check()?;let k=work.get().checked_add(n).ok_or("E_LIMIT: candidate Sound harmonic observation")?;
                        if k>remaining{return Err("E_RESOURCE_EXHAUSTED: optional candidate Sound harmonic observation".into())}work.set(k);Ok(())
                    });b.charge(work.get(),0)?;
                    let Some(observed)=measured?else{return Ok(None)};
                    let (selected,mut proof)=if let Some((local,fit))=&mut song{
                        // Even a stable-own-wave retake must not regress a
                        // simultaneously qualified, already performed vocal.
                        let used=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
                        let candidate_fit=local.song_fit(&candidate,interior_start,interior_end,at.unwrap(),prefix,bridge_radius,song_witness.as_ref().unwrap(),&|n|{
                            b.check()?;let k=used.get().checked_add(n).ok_or("E_LIMIT: candidate song harmonic work")?;
                            if k>remaining{return Err("E_RESOURCE_EXHAUSTED: candidate song harmonic observation".into())}used.set(k);Ok(())
                        });b.charge(used.get(),0)?;
                        let Some(candidate_fit)=candidate_fit?else{return Ok(None)};
                        harmonic_continuity::compare_song(&base,&observed,fit,&candidate_fit,reference.as_ref(),song_witness.as_ref().unwrap(),phrase)
                    }else if let Some(reference)=&reference{harmonic_continuity::compare(reference,&base,&observed,phrase)}
                    else{return Ok(None)};
                    proof["observedThrough"]=json!(at);proof["precedingFrames"]=json!(prefix);
                    proof["comparedFrames"]=json!(interior_end-interior_start);
                    proof["decodedOffset"]=json!(interior_start);
                    if selected{Ok(Some((candidate,proof)))}else{Ok(Some((Vec::new(),proof)))}
                })();
                b.limits=limits;
                match checked{
                    Ok(Some((candidate,proof)))=>{if !candidate.is_empty(){pcm=candidate;}
                        if proof["policy"]==timbre_retake::POLICY{timbre_receipt=Some(proof)}
                        else if proof["policy"]==harmonic_continuity::SONG_POLICY{song_retake=Some(proof)}else{continuity_retake=Some(proof)}}
                    Ok(None)=>{},
                    Err(_)=>{b.check()?;}
                }
            }
        }
        drop(render);drop(_alternative_hold);
        let mut start=0;
        let mut harmonic_join_receipt=None;
        let mut headroom_bridge_receipt=None;
        if q.get("headroomBridgePolicy").is_some()&&q["headroomBridgePolicy"]!=headroom_bridge::POLICY{
            return Err("E_SCOPE: exact Sound headroom bridge policy".into())
        }
        if q.get("harmonicJoinPolicy").is_some()&&q["harmonicJoinPolicy"]!=harmonic_join::POLICY{
            return Err("E_SCOPE: exact Sound harmonic join policy".into())
        }
        if continued{
            let radius=(rate as usize*3/1000).min(prefix/4).min((frames-prefix-2)/2);
            let compare=(rate as usize*6/1000).max(1).min(prefix-radius-1);
            let taper=(rate as usize*3/1000).max(1).min(frames-prefix-radius);
            let mut best=f64::INFINITY;
            let mut errors=Vec::new();
            for k in prefix-radius..=prefix+radius{let mut mismatch=0.;
                for ch in 0..channels{for j in 1..=compare{b.charge(16,0)?;
                    let a=prior[ch][prefix-j]-pcm[ch][k-j];let z=prior[ch][prefix-j-1]-pcm[ch][k-j-1];
                    mismatch+=a*a+(a-z)*(a-z);}}
                if mismatch<best{best=mismatch;start=k;}
                if q["harmonicJoinPolicy"]==harmonic_join::POLICY{errors.push((k,mismatch));}
            }
            if !errors.is_empty(){
                let local_energy=prior.iter().map(|v|v[prefix-compare..].iter().map(|x|x*x).sum::<f64>()).sum::<f64>();
                let legacy=start;
                // Reserve a conservative bound before running optional
                // multi-period observation. Under a tight work grant keep
                // the already selected native waveform join.
                let estimate=(channels as u64).saturating_mul(prefix as u64)
                    .saturating_mul((rate as u64/55).saturating_add(errors.len()as u64)).saturating_mul(12);
                if estimate<=b.limits.work.saturating_sub(b.work){
                    if let Some(join)=harmonic_join::select(&prior,&pcm,rate as usize,prefix,legacy,&errors,local_energy,|n|b.charge(n,0))?{
                        start=join.start;
                        harmonic_join_receipt=Some(json!({"policy":harmonic_join::POLICY,"legacyOffset":legacy,"selectedOffset":start,
                            "observedPeriodFrames":join.period,"phaseCorrelation":join.correlation,"sourceAudioReplayed":false,"qualityAccepted":false}));
                    }
                }
            }
            if q["headroomBridgePolicy"]==headroom_bridge::POLICY&&taper>=2{
                headroom_bridge_receipt=Some(headroom_bridge::apply(&prior,&mut pcm,start,taper,rate as usize,|n|b.charge(n,0))?);
            }else{for ch in 0..channels{
                let a=prior[ch][prefix-1];let slope=a-prior[ch][prefix-2];
                let correction=a-pcm[ch][start-1];let delta=slope-(pcm[ch][start]-pcm[ch][start-1]);
                for i in 0..taper{b.charge(16,0)?;let t=(i+1)as f64/taper as f64;
                    pcm[ch][start+i]+=(1.-t).powi(2)*((1.+2.*t)*correction+taper as f64*t*delta.clamp(-0.02,0.02));}
            }}
        }
        let ordinary_expression=if q["stream"].is_object()&&!q["ordinaryArtistExpression"].is_null()&&q["knowledge"].as_array().is_some_and(|v|v.is_empty())&&
            song_witness.is_none()&&continuity_retake.is_none()&&song_retake.is_none()&&timbre_receipt.is_none(){
            // Measure and change only this delivery's actual PCM after any
            // splice. Leave the start and tail unchanged to protect joins.
            let delivered=(frames-start).min(q["stream"]["remaining"].as_u64().and_then(|n|usize::try_from(n).ok()).unwrap_or(frames-start));
            let guard=(rate as usize/50).max(1);let end=(start+delivered).saturating_sub(guard);
            if start.saturating_add(guard)<end{
                crate::knowledge_audio::ordinary_expression::apply(&mut pcm,start+guard,end,rate,&q["ordinaryArtistExpression"],b)?
            }else{None}
        }else{None};
        let mut codes=Vec::new();codes.try_reserve_exact((frames-start)*channels)?;
        for i in start..frames{b.charge(channels as u64*4,0)?;
            for row in &pcm{codes.push((row[i]*8388608.).round().clamp(-8388608.,8388607.)as i32);}}
        let mut result=json!({"revision":self.source.revision(),"sampleRate":rate,"channels":channels,"frames":frames-start,
            "prefixFrames":prefix,"recalled":recalled,"splice":start,"pcm24":codes,"qualityAccepted":false});
        if harmonic{
            use crate::owned_sound_corpus::harmonic_language as music;
            let mut proof=json!({"policy":music::GOAL_POLICY,
                "scoreDigest":operative::digest("sound-harmonic-original-goal",&json!(phrase))?,"nativeScoreContextExecuted":true,
                "usesObservedFuture":false,"independentMusicalQualityAccepted":false});
            // Independent readback of the exact emitted PCM, never the flow
            // prediction, and never a future conditioning input.
            let wanted=music::FOCUS.iter().chain(music::CHANGE).copied().filter(|v|phrase.split(", ").any(|clause|clause==*v)).collect::<Vec<_>>();
            use crate::owned_sound_corpus::timbre_language as texture;
            let timbre_wanted=if timbre{texture::BANDS.iter().chain(texture::DENSITY).copied().filter(|v|phrase.split(", ").any(|clause|clause==*v)).collect::<Vec<_>>()}else{vec![]};
            if timbre{proof["timbrePolicy"]=json!(texture::GOAL_POLICY);}
            let delivered=(frames-start).min(q["stream"]["remaining"].as_u64().and_then(|n|usize::try_from(n).ok()).unwrap_or(frames-start));
            let count=delivered.checked_mul(channels).ok_or("E_LIMIT: harmonic delivery samples")?;
            let workspace=music::workspace(rate as usize)?.saturating_add(count as u64*8);
            if (!wanted.is_empty()||timbre)&&delivered>0&&workspace<=b.limits.memory_bytes&&
                music::work_bound(rate as usize,delivered,channels)?.saturating_add(count as u64*8)<=b.limits.work.saturating_sub(b.work){
                let raw=result["pcm24"].as_array().ok_or("E_SHAPE: actual harmonic delivery PCM")?;
                let mut planar=Vec::with_capacity(count);
                for ch in 0..channels{for i in 0..delivered{
                    b.charge(8,0)?;planar.push(raw[i*channels+ch].as_i64().ok_or("E_RANGE: actual harmonic delivery PCM")? as f32/8388608.);
                }}
                let mask=vec![1f32;count];let used=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
                let (observed,timbral)=music::combined(&planar,&mask,channels,delivered,0,delivered,rate as usize,b.limits.memory_bytes.saturating_sub(count as u64*8),timbre,&|work|{
                    b.check()?;let next=used.get().checked_add(work).ok_or("E_LIMIT: harmonic delivery work")?;
                    if next>remaining{return Err("E_RESOURCE_EXHAUSTED: actual harmonic delivery evidence".into());}used.set(next);Ok(())
                })?;b.charge(used.get(),0)?;
                if !wanted.is_empty(){proof["readback"]=json!({"wanted":wanted,"observed":observed,"frames":delivered,"source":"delivered-quantized-pcm24",
                    "matched":wanted.iter().filter(|x|observed.contains(x)).count()});}
                if timbre{proof["timbreReadback"]=json!({"wanted":timbre_wanted,"observed":timbral,"frames":delivered,"source":"delivered-quantized-pcm24",
                    "matched":timbre_wanted.iter().filter(|x|timbral.contains(x)).count(),"claimsInstrumentIdentity":false});}
            }
            result["harmonicGoalConditioning"]=proof;
        }
        if let Some(clock)=whole_clock{result["wholeFormClock"]=clock.receipt(whole_applied);}
            if let Some(receipt)=&role_receipt{result["originalRoleContext"]=receipt.clone();}
        if let Some(receipt)=harmonic_join_receipt{result["harmonicJoin"]=receipt;}
        if let Some(receipt)=headroom_bridge_receipt{result["headroomBridge"]=receipt;}
        if let Some((power,count))=artist_reference{
            result["artistDynamicsReference"]=json!({"policy":crate::knowledge_audio::CAUSAL_ARTIST_DYNAMICS,
                "observedFrames":count,"foldedPower":power,"usesDeliveredHistory":true,"usesFutureTarget":false});
        }
        if let Some(receipt)=section_receipt{result["sectionRelationConditioning"]=receipt;}
        controls::receipt(q,&mut result,channels,b)?;
        if let Some(mut proof)=ordinary_expression{
            let offset=dimension(&proof["measuredStart"])?.checked_sub(start).ok_or("E_CLOCK: exact measured ordinary expression offset")?;let count=dimension(&proof["measuredFrames"])?;
            if offset.checked_add(count).is_none_or(|z|z>result["delivery"]["frames"].as_u64().unwrap_or(0)as usize){return Err("E_CLOCK: exact measured ordinary expression delivery".into())}
            proof["deliveryOffset"]=json!(offset);proof["pcmSha256"]=result["delivery"]["sha256"].clone();result["ordinaryArtistExpression"]=proof;
        }
        if let Some(mut proof)=continuity_retake{
            let offset=interior_start.checked_sub(start).ok_or("E_CLOCK: selected interior Sound harmonic continuation")?;
            let delivered=dimension(&result["delivery"]["frames"])?;
            if offset.checked_add(interior_end-interior_start).is_none_or(|z|z>delivered){return Err("E_CLOCK: exact compared Sound interior was not delivered".into())}
            proof["deliveryOffset"]=json!(offset);
            proof["pcmSha256"]=result["delivery"]["sha256"].clone();
            result["harmonicContinuityRetake"]=proof;
        }
        if let Some(mut proof)=song_retake{
            let offset=interior_start.checked_sub(start).ok_or("E_CLOCK: selected original song harmonic interior")?;
            let delivered=dimension(&result["delivery"]["frames"])?;
            if offset.checked_add(interior_end-interior_start).is_none_or(|z|z>delivered){return Err("E_CLOCK: exact compared original song interior not delivered".into())}
            proof["deliveryOffset"]=json!(offset);proof["pcmSha256"]=result["delivery"]["sha256"].clone();
            result["songHarmonyRetake"]=proof;
        }
        if let Some(mut proof)=timbre_receipt{
            let offset=interior_start.checked_sub(start).ok_or("E_CLOCK: compared original timbre interior")?;
            let delivered=dimension(&result["delivery"]["frames"])?;
            if offset.checked_add(interior_end-interior_start).is_none_or(|z|z>delivered){return Err("E_CLOCK: exact compared original timbre interior not delivered".into())}
            proof["deliveryOffset"]=json!(offset);proof["pcmSha256"]=result["delivery"]["sha256"].clone();
            result["timbreRetake"]=proof;
        }
        if harmonic&&result["harmonicGoalConditioning"].get("readback").is_some(){
            if let Some(sha)=result["delivery"]["sha256"].as_str().map(str::to_owned){
                result["harmonicGoalConditioning"]["readback"]["pcmSha256"]=json!(sha);
            }
        }
        if timbre&&result["harmonicGoalConditioning"].get("timbreReadback").is_some(){
            if let Some(sha)=result["delivery"]["sha256"].as_str().map(str::to_owned){
                result["harmonicGoalConditioning"]["timbreReadback"]["pcmSha256"]=json!(sha);
            }
        }
        if let Some((_,receipt))=requested_clock{
            if receipt["policy"]==crate::owned_sound_corpus::rhythmic_clock::EMERGENT_POLICY{result["emergentRhythm"]=receipt;}
            else{result["rhythmicClock"]=receipt;}
        }
        if let Some(plan)=macro_receipt{result["acousticMacroPlan"]=plan;}
        if let Some(state)=state{let updated=state.from_delivery(&result,q,b)?;
            if let Some(outcome)=updated["body"].get("macroRealization"){result["acousticMacroRealization"]=outcome.clone();}
            result["history"]=updated;}
        if let Some(receipt)=history_receipt{result["historyConditioning"]=receipt;}
        if let Some(mut receipt)=forecast_receipt{
            if let Some(predicted)=receipt["category"].as_str().and_then(|v|v.chars().next()){
                if continued{
                    let span=prefix.min(dimension(&result["delivery"]["frames"])?);
                    if span>=2{
                        let count=span.checked_mul(channels).and_then(|n|n.checked_mul(2)).ok_or("E_LIMIT: forecast actual readback")?;
                        let bytes=count as u64*8;
                        if bytes<=b.limits.memory_bytes/4&&bytes.saturating_add(count as u64*16)<=b.limits.work.saturating_sub(b.work){
                            b.charge(bytes,0)?;
                            let mut actual=Vec::new();actual.try_reserve_exact(count)?;
                            for ch in 0..channels{
                                actual.extend(prior[ch][prefix-span..prefix].iter().map(|x|*x as f32));
                                for i in 0..span{
                                    let v=result["pcm24"][i*channels+ch].as_i64().ok_or("E_EVIDENCE: delivered forecast PCM")?;
                                    actual.push(v as f32/8388608.);
                                }
                            }
                            let valid=vec![1.;count];
                            let used=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
                            let observed=crate::owned_sound_corpus::future_plan::observed(&actual,&valid,channels,span*2,span,span,&|work|{
                                b.check()?;let next=used.get().checked_add(work).ok_or("E_LIMIT: forecast readback work")?;
                                if next>remaining{return Err("E_RESOURCE_EXHAUSTED: forecast readback".into());}used.set(next);Ok(())
                            })?;
                            b.charge(used.get(),0)?;
                            if let Some(label)=observed{receipt["actualReadback"]=json!({"actualCategory":label.to_string(),
                                "axisDistance":crate::owned_sound_corpus::future_plan::distance(predicted,label)?,
                                "measuredPrefixFrames":span,"measuredDeliveredFrames":span,"matches":predicted==label});}
                        }
                    }
                }
            }
            result["acousticForecast"]=receipt;
        }
        if !route_receipts.is_empty(){result["specialistRouteReceipts"]=json!(route_receipts);}
        b.output(&result)?;Ok(result)
    }
}


#[cfg(test)]
mod brief_tests {
    use super::*;
    #[test]
    fn sound_encoder_room_is_not_the_conditioned_context() {
        let mut program=json!({"context_encode":{"input":"text","token_input":"words","textOnly":true},
            "encoder":{"inputs":{"words":{"shape":[1,96]}}},"tokenizer":{"merges":[]}});
        assert_eq!(brief_room(&program,100).unwrap(),(94,false));
        program["tokenizer"]["merges"]=json!([[9,11]]);
        assert_eq!(brief_room(&program,100).unwrap(),(94,true));
        assert!(brief_room(&program,95).is_err());
        program["encoder"]["inputs"]["words"]["shape"]=json!([2,96]);
        assert!(brief_room(&program,100).is_err());
        program["encoder"]["inputs"]["words"]["shape"]=json!([1,2]);
        assert!(brief_room(&program,100).is_err());
    }
}
