//! Build source-grounded relational context for the acquired Creator.
//! This operates on actual source observations and native interpretation
//! alternatives, not a teacher answer, a semantic vocabulary, or authority.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

fn pointer(parent:&str,key:&str)->String{format!("{parent}/{}",key.replace('~',"~0").replace('/',"~1"))}
fn leaves(value:&Value,path:&str,out:&mut BTreeMap<String,Value>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.charge(path.len()as u64+1,c)?;
    match value{
        Value::Object(m)=>for(key,v)in m{leaves(v,&pointer(path,key),out,b,c)?;},
        Value::Array(a)=>for(i,v)in a.iter().enumerate(){leaves(v,&format!("{path}/{i}"),out,b,c)?;},
        Value::Null=>{},
        _=>{let n=crate::native_program::value_bytes(value,b.max_bytes,0)?;
            b.reserve(n.checked_add(path.len()as u64+96).ok_or("E_LIMIT: source hypothesis")?)?;
            out.insert(path.into(),value.clone());}
    }Ok(())
}
/// Agreement over exact typed field paths, not bags of strings that could
/// confuse two different semantic roles. Incomplete alternatives establish
/// no consensus. They remain present in the untouched original report.
fn agreement(window:&Value,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<String,Value>>{
    if window["complete"]!=true{return Ok(BTreeMap::new())}
    let Some(rows)=window["alternatives"].as_array().filter(|a|!a.is_empty())else{return Ok(BTreeMap::new())};
    let mut result=None::<BTreeMap<String,Value>>;
    for row in rows{
        if row["searchComplete"]!=true||row["independentlyAccepted"]!=false{return Ok(BTreeMap::new())}
        let mut current=BTreeMap::new();leaves(&row["value"],"",&mut current,b,c)?;
        if let Some(known)=result.as_mut(){known.retain(|key,value|current.get(key)==Some(value));}
        else{result=Some(current);}
    }
    Ok(result.unwrap_or_default())
}
fn accepted_report<'a>(native:&'a Value,root:&str,modality:&str)->Option<&'a Value>{
    let report=&native["learnedInterpretation"];
    if report["schema"]=="nexus.creator-acquired-observation/1"&&report["sourceSha256"]==root&&
        report["modality"]==modality&&report["independentlyAccepted"]==false{Some(report)}else{None}
}
fn hypotheses(window:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    Ok(json!(agreement(window,b,c)?.into_iter().map(|(path,value)|json!({
        "path":path,"value":value,"epistemic":"provisional-acquired-alternative-agreement"
    })).collect::<Vec<_>>()))
}
#[derive(Clone)]
struct Region{id:String,parent:Option<String>,rect:[u64;4],source_pointer:String,hypotheses:Value}
fn rect(v:&Value)->Option<[u64;4]>{let a=v.as_array().filter(|a|a.len()==4)?;Some([a[0].as_u64()?,a[1].as_u64()?,a[2].as_u64()?,a[3].as_u64()?])}
fn contains(a:[u64;4],z:[u64;4])->bool{a[0]<=z[0]&&a[1]<=z[1]&&a[2]>=z[2]&&a[3]>=z[3]&&a!=z}
fn image(native:&Value,root:&str,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let Some(report)=accepted_report(native,root,"image")else{return Ok(None)};
    let Some(rows)=report["windows"].as_array()else{return Ok(None)};
    let mut regions=BTreeMap::<String,Region>::new();let mut duplicate=BTreeSet::new();
    for(i,row)in rows.iter().enumerate(){
        b.charge(1,c)?;let scope=&row["scope"];
        let(Some(id),Some(r),Some(w),Some(h))=(scope["regionId"].as_str(),rect(&scope["encodedRasterRect"]),
            scope["sourceWidth"].as_u64(),scope["sourceHeight"].as_u64())else{continue};
        if r[0]>=r[2]||r[1]>=r[3]||r[2]>w||r[3]>h{continue}
        if native["observations"].as_array().is_none_or(|a|!a.iter().any(|o|o["width"]==w&&o["height"]==h)){continue}
        if regions.contains_key(id){duplicate.insert(id.to_owned());continue}
        let parent=scope["parentRegionId"].as_str().map(str::to_owned);
        let source_pointer=format!("/learnedInterpretation/windows/{i}/scope/encodedRasterRect");
        b.reserve(id.len()as u64+source_pointer.len()as u64+256)?;
        regions.insert(id.into(),Region{id:id.into(),parent,rect:r,source_pointer,hypotheses:hypotheses(row,b,c)?});
    }
    regions.retain(|id,_|!duplicate.contains(id));
    if regions.is_empty(){return Ok(None)}
    let mut nodes=Vec::new();let mut edges=Vec::new();let mut sibling_groups=BTreeMap::<&str,Vec<&Region>>::new();
    for region in regions.values(){
        b.charge(1,c)?;
        nodes.push(json!({"region":region.id,"evidencePointer":region.source_pointer,"hypotheses":region.hypotheses}));
        if let Some(parent)=region.parent.as_deref().and_then(|id|regions.get(id)).filter(|p|contains(p.rect,region.rect)){
            edges.push(json!({"subject":parent.id,"predicate":"contains","object":region.id,"sourceRoot":root,
                "basis":"encoded-raster-interval"}));
            sibling_groups.entry(&parent.id).or_default().push(region);
        }
    }
    // A compact ordered sibling graph represents real interval relations.
    // Do not fabricate disjointness/semantic identity for overlapping crops,
    // or enumerate O(n²) arbitrary pair combinations in a large source.
    for siblings in sibling_groups.values(){
        for axis in 0..2{
            let mut ordered=siblings.clone();
            ordered.sort_by(|a,z|a.rect[axis].cmp(&z.rect[axis]).then(a.rect[axis+2].cmp(&z.rect[axis+2])).then(a.id.cmp(&z.id)));
            for pair in ordered.windows(2){
                b.charge(1,c)?;let(a,z)=(pair[0],pair[1]);
                if a.rect[axis+2]<=z.rect[axis]{
                    edges.push(json!({"subject":a.id,"predicate":if axis==0{"left-of"}else{"above"},"object":z.id,
                        "sourceRoot":root,"basis":"encoded-raster-interval"}));
                }
            }
        }
    }
    Ok(Some(json!({"regions":nodes,"relations":edges,"scope":"observed-hierarchy-and-ordered-siblings",
        "exhaustiveSemanticCoverage":false})))
}
fn finite_metric(value:&Value,lo:f64,hi:f64)->Option<f64>{value.as_f64().filter(|n|n.is_finite()&&*n>=lo&&*n<=hi)}
pub(crate) fn audio(native:&Value,root:&str,include_relations:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let Some(observations)=native["observations"].as_array()else{return Ok(None)};
    let mut recordings=observations.iter().enumerate().filter(|(_,v)|v["schema"]=="asterion.creator-acoustic-observation/1");
    let Some((index,original))=recordings.next()else{return Ok(None)};
    if recordings.next().is_some(){return Ok(None)}

    let(Some(total),Some(rate),Some(channels),Some(intervals))=(original["frames"].as_u64(),original["sampleRate"].as_u64(),
        original["channels"].as_u64(),original["intervals"].as_array())else{return Ok(None)};
    if total==0||rate==0||channels==0||intervals.is_empty(){return Ok(None)}
    let mut nodes=Vec::new();let mut edges=Vec::new();let mut cursor=0u64;let mut previous=None::<(String,f64,f64)>;
    for(i,interval)in intervals.iter().enumerate(){
        b.charge(1,c)?;
        let(Some(count),Some(rms),Some(peak),Some(delta),Some(crossings))=(interval["frames"].as_u64(),
            finite_metric(&interval["rms"],0.0,1.0),finite_metric(&interval["peak"],0.0,1.0),
            finite_metric(&interval["meanAbsoluteDifference"],0.0,2.0),interval["zeroCrossings"].as_u64())else{return Ok(None)};
        let Some(end)=cursor.checked_add(count).filter(|e|*e<=total&&count>0&&crossings<=count)else{return Ok(None)};
        let id=format!("a/{i}");
        nodes.push(json!({"interval":id,"startFrame":cursor,"endFrame":end,"rms":rms,"peak":peak,
            "meanAbsoluteDifference":delta,"zeroCrossings":crossings,
            "evidencePointer":format!("/observations/{index}/intervals/{i}")}));
        if let Some((prior,prior_rms,prior_peak))=previous.take().filter(|_|include_relations){
            for(metric,a,z)in [("rms",prior_rms,rms),("peak",prior_peak,peak)]{
                edges.push(json!({"subject":prior,"predicate":if z>a{"less-than"}else if z<a{"greater-than"}else{"equal"},
                    "object":id,"metric":metric,"temporalOrder":"before",
                    "change":if z>a{"rises"}else if z<a{"falls"}else{"equal"},"sourceRoot":root,
                    "basis":"measured-decoded-recording-interval"}));
            }
        }
        previous=Some((id,rms,peak));cursor=end;
    }
    if cursor!=total{return Ok(None)}
    let mut windows=Vec::new();
    if let Some(rows)=accepted_report(native,root,"audio").and_then(|report|report["windows"].as_array()).filter(|_|include_relations){
        for(i,row)in rows.iter().enumerate(){
            b.charge(1,c)?;let scope=&row["scope"];
            let(Some(start),Some(frames))=(scope["startFrame"].as_u64(),scope["validFrames"].as_u64())else{continue};
            let Some(end)=start.checked_add(frames).filter(|end|*end<=total&&frames>0&&scope["sampleRate"]==rate)else{continue};
            let mut overlaps=Vec::new();
            for node in &nodes{
                b.charge(1,c)?;
                if node["startFrame"].as_u64().unwrap()<end&&node["endFrame"].as_u64().unwrap()>start{
                    overlaps.push(node["interval"].clone());
                }
            }
            windows.push(json!({"window":format!("w/{i}"),"startFrame":start,"endFrame":end,"overlapsMeasuredIntervals":overlaps,
                "scopePointer":format!("/learnedInterpretation/windows/{i}/scope"),"hypotheses":hypotheses(row,b,c)?}));
        }
    }
    Ok(Some(json!({"sampleRate":rate,"channels":channels,"frames":total,"measuredIntervals":nodes,"relations":edges,
        "learnedWindows":windows,"basis":"actual-original-decoded-acoustic-statistics","vocalIdentityEstablished":false})))
}
fn text(native:&Value,row:&Value,root:&str,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let Some(report)=accepted_report(native,root,"text")else{return Ok(None)};
    let Some(source)=native["observations"].as_array().and_then(|a|{
        let mut texts=a.iter().filter_map(|v|v["selection"]["text"].as_str());
        let first=texts.next()?;if texts.next().is_some(){None}else{Some(first)}
    })else{return Ok(None)};
    b.charge(source.len()as u64/8+1,c)?;
    if row["sha256"]!=root||row["bytes"].as_u64()!=Some(source.len()as u64)||format!("{:x}",Sha256::digest(source.as_bytes()))!=root{return Ok(None)}
    let Some(windows)=report["windows"].as_array()else{return Ok(None)};let mut literals=Vec::new();
    for(i,window)in windows.iter().enumerate(){
        let scope=&window["scope"];
        let(Some(start),Some(end))=(scope["startByte"].as_u64().and_then(|n|usize::try_from(n).ok()),
            scope["endByte"].as_u64().and_then(|n|usize::try_from(n).ok()))else{continue};
        let Some(fragment)=source.get(start..end)else{continue};
        let agreed=agreement(window,b,c)?;
        if agreed.is_empty(){continue}
        let Some(alts)=window["alternatives"].as_array()else{continue};
        let Some(support)=alts.first().and_then(|a|a["literalSupport"].as_array())else{continue};
        for item in support{
            b.charge(1,c)?;
            let Some(path)=item["path"].as_str()else{continue};
            let Some(value)=agreed.get(path).and_then(Value::as_str)else{continue};
            let(Some(a),Some(z))=(item["startByte"].as_u64().and_then(|n|usize::try_from(n).ok()),
                item["endByte"].as_u64().and_then(|n|usize::try_from(n).ok()))else{continue};
            if fragment.get(a..z)!=Some(value){continue}
            // Independently verify the literal location against the exact
            // original, and require every complete alternative to cite it.
            if !alts.iter().all(|alt|alt["literalSupport"].as_array().is_some_and(|rows|rows.contains(item))){continue}
            literals.push(json!({"window":format!("w/{i}"),"hypothesisPath":path,"originalByteSpan":[start+a,start+z],
                "literalSha256":format!("{:x}",Sha256::digest(value.as_bytes())),"basis":"exact-original-literal",
                "semanticEntailmentEstablished":false}));
        }
    }
    if literals.is_empty(){return Ok(None)}
    Ok(Some(json!({"literalEvidence":literals,"sourceBytes":source.len(),"semanticEntailmentEstablished":false})))
}
/// Augment the exact source rows once. Each fragment sees its own graph
/// alongside the original evidence; no global duplicate source catalog,
/// canonical field, answer key or source mutation is introduced.
pub(crate) fn structure(mut context:Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    // The evaluator hands ownership of its context value to this operation.
    // Reuse it instead of cloning an entire long document/source roster.
    let Some(rows)=context.get_mut("task").and_then(|task|task.get_mut("evidence")).and_then(Value::as_array_mut)else{return Ok(context)};
    for row in rows{
        b.charge(1,c)?;
        if let Some(fields)=row.get_mut("native").and_then(Value::as_object_mut){fields.remove("semanticRelations");}
        let Some(root)=row["root"].as_str().filter(|s|!s.is_empty())else{continue};
        let native=&row["native"];
        // No incoming unauthenticated relation-graph field is trusted.
        let mut evidence=json!({"schema":"asterion.creator-source-relations/1","sourceRoot":root,
            "independentlyAccepted":false,"canonicalTruth":false});
        if let Some(v)=image(native,root,b,c)?{evidence["spatial"]=v;}
        if let Some(v)=audio(native,root,true,b,c)?{evidence["acoustic"]=v;}
        if let Some(v)=text(native,row,root,b,c)?{evidence["textual"]=v;}
        if evidence.as_object().unwrap().len()>4{
            let bytes=crate::native_program::value_bytes(&evidence,b.max_bytes,0)?;
            b.reserve(bytes.checked_mul(2).ok_or("E_LIMIT: Creator source relation representation")?)?;
            row["native"]["semanticRelations"]=evidence;
        }
    }
    Ok(context)
}

#[cfg(test)]mod tests{
    use super::*;
    fn budget()->Budget{Budget::new(64*1024*1024,10_000_000)}
    #[test] fn unfamiliar_regions_contribute_typed_provisional_relations()->Result<()>{
        let cancel=AtomicBool::new(false);let root="new-source";
        let window=|id:&str,parent:Value,r:[u64;4],name:&str|json!({
            "complete":true,"scope":{"regionId":id,"parentRegionId":parent,"encodedRasterRect":r,"sourceWidth":90,"sourceHeight":50},
            "alternatives":[
                {"value":{"entity":name,"material":"wood"},"searchComplete":true,"independentlyAccepted":false},
                {"value":{"entity":name,"material":"metal"},"searchComplete":true,"independentlyAccepted":false}
            ]});
        let native=json!({"observations":[{"width":90,"height":50}],"learnedInterpretation":{
            "schema":"nexus.creator-acquired-observation/1","sourceSha256":root,"modality":"image","independentlyAccepted":false,
            "windows":[window("r",Value::Null,[0,0,90,50],"scene"),window("r/0",json!("r"),[0,0,40,50],"novel-vessel"),
                window("r/1",json!("r"),[50,0,90,50],"unfamiliar-arch")]}});
        let context=json!({"task":{"evidence":[{"root":root,"native":native}]}});
        let out=structure(context,&mut budget(),&cancel)?;
        let graph=&out["task"]["evidence"][0]["native"]["semanticRelations"];
        assert_eq!(graph["canonicalTruth"],false);
        assert!(graph["spatial"]["relations"].as_array().unwrap().iter().any(|r|r["subject"]=="r/0"&&r["predicate"]=="left-of"&&r["object"]=="r/1"));
        let node=graph["spatial"]["regions"].as_array().unwrap().iter().find(|r|r["region"]=="r/0").unwrap();
        assert_eq!(node["hypotheses"],json!([{"path":"/entity","value":"novel-vessel","epistemic":"provisional-acquired-alternative-agreement"}]));
        assert_eq!(out["task"]["evidence"][0]["native"]["learnedInterpretation"],native["learnedInterpretation"]);
        Ok(())
    }
    #[test] fn full_recording_measurement_and_learned_window_alignment()->Result<()>{
        let cancel=AtomicBool::new(false);let root="own-audio";
        let native=json!({"observations":[{"schema":"asterion.creator-acoustic-observation/1","frames":100,"sampleRate":1000,"channels":2,
            "intervals":[{"frames":40,"rms":0.1,"peak":0.2,"meanAbsoluteDifference":0.03,"zeroCrossings":2},
                         {"frames":60,"rms":0.7,"peak":0.8,"meanAbsoluteDifference":0.2,"zeroCrossings":6}]}],
            "learnedInterpretation":{"schema":"nexus.creator-acquired-observation/1","sourceSha256":root,"modality":"audio","independentlyAccepted":false,
                "windows":[{"complete":true,"scope":{"startFrame":30,"validFrames":40,"sampleRate":1000},
                    "alternatives":[{"value":{"quality":"growing"},"searchComplete":true,"independentlyAccepted":false}]}]}});
        let graph=audio(&native,root,true,&mut budget(),&cancel)?.unwrap();
        assert_eq!(graph["vocalIdentityEstablished"],false);
        assert_eq!(graph["learnedWindows"][0]["overlapsMeasuredIntervals"],json!(["a/0","a/1"]));
        assert!(graph["relations"].as_array().unwrap().iter().any(|r|r["metric"]=="rms"&&r["change"]=="rises"));
        let mut bad=native.clone();bad["observations"][0]["frames"]=json!(101);
        assert!(audio(&bad,root,true,&mut budget(),&cancel)?.is_none());
        Ok(())
    }
    #[test] fn literal_support_is_reverified_against_exact_unicode_original()->Result<()>{
        let cancel=AtomicBool::new(false);let raw="a雪 and 🌸";let root=format!("{:x}",Sha256::digest(raw.as_bytes()));
        let native=json!({"observations":[{"selection":{"text":raw}}],"learnedInterpretation":{
            "schema":"nexus.creator-acquired-observation/1","sourceSha256":root,"modality":"text","independentlyAccepted":false,
            "windows":[{"complete":true,"scope":{"startByte":1,"endByte":4},
                "alternatives":[{"value":{"entity":"雪","unsupported":"invented"},"searchComplete":true,"independentlyAccepted":false,
                    "literalSupport":[{"path":"/entity","startByte":0,"endByte":3},{"path":"/unsupported","startByte":0,"endByte":3}]}]}]}});
        let row=json!({"root":root,"sha256":root,"bytes":raw.len(),"native":native});
        let out=structure(json!({"task":{"evidence":[row]}}),&mut budget(),&cancel)?;
        let evidence=&out["task"]["evidence"][0]["native"]["semanticRelations"]["textual"]["literalEvidence"];
        assert_eq!(evidence.as_array().unwrap().len(),1);assert_eq!(evidence[0]["originalByteSpan"],json!([1,4]));
        assert_eq!(evidence[0]["semanticEntailmentEstablished"],false);
        Ok(())
    }
    #[test] fn preexisting_unverified_graph_is_not_reused_as_observation()->Result<()>{
        let cancel=AtomicBool::new(false);
        let source=json!({"task":{"evidence":[{"root":"unfamiliar","native":{"semanticRelations":{"canonicalTruth":true},"observations":[]}}]}});
        let out=structure(source,&mut budget(),&cancel)?;
        assert!(out["task"]["evidence"][0]["native"].get("semanticRelations").is_none());
        let ordinary=json!({"captured":"legacy arbitrary context"});
        assert_eq!(structure(ordinary.clone(),&mut budget(),&cancel)?,ordinary);
        Ok(())
    }

}
