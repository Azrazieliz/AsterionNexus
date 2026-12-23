//! Actual phrase, harmony, lyric and original-audio inspection. Navigation
//! follows retained musical event identities and their declared clocks.
use super::*;

fn musical(native:&Value)->Option<Score<'_>>{
    for(value,path,clock)in[(&native["nativeScore"]["score"],"/nativeScore/score",&native["nativeScore"]["clock"]),
        (&native["score"],"/score",&native["clock"]),(native,"",&native["clock"]) ]{
        if let Some(events)=value["events"].as_array().filter(|v|!v.is_empty()){
            if value["sections"].as_array().is_some_and(|v|v.iter().any(|row|row["phrases"].is_array())){
                return Some(Score{value,events,path,clock,ticks:events[0].get("startTick").is_some()});
            }
        }
    }None
}
fn audible(native:&Value)->bool{
    (native["mime"].as_str().is_some_and(|v|v.starts_with("audio/"))&&media::resource_id(native).is_ok())||media::resource_id(&native["audio"]).is_ok()
}
fn vocal(native:&Value)->bool{score(native).is_some_and(|score|score.value["sources"].as_array().is_some_and(|rows|rows.iter()
    .any(|row|row["vocal"]["passages"].as_array().is_some_and(|rows|!rows.is_empty()))))}
pub(super) fn panels(native:&Value)->Vec<(&'static str,&'static str)>{
    let mut result=Vec::new();if musical(native).is_some(){result.push(("phrases","Phrases and motifs"));result.push(("harmony","Harmony and voicing"));}
    if vocal(native){result.push(("lyrics","Lyrics and phrasing"));}
    if native["performance"]["units"].as_array().is_some_and(|units|!units.is_empty()){result.push(("voiceUnits","Voice phonemes and timing"));}
    if audible(native){result.push(("acoustics","Acoustic spectrum"));}result
}
pub(super) fn available(native:&Value)->bool{musical(native).is_some()||vocal(native)||audible(native)}
fn selected_panel(native:&Value,panel:&str)->Result<()>{let panel=if panel=="phonemes"{"voiceUnits"}else{panel};if !panels(native).iter().any(|(key,_)|*key==panel){return Err("E_UNAVAILABLE: actual retained musical panel".into());}Ok(())}

struct Detail<'a>{index:usize,path:String,value:&'a Value,label:String,start:f64,end:f64,mapped:bool,lyric:Option<Value>}
fn entries<'a>(native:&'a Value,kind:&str,start:usize,maximum:usize,grant:&media::Grant<'_>,c:&AtomicBool)->Result<(Vec<Detail<'a>>,usize)>{
    selected_panel(native,kind)?;let mut result=Vec::new();let mut total=0usize;let mut reservations=Vec::new();
    let mut add=|path:String,value:&'a Value,title:&str,a:f64,z:f64,mapped:bool,lyric:Option<Value>|->Result<()>{
        grant.charge(1)?;check(c)?;let index=total;total=total.checked_add(1).ok_or("E_LIMIT: musical inspection index")?;
        if index>=start&&index-start<maximum{if title.len()>65536{return Err("E_RESOURCE_EXHAUSTED: exact musical label; inspect a narrower unit".into());}
            let extent=(title.len()as u64).checked_mul(3).and_then(|n|n.checked_add(path.len()as u64+8192)).ok_or("E_LIMIT: exact musical detail extent")?;
            reservations.push(grant.hold(extent)?);result.push(Detail{index,path,value,label:title.into(),start:a,end:z,mapped,lyric});}Ok(())
    };
    if matches!(kind,"phrases"|"harmony"){
        let score=musical(native).ok_or("E_INCOMPLETE: actual hierarchical score")?;
        for(section_index,section)in score.value["sections"].as_array().ok_or("E_TYPE: musical sections")?.iter().enumerate(){
            grant.charge(1)?;for(phrase_index,phrase)in section["phrases"].as_array().ok_or("E_TYPE: actual section phrase structure")?.iter().enumerate(){
                grant.charge(1)?;let phrase_path=format!("{}/sections/{section_index}/phrases/{phrase_index}",score.path);
                if kind=="phrases"{let(a,z,mapped)=interval(&score,phrase,grant)?;let title=phrase["label"].as_str().or_else(||phrase["state"].as_str()).unwrap_or("Phrase");
                    add(phrase_path,phrase,title,a,z,mapped,None)?;
                }else{for(harmonic_index,chord)in phrase["harmony"].as_array().ok_or("E_TYPE: actual harmonic phrase trajectory")?.iter().enumerate(){
                    let(a,z,mapped)=interval(&score,chord,grant)?;let title=chord["label"].as_str().or_else(||chord["state"].as_str()).unwrap_or("Harmonic segment");
                    add(format!("{phrase_path}/harmony/{harmonic_index}"),chord,title,a,z,mapped,None)?;
                }}
            }
        }
    }else if matches!(kind,"phonemes"|"voiceUnits"){
        let performance=&native["performance"];
        let rate=performance["sampleRate"].as_u64().filter(|n|*n>0).ok_or("E_TYPE: actual vocal sample rate")?;
        let duration=performance["sampleCount"].as_u64().ok_or("E_TYPE: actual vocal sample count")?;
        let mut previous_end=0;
        for(index,unit)in performance["units"].as_array().ok_or("E_TYPE: actual vocal phoneme intervals")?.iter().enumerate(){
            let a=unit["startSample"].as_u64().filter(|n|*n>=previous_end).ok_or("E_RANGE: exact ordered vocal phonemes")?;
            let z=unit["endSample"].as_u64().filter(|n|*n>a&&*n<=duration).ok_or("E_RANGE: actual complete vocal phoneme interval")?;
            previous_end=z;
            let symbol=unit["symbol"].as_str().or_else(||unit["phone"].as_str()).ok_or("E_TYPE: actual source phoneme symbol")?;
            add(format!("/performance/units/{index}"),unit,symbol,a as f64/rate as f64,z as f64/rate as f64,true,None)?;
        }
    }else if kind=="lyrics"{
        let score=score(native).ok_or("E_INCOMPLETE: actual lyric event score")?;
        let _events=grant.hold((score.events.len()as u64).checked_mul(96).ok_or("E_LIMIT: actual vocal event index")?)?;let mut events=BTreeMap::new();
        for(index,event)in score.events.iter().enumerate(){grant.charge(1)?;let id=event["id"].as_str().or_else(||event["identity"].as_str()).ok_or("E_IDENTITY: actual lyric event identity")?;
            if events.insert(id,(index,event)).is_some(){return Err("E_IDENTITY: duplicate actual vocal event".into());}}
        for(si,source)in score.value["sources"].as_array().ok_or("E_TYPE: actual vocal sources")?.iter().enumerate(){grant.charge(1)?;
            for(pi,passage)in source["vocal"]["passages"].as_array().into_iter().flatten().enumerate(){grant.charge(1)?;
                let text=passage["text"].as_str().ok_or("E_TYPE: actual retained lyrics")?;
                for(li,lyric)in passage["lyrics"].as_array().ok_or("E_TYPE: actual literal lyric assignments")?.iter().enumerate(){
                    let id=lyric["event"].as_str().ok_or("E_IDENTITY: actual sung event")?;let(ei,event)=events.get(id).ok_or("E_INTEGRITY: lyric references an absent actual note")?;
                    if event["source"]!=source["id"]||passage["events"].as_array().is_none_or(|rows|!rows.iter().any(|value|value==id)){
                        return Err("E_INTEGRITY: lyric is detached from its actual source/passage event".into());}
                    let first=lyric["text_start"].as_u64().ok_or("E_TYPE: lyric scalar start")?;let end=lyric["text_end"].as_u64().filter(|n|*n>first).ok_or("E_RANGE: literal lyric interval")?;
                    let literal=grant.with_budget(|b|crate::operative::text::scalar_slice(text,first,end,b))?;
                    if literal.len()>65536{return Err("E_RESOURCE_EXHAUSTED: exact lyric inspection interval".into());}
                    let(a,z,mapped)=interval(&score,event,grant)?;
                    add(format!("{}/sources/{si}/vocal/passages/{pi}/lyrics/{li}",score.path),lyric,literal,a,z,mapped,
                        Some(json!({"text":literal,"start":first,"end":end,"textPath":format!("{}/sources/{si}/vocal/passages/{pi}/text",score.path),
                            "eventPath":format!("{}/events/{ei}",score.path),"event":id,"scoreClock":if mapped{"seconds"}else{"native-ticks"}})))?;
                }
            }
        }
    }else{return Err("E_TYPE: actual musical structural panel".into());}
    if total==0{return Err("E_UNAVAILABLE: this acquired score contains no applicable musical entries".into());}
    if start>=total{return Err("E_RANGE: actual musical detail page".into());}Ok((result,total))
}
fn exact_range(s:&NativeSession,snapshot:&Value,id:&str,row:&Detail<'_>,grant:&media::Grant<'_>,held:u64,c:&AtomicBool)->Result<Value>{
    if !row.mapped{return Err("E_UNAVAILABLE: score has no actual audio time correspondence".into());}
    let info=media::audio_in(grant,snapshot,&json!({"object":id,"frames":0}),c)?;let _info=grant.hold(value_memory(&[&info])?)?;
    let rate=info["sampleRate"].as_u64().filter(|n|*n>0).ok_or("E_TYPE: actual acoustic sample clock")?;let duration=info["lengthFrames"].as_u64().ok_or("E_TYPE: actual acoustic duration")?;
    if row.path.starts_with("/performance/units/"){
        let native=body(object(snapshot,id)?);
        let first=row.value["startSample"].as_u64().ok_or("E_TYPE: exact phoneme start")?;
        let end=row.value["endSample"].as_u64().ok_or("E_TYPE: exact phoneme end")?;
        if native["performance"]["sampleRate"]!=rate||native["performance"]["sampleCount"]!=duration||end<=first||end>duration{
            return Err("E_INTEGRITY: retained phoneme and decoded audio clocks differ".into());
        }
        return Ok(json!({"object":id,"revision":snapshot["revision"],"startFrame":first,"endFrame":end,"sampleRate":rate,
            "nativePath":row.path,"clockRounding":"none: exact retained voice sample clock"}));
    }
    let first=(row.start*rate as f64).floor();let last=(row.end*rate as f64).ceil();
    if !first.is_finite()||!last.is_finite()||first<0.||last>duration as f64||first>=last{return Err("E_RANGE: actual phrase falls outside retained audio".into());}
    let _=s;let _=held;
    Ok(json!({"object":id,"revision":snapshot["revision"],"startFrame":first as u64,"endFrame":last as u64,"sampleRate":rate,"nativePath":row.path,
        "clockRounding":"floor start and ceil end; at most one sample at each boundary","sourceSeconds":[row.start,row.end]}))
}
pub(super) fn inspection(s:&NativeSession,snapshot:&Value,q:&Value,grant:&media::Grant<'_>,held:u64,c:&AtomicBool)->Result<Value>{
    let id=q["object"].as_str().ok_or("E_TYPE: actual musical object")?;
    let native=body(object(snapshot,id)?);let kind=q["panel"].as_str().ok_or("E_TYPE: musical inspection panel")?;
    let index=usize::try_from(q["index"].as_u64().unwrap_or(0))?;
    let limit=if q["operation"]=="inspectionRange"{1}else{16};
    let(rows,total)=entries(native,kind,index,limit,grant,c)?;
    if q["operation"]=="inspectionRange"{return exact_range(s,snapshot,id,&rows[0],grant,held,c);}
    let mut bytes=16384u64;for row in &rows{bytes=bytes.checked_add(value_memory(&[row.value])?).and_then(|n|n.checked_add(row.label.len()as u64+row.path.len()as u64+4096)).ok_or("E_LIMIT: retained inspection page")?;}
    let _projection=grant.hold(bytes)?;
    let records=rows.iter().map(|row|json!({"index":row.index,"label":row.label,"path":row.path,"start":row.start,"end":row.end,"clock":if row.mapped{"seconds"}else{"native-ticks"},"native":row.value,"literalLyric":row.lyric})).collect::<Vec<_>>();
    Ok(json!({"object":id,"revision":snapshot["revision"],"panel":kind,"rows":records,"total":total,"next":if index+rows.len()<total{Some(index+rows.len())}else{None}}))
}

pub(super) fn request(s:&NativeSession,snapshot:&Value,q:&Value,grant:&media::Grant<'_>,held:u64,state:&mut Value,c:&AtomicBool)->Result<Value>{
    let id=q["object"].as_str().ok_or("E_TYPE: actual musical object")?;let native=body(object(snapshot,id)?);
    let operation=q["operation"].as_str().ok_or("E_TYPE: actual musical inspection operation")?;
    if operation=="spectrum"{return media::spectrum_in(grant,snapshot,q,c);}
    if operation=="acousticChannel"{
        let info=media::audio_in(grant,snapshot,&json!({"object":id,"frames":0}),c)?;
        let channel=q["channel"].as_u64().ok_or("E_TYPE: actual acoustic channel")?;if channel>=info["channels"].as_u64().unwrap_or(0){return Err("E_RANGE: actual acoustic channel".into());}
        state["musicOwner"]=json!(id);state["musicPane"]=json!("acoustics");state["musicChannel"]=json!(channel);return Ok(json!({"object":id,"channel":channel}));
    }
    let kind=q["panel"].as_str().ok_or("E_TYPE: actual musical detail kind")?;
    let index=usize::try_from(q["index"].as_u64().unwrap_or(0))?;let(rows,total)=entries(native,kind,index,1,grant,c)?;let row=&rows[0];
    let _row=grant.hold(value_memory(&[row.value])?.checked_add(row.label.len()as u64+row.path.len()as u64+16384).ok_or("E_LIMIT: musical detail retention")?)?;
    state["musicOwner"]=json!(id);state["musicPane"]=json!(kind);
    if operation=="detailPage"{state["musicDetailStart"]=json!(index);return Ok(json!({"object":id,"start":index,"count":total}));}
    if !matches!(operation,"detailSelect"|"phraseLoop"){return Err("E_UNSUPPORTED: actual musical detail action".into());}
    if q["seek"]==true||operation=="phraseLoop"{
        let range=exact_range(s,snapshot,id,row,grant,held,c)?;let rate=range["sampleRate"].as_u64().ok_or("E_TYPE: actual phrase sample rate")?;
        let start=range["startFrame"].as_u64().ok_or("E_TYPE: actual phrase sample start")?;
        state["media"]=json!(id);state["timeMs"]=json!(start*1000/rate);state["tick"]=json!(start*20/rate);
        state["mediaLoop"]=json!(operation=="phraseLoop");state["mediaRange"]=if operation=="phraseLoop"{range}else{Value::Null};state["playing"]=json!(true);
        state["mediaGeneration"]=json!(state["mediaGeneration"].as_u64().unwrap_or(0).checked_add(1).ok_or("E_LIMIT: phrase playback generation")?);
    }
    state["selected"]=json!({"object":id,"namespace":snapshot["namespace"],"revision":snapshot["revision"],"nativePath":row.path,"time":row.start});
    if matches!(kind,"phonemes"|"voiceUnits"){
        let start=row.value["startSample"].as_u64().ok_or("E_TYPE: exact vocal selection start")?;
        let end=row.value["endSample"].as_u64().ok_or("E_TYPE: exact vocal selection end")?;
        let mut hz=Value::Null;
        for knot in native["performance"]["pitch"].as_array().into_iter().flatten(){
            grant.charge(1)?;
            let sample=knot["sample"].as_u64().ok_or("E_TYPE: actual pitch anchor clock")?;
            if sample>start{break;}
            hz=knot["valueHz"].clone();
        }
        state["selected"]["vocalSampleWindow"]=json!({"start":start,"end":end,"currentRequestedHz":hz});
    }
    Ok(json!({"selection":state["selected"],"native":row.value,"literalLyric":row.lyric,"start":row.start,"end":row.end,
        "clock":if row.mapped{"seconds"}else{"native-ticks"},"playbackRange":state["mediaRange"],"revision":snapshot["revision"]}))
}

fn acoustic(s:&NativeSession,snapshot:&Value,id:&str,f:&mut Frame,r:[f32;4],grant:&media::Grant<'_>,held:u64,c:&AtomicBool)->Result<()>{
    let ui=Ui{session:s,grant,held,cancel:c};let info=media::audio_in(grant,snapshot,&json!({"object":id,"frames":0}),c)?;let _info=grant.hold(value_memory(&[&info])?)?;
    let rate=info["sampleRate"].as_u64().ok_or("E_TYPE: actual spectral clock")?;let samples=info["lengthFrames"].as_u64().filter(|n|*n>=2).ok_or("E_RANGE: actual spectral source extent")?;
    let channels=info["channels"].as_u64().ok_or("E_TYPE: actual source channels")?;
    let channel=if s.view_state["musicOwner"]==id{s.view_state["musicChannel"].as_u64().unwrap_or(0)}else{0};if channel>=channels{return Err("E_RANGE: current acoustic channel".into());}
    let now=if s.view_state["media"]==id{s.view_state["timeMs"].as_u64().unwrap_or(0).saturating_mul(rate)/1000}else{0};
    let width=1024u64;let hop=512u64;let windows=16u64;let first=(now.min(samples-2)/(hop*windows))*(hop*windows);
    let request=json!({"object":id,"startFrame":first,"windowFrames":width,"hopFrames":hop,"windows":windows,"channel":channel});
    let cache_key=crate::operative::digest("actual-musical-spectral-image/v1",&json!({"revision":snapshot["revision"],"resource":info["resource"],"request":request}))?;
    let cached=s.media_cache.borrow_mut().get(&cache_key);
    let image=if let Some(image)=cached{image}else{
        let actual=media::spectrum_in(grant,snapshot,&request,c)?;let _actual=grant.hold(value_memory(&[&actual])?)?;
        let tracks=actual["tracks"].as_array().ok_or("E_TYPE: actual spectral tracks")?;let bins=width/2+1;
        let bytes=(tracks.len()as u64).checked_mul(bins).and_then(|n|n.checked_mul(8)).ok_or("E_LIMIT: spectral image memory")?;let _pixels=grant.hold(bytes)?;
        let mut pixels=image::RgbaImage::new(u32::try_from(tracks.len())?,u32::try_from(bins)?);
        for(x,track)in tracks.iter().enumerate(){for(y,power)in track["powerPerHz"].as_array().ok_or("E_TYPE: actual spectral powers")?.iter().enumerate(){grant.charge(10)?;
            let power=power.as_f64().filter(|n|n.is_finite()&&*n>=0.).ok_or("E_NUMERIC: actual spectral power")?;
            let db=if power>0.{10.*libm::log10(power)}else{f64::NEG_INFINITY};let intensity=((db+120.)/120.).clamp(0.,1.);
            pixels.put_pixel(x as u32,bins as u32-1-y as u32,image::Rgba([(16.+210.*intensity)as u8,(25.+195.*intensity.sqrt())as u8,(30.+115.*intensity)as u8,255]));
        }}let pixels=Arc::new(pixels);s.media_cache.borrow_mut().insert(cache_key,Arc::clone(&pixels),None);pixels
    };
    let mut top=r[1];ui.text(f,r[0],top+13.,12.,&format!("Channel {} · {:.2}–{:.2} s · power/Hz",channel+1,first as f64/rate as f64,(first+(windows-1)*hop+width).min(samples)as f64/rate as f64),MUTED,r[2],Face::Sans)?;top+=24.;
    if channels>1{let button_width=(r[2]-8.)*0.5;for(next,label,x)in[(channel.checked_sub(1),"Previous channel",r[0]),((channel+1<channels).then_some(channel+1),"Next channel",r[0]+button_width+8.)]{
        if let Some(next)=next{let mut q=action(snapshot,"viewScore");q["object"]=json!(id);q["operation"]=json!("acousticChannel");q["channel"]=json!(next);ui.button(f,[x,top,button_width,26.],label,q,false)?;}}top+=34.;}
    let chart=[r[0]+38.,top,(r[2]-42.).max(1.),(r[1]+r[3]-top-28.).max(1.)];ui.blit(f,image.as_raw(),image.width(),image.height(),chart,chart)?;
    ui.text(f,r[0],top+12.,10.,&format!("{}Hz",rate/2),MUTED,36.,Face::Sans)?;ui.text(f,r[0],chart[1]+chart[3],10.,"0Hz",MUTED,36.,Face::Sans)?;
    let end=first+(u64::from(image.width())-1)*hop+width;let position=(now as f64-first as f64)/(end-first)as f64;
    if(0. ..=1.).contains(&position)&&s.view_state["media"]==id{ui.fill(f,[chart[0]+position as f32*chart[2],chart[1],1.5,chart[3]],INK)?;}
    ui.text(f,r[0],chart[1]+chart[3]+19.,11.,"Original samples · −120 to 0 dB/Hz display scale",MUTED,r[2],Face::Sans)?;Ok(())
}
pub(super) fn draw(s:&NativeSession,snapshot:&Value,id:&str,kind:&str,f:&mut Frame,r:[f32;4],grant:&media::Grant<'_>,held:u64,c:&AtomicBool)->Result<()>{
    let native=body(object(snapshot,id)?);selected_panel(native,kind)?;if kind=="acoustics"{return acoustic(s,snapshot,id,f,r,grant,held,c);}
    let start=if s.view_state["musicOwner"]==id{s.view_state["musicDetailStart"].as_u64().unwrap_or(0)as usize}else{0};
    let visible=(((r[3]-40.).max(1.)/68.)as usize).clamp(1,8);let(rows,total)=entries(native,kind,start,visible,grant,c)?;
    let held_rows=rows.iter().try_fold(16384u64,|sum,row|sum.checked_add(row.label.len()as u64+row.path.len()as u64+4096).ok_or("E_LIMIT: musical detail page memory"))?;
    let _rows=grant.hold(held_rows)?;let ui=Ui{session:s,grant,held,cancel:c};let mut top=r[1];
    for row in &rows{if top+56.>r[1]+r[3]{break;}let mut q=action(snapshot,"viewScore");q["object"]=json!(id);q["panel"]=json!(kind);q["index"]=json!(row.index);q["operation"]=json!("detailSelect");q["seek"]=json!(row.mapped&&audible(native));
        let width=if row.mapped&&audible(native){(r[2]-8.)*0.72}else{r[2]};ui.button(f,[r[0],top,width,28.],&row.label,q.clone(),false)?;
        if row.mapped&&audible(native){q["operation"]=json!("phraseLoop");ui.button(f,[r[0]+width+8.,top,(r[2]-width-8.).max(1.),28.],"Loop",q,false)?;}
        let relation=if kind=="phrases"{row.value["motif"].as_str().map(|_|" · retained motif relationship").unwrap_or("")}else if kind=="harmony"&&row.value["voicing"].is_object(){" · actual per-role voicing"}else{""};
        ui.text(f,r[0],top+47.,11.,&format!("{:.3}–{:.3} {}{}",row.start,row.end,if row.mapped{"s"}else{"ticks"},relation),MUTED,r[2],Face::Sans)?;top+=64.;
    }
    if top+28.<=r[1]+r[3]{let width=(r[2]-8.)*0.5;for(next,label,x)in[(start.checked_sub(visible),"Earlier",r[0]),((start+rows.len()<total).then_some(start+rows.len()),"More",r[0]+width+8.)]{
        if let Some(next)=next{let mut q=action(snapshot,"viewScore");q["object"]=json!(id);q["operation"]=json!("detailPage");q["panel"]=json!(kind);q["index"]=json!(next);ui.button(f,[x,top,width,26.],label,q,false)?;}}}Ok(())
}
