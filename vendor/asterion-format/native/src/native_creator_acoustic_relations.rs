//! Cross-modal measured temporal/amplitude relation witnesses. A complete
//! acquired text record can describe two explicitly addressed audio
//! intervals and a physical statistic. The ordinary Creator compares the
//! original decoded recording's retained full-block statistics; no acoustic
//! labels, words, notes, waveform, tempo, or target identity are inferred.
use super::*;
use crate::{native_program::creator_composition::token_count,owned_mechanics::interval::Range};

const SCHEMA:&str="asterion.creator-conditional-acoustic-relations/1";
const BASIS:&str="exact-text-role-and-decoded-acoustic-interval-comparison";
fn hold(v:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let n=crate::native_program::value_bytes(v,b.max_bytes,0)?;
    b.reserve(n.checked_add(256).ok_or("E_LIMIT: Creator acoustic relation")?)?;
    b.charge(n.div_ceil(8)+1,c)
}
fn sha(s:&str)->bool{s.len()==64&&s.bytes().all(|v|v.is_ascii_hexdigit())}
fn rational_decimal(text:&str)->Option<(u128,u128)>{
    let text=text.trim();
    if let Some((a,z))=text.split_once('/'){
        let d=z.trim().parse::<u128>().ok().filter(|n|*n>0)?;return Some((a.trim().parse().ok()?,d))
    }
    if let Some((a,z))=text.split_once('.'){
        if z.is_empty()||!z.bytes().all(|n|n.is_ascii_digit())||!a.bytes().all(|n|n.is_ascii_digit()){return None}
        let d=10u128.checked_pow(u32::try_from(z.len()).ok()?)?;
        let a=if a.is_empty(){0}else{a.parse::<u128>().ok()?};
        return Some((a.checked_mul(d)?.checked_add(z.parse::<u128>().ok()?)?,d))
    }
    Some((text.parse().ok()?,1))
}
fn frame(raw:&str,rate:u64)->Option<u64>{
    let s=raw.trim();
    if let Some(n)=s.strip_suffix("frames").or_else(||s.strip_suffix("frame")){return n.trim().parse().ok()}
    let (n,scale)=if let Some(v)=s.strip_suffix("ms"){(v,1000)}else if let Some(v)=s.strip_suffix('s'){(v,1)}else{return None};
    let (a,z)=rational_decimal(n)?;
    let numerator=a.checked_mul(rate.into())?;let denominator=z.checked_mul(scale)?;
    // No rounding onto an invented sample boundary.
    if numerator%denominator!=0{return None}
    u64::try_from(numerator/denominator).ok()
}
fn addressed_range(raw:&str,rate:u64,intervals:&[Value])->Option<(u64,u64)>{
    let raw=raw.trim();
    if let Some(index)=raw.strip_prefix("a/").and_then(|v|v.parse::<usize>().ok()){
        let interval=intervals.get(index)?;
        return Some((interval["startFrame"].as_u64()?,interval["endFrame"].as_u64()?))
    }
    let(left,right)=raw.split_once("..")?;
    let (a,z)=(frame(left,rate)?,frame(right,rate)?);
    (a<z).then_some((a,z))
}
fn count_range(value:u64)->Range{
    let f=value as f64;
    match (f as u128).cmp(&(value as u128)){
        std::cmp::Ordering::Equal=>Range::exact(f),
        std::cmp::Ordering::Less=>Range::interval(f,f64::from_bits(f.to_bits()+1)),
        std::cmp::Ordering::Greater=>Range::interval(f64::from_bits(f.to_bits()-1),f),
    }
}
/// RMS is monotonic in mean square. Compute an outward enclosure of the
/// weighted square of the *retained measurements*, never an interpolated
/// sub-block energy or presumed uncertainty of the original audio.
fn measure(intervals:&[Value],range:(u64,u64),metric:&str,b:&mut Budget,c:&AtomicBool)->Result<Option<(Range,Vec<String>)>>{
    let(mut cursor,mut energy,mut peak)=(range.0,Range::exact(0.),0f64);
    let mut ids=Vec::new();
    for row in intervals{
        b.charge(1,c)?;
        let(Some(a),Some(z))=(row["startFrame"].as_u64(),row["endFrame"].as_u64())else{return Ok(None)};
        if z<=range.0||a>=range.1{continue}
        // Every contributing original measured block must be complete.
        if a!=cursor||z<=a||z>range.1{return Ok(None)}
        let Some(id)=row["interval"].as_str()else{return Ok(None)};
        let Some(value)=row[metric].as_f64().filter(|v|v.is_finite()&&(0.0..=1.0).contains(v))else{return Ok(None)};
        cursor=z;ids.push(id.to_owned());
        if metric=="rms"{energy=energy.add(Range::exact(value).square().mul(count_range(z-a)));}
        else if metric=="peak"{peak=peak.max(value);}else{return Ok(None)}
    }
    if cursor!=range.1||ids.is_empty(){return Ok(None)}
    let result=if metric=="rms"{energy.div(count_range(range.1-range.0))}else{Range::exact(peak)};
    Ok(result.defined.then_some((result,ids)))
}
fn compare(expected:&str,a:Range,z:Range)->&'static str{
    if !a.defined||!z.defined{return "unresolved-arithmetic"}
    let actual=if a.high<z.low{Some("less-than")}else if a.low>z.high{Some("greater-than")}
        else if a.low==a.high&&z.low==z.high&&a.low==z.low{Some("equal")}else{None};
    if let Some(order)=actual{if order==expected{"compatible-measured-relation"}else{"opposite-measured-relation"}}
    else{"unresolved-overlapping-retained-statistic-enclosures"}
}
struct TextRelation{index:usize,metric:String,predicate:String,first:String,second:String,explicit_audio:Option<String>,source_roles:Value}
fn text_relations(row:&Value,reopen:bool,b:&mut Budget,c:&AtomicBool)->Result<Vec<TextRelation>>{
    let Some(root)=row["root"].as_str().filter(|v|sha(v))else{return Ok(vec![])};
    if row["sha256"]!=root||row["native"]["learnedInterpretation"]["modality"]!="text"||
        row["rightsReceipt"].as_str().is_none_or(str::is_empty){return Ok(vec![])}
    let native=&row["native"];
    let mut texts=native["observations"].as_array().into_iter().flatten().filter_map(|r|r["selection"]["text"].as_str());
    let Some(raw)=texts.next()else{return Ok(vec![])};
    b.charge(raw.len()as u64/8+1,c)?;
    if texts.next().is_some()||row["bytes"]!=raw.len()||format!("{:x}",Sha256::digest(raw.as_bytes()))!=root{return Ok(vec![])}
    let reopened=if reopen{
        let Some(graph)=text_policy(native,row,root,true,b,c)?else{return Ok(vec![])};Some(graph)
    }else{None};
    let graph=if let Some(graph)=reopened.as_ref(){graph}else{
        let record=&native["semanticRelations"];if record["sourceRoot"]!=root||record["independentlyAccepted"]!=false{return Ok(vec![])}
        &record["textual"]
    };
    let mut result=Vec::new();let mut seen=BTreeSet::new();
    for (i,record) in graph["jointSourceIncidence"].as_array().into_iter().flatten().enumerate(){
        b.charge(1,c)?;
        if record["jointFields"].get("condition").is_some()||record["jointFields"].get("exception").is_some(){continue}
        let mut roles=BTreeMap::new();
        // These are exact native observation roles, not guesses based on
        // a prose keyword, a textual caption or an unverified audio name.
        for key in ["metric","predicate","subject","object","audioSourceRoot"]{
            if let Some(value)=motion_clock::exact_agreed(record,key,raw,graph,b,c)?{roles.insert(key,value);}
        }
        let (Some((metric,_)),Some((predicate,_)),Some((first,_)),Some((second,_)))=(roles.get("metric"),roles.get("predicate"),roles.get("subject"),roles.get("object"))else{continue};
        let metric=metric.to_ascii_lowercase();let predicate=predicate.to_ascii_lowercase();
        if !matches!(metric.as_str(),"rms"|"peak")||!matches!(predicate.as_str(),"less-than"|"greater-than"|"equal")||first==second{continue}
        let explicit=if record["jointFields"].get("audioSourceRoot").is_some(){
            let Some((pin,_))=roles.get("audioSourceRoot").filter(|(s,_)|sha(s))else{continue};Some((*pin).to_owned())
        }else{None};
        let mut spans=roles.values().map(|(_,span)|*span).collect::<Vec<_>>();spans.sort_unstable();
        if spans.windows(2).any(|p|p[0].1>p[1].0){continue}
        let evidence=json!({"window":record["window"],"objectPointer":record["objectPointer"],
            "roles":roles.iter().map(|(k,(v,span))|(*k,json!({"literal":v,"originalByteSpan":span}))).collect::<BTreeMap<_,_>>()});
        let key=crate::operative::digest_metered("creator-exact-text-acoustic-relation/1",&evidence,&mut|n|b.charge(n,c))?;
        if !seen.insert(key){continue}
        hold(&evidence,b,c)?;
        result.push(TextRelation{index:i,metric,predicate,first:(*first).into(),second:(*second).into(),explicit_audio:explicit,source_roles:evidence});
    }
    Ok(result)
}
fn audio_original(row:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let Some(root)=row["root"].as_str().filter(|r|sha(r))else{return Ok(None)};
    let custody=&row["native"]["referenceCustody"];
    if row["sha256"]!=root||row["mime"].as_str().is_none_or(|m|!m.starts_with("audio/"))||
        custody["schema"]!="asterion.creator-reference-custody/1"||custody["sha256"]!=root||custody["size"]!=row["bytes"]||
        custody["mime"]!=row["mime"]||row["bytes"].as_u64().unwrap_or(0)==0||row["rightsReceipt"].as_str().is_none_or(str::is_empty){return Ok(None)}
    // Direct native custody includes actual complete decoded statistics.
    // Re-derive the exact interval boundaries from those observations,
    // not the cached semantic graph or the original's caption.
    super::audio(&row["native"],root,false,b,c)
}
pub(super) fn graph(rows:&[Value],reopen:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut counts=BTreeMap::<&str,usize>::new();
    for row in rows{if let Some(root)=row["root"].as_str(){*counts.entry(root).or_default()+=1;}}
    let mut audio=BTreeMap::<&str,Value>::new();
    for row in rows{
        b.charge(1,c)?;let Some(root)=row["root"].as_str().filter(|r|counts.get(*r)==Some(&1))else{continue};
        if let Some(source)=audio_original(row,b,c)?{hold(&source,b,c)?;audio.insert(root,source);}
    }
    let mut comparisons=Vec::new();
    for row in rows{
        b.charge(1,c)?;let Some(root)=row["root"].as_str().filter(|r|counts.get(*r)==Some(&1))else{continue};
        for relation in text_relations(row,reopen,b,c)?{
            let mut observed=Vec::new();
            for (audio_root,source) in &audio{
                b.charge(1,c)?;
                if root==*audio_root||relation.explicit_audio.as_deref().is_some_and(|pin|pin!=*audio_root){continue}
                let Some(rate)=source["sampleRate"].as_u64()else{continue};
                let Some(intervals)=source["measuredIntervals"].as_array()else{continue};
                let(Some(first),Some(second))=(addressed_range(&relation.first,rate,intervals),addressed_range(&relation.second,rate,intervals))else{continue};
                if first.0<second.1&&second.0<first.1{continue}
                let(Some((a,a_ids)),Some((z,z_ids)))=(measure(intervals,first,&relation.metric,b,c)?,measure(intervals,second,&relation.metric,b,c)?)else{continue};
                let item=json!({"audioSourceRoot":audio_root,"firstFrameRange":[first.0,first.1],"secondFrameRange":[second.0,second.1],
                    "firstActualBlockIds":a_ids,"secondActualBlockIds":z_ids,"sampleRate":rate,
                    "metric":relation.metric,"numericReadback":if relation.metric=="rms"{"frame-weighted-square-of-retained-rms"}else{"maximum-retained-mean-channel-peak"},
                    "firstArithmeticEnclosure":[a.low,a.high],"secondArithmeticEnclosure":[z.low,z.high],
                    "comparison":compare(&relation.predicate,a,z),"sourceBinding":if relation.explicit_audio.is_some(){"exact-literal-original-sha256"}else{"conditional-reference-only"},
                    "rawAudioReconstructed":false,"sameRecordingIdentityEstablished":relation.explicit_audio.is_some(),"musicalMeaningEstablished":false});
                hold(&item,b,c)?;observed.push(item);
            }
            if observed.is_empty(){continue}
            let compatible=observed.iter().any(|r|r["comparison"]=="compatible-measured-relation");
            let opposite=observed.iter().any(|r|r["comparison"]=="opposite-measured-relation");
            let result=json!({"textSourceRoot":root,"textRecordIndex":relation.index,"exactAcquiredSourceRoles":relation.source_roles,
                "metric":relation.metric,"requestedPredicate":relation.predicate,"firstLiteral":relation.first,"secondLiteral":relation.second,
                "observations":observed,"state":if compatible&&opposite{"conflicting-conditional-recordings"}else if compatible{"some-compatible-recordings"}
                    else if opposite{"some-opposite-recordings"}else{"arithmetic-unresolved"},
                "independentlyAccepted":false,"canonicalTruth":false});
            hold(&result,b,c)?;comparisons.push(result);
        }
    }
    Ok(json!({"schema":SCHEMA,"comparisons":comparisons,"basis":BASIS,
        "optionalWitness":{"basis":BASIS,"textSourceRoot":"actual original","textRecordIndex":"actual learned record index",
            "audioSourceRoot":"actual original","comparison":"measured comparison state"},
        "rawAudioReconstructed":false,"songIdentityEstablished":false,"independentlyAccepted":false,"canonicalTruth":false}))
}
fn resource(error:&str)->bool{["E_LIMIT","E_RESOURCE_EXHAUSTED","E_BUDGET"].iter().any(|s|error.starts_with(s))}
pub(super) fn augment(mut context:Value,tokenizer:&Value,trained:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let Some(task)=context.get_mut("task").and_then(Value::as_object_mut)else{return Ok(context)};
    task.remove("crossModalAcousticHypotheses");
    if task.get("evidence").and_then(Value::as_array).is_none(){return Ok(context)}
    let mut local=Budget::new(b.max_bytes.saturating_sub(b.live_bytes)/4,b.max_work.saturating_sub(b.work)/12);
    let attempt=(||->Result<()>{
        let mut measured=graph(context["task"]["evidence"].as_array().unwrap(),false,&mut local,c)?;
        if measured["comparisons"].as_array().is_none_or(Vec::is_empty){return Ok(())}
        let baseline=token_count(&context,tokenizer,&mut local,c)?;
        if baseline<=trained{
            let rows=match measured["comparisons"].take(){Value::Array(v)=>v,_=>Vec::new()};
            measured["comparisons"]=json!([]);context["task"]["crossModalAcousticHypotheses"]=measured;
            for row in rows{
                local.charge(1,c)?;
                context["task"]["crossModalAcousticHypotheses"]["comparisons"].as_array_mut().unwrap().push(row);
                match token_count(&context,tokenizer,&mut local,c){
                    Ok(n)if n<=trained=>{},
                    Ok(_)=>{context["task"]["crossModalAcousticHypotheses"]["comparisons"].as_array_mut().unwrap().pop();}
                    Err(e)if !c.load(std::sync::atomic::Ordering::Relaxed)&&resource(&e.to_string())=>{
                        context["task"]["crossModalAcousticHypotheses"]["comparisons"].as_array_mut().unwrap().pop();break
                    },Err(e)=>return Err(e)
                }
            }
            if context["task"]["crossModalAcousticHypotheses"]["comparisons"].as_array().is_none_or(Vec::is_empty){
                context["task"].as_object_mut().unwrap().remove("crossModalAcousticHypotheses");
            }
        }else{context["task"]["crossModalAcousticHypotheses"]=measured;}
        Ok(())
    })();
    b.charge(local.work,c)?;b.reserve(local.peak_bytes)?;b.release(local.peak_bytes);
    match attempt{
        Ok(())=>{},
        Err(e)if !c.load(std::sync::atomic::Ordering::Relaxed)&&resource(&e.to_string())=>{context["task"].as_object_mut().unwrap().remove("crossModalAcousticHypotheses");}
        Err(e)=>return Err(e)
    }
    if let Some(value)=context["task"].get("crossModalAcousticHypotheses"){hold(value,b,c)?;}
    Ok(context)
}
pub(crate) fn witnesses(candidate:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    if context["task"]["crossModalAcousticHypotheses"]["schema"]!=SCHEMA{return Ok(vec![])}
    fn collect<'a>(v:&'a Value,path:&str,out:&mut Vec<(String,&'a Value)>,b:&mut Budget,c:&AtomicBool)->Result<()>{
        b.charge(path.len()as u64+1,c)?;
        if v["basis"]==BASIS&&v["textSourceRoot"].is_string()&&v["textRecordIndex"].is_u64()&&v["audioSourceRoot"].is_string()&&v["comparison"].is_string(){
            b.reserve(path.len()as u64+96)?;out.push((path.to_owned(),v));return Ok(())
        }
        match v{Value::Object(m)=>for(k,v)in m{collect(v,&format!("{path}/{}",k.replace('~',"~0").replace('/',"~1")),out,b,c)?;},
            Value::Array(a)=>for(i,v)in a.iter().enumerate(){collect(v,&format!("{path}/{i}"),out,b,c)?;},_=>{}}
        Ok(())
    }
    let mut requested=Vec::new();collect(candidate,"",&mut requested,b,c)?;
    if requested.is_empty(){return Ok(vec![])}
    let Some(rows)=context["task"]["evidence"].as_array()else{return Ok(vec![])};
    let mut local=Budget::new(b.max_bytes.saturating_sub(b.live_bytes)/4,b.max_work.saturating_sub(b.work)/12);
    let reopened=graph(rows,true,&mut local,c);
    b.charge(local.work,c)?;b.reserve(local.peak_bytes)?;b.release(local.peak_bytes);
    let actual=match reopened{Ok(v)=>{hold(&v,b,c)?;v},
        Err(e)if !c.load(std::sync::atomic::Ordering::Relaxed)&&resource(&e.to_string())=>Value::Null,Err(e)=>return Err(e)};
    let mut out=Vec::new();
    for(path,witness)in requested{
        let find=|graph:&Value|->Option<Value>{
            let group=graph["comparisons"].as_array()?.iter().find(|r|r["textSourceRoot"]==witness["textSourceRoot"]&&r["textRecordIndex"]==witness["textRecordIndex"])?;
            let observation=group["observations"].as_array()?.iter().find(|r|r["audioSourceRoot"]==witness["audioSourceRoot"])?;
            Some(observation.clone())
        };
        let observed=find(&actual);let contextual=find(&context["task"]["crossModalAcousticHypotheses"]);
        let exact=observed.as_ref().zip(contextual.as_ref()).is_some_and(|(a,z)|a==z&&a["comparison"]==witness["comparison"]&&matches!(a["comparison"].as_str(),Some("compatible-measured-relation"|"opposite-measured-relation")));
        // Only a reproduction of the actual measured relation comparison
        // is verified, never musical meaning or author intent. A mismatched
        // conditional interpretation is not an automatic semantic repair.
        let result=json!({"path":path,"sourceRoot":witness["textSourceRoot"],"left":format!("text-record/{}",witness["textRecordIndex"]),
            "right":witness["audioSourceRoot"],"metric":Value::Null,"predicate":"reproduce-measured-acoustic-relation",
            "state":if exact{"supported"}else{"unresolved"},"exactSourceContradiction":false,
            "observations":[{"association":"exact-acquired-conditional-acoustic-comparison","requestedComparison":witness["comparison"],
                "actual":observed,"representationMatches":exact,"musicalMeaningEstablished":false}],"canonicalTruth":false});
        hold(&result,b,c)?;out.push(result);
    }
    Ok(out)
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn actual_acquired_roles_and_full_decoded_summary_are_required()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<24,1_000_000);
        let source="a/0 rms less-than a/1";let root=format!("{:x}",Sha256::digest(source.as_bytes()));
        let field=|key:&str,literal:&str|{let a=source.find(literal).unwrap();json!({"path":format!("/relation/{key}"),"startByte":a,"endByte":a+literal.len()})};
        let text=json!({"root":root,"sha256":root,"bytes":source.len(),"rightsReceipt":"fixture",
            "native":{"observations":[{"selection":{"text":source}}],"learnedInterpretation":{
                "schema":"nexus.creator-acquired-observation/1","sourceSha256":root,"modality":"text","independentlyAccepted":false,
                "windows":[{"complete":true,"scope":{"startByte":0,"endByte":source.len()},"alternatives":[{
                    "value":{"relation":{"subject":"a/0","metric":"rms","predicate":"less-than","object":"a/1"}},
                    "literalSupport":[field("subject","a/0"),field("metric","rms"),field("predicate","less-than"),field("object","a/1")],
                    "searchComplete":true,"independentlyAccepted":false}]}]}}});
        let make=|sha:&str,a:f64,z:f64|json!({"root":sha,"sha256":sha,"bytes":42,"mime":"audio/wav","rightsReceipt":"fixture",
            "native":{"referenceCustody":{"schema":"asterion.creator-reference-custody/1","sha256":sha,"mime":"audio/wav","size":42},
                "observations":[{"schema":"asterion.creator-acoustic-observation/1","frames":200,"sampleRate":1000,"channels":1,
                    "intervals":[{"frames":100,"rms":a,"peak":a,"meanAbsoluteDifference":0.0,"zeroCrossings":0},
                        {"frames":100,"rms":z,"peak":z,"meanAbsoluteDifference":0.0,"zeroCrossings":0}]}]}});
        let audio= "a".repeat(64);let conflict="b".repeat(64);
        let originals=vec![text,make(&audio,0.2,0.8),make(&conflict,0.8,0.2)];
        let actual=graph(&originals,true,&mut b,&cancel)?;
        let rows=actual["comparisons"].as_array().unwrap();assert_eq!(rows.len(),1);
        assert_eq!(rows[0]["state"],"conflicting-conditional-recordings");
        assert_eq!(rows[0]["observations"][0]["sameRecordingIdentityEstablished"],false);
        let mut contextual=super::super::structure_cross_original(json!({"task":{"evidence":originals}}),&mut b,&cancel)?;
        let cached=graph(contextual["task"]["evidence"].as_array().unwrap(),false,&mut b,&cancel)?;
        assert_eq!(cached,actual);
        contextual["task"]["crossModalAcousticHypotheses"]=cached;
        let mut claim=json!({"basis":BASIS,"textSourceRoot":root,"textRecordIndex":rows[0]["textRecordIndex"],
            "audioSourceRoot":audio,"comparison":"compatible-measured-relation"});
        assert_eq!(witnesses(&claim,&contextual,&mut b,&cancel)?[0]["state"],"supported");
        claim["comparison"]=json!("opposite-measured-relation");
        assert_eq!(witnesses(&claim,&contextual,&mut b,&cancel)?[0]["state"],"unresolved");
        Ok(())
    }
    #[test]fn exact_clock_and_complete_block_statistics_not_partial_waveform_or_semantic_claim()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(1<<20,100_000);
        let intervals=vec![json!({"interval":"a/0","startFrame":0,"endFrame":100,"rms":0.2,"peak":0.3}),
            json!({"interval":"a/1","startFrame":100,"endFrame":200,"rms":0.7,"peak":0.8}),
            json!({"interval":"a/2","startFrame":200,"endFrame":300,"rms":0.8,"peak":0.9})];
        assert_eq!(addressed_range("0 ms..100 ms",1000,&intervals),Some((0,100)));
        assert_eq!(addressed_range("0.0015 s..100 ms",1000,&intervals),None);
        assert!(measure(&intervals,(0,150),"rms",&mut b,&stop)?.is_none());
        let(a,_)=measure(&intervals,(0,100),"rms",&mut b,&stop)?.unwrap();
        let(z,ids)=measure(&intervals,(100,300),"rms",&mut b,&stop)?.unwrap();
        assert_eq!(ids,vec!["a/1","a/2"]);
        assert_eq!(compare("less-than",a,z),"compatible-measured-relation");
        assert_eq!(compare("greater-than",a,z),"opposite-measured-relation");
        assert_eq!(compare("equal",Range::interval(0.1,0.2),Range::interval(0.19,0.3)),"unresolved-overlapping-retained-statistic-enclosures");
        Ok(())
    }
}
