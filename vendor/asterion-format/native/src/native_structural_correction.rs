//! Contextual E01 correction over actual retained analytic drawings.
//! No drawing editor, second decoder or source-model update is introduced.
use super::*;
use operative::tasks::TaskSpec;

fn state_of(row:&Value)->Result<&Value>{
    if row["type"]!="media:image"||row["payload"]["analyticConstruction"]!=true||
        row["payload"]["nativeConstruction"]["schema"]!="asterion.analytic-drawing-state/1"{
        return Err("E_TYPE: actual retained analytic drawing is required".into());
    }
    let state=&row["payload"]["nativeConstruction"]["state"];
    if !state.is_object()||!state["parameters"].is_array(){return Err("E_INTEGRITY: retained drawing has no native state".into());}
    Ok(state)
}

fn variables(value:&Value,count:usize,b:&mut Budget<'_>,depth:u32,out:&mut BTreeSet<usize>)->Result<()>{
    b.branch()?;
    if depth>b.limits.depth{return Err("E_RESOURCE_EXHAUSTED: exact drawing dependency extent".into());}
    match value{
        Value::Object(fields)=>{
            if let Some(index)=fields.get("variable"){
                let index=usize::try_from(index.as_u64().ok_or("E_TYPE: actual drawing variable index")?)?;
                if index>=count||fields.len()!=1{return Err("E_INTEGRITY: actual drawing variable binding".into());}
                out.insert(index);
            }else{for field in fields.values(){variables(field,count,b,depth+1,out)?;}}
        },
        Value::Array(rows)=>for row in rows{variables(row,count,b,depth+1,out)?;},
        _=>{}
    }
    Ok(())
}

fn feature_scope(state:&Value,feature:&str,b:&mut Budget<'_>)->Result<BTreeSet<usize>>{
    let parameters=state["parameters"].as_array().ok_or("E_TYPE: retained drawing parameters")?;
    let count=parameters.len();
    let mut selected=BTreeSet::new();let mut protected=BTreeSet::new();let mut found=false;
    // A parameter may be changed only if every geometric consumer belongs
    // to the exact selected feature. Joint transforms, cameras and lighting
    // are not local curve/patch parameters and remain protected here.
    for field in ["curves","patches"]{
        for row in state[field].as_array().ok_or("E_TYPE: actual drawing primitives")?{
            if row["feature"]==feature{found=true;variables(row,count,b,0,&mut selected)?;}
            else{variables(row,count,b,0,&mut protected)?;}
        }
    }
    for field in ["joints","camera","lights","materials"]{variables(&state[field],count,b,0,&mut protected)?;}
    if !found{return Err("E_REFERENT: exact native feature is not in this drawing".into());}
    selected.retain(|index|!protected.contains(index)&&parameters[*index]["locked"]!=true);
    Ok(selected)
}

fn compatible_states(base:&Value,alternate:&Value,b:&mut Budget<'_>)->Result<bool>{
    let size=crate::native_program::value_bytes(base,b.limits.memory_bytes,0)?.checked_add(crate::native_program::value_bytes(alternate,b.limits.memory_bytes,0)?).ok_or("E_LIMIT: drawing comparison extent")?;
    b.charge(size.div_ceil(16)+1,0)?;
    let a=base.as_object().ok_or("E_TYPE: actual source drawing state")?;
    let z=alternate.as_object().ok_or("E_TYPE: actual alternate drawing state")?;
    if a.len()!=z.len(){return Ok(false);}
    for (key,value) in a{
        b.charge(1,0)?;
        if key!="parameters"&&z.get(key)!=Some(value){return Ok(false);}
    }
    let ap=base["parameters"].as_array().ok_or("E_TYPE: actual source parameters")?;
    let zp=alternate["parameters"].as_array().ok_or("E_TYPE: actual alternate parameters")?;
    if ap.len()!=zp.len(){return Ok(false);}
    let mut ids=BTreeSet::new();
    for (left,right) in ap.iter().zip(zp){
        b.charge(1,0)?;
        let l=left.as_object().ok_or("E_TYPE: actual drawing parameter")?;
        let r=right.as_object().ok_or("E_TYPE: actual drawing parameter")?;
        if !ids.insert(operative::field(left,"id")?)||left["id"]!=right["id"]||
            l.iter().filter(|(key,_)|!matches!(key.as_str(),"initial"|"locked")).any(|(key,value)|r.get(key)!=Some(value))||
            r.keys().any(|key|!matches!(key.as_str(),"initial"|"locked")&&!l.contains_key(key)){
            return Ok(false);
        }
        for row in [left,right]{
            if row["initial"].as_f64().is_none_or(|value|!value.is_finite()||!(-1.0..=1.0).contains(&value)){
                return Err("E_TYPE: retained normalized drawing value".into());
            }
        }
    }
    Ok(true)
}

fn selected_state(base:&Value,alternate:&Value,feature:&str,b:&mut Budget<'_>)->Result<Option<(Value,Vec<Value>)>>{
    if !compatible_states(base,alternate,b)?{return Ok(None);}
    let editable=feature_scope(base,feature,b)?;
    if editable.is_empty(){return Ok(None);}
    let original=base["parameters"].as_array().ok_or("E_TYPE: retained parameters")?;
    let target=alternate["parameters"].as_array().ok_or("E_TYPE: alternate parameters")?;
    let mut changes=Vec::new();
    for index in &editable{
        if original[*index]["initial"]!=target[*index]["initial"]{
            changes.push(json!({"id":original[*index]["id"],"index":index,"original":original[*index]["initial"],"alternate":target[*index]["initial"]}));
        }
    }
    if changes.is_empty(){return Ok(None);}
    let extent=crate::native_program::value_bytes(base,b.limits.memory_bytes,0)?;
    if extent.checked_mul(4).is_none_or(|n|n>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: actual selected drawing state".into());}
    let mut result=base.clone();
    let parameters=result["parameters"].as_array_mut().ok_or("E_TYPE: retained drawing parameter table")?;
    for index in editable{parameters[index]["initial"]=target[index]["initial"].clone();}
    // This is the chosen alternative, not a human-authored parameter edit.
    // The existing owned solver rechecks the exact state and all hard
    // constraints, with every parameter locked for this scoped realization.
    Ok(Some((result,changes)))
}

impl NativeSession{
    fn drawing_record<'a>(&'a self,id:&str,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<&'a Value>{
        let row=self.generated.get(id).ok_or("E_REFERENT: actual retained drawing")?;
        state_of(row)?;
        let construction=operative::field(&row["payload"],"construction")?;
        let native=self.generated.get(construction).ok_or("E_INTEGRITY: retained native drawing construction missing")?;
        if native["type"]!="owned:E01-construction"||
            native["payload"]["native"]["nativeConstruction"]!=row["payload"]["nativeConstruction"]{
            return Err("E_INTEGRITY: selected drawing and construction disagree".into());
        }
        for (id,record) in [(id,row),(construction,native)]{
            self.retained_output_right(id,&record["payload"],"local")?;
            self.check_output_retention(&record["payload"]["consumption"],"local",cancel)?;
        }
        b.charge(crate::native_program::value_bytes(row,b.limits.memory_bytes,0)?.div_ceil(32)+1,0)?;
        Ok(row)
    }

    pub(super) fn structural_correction(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        if self.output_only||self.foreign_request(q)||q["hostView"]==true||q["outputView"]==true||!self.compute||
            self.source.reader.manifest().manifest.profile!=Some(Profile::Executable(1))||
            q["namespace"]!=self.source.namespace()||q["revision"]!=self.source.revision()||
            self.task_runtime.as_ref().is_none_or(|host|host["taskGrant"]!=true||host["executionAuthorized"]!=true||host["directRetention"]==true){
            return Ok(json!({"available":false,"reason":"exact local analytic-drawing task authority is required"}));
        }
        if q.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),"method"|"operation"|"namespace"|"revision"|"expected"|"object"|
            "feature"|"alternate"|"productionObject"|"action"|"budget"))){return Err("E_PERMISSION: structural correction selects actual results only".into());}
        let id=operative::field(q,"object")?;
        let base=match self.drawing_record(id,b,&cancel){Ok(row)=>row,Err(error)=>{
            if q["operation"]=="prepare"{return Ok(json!({"available":false,"reason":error.to_string()}));}return Err(error);
        }};
        let state=state_of(base)?;
        let root=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual drawing producer profile")?;
        let root=self.source.record("objects",&root.object.to_string(),b)?.ok_or("E_INCOMPLETE: actual drawing profile")?;
        let mut actions=Vec::new();
        for object in root["payload"]["content"]["executable.production"].as_array().into_iter().flatten(){
            b.branch()?;let object=object.as_str().ok_or("E_TYPE: actual drawing declaration")?;
            let record=self.source.record("objects",object,b)?.ok_or("E_REFERENT: actual drawing declaration")?;
            let declaration=&record["payload"]["contextualOperations"]["retainedDrawingCorrection"];
            if declaration["schema"]!="asterion.retained-drawing-correction/1"{continue;}
            for (name,action) in record["payload"]["actions"].as_object().into_iter().flatten(){
                if action["continuationProtocol"]!="asterion.continuation/1"{continue;}
                let binding=json!({"namespace":self.source.namespace(),"revision":self.source.revision(),"object":object,"action":name});
                let(_,_,signed,mechanism,_)=self.action_task_binding(&binding,b)?;
                let contract:operative::contracts::Contract=serde_json::from_value(mechanism["payload"]["requestContract"].clone())?;
                if !contract.effects.is_empty()||!["nativeDrawing","editableParameters","drawingConstraints","task","selection","instruction","seed"].iter().all(|role|contract.inputs.contains_key(*role))||
                    signed["inputs"].as_object().is_some_and(|fields|["nativeDrawing","editableParameters","drawingConstraints","task","selection","instruction","seed"].iter().any(|role|fields.contains_key(*role))){continue;}
                actions.push(json!({"object":object,"action":name,"title":record["payload"]["title"]}));
            }
        }
        if actions.is_empty(){return Ok(json!({"available":false,"reason":"no actual enrolled native analytic drawing correction"}));}
        let mut features=BTreeMap::new();
        for field in ["curves","patches"]{
            for row in state[field].as_array().ok_or("E_TYPE: actual native drawing primitives")?{
                b.branch()?;if let Some(feature)=row["feature"].as_str(){
                    if !feature_scope(state,feature,b)?.is_empty(){features.entry(feature.to_owned()).or_insert_with(||row["role"].as_str().unwrap_or(feature).to_owned());}
                }
            }
        }
        if q["operation"]=="prepare"{
            let mut rows=Vec::new();
            for (feature,label) in &features{
                let mut alternatives=Vec::new();
                for (other,row) in self.generated.iter(){
                    b.branch()?;if other==id||state_of(row).is_err(){continue;}
                    let alternate=match self.drawing_record(other,b,&cancel){Ok(value)=>value,Err(_)=>continue};
                    if let Some((_candidate,changes))=selected_state(state,state_of(alternate)?,feature,b)?{
                        let value=json!({"object":other,"title":alternate["payload"]["title"],"resource":alternate["payload"]["resource"],
                            "mime":alternate["payload"]["mime"],"changedParameterCount":changes.len()});
                        b.output(&value)?;alternatives.push(value);
                    }
                    if alternatives.len()>=32{break;}
                }
                if !alternatives.is_empty(){rows.push(json!({"feature":feature,"label":label,"alternatives":alternatives}));}
                if rows.len()>=64{break;}
            }
            let result=json!({"available":!rows.is_empty(),"scope":"retained-native-drawing-feature","namespace":self.source.namespace(),"revision":self.source.revision(),
                "object":id,"features":rows,"actions":actions,"requiresCompatibleRetainedAlternate":true,
                "reason":if rows.is_empty(){Some("Retain a structurally compatible alternate drawing with a different exclusively bound feature.")}else{None}});
            b.output(&result)?;return Ok(result);
        }
        if q["operation"]!="invoke"{return Err("E_OPERATION: actual structural correction".into());}
        let feature=operative::field(q,"feature")?;
        if !features.contains_key(feature){return Err("E_SCOPE: feature has no exclusively bound editable native construction".into());}
        let other=operative::field(q,"alternate")?;
        if id==other{return Err("E_SCOPE: distinct actual alternate drawing required".into());}
        let alternate=self.drawing_record(other,b,&cancel)?;
        let (candidate,changes)=selected_state(state,state_of(alternate)?,feature,b)?.ok_or("E_SCOPE: alternate drawing cannot supply this exact selected feature")?;
        let choice=actions.iter().find(|row|row["object"]==q["productionObject"]&&row["action"]==q["action"]).ok_or("E_PERMISSION: exact enrolled drawing action")?;
        let selection=json!({"namespace":self.source.namespace(),"revision":self.source.revision(),"object":id,"feature":feature,
            "retainedDrawingCorrection":{"schema":"asterion.retained-drawing-correction/1","base":id,"alternate":other,
                "feature":feature,"expectedState":operative::digest("retained-drawing-state",&candidate)?,"changed":changes}});
        let request=json!({"operation":"start","namespace":self.source.namespace(),"revision":self.source.revision(),
            "object":choice["object"],"action":choice["action"],"selection":selection,"inputs":{
                "instruction":format!("Correct selected {feature} using the retained alternate"),"nativeDrawing":candidate,
                "editableParameters":[],"drawingConstraints":[],"nativeConstruction":null,
                "task":{"retainedDrawingCorrection":selection["retainedDrawingCorrection"]}}});
        let mut result=self.action_task(&request,b,cancel)?;
        result["correction"]=selection["retainedDrawingCorrection"].clone();b.output(&result)?;Ok(result)
    }
}

/// Independently reject an admitted retained structural result unless the
/// actual authenticated source and alternate imply precisely its native state.
pub(super) fn verify_drawing_result(spec:&TaskSpec,result:&Value,b:&mut Budget<'_>)->Result<()>{
    let scope=&spec.context["selection"]["retainedDrawingCorrection"];
    if scope["schema"]!="asterion.retained-drawing-correction/1"{return Ok(());}
    if spec.request["task"]["retainedDrawingCorrection"]!=*scope||spec.request["editableParameters"]!=json!([])||
        spec.request["drawingConstraints"]!=json!([]){return Err("E_INTEGRITY: retained drawing correction scope differs".into());}
    let capture=&spec.context["transientInputs"];
    if capture["namespace"]!=spec.entry.namespace||capture["revision"]!=spec.entry.revision{return Err("E_INTEGRITY: retained drawing source pin".into());}
    let base=capture["records"].get(operative::field(scope,"base")?).ok_or("E_INTEGRITY: actual original drawing not captured")?;
    let alternate=capture["records"].get(operative::field(scope,"alternate")?).ok_or("E_INTEGRITY: actual alternate drawing not captured")?;
    let (expected,changes)=selected_state(state_of(base)?,state_of(alternate)?,operative::field(scope,"feature")?,b)?
        .ok_or("E_INTEGRITY: actual retained feature variation no longer resolves")?;
    if expected!=spec.request["nativeDrawing"]||scope["expectedState"]!=operative::digest("retained-drawing-state",&expected)?||scope["changed"]!=json!(changes){
        return Err("E_INTEGRITY: submitted native state differs from the exact selected variation".into());
    }
    let objects=result["objects"].as_array().ok_or("E_INCOMPLETE: actual corrected drawing objects")?;
    let outputs=result["outputs"].as_array().filter(|rows|rows.len()==1).ok_or("E_INCOMPLETE: actual single corrected drawing")?;
    let corrected=objects.iter().find(|row|row["id"]==outputs[0]).ok_or("E_INTEGRITY: actual corrected drawing object")?;
    let state=state_of(corrected)?;
    if !compatible_states(&expected,state,b)?{return Err("E_INTEGRITY: corrected drawing changed protected native geometry or constraints".into());}
    let expected_params=expected["parameters"].as_array().ok_or("E_TYPE: expected drawing parameters")?;
    let actual=state["parameters"].as_array().ok_or("E_TYPE: actual corrected parameters")?;
    for (left,right) in expected_params.iter().zip(actual){
        b.charge(1,0)?;
        if left["initial"]!=right["initial"]||right["locked"]!=true{return Err("E_INTEGRITY: corrected drawing changed a frozen native parameter".into());}
    }
    Ok(())
}
