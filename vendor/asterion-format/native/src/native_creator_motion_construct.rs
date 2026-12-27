//! Compile explicitly described finite motion into an owned executable law.
//! Every field must be jointly acquired and literal-anchored to the exact
//! source. No inferred displacement, rig target, interpolation, or units.
use super::*;
use sha2::{Digest,Sha256};
type Keys=BTreeMap<u64,(f64,[f64;2],Value)>;
fn scalar(raw:&str,time:bool)->Option<f64>{
    let v=raw.trim();
    let(s,scale)=if time{
        if let Some(s)=v.strip_suffix("ms"){(s,0.001)}else if let Some(s)=v.strip_suffix("s"){(s,1.)}else{return None}
    }else if let Some(s)=v.strip_suffix('%'){(s,0.01)}else{(v,1.)};
    let value=s.trim().parse::<f64>().ok()?*scale;
    (value.is_finite()&&(!time||value>=0.)).then_some(if value==0.{0.}else{value})
}
fn screen(target:&str)->bool{
    let parts=target.split('/').collect::<Vec<_>>();
    parts.len()==3&&parts[0]=="screen"&&parts[1..].iter().all(|s|matches!(*s,"0"|"1"|"2"|"3"))
}
pub(super) fn acquire(context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let goals=&context["task"]["objective"]["goals"];
    if goals["motionDescription"]!=true{return Ok(None)}
    let Some(root)=goals["authoredConceptSha256"].as_str()else{return Ok(None)};
    let mut rows=context["task"]["evidence"].as_array().into_iter().flatten().filter(|r|r["root"]==root&&r["sha256"]==root);
    let Some(row)=rows.next()else{return Ok(None)};if rows.next().is_some(){return Ok(None)}
    let native=&row["native"];if native["claimsCanonicalTruth"]!=false{return Ok(None)}
    let mut texts=native["observations"].as_array().into_iter().flatten().filter_map(|r|r["selection"]["text"].as_str());
    let Some(raw)=texts.next()else{return Ok(None)};
    b.charge(raw.len()as u64/8+1,c)?;
    if texts.next().is_some()||row["bytes"]!=raw.len()||format!("{:x}",Sha256::digest(raw.as_bytes()))!=root{return Ok(None)}
    let graph=&native["semanticRelations"]["textual"];
    let mut tracks=BTreeMap::<String,Keys>::new();let mut conflicting=BTreeSet::new();
    for record in graph["jointSourceIncidence"].as_array().into_iter().flatten(){
        b.charge(1,c)?;
        if ["condition","exception"].iter().any(|key|record["jointFields"].get(*key).is_some()){continue;}
        let mut fields=BTreeMap::new();
        for field in ["target","frame","units","effect","interpolation","time","x","y"]{
            if let Some(item)=motion_clock::exact_agreed(record,field,raw,graph,b,c)?{fields.insert(field,item);}
        }
        if fields.len()!=8{continue}
        let get=|key:&str|fields[key].0;
        let target=get("target");
        if !screen(target)||get("frame")!="normalised-screen-xy-down"||get("units")!="frame-fraction"||
            get("effect")!="displacement"||get("interpolation")!="linear"{continue}
        // Each field identifies a distinct exact source occurrence. No values
        // may be inferred from incidental repeated text in another role.
        let mut spans=fields.values().map(|(_,span)|*span).collect::<Vec<_>>();spans.sort_unstable();
        if spans.windows(2).any(|p|p[0].1>p[1].0){continue}
        let(Some(t),Some(x),Some(y))=(scalar(get("time"),true),scalar(get("x"),false),scalar(get("y"),false))else{continue};
        let support=json!({"sourceRoot":root,"window":record["window"],"objectPointer":record["objectPointer"],
            "literalRoles":fields.iter().map(|(key,(literal,span))|(*key,json!({"literal":literal,"byteSpan":span}))).collect::<BTreeMap<_,_>>()});
        let size=crate::native_program::value_bytes(&support,b.max_bytes,0)?;b.reserve(size+512)?;
        let entries=tracks.entry(target.to_owned()).or_default();
        if let Some(prior)=entries.get(&t.to_bits()){
            if prior.1!=[x,y]{conflicting.insert(target.to_owned());}
        }else{entries.insert(t.to_bits(),(t,[x,y],support));}
    }
    let mut drivers=serde_json::Map::new();let mut evidence=Vec::new();
    for(target,keys)in tracks{
        if conflicting.contains(&target)||keys.len()<2{continue}
        // Non-negative f64 bit ordering is numeric ordering. Original keys
        // never wrap or extrapolate, including exact endpoint support.
        let points=keys.into_values().collect::<Vec<_>>();
        let segments=points.windows(2).map(|p|json!({"start":p[0].0,"end":p[1].0,"first":p[0].1,"last":p[1].1})).collect::<Vec<_>>();
        let driver=json!({"target":target,"frame":"normalised-screen-xy-down","units":"frame-fraction","effect":"displacement",
            "basis":"finite-linear","timeDomain":"finite","interval":[points[0].0,points.last().unwrap().0],"discontinuities":[],"segments":segments});
        // Verify actual numerical endpoint enactment before admitting the
        // derivation, not a label claiming the proposed motion is correct.
        let mut valid=true;
        for (t,pos,_) in &points{
            b.charge(segments.len()as u64+1,c)?;
            match crate::knowledge_native::driver_at(&driver,*t){
                Ok((v,_))if v.len()==2&&v.iter().zip(pos).all(|(a,z)|(a-z).abs()<=1e-12*a.abs().max(z.abs()).max(1.))=>{},
                _=>{valid=false;break}
            }
        }
        if !valid{continue}
        let id=format!("authored-{target}");drivers.insert(id.clone(),driver);
        evidence.push(json!({"driver":id,"sourceRoot":root,"keyWitnesses":points.into_iter().map(|(time,position,witness)|json!({"time":time,"position":position,"witness":witness})).collect::<Vec<_>>()}));
    }
    if drivers.is_empty(){return Ok(None)}
    Ok(Some(json!({"schema":"asterion.creator-authored-finite-motion/1","sourceRoot":root,"drivers":drivers,"keyframeEvidence":evidence,
        "conflictingTargets":conflicting,"sourceRolesUnanimous":true,"interpolationExplicitlyAuthored":true,"physicalMotionObserved":false,
        "canonicalTruth":false,"independentlyAccepted":false})))
}
fn contract()->Value{
    let roles=|keys:&[&str]|json!(keys.iter().map(|key|(*key,json!({"semantic_id":format!("asterion:motion/{key}"),"native_type":format!("motion:{key}"),
        "schema_revision":"asterion.native/1","shape":[],"unit":null,"frame":null,"orientation":null,"range":{"lower":null,"upper":null},
        "statuses":["known","unknown","conflicted","inapplicable"]}))).collect::<BTreeMap<_,_>>());
    json!({"id":"asterion.motion.sample-timeline/1","version":1,"owner_revision":"self","inputs":roles(&["times"]),
        "outputs":roles(&["drivers","scope","receiverModified"]),"effects":[],"preconditions":[{"op":"present","value":{"path":"/times"}}],
        "postconditions":[],"numeric_policy":"strict-reference-v1","fidelity":{},"reference_checks":[],"applicability":"owned-motion-sample-timeline"})
}
pub(super) fn enact(candidate:&mut Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if candidate["derivative"]!="K06"{return Ok(Value::Null)}
    let Some(report)=acquire(context,b,c)?else{return Ok(Value::Null)};
    let op="motion.sample-timeline";let role="creator-authored-finite-timeline";
    let policy=&context["ownerExportPolicy"];
    if !policy.is_object()||!candidate["data"]["motion"].is_object()||!candidate["operations"].is_object()||!candidate["exports"].is_object()||
        candidate["operations"].get(op).is_some()||candidate["exports"].get(op).is_some()||
        candidate["mechanisms"].as_array().is_none_or(|rows|rows.iter().any(|row|row["key"]==role))||
        candidate["data"]["motion"]["drivers"].as_object().is_some_and(|a|!a.is_empty())||
        (!candidate["data"]["motion"]["drivers"].is_null()&&!candidate["data"]["motion"]["drivers"].is_object()){
        return Ok(json!({"schema":"asterion.creator-authored-finite-motion-enactment/1","state":"unresolved-existing-motion-authority",
            "sourceLaw":report,"canonicalTruth":false,"independentlyAccepted":false}))
    }
    let mut proposed=candidate.clone();
    proposed["data"]["motion"]["drivers"]=report["drivers"].clone();
    proposed["data"]["motion"]["authoredFiniteConstruction"]=report.clone();
    let reference=json!({"nativeRef":role});let boundary=contract();
    // Reopen current owned revision rather than bake a copy of the initial
    // driver into the program. Canonical edited drivers remain independent.
    let query=json!({"op":"native.query","request":{"op":"record","fields":{"operation":{"op":"const","value":"get"},
        "kind":{"op":"const","value":"objects"},"revision":{"op":"const","value":"self"},
        "id":{"op":"const","value":{"nativeRef":"$profile"}},"limit":{"op":"const","value":1}}}});
    let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},
        "body":{"op":"let","bindings":[{"name":"profile","value":query}],"body":{"op":"motion.sample-authored-finite",
            "drivers":{"op":"get","value":{"op":"var","name":"profile"},"path":"/records/0/payload/data/motion/drivers"},
            "times":{"op":"input","path":"/times"}}}});
    proposed["mechanisms"].as_array_mut().unwrap().push(json!({"key":role,"kernel":"native.program","mode":"deterministic","program":program,"contract":boundary}));
    proposed["operations"][op]=reference.clone();
    proposed["exports"][op]=json!({"object":reference,"contract":boundary,"policy":policy,"closureRoots":[
        {"table":"mechanisms","id":reference},{"table":"objects","id":{"nativeRef":"$profile"}}]});
    let size=crate::native_program::value_bytes(&proposed,b.max_bytes,0)?;b.reserve(size.checked_mul(3).ok_or("E_LIMIT: authored Motion proposal")?)?;
    *candidate=proposed;
    Ok(json!({"schema":"asterion.creator-authored-finite-motion-enactment/1","state":"source-derived-owned-finite-operation",
        "sourceLaw":report,"operation":op,"canonicalTruth":false,"independentlyAccepted":false}))
}

// Independent source law extension: leave the original driver's roster and
// all of its existing operations exactly intact. Separate signed sampling
// avoids accidentally changing a learned responsive state's dimensions or
// duplicating an existing periodic contribution in the old sampler.
pub(super) fn enact_composed(candidate:&mut Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if candidate["derivative"]!="K06"{return Ok(Value::Null)}
    let Some(existing)=candidate["data"]["motion"]["drivers"].as_object().filter(|r|!r.is_empty())else{return enact(candidate,context,b,c)};
    let Some(report)=acquire(context,b,c)?else{return Ok(Value::Null)};
    let op="motion.sample-authored-timeline";let role="creator-authored-composed-timeline";
    let policy=&context["ownerExportPolicy"];
    if !policy.is_object()||!candidate["operations"].is_object()||!candidate["exports"].is_object()||
        candidate["operations"].get(op).is_some()||candidate["exports"].get(op).is_some()||
        candidate["data"]["motion"].get("authoredFiniteConstruction").is_some()||
        candidate["mechanisms"].as_array().is_none_or(|rows|rows.iter().any(|row|row["key"]==role)){
        return Ok(json!({"schema":"asterion.creator-authored-composed-motion/1","state":"unresolved-existing-motion-authority","sourceLaw":report,
            "canonicalTruth":false,"independentlyAccepted":false}))
    }
    let mut occupied=BTreeSet::new();
    for driver in existing.values(){
        b.charge(1,c)?;
        let Some(target)=driver["target"].as_str().filter(|s|!s.is_empty())else{return Ok(json!({
            "schema":"asterion.creator-authored-composed-motion/1","state":"unresolved-existing-motion-target","sourceLaw":report,
            "canonicalTruth":false,"independentlyAccepted":false}))};
        occupied.insert(target);
    }
    // Only genuinely disjoint screen targets. Keep overlap available in
    // the proposal receipt rather than overriding existing driver authority.
    let mut disjoint=serde_json::Map::new();let mut overlapping=Vec::new();
    for(id,driver)in report["drivers"].as_object().ok_or("E_TYPE: exact authored finite drivers")?{
        b.charge(1,c)?;
        let target=driver["target"].as_str().ok_or("E_TYPE: exact authored finite target")?;
        if occupied.contains(target)||existing.contains_key(id){overlapping.push(id.clone());}
        else{disjoint.insert(id.clone(),driver.clone());}
    }
    if disjoint.is_empty(){return Ok(json!({"schema":"asterion.creator-authored-composed-motion/1","state":"unresolved-overlapping-motion-targets",
        "sourceLaw":report,"overlappingDrivers":overlapping,"canonicalTruth":false,"independentlyAccepted":false}))}
    let mut proposed=candidate.clone();let mut retained=report.clone();
    let retained_keys=report["keyframeEvidence"].as_array().ok_or("E_TYPE: acquired authored finite key witnesses")?
        .iter().filter(|v|v["driver"].as_str().is_some_and(|id|disjoint.contains_key(id))).cloned().collect::<Vec<_>>();
    retained["drivers"]=Value::Object(disjoint);
    retained["keyframeEvidence"]=json!(retained_keys);
    retained["coexistsWithIndependentDriverRoster"]=json!(true);
    retained["overlappingDriversNotEnacted"]=json!(overlapping);
    proposed["data"]["motion"]["authoredFiniteConstruction"]=retained.clone();
    let reference=json!({"nativeRef":role});let mut boundary=contract();
    boundary["id"]=json!("asterion.motion.sample-authored-timeline/1");
    boundary["applicability"]=json!("owned-motion-sample-authored-timeline");
    let query=json!({"op":"native.query","request":{"op":"record","fields":{"operation":{"op":"const","value":"get"},
        "kind":{"op":"const","value":"objects"},"revision":{"op":"const","value":"self"},
        "id":{"op":"const","value":{"nativeRef":"$profile"}},"limit":{"op":"const","value":1}}}});
    let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},
        "body":{"op":"let","bindings":[{"name":"profile","value":query}],"body":{"op":"motion.sample-authored-finite",
            "drivers":{"op":"get","value":{"op":"var","name":"profile"},"path":"/records/0/payload/data/motion/authoredFiniteConstruction/drivers"},
            "times":{"op":"input","path":"/times"}}}});
    proposed["mechanisms"].as_array_mut().unwrap().push(json!({"key":role,"kernel":"native.program","mode":"deterministic","program":program,"contract":boundary}));
    proposed["operations"][op]=reference.clone();
    proposed["exports"][op]=json!({"object":reference,"contract":boundary,"policy":policy,"closureRoots":[
        {"table":"mechanisms","id":reference},{"table":"objects","id":{"nativeRef":"$profile"}}]});
    let size=crate::native_program::value_bytes(&proposed,b.max_bytes,0)?;b.reserve(size.checked_mul(3).ok_or("E_LIMIT: composed Motion proposal")?)?;
    *candidate=proposed;
    Ok(json!({"schema":"asterion.creator-authored-composed-motion/1","state":"source-derived-owned-composed-operation",
        "sourceLaw":report,"enactedSourceLaw":retained,"operation":op,"canonicalTruth":false,"independentlyAccepted":false}))
}

pub(super) fn sample(drivers:&Value,times:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let drivers=drivers.as_object().ok_or("E_TYPE: owned authored finite Motion drivers")?;
    let times=times.as_array().ok_or("E_TYPE: actual sample clock")?;
    let mut outputs=Vec::new();
    for(id,driver)in drivers{
        b.charge(1,c)?;
        if driver["basis"]!="finite-linear"||driver["timeDomain"]!="finite"||driver["effect"]!="displacement"||
            driver["frame"]!="normalised-screen-xy-down"||driver["units"]!="frame-fraction"||
            driver["target"].as_str().is_none_or(|s|!screen(s)){return Err("E_TYPE: exact authored finite Motion descriptor".into())}
        let interval=driver["interval"].as_array().filter(|a|a.len()==2).ok_or("E_TYPE: actual finite Motion bounds")?;
        let start=interval[0].as_f64().ok_or("E_TYPE: finite Motion start")?;let end=interval[1].as_f64().ok_or("E_TYPE: finite Motion end")?;
        let count=driver["segments"].as_array().ok_or("E_TYPE: finite Motion segments")?.len();
        if count==0||start<0.||start>=end{return Err("E_TYPE: finite Motion interval".into())}
        let mut samples=Vec::new();
        for time in times{
            b.charge(count as u64+1,c)?;b.reserve(512)?;
            let t=time.as_f64().filter(|v|v.is_finite()).ok_or("E_TYPE: exact finite Motion sample time")?;
            let value=if t<start||t>end{json!({"time":t,"state":"out-of-observation-support","value":null,"derivative":null,"interval":interval,"wrap":false})}
                else{let (v,d)=crate::knowledge_native::driver_at(driver,t)?;
                    if v.len()!=2||d.len()!=2{return Err("E_TYPE: actual screen displacement width".into())}
                    json!({"time":t,"state":"supported-finite-motion","value":v,"derivative":d,"interval":interval,"wrap":false})};
            samples.push(value);
        }
        outputs.push(json!({"id":id,"target":driver["target"],"frame":driver["frame"],"units":driver["units"],"samples":samples}));
    }
    Ok(json!({"drivers":outputs,"scope":"task-state","receiverModified":false}))
}
