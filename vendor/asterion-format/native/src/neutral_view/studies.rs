//! A study displays its actual independently retained examples. The study
//! record is never treated as if it were an audio/image resource itself.
use super::*;
#[path="study_images.rs"]mod images;

pub(super) fn applicable(card:&Value)->bool{
    matches!(card["medium"].as_str(),Some("study"|"audio-study"|"animation-study"|"mechanism-study"|"evolution"))&&
        ["comparisons","renderPasses","boundaryComparisons","examples","demonstrations"].iter().any(|key|card["native"][*key].as_array().is_some_and(|rows|!rows.is_empty()))
}
fn examples(value:&Value)->Option<&Vec<Value>>{value["demonstrations"].as_array().filter(|rows|!rows.is_empty()).or_else(||value["examples"].as_array())}
fn count(value:&Value)->Result<usize>{
    let mut total=examples(value).map_or(0,Vec::len);
    for field in ["comparisons","renderPasses","boundaryComparisons"]{total=total.checked_add(value[field].as_array().map_or(0,Vec::len)).ok_or("E_LIMIT: native study index extent")?;}
    if total==0{return Err("E_INCOMPLETE: actual native study entries".into());}Ok(total)
}
struct Entry<'a>{left:&'a Value,right:Option<&'a Value>,pair:Option<&'a Value>,path:String,kind:&'static str}
fn entry(value:&Value,index:usize)->Result<Entry<'_>>{
    let mut offset=index;
    for(field,kind)in [("comparisons","Comparison"),("renderPasses","Rendering pass"),("boundaryComparisons","Boundary comparison")]{
        let rows=value[field].as_array();let length=rows.map_or(0,Vec::len);
        if offset<length{let pair=&rows.ok_or("E_TYPE: actual study pairs")?[offset];
            let left=pair.get("reference").or_else(||pair.get("before")).ok_or("E_INCOMPLETE: actual comparison reference")?;
            let right=pair.get("generated").or_else(||pair.get("after"));
            if field!="renderPasses"&&right.is_none(){return Err("E_INCOMPLETE: actual comparison construction".into());}
            return Ok(Entry{left,right,pair:Some(pair),path:format!("/{field}/{offset}"),kind});
        }offset-=length;
    }
    let field=if value["demonstrations"].as_array().is_some_and(|rows|!rows.is_empty()){"demonstrations"}else{"examples"};
    Ok(Entry{left:examples(value).and_then(|rows|rows.get(offset)).ok_or("E_RANGE: native study entry")?,right:None,pair:None,path:format!("/{field}/{offset}"),kind:"Example"})
}
fn identity<'a>(reference:&'a Value,snapshot:&Value)->Result<&'a str>{
    if reference.get("namespace").is_some_and(|value|value!=&snapshot["namespace"])||reference.get("revision").is_some_and(|value|value!=&snapshot["revision"]){
        return Err("E_SCOPE: study reference needs its own exact granted native view".into());
    }
    reference.as_str().or_else(||reference["object"].as_str()).ok_or_else(||"E_TYPE: actual study object reference".into())
}
fn selected_index(s:&NativeSession,id:&str)->usize{
    if s.view_state["studyOwner"]==id{s.view_state["studyIndex"].as_u64().unwrap_or(0)as usize}else{0}
}
fn audio(card:&Value)->bool{card["medium"]=="audio"||card["native"]["mime"].as_str().is_some_and(|value|value.starts_with("audio/"))}
fn aligned_offset(pair:&Value)->Result<Option<f64>>{
    let Some(value)=pair["alignment"].get("offsetSeconds")else{return Ok(None);};
    let seconds=if let Some(seconds)=value.as_f64(){seconds}else{
        let ratio:crate::operative::contracts::Rational=serde_json::from_value(value.clone())?;ratio.validate()?;ratio.numerator as f64/ratio.denominator as f64};
    if !seconds.is_finite()||seconds.abs()>9_007_199_254_740.{return Err("E_RANGE: native comparison clock alignment".into());}Ok(Some(seconds))
}
// Motion comparison uses the intersection of two signed original elapsed
// clocks. Never wrap one side independently, infer an offset, or resample a
// clip to make it look aligned. This view operates on native millisecond
// display times, not on the precision of the original motion equations.
fn animation_offset_ms(pair:&Value)->Result<Option<i64>>{
    let Some(value)=pair["alignment"].get("offsetSeconds")else{return Ok(None);};
    if let Some(seconds)=value.as_f64(){
        let millis=seconds*1000.;
        if !millis.is_finite()||millis.fract()!=0.||millis.abs()>f64::from(u32::MAX)*50.{
            return Err("E_CLOCK: Motion comparison needs a representable millisecond alignment".into());
        }
        return Ok(Some(millis as i64));
    }
    let ratio:crate::operative::contracts::Rational=serde_json::from_value(value.clone())?;ratio.validate()?;
    let numerator=i128::from(ratio.numerator)*1000;
    let denominator=i128::from(ratio.denominator);
    if numerator%denominator!=0{return Err("E_CLOCK: Motion comparison needs a representable millisecond alignment".into());}
    let millis=i64::try_from(numerator/denominator)?;
    if millis.unsigned_abs()>u64::from(u32::MAX)*50{return Err("E_RANGE: Motion comparison alignment".into());}
    Ok(Some(millis))
}
fn animation_overlap(left:u64,right:u64,offset:i64)->Result<[u64;3]>{
    let offset=i128::from(offset);
    let from=0.max(-offset);
    let until=i128::from(left).min(i128::from(right)-offset);
    if from>=until{return Err("E_RANGE: signed Motion clips do not overlap".into());}
    let length=u64::try_from(until-from)?;
    if length>u64::from(u32::MAX)*50{return Err("E_LIMIT: shared Motion comparison transport clock".into());}
    Ok([u64::try_from(from)?,u64::try_from(from+offset)?,length])
}
fn sequence_comparison(snapshot:&Value,card:&Value,pair:&Value)->bool{
    card["medium"]=="animation-study"||
        (card["medium"]=="evolution"&&snapshot["profile"]=="E04"&&pair["matchedStudy"].is_object()&&
         pair["before"].is_object()&&pair["after"].is_object()&&pair["alignment"]["offsetSeconds"].as_f64()==Some(0.))
}
fn active_pair<'a>(state:&'a Value,snapshot:&Value,id:&str,index:usize,left:&str,right:&str)->Option<&'a Value>{
    let pair=&state["animationStudyPair"];
    (pair["study"]==id&&pair["index"].as_u64()==Some(index as u64)&&pair["revision"]==snapshot["revision"]&&
        pair["namespace"]==snapshot["namespace"]&&pair["reference"]==left&&pair["candidate"]==right&&state["media"]==left).then_some(pair)
}
fn pair_position(state:&Value,duration:u64)->Result<u64>{
    if duration==0{return Err("E_INVARIANT: empty active Motion comparison clock".into());}
    Ok(state["timeMs"].as_u64().unwrap_or(0)%duration)
}
fn animation_request(s:&NativeSession,snapshot:&Value,q:&Value,study:&str,index:usize,left:&str,right:&str,
    pair:&Value,grant:&media::Grant<'_>,held:u64,state:&mut Value,c:&AtomicBool)->Result<Value>{
    if left==right{return Err("E_BINDING: Motion study needs two distinct retained outputs".into());}
    let offset=animation_offset_ms(pair)?.ok_or("E_UNAVAILABLE: no original alignment between these Motion clocks")?;
    let duration=|id:&str|->Result<u64>{
        let info=media_info(s,snapshot,id,None,grant,held,c)?;
        let _info=grant.hold(value_memory(&[&info])?)?;
        // This is the actual 2D playback/compare path, not mesh sampling
        // or a generic promise that every video format has a native player.
        if info["playable"]!=true||info["medium"]!="animation"||!info["animation"].is_null(){
            return Err("E_CAPABILITY: Motion study needs actual independent native raster animations".into());
        }
        info["durationMs"].as_u64().filter(|n|*n>0).ok_or("E_TYPE: actual Motion animation duration".into())
    };
    let [a,z,length]=animation_overlap(duration(left)?,duration(right)?,offset)?;
    let active=active_pair(state,snapshot,study,index,left,right).is_some();
    let position=if active{pair_position(state,length)?}else{0};
    let (time,playing)=match q["command"].as_str(){
        Some("play")=>(position,true),Some("pause") if active=>(position,false),
        Some("seek")=>{
            let time=q["milliseconds"].as_u64().filter(|n|*n<length&&*n<=u64::from(u32::MAX)*50)
                .ok_or("E_RANGE: Motion comparison seek is outside the shared clock")?;
            (time,active&&state["playing"]==true)
        },
        _=>return Err("E_TYPE: native Motion comparison transport command".into()),
    };
    let generation=state["mediaGeneration"].as_u64().unwrap_or(0).checked_add(1).ok_or("E_LIMIT: comparison media generation")?;
    check(c)?;state["studyOwner"]=json!(study);state["studyIndex"]=json!(index);state["studyMode"]=json!("sources");
    state["media"]=json!(left);state["timeMs"]=json!(time);state["tick"]=json!(time/50);
    state["playing"]=json!(playing);state["mediaLoop"]=json!(true);state["mediaGeneration"]=json!(generation);
    state["mediaRange"]=Value::Null;state["animation"]=Value::Null;state["animationStart"]=Value::Null;
    state["animationStudyPair"]=json!({"study":study,"index":index,"reference":left,"candidate":right,
        "referenceStartMs":a,"candidateStartMs":z,"durationMs":length,"alignmentOffsetMs":offset,
        "namespace":snapshot["namespace"],"revision":snapshot["revision"]});
    Ok(json!({"study":study,"index":index,"timeMs":time,"durationMs":length,"playing":playing,
        "referenceTimeMs":a.checked_add(time).ok_or("E_LIMIT: native reference phase")?,
        "candidateTimeMs":z.checked_add(time).ok_or("E_LIMIT: native candidate phase")?,
        "revision":snapshot["revision"]}))
}
fn child(s:&NativeSession,snapshot:&Value,reference:&Value,f:&mut Frame,r:[f32;4],expanded:bool,depth:usize,
    grant:&media::Grant<'_>,held:u64,c:&AtomicBool,caption:&str,pair:Option<(usize,&str,bool,&str)>,sample:Option<u64>)->Result<()>{
    let id=identity(reference,snapshot)?;let mut card=card_for(snapshot,id,grant)?;
    let _projection=grant.hold(images::project_card(&mut card,reference,grant)?)?;
    let bytes=value_memory(&[&card])?;let _card=grant.hold(bytes)?;let retained=held.checked_add(bytes).ok_or("E_LIMIT: study child retention")?;
    let ui=Ui{session:s,grant,held:retained,cancel:c};
    let title=reference["label"].as_str().or_else(||card["title"].as_str()).filter(|value|!value.is_empty()).unwrap_or(caption);
    ui.text(f,r[0],r[1]+18.,16.,caption,ACCENT,r[2],Face::Sans)?;
    let mut select=select_action(snapshot,id);if let Some(path)=reference["nativePath"].as_str(){select["nativePath"]=json!(path);}
    ui.button(f,[r[0],r[1]+26.,r[2],30.],title,select,false)?;
    let mut top=r[1]+66.;
    if let Some((index,side,aligned,study))=pair.filter(|_|audio(&card)){
        let mut listen=action(snapshot,"mediaCompare");listen["object"]=json!(study);listen["index"]=json!(index);listen["side"]=json!(side);
        listen["matchTime"]=json!(false);
        ui.button(f,[r[0],top,r[2]*0.48,30.],"Listen",listen.clone(),s.view_state["media"]==id&&s.view_state["playing"]==true)?;
        if aligned{listen["matchTime"]=json!(true);ui.button(f,[r[0]+r[2]*0.52,top,r[2]*0.48,30.],"Compare here",listen,false)?;}
        top+=40.;
    }
    if r[1]+r[3]-top>=if audio(&card){120.}else{32.}{
        let content=[r[0],top,r[2],r[1]+r[3]-top];
        if let Some(sample)=sample{draw_image_linked(s,snapshot,&card,f,content,expanded,grant,retained,c,None,Some(sample))?;}
        else{draw_content_at(s,snapshot,&card,f,content,expanded,depth+1,grant,retained,c)?;}
    }
    Ok(())
}
pub(super) fn draw(s:&NativeSession,snapshot:&Value,card:&Value,f:&mut Frame,r:[f32;4],expanded:bool,depth:usize,
    grant:&media::Grant<'_>,held:u64,c:&AtomicBool)->Result<()>{
    check(c)?;grant.charge(1)?;
    let id=card["id"].as_str().ok_or("E_TYPE: study identity")?;let value=&card["native"];let total=count(value)?;
    let index=selected_index(s,id);let selected=entry(value,index)?;let ui=Ui{session:s,grant,held,cancel:c};
    if r[2]<220.||r[3]<155.{return ui.button(f,[r[0],r[1],r[2],34.],"Open actual study",select_action(snapshot,id),false);}
    let width=(r[2]-96.)*0.5;
    for(next,title,x)in[(index.checked_sub(1),"Previous",r[0]),(index.checked_add(1).filter(|next|*next<total),"Next",r[0]+r[2]-width)]{
        if let Some(next)=next{let mut q=action(snapshot,"viewStudy");q["object"]=json!(id);q["index"]=json!(next);ui.button(f,[x,r[1],width,30.],title,q,false)?;}
    }
    ui.text(f,r[0]+width+8.,r[1]+20.,13.,&format!("{} / {}",index+1,total),MUTED,80.,Face::Sans)?;
    let mut top=r[1]+42.;
    let heading=selected.pair.and_then(|pair|pair["label"].as_str().or_else(||pair["title"].as_str())).unwrap_or(selected.kind);
    let mut select=select_action(snapshot,id);select["nativePath"]=json!(selected.path);
    ui.button(f,[r[0],top,r[2],28.],heading,select,false)?;top+=36.;
    if let Some(brief)=selected.pair.and_then(|pair|pair["description"].as_str()).or_else(||value["brief"].as_str()).or_else(||value["description"].as_str()){
        top+=ui.paragraph(f,[r[0],top,r[2],44.],brief,13.,INK)?.min(44.)+10.;
    }
    if selected.right.is_some()&&selected.pair.is_some_and(|pair|pair["alignment"]["imageRegistration"].is_object()){
        let width=(r[2]-16.)/3.;
        for(position,mode,title)in[(0,"sources","Sources"),(1,"overlay","Registered overlay"),(2,"difference","Registered difference")]{
            let mut q=action(snapshot,"viewStudy");q["object"]=json!(id);q["index"]=json!(index);q["mode"]=json!(mode);
            ui.button(f,[r[0]+position as f32*(width+8.),top,width,28.],title,q,s.view_state["studyOwner"]==id&&s.view_state["studyMode"]==mode)?;
        }top+=36.;
        if s.view_state["studyOwner"]==id&&matches!(s.view_state["studyMode"].as_str(),Some("overlay"|"difference")){
            return images::draw(s,snapshot,&selected,id,index,f,[r[0],top,r[2],(r[1]+r[3]-top).max(1.)],grant,held,c);
        }
    }
    let mut samples=[None,None];
    if let (Some(right),Some(pair))=(selected.right,selected.pair){
        if sequence_comparison(snapshot,card,pair)&&pair["alignment"].get("offsetSeconds").is_some(){
            let (left,right)=(identity(selected.left,snapshot)?,identity(right,snapshot)?);
            let active=active_pair(&s.view_state,snapshot,id,index,left,right);
            let playing=active.is_some()&&s.view_state["playing"]==true;
            let mut request=action(snapshot,"viewStudy");request["object"]=json!(id);request["index"]=json!(index);
            request["operation"]=json!("animation-compare");request["command"]=json!(if playing{"pause"}else{"play"});
            let width=(r[2]-16.)/3.;
            ui.button(f,[r[0],top,width,28.],if playing{"Pause pair"}else{"Play pair"},request.clone(),false)?;
            if let Some(active)=active{
                let duration=active["durationMs"].as_u64().ok_or("E_INVARIANT: actual comparison extent")?;
                let time=pair_position(&s.view_state,duration)?;
                for (i,key) in ["referenceStartMs","candidateStartMs"].into_iter().enumerate(){
                    samples[i]=Some(active[key].as_u64().and_then(|start|start.checked_add(time))
                        .ok_or("E_INVARIANT: actual comparison sample clock")?);
                }
                request["command"]=json!("seek");
                for (i,label,time) in [(1,"Back 50 ms",time.saturating_sub(50)),(2,"Next 50 ms",time.saturating_add(50).min(duration-1))]{
                    request["milliseconds"]=json!(time);
                    ui.button(f,[r[0]+i as f32*(width+8.),top,width,28.],label,request.clone(),false)?;
                }
                top+=36.;
                ui.text(f,r[0],top+15.,13.,&format!("{} / {} ms, paired source time",time,duration),MUTED,r[2],Face::Sans)?;
                top+=22.;
                // Native interaction cells expose a bounded scrub surface;
                // direct seek accepts any display millisecond in the overlap.
                let cells=duration.min(12);
                let width=r[2]/cells as f32;
                for i in 0..cells{
                    let seek=(u128::from(duration-1)*u128::from(i)/u128::from(cells.saturating_sub(1).max(1)))as u64;
                    request["milliseconds"]=json!(seek);
                    let x=r[0]+i as f32*width;
                    let label=format!("Seek {seek} ms");
                    ui.fill(f,[x,top,(width-2.).max(1.),8.],if seek<=time{ACCENT}else{MUTED})?;
                    ui.interaction(f,[x,top,width,24.],request.clone(),Some(("button",&label)))?;
                }
                top+=28.;
            }else{top+=36.;}
        }
    }
    let remaining=(r[1]+r[3]-top).max(1.);
    if let Some(right)=selected.right{
        let aligned=selected.pair.map(aligned_offset).transpose()?.flatten().is_some();
        let pair=if r[2]>=680.{[[r[0],top,(r[2]-20.)*0.5,remaining],[r[0]+(r[2]+20.)*0.5,top,(r[2]-20.)*0.5,remaining]]}
            else{[[r[0],top,r[2],(remaining-20.)*0.5],[r[0],top+(remaining+20.)*0.5,r[2],(remaining-20.)*0.5]]};
        child(s,snapshot,selected.left,f,pair[0],expanded,depth,grant,held,c,"Reference",Some((index,"reference",aligned,id)),samples[0])?;
        child(s,snapshot,right,f,pair[1],expanded,depth,grant,held,c,"Construction",Some((index,"candidate",aligned,id)),samples[1])?;
    }else{child(s,snapshot,selected.left,f,[r[0],top,r[2],remaining],expanded,depth,grant,held,c,"Actual example",None,None)?;}
    Ok(())
}
pub(super) fn request(s:&NativeSession,snapshot:&Value,q:&Value,method:&str,grant:&media::Grant<'_>,held:u64,state:&mut Value,c:&AtomicBool)->Result<Value>{
    let id=q["object"].as_str().ok_or("E_TYPE: selected study")?;let card=card_for(snapshot,id,grant)?;
    let bytes=value_memory(&[&card])?;let _card=grant.hold(bytes)?;let held=held.checked_add(bytes).ok_or("E_LIMIT: study request retention")?;
    if !applicable(&card){return Err("E_TYPE: this native object is not an operative study".into());}
    let index=usize::try_from(q["index"].as_u64().ok_or("E_TYPE: actual study entry index")?)?;let total=count(&card["native"])?;
    if index>=total{return Err("E_RANGE: actual native study entry".into());}let selected=entry(&card["native"],index)?;
    let left=identity(selected.left,snapshot)?;
    if method=="viewStudy"{
        // Resolve selected examples before exposing a new view state. Broken
        // references and absent authority never become a blank demonstration.
        object(snapshot,left)?;if let Some(right)=selected.right{object(snapshot,identity(right,snapshot)?)?;}
        if q["operation"]=="point"{return images::pick(s,snapshot,&selected,id,index,q,grant,held,state,c);}
        if q["operation"]=="animation-compare"{
            if !selected.pair.is_some_and(|pair|sequence_comparison(snapshot,&card,pair)){
                return Err("E_SCOPE: paired Motion transport is confined to actual animation studies".into());
            }
            let candidate=selected.right.ok_or("E_TYPE: two actual Motion study outputs")?;
            for reference in [selected.left,candidate]{
                if reference.get("projection").is_some()||reference.get("nativePath").is_some(){
                    return Err("E_SCOPE: Motion comparison requires the actual complete animation timelines".into());
                }
            }
            let right=identity(candidate,snapshot)?;
            return animation_request(s,snapshot,q,id,index,left,right,selected.pair.ok_or("E_TYPE: actual Motion comparison")?,grant,held,state,c);
        }
        if state["animationStudyPair"].is_object()&&(state["studyOwner"]!=id||state["studyIndex"].as_u64()!=Some(index as u64)){
            state["animationStudyPair"]=Value::Null;state["playing"]=json!(false);
        }
        if let Some(mode)=q["mode"].as_str(){
            if !matches!(mode,"sources"|"overlay"|"difference"){return Err("E_TYPE: actual study display mode".into());}
            if mode!="sources"{images::registration(snapshot,&selected,grant)?;}
            state["studyMode"]=json!(mode);
        }else if state["studyOwner"]!=id||state["studyIndex"].as_u64()!=Some(index as u64){state["studyMode"]=json!("sources");}
        state["studyOwner"]=json!(id);state["studyIndex"]=json!(index);state["detailScroll"]=json!(0);
        return Ok(json!({"study":id,"index":index,"count":total,"reference":left,"candidate":selected.right.map(|value|identity(value,snapshot)).transpose()?,"revision":snapshot["revision"]}));
    }
    let right=identity(selected.right.ok_or("E_TYPE: paired audio comparison required")?,snapshot)?;
    let target=match q["side"].as_str(){Some("reference")=>left,Some("candidate")=>right,_=>return Err("E_TYPE: native comparison side".into())};
    let info=media_info(s,snapshot,target,None,grant,held,c)?;let _info=grant.hold(value_memory(&[&info])?)?;
    if info["playable"]!=true||info["medium"]!="audio"{return Err("E_CAPABILITY: actual playable comparison audio required".into());}
    let mut time=0u64;let mut phrase_range=Value::Null;
    if q["matchTime"]==true{
        let offset=aligned_offset(selected.pair.ok_or("E_TYPE: actual comparison pair")?)?.ok_or("E_UNAVAILABLE: no actual correspondence between these audio clocks")?;
        let from=state["media"].as_str().ok_or("E_CONTEXT: play one of the paired sources before matching its position")?;
        if from!=left&&from!=right{return Err("E_CONTEXT: current audio is outside the selected pair".into());}
        let source=media_info(s,snapshot,from,None,grant,held,c)?;let _source=grant.hold(value_memory(&[&source])?)?;
        let duration=source["durationMs"].as_u64().filter(|n|*n>0).ok_or("E_TYPE: actual source duration")?;
        let current=state["timeMs"].as_u64().unwrap_or(0);
        let current=if state["mediaLoop"]==true{current%duration}else{current};
        if current>=duration{return Err("E_RANGE: current comparison position is beyond its source".into());}
        let mapped=current as f64+if from==target{0.}else if target==right{offset*1000.}else{-offset*1000.};
        if !mapped.is_finite()||mapped<0.||mapped>=info["durationMs"].as_u64().ok_or("E_TYPE: actual comparison duration")?as f64{
            return Err("E_RANGE: current source interval has no aligned counterpart".into());
        }time=mapped.floor()as u64;
        phrase_range=music::aligned_phrase_range(snapshot,&state["mediaRange"],from,target,
            if from==target{0.}else if target==right{offset}else{-offset},grant,c)?;
    }
    let generation=state["mediaGeneration"].as_u64().unwrap_or(0).checked_add(1).ok_or("E_LIMIT: comparison media generation")?;
    check(c)?;state["animationStudyPair"]=Value::Null;
    state["media"]=json!(target);state["timeMs"]=json!(time);state["tick"]=json!(time/50);
    state["mediaGeneration"]=json!(generation);state["mediaLoop"]=json!(phrase_range.is_object()&&state["mediaLoop"]==true);
    state["mediaRange"]=phrase_range;state["playing"]=json!(true);
    state["studyOwner"]=json!(id);state["studyIndex"]=json!(index);
    Ok(json!({"study":id,"index":index,"object":target,"timeMs":time,"aligned":q["matchTime"]==true,"playbackRange":state["mediaRange"],"revision":snapshot["revision"]}))
}
