//! Contextual retained long planar E04 correction. The actual signed window
//! producer performs all latent reopening, sample protection and Motion solves.
//! UI never reconstructs a new animation from the conventional preview.
use super::*;
use operative::tasks::TaskSpec;

struct Planar<'a>{
    native:&'a Value, body:&'a Value,state:&'a Value,construction:&'a str,
    resource:&'a str,operation:&'a str,format:&'a str,frames:usize,width:usize,height:usize,
    duration:operative::contracts::Rational,physical:bool,motion:bool,
}
fn exact_planar_export(format:&str,mime:&Value)->bool{
    match format{"apng"=>mime=="image/apng","mov"=>mime=="video/quicktime","ugoira"=>mime=="application/zip",_=>false}
}
fn extent(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().filter(|n|*n>0).ok_or("E_TYPE: actual positive planar extent")?)?)}
fn interval(q:&Value,frames:usize)->Result<(usize,usize)>{
    let first=usize::try_from(q["firstFrame"].as_u64().ok_or("E_TYPE: selected first native frame")?)?;
    let end=extent(&q["lastFrameExclusive"])?;
    if first>=end||end>frames{return Err("E_RANGE: exact bounded planar frame interval".into());}Ok((first,end))
}
fn clock(state:&Value,frames:usize)->Result<operative::contracts::Rational>{
    let delay:operative::contracts::Rational=serde_json::from_value(state["delay"].clone())?;
    delay.validate()?;if delay.numerator<=0{return Err("E_RANGE: actual positive retained frame clock".into());}
    operative::contracts::Rational::new(delay.numerator.checked_mul(i64::try_from(frames)?).ok_or("E_LIMIT: planar duration")?,delay.denominator)
}
fn actual_windows<'a>(state:&'a Value,count:usize,b:&mut Budget<'_>)->Result<&'a Vec<Value>>{
    // Signature and byte-range reopening happen in the owned producer.
    let rows=state["nativeWindows"].as_array().filter(|v|!v.is_empty()).ok_or("E_INTEGRITY: actual signed native window chain")?;
    let mut offset=0usize;
    for row in rows{
        b.charge(1,0)?;
        if row["firstFrame"].as_u64()!=Some(offset as u64)||!row["id"].is_string()||
            !row["sampleDigest"].as_str().is_some_and(|s|s.len()==64)||!row["sha256"].as_str().is_some_and(|s|s.len()==64)||
            !row["latentClock"]["byteRange"].as_array().is_some_and(|v|v.len()==2){
            return Err("E_INTEGRITY: actual retained native latent/sample range".into());
        }
        offset=offset.checked_add(extent(&row["frameCount"])?).ok_or("E_LIMIT: exact retained window extent")?;
    }
    if offset!=count{return Err("E_INTEGRITY: complete native window coverage".into());}
    Ok(rows)
}
fn point(scope:&Planar<'_>,region:&str,index:usize,frame:usize,b:&mut Budget<'_>)->Result<Value>{
    let artwork=&scope.body["motionConstruction"]["artwork"];
    let rows=artwork["regions"].as_array().ok_or("E_INTEGRITY: actual retained Motion regions")?;
    b.charge(rows.len()as u64+1,0)?;
    let row=rows.iter().find(|row|row["id"]==region).ok_or("E_REFERENT: native Motion region")?;
    if row["points"].as_array().is_none_or(|v|index>=v.len()){return Err("E_RANGE: actual region point".into());}
    let offset=usize::try_from(row["pointOffset"].as_u64().ok_or("E_INTEGRITY: actual point offset")?)?;
    let global=offset.checked_add(index).ok_or("E_LIMIT: actual point index")?;
    let pose=scope.body["motionConstruction"]["solved"]["frames"].get(frame).ok_or("E_RANGE: actual solved frame")?;
    let position=pose["points"].get(global).and_then(Value::as_array).filter(|v|v.len()==2).ok_or("E_INTEGRITY: actual point position")?;
    let start=global.checked_mul(2).ok_or("E_LIMIT: native velocity index")?;
    let velocity=pose["velocity"].as_array().and_then(|v|v.get(start..start.checked_add(2)?)).ok_or("E_INTEGRITY: actual point velocity")?;
    if position.iter().chain(velocity).any(|v|v.as_f64().is_none_or(|n|!n.is_finite())){return Err("E_INTEGRITY: finite actual Motion coordinates".into());}
    let anchor=row["anchors"].as_array().is_some_and(|v|v.iter().any(|v|v.as_u64()==Some(index as u64)));
    let actuators=artwork["dynamics"]["correctionActuators"].as_array();
    let actuator=actuators.and_then(|rows|rows.iter().find(|row|row["region"]==region&&row["point"]==index as u64));
    let eligible=!anchor&&(!scope.physical||actuator.is_some());
    let result=json!({"region":region,"point":index,"frame":frame,"position":position,"velocity":velocity,
        "anchor":anchor,"selectable":eligible,"physical":scope.physical,"actuator":actuator.map(|row|json!({
            "maximumForce":row["maximumForce"],"forceUnit":row["forceUnit"],"positionTolerance":row["positionTolerance"],"velocityTolerance":row["velocityTolerance"]}))});
    b.output(&result)?;Ok(result)
}
impl NativeSession{
    fn long_planar_scope<'a>(&'a self,id:&str,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Planar<'a>>{
        let record=self.generated.get(id).ok_or("E_REFERENT: actual retained long planar animation")?;let native=&record["payload"];
        if record["type"]!="media:animation"||native["role"]!="executable.results"||native["native2D"]!=true||native["complete"]!=true{
            return Err("E_SCOPE: complete locally retained planar animation".into());
        }
        let construction=operative::field(native,"construction")?;let resource=operative::field(native,"resource")?;
        let row=self.generated.get(construction).ok_or("E_INCOMPLETE: actual retained planar construction")?;
        let body=&row["payload"];let state=&body["animationSourceState"];
        if row["type"]!="owned:E04-construction"||state["schema"]!="asterion.native-planar-animation-source/1"||!state["motionBound"].is_boolean(){
            return Err("E_SCOPE: actual retained long planar state".into());
        }
        let operation=operative::field(state,"operation")?;
        if !operation.starts_with("produce/planar-animation-task/"){return Err("E_SCOPE: exact long planar task producer".into());}
        let frames=extent(&native["frameCount"])?;let width=extent(&native["width"])?;let height=extent(&native["height"])?;
        if state["frameCount"]!=frames as u64||state["extent"]!=json!([height,width])||
            state["editable"].as_array().is_none_or(|v|Some(v.len())!=width.checked_mul(height))||
            body["frameJournal"].as_array().is_none_or(|v|v.len()!=frames){
            return Err("E_INTEGRITY: retained planar presentation or editable extent".into());
        }
        let duration=clock(state,frames)?;
        let info=self.resource_info_bounded(resource,b)?;
        if info["construction"]!=construction||info["mime"]!=native["mime"]||!self.artifacts.contains_key(resource){return Err("E_INTEGRITY: actual planar output resource".into());}
        for(identity,body)in [(id,native),(construction,body),(resource,&info)]{
            self.retained_output_right(identity,body,"local")?;self.check_output_retention(&body["consumption"],"local",cancel)?;
        }
        let mut exports=native["exports"].as_array().ok_or("E_INTEGRITY: actual planar export")?.iter().filter(|row|row["resource"]==resource);
        let format=operative::field(exports.next().ok_or("E_INTEGRITY: actual planar output export")?,"format")?;
        if exports.next().is_some()||!exact_planar_export(format,&info["mime"]){return Err("E_INTEGRITY: admitted retained planar export".into());}
        let motion=state["motionBound"]==true;let solved=&body["motionConstruction"]["solved"];
        if motion&&(body["motionVerification"]["complete"]!=true||body["motionVerification"]["coherent"]!=true||
            solved["converged"]!=true||solved["frames"].as_array().is_none_or(|rows|rows.len()!=frames.saturating_add(1))){
            return Err("E_INTEGRITY: complete verified retained Motion trajectory".into());
        }
        let physical=!solved["nativeMechanicalCycle"].is_null();
        Ok(Planar{native,body,state,construction,resource,operation,format,frames,width,height,duration,physical,motion})
    }
    fn long_planar_preview(&self,scope:&Planar<'_>,frame:usize,edge:usize,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        if frame>=scope.frames||edge==0||edge>256{return Err("E_RANGE: exact retained planar frame/preview".into());}
        let row=&scope.body["frameJournal"][frame];
        if row["index"]!=frame as u64||row["duration"]!=scope.state["delay"]{return Err("E_INTEGRITY: actual retained planar frame clock".into());}
        let name=operative::field(row,"name")?;
        let prefix=format!("{}@{}/",self.source.namespace(),self.source.revision());
        let id=name.strip_prefix(&prefix).ok_or("E_INTEGRITY: actual retained frame namespace/revision")?;
        let info=self.resource_info_bounded(id,b)?;
        if info["sha256"]!=row["sha256"]||info["mime"]!="image/png"||info["construction"]!=scope.construction||
            !self.artifacts.contains_key(id){return Err("E_INTEGRITY: actual signed planar frame resource".into());}
        self.retained_output_right(id,&info,"local")?;self.check_output_retention(&info["consumption"],"local",cancel)?;
        self.retained_journal_preview(id,&info,frame,[scope.width,scope.height],edge,b)
    }
    // Callers bind the actual journal row to its construction, digest and
    // local read right first. The same bounded PNG reader serves both
    // planar and spatial inspection; never redraw a scene to fill a gap.
    pub(super) fn retained_journal_preview(&self,id:&str,info:&Value,frame:usize,[width,height]:[usize;2],edge:usize,b:&mut Budget<'_>)->Result<Value>{
        if width==0||height==0||!(1..=256).contains(&edge){return Err("E_RANGE: retained journal preview".into());}
        let size=info["size"].as_u64().filter(|n|*n>0).ok_or("E_INTEGRITY: actual frame byte extent")?;
        let pixels=width.checked_mul(height).ok_or("E_LIMIT: actual frame extent")? as u64;
        let reserve=pixels.checked_mul(20).and_then(|n|n.checked_add(size)).and_then(|n|n.checked_add(256*256*96+65536))
            .filter(|n|*n<=b.limits.memory_bytes).ok_or("E_RESOURCE_EXHAUSTED: exact retained frame presentation")?;
        let _memory=self.reserve_external(reserve)?;
        let raw=self.resource_bounded(id,0,size,b)?;
        b.charge(pixels.checked_mul(256).and_then(|n|size.checked_mul(4).and_then(|bytes|n.checked_add(bytes))).ok_or("E_LIMIT: actual PNG decode work")?,0)?;
        b.check()?;
        let mut reader=image::ImageReader::with_format(std::io::Cursor::new(raw),image::ImageFormat::Png);
        let mut limits=image::Limits::default();limits.max_image_width=Some(u32::try_from(width)?);
        limits.max_image_height=Some(u32::try_from(height)?);limits.max_alloc=Some(pixels*16+65536);reader.limits(limits);
        let decoded=reader.decode()?.into_rgba8();b.check()?;
        // A vector journal binds both the PNG and the source renderer's
        // raw straight RGBA pixels. Hash decoded bytes before downsampling.
        use sha2::{Digest as _,Sha256};
        let mut digest=Sha256::new();
        for block in decoded.as_raw().chunks(16384){
            b.charge((block.len()as u64)*2,0)?;b.check()?;digest.update(block);
        }
        if decoded.width()!=width as u32||decoded.height()!=height as u32{return Err("E_INTEGRITY: retained frame extent changed".into());}
        let largest=width.max(height);
        let w=width.checked_mul(edge.min(largest)).ok_or("E_LIMIT: frame preview")?.div_ceil(largest).max(1);
        let h=height.checked_mul(edge.min(largest)).ok_or("E_LIMIT: frame preview")?.div_ceil(largest).max(1);
        let mut rgba=Vec::new();rgba.try_reserve_exact(w*h)?;
        for y in 0..h{b.charge(w as u64,0)?;for x in 0..w{
            let px=decoded.get_pixel((x*width/w)as u32,(y*height/h)as u32).0;
            rgba.push((u32::from(px[3])<<24)|(u32::from(px[0])<<16)|(u32::from(px[1])<<8)|u32::from(px[2]));
        }}
        Ok(json!({"frame":frame,"width":w,"height":h,"sourceExtent":[width,height],"argb":rgba,
            "projection":"actual-retained-window-png","frameSha256":info["sha256"],
            "decodedRgbaSha256":format!("{:x}",digest.finalize()),"conventionalExport":false}))
    }
    pub(super) fn capture_planar_presentation(&self,selection:&Value,request:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let edit=&selection["edit"];let scope=self.long_planar_scope(operative::field(selection,"source")?,b,cancel)?;
        if request["nativeAnimationCorrection"]!=*edit||scope.construction!=operative::field(selection,"construction")?||
            edit["source"]["object"]!=scope.construction||scope.resource!=operative::field(selection,"resource")?{
            return Err("E_INTEGRITY: selected retained planar source differs from the native request".into());
        }
        let result=json!({"object":selection["source"],"construction":scope.construction,"width":scope.width,"height":scope.height,
            "frameCount":scope.frames,"mime":scope.native["mime"],"format":scope.format,"delay":scope.state["delay"],"motionBound":scope.motion});
        b.output(&result)?;Ok(result)
    }
    pub(super) fn retained_planar_animation_correction(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let id=operative::field(q,"object")?;let scope=self.long_planar_scope(id,b,&cancel)?;
        if q["operation"]=="inspect-frame"{
            let frame=usize::try_from(q["frame"].as_u64().ok_or("E_TYPE: actual inspection frame")?)?;
            let mut result=self.long_planar_preview(&scope,frame,usize::try_from(q["maxEdge"].as_u64().unwrap_or(192))?,b,&cancel)?;
            result["namespace"]=json!(self.source.namespace());result["revision"]=json!(self.source.revision());result["object"]=json!(id);
            result["frameCount"]=json!(scope.frames);
            result["clock"]=super::animation_interface::retained_frame_clock(&scope.state["delay"],frame,scope.frames)?;
            if q.get("studyTrack").is_some(){
                let _overlay=self.reserve_external(65536)?;
                result["overlay"]=super::animation_interface::study::planar(q,scope.body,frame,&scope.state["delay"],[scope.width,scope.height],b)?;
            }
            b.output(&result)?;return Ok(result);
        }
        if scope.state["replayableFromLatent"]!=true{
            return Ok(json!({"available":false,"reason":"actual predecessor has no independently replayable signed latent windows"}));
        }
        actual_windows(scope.state,scope.frames,b)?;
        let base=json!({"namespace":self.source.namespace(),"revision":self.source.revision(),"object":id});
        if q["operation"]=="preview"{
            let mut result=self.long_planar_preview(&scope,usize::try_from(q["frame"].as_u64().ok_or("E_TYPE: actual frame index")?)?,
                usize::try_from(q["maxEdge"].as_u64().unwrap_or(192))?,b,&cancel)?;
            for(k,v)in base.as_object().unwrap(){result[k.as_str()]=v.clone();}b.output(&result)?;return Ok(result);
        }
        if q["operation"]=="points"{
            if !scope.motion{return Err("E_SCOPE: no actual Motion trajectory".into());}
            let frame=usize::try_from(q["frame"].as_u64().ok_or("E_TYPE: actual sample index")?)?;
            let after=usize::try_from(q["after"].as_u64().unwrap_or(0))?;let limit=usize::try_from(q["limit"].as_u64().unwrap_or(32))?;
            if frame>=scope.frames||!(1..=128).contains(&limit){return Err("E_RANGE: bounded actual point page".into());}
            let regions=scope.body["motionConstruction"]["artwork"]["regions"].as_array().ok_or("E_INTEGRITY: actual planar regions")?;
            let mut index=0usize;let mut rows=Vec::new();let mut next=None;
            'page:for row in regions{let region=operative::field(row,"id")?;let n=row["points"].as_array().ok_or("E_INTEGRITY: actual region points")?.len();
                for local in 0..n{b.charge(1,0)?;if index>=after{
                    if rows.len()==limit{next=Some(index);break 'page;}rows.push(point(&scope,region,local,frame,b)?);
                }index=index.checked_add(1).ok_or("E_LIMIT: actual point page")?;}
            }
            if index<after{return Err("E_RANGE: actual point offset".into());}
            let result=json!({"namespace":base["namespace"],"revision":base["revision"],"object":id,"frame":frame,"points":rows,"next":next});b.output(&result)?;return Ok(result);
        }
        if !self.compute||self.task_runtime.as_ref().is_none_or(|host|host["taskGrant"]!=true||host["executionAuthorized"]!=true||host["directRetention"]==true)||q["sourceTask"].is_null(){
            return Ok(json!({"available":false,"reason":"reopen actual completed task with its durable execution grant"}));
        }
        let original=self.retained_animation_task_inputs(&q["sourceTask"],id,scope.construction,scope.operation,true,b)?;
        let original_duration=crate::native_program::exact_rational_input(&original["duration"],b)?;
        let clips=original["motionSources"].as_array().ok_or("E_INTEGRITY: actual retained Motion source roster")?;
        let authored_actions=scope.state["ownerPlanarActions"].as_array().is_some_and(|rows|!rows.is_empty());
        if original["frameCount"]!=scope.frames as u64||original_duration!=scope.duration||original["outputFormat"]!=scope.format||
            (!clips.is_empty()||authored_actions)!=scope.motion||
            original["nativeInputs"]["source"].as_array().and_then(|rows|rows.first()).unwrap_or(&Value::Null)!=&scope.body["originalArtwork"]{
            return Err("E_INTEGRITY: original task input roles differ from the actual retained planar state".into());
        }
        let root=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: exact Animation profile")?;
        let root=self.source.record("objects",&root.object.to_string(),b)?.ok_or("E_INCOMPLETE: actual Animation profile")?;
        let required=["instruction","nativeInputs","nativeProtection","nativeConstruction","nativeArtwork","motionSources","duration","frameCount","outputFormat","playback","nativeAnimationCorrection"];
        let mut choices=Vec::new();
        for object in root["payload"]["content"]["executable.production"].as_array().into_iter().flatten(){
            b.branch()?;let object=object.as_str().ok_or("E_TYPE: actual long Animation action object")?;
            let row=self.source.record("objects",object,b)?.ok_or("E_REFERENT: actual long Animation action")?;
            for(action,signed)in row["payload"]["actions"].as_object().into_iter().flatten(){
                if signed["taskOperation"]!=scope.operation{continue;}
                let binding=json!({"namespace":self.source.namespace(),"revision":self.source.revision(),"object":object,"action":action});
                let(_,_,signed,mechanism,op)=self.action_task_binding(&binding,b)?;
                let contract:operative::contracts::Contract=serde_json::from_value(mechanism["payload"]["requestContract"].clone())?;
                if op!=scope.operation||!contract.effects.is_empty()||!required.iter().all(|role|contract.inputs.contains_key(*role))||
                    signed["inputs"].as_object().is_some_and(|m|required.iter().chain(["seed"].iter()).any(|key|m.contains_key(*key))||
                        m.iter().any(|(key,value)|original.get(key).is_some_and(|inherited|inherited!=value))){continue;}
                choices.push(json!({"object":object,"action":action,"title":row["payload"]["title"],"execution":"task"}));
            }
        }
        let physical_targets=scope.body["motionConstruction"]["artwork"]["dynamics"]["correctionActuators"].as_array().is_some_and(|v|!v.is_empty());
        if q["operation"]=="prepare"{
            let result=json!({"available":!choices.is_empty()&&(!scope.physical||physical_targets),"namespace":base["namespace"],"revision":base["revision"],"object":id,
                "frameCount":scope.frames,"width":scope.width,"height":scope.height,"duration":scope.duration,"choices":choices,"durable":true,
                "scope":"exact-retained-planar-windows","motionBound":scope.motion,"kinematicSupported":scope.motion&&(!scope.physical||physical_targets),
                "physical":scope.physical,"targetsRequired":scope.motion,"outputFormat":scope.format});
            b.output(&result)?;return Ok(result);
        }
        if q["operation"]!="invoke"{return Err("E_OPERATION: retained long planar correction".into());}
        let choice=choices.iter().find(|row|row["object"]==q["productionObject"]&&row["action"]==q["action"]).ok_or("E_PERMISSION: actual enrolled long planar action")?;
        let(first,end)=interval(q,scope.frames)?;let rect=super::animation_interface::correction_rect(&q["rect"],scope.width,scope.height)?;
        let instruction=operative::field(q,"instruction")?.trim();if instruction.is_empty(){return Err("E_TYPE: describe exact planar correction".into());}
        let targets=q["kinematicTargets"].as_array().ok_or("E_TYPE: actual target list")?;
        if scope.motion!=!targets.is_empty(){return Err("E_SCOPE: long Motion correction requires actual selected native targets; standalone appearance does not".into());}
        let mut unique=BTreeSet::new();
        for target in targets{
            b.charge(1,0)?;let region=operative::field(target,"region")?;
            let local=usize::try_from(target["point"].as_u64().ok_or("E_TYPE: native point")?)?;
            let frame=usize::try_from(target["frame"].as_u64().ok_or("E_TYPE: native sample")?)?;
            if frame<=first||frame>=end||!unique.insert((region,local,frame))||point(&scope,region,local,frame,b)?["selectable"]!=true||
                target.as_object().is_none_or(|m|m.len()!=6||m.keys().any(|k|!matches!(k.as_str(),"region"|"point"|"frame"|"position"|"velocity"|"weight")))||
                ["position","velocity"].iter().any(|k|target[*k].as_array().is_none_or(|v|v.len()!=2||v.iter().any(|v|v.as_f64().is_none_or(|n|!n.is_finite()))))||
                target["weight"].as_f64().is_none_or(|n|!n.is_finite()||n<=0.){
                return Err("E_SCOPE: exact eligible non-anchor target strictly inside protected frame cuts".into());
            }
        }
        let count=scope.width.checked_mul(scope.height).ok_or("E_LIMIT: exact planar region mask")?;
        let memory=(count as u64).checked_mul(96).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: native mask allocation")?;
        let _memory=self.reserve_external(memory)?;
        let mut mask=Vec::new();mask.try_reserve_exact(count)?;let mut selected=0usize;
        for y in 0..scope.height{b.charge(scope.width as u64,0)?;b.check()?;
            for x in 0..scope.width{let allowed=scope.state["editable"][y*scope.width+x].as_bool().ok_or("E_INTEGRITY: prior native permission mask")?;
                let inside=x>=rect[0]&&x<rect[2]&&y>=rect[1]&&y<rect[3]&&allowed;
                if inside{selected+=1;}mask.push(inside);}
        }
        if selected==0{return Err("E_SCOPE: selected rectangle contains no actual previously editable pixel".into());}
        let source=json!({"namespace":base["namespace"],"revision":base["revision"],"object":scope.construction});
        let edit=json!({"schema":"asterion.animation-correction/1","source":source,"firstFrame":first,"lastFrameExclusive":end,
            "region":{"shape":[scope.height,scope.width],"values":mask},"kinematicTargets":targets});
        // Persist only the completed stage already authenticated against
        // this exact source by retained_animation_task_inputs above.
        let provenance=json!({"schema":"asterion.retained-planar-animation-correction/1","source":id,"construction":scope.construction,
            "sourceTask":{"task":q["sourceTask"]["task"],"stage":q["sourceTask"]["stage"],"checkpoint":q["sourceTask"]["checkpoint"]},
            "resource":scope.resource,"firstFrame":first,"lastFrameExclusive":end,"rect":rect,"edit":edit,"canonicalPublication":false});
        let mut inputs=original;inputs["instruction"]=json!(instruction);inputs["nativeAnimationCorrection"]=edit;
        let request=json!({"operation":"start","namespace":base["namespace"],"revision":base["revision"],"object":choice["object"],
            "action":choice["action"],"inputs":inputs,"selection":{"namespace":base["namespace"],"revision":base["revision"],"object":id,"retainedPlanarCorrection":provenance}});
        let extent=crate::native_program::value_bytes(&request,b.limits.memory_bytes,0)?;
        let _request=self.reserve_external(extent.checked_mul(2).ok_or("E_LIMIT: actual planar task request")?)?;
        let mut result=self.action_task(&request,b,cancel)?;result["correction"]=provenance;b.output(&result)?;Ok(result)
    }
}
/// Before admitting any corrected durable result, reconcile each actual owned
/// per-window protection witness with its signed predecessor window.
pub(super) fn verify_planar_task_result(spec:&TaskSpec,result:&Value,b:&mut Budget<'_>)->Result<()>{
    let scope=&spec.context["selection"]["retainedPlanarCorrection"];
    if scope["schema"]!="asterion.retained-planar-animation-correction/1"{return Ok(());}
    let edit=&scope["edit"];let capture=&spec.context["transientInputs"];
    if spec.request["nativeAnimationCorrection"]!=*edit||edit["source"]["namespace"]!=spec.entry.namespace||
        edit["source"]["revision"]!=spec.entry.revision||edit["source"]["object"]!=scope["construction"]||
        capture["namespace"]!=spec.entry.namespace||capture["revision"]!=spec.entry.revision{
        return Err("E_INTEGRITY: retained planar scope differs from actual signed task input".into());
    }
    let prior=&capture["records"][operative::field(scope,"construction")?]["payload"];
    let old=&prior["animationSourceState"];let frame_count=extent(&old["frameCount"])?;
    let (first,end)=interval(edit,frame_count)?;
    let parent=actual_windows(old,frame_count,b)?;
    let construction=operative::field(result,"construction")?;
    let rows=result["objects"].as_array().ok_or("E_INCOMPLETE: actual corrected planar objects")?;
    let current=&rows.iter().find(|row|row["id"]==construction&&row["type"]=="owned:E04-construction").ok_or("E_INTEGRITY: actual corrected planar construction")?["payload"];
    let state=&current["animationSourceState"];let proof=&state["correction"];
    if state["schema"]!=old["schema"]||state["operation"]!=old["operation"]||state["motionBound"]!=old["motionBound"]||
        state["frameCount"]!=old["frameCount"]||state["extent"]!=old["extent"]||state["delay"]!=old["delay"]||
        state["sourceSha256"]!=old["sourceSha256"]||state["basisEditable"]!=old["basisEditable"]||
        proof["source"]!=edit["source"]||proof["firstFrame"]!=first as u64||proof["lastFrameExclusive"]!=end as u64||
        proof["priorLatentsReopened"]!=true||current["originalArtwork"]!=prior["originalArtwork"]{
        return Err("E_INTEGRITY: actual retained planar correction clock, source or witness changed".into());
    }
    let motion=old["motionBound"]==true;
    if proof["mode"]!=(if motion{"native-Motion-retarget"}else{"standalone-appearance-splice"})||
        proof["nativeLatentsReused"]!=motion||proof["regionDigest"]!=operative::digest("owned-planar-correction-region/v1",&edit["region"])?{
        return Err("E_INTEGRITY: actual planar correction mode or exact region binding".into());
    }
    let observed=proof["observations"].as_array().filter(|v|v.len()==parent.len()).ok_or("E_INCOMPLETE: every prior native window must have its exact correction observation")?;
    let windows=state["nativeWindows"].as_array().filter(|v|v.len()==parent.len()).ok_or("E_INTEGRITY: complete corrected native window chain")?;
    let mut changed=0u64;
    for ((old,new),witness)in parent.iter().zip(windows).zip(observed){
        b.charge(1,0)?;
        if witness["priorSampleDigest"]!=old["sampleDigest"]||witness["firstFrame"]!=old["firstFrame"]||
            witness["frameCount"]!=old["frameCount"]||new["firstFrame"]!=old["firstFrame"]||new["frameCount"]!=old["frameCount"]||
            witness["offScopeNativeSamples"]!="exact-binary64-match"{
            return Err("E_INTEGRITY: actual signed window correction does not match predecessor".into());
        }
        let start=usize::try_from(old["firstFrame"].as_u64().ok_or("E_INTEGRITY: native window clock")?)?;
        let finish=start.checked_add(extent(&old["frameCount"])?).ok_or("E_LIMIT: window clock")?;
        let count=witness["changedSignedUnitSamples"].as_u64().ok_or("E_INTEGRITY: actual native change count")?;
        if (finish<=first||start>=end)&&count!=0{return Err("E_SCOPE: unselected native window changed".into());}
        changed=changed.checked_add(count).ok_or("E_LIMIT: actual correction sample count")?;
    }
    if changed==0{return Err("E_SCOPE: actual correction made no observable native sample change".into());}
    if motion&&(current["motionVerification"]["complete"]!=true||current["motionVerification"]["coherent"]!=true||
        current["motionConstruction"]["solved"]["converged"]!=true){return Err("E_INTEGRITY: actual owned Motion verification missing".into());}
    let output=result["outputs"].as_array().filter(|v|v.len()==1).ok_or("E_INCOMPLETE: actual corrected animation output")?;
    let output=output[0].as_str().or_else(||output[0]["object"].as_str()).ok_or("E_TYPE: actual corrected animation identity")?;
    let body=&rows.iter().find(|row|row["id"]==output&&row["type"]=="media:animation").ok_or("E_INTEGRITY: actual corrected media")?["payload"];
    let descriptor=&spec.context["planarPresentation"];
    if descriptor["object"]!=scope["source"]||descriptor["construction"]!=scope["construction"]{
        return Err("E_INTEGRITY: missing host-captured original presentation".into());
    }
    for field in ["frameCount","width","height","mime"]{if body[field]!=descriptor[field]{return Err("E_SCOPE: corrected planar presentation extent or format changed".into());}}
    // Already queued corrections may predate the explicit captured format.
    // Their authenticated request still owns the same conventional binding.
    let format=descriptor["format"].as_str().or_else(||spec.request["outputFormat"].as_str())
        .ok_or("E_INTEGRITY: captured planar export format")?;
    let resource=operative::field(body,"resource")?;
    let exports=body["exports"].as_array().filter(|rows|rows.len()==1)
        .ok_or("E_INTEGRITY: corrected planar output must own its conventional asset")?;
    if exports[0]["resource"]!=resource||exports[0]["format"]!=format||
        !exact_planar_export(format,&body["mime"])||spec.request["outputFormat"]!=format{
        return Err("E_SCOPE: corrected planar conventional binding changed".into());
    }
    Ok(())
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn exact_saved_planar_clock_and_conventional_pair_keep_their_types()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(Limits::default(),&cancel);
        let saved=clock(&json!({"delay":{"numerator":1,"denominator":40}}),120)?;
        for duration in [json!(3),json!(3.0),json!("3e0"),json!({"numerator":3,"denominator":1})]{
            assert_eq!(crate::native_program::exact_rational_input(&duration,&mut budget)?,saved);
        }
        assert_ne!(crate::native_program::exact_rational_input(&json!(3.00001),&mut budget)?,saved);
        assert!(exact_planar_export("apng",&json!("image/apng")));
        assert!(exact_planar_export("mov",&json!("video/quicktime")));
        assert!(exact_planar_export("ugoira",&json!("application/zip")));
        assert!(!exact_planar_export("ugoira",&json!("image/apng")));
        Ok(())
    }
}
