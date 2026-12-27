//! Recurring broad acquired acoustic descriptions, with disjoint temporal
//! evidence and a withheld independent original. No score, waveform,
//! artist identity, vocal imitation, lyric or melody is inferred here.
use super::*;
fn broad(path:&str,value:&Value)->bool{
    let Some(s)=value.as_str()else{return false};
    // Semantic coordinates, never arbitrary source strings or sequences.
    match path{
        "/energy"|"/dynamics/energy"=>matches!(s,"quiet"|"moderate"|"strong"|"variable"),
        "/texture"|"/sound/texture"=>matches!(s,"sparse"|"dense"|"layered"|"smooth"|"rough"),
        "/dynamics"|"/sound/dynamics"=>matches!(s,"steady"|"variable"|"growing"|"falling"),
        "/brightness"|"/sound/brightness"=>matches!(s,"dark"|"balanced"|"bright"),
        "/density"|"/sound/density"=>matches!(s,"sparse"|"moderate"|"dense"|"variable"),
        _=>false,
    }
}
#[derive(Default)]
struct Role{values:BTreeMap<String,Vec<(u64,u64,usize)>>}
fn roles(row:&Value,root:&str,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<String,Role>>{
    let native=&row["native"];
    let Some(report)=accepted_report(native,root,"audio")else{return Ok(BTreeMap::new())};
    if report["temporalPartitionPolicy"]!="disjoint-bisection-v1"{return Ok(BTreeMap::new())}
    let Some(observed)=native["observations"].as_array().and_then(|v|v.iter().find(|o|o["schema"]=="asterion.creator-acoustic-observation/1"))else{return Ok(BTreeMap::new())};
    let (Some(total),Some(rate),Some(channels))=(observed["frames"].as_u64(),observed["sampleRate"].as_u64(),observed["channels"].as_u64())else{return Ok(BTreeMap::new())};
    let mut out=BTreeMap::<String,Role>::new();
    let mut ranges=BTreeMap::<u64,u64>::new();
    for(i,w)in report["windows"].as_array().into_iter().flatten().enumerate(){
        b.charge(1,c)?;
        let scope=&w["scope"];
        let(Some(start),Some(valid),Some(pad))=(scope["startFrame"].as_u64(),scope["validFrames"].as_u64(),scope["paddingFrames"].as_u64())else{continue};
        let Some(end)=start.checked_add(valid).filter(|e|valid>0&&*e<=total)else{continue};
        if w["operation"]!="interpret/audio"||scope["sampleRate"]!=rate||scope["originalChannels"]!=channels||
            scope["projectedChannels"].as_u64().unwrap_or(0)==0||valid.checked_add(pad).is_none_or(|width|width==0||start%width!=0)||
            pad>0&&end!=total||w["inputSha256"].as_str().is_none_or(|s|s.len()!=64)||w["outputSha256"].as_str().is_none_or(|s|s.len()!=64){continue}
        if ranges.range(..=start).next_back().is_some_and(|(_,z)|*z>start)||ranges.range(start..).next().is_some_and(|(a,_)|*a<end){
            // Reject repeated/overlapped evidence from the report, not the Create.
            return Ok(BTreeMap::new())
        }
        b.reserve(128)?;ranges.insert(start,end);
        for(path,value)in agreement(w,b,c)?{
            if !broad(&path,&value){continue}
            b.reserve(path.len()as u64+256)?;
            out.entry(path).or_default().values.entry(value.as_str().unwrap().to_owned()).or_default().push((start,end,i));
        }
    }Ok(out)
}
pub(super) fn summarize(context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let goals=&context["task"]["objective"]["goals"];
    if goals["artistVoiceRequired"]!=true||goals["referenceConstruction"]!=true{return Ok(None)}
    let roots:BTreeSet<&str>=goals["referenceRoots"].as_array().into_iter().flatten().filter_map(Value::as_str).collect();
    let mut roster=BTreeMap::new();
    for(i,row)in context["task"]["evidence"].as_array().into_iter().flatten().enumerate(){
        b.charge(1,c)?;
        let Some(root)=row["root"].as_str().filter(|s|roots.contains(s)&&s.len()==64)else{continue};
        let custody=&row["native"]["referenceCustody"];
        if row["sha256"]!=root||!row["mime"].as_str().is_some_and(|s|s.starts_with("audio/"))||custody["schema"]!="asterion.creator-reference-custody/1"||
            custody["sha256"]!=root||custody["mime"]!=row["mime"]||custody["size"]!=row["bytes"]||row["bytes"].as_u64().unwrap_or(0)==0{continue}
        let groups:BTreeSet<_>=row["groups"].as_array().into_iter().flatten().filter_map(Value::as_str).collect();
        if groups.is_empty(){continue}
        b.reserve(256+groups.len()as u64*128)?;
        if roster.insert(root,(i,row,groups)).is_some(){return Ok(None)}
    }
    let Some((&held,(_,held_row,held_groups)))=roster.last_key_value()else{return Ok(None)};
    let mut used=held_groups.clone();let mut fit=Vec::new();
    for(&root,(index,row,groups))in &roster{
        if root==held||!used.is_disjoint(groups){continue}
        used.extend(groups.iter().copied());fit.push((root,*index,roles(row,root,b,c)?));
    }
    if fit.len()<2{return Ok(None)}
    let mut predictions=BTreeMap::<String,BTreeMap<String,Vec<Value>>>::new();
    for(root,index,role_map)in &fit{
        for(path,role)in role_map{
            for(value,spans)in &role.values{
                if spans.len()<2{continue}
                b.charge(spans.len()as u64,c)?;
                let proof=json!({"sourceRoot":root,"sourceIndex":index,"disjointWindows":spans});
                let bytes=crate::native_program::value_bytes(&proof,b.max_bytes,0)?;
                b.reserve(bytes+256)?;
                predictions.entry(path.clone()).or_default().entry(value.clone()).or_default().push(proof);
            }
        }
    }
    // Holdout never selects fit descriptors.
    let held_roles=roles(held_row,held,b,c)?;
    let mut results=Vec::new();
    for(path,alternatives)in predictions{
        for(value,fit_support)in alternatives{
            if fit_support.len()<2{continue}
            b.charge(1,c)?;
            let measured=held_roles.get(&path).map(|r|r.values.iter().filter(|(_,spans)|spans.len()>=2).map(|(k,s)|json!({"value":k,"windows":s})).collect::<Vec<_>>()).unwrap_or_default();
            let state=if measured.is_empty(){"unobserved"}else if measured.iter().any(|r|r["value"]==value){"recurs"}else{"differs"};
            let result=json!({"role":path,"fitDescription":value,"fitSupport":fit_support,"withheldObservations":measured,"state":state});
            b.reserve(crate::native_program::value_bytes(&result,b.max_bytes,0)?+256)?;
            results.push(result);
        }
    }
    if results.is_empty(){return Ok(None)}
    Ok(Some(json!({"schema":"asterion.creator-artist-acquired-descriptions/1","fitSources":fit.iter().map(|(root,_,_)|*root).collect::<Vec<_>>(),
        "withheldSource":held,"fitExcludedHoldout":true,"roles":results,"semanticInterpretationOnly":true,
        "independentlyAccepted":false,"canonicalTruth":false,"artistIdentityEstablished":false})))
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn held_original_does_not_select_fit_and_windows_are_disjoint()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(16*1024*1024,1000000);
        let source=|ch:char,word:&str,overlap:bool|{
            let root=ch.to_string().repeat(64);
            let window=|start:u64|json!({"operation":"interpret/audio","inputSha256":"a".repeat(64),"outputSha256":"b".repeat(64),"complete":true,
                "scope":{"startFrame":start,"validFrames":100,"paddingFrames":0,"originalChannels":1,"projectedChannels":1,"sampleRate":1000},
                "alternatives":[{"value":{"texture":word,"melody":"not copied"},"searchComplete":true,"independentlyAccepted":false}]});
            json!({"root":root,"sha256":root,"groups":[root],"mime":"audio/wav","bytes":10,"native":{
                "observations":[{"schema":"asterion.creator-acoustic-observation/1","frames":300,"sampleRate":1000,"channels":1}],
                "referenceCustody":{"schema":"asterion.creator-reference-custody/1","sha256":root,"mime":"audio/wav","size":10},
                "learnedInterpretation":{"schema":"nexus.creator-acquired-observation/1","sourceSha256":root,"modality":"audio",
                    "independentlyAccepted":false,"temporalPartitionPolicy":"disjoint-bisection-v1","windows":[window(0),window(if overlap{0}else{200})]}}})
        };
        let task=|w:&str,overlap:bool|json!({"task":{"objective":{"goals":{"referenceConstruction":true,"artistVoiceRequired":true,"referenceRoots":["a".repeat(64),"b".repeat(64),"c".repeat(64)]}},
            "evidence":[source('a',"layered",false),source('b',"layered",overlap),source('c',w,false)]}});
        let report=summarize(&task("dense",false),&mut b,&cancel)?.unwrap();
        assert_eq!(report["roles"][0]["fitDescription"],"layered");assert_eq!(report["roles"][0]["state"],"differs");
        assert_eq!(report["roles"].as_array().unwrap().len(),1);
        assert_eq!(summarize(&task("layered",false),&mut b,&cancel)?.unwrap()["roles"][0]["state"],"recurs");
        assert!(summarize(&task("layered",true),&mut b,&cancel)?.is_none());
        Ok(())
    }
}
