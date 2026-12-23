//! Actual musical event, clock and isolated-component inspection. Rectangles
//! correspond to native events; they are not decorative waveforms or notation
//! inferred from metadata. Unknown score/audio alignment stays explicit.
use super::*;
#[path="music_detail.rs"]mod detail;

struct Score<'a>{value:&'a Value,events:&'a Vec<Value>,path:&'static str,clock:&'a Value,ticks:bool}
fn score(native:&Value)->Option<Score<'_>>{
    let candidates=[(&native["score"],"/score",&native["clock"]),(&native["nativeScore"]["score"],"/nativeScore/score",&native["nativeScore"]["clock"]),(native,"",&native["clock"])];
    for(value,path,clock)in candidates{if let Some(events)=value["events"].as_array().filter(|rows|!rows.is_empty()){
        return Some(Score{value,events,path,clock,ticks:events[0].get("startTick").is_some()});}}
    None
}
fn number(value:&Value)->Result<f64>{
    let result=if let Some(value)=value.as_f64(){value}else{
        if value.as_object().is_none_or(|fields|fields.len()!=2||!fields.contains_key("numerator")||!fields.contains_key("denominator")){
            return Err("E_TYPE: actual native numeric value".into());}
        let ratio:crate::operative::contracts::Rational=serde_json::from_value(value.clone())?;ratio.validate()?;
        ratio.numerator as f64/ratio.denominator as f64};
    if !result.is_finite(){return Err("E_NUMERIC: finite native musical quantity".into());}Ok(result)
}
fn seconds(score:&Score<'_>,value:f64,grant:&media::Grant<'_>)->Result<Option<f64>>{
    if !score.ticks{return Ok(Some(value));}
    let ticks=score.clock["ticksPerBeat"].as_u64().or_else(||score.value["ticksPerBeat"].as_u64());
    let Some(ticks)=ticks.filter(|n|*n>0)else{return Ok(None);};
    if !score.clock["tempoBeatsPerMinute"].is_null(){
        let tempo=number(&score.clock["tempoBeatsPerMinute"])?;if tempo<=0.{return Err("E_RANGE: positive actual native tempo".into());}
        return Ok(Some(value*60./(tempo*ticks as f64)));
    }
    if let Some(segments)=score.clock["tempoSegments"].as_array(){
        if segments.is_empty()||segments.len()>100_000{return Err("E_LIMIT: actual native tempo map".into());}
        let mut previous=0.;let mut elapsed=0.;let mut mapped=None;
        for segment in segments{grant.charge(32)?;let start=number(&segment["startTick"])?;let end=number(&segment["endTick"])?;let tempo=number(&segment["tempoBeatsPerMinute"])?;
            if start!=previous||end<=start||tempo<=0.{return Err("E_INTEGRITY: complete ordered native tempo map".into());}
            if value>=start&&value<=end{mapped=Some(elapsed+(value-start)*60./(tempo*ticks as f64));}
            elapsed+=(end-start)*60./(tempo*ticks as f64);if !elapsed.is_finite(){return Err("E_NUMERIC: native score clock overflow".into());}previous=end;
        }
        return mapped.map(Some).ok_or_else(||"E_RANGE: event exceeds the actual native tempo map".into());
    }
    Ok(None)
}
fn interval(score:&Score<'_>,event:&Value,grant:&media::Grant<'_>)->Result<(f64,f64,bool)>{
    grant.charge(32)?;
    if event.get("startTick").is_some()!=score.ticks{return Err("E_INTEGRITY: score mixes incomparable event clocks".into());}
    let start=number(if score.ticks{&event["startTick"]}else{event.get("start").unwrap_or(&event["onset"])})?;
    let duration=number(if score.ticks{&event["durationTicks"]}else{&event["duration"]})?;
    if start<0.||duration<=0.||!(start+duration).is_finite(){return Err("E_RANGE: actual score interval".into());}
    match(seconds(score,start,grant)?,seconds(score,start+duration,grant)?){
        (Some(start),Some(end))if start.is_finite()&&end.is_finite()&&end>start=>Ok((start,end,true)),
        (None,None)=>Ok((start,start+duration,false)),_=>Err("E_INTEGRITY: inconsistent native score/audio clock".into())
    }
}
fn role(event:&Value)->&str{event["role"].as_str().or_else(||event["source"].as_str()).or_else(||event["kind"].as_str()).unwrap_or("Unpitched event")}
fn stem_id(value:&Value)->Result<&str>{value.as_str().or_else(||value["object"].as_str()).ok_or_else(||"E_TYPE: actual independent audio component".into())}
fn page(s:&NativeSession,id:&str,field:&str)->usize{if s.view_state["musicOwner"]==id{s.view_state[field].as_u64().unwrap_or(0)as usize}else{0}}
pub(super) fn available(native:&Value)->bool{score(native).is_some()||native["stems"].as_array().is_some_and(|rows|!rows.is_empty())||detail::available(native)}

/// A matched listening operation transports an existing exact phrase range
/// through the same retained study clock map as the playhead. It does not
/// infer a counterpart phrase from similar labels or note names.
pub(super) fn aligned_phrase_range(snapshot:&Value,range:&Value,from:&str,target:&str,offset:f64,grant:&media::Grant<'_>,c:&AtomicBool)->Result<Value>{
    if range.is_null(){return Ok(Value::Null);}
    if range["object"]!=from||range["revision"]!=snapshot["revision"]{return Err("E_STALE: actual phrase loop belongs to another pinned audio source".into());}
    let before=media::audio_in(grant,snapshot,&json!({"object":from,"frames":0}),c)?;let _before=grant.hold(value_memory(&[&before])?)?;
    let after=media::audio_in(grant,snapshot,&json!({"object":target,"frames":0}),c)?;let _after=grant.hold(value_memory(&[&after])?)?;
    let source_rate=before["sampleRate"].as_u64().filter(|n|*n>0).ok_or("E_TYPE: actual source loop clock")?;
    let target_rate=after["sampleRate"].as_u64().filter(|n|*n>0).ok_or("E_TYPE: actual counterpart loop clock")?;
    let first=range["startFrame"].as_u64().ok_or("E_TYPE: actual loop first sample")?;let end=range["endFrame"].as_u64().ok_or("E_TYPE: actual loop last sample")?;
    if range["sampleRate"]!=source_rate||first>=end||end>before["lengthFrames"].as_u64().unwrap_or(0){return Err("E_INTEGRITY: actual original phrase loop changed".into());}
    let anchor=range.get("anchor").filter(|row|row.is_object()).cloned().unwrap_or_else(||json!({"object":from,"revision":snapshot["revision"],
        "sampleRate":source_rate,"startFrame":first,"endFrame":end,"nativePath":range["nativePath"]}));
    let anchor_rate=anchor["sampleRate"].as_u64().filter(|n|*n>0).ok_or("E_TYPE: original counterpart loop anchor clock")?;
    let anchor_first=anchor["startFrame"].as_u64().ok_or("E_TYPE: original counterpart first sample")?;
    let anchor_end=anchor["endFrame"].as_u64().filter(|n|*n>anchor_first).ok_or("E_RANGE: original counterpart anchor interval")?;
    let prior=range["offsetFromAnchorSeconds"].as_f64().unwrap_or(0.);let offset_from_anchor=prior+offset;
    if !prior.is_finite()||!offset_from_anchor.is_finite()||anchor["revision"]!=snapshot["revision"]{
        return Err("E_INTEGRITY: original counterpart loop anchor changed".into());}
    let mapped_first=(anchor_first as f64/anchor_rate as f64+offset_from_anchor)*target_rate as f64;
    let mapped_end=(anchor_end as f64/anchor_rate as f64+offset_from_anchor)*target_rate as f64;
    if !mapped_first.is_finite()||!mapped_end.is_finite()||mapped_first<0.||mapped_first>=mapped_end||mapped_end.ceil()>after["lengthFrames"].as_u64().unwrap_or(0)as f64{
        return Err("E_RANGE: original phrase has no complete aligned counterpart interval".into());}
    Ok(json!({"object":target,"revision":snapshot["revision"],"sampleRate":target_rate,"startFrame":mapped_first.floor()as u64,"endFrame":mapped_end.ceil()as u64,
        "clockRounding":"floor start and ceil end from original anchor; at most one sample at each boundary","anchor":anchor,
        "offsetFromAnchorSeconds":offset_from_anchor,"mappedFrom":{"object":from,"sampleRate":source_rate,"startFrame":first,"endFrame":end},"offsetSeconds":offset}))
}

pub(super) fn draw(s:&NativeSession,snapshot:&Value,card:&Value,f:&mut Frame,r:[f32;4],grant:&media::Grant<'_>,held:u64,c:&AtomicBool)->Result<()>{
    let id=card["id"].as_str().ok_or("E_TYPE: musical object")?;let native=&card["native"];
    let ui=Ui{session:s,grant,held,cancel:c};let mut top=r[1];
    let has_score=score(native).is_some();let stems=native["stems"].as_array().filter(|rows|!rows.is_empty());
    if r[3]<140.{let mut q=action(snapshot,"viewScore");q["object"]=json!(id);q["operation"]=json!("menu");
        return ui.button(f,[r[0],r[1],r[2],30.],"Inspect musical structure and parts",q,false);}
    let mut panels=Vec::new();if has_score{panels.push(("score","Musical structure"));}if stems.is_some(){panels.push(("components","Isolated components"));}panels.extend(detail::panels(native));
    let default=panels.first().map(|(key,_)|*key).ok_or("E_UNAVAILABLE: actual musical inspection")?;
    let pane=if s.view_state["musicOwner"]==id{s.view_state["musicPane"].as_str().filter(|key|panels.iter().any(|(name,_)|name==key)).unwrap_or(default)}else{default};
    if panels.len()>1{let width=(r[2]-12.)*0.5;for(index,(name,title))in panels.iter().enumerate(){
        let x=r[0]+(index%2)as f32*(width+12.);let y=top+(index/2)as f32*34.;if y+28.>r[1]+r[3]{break;}
        let mut q=action(snapshot,"viewScore");q["object"]=json!(id);q["operation"]=json!("panel");q["panel"]=json!(name);
        ui.button(f,[x,y,width,28.],title,q,pane==*name)?;}top+=panels.len().div_ceil(2)as f32*34.+4.;}
    if !matches!(pane,"score"|"components"){
        if top+28.<=r[1]+r[3]{return detail::draw(s,snapshot,id,pane,f,[r[0],top,r[2],r[1]+r[3]-top],grant,held,c);}return Ok(());
    }
    let components=pane=="components";
    if let Some(score)=score(native).filter(|_|!components){
        let first=page(s,id,"scoreStart");if first>=score.events.len(){return Err("E_RANGE: native score page".into());}
        let end=first.saturating_add(128).min(score.events.len());let notes=&score.events[first..end];
        let _notes=grant.hold(32768+(notes.len()as u64)*512)?;
        let mut positions=Vec::new();positions.try_reserve_exact(notes.len())?;
        let mut low=f64::INFINITY;let mut high=f64::NEG_INFINITY;let mut start=f64::INFINITY;let mut finish=f64::NEG_INFINITY;
        // Incompatible pitch coordinates get explicit role rows. A native
        // semitone coordinate is never conflated with logarithmic frequency.
        let native_pitch=notes.iter().all(|event|event["pitch"].is_number()||event["frequency_hz"].is_null());
        let mut roles=BTreeMap::new();let mut mapped=true;
        for event in notes{check(c)?;let(a,z,seconds)=interval(&score,event,grant)?;start=start.min(a);finish=finish.max(z);mapped&=seconds;
            let pitch=if native_pitch{event["pitch"].as_f64().filter(|value|value.is_finite())}
                else{event["frequency_hz"].as_f64().filter(|value|value.is_finite()&&*value>0.).map(f64::log2)};
            if let Some(pitch)=pitch{low=low.min(pitch);high=high.max(pitch);}else{let next=roles.len();roles.entry(role(event)).or_insert(next);}
            positions.push((a,z,pitch));
        }
        let heading=format!("Events {}–{} / {} · {}",first+1,end,score.events.len(),if mapped{"seconds"}else{"native ticks"});
        ui.text(f,r[0],top+16.,13.,&heading,ACCENT,r[2],Face::Sans)?;top+=24.;
        let width=(r[2]-12.)*0.5;
        for(next,label,x)in[(first.checked_sub(128),"Previous events",r[0]),((end<score.events.len()).then_some(end),"Next events",r[0]+width+12.)]{
            if let Some(next)=next{let mut q=action(snapshot,"viewScore");q["object"]=json!(id);q["operation"]=json!("page");q["start"]=json!(next);ui.button(f,[x,top,width,28.],label,q,false)?;}}
        top+=36.;let chart=[r[0]+40.,top,r[2]-48.,(r[1]+r[3]-top-22.).clamp(24.,230.)];ui.fill(f,chart,BG)?;
        let span=finish-start;if span<=0.||!span.is_finite(){return Err("E_NUMERIC: actual score time extent".into());}
        if low.is_finite(){let label=if native_pitch{format!("{high:.1}")}else{format!("{:.0}Hz",2f64.powf(high))};ui.text(f,r[0],chart[1]+12.,10.,&label,MUTED,38.,Face::Sans)?;}
        for(index,((a,z,pitch),event))in positions.iter().zip(notes).enumerate(){
            check(c)?;let x=chart[0]+((*a-start)/span)as f32*chart[2];let width=((*z-*a)/span)as f32*chart[2];
            let y=if let Some(pitch)=pitch{chart[1]+10.+(1.-(*pitch-low)/(high-low).max(1.))as f32*(chart[3]*0.67-14.).max(1.)}
                else{chart[1]+chart[3]*0.74+(*roles.get(role(event)).ok_or("E_INTEGRITY: native score role")?as f32)/(roles.len().max(1)as f32)*chart[3]*0.2};
            let rect=[x,y,width.max(2.).min((chart[0]+chart[2]-x).max(1.)),6.];ui.fill(f,rect,if pitch.is_some(){ACCENT}else{[211,190,139]})?;
            let mut q=action(snapshot,"viewScore");q["object"]=json!(id);q["operation"]=json!("select");q["event"]=json!(first+index);q["seek"]=json!(mapped);
            let _label=grant.hold((role(event).len()as u64).checked_mul(2).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: musical event label")?)?;
            let accessible=format!("{}: {:.4}–{:.4} {}",role(event),a,z,if mapped{"seconds"}else{"ticks"});
            ui.interaction(f,[rect[0],rect[1]-4.,rect[2],14.],q,Some(("button",&accessible)))?;
        }
        if mapped&&s.view_state["media"]==id{let seconds=s.view_state["timeMs"].as_u64().unwrap_or(0)as f64/1000.;
            if seconds>=start&&seconds<=finish{ui.fill(f,[chart[0]+((seconds-start)/span)as f32*chart[2],chart[1],2.,chart[3]],INK)?;}}
        top=chart[1]+chart[3]+18.;
        if !mapped{ui.text(f,r[0],top,12.,"An audio clock correspondence is not recorded.",MUTED,r[2],Face::Sans)?;top+=18.;}
    }
    if let Some(stems)=stems.filter(|_|components){
        let first=page(s,id,"stemStart");if first>=stems.len(){return Err("E_RANGE: native component page".into());}
        let mut mix=action(snapshot,"mediaStem");mix["object"]=json!(id);mix["stem"]=Value::Null;
        if top+30.<=r[1]+r[3]{ui.button(f,[r[0],top,r[2],28.],"Hear complete mix",mix,s.view_state["media"]==id)?;top+=36.;}
        let rows=(((r[1]+r[3]-top-36.).max(0.)/34.)as usize).clamp(1,8);let end=first.saturating_add(rows).min(stems.len());
        for(index,stem)in stems.iter().enumerate().take(end).skip(first){check(c)?;let target=stem_id(stem)?;object(snapshot,target)?;
            let mut q=action(snapshot,"mediaStem");q["object"]=json!(id);q["stem"]=json!(index);
            let title=stem["label"].as_str().or_else(||stem["id"].as_str()).unwrap_or("Isolated component");
            if top+28.<=r[1]+r[3]{ui.button(f,[r[0],top,r[2],28.],title,q,s.view_state["media"]==target)?;top+=34.;}
        }
        if top+28.<=r[1]+r[3]{let width=(r[2]-12.)*0.5;
            for(next,title,x)in[(first.checked_sub(rows),"Earlier parts",r[0]),((end<stems.len()).then_some(end),"More parts",r[0]+width+12.)]{
                if let Some(next)=next{let mut q=action(snapshot,"viewScore");q["object"]=json!(id);q["operation"]=json!("page");q["stemStart"]=json!(next);ui.button(f,[x,top,width,28.],title,q,false)?;}}}
    }
    Ok(())
}

pub(super) fn request(s:&NativeSession,snapshot:&Value,q:&Value,method:&str,grant:&media::Grant<'_>,held:u64,state:&mut Value,c:&AtomicBool)->Result<Value>{
    let id=q["object"].as_str().ok_or("E_TYPE: musical object")?;let native=body(object(snapshot,id)?);
    if method=="viewScore"{
        if matches!(q["operation"].as_str(),Some("inspect"|"inspectionRange")){
            let panel=q["panel"].as_str().unwrap_or("panels");
            if panel=="panels"{
                let mut panels=Vec::new();
                if score(native).is_some(){panels.push(json!({"id":"score","label":"Musical events"}));}
                if native["stems"].as_array().is_some_and(|rows|!rows.is_empty()){panels.push(json!({"id":"components","label":"Independent audio components"}));}
                for(key,label)in detail::panels(native){if key!="acoustics"{panels.push(json!({"id":key,"label":label}));}}
                return Ok(json!({"object":id,"revision":snapshot["revision"],"panels":panels}));
            }
            if panel=="score"||panel=="components"{
                if q["operation"]!="inspect"{return Err("E_OPERATION: no structural loop range for this panel".into());}
                let index=usize::try_from(q["index"].as_u64().unwrap_or(0))?;
                let mut rows=Vec::new();let total;let mut reservations=Vec::new();
                if panel=="score"{
                    let score=score(native).ok_or("E_UNAVAILABLE: actual score")?;total=score.events.len();
                    for(i,event)in score.events.iter().enumerate().skip(index).take(16){
                        check(c)?;let(a,z,mapped)=interval(&score,event,grant)?;
                        reservations.push(grant.hold(value_memory(&[event])?.checked_add(8192).ok_or("E_LIMIT: musical event page")?)?);
                        rows.push(json!({"index":i,"label":role(event),"path":format!("{}/events/{i}",score.path),"start":a,"end":z,"clock":if mapped{"seconds"}else{"native-ticks"},"native":event}));
                    }
                }else{
                    let stems=native["stems"].as_array().ok_or("E_UNAVAILABLE: actual independent components")?;total=stems.len();
                    for(i,stem)in stems.iter().enumerate().skip(index).take(16){
                        check(c)?;grant.charge(1)?;let target=stem_id(stem)?;object(snapshot,target)?;
                        let name=stem["label"].as_str().or_else(||stem["id"].as_str()).unwrap_or("Isolated component");
                        reservations.push(grant.hold((target.len()as u64).checked_add(name.len()as u64).and_then(|n|n.checked_mul(4)).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: component inspection page")?)?);
                        rows.push(json!({"index":i,"label":name,"object":target,"sameTimeOrigin":native["sameTimeOrigin"]==true}));
                    }
                }
                if index>=total{return Err("E_RANGE: actual inspection page".into());}
                return Ok(json!({"object":id,"revision":snapshot["revision"],"panel":panel,"rows":rows,"total":total,"next":if index+rows.len()<total{Some(index+rows.len())}else{None}}));
            }
            return detail::inspection(s,snapshot,q,grant,held,c);
        }
        if matches!(q["operation"].as_str(),Some("detailPage"|"detailSelect"|"phraseLoop"|"spectrum"|"acousticChannel")){
            return detail::request(s,snapshot,q,grant,held,state,c);
        }
        if q["operation"]=="menu"{
            let mut options=Vec::new();let offset=usize::try_from(q["start"].as_u64().unwrap_or(0))?;
            let stems=native["stems"].as_array().filter(|rows|!rows.is_empty());let count=stems.map_or(0,Vec::len);
            if offset>count{return Err("E_RANGE: actual component menu page".into());}
            let mut bytes=262144u64;
            for stem in stems.into_iter().flatten().skip(offset).take(32){
                let label=stem["label"].as_str().or_else(||stem["id"].as_str()).unwrap_or("Isolated component");
                let extent=(label.len()as u64).checked_add(id.len()as u64).and_then(|n|n.checked_mul(4)).ok_or("E_LIMIT: component menu label")?;
                bytes=bytes.checked_add(extent).ok_or("E_LIMIT: component menu retention")?;grant.charge(extent+1)?;}
            let _menu=grant.hold(bytes)?;
            if score(native).is_some(){let mut request=select_action(snapshot,id);request["pane"]=json!("knowledge");options.push(json!({"label":"Inspect actual native score","request":request}));}
            for(panel,title)in detail::panels(native){let mut request=action(snapshot,"viewScore");request["object"]=json!(id);request["operation"]=json!("panel");
                request["panel"]=json!(panel);request["open"]=json!(true);options.push(json!({"label":title,"request":request}));}
            if let Some(stems)=stems{let mut request=action(snapshot,"mediaStem");request["object"]=json!(id);request["stem"]=Value::Null;
                options.push(json!({"label":"Hear complete mix","request":request}));
                for(index,stem)in stems.iter().enumerate().skip(offset).take(32){grant.charge(1)?;object(snapshot,stem_id(stem)?)?;
                    let label=stem["label"].as_str().or_else(||stem["id"].as_str()).unwrap_or("Isolated component");
                    let mut request=action(snapshot,"mediaStem");request["object"]=json!(id);request["stem"]=json!(index);
                    options.push(json!({"label":label,"request":request}));}
                for(next,label)in[(offset.checked_sub(32),"Earlier components"),((offset.saturating_add(32)<count).then_some(offset+32),"More components")]{
                    if let Some(next)=next{let mut request=action(snapshot,"viewScore");request["object"]=json!(id);request["operation"]=json!("menu");request["start"]=json!(next);
                        options.push(json!({"label":label,"request":request}));}}}
            return Ok(json!({"nativeMenu":{"title":"Actual musical structure","revision":snapshot["revision"],"options":options}}));
        }
        if q["operation"]=="panel"{
            if q["panel"]=="score"{score(native).ok_or("E_UNAVAILABLE: actual native score")?;}
            else if q["panel"]=="components"{native["stems"].as_array().filter(|rows|!rows.is_empty()).ok_or("E_UNAVAILABLE: actual independent components")?;}
            else if !detail::panels(native).iter().any(|(key,_)|q["panel"]==*key){return Err("E_TYPE: native musical panel".into());}
            if state["musicOwner"]!=id{state["scoreStart"]=json!(0);state["stemStart"]=json!(0);}
            if state["musicOwner"]!=id||state["musicPane"]!=q["panel"]{state["musicDetailStart"]=json!(0);state["musicChannel"]=json!(0);}
            state["musicOwner"]=json!(id);state["musicPane"]=q["panel"].clone();
            if q["open"]==true{state["selected"]=json!({"object":id,"namespace":snapshot["namespace"],"revision":snapshot["revision"]});state["pane"]=json!("knowledge");}
            return Ok(json!({"object":id,"panel":state["musicPane"],"revision":snapshot["revision"]}));
        }
        if q["operation"]=="page"{
            if state["musicOwner"]!=id{state["scoreStart"]=json!(0);state["stemStart"]=json!(0);}
            if let Some(start)=q["start"].as_u64(){let score=score(native).ok_or("E_UNAVAILABLE: actual native score")?;if start>=score.events.len()as u64{return Err("E_RANGE: score page".into());}state["scoreStart"]=json!(start);}
            if let Some(start)=q["stemStart"].as_u64(){let stems=native["stems"].as_array().ok_or("E_UNAVAILABLE: actual native components")?;if start>=stems.len()as u64{return Err("E_RANGE: component page".into());}state["stemStart"]=json!(start);}
            state["musicOwner"]=json!(id);return Ok(json!({"object":id,"scoreStart":state["scoreStart"],"stemStart":state["stemStart"],"revision":snapshot["revision"]}));
        }
        if q["operation"]!="select"{return Err("E_UNSUPPORTED: native score action".into());}
        let score=score(native).ok_or("E_UNAVAILABLE: actual native score")?;let index=usize::try_from(q["event"].as_u64().ok_or("E_TYPE: native event index")?)?;
        let event=score.events.get(index).ok_or("E_RANGE: actual score event")?;let(a,z,mapped)=interval(&score,event,grant)?;
        let path=format!("{}/events/{index}",score.path);
        if q["seek"]==true&&mapped&&(media::resource_id(native).is_ok()||media::resource_id(&native["audio"]).is_ok()){
            let info=media_info(s,snapshot,id,None,grant,held,c)?;
            if info["medium"]=="audio"&&info["playable"]==true{let milliseconds=(a*1000.).floor();
                if !milliseconds.is_finite()||milliseconds<0.||milliseconds>=info["durationMs"].as_u64().ok_or("E_TYPE: actual audio duration")?as f64{return Err("E_RANGE: native event audio correspondence".into());}
                state["media"]=json!(id);state["timeMs"]=json!(milliseconds as u64);state["tick"]=json!((milliseconds as u64)/50);
                state["mediaRange"]=Value::Null;
                state["mediaGeneration"]=json!(state["mediaGeneration"].as_u64().unwrap_or(0).checked_add(1).ok_or("E_LIMIT: score media generation")?);
            }
        }
        state["selected"]=json!({"object":id,"namespace":snapshot["namespace"],"revision":snapshot["revision"],"nativePath":path,"time":a});
        state["detailScroll"]=json!(0);
        let _copy=grant.hold(value_memory(&[event])?.checked_mul(2).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: actual score context")?)?;
        Ok(json!({"selection":state["selected"],"event":event,"start":a,"end":z,"clock":if mapped{"seconds"}else{"native-ticks"},"revision":snapshot["revision"]}))
    }else{
        let stems=native["stems"].as_array().filter(|rows|!rows.is_empty()).ok_or("E_UNAVAILABLE: actual independently retained audio components")?;
        let target=if q["stem"].is_null(){id}else{stem_id(stems.get(usize::try_from(q["stem"].as_u64().ok_or("E_TYPE: audio component index")?)?).ok_or("E_RANGE: audio component")?)?};
        let info=media_info(s,snapshot,target,None,grant,held,c)?;let _info=grant.hold(value_memory(&[&info])?)?;
        if info["medium"]!="audio"||info["playable"]!=true{return Err("E_TYPE: actual playable audio component".into());}
        let current=state["media"].as_str();let in_mix=current==Some(id)||current.is_some_and(|playing|stems.iter().any(|row|stem_id(row).ok()==Some(playing)));
        let time=if in_mix{
            if native["sameTimeOrigin"]!=true{return Err("E_UNAVAILABLE: component time-origin correspondence is not established".into());}
            let current_info=media_info(s,snapshot,current.ok_or("E_CONTEXT: current audio component")?,None,grant,held,c)?;
            let now=state["timeMs"].as_u64().unwrap_or(0);let duration=current_info["durationMs"].as_u64().filter(|n|*n>0).ok_or("E_TYPE: component duration")?;
            if state["mediaLoop"]==true{now%duration}else{now}
        }else{0};
        if time>=info["durationMs"].as_u64().ok_or("E_TYPE: actual component duration")?{return Err("E_RANGE: this component has no sample at the current mix position".into());}
        check(c)?;state["media"]=json!(target);state["timeMs"]=json!(time);state["tick"]=json!(time/50);state["mediaLoop"]=json!(false);state["playing"]=json!(true);
        state["mediaRange"]=Value::Null;
        state["mediaGeneration"]=json!(state["mediaGeneration"].as_u64().unwrap_or(0).checked_add(1).ok_or("E_LIMIT: component media generation")?);
        Ok(json!({"mix":id,"object":target,"timeMs":time,"independentComponent":target!=id,"revision":snapshot["revision"]}))
    }
}
