//! Ordinary original-raster Motion creation additionally executes E09's
//! own enrolled acquired video interpretation, with exact original clock
//! and frame provenance. Physical reciprocal tracking remains independent.
use super::*;
use crate::knowledge_media::VideoProjection;
use std::collections::BTreeMap;

pub(super) fn dims(root:&Value,card:&Value,object:&str)->Option<([usize;3],u64)>{
    let op="interpret/video";
    if root["payload"]["operations"][op]!=object||card["type"]!="owned:production-interface"||card["payload"]["interpretationOperations"]["video"]!=op{return None}
    let extent=card["payload"]["observationWindows"]["video"]["source_extent"].as_array().filter(|v|v.len()==4&&v[0]==4)?;
    let d=[extent[1].as_u64()?,extent[2].as_u64()?,extent[3].as_u64()?].map(|n|usize::try_from(n).ok());
    let shape=[d[0]?,d[1]?,d[2]?];if shape.contains(&0){return None}
    let tokens=card["payload"]["tokenCapacity"].as_u64().filter(|v|*v>2)?;
    Some((shape,tokens))
}
fn schema(tokens:u64)->Result<Value>{
    let n=tokens.checked_mul(64).ok_or("E_LIMIT: Motion interpretation schema")?;
    let scalars=json!([{"type":"string","maxLength":n},{"type":"number"},{"type":"boolean"},{"type":"null"}]);
    let mut values=scalars.as_array().unwrap().clone();
    values.push(json!({"type":"array","maxItems":tokens,"items":{"oneOf":scalars}}));
    Ok(json!({"type":"object","minProperties":1,"maxProperties":tokens,"propertyNames":{"type":"string","minLength":1,"maxLength":n},"additionalProperties":{"oneOf":values}}))
}
fn agreement(output:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    if output["complete"]!=true{return Ok(None)}
    let Some(rows)=output["values"].as_array().filter(|v|!v.is_empty())else{return Ok(None)};
    let mut fields=None::<BTreeMap<String,Value>>;
    for row in rows{
        let Some(value)=row["value"].as_object()else{return Ok(None)};
        let mut current=BTreeMap::new();
        for(k,v)in value{b.branch()?;if matches!(v,Value::String(_)|Value::Bool(_)|Value::Number(_)){current.insert(k.clone(),v.clone());}}
        if let Some(prior)=fields.as_mut(){prior.retain(|k,v|current.get(k)==Some(v));}else{fields=Some(current);}
    }
    Ok(fields.filter(|v|!v.is_empty()).map(|v|json!(v)))
}
impl NativeSession{
    pub(super) fn acquired_motion_windows(&self,projection:&VideoProjection,tokens:u64,descriptors:&[Value],fps:u32,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Option<Value>>{
        if projection.frames.is_empty(){return Ok(None)}
        let [window,h,w]=projection.dims;
        let cell=h.checked_mul(w).ok_or("E_LIMIT: actual Motion projection cell count")?;
        let extent=cell.checked_mul(window).and_then(|n|n.checked_mul(4)).ok_or("E_LIMIT: actual Motion tensor extent")?;
        let operation="interpret/video";let schema=schema(tokens)?;
        let work_end=b.work.saturating_add(b.limits.work.saturating_sub(b.work)/3);
        let memory_end=self.available_memory()?.min(b.limits.memory_bytes)/4;
        let workspace=(extent as u64).checked_mul(40).ok_or("E_LIMIT: actual video interpretation workspace")?;
        if workspace>=memory_end{return Ok(None)}
        let _memory=self.reserve_external(workspace)?;
        let mut reports=Vec::new();let mut spent=0u64;let mut reservations=Vec::new();
        let mut start=0usize;let mut completed=0usize;let mut deferred=false;
        while start<projection.frames.len(){
            b.check()?;if b.work>=work_end{deferred=true;break}
            let valid=(projection.frames.len()-start).min(window);
            let prep=(extent as u64).checked_mul(4).ok_or("E_LIMIT: actual video interpretation prep")?;
            if b.work.checked_add(prep).is_none_or(|v|v>=work_end){deferred=true;break}
            b.charge(prep,0)?;
            let mut values=Vec::with_capacity(extent);
            // Native input is [N,C,T,H,W]; missing tail frames are zeros
            // with exact valid-frame extent, never asserted source frames.
            for ch in 0..4{for offset in 0..window{
                if offset<valid{values.extend_from_slice(&projection.frames[start+offset][ch*cell..(ch+1)*cell]);}
                else{values.resize(values.len()+cell,0.);}
            }}
            let inputs=json!({"text":"","value_schema":schema,"media":{"shape":[1,4,window,h,w],"values":values}});
            let input_digest=operative::digest_metered("creator-motion-video-input/1",&inputs,&mut|n|b.charge(n,0))?;
            if b.work>=work_end{deferred=true;break}
            let invoked=self.invoke_metered(&json!({"operation":operation,"revision":self.source.revision(),"maximumWork":work_end-b.work,"inputs":inputs}),b,cancel.clone());
            let output=match invoked{Ok(v)=>v,Err(error)=>{
                b.check()?;if ["E_RESOURCE","E_BUDGET","E_LIMIT","E_UNAVAILABLE","E_TIMEOUT"].iter().any(|p|error.to_string().starts_with(p)){deferred=true;break}
                return Err(error)
            }};
            if output["namespace"]!=self.source.namespace()||output["revision"]!=self.source.revision(){return Err("E_INTEGRITY: actual E09 Motion observation revision".into())}
            self.check_output_retention(&output["dependencies"],"export",cancel)?;
            let actual=&output["result"];
            let fields=agreement(actual,b)?;
            let row=json!({"startFrame":start,"validFrames":valid,"paddingFrames":window-valid,"clockHz":fps,"sourceRasters":descriptors[start..start+valid],
                "inputDigest":input_digest,"outputDigest":operative::digest_metered("creator-motion-video-output/1",actual,&mut|n|b.charge(n,0))?,
                "completeSearch":actual["complete"],"acquiredAgreedFields":fields,"independentlyAccepted":false});
            let size=crate::native_program::value_bytes(&row,b.limits.memory_bytes,0)?;
            let Some(next)=spent.checked_add(size).filter(|n|n.saturating_add(workspace)<=memory_end)else{deferred=true;break};
            reservations.push(self.reserve_external(size)?);spent=next;
            if fields.is_some(){completed+=valid}
            reports.push(row);start+=valid;
        }
        if reports.is_empty(){return Ok(None)}
        let mut transitions=Vec::new();
        for pair in reports.windows(2){
            if pair[0]["completeSearch"]!=true||pair[1]["completeSearch"]!=true{continue}
            let(Some(a),Some(z))=(pair[0]["acquiredAgreedFields"].as_object(),pair[1]["acquiredAgreedFields"].as_object())else{continue};
            let mut changes=Vec::new();
            for(k,v)in a{b.charge(1,0)?;if let Some(next)=z.get(k).filter(|next|*next!=v){changes.push(json!({"role":k,"prior":v,"next":next}));}}
            if !changes.is_empty(){
                transitions.push(json!({"priorStartFrame":pair[0]["startFrame"],"nextStartFrame":pair[1]["startFrame"],
                    "changes":changes,"basis":"adjacent-complete-acquired-video-role-readings","sameObjectEstablished":false}));
            }
        }
        Ok(Some(json!({"schema":"asterion.creator-acquired-motion-video/1","producerRevision":self.source.revision(),
            "clockHz":fps,"originalFrames":descriptors.len(),"projectedOriginalFrames":projection.frames.len(),
            "framesWithCompleteAgreedReading":completed,"sourceGrid":[h,w],"projection":"exact-original-coordinate-cell-center-samples",
            "windows":reports,"temporalRoleChanges":transitions,"resourceDeferred":deferred||start<descriptors.len(),
            "fullResolutionSemanticsClaimed":false,"physicalMotionEstablishedByInterpretation":false,"independentlyAccepted":false,"canonicalTruth":false})))
    }
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn incomplete_and_disagreeing_video_readings_are_not_source_facts()->Result<()>{
        let c=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&c);
        let mut output=json!({"complete":true,"values":[{"value":{"action":"turn","direction":"left"}},
            {"value":{"direction":"right","action":"turn"}}]});
        assert_eq!(agreement(&output,&mut b)?.unwrap(),json!({"action":"turn"}));
        output["complete"]=json!(false);assert!(agreement(&output,&mut b)?.is_none());Ok(())
    }
}
