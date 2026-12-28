//! Compile explicitly described finite motion into an owned executable law.
//! Every field must be jointly acquired and literal-anchored to the exact
//! source. No inferred displacement, rig target, interpolation, or units.
use super::*;
use sha2::{Digest,Sha256};
type Keys=BTreeMap<u64,(f64,Vec<f64>,Value)>;
#[derive(Clone,PartialEq)]
struct TrackScope{frame:String,units:String,effect:String,parent:Option<String>}
struct Track{scope:TrackScope,keys:Keys,binding:Option<Value>,binding_witness:Option<Value>,binding_conflicted:bool}
fn joint(target:&str)->bool{
    target.strip_prefix("joint/").is_some_and(|s|!s.trim().is_empty()&&s.trim()==s&&!s.chars().any(char::is_control))
}
// Parent-local metres are not screen fractions. Both the exact joint target
// and declared parent must be retained for later receiver correspondence.
fn width(driver:&Value)->Option<usize>{
    let target=driver["target"].as_str()?;
    match (driver["frame"].as_str()?,driver["units"].as_str()?,driver["effect"].as_str()?){
        ("normalised-screen-xy-down","frame-fraction","displacement") if screen(target)=>Some(2),
        ("parent-local-xyz","m","translation-displacement") if joint(target)&&driver["parent"].as_str().is_some_and(|s|!s.trim().is_empty()&&s.trim()==s&&!s.chars().any(char::is_control))=>Some(3),
        _=>None,
    }
}
fn metres(raw:&str)->Option<f64>{
    let text=raw.trim();
    let value=text.strip_suffix('m').unwrap_or(text).trim().parse::<f64>().ok()?;
    value.is_finite().then_some(if value==0.{0.}else{value})
}
const REST_FIELDS:[&str;10]=["restX","restY","restZ","restQx","restQy","restQz","restQw","restSx","restSy","restSz"];
fn receiver_binding(fields:&BTreeMap<&str,(&str,(usize,usize))>,target:&str,parent:&str)->Option<Value>{
    let numeric=|keys:&[&str],metric:bool|keys.iter().map(|key|{
        let v=fields.get(key)?.0;
        if metric{metres(v)}else{v.trim().parse::<f64>().ok().filter(|x|x.is_finite())}
    }).collect::<Option<Vec<f64>>>();
    let translation=numeric(&REST_FIELDS[..3],true)?;
    let rotation=numeric(&REST_FIELDS[3..7],false)?;
    let norm=rotation.iter().map(|x|x*x).sum::<f64>();
    if !norm.is_finite()||(norm-1.).abs()>1e-6{return None}
    let mut binding=json!({"joint":target.strip_prefix("joint/")?,
        "parent":if parent=="<none>"{Value::Null}else{json!(parent)},
        "restTranslation":translation,"restRotation":rotation});
    if REST_FIELDS[7..].iter().any(|key|fields.contains_key(key)){
        let scale=numeric(&REST_FIELDS[7..],false)?;
        if scale.iter().any(|v|*v==0.){return None}
        binding["restScale"]=json!(scale);
    }
    Some(binding)
}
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
    let mut tracks=BTreeMap::<String,Track>::new();let mut conflicting=BTreeSet::new();
    for record in graph["jointSourceIncidence"].as_array().into_iter().flatten(){
        b.charge(1,c)?;
        if ["condition","exception"].iter().any(|key|record["jointFields"].get(*key).is_some()){continue;}
        let mut fields=BTreeMap::new();
        for field in ["target","frame","units","effect","interpolation","time","x","y"]{
            if let Some(item)=motion_clock::exact_agreed(record,field,raw,graph,b,c)?{fields.insert(field,item);}
        }
        if fields.len()!=8||fields["interpolation"].0!="linear"{continue}
        let target=fields["target"].0;
        let mut scope=TrackScope{frame:fields["frame"].0.into(),units:fields["units"].0.into(),effect:fields["effect"].0.into(),parent:None};
        let spatial=goals["optionalExactAuthoredFiniteMotion"]["spatialPolicy"]=="parent-local-translation/1"&&scope.frame=="parent-local-xyz"&&scope.units=="m"&&scope.effect=="translation-displacement"&&joint(target);
        if spatial{
            // The authored parent identifies the local coordinate chart.
            // Neither a node ordinal nor a source name alone establishes a
            // match to a particular receiver bind skeleton.
            for field in ["z","parent"]{
                if let Some(item)=motion_clock::exact_agreed(record,field,raw,graph,b,c)?{fields.insert(field,item);}
            }
            if fields.len()!=10{continue}
            scope.parent=Some(fields["parent"].0.into());
        }else if !(screen(target)&&scope.frame=="normalised-screen-xy-down"&&scope.units=="frame-fraction"&&scope.effect=="displacement"){continue}
        let descriptor=json!({"target":target,"frame":scope.frame,"units":scope.units,"effect":scope.effect,"parent":scope.parent});
        let Some(dim)=width(&descriptor)else{continue};
        // Every role identifies a distinct actual literal in the source.
        let mut spans=fields.values().map(|(_,span)|*span).collect::<Vec<_>>();spans.sort_unstable();
        if spans.windows(2).any(|p|p[0].1>p[1].0){continue}
        let Some(t)=scalar(fields["time"].0,true)else{continue};
        let axes=if dim==2{&["x","y"][..]}else{&["x","y","z"][..]};
        let Some(position)=axes.iter().map(|axis|if dim==2{scalar(fields[*axis].0,false)}else{metres(fields[*axis].0)}).collect::<Option<Vec<_>>>()else{continue};
        let declared_binding=dim==3&&REST_FIELDS.iter().any(|key|record["jointFields"].get(*key).is_some());
        // Optional bind evidence can fail without erasing independently
        // supported motion keys. Its own exact literal role spans must be
        // disjoint from every trajectory role.
        let mut bind_fields=fields.clone();
        if declared_binding{
            for field in REST_FIELDS{
                if let Some(item)=motion_clock::exact_agreed(record,field,raw,graph,b,c)?{bind_fields.insert(field,item);}
            }
        }
        let mut bind_spans=bind_fields.values().map(|(_,span)|*span).collect::<Vec<_>>();bind_spans.sort_unstable();
        let binding=if bind_spans.windows(2).any(|p|p[0].1>p[1].0){None}
            else{scope.parent.as_deref().and_then(|parent|receiver_binding(&bind_fields,target,parent))};
        let support=json!({"sourceRoot":root,"window":record["window"],"objectPointer":record["objectPointer"],
            "literalRoles":fields.iter().map(|(key,(literal,span))|(*key,json!({"literal":literal,"byteSpan":span}))).collect::<BTreeMap<_,_>>()});
        let size=crate::native_program::value_bytes(&support,b.max_bytes,0)?;b.reserve(size+512)?;
        let track=tracks.entry(target.to_owned()).or_insert_with(||Track{scope:scope.clone(),keys:BTreeMap::new(),binding:None,binding_witness:None,binding_conflicted:false});
        if track.scope!=scope{conflicting.insert(target.to_owned());continue}
        if declared_binding{
            match binding{
                Some(binding) if track.binding.as_ref().is_none_or(|prior|prior==&binding)=>{
                    // A second occurrence at the same time may carry the
                    // only explicit bind chart; retain that independent
                    // literal witness even when no new motion key is added.
                    if track.binding.is_none(){
                        let witness=json!({"sourceRoot":root,"window":record["window"],"objectPointer":record["objectPointer"],
                            "literalRoles":bind_fields.iter().map(|(key,(literal,span))|(*key,json!({"literal":literal,"byteSpan":span}))).collect::<BTreeMap<_,_>>()});
                        b.reserve(crate::native_program::value_bytes(&witness,b.max_bytes,0)?+512)?;
                        track.binding_witness=Some(witness);
                    }
                    track.binding=Some(binding);
                },
                _=>track.binding_conflicted=true,
            }
        }
        let entries=&mut track.keys;
        if let Some(prior)=entries.get(&t.to_bits()){
            if prior.1!=position{conflicting.insert(target.to_owned());}
        }else{entries.insert(t.to_bits(),(t,position,support));}
    }
    let mut drivers=serde_json::Map::new();let mut evidence=Vec::new();
    for(target,track)in tracks{
        let Track{scope,keys,binding,binding_witness,binding_conflicted}=track;
        if conflicting.contains(&target)||keys.len()<2{continue}
        // Non-negative f64 bit ordering is numeric ordering. Original keys
        // never wrap or extrapolate, including exact endpoint support.
        let points=keys.into_values().collect::<Vec<_>>();
        let segments=points.windows(2).map(|p|json!({"start":p[0].0,"end":p[1].0,"first":p[0].1,"last":p[1].1})).collect::<Vec<_>>();
        let mut driver=json!({"target":target,"frame":scope.frame,"units":scope.units,"effect":scope.effect,
            "basis":"finite-linear","timeDomain":"finite","interval":[points[0].0,points.last().unwrap().0],"discontinuities":[],"segments":segments});
        if let Some(parent)=scope.parent{
            driver["parent"]=json!(parent);
            driver["representation"]=json!("native-3d");
            driver["receiverBindingRequired"]=json!(true);
            if binding_conflicted{driver["receiverBindingState"]=json!("conflicting-or-incomplete-source-bind-evidence");}
            else if let Some(binding)=binding{driver["receiverBinding"]=binding;driver["receiverBindingState"]=json!("exact-authored-bind-description");}
            else{driver["receiverBindingState"]=json!("unresolved-source-bind-description");}
        }
        // Verify actual numerical endpoint enactment before admitting the
        // derivation, not a label claiming the proposed motion is correct.
        let mut valid=true;
        for (t,pos,_) in &points{
            b.charge(segments.len()as u64+1,c)?;
            match crate::knowledge_native::driver_at(&driver,*t){
                Ok((v,_))if v.len()==pos.len()&&v.iter().zip(pos).all(|(a,z)|(a-z).abs()<=1e-12*a.abs().max(z.abs()).max(1.))=>{},
                _=>{valid=false;break}
            }
        }
        if !valid{continue}
        let id=format!("authored-{target}");drivers.insert(id.clone(),driver);
        let mut witness=json!({"driver":id,"sourceRoot":root,"keyWitnesses":points.into_iter().map(|(time,position,witness)|json!({"time":time,"position":position,"witness":witness})).collect::<Vec<_>>()});
        if !binding_conflicted{if let Some(source)=binding_witness{witness["receiverBindingWitness"]=source;}}
        evidence.push(witness);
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
        if driver["basis"]!="finite-linear"||driver["timeDomain"]!="finite"{return Err("E_TYPE: exact authored finite Motion descriptor".into())}
        let dimensionality=width(driver).ok_or("E_TYPE: exact authored finite Motion coordinate chart")?;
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
                    if v.len()!=dimensionality||d.len()!=dimensionality{return Err("E_TYPE: actual authored displacement width".into())}
                    json!({"time":t,"state":"supported-finite-motion","value":v,"derivative":d,"interval":interval,"wrap":false})};
            samples.push(value);
        }
        let mut output=json!({"id":id,"target":driver["target"],"frame":driver["frame"],"units":driver["units"],"samples":samples});
        if dimensionality==3{
            output["effect"]=driver["effect"].clone();
            output["parent"]=driver["parent"].clone();
            output["receiverBindingRequired"]=json!(true);
            if let Some(binding)=driver.get("receiverBinding"){output["receiverBinding"]=binding.clone();}
            if let Some(state)=driver.get("receiverBindingState"){output["receiverBindingState"]=state.clone();}
        }
        outputs.push(output);
    }
    Ok(json!({"drivers":outputs,"scope":"task-state","receiverModified":false}))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn source_anchored_named_3d_law_samples_without_inventing_receiver_binding()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let mut raw=String::new();let mut records=Vec::new();let mut windows=Vec::new();
        // One exact bind declaration and two independent authored positions.
        // Repeated numbers occupy separate literal spans in the original.
        for (i,(time,z)) in [("0 s","0"),("2 s","2")].into_iter().enumerate(){
            let mut rows=vec![("target","joint/Hand"),("parent","Arm"),("frame","parent-local-xyz"),("units","m"),
                ("effect","translation-displacement"),("interpolation","linear"),("time",time),("x","0"),("y","0"),("z",z)];
            if i==0{rows.extend([("restX","1"),("restY","0"),("restZ","0"),("restQx","0"),("restQy","0"),("restQz","0"),("restQw","1")]);}
            let mut fields=serde_json::Map::new();let mut spans=serde_json::Map::new();let mut hypotheses=Vec::new();
            for(key,value)in rows{
                raw.push_str(key);raw.push('=');let a=raw.len();raw.push_str(value);let z=raw.len();raw.push('\n');
                fields.insert(key.into(),json!(value));spans.insert(key.into(),json!([[a,z]]));
                hypotheses.push(json!({"path":format!("/key/{key}"),"value":value,"unanimousCompleteFrontier":true,
                    "candidateLiteralLocations":[{"originalByteSpan":[a,z],"allAlternativesSupport":true}]}));
            }
            records.push(json!({"window":format!("w/{i}"),"objectPointer":"/key","jointFields":fields,"exactRoleSpans":spans}));
            windows.push(json!({"window":format!("w/{i}"),"allAlternativesComplete":true,"typedRoleHypotheses":hypotheses}));
        }
        let root=format!("{:x}",Sha256::digest(raw.as_bytes()));
        let mut context=json!({"task":{"objective":{"goals":{"motionDescription":true,"authoredConceptSha256":root,
            "optionalExactAuthoredFiniteMotion":{"spatialPolicy":"parent-local-translation/1"}}},"evidence":[{"root":root,"sha256":root,
            "bytes":raw.len(),"native":{"claimsCanonicalTruth":false,"observations":[{"selection":{"text":raw}}],
            "semanticRelations":{"textual":{"jointSourceIncidence":records,"localAcquiredRoleGraphs":windows}}}}]}});
        let law=acquire(&context,&mut b,&cancel)?.unwrap();
        let driver=&law["drivers"]["authored-joint/Hand"];
        assert_eq!(driver["receiverBinding"]["joint"],"Hand");
        assert_eq!(driver["receiverBinding"]["parent"],"Arm");
        assert_eq!(law["keyframeEvidence"][0]["receiverBindingWitness"]["sourceRoot"],root);
        assert_eq!(law["physicalMotionObserved"],false);
        assert_eq!(law["independentlyAccepted"],false);
        let sampled=sample(&law["drivers"],&json!([0.,1.,2.,3.]),&mut b,&cancel)?;
        let samples=&sampled["drivers"][0]["samples"];
        assert_eq!(samples[1]["value"],json!([0.,0.,1.]));
        assert_eq!(samples[1]["derivative"],json!([0.,0.,1.]));
        assert_eq!(samples[3]["state"],"out-of-observation-support");
        assert!(samples[3]["value"].is_null());
        // An older request did not opt into the new 3D source law.
        context["task"]["objective"]["goals"].as_object_mut().unwrap().remove("optionalExactAuthoredFiniteMotion");
        assert!(acquire(&context,&mut b,&cancel)?.is_none());
        Ok(())
    }
}
