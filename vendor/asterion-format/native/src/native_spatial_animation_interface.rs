//! Contextual E04 spatial interval correction. The actual enrolled spatial
//! solver and its owned verifier remain the sole construction authorities.
//! No pixel-mask approximation is substituted for mechanical cut states.
use super::*;
use operative::tasks::TaskSpec;

struct Scope<'a>{
    native:&'a Value,
    construction:&'a str,
    resource:&'a str,
    retained:&'a Value,
    operation:&'a str,
    steps:&'a Vec<Value>,
    frames:usize,
    durable:bool,
    format:&'a str,
}
fn spatial_export_mime(format:&str,durable:bool)->Option<&'static str>{
    match format{
        "apng"=>Some("image/apng"),"mov"=>Some("video/quicktime"),
        "ugoira"=>Some("application/zip"),"gif" if !durable=>Some("image/gif"),_=>None,
    }
}
fn spatial_playback_request<'a>(requested:&'a Value,format:&str,durable:bool)->Option<&'a str>{
    let choice=requested.as_str()?;
    if !matches!(choice,"auto"|"once"|"repeat"){return None;}
    // The durable renderer admits repeats only for APNG. For MOV and Ugoira
    // both supported choices are rendered once, including the default Auto.
    if durable&&format!="apng"{return (choice!="repeat").then_some("once");}
    Some(choice)
}
fn primary_spatial_format<'a>(native:&'a Value,resource:&str,durable:bool)->Result<&'a str>{
    let exports=native["exports"].as_array().ok_or("E_INTEGRITY: actual spatial export")?;
    let mut selected=exports.iter().filter(|row|row["resource"]==resource);
    let format=operative::field(selected.next().ok_or("E_INTEGRITY: exact spatial artifact export")?,"format")?;
    if selected.next().is_some()||spatial_export_mime(format,durable).is_none_or(|mime|native["mime"]!=mime){
        return Err("E_INTEGRITY: unsupported or ambiguous retained spatial export".into());
    }
    Ok(format)
}
fn interval(q:&Value,count:usize)->Result<(usize,usize)>{
    let first=usize::try_from(q["firstStep"].as_u64().ok_or("E_TYPE: exact first mechanical interval")?)?;
    let end=usize::try_from(q["lastStepExclusive"].as_u64().ok_or("E_TYPE: exact exclusive mechanical interval")?)?;
    if first>=end||end>count{return Err("E_RANGE: native mechanical interval scope".into());}
    Ok((first,end))
}
fn spatial_exact_clock(value:&Value)->Result<operative::contracts::Rational>{
    let clock:operative::contracts::Rational=serde_json::from_value(value.clone())?;
    clock.validate()?;Ok(clock)
}
fn mechanical_interval_at(steps:&[Value],at:operative::contracts::Rational,total:operative::contracts::Rational,b:&mut Budget<'_>)->Result<usize>{
    let clock=|index:usize|->Result<(operative::contracts::Rational,operative::contracts::Rational)>{
        let row=steps.get(index).ok_or("E_INTEGRITY: actual mechanical clock row")?;
        if row["clock"]["units"]!="s"{return Err("E_INTEGRITY: actual mechanical clock units".into());}
        let start=spatial_exact_clock(&row["clock"]["start"])?;
        let end=spatial_exact_clock(&row["clock"]["end"])?;
        if start.numerator<0||!start.compare(&end)?.is_lt(){return Err("E_INTEGRITY: actual mechanical interval extent".into());}
        Ok((start,end))
    };
    if steps.is_empty()||at.numerator<0||!at.compare(&total)?.is_lt()||
        clock(0)?.0.numerator!=0||clock(steps.len()-1)?.1!=total{
        return Err("E_INTEGRITY: actual mechanical and rendering extents differ".into());
    }
    // The verified producer retains ordered contiguous definitions. Find the
    // first interval whose end is strictly after the exact render sample.
    let mut lower=0;let mut upper=steps.len();
    while lower<upper{
        b.charge(1,0)?;let mid=lower+(upper-lower)/2;
        if at.compare(&clock(mid)?.1)?.is_lt(){upper=mid;}else{lower=mid+1;}
    }
    let (begin,end)=clock(lower)?;
    if at.compare(&begin)?.is_lt()||!at.compare(&end)?.is_lt()||
        lower>0&&clock(lower-1)?.1!=begin||lower+1<steps.len()&&clock(lower+1)?.0!=end{
        return Err("E_INTEGRITY: actual rendered sample is outside its solved mechanical interval".into());
    }
    Ok(lower)
}
fn same(left:&Value,right:&Value,b:&mut Budget<'_>)->Result<bool>{
    let work=crate::native_program::value_bytes(left,b.limits.memory_bytes,0)?
        .checked_add(crate::native_program::value_bytes(right,b.limits.memory_bytes,0)?).ok_or("E_LIMIT: retained spatial comparison")?;
    b.charge(work.div_ceil(16)+1,0)?;Ok(left==right)
}
fn style_samples(record:&Value)->Result<&[Value]>{
    match record.get("nativeStyleObservations"){
        None|Some(Value::Null)=>Ok(&[]),
        Some(Value::Array(rows)) if rows.len()<=16=>Ok(rows),
        _=>Err("E_INTEGRITY: bounded retained K04 observation roster".into()),
    }
}
fn verify_style_scope(prior:&Value,current:&Value,b:&mut Budget<'_>)->Result<()>{
    if prior["nativeStyleBinding"].is_object()&&!same(&prior["nativeStyleBinding"],&current["nativeStyleBinding"],b)?{
        return Err("E_SCOPE: corrected spatial result changed the pinned K04 projection, target or clock".into());
    }
    let old=style_samples(prior)?;
    let new=style_samples(current)?;
    if new.len()!=old.len(){return Err("E_SCOPE: corrected spatial result lost an actual K04 style observation".into());}
    for (before,after) in old.iter().zip(new){
        b.charge(1,0)?;
        for field in ["/namespace","/revision","/mechanism","/clock","/result/authoredRule",
            "/result/sourceComponent","/result/role","/result/triangle","/result/probeParameter"]{
            let original=before.pointer(field).ok_or("E_INTEGRITY: actual prior K04 observation identity")?;
            if !same(original,after.pointer(field).ok_or("E_INTEGRITY: actual corrected K04 observation identity")?,b)?{
                return Err("E_SCOPE: corrected spatial result replaced the actual K04 source, target or sample clock".into());
            }
        }
        // Visibility is independently recomputed on the new posed geometry.
        // Its measured result may change in a legitimately corrected interval.
    }
    Ok(())
}
fn correction_witness(prior:&Value,current:&Value,edit:&Value,b:&mut Budget<'_>)->Result<Value>{
    let native=&current["spatialRevision"];let previous=&prior["spatialRevision"];
    let receipt=&native["correction"];let verified=&receipt["verified"];
    let steps=prior["mechanicalResult"]["definitions"].as_array().ok_or("E_INTEGRITY: actual original mechanical intervals")?;
    let(first,end)=interval(edit,steps.len())?;
    if native["schema"]!="asterion.spatial-animation-native-state/1"||native["producer"]!=previous["producer"]||
        receipt["source"]!=edit["source"]||verified["complete"]!=true||
        verified["firstStep"]!=first as u64||verified["lastStepExclusive"]!=end as u64||
        verified["preservedUneditedIntervals"]!=(steps.len()-(end-first))as u64||
        verified["cutPositionVelocityAndConstraintState"]!="exact"||verified["clock"]!="exact"||
        current["mechanicalResult"]["converged"]!=true{
        return Err("E_INTEGRITY: corrected spatial result lacks its actual owned exact-interval verification".into());
    }
    // Reconcile the independent owned verifier's result to the actual
    // retained source and camera. Do not duplicate its mechanical algorithm.
    for(left,right)in [(&native["restScene"],&previous["restScene"]),(&native["motionPins"],&previous["motionPins"]),
        (&current["view"],&prior["view"]),(&current["mechanicalPlan"]["duration"],&prior["mechanicalPlan"]["duration"]),
        (&current["mechanicalPlan"]["periodic"],&prior["mechanicalPlan"]["periodic"])]{
        if !same(left,right,b)?{return Err("E_SCOPE: corrected spatial result changed the protected scene, sources, camera or clock".into());}
    }
    if current["playback"]["requested"]!=prior["playback"]["requested"]||
        current["motionVerification"]["complete"]!=true||current["motionVerification"]["coherent"]!=true{
        return Err("E_SCOPE: actual corrected spatial result did not preserve playback authority or verify its Motion sources".into());
    }
    verify_style_scope(prior,current,b)?;
    Ok(receipt.clone())
}
impl NativeSession{
    fn spatial_animation_scope<'a>(&'a self,id:&str,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Option<Scope<'a>>>{
        let Some(row)=self.generated.get(id)else{return Ok(None);};let native=&row["payload"];
        if row["type"]!="media:animation"||native["role"]!="executable.results"||native["native3D"]!=true||native["complete"]!=true{return Ok(None);}
        let construction=operative::field(native,"construction")?;let resource=operative::field(native,"resource")?;
        let body=self.generated.get(construction).ok_or("E_INCOMPLETE: actual retained spatial construction")?;
        let retained=&body["payload"];let spatial=&retained["spatialRevision"];
        if body["type"]!="owned:E04-construction"||spatial["schema"]!="asterion.spatial-animation-native-state/1"||retained["mechanicalResult"]["converged"]!=true{
            return Ok(None);
        }
        let operation=operative::field(spatial,"producer")?;
        let durable=operation.starts_with("produce/spatial-render-task/");
        if !durable&&!operation.starts_with("produce/spatial/"){return Ok(None);}
        let frames=usize::try_from(native["frameCount"].as_u64().filter(|v|*v>0).ok_or("E_INTEGRITY: actual spatial frame count")?)?;
        let steps=retained["mechanicalResult"]["definitions"].as_array().filter(|v|!v.is_empty()).ok_or("E_INTEGRITY: actual mechanical interval definitions")?;
        if retained["mechanicalResult"]["frames"].as_array().is_none_or(|v|v.len()!=steps.len())||
            !spatial["restScene"].is_object()||!spatial["motionPins"].is_array()||!retained["view"].is_object()||
            native["duration"]!=retained["mechanicalPlan"]["duration"]{
            return Err("E_INTEGRITY: incomplete retained spatial trajectory and clock".into());
        }
        let duration:operative::contracts::Rational=serde_json::from_value(native["duration"].clone())?;duration.validate()?;
        if duration.numerator<=0{return Err("E_RANGE: actual positive spatial duration".into());}
        let info=self.resource_info_bounded(resource,b)?;
        if !self.artifacts.contains_key(resource)||info["construction"]!=construction||info["mime"]!=native["mime"]{
            return Err("E_INTEGRITY: spatial artifact construction pin".into());
        }
        for(identity,record)in [(id,native),(construction,retained),(resource,&info)]{
            self.retained_output_right(identity,record,"local")?;self.check_output_retention(&record["consumption"],"local",cancel)?;
        }
        let format=primary_spatial_format(native,resource,durable)?;
        Ok(Some(Scope{native,construction,resource,retained,operation,steps,frames,durable,format}))
    }
    // Freeze only the original presentation descriptor for the result
    // observer. The task already captures its actual construction through
    // the edit's source handle. Do not copy the full original encoded movie
    // merely to compare the presentation extent after correction.
    pub(super) fn capture_spatial_presentation(&self,scope:&Value,request:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        if request["nativeSpatialCorrection"]!=scope["edit"]||scope["edit"]["source"]["object"]!=scope["construction"]{
            return Err("E_INTEGRITY: scoped spatial selection differs from the native request".into());
        }
        let id=operative::field(scope,"source")?;
        let original=self.spatial_animation_scope(id,b,cancel)?.ok_or("E_SCOPE: actual retained spatial presentation")?;
        if original.construction!=operative::field(scope,"construction")?||
            original.resource!=operative::field(scope,"resource")?{
            return Err("E_INTEGRITY: selected spatial presentation is not its actual retained source".into());
        }
        let result=json!({"source":id,"construction":original.construction,"frameCount":original.native["frameCount"],
            "width":original.native["width"],"height":original.native["height"],"duration":original.native["duration"],
            "mime":original.native["mime"],"format":original.format});
        b.output(&result)?;Ok(result)
    }
    pub(super) fn retained_spatial_animation_correction(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let frame_inspection=q["operation"]=="inspect-frame";
        if self.output_only||self.foreign_request(q)||q["hostView"]==true||q["outputView"]==true||!frame_inspection&&!self.compute||
            self.source.reader.manifest().manifest.profile!=Some(Profile::Executable(4))||
            q["namespace"]!=self.source.namespace()||q["revision"]!=self.source.revision(){
            return Ok(json!({"available":false,"reason":"exact local Animation producer authority is required"}));
        }
        if q.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),"method"|"operation"|"namespace"|"revision"|"expected"|
            "object"|"sourceTask"|"productionObject"|"action"|"firstStep"|"lastStepExclusive"|"instruction"|"after"|"limit"|"budget")&&
            !(frame_inspection&&matches!(key.as_str(),"frame"|"maxEdge"|"studyTrack")))){
            return Err("E_PERMISSION: spatial correction accepts actual retained selectors only".into());
        }
        let id=operative::field(q,"object")?;
        let Some(scope)=self.spatial_animation_scope(id,b,&cancel)?else{return Ok(json!({"available":false,"reason":"no-retained-spatial-trajectory"}));};
        let count=scope.steps.len();
        if frame_inspection{
            if !scope.durable||scope.retained["frameJournal"].as_array().is_none_or(|rows|rows.len()!=scope.frames){
                return Ok(json!({"available":false,"reason":"no-retained-spatial-frame-journal"}));
            }
            let frame=usize::try_from(q["frame"].as_u64().ok_or("E_TYPE: actual spatial sample index")?)?;
            let row=scope.retained["frameJournal"].get(frame).ok_or("E_RANGE: actual spatial sample index")?;
            if row["index"]!=frame as u64{return Err("E_INTEGRITY: actual spatial frame journal ordinal".into());}
            let at=spatial_exact_clock(&row["time"])?;
            let delay=spatial_exact_clock(&row["duration"])?;
            let duration=spatial_exact_clock(&scope.native["duration"])?;
            let elapsed=|index:usize|->Result<operative::contracts::Rational>{
                operative::contracts::Rational::new(delay.numerator.checked_mul(i64::try_from(index)?)
                    .ok_or("E_LIMIT: exact spatial sample clock")?,delay.denominator)
            };
            if delay.numerator<=0||elapsed(frame)?!=at||elapsed(scope.frames)?!=duration{
                return Err("E_INTEGRITY: actual spatial journal and presentation clock differ".into());
            }
            let selected=mechanical_interval_at(scope.steps,at,duration,b)?;
            let clock=&scope.steps[selected]["clock"];
            let solved=&scope.retained["mechanicalResult"]["frames"][selected];
            if solved["converged"]!=true||!matches!(solved.pointer("/integration/sourceClock"),Some(value) if value["start"]==clock["start"]&&value["end"]==clock["end"]){
                return Err("E_INTEGRITY: spatial journal sample lacks the exact solved interval clock".into());
            }
            let name=operative::field(row,"name")?;
            let prefix=format!("{}@{}/",self.source.namespace(),self.source.revision());
            let frame_resource=name.strip_prefix(&prefix).ok_or("E_INTEGRITY: exact retained spatial frame namespace and revision")?;
            let info=self.resource_info_bounded(frame_resource,b)?;
            if info["mime"]!="image/png"||info["sha256"]!=row["sha256"]||info["construction"]!=scope.construction||
                !self.artifacts.contains_key(frame_resource){
                return Err("E_INTEGRITY: retained spatial frame artifact identity".into());
            }
            self.retained_output_right(frame_resource,&info,"local")?;
            self.check_output_retention(&info["consumption"],"local",&cancel)?;
            let pair=|time:operative::contracts::Rational|json!([time.numerator.to_string(),time.denominator.to_string()]);
            let mut result=json!({"namespace":self.source.namespace(),"revision":self.source.revision(),"object":id,
                "frame":frame,"frameCount":scope.frames,"width":scope.native["width"],"height":scope.native["height"],
                "sourceTime":pair(at),"sourceDuration":pair(duration),
                "resource":frame_resource,"mime":info["mime"],"sha256":info["sha256"],
                "mechanicalInterval":selected,"mechanicalStart":pair(spatial_exact_clock(&clock["start"])?),
                "mechanicalEnd":pair(spatial_exact_clock(&clock["end"])?),"conventionalExport":false});
            if q.get("studyTrack").is_some(){
                let _overlay=self.reserve_external(65536)?;
                let width=usize::try_from(scope.native["width"].as_u64().filter(|w|*w>0).ok_or("E_TYPE: spatial source width")?)?;
                let height=usize::try_from(scope.native["height"].as_u64().filter(|h|*h>0).ok_or("E_TYPE: spatial source height")?)?;
                result["overlay"]=super::animation_interface::study::spatial(q,scope.retained,frame,selected,at,[width,height],b)?;
            }
            if let Some(edge)=q.get("maxEdge"){
                let edge=usize::try_from(edge.as_u64().ok_or("E_TYPE: spatial sample viewport")?)?;
                let width=usize::try_from(scope.native["width"].as_u64().ok_or("E_TYPE: spatial source width")?)?;
                let height=usize::try_from(scope.native["height"].as_u64().ok_or("E_TYPE: spatial source height")?)?;
                result["sample"]=self.retained_journal_preview(frame_resource,&info,frame,[width,height],edge,b)?;
            }
            b.output(&result)?;return Ok(result);
        }
        if q["operation"]=="intervals"{
            let after=usize::try_from(q["after"].as_u64().unwrap_or(0))?;
            let limit=usize::try_from(q["limit"].as_u64().unwrap_or(32))?;
            if after>count||!(1..=128).contains(&limit){return Err("E_RANGE: bounded mechanical interval page".into());}
            let end=after.saturating_add(limit).min(count);let mut rows=Vec::new();
            for index in after..end{
                b.charge(1,0)?;let clock=&scope.steps[index]["clock"];
                if !clock.is_object(){return Err("E_INTEGRITY: actual mechanical interval clock".into());}
                let row=json!({"index":index,"clock":clock});
                b.output(&row)?;rows.push(row);
            }
            let result=json!({"namespace":self.source.namespace(),"revision":self.source.revision(),"object":id,
                "intervalCount":count,"rows":rows,"next":if end<count{Some(end)}else{None}});
            b.output(&result)?;return Ok(result);
        }
        let previous=if scope.durable{
            if self.task_runtime.as_ref().is_none_or(|host|host["taskGrant"]!=true||host["executionAuthorized"]!=true||host["directRetention"]==true){
                return Ok(json!({"available":false,"reason":"recoverable spatial producer requires its durable execution grant"}));
            }
            if q["sourceTask"].is_null(){return Ok(json!({"available":false,"reason":"reopen the actual completed spatial task to recover its original source roles"}));}
            self.retained_spatial_task_inputs(&q["sourceTask"],id,scope.construction,scope.operation,b)?
        }else{
            let sources=&scope.retained["sourcePins"];
            if !sources.is_array(){return Ok(json!({"available":false,"reason":"actual original Motion input selections are absent"}));}
            json!({"motionSources":sources,"nativeConstruction":scope.retained["nativeConstruction"],
                "sourcePose":null,"playback":scope.retained["playback"]["requested"],"outputFormat":scope.format,"frameCount":scope.frames})
        };
        let sources=previous["motionSources"].as_array().ok_or("E_INTEGRITY: actual original Motion selections")?;
        let pins=scope.retained["spatialRevision"]["motionPins"].as_array().ok_or("E_INTEGRITY: actual Motion pins")?;
        if sources.len()!=pins.len()||sources.iter().zip(pins).any(|(source,pin)|source["namespace"]!=pin["namespace"]||source["revision"]!=pin["revision"]){
            return Err("E_SCOPE: retained request differs from the original Motion source revisions".into());
        }
        for source in sources{
            let namespace=operative::field(source,"namespace")?;let revision=operative::field(source,"revision")?;
            self.source_at(namespace,revision)?;
        }
        let style=&previous["nativeSpatialStyle"];
        let observed_style=style_samples(scope.retained)?;
        if !observed_style.is_empty(){
            if !scope.durable||style.is_null(){
                return Ok(json!({"available":false,"reason":"reopen a recoverable original to retain its exact K04 style selection"}));
            }
            let source=&style["source"];
            let namespace=operative::field(source,"namespace")?;
            let revision=operative::field(source,"revision")?;
            self.source_at(namespace,revision)?;
            if observed_style.iter().any(|row|row["namespace"]!=namespace||row["revision"]!=revision){
                return Err("E_INTEGRITY: reopened K04 selection differs from the original rendered observation".into());
            }
        }
        let playback=spatial_playback_request(&previous["playback"],scope.format,scope.durable)
            .ok_or("E_INTEGRITY: original playback request is not admitted for this format")?;
        if previous["outputFormat"]!=scope.format||previous["frameCount"]!=scope.frames as u64||
            scope.retained["playback"]["requested"]!=playback{
            return Err("E_INTEGRITY: retained request disagrees with actual export or playback clock".into());
        }
        let root=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: Animation profile")?;
        let root=self.source.record("objects",&root.object.to_string(),b)?.ok_or("E_INCOMPLETE: Animation profile record")?;
        let mut choices=Vec::new();
        let required=["nativeSpatialCorrection","nativeInputs","nativeScene","nativeDynamics","motionSources","view","instruction","outputFormat","playback","nativeConstruction"];
        for object in root["payload"]["content"]["executable.production"].as_array().into_iter().flatten(){
            b.branch()?;let object=object.as_str().ok_or("E_TYPE: actual Animation action object")?;
            let declaration=self.source.record("objects",object,b)?.ok_or("E_REFERENT: actual Animation interface")?;
            for(action,signed)in declaration["payload"]["actions"].as_object().into_iter().flatten(){
                if signed["operation"]!=scope.operation||scope.durable!=signed["taskOperation"].is_string(){continue;}
                let binding=json!({"namespace":self.source.namespace(),"revision":self.source.revision(),"object":object,"action":action});
                let(_,_,signed,mechanism,operation)=if scope.durable{self.action_task_binding(&binding,b)?}else{self.ordinary_action_binding(&binding,b,&cancel)?};
                let contract:operative::contracts::Contract=serde_json::from_value(mechanism["payload"][if scope.durable{"requestContract"}else{"contract"}].clone())?;
                if operation!=scope.operation||!contract.effects.is_empty()||
                    !required.iter().all(|role|contract.inputs.contains_key(*role))||
                    scope.durable&&!contract.inputs.contains_key("frameCount")||
                    !style.is_null()&&!contract.inputs.contains_key("nativeSpatialStyle")||
                    signed["inputs"].as_object().is_some_and(|fields|required.iter().chain(["frameCount","seed","sourcePose","nativeSpatialStyle"].iter()).any(|role|fields.contains_key(*role))){continue;}
                choices.push(json!({"object":object,"action":action,"title":declaration["payload"]["title"],"execution":if scope.durable{"task"}else{"single"}}));
            }
        }
        if q["operation"]=="prepare"{
            let result=json!({"available":!choices.is_empty(),"namespace":self.source.namespace(),"revision":self.source.revision(),"object":id,
                "scope":"exact-native-mechanical-interval","intervalCount":count,"frameCount":scope.frames,"duration":scope.native["duration"],
                "motionSourceCount":pins.len(),"outputFormat":scope.format,"choices":choices,"durable":scope.durable,
                "protected":["rest-scene","camera","Motion-source-revisions","unselected-mechanical-intervals","exact-cut-states"]});
            b.output(&result)?;return Ok(result);
        }
        if q["operation"]!="invoke"{return Err("E_OPERATION: retained spatial animation correction".into());}
        let choice=choices.iter().find(|row|row["object"]==q["productionObject"]&&row["action"]==q["action"]).ok_or("E_PERMISSION: exact compatible retained spatial action")?;
        let(first,end)=interval(q,count)?;let instruction=operative::field(q,"instruction")?.trim();
        if instruction.is_empty(){return Err("E_TYPE: describe the actual temporal correction".into());}
        let source=json!({"namespace":self.source.namespace(),"revision":self.source.revision(),"object":scope.construction});
        let edit=json!({"schema":"asterion.spatial-animation-correction/1","source":source,"firstStep":first,"lastStepExclusive":end});
        let mut provenance=json!({"source":id,"construction":scope.construction,"resource":scope.resource,"firstStep":first,"lastStepExclusive":end,
            "schema":"asterion.retained-spatial-animation-correction/1","edit":edit,"verification":"requires-owned-exact-cut-and-interval-verifier","canonicalPublication":false});
        if scope.durable{
            // The original task, stage and checkpoint were authenticated by
            // retained_spatial_task_inputs; never persist UI playback state.
            provenance["sourceTask"]=json!({"task":q["sourceTask"]["task"],"stage":q["sourceTask"]["stage"],"checkpoint":q["sourceTask"]["checkpoint"]});
        }
        let mut inputs=json!({"instruction":instruction,"nativeInputs":{},"nativeScene":null,"nativeDynamics":null,
            "nativeSpatialCorrection":edit,"motionSources":previous["motionSources"],"view":null,
            "nativeConstruction":previous["nativeConstruction"],"outputFormat":scope.format,"playback":previous["playback"]});
        if scope.durable{inputs["frameCount"]=json!(scope.frames);inputs["sourcePose"]=previous["sourcePose"].clone();}
        if !style.is_null(){inputs["nativeSpatialStyle"]=style.clone();}
        let request=json!({"operation":if scope.durable{"start"}else{"invoke"},"namespace":self.source.namespace(),"revision":self.source.revision(),
            "object":choice["object"],"action":choice["action"],"inputs":inputs,
            "selection":{"namespace":self.source.namespace(),"revision":self.source.revision(),"object":id,"retainedSpatialCorrection":provenance}});
        let extent=crate::native_program::value_bytes(&request,b.limits.memory_bytes,0)?;
        let _request=self.reserve_external(extent.checked_mul(2).ok_or("E_LIMIT: scoped spatial request")?)?;
        let durable=scope.durable;let construction=scope.construction.to_owned();
        let mut result=if durable{self.action_task(&request,b,cancel)?}else{self.action_form(&request,b,cancel)?};
        if !durable{
            let original=self.generated.get(&construction).ok_or("E_INTEGRITY: original spatial construction missing")?;
            let current_id=operative::field(&result,"construction")?;
            let current=self.generated.get(current_id).ok_or("E_INTEGRITY: corrected spatial construction missing")?;
            result["spatialCorrectionEvidence"]=correction_witness(&original["payload"],&current["payload"],&edit,b)?;
        }
        result["correction"]=provenance;b.output(&result)?;Ok(result)
    }
}
/// Before a completed correction is restored into the native view, reconcile
/// the actual solver's exact interval witness to its captured original state.
pub(super) fn verify_spatial_task_result(spec:&TaskSpec,result:&Value,b:&mut Budget<'_>)->Result<()>{
    let scope=&spec.context["selection"]["retainedSpatialCorrection"];
    if scope["schema"]!="asterion.retained-spatial-animation-correction/1"{return Ok(());}
    let edit=&scope["edit"];
    if spec.request["nativeSpatialCorrection"]!=*edit||edit["source"]["namespace"]!=spec.entry.namespace||
        edit["source"]["revision"]!=spec.entry.revision||edit["source"]["object"]!=scope["construction"]{
        return Err("E_INTEGRITY: captured spatial correction request differs from actual selection".into());
    }
    let capture=&spec.context["transientInputs"];
    if capture["namespace"]!=spec.entry.namespace||capture["revision"]!=spec.entry.revision{
        return Err("E_INTEGRITY: captured spatial source revision".into());
    }
    let original=capture["records"].get(operative::field(scope,"construction")?).ok_or("E_INTEGRITY: original spatial state not captured")?;
    let prior=&original["payload"];let current_id=operative::field(result,"construction")?;
    let rows=result["objects"].as_array().ok_or("E_INCOMPLETE: corrected spatial objects")?;
    let current=rows.iter().find(|row|row["id"]==current_id&&row["type"]=="owned:E04-construction").ok_or("E_INTEGRITY: actual corrected spatial state")?;
    let output=result["outputs"].as_array().filter(|rows|rows.len()==1).ok_or("E_INCOMPLETE: actual corrected spatial animation")?;
    let output=output[0].as_str().or_else(||output[0]["object"].as_str()).ok_or("E_INTEGRITY: corrected animation output handle")?;
    let native=rows.iter().find(|row|row["id"]==output&&row["type"]=="media:animation").ok_or("E_INTEGRITY: actual corrected animation object")?;
    let original_output=&spec.context["spatialPresentation"];
    if original_output["source"]!=scope["source"]||original_output["construction"]!=scope["construction"]{
        return Err("E_INTEGRITY: exact original spatial presentation was not captured by the host".into());
    }
    for field in ["frameCount","width","height","duration","mime"]{
        if native["payload"][field]!=original_output[field]{return Err("E_SCOPE: corrected spatial animation changed the retained presentation clock or extent".into());}
    }
    let body=&native["payload"];
    let resource=operative::field(body,"resource")?;
    let format=primary_spatial_format(body,resource,true)?;
    let previous_format=original_output["format"].as_str().or_else(||spec.request["outputFormat"].as_str())
        .ok_or("E_INTEGRITY: captured spatial export format")?;
    if format!=previous_format||spec.request["outputFormat"]!=format{
        return Err("E_SCOPE: corrected spatial animation changed the retained conventional format".into());
    }
    correction_witness(prior,&current["payload"],edit,b)?;Ok(())
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn retained_spatial_archives_and_default_movie_playback_reopen()->Result<()>{
        for (format,mime) in [("ugoira","application/zip"),("mov","video/quicktime")]{
            let mut native=json!({"mime":mime,"exports":[{"resource":"primary","format":format},
                {"resource":"scene","format":"glb"}]});
            assert_eq!(primary_spatial_format(&native,"primary",true)?,format);
            assert_eq!(spatial_playback_request(&json!("auto"),format,true),Some("once"));
            assert_eq!(spatial_playback_request(&json!("once"),format,true),Some("once"));
            assert_eq!(spatial_playback_request(&json!("repeat"),format,true),None);
            native["mime"]=json!("image/apng");
            assert!(primary_spatial_format(&native,"primary",true).is_err());
        }
        let apng=json!({"mime":"image/apng","exports":[{"resource":"primary","format":"apng"}]});
        assert_eq!(primary_spatial_format(&apng,"primary",true)?,"apng");
        assert_eq!(spatial_playback_request(&json!("auto"),"apng",true),Some("auto"));
        assert_eq!(spatial_playback_request(&json!("repeat"),"apng",true),Some("repeat"));
        let ambiguous=json!({"mime":"application/zip","exports":[{"resource":"primary","format":"ugoira"},
            {"resource":"primary","format":"ugoira"}]});
        assert!(primary_spatial_format(&ambiguous,"primary",true).is_err());
        Ok(())
    }
    #[test]fn retained_k04_source_and_clock_survive_new_posed_observation()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(Limits::default(),&cancel);
        let previous=json!({"nativeStyleBinding":{"namespace":"style","revision":"exact","digest":"scope"},
            "nativeStyleObservations":[{"namespace":"style","revision":"exact","mechanism":"signed",
                "clock":{"numerator":1,"denominator":2},"result":{"authoredRule":"matte","sourceComponent":"body",
                    "role":"ink","triangle":3,"probeParameter":0.5,"probeVisibility":"visible"}}]});
        let mut corrected=previous.clone();
        corrected["nativeStyleObservations"][0]["result"]["probeVisibility"]=json!("occluded");
        verify_style_scope(&previous,&corrected,&mut budget)?;
        corrected["nativeStyleObservations"][0]["revision"]=json!("different-source");
        assert!(verify_style_scope(&previous,&corrected,&mut budget).is_err());
        assert!(verify_style_scope(&previous,&json!({}),&mut budget).is_err());
        Ok(())
    }
    #[test]fn spatial_frame_clock_uses_exact_half_open_mechanical_intervals()->Result<()>{
        use operative::contracts::Rational;
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(Limits::default(),&cancel);
        let steps=vec![json!({"clock":{"start":Rational::new(0,1)?,"end":Rational::new(1,1)?,"units":"s"}}),
            json!({"clock":{"start":Rational::new(1,1)?,"end":Rational::new(2,1)?,"units":"s"}})];
        let before=Rational::new((1i64<<54)-1,1u64<<54)?;
        let boundary=Rational::new(1,1)?;
        let total=Rational::new(2,1)?;
        assert_eq!(before.numerator as f64 / before.denominator as f64,1.);
        assert_eq!(mechanical_interval_at(&steps,before,total,&mut budget)?,0);
        assert_eq!(mechanical_interval_at(&steps,boundary,total,&mut budget)?,1);
        assert!(mechanical_interval_at(&steps,total,total,&mut budget).is_err());
        let mut broken=steps;
        broken[1]["clock"]["start"]=json!(Rational::new(5,4)?);
        assert!(mechanical_interval_at(&broken,boundary,total,&mut budget).is_err());
        Ok(())
    }
    #[test]fn interval_selects_actual_mechanical_steps(){
        assert_eq!(interval(&json!({"firstStep":1,"lastStepExclusive":3}),4).unwrap(),(1,3));
        assert!(interval(&json!({"firstStep":3,"lastStepExclusive":5}),4).is_err());
        assert!(interval(&json!({"firstStep":1,"lastStepExclusive":1}),4).is_err());
    }
}
