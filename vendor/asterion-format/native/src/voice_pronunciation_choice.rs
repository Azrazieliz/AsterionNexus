//! Select an actually emitted, structurally complete acquired pronunciation.
//! No spelling-to-phone fabrication, external dictionary or inference from
//! generated waveforms. The optional signed observation memory composes only
//! actually aligned grapheme/phone fragments on novel utterances. No claim
//! of pronunciation quality or intelligibility. The old exact-one
//! decoder contract remains available to historical signed controllers.
use crate::{Result,operative};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
use sha2::{Digest,Sha256};
pub(crate) const POLICY:&str="asterion.voice-acquired-pronunciation-choice/1";

fn inventory(rows:&Value)->Result<BTreeMap<u64,&str>>{
    let mut result=BTreeMap::new();
    for row in rows.as_array().filter(|v|!v.is_empty()).ok_or("E_MODEL: signed Voice pronunciation inventory")?{
        let id=row["id"].as_u64().filter(|x|*x>0).ok_or("E_MODEL: signed phone id")?;
        let language=row["language"].as_str().filter(|v|!v.is_empty()).ok_or("E_MODEL: signed phone language")?;
        if result.insert(id,language).is_some(){return Err("E_MODEL: duplicate signed phone id".into())}
    }Ok(result)
}
/// Literal coverage is over Unicode scalars, not UTF-8 byte offsets. Spaces
/// may be gaps between actual learned units. All other content must be
/// covered, including punctuation; overlapping grapheme-phone units are
/// permitted, but spans may not reorder.
fn validate(value:&Value,text:&str,locale:&str,phones:&BTreeMap<u64,&str>,capacity:usize,charge:&dyn Fn(u64)->Result<()>)->Result<Option<Vec<u64>>>{
    let Some(language)=value["language"].as_str().filter(|v|!v.is_empty())else{return Ok(None)};
    if !locale.is_empty()&&locale!=language{return Ok(None)}
    if value.as_object().is_none_or(|v|v.len()!=2){return Ok(None)}
    let Some(units)=value["units"].as_array().filter(|v|!v.is_empty()&&v.len()<=capacity)else{return Ok(None)};
    let chars=text.chars().collect::<Vec<_>>();let mut furthest=0usize;let mut previous=0usize;let mut ids=Vec::with_capacity(units.len());
    for u in units{
        charge(32)?;
        if u.as_object().is_none_or(|v|v.len()!=5){return Ok(None)}
        let (Some(id),Some(start),Some(end))=(u["phone"].as_u64(),u["start"].as_u64().and_then(|n|usize::try_from(n).ok()),u["end"].as_u64().and_then(|n|usize::try_from(n).ok()))else{return Ok(None)};
        if phones.get(&id).copied()!=Some(language)||start<previous||end<start||end>chars.len()||
            !u["stress"].as_f64().is_some_and(|x|x.is_finite()&&(0.0..=1.0).contains(&x))||
            !matches!(u["boundary"].as_str(),Some("none"|"syllable"|"word"|"phrase"|"sentence")){
            return Ok(None)
        }
        if start>furthest{
            charge((start-furthest)as u64)?;
            if chars[furthest..start].iter().any(|c|!c.is_whitespace()){return Ok(None)}
        }
        furthest=furthest.max(end);previous=start;ids.push(id);
    }
    charge((chars.len()-furthest)as u64)?;
    if chars[furthest..].iter().any(|c|!c.is_whitespace())||!chars.iter().any(|c|!c.is_whitespace()){return Ok(None)}
    Ok(Some(ids))
}
const MEMORY:&str="asterion.voice-observed-phonology-memory/1";
const COMPOSITION:&str="observed-grapheme-composition";

// A source fragment is the union of overlapping, positively observed
// grapheme-phone spans. Splitting at a grapheme or inventing a phone ID is
// prohibited. Ambiguous correspondences are removed, not silently averaged.
fn fragments(text:&str,units:&[Value])->Vec<(String,Vec<Value>,usize,usize)>{
    let chars=text.chars().collect::<Vec<_>>();
    let mut result=Vec::new();let mut at=0;
    while at<units.len(){
        let Some(start)=units[at]["start"].as_u64().map(|x|x as usize)else{return vec![]};
        let Some(mut end)=units[at]["end"].as_u64().map(|x|x as usize)else{return vec![]};
        if end<=start||end>chars.len(){return vec![]}
        let mut next=at+1;
        while next<units.len(){
            let Some(first)=units[next]["start"].as_u64().map(|x|x as usize)else{return vec![]};
            let Some(last)=units[next]["end"].as_u64().map(|x|x as usize)else{return vec![]};
            if last<=first||last>chars.len(){return vec![]}
            if first>=end{break}
            end=end.max(last);next+=1;
        }
        if chars[start..end].iter().any(|c|!c.is_whitespace()){
            let group=units[at..next].iter().map(|u|{
                let mut row=u.clone(); row["start"]=json!(u["start"].as_u64().unwrap()-start as u64);
                row["end"]=json!(u["end"].as_u64().unwrap()-start as u64);row
            }).collect();
            result.push((chars[start..end].iter().collect(),group,start,end));
        }
        at=next;
    }
    result
}
fn signature(units:&[Value])->Vec<(u64,u64,u64)>{
    units.iter().map(|u|(u["phone"].as_u64().unwrap_or(0),u["start"].as_u64().unwrap_or(u64::MAX),u["end"].as_u64().unwrap_or(0))).collect()
}
/// Lower only the actual acquired exact source observations which passed the
/// initial dual-journal authority. This is a compact reusable orthographic
/// memory, separate from the already trained numerical phonology decoder.
/// No prior hypothesized or synthesized pronunciation becomes a teacher.
pub(crate) fn observed_memory(observations:&Value,inventory_rows:&Value,capacity:usize,charge:&dyn Fn(u64)->Result<()>)->Result<Value>{
    let phones=inventory(inventory_rows)?;
    let mut groups=BTreeMap::<(String,String),(Vec<Value>,BTreeSet<String>,bool)>::new();
    for (digest,raw) in observations.as_object().into_iter().flatten(){
        let Some(raw)=raw.as_str()else{continue};
        if !raw.contains("\"phonology\""){continue}
        charge(raw.len()as u64*4+64)?;
        let doc:Value=serde_json::from_str(raw)?;
        if doc["component"]!="phonology"{continue}
        if format!("{:x}",Sha256::digest(raw.as_bytes()))!=*digest{return Err("E_INTEGRITY: exact acquired phonology observation changed".into())}
        let text=doc["captured_context"]["transcript"].as_str().ok_or("E_EVIDENCE: observed phonology transcript")?;
        let value=&doc["value"];
        if validate(value,text,"",&phones,capacity,charge)?.is_none(){continue}
        let language=value["language"].as_str().unwrap();
        for (text,units,_,_) in fragments(text,value["units"].as_array().unwrap()){
            charge(text.len()as u64+units.len()as u64*32)?;
            let entry=groups.entry((language.to_owned(),text)).or_insert_with(||(units.clone(),BTreeSet::new(),false));
            if signature(&entry.0)!=signature(&units){entry.2=true;}
            entry.1.insert(digest.to_owned());
        }
    }
    // Globally ambiguous graphemes can still have an observed unambiguous
    // pronunciation in an exact local lexical context. Learn the adjoining
    // literal span only from the same verified alignment, using independent
    // left/right witnesses. Contradictions in a context are excluded, and
    // equally supported contradictory contexts are left to the existing
    // ambiguity-preserving lattice. No inferred phone can teach this memory.
    let mut contexts=BTreeMap::<(String,String,&str,String),(Vec<Value>,BTreeSet<String>,bool)>::new();
    if groups.values().any(|entry|entry.2){
        for (digest,raw) in observations.as_object().into_iter().flatten(){
            let Some(raw)=raw.as_str()else{continue};
            if !raw.contains("\"phonology\""){continue}
            charge(raw.len()as u64*4+64)?;
            let doc:Value=serde_json::from_str(raw)?;
            if doc["component"]!="phonology"{continue}
            // The identical immutable observation object was hash-checked
            // above, but its literal coverage remains mandatory here.
            let text=doc["captured_context"]["transcript"].as_str().ok_or("E_EVIDENCE: observed phonology transcript")?;
            let value=&doc["value"];
            if validate(value,text,"",&phones,capacity,charge)?.is_none(){continue}
            let language=value["language"].as_str().unwrap();
            let spans=fragments(text,value["units"].as_array().unwrap());
            for (i,(literal,units,start,end)) in spans.iter().enumerate(){
                charge(literal.len()as u64+units.len()as u64*32)?;
                if !groups.get(&(language.to_owned(),literal.clone())).is_some_and(|entry|entry.2){continue}
                let left=i.checked_sub(1).and_then(|j|spans.get(j)).filter(|n|n.3==*start);
                let right=spans.get(i+1).filter(|n|n.2==*end);
                for (side,witness) in [("left",left),("right",right)]{
                    let Some((neighbor,_,_,_))=witness else{continue};
                    charge(neighbor.len()as u64+32)?;
                    let entry=contexts.entry((language.to_owned(),literal.clone(),side,neighbor.clone())).or_insert_with(||(units.clone(),BTreeSet::new(),false));
                    if signature(&entry.0)!=signature(units){entry.2=true;}
                    entry.1.insert(digest.to_owned());
                }
            }
        }
    }
    let mut rows=groups.into_iter().filter_map(|((language,text),(units,evidence,ambiguous))|
        (!ambiguous).then(||json!({"language":language,"text":text,"units":units,"evidence":evidence}))).collect::<Vec<_>>();
    rows.extend(contexts.into_iter().filter_map(|((language,text,side,neighbor),(units,evidence,ambiguous))|
        (!ambiguous).then(||json!({"language":language,"text":text,"units":units,"evidence":evidence,"conditions":{(side):neighbor}}))));
    if rows.is_empty(){Ok(Value::Null)}else{Ok(json!({"schema":MEMORY,"fragments":rows}))}
}

fn evidence_digest(value:&Value)->bool{value.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')))}
/// The established exact weighted lattice solver owns the search, capacity,
/// ambiguity and bounded memory accounting. The E06 adapter only lowers
/// previously acquired literal grapheme fragments; it is not a new spelling
/// rule engine. No phone or confidence is synthesized by this adapter.
pub(crate) struct CompositionResources<'a>{
    pub memory:u64,pub work:u64,pub cancel:&'a std::sync::atomic::AtomicBool,pub peak:std::cell::Cell<u64>,
}
fn compose(memory:&Value,text:&str,language:&str,phones:&BTreeMap<u64,&str>,capacity:usize,resources:Option<&CompositionResources<'_>>,charge:&dyn Fn(u64)->Result<()>)->Result<Option<(Value,BTreeSet<String>,usize)>>{
    if memory.is_null(){return Ok(None)}
    let resources=resources.ok_or("E_RESOURCE_EXHAUSTED: exact observed pronunciation resource authority unavailable")?;
    if memory["schema"]!=MEMORY{return Err("E_INTEGRITY: observed pronunciation memory schema".into())}
    let count=text.chars().count();if count==0{return Ok(None)}
    let scratch=crate::native_program::value_bytes(memory,resources.memory,0)?.checked_mul(4).ok_or("E_LIMIT: observed pronunciation workspace")?;
    let remaining_memory=resources.memory.checked_sub(scratch).ok_or("E_RESOURCE_EXHAUSTED: observed pronunciation workspace")?;
    resources.peak.set(resources.peak.get().max(scratch));
    let rows=memory["fragments"].as_array().ok_or("E_MODEL: observed pronunciation fragments")?;
    let mut groups=BTreeMap::<&str,Vec<(&Value,Value)>>::new();
    for row in rows{
        charge(64)?;
        let locale=operative::field(row,"language")?;
        if !language.is_empty()&&language!=locale{continue}
        let literal=operative::field(row,"text")?;
        let evidence=row["evidence"].as_array().filter(|v|!v.is_empty()&&v.iter().all(evidence_digest)).ok_or("E_EVIDENCE: exact observed pronunciation roots")?;
        charge(evidence.len()as u64*32+literal.len() as u64)?;
        let value=json!({"language":locale,"units":row["units"]});
        if literal.is_empty()||validate(&value,literal,locale,phones,capacity,charge)?.is_none(){return Err("E_INTEGRITY: invalid observed pronunciation fragment".into())}
        let units=row["units"].as_array().unwrap().iter().map(|u|json!({"phone":u["phone"],"start":u["start"],"end":u["end"],
            // Lexical ranking does not claim transferred prosody. Restore
            // exact observed relative stress after the path is selected.
            "stressMilli":(u["stress"].as_f64().unwrap()*1000.).round()as u64,"boundary":"none"})).collect::<Vec<_>>();
        let mut edge=json!({"id":operative::digest("voice-observed-phonology-fragment",row)?,"surface":literal,"scope":"grapheme","cost":1,"units":units,"evidence":evidence});
        if let Some(conditions)=row.get("conditions"){
            let map=conditions.as_object().filter(|v|v.len()==1&&v.iter().all(|(side,witness)|matches!(side.as_str(),"left"|"right")&&witness.as_str().is_some_and(|w|!w.is_empty()))).ok_or("E_INTEGRITY: exact observed local pronunciation conditions")?;
            charge(map.values().filter_map(Value::as_str).map(str::len).sum::<usize>() as u64)?;
            edge["conditions"]=conditions.clone();
        }
        groups.entry(locale).or_default().push((row,edge));
    }
    let mut completed=None;let mut remaining_work=resources.work;
    for (locale,edges) in groups{
        let model=json!({"schema":"asterion.pronunciation-lattice/1","revision":operative::digest("voice-observed-phonology-memory",memory)?,
            "locale":locale,"phones":phones.iter().filter_map(|(id,l)|(*l==locale).then_some(*id)).collect::<Vec<_>>(),
            "rows":edges.iter().map(|(_,edge)|edge).collect::<Vec<_>>()});
        // One result is usable only if the existing solver proves no tied
        // unresolved alternative. Limits derive from actual literal extent,
        // enrolled graph, signed phone capacity and remaining work/bytes.
        let policy=json!({"maximumAlternatives":1,"maximumTransitions":remaining_work,"maximumEdges":edges.len(),
            "maximumScalars":count,"maximumUnits":capacity,"ambiguityCost":0});
        let request=json!({"text":text,"locale":locale});
        let mut budget=crate::owned_inference::Budget::new(remaining_memory,remaining_work);
        let resolved=super::phonology::resolve(&model,&request,&policy,&mut budget,resources.cancel);
        resources.peak.set(resources.peak.get().max(scratch.checked_add(budget.peak_bytes).ok_or("E_LIMIT: observed pronunciation peak")?));
        charge(budget.work)?;remaining_work=remaining_work.saturating_sub(budget.work);
        let solved=resolved?;
        let alternatives=solved["values"].as_array().ok_or("E_MODEL: actual pronunciation lattice alternatives")?;
        if solved["complete"]!=true{return Ok(None)}
        if alternatives.is_empty(){continue}
        if alternatives.len()!=1||completed.is_some(){return Ok(None)}
        let candidate=&alternatives[0]["value"];
        let derivation=candidate["derivation"].as_array().filter(|v|!v.is_empty()).ok_or("E_INTEGRITY: exact observed lexical derivation")?;
        let actual=candidate["units"].as_array().ok_or("E_INTEGRITY: exact observed lexical units")?;
        let mut output=Vec::new();let mut evidence=BTreeSet::new();let mut cursor=0;
        for id in derivation{
            charge(32)?;
            let (source,_)=edges.iter().find(|(_,edge)|edge["id"]==*id).ok_or("E_INTEGRITY: missing observed pronunciation fragment")?;
            let source_units=source["units"].as_array().unwrap();
            let selected=actual.get(cursor..cursor+source_units.len()).ok_or("E_INTEGRITY: observed pronunciation changed unit count")?;
            let offset=selected[0]["start"].as_u64().unwrap().checked_sub(source_units[0]["start"].as_u64().unwrap()).ok_or("E_INTEGRITY: observed lexical span")?;
            for (source_unit,actual_unit) in source_units.iter().zip(selected){
                charge(24)?;
                if source_unit["phone"]!=actual_unit["phone"]||source_unit["start"].as_u64().unwrap()+offset!=actual_unit["start"].as_u64().unwrap()||
                    source_unit["end"].as_u64().unwrap()+offset!=actual_unit["end"].as_u64().unwrap(){return Err("E_INTEGRITY: observed pronunciation changed original phone or span".into())}
                let mut row=actual_unit.clone();row["stress"]=source_unit["stress"].clone();output.push(row);
            }
            cursor+=source_units.len();evidence.extend(source["evidence"].as_array().unwrap().iter().map(|v|v.as_str().unwrap().to_owned()));
        }
        if cursor!=actual.len(){return Err("E_INTEGRITY: extra observed pronunciation units".into())}
        let value=json!({"language":locale,"units":output});
        if validate(&value,text,language,phones,capacity,charge)?.is_none(){return Ok(None)}
        completed=Some((value,evidence,derivation.len()));
    }
    Ok(completed)
}

pub(crate) fn choose(request:&Value,charge:&dyn Fn(u64)->Result<()>)->Result<Value>{
    choose_with_resources(request,None,charge)
}
pub(crate) fn choose_with_resources(request:&Value,resources:Option<&CompositionResources<'_>>,charge:&dyn Fn(u64)->Result<()>)->Result<Value>{
    if request["policy"]!=POLICY{return Err("E_SCOPE: exact acquired Voice pronunciation choice".into())}
    let text=request["transcript"].as_str().filter(|v|!v.trim().is_empty()).ok_or("E_TYPE: literal Voice transcript")?;
    let locale=request["language"].as_str().ok_or("E_TYPE: requested Voice language")?;
    let capacity=usize::try_from(request["capacity"].as_u64().filter(|x|*x>0).ok_or("E_MODEL: actual Voice pronunciation capacity")?)?;
    charge(request["inventory"].as_array().map_or(0,|v|v.len()as u64)*32)?;
    let phones=inventory(&request["inventory"])?;
    let decoded=&request["decoded"];let frontier=decoded["complete"].as_bool().ok_or("E_EVIDENCE: acquired Voice decoder completion")?;
    let rows=decoded["values"].as_array().ok_or("E_MODEL: acquired Voice pronunciation candidates")?;
    let mut selected:Option<(usize,f64,f64,usize)>=None;let mut accepted=0usize;
    for (index,row) in rows.iter().enumerate(){
        charge(text.len()as u64*2+64)?;
        let Some(ids)=validate(&row["value"],text,locale,&phones,capacity,charge)?else{continue};
        let Some(log)=row["log_probability"].as_f64().filter(|x|x.is_finite()&&*x<=0.)else{continue};
        let Some(tokens)=row["tokens"].as_array().filter(|v|!v.is_empty()&&v.iter().all(|x|x.as_u64().is_some()))else{continue};
        charge(tokens.len()as u64)?;
        let nll=-log/tokens.len()as f64;accepted+=1;
        let better=selected.is_none_or(|(_,old,old_log,_)|nll<old||nll==old&&log>old_log);
        if better{selected=Some((index,nll,log,ids.len()));}
    }
    let Some((index,nll,log,count))=selected else{
        let memory=&request["observedMemory"];
        let Some((value,evidence,fragments))=compose(memory,text,locale,&phones,capacity,resources,charge)?else{
            return Err("E_INCONCLUSIVE: no fully covered acquired Voice pronunciation".into())
        };
        let count=value["units"].as_array().unwrap().len();
        return Ok(json!({"pronunciation":value,"proof":{"policy":POLICY,"method":COMPOSITION,"availableCandidates":rows.len(),"validCandidates":0,
            "selectedCandidate":null,"frontierComplete":frontier,"rankedAvailableOnly":false,"nativeMeanTokenNll":null,"nativeLogProbability":null,
            "memoryDigest":operative::digest("voice-observed-phonology-memory",memory)?,"observedEvidence":evidence,"fragmentCount":fragments,
            "transcriptDigest":operative::digest("voice-selected-pronunciation-transcript",&json!(text))?,
            "pronunciationDigest":operative::digest("voice-selected-pronunciation",&value)?,"literalScalarCount":text.chars().count(),
            "language":value["language"],"phoneCount":count,"claimsCanonicalPronunciation":false,"claimsIntelligibility":false}}))
    };
    let value=&rows[index]["value"];
    Ok(json!({"pronunciation":value,"proof":{"policy":POLICY,"availableCandidates":rows.len(),"validCandidates":accepted,
        "selectedCandidate":index,"frontierComplete":frontier,"rankedAvailableOnly":true,"nativeMeanTokenNll":nll,"nativeLogProbability":log,
        "transcriptDigest":operative::digest("voice-selected-pronunciation-transcript",&json!(text))?,
        "pronunciationDigest":operative::digest("voice-selected-pronunciation",value)?,"literalScalarCount":text.chars().count(),
        "language":value["language"],"phoneCount":count,"claimsCanonicalPronunciation":false,"claimsIntelligibility":false}}))
}
pub(crate) fn verify(receipt:&Value,pronunciation:&Value,text:&str,locale:&str,inventory_rows:&Value,capacity:usize,segments:&[Value],charge:&dyn Fn(u64)->Result<()>)->Result<()>{
    verify_with_memory(receipt,pronunciation,text,locale,inventory_rows,capacity,segments,&Value::Null,None,charge)
}
pub(crate) fn verify_with_memory(receipt:&Value,pronunciation:&Value,text:&str,locale:&str,inventory_rows:&Value,capacity:usize,segments:&[Value],memory:&Value,resources:Option<&CompositionResources<'_>>,charge:&dyn Fn(u64)->Result<()>)->Result<()>{
    charge(inventory_rows.as_array().map_or(0,|v|v.len()as u64)*32)?;
    let phones=inventory(inventory_rows)?;
    let ids=validate(pronunciation,text,locale,&phones,capacity,charge)?.ok_or("E_INTEGRITY: selected acquired literal pronunciation")?;
    let compositional=receipt["method"]==COMPOSITION;
    if compositional{
        let (actual,evidence,count)=compose(memory,text,locale,&phones,capacity,resources,charge)?.ok_or("E_INTEGRITY: no complete observed pronunciation composition")?;
        if actual!=*pronunciation||receipt["observedEvidence"]!=json!(evidence)||receipt["fragmentCount"]!=count||
            receipt["memoryDigest"]!=operative::digest("voice-observed-phonology-memory",memory)?||receipt["rankedAvailableOnly"]!=false||
            !receipt["nativeMeanTokenNll"].is_null()||!receipt["nativeLogProbability"].is_null()||receipt["validCandidates"]!=0||
            !receipt["selectedCandidate"].is_null()||receipt["availableCandidates"].as_u64().is_none(){return Err("E_INTEGRITY: actual observed pronunciation receipts".into())}
    }else if !receipt["method"].is_null()||receipt["rankedAvailableOnly"]!=true||
        receipt["nativeMeanTokenNll"].as_f64().is_none_or(|x|!x.is_finite()||x<0.)||
        receipt["nativeLogProbability"].as_f64().is_none_or(|x|!x.is_finite()||x>0.)||
        receipt["availableCandidates"].as_u64().is_none_or(|n|n==0||receipt["validCandidates"].as_u64().is_none_or(|k|k==0||k>n)||receipt["selectedCandidate"].as_u64().is_none_or(|i|i>=n)){
        return Err("E_INTEGRITY: actual graph pronunciation selection receipt".into())
    }
    if receipt["policy"]!=POLICY||receipt["claimsCanonicalPronunciation"]!=false||
        receipt["claimsIntelligibility"]!=false||receipt["frontierComplete"].as_bool().is_none()||
        receipt["transcriptDigest"]!=operative::digest("voice-selected-pronunciation-transcript",&json!(text))?||
        receipt["pronunciationDigest"]!=operative::digest("voice-selected-pronunciation",pronunciation)?||
        receipt["literalScalarCount"]!=text.chars().count()||receipt["phoneCount"]!=ids.len()||receipt["language"]!=pronunciation["language"]||
        ids.len()!=segments.len()||ids.iter().zip(segments).any(|(id,row)|row["phone"]!=*id){
        return Err("E_INTEGRITY: actual acquired Voice pronunciation choice or timeline".into())
    }Ok(())
}
fn c(v:Value)->Value{json!({"op":"const","value":v})}
fn v(name:&str)->Value{json!({"op":"var","name":name})}
fn get(value:Value,path:&str)->Value{json!({"op":"get","value":value,"path":path})}
fn input(path:&str,default:Value)->Value{json!({"op":"get","value":{"op":"input","path":""},"path":path,"default":c(default)})}
fn active()->Value{json!({"op":"and","items":[{"op":"not","value":v("manual")},{"op":"compare","operator":"eq","args":[input("/voicePronunciationChoice",Value::Null),c(json!(POLICY))]}]})}
fn branch(predicate:Value,yes:Value,no:Value)->Value{json!({"op":"if","condition":predicate,"then":yes,"else":no})}
pub(crate) fn proof()->Value{branch(active(),get(v("pronunciationSelection"),"/proof"),c(Value::Null))}
/// One actual phonology invocation for both old and new branches; native
/// routing binds that same invocation. Old exact deterministic choose and
/// old strict transcript AST remain untouched when new port is absent.
pub(crate) fn bind(program:&mut Value,inventory:&Value,capacity:u64)->Result<()>{
    bind_with_memory(program,inventory,capacity,&Value::Null)
}
pub(crate) fn bind_with_memory(program:&mut Value,inventory:&Value,capacity:u64,memory:&Value)->Result<()>{
    let rows=program["body"]["value"]["bindings"].as_array_mut().ok_or("E_MODEL: actual Voice pronunciation bindings")?;
    let at=rows.iter().position(|r|r["name"]=="pronunciation").ok_or("E_MODEL: acquired pronunciation binding")?;
    let old=rows[at].pointer_mut("/value/else").ok_or("E_MODEL: old actual pronunciation route")?;
    if old.pointer("/value/name")!=Some(&json!("choose")){return Err("E_MODEL: exact old acquired pronunciation choice".into())}
    let decoder=old.pointer_mut("/value/args/0").ok_or("E_MODEL: actual acquired pronunciation decoder")?.take();
    *old.pointer_mut("/value/args/0").unwrap()=v("phonologyDecoded");
    let prior=old.clone();
    *old=branch(active(),get(v("pronunciationSelection"),"/pronunciation"),prior);
    let mut selector=json!({"op":"voice.select-acquired-pronunciation","request":{"op":"record","fields":{
        "policy":c(json!(POLICY)),"decoded":v("phonologyDecoded"),"transcript":input("/instruction",Value::Null),
        "language":input("/voicePronunciationLanguage",json!("")),"inventory":c(inventory.clone()),"capacity":c(json!(capacity))
    }}});
    if !memory.is_null(){selector["request"]["fields"]["observedMemory"]=c(memory.clone());}
    rows.insert(at,json!({"name":"phonologyDecoded","value":branch(v("manual"),c(Value::Null),decoder)}));
    rows.insert(at+1,json!({"name":"pronunciationSelection","value":branch(active(),selector,c(Value::Null))}));
    let ids=rows.iter_mut().find(|r|r["name"]=="ids").and_then(|r|r.pointer_mut("/value/else")).ok_or("E_MODEL: exact literal Voice phone route")?;
    let prior=ids.clone();
    *ids=branch(active(),json!({"op":"map","itemName":"selectedUnit","value":get(v("pronunciation"),"/units"),
        "body":get(v("selectedUnit"),"/phone")}),prior);
    Ok(())
}
#[cfg(test)]mod tests{
 use super::*;
 fn unit(phone:u64,start:usize,end:usize)->Value{json!({"phone":phone,"start":start,"end":end,"stress":0.5,"boundary":"word"})}
 fn candidate(language:&str,units:Vec<Value>,score:f64)->Value{json!({"value":{"language":language,"units":units},"log_probability":score,"tokens":vec![1;30]})}
 #[test]fn complete_literal_candidate_survives_incomplete_frontier_and_wrong_language()->Result<()>{
    let inventory=json!([{"id":1,"language":"en"},{"id":2,"language":"en"},{"id":3,"language":"fr"}]);
    let text="A 猫";let rows=vec![candidate("en",vec![unit(1,0,1)],-1.),candidate("fr",vec![unit(3,0,3)],-2.),
        candidate("en",vec![unit(1,0,1),unit(2,2,3)],-4.),candidate("en",vec![unit(2,0,3)],-9.)];
    let q=json!({"policy":POLICY,"decoded":{"complete":false,"values":rows},"transcript":text,"language":"en","capacity":8,"inventory":inventory});
    let selected=choose(&q,&|_|Ok(()))?;
    assert_eq!(selected["pronunciation"],q["decoded"]["values"][2]["value"]);
    let proof=&selected["proof"];assert_eq!(proof["literalScalarCount"],3);assert_eq!(proof["validCandidates"],2);assert_eq!(proof["frontierComplete"],false);
    let timeline=[json!({"phone":1}),json!({"phone":2})];
    verify(proof,&selected["pronunciation"],text,"en",&inventory,8,&timeline,&|_|Ok(()))?;
    assert!(verify(proof,&selected["pronunciation"],text,"en",&inventory,8,&[json!({"phone":2}),json!({"phone":1})],&|_|Ok(())).is_err());
    let mut missing=q.clone();missing["decoded"]["values"]=json!([candidate("en",vec![unit(1,0,1)],-1.)]);
    assert!(choose(&missing,&|_|Ok(())).is_err());Ok(())
 }
 #[test]fn novel_japanese_fragment_composition_uses_only_exact_observed_phones()->Result<()>{
    let inventory=json!([{"id":1,"language":"ja"},{"id":2,"language":"ja"},{"id":3,"language":"ja"},{"id":4,"language":"ja"},{"id":5,"language":"en"}]);
    let doc=json!({"component":"phonology","captured_context":{"transcript":"きゃく"},"value":{"language":"ja","units":[unit(1,0,2),unit(2,0,2),unit(3,2,3),unit(4,2,3)]}});
    let raw=serde_json::to_string(&doc)?;let digest=format!("{:x}",Sha256::digest(raw.as_bytes()));
    let observations=json!({(digest.clone()):raw});
    let memory=observed_memory(&observations,&inventory,8,&|_|Ok(()))?;
    assert_eq!(memory["fragments"].as_array().unwrap().len(),2);
    let request=json!({"policy":POLICY,"decoded":{"complete":true,"values":[]},"transcript":"くきゃく","language":"ja","capacity":8,"inventory":inventory,"observedMemory":memory});
    let cancel=std::sync::atomic::AtomicBool::new(false);let resources=CompositionResources{memory:16<<20,work:1_000_000,cancel:&cancel,peak:std::cell::Cell::new(0)};
    let output=choose_with_resources(&request,Some(&resources),&|_|Ok(()))?;let proof=&output["proof"];
    assert_eq!(proof["method"],COMPOSITION);assert_eq!(proof["fragmentCount"],3);assert_eq!(proof["observedEvidence"],json!([digest]));
    assert!(proof["nativeLogProbability"].is_null());assert_eq!(proof["claimsCanonicalPronunciation"],false);
    let timeline=[3,4,1,2,3,4].map(|id|json!({"phone":id}));
    verify_with_memory(proof,&output["pronunciation"],"くきゃく","ja",&inventory,8,&timeline,&memory,Some(&resources),&|_|Ok(()))?;
    let mut tampered=proof.clone();tampered["observedEvidence"]=json!(["0".repeat(64)]);
    assert!(verify_with_memory(&tampered,&output["pronunciation"],"くきゃく","ja",&inventory,8,&timeline,&memory,Some(&resources),&|_|Ok(())).is_err());
    let mut unknown=request.clone();unknown["transcript"]=json!("くか");assert!(choose_with_resources(&unknown,Some(&resources),&|_|Ok(())).is_err());
    let mut wrong=request.clone();wrong["language"]=json!("en");assert!(choose_with_resources(&wrong,Some(&resources),&|_|Ok(())).is_err());
    let mut smaller=request.clone();smaller["capacity"]=json!(4);assert!(choose_with_resources(&smaller,Some(&resources),&|_|Ok(())).is_err());
    // Actual graph candidates, when complete, still take precedence over
    // observed fragment extrapolation. Its score is not forged by memory.
    let mut learned=request.clone();learned["decoded"]["values"]=json!([candidate("ja",vec![unit(1,0,4)],-5.)]);
    assert!(choose(&learned,&|_|Ok(()))?["proof"]["method"].is_null());
    Ok(())
 }
 #[test]fn conflicting_observed_fragment_never_manufactures_pronunciation()->Result<()>{
    let inventory=json!([{"id":1,"language":"ja"},{"id":2,"language":"ja"}]);
    let observed=[1,2].into_iter().map(|phone|{
        let raw=serde_json::to_string(&json!({"component":"phonology","captured_context":{"transcript":"か"},"value":{"language":"ja","units":[unit(phone,0,1)]}})).unwrap();
        (format!("{:x}",Sha256::digest(raw.as_bytes())),json!(raw))
    }).collect::<serde_json::Map<String,Value>>();
    assert!(observed_memory(&Value::Object(observed.clone()),&inventory,4,&|_|Ok(()))?.is_null());
    let forged=Value::Object(serde_json::Map::from_iter([("0".repeat(64),observed.into_iter().next().unwrap().1)]));
    assert!(observed_memory(&forged,&inventory,4,&|_|Ok(())).is_err());Ok(())
 }
 #[test]fn witnessed_local_context_disambiguates_unseen_japanese_composition_but_conflict_abstains()->Result<()>{
    // Phone IDs are deliberately synthetic alignment fixtures, not a
    // claimed native Japanese voice corpus or acoustic qualification.
    let inventory=json!((1..=5).map(|id|json!({"id":id,"language":"ja"})).collect::<Vec<_>>());
    let mut observations=serde_json::Map::new();
    let mut record=|literal:&str,ids:&[u64]|->Result<()>{
        let raw=serde_json::to_string(&json!({"component":"phonology","captured_context":{"transcript":literal},"value":{"language":"ja","units":ids.iter().enumerate().map(|(i,id)|unit(*id,i,i+1)).collect::<Vec<_>>()}}))?;
        observations.insert(format!("{:x}",Sha256::digest(raw.as_bytes())),json!(raw));Ok(())
    };
    record("学生",&[1,2])?;record("生花",&[3,4])?;record("新",&[5])?;
    let memory=observed_memory(&json!(observations),&inventory,8,&|_|Ok(()))?;
    let cancel=std::sync::atomic::AtomicBool::new(false);let resources=CompositionResources{memory:16<<20,work:1_000_000,cancel:&cancel,peak:std::cell::Cell::new(0)};
    let request=|literal:&str|json!({"policy":POLICY,"decoded":{"complete":true,"values":[]},"transcript":literal,"language":"ja","capacity":8,"inventory":inventory,"observedMemory":memory});
    for (literal,expected) in [("新学生",vec![5,1,2]),("新生花",vec![5,3,4])]{
        let result=choose_with_resources(&request(literal),Some(&resources),&|_|Ok(()))?;
        let timeline=expected.iter().map(|id|json!({"phone":id})).collect::<Vec<_>>();
        verify_with_memory(&result["proof"],&result["pronunciation"],literal,"ja",&inventory,8,&timeline,&memory,Some(&resources),&|_|Ok(()))?;
    }
    assert!(choose_with_resources(&request("新生"),Some(&resources),&|_|Ok(())).is_err());
    assert!(choose_with_resources(&request("学生花"),Some(&resources),&|_|Ok(())).is_err());
    Ok(())
 }
 #[test]fn ordinary_signed_controller_retains_single_actual_decoder_and_legacy_choice()->Result<()>{
    let source:Value=serde_json::from_str(include_str!("bootstrap_voice.json"))?;
    let mut program=source["window"].clone();bind(&mut program,&json!([{"id":1,"language":"en"}]),8)?;
    let rows=program["body"]["value"]["bindings"].as_array().unwrap();
    let names=rows.iter().map(|r|r["name"].as_str().unwrap()).collect::<Vec<_>>();
    assert!(names.windows(3).any(|v|v==["phonologyDecoded","pronunciationSelection","pronunciation"]));
    let new=rows.iter().find(|r|r["name"]=="pronunciationSelection").unwrap();
    assert_eq!(new["value"]["then"]["op"],"voice.select-acquired-pronunciation");
    let old=rows.iter().find(|r|r["name"]=="pronunciation").unwrap();
    assert_eq!(old.pointer("/value/else/else/value/name"),Some(&json!("choose")));
    assert_eq!(old.pointer("/value/else/else/value/args/0/name"),Some(&json!("phonologyDecoded")));
    Ok(())
 }
}
