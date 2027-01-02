//! One signed Writing operation per ordered section. This path is used by
//! ordinary Studio and by private observation. It never consumes an answer
//! key, semantic judgement or observation. It cannot write a document.
use super::*;
use sha2::{Digest as _,Sha256};
use unicode_normalization::{char::is_combining_mark,UnicodeNormalization};
#[path="native_writing_methodology.rs"]mod methodology;
#[path="native_writing_procedure_execution.rs"]mod procedure_execution;
#[path="native_writing_methodology_semantic.rs"]mod methodology_semantic;
#[path="native_writing_revision.rs"]mod revision;
#[path="native_writing_agenda.rs"]mod agenda;
#[path="native_writing_future_outline.rs"]mod future_outline;
#[path="native_writing_temporal_frontier.rs"]mod temporal_frontier;
#[path="native_writing_causal_retake.rs"]mod causal_retake;
#[path="native_writing_state_frontier.rs"]mod state_frontier;
#[path="native_personal_literary_relations.rs"]mod personal_literary_relations;

fn text<'a>(q:&'a Value,key:&str)->Result<&'a str>{
    operative::field(q,key).and_then(|s|if s.trim().is_empty(){Err("E_TYPE: nonempty writing instruction".into())}else{Ok(s)})
}
fn excerpt(s:&str,n:usize,opening:bool)->&str{
    if n>=s.len(){return s}
    if opening{
        let mut k=n;
        while k>0&&!s.is_char_boundary(k){k-=1;}
        &s[..k]
    }else{
        let mut k=s.len()-n;
        while k<s.len()&&!s.is_char_boundary(k){k+=1;}
        &s[k..]
    }
}
// Keep exact byte-anchored prefixes/suffixes, including outer whitespace.
// A candidate window needs at least one complete non-whitespace scalar;
// enlarge only to that boundary, never cut Unicode or move the anchor.
#[path="native_writing_frontier_selection.rs"]mod frontier_selection;
fn continuity_excerpt(s:&str,n:usize,opening:bool)->&str{
    if n>=s.len(){return s}
    let trimmed=if opening{s.trim_start()}else{s.trim_end()};
    let visible=if opening{trimmed.chars().next()}else{trimmed.chars().next_back()};
    let minimum=s.len()-trimmed.len()+visible.map_or(0,char::len_utf8);
    excerpt(s,n.max(minimum),opening)
}

// A query-relevant contiguous literal (not a generated summary). The
// retrieval ranking uses actual observed token frequencies; byte boundaries
// remain independently checkable against the retained original section.
fn lexical_terms(text:&str,mut visit:impl FnMut(usize,usize,String)){
    // Exact adjacent scalar pairs for scripts in which whitespace is
    // not a reliable word boundary. This is a retrieval heuristic, not
    // language identification or a transliteration.
    let unsegmented=|ch:char|matches!(ch as u32,
        0x3040..=0x30ff|0x3400..=0x9fff|0x20000..=0x3134f|
        0x1100..=0x11ff|0x3130..=0x318f|0xa960..=0xa97f|0xac00..=0xd7ff|
        0x0e00..=0x0eff|0x1780..=0x17ff|0x19e0..=0x19ff|0x1000..=0x109f|0xaa60..=0xaa7f|0xa9e0..=0xa9ff);
    let normalized=|word:&str|word.to_lowercase().nfc().collect::<String>();
    let mut start=None;
    for (offset,ch) in text.char_indices().chain(std::iter::once((text.len(),' '))){
        if ch.is_alphanumeric()||is_combining_mark(ch){start.get_or_insert(offset);}
        else if let Some(from)=start.take(){
            let word=&text[from..offset];
            if word.chars().any(unsegmented){
                let mut chars=word.char_indices().peekable();
                while let Some((a,_))=chars.next(){
                    if let Some(&(b,ch))=chars.peek(){let z=b+ch.len_utf8();visit(from+a,from+z,normalized(&word[a..z]));}
                    else if a==0{visit(from,offset,normalized(word));}
                }
            }else{visit(from,offset,normalized(word));}
        }
    }
}
fn relevant_excerpt<'a>(source:&'a str,query:&str,keep:usize,b:&mut Budget<'_>)->Result<(usize,&'a str)>{
    use std::collections::{BTreeMap,BTreeSet};
    if keep>=source.len(){return Ok((0,source))}
    b.charge((source.len() as u64+query.len() as u64).saturating_mul(4),0)?;
    let scratch=(source.len() as u64).saturating_mul(48).saturating_add((query.len()as u64).saturating_mul(96));
    if scratch>b.limits.memory_bytes{let tail=continuity_excerpt(source,keep,false);return Ok((source.len()-tail.len(),tail));}
    let mut terms=BTreeSet::new();lexical_terms(query,|_,_,key|{terms.insert(key);});
    let mut hits=Vec::new();let mut frequencies=BTreeMap::new();
    lexical_terms(source,|from,end,key|{
        if terms.contains(&key){*frequencies.entry(key.clone()).or_insert(0usize)+=1;hits.push((from,end,key));}
    });
    let mut best=None;let mut left=0;let mut score=0.0;let mut counts=BTreeMap::<&str,usize>::new();
    for right in 0..hits.len(){
        b.charge(4,0)?;
        let (_,end,key)=&hits[right];let count=counts.entry(key).or_default();
        if *count==0{score+=1.0/(frequencies[key] as f64).sqrt();}*count+=1;
        while left<=right&&end-hits[left].0>keep{
            let key=hits[left].2.as_str();let count=counts.get_mut(key).unwrap();*count-=1;
            if *count==0{score-=1.0/(frequencies[key] as f64).sqrt();}left+=1;
        }
        if left<=right&&best.is_none_or(|(weight,_,_)|score>weight){best=Some((score,hits[left].0,*end));}
    }
    if let Some((_,a,z))=best{
        let spare=keep-(z-a);let mut from=a.saturating_sub(spare/2);
        while !source.is_char_boundary(from){from+=1;}
        let mut end=source.len().min(from+keep);
        while !source.is_char_boundary(end){end-=1;}
        return Ok((from,&source[from..end]));
    }
    let tail=continuity_excerpt(source,keep,false);Ok((source.len()-tail.len(),tail))
}

/// Keep the independently bound acquired local region in the actual
/// captured context. Contraction centers on that region, never silently
/// switches back to a lexical hit elsewhere in the source.
fn focused_excerpt(source:&str,focus:(usize,usize),keep:usize)->(usize,&str){
    if keep>=source.len(){return (0,source)}
    let (a,z)=focus;
    let mut from=if z-a<=keep{a.saturating_sub((keep-(z-a))/2)}else{a+(z-a-keep)/2};
    from=from.min(source.len().saturating_sub(keep));
    while from<a&&!source.is_char_boundary(from){from+=1;}
    while from>=a&&!source.is_char_boundary(from){from-=1;}
    let mut end=source.len().min(from+keep);
    while end>from&&!source.is_char_boundary(end){end-=1;}
    // A very small contraction may be unable to admit even the selected
    // Unicode scalar. The outer optional recall path can then abstain.
    (from,&source[from..end])
}

fn earlier_context(brief:&str,memory:&[(u64,&str,&str)],keep:usize,query:Option<&str>,focus:&std::collections::BTreeMap<u64,(usize,usize)>,b:&mut Budget<'_>)->Result<(String,Vec<Value>)>{
    if memory.is_empty(){return Ok((brief.to_owned(),Vec::new()))}
    let mut prefix=format!("{brief}\nEarlier passages:");
    let mut observed=Vec::new();
    for (ordinal,source,digest) in memory{
        b.charge(source.len() as u64,0)?;
        let (offset,passage)=if let Some(&state)=focus.get(ordinal){focused_excerpt(source,state,keep)}
        else if let Some(query)=query{relevant_excerpt(source,query,keep,b)?}else{
            let suffix=continuity_excerpt(source,keep,false);(source.len()-suffix.len(),suffix)
        };
        if passage.trim().is_empty()||focus.get(ordinal).is_some_and(|&(a,z)|offset>=z||offset+passage.len()<=a){
            return Err("E_CAPACITY: no room for all chosen Writing passages".into())
        }
        prefix.push_str(&format!("\nSection {ordinal}:\n{passage}"));
        let mut receipt=json!({"section":ordinal,"sourceSha256":digest,"bytes":passage.len(),
            "excerptSha256":format!("{:x}",Sha256::digest(passage.as_bytes()))});
        if query.is_some(){receipt["startByte"]=json!(offset);}
        observed.push(receipt);
    }
    Ok((prefix,observed))
}

// Observed current-document literals, not retrieved world knowledge. The
// previous and opening passages keep their existing separate responsibilities.
fn ordered_memory<'a>(q:&'a Value,b:&mut Budget<'_>)->Result<Vec<(u64,&'a str,&'a str)>>{
    let Some(rows)=q.get("earlierContinuity") else {return Ok(Vec::new())};
    let rows=rows.as_array().ok_or("E_TYPE: earlier Writing passages")?;
    let section=q["sectionOrdinal"].as_u64().ok_or("E_TYPE: current Writing section ordinal")?;
    if rows.is_empty() || section<4 {return Err("E_TYPE: earlier continuity requires a distinct middle passage".into())}
    let mut last=1;
    let mut ordered=Vec::new();
    for row in rows{
        let focused=row.get("focus").is_some();
        let fields=row.as_object().ok_or("E_TYPE: earlier Writing passage fields")?;
        if fields.len()!=(if focused{4}else{3})||fields.keys().any(|key|!matches!(key.as_str(),"section"|"text"|"sha256"|"focus")){
            return Err("E_TYPE: earlier Writing passage fields".into())
        }
        if focused&&(!matches!(q["acquiredSpanContinuity"].as_str(),Some("acquired-context-span/2"|"acquired-context-span/3"))||q["retrievalContinuity"]!=true){
            return Err("E_PERMISSION: acquired Writer focus requires actual retrieval context".into())
        }
        let ordinal=row["section"].as_u64().ok_or("E_TYPE: earlier Writing ordinal")?;
        let source=text(row,"text")?;
        let digest=text(row,"sha256")?;
        b.charge(source.len() as u64,0)?;
        if ordinal<=last||ordinal>=section-1||format!("{:x}",Sha256::digest(source.as_bytes()))!=digest{
            return Err("E_PERMISSION: unordered, duplicate or unbound Writing passage".into())
        }
        if let Some(f)=row.get("focus"){
            let fields=f.as_object().ok_or("E_TYPE: acquired Writer span")?;
            if fields.len()!=3||fields.keys().any(|k|!matches!(k.as_str(),"startByte"|"endByte"|"sha256")){return Err("E_TYPE: acquired Writer span fields".into())}
            let start=usize::try_from(f["startByte"].as_u64().ok_or("E_TYPE: acquired Writing start")?)?;
            let end=usize::try_from(f["endByte"].as_u64().ok_or("E_TYPE: acquired Writing end")?)?;
            if start>=end||end>source.len()||!source.is_char_boundary(start)||!source.is_char_boundary(end)||
                f["sha256"]!=sha_text(&source[start..end])||source[start..end].trim().is_empty(){
                return Err("E_INTEGRITY: acquired Writer focus is not an exact source region".into())
            }
            b.charge((end-start)as u64,0)?;
        }
        last=ordinal;
        ordered.push((ordinal,source,digest));
    }
    Ok(ordered)
}
/// A private exact retained manuscript source may be much larger than the
/// signed decoder's input aperture. Reopen the same-process read-only FD,
/// verify the complete section (not the containing file) and the supplied
/// literal range with fixed-size reads. Never supply a path or treat a
/// range as a complete narrative observation.
#[cfg(unix)]
fn verify_range_fd(row:&Value,b:&mut Budget<'_>)->Result<()>{
    use std::io::{Read,Seek,SeekFrom};
    let fd=row["sourceFd"].as_i64().filter(|v|*v>=3&&*v<=i64::from(i32::MAX)).ok_or("E_AUTHORITY: exact same-process Writer source descriptor")?;
    let mut file=std::fs::File::open(format!("/proc/self/fd/{fd}"))?;
    let before=file.metadata()?;
    let offset=row["sourceFileOffset"].as_u64().ok_or("E_SCOPE: exact retained section offset")?;
    let size=row["sourceBytes"].as_u64().filter(|&v|v>0).ok_or("E_SCOPE: exact retained section extent")?;
    let start=row["sourceRange"]["startByte"].as_u64().ok_or("E_SCOPE: exact retained range start")?;
    let end=row["sourceRange"]["endByte"].as_u64().ok_or("E_SCOPE: exact retained range end")?;
    let literal=text(row,"text")?;
    if !before.is_file()||offset.checked_add(size).is_none_or(|n|n>before.len())||start>=end||end>size||
        end-start!=literal.len()as u64||!pin(&row["sha256"])||row["sourceRange"]["sha256"]!=sha_text(literal){
        return Err("E_INTEGRITY: exact retained manuscript source descriptor or literal range".into());
    }
    file.seek(SeekFrom::Start(offset))?;
    let mut full=Sha256::new();let mut range=Sha256::new();let mut at=0u64;let mut block=[0u8;65536];
    while at<size{
        b.check()?;let n=(size-at).min(block.len()as u64)as usize;
        b.charge(n as u64*8,n as u64)?;file.read_exact(&mut block[..n])?;
        full.update(&block[..n]);
        let high=at+n as u64;
        if start<high&&end>at{
            let a=start.max(at)-at;let z=end.min(high)-at;
            range.update(&block[a as usize..z as usize]);
        }
        at=high;
    }
    let after=file.metadata()?;
    use std::os::unix::fs::MetadataExt;
    if before.dev()!=after.dev()||before.ino()!=after.ino()||before.len()!=after.len()||
        before.mtime()!=after.mtime()||before.mtime_nsec()!=after.mtime_nsec()||
        before.ctime()!=after.ctime()||before.ctime_nsec()!=after.ctime_nsec()||
        format!("{:x}",full.finalize())!=text(row,"sha256")?||format!("{:x}",range.finalize())!=text(&row["sourceRange"],"sha256")?{
        return Err("E_INTEGRITY: exact retained section or requested range changed".into());
    }
    Ok(())
}
#[cfg(not(unix))]
fn verify_range_fd(_: &Value,_:&mut Budget<'_>)->Result<()>{Err("E_CAPABILITY: retained Writer descriptor transport is unavailable on this host".into())}

struct EarlierRange<'a>{section:u64,source:&'a str,digest:&'a str,start:u64,end:u64,extent:u64,range_sha:&'a str}
fn ordered_ranges<'a>(q:&'a Value,b:&mut Budget<'_>)->Result<Vec<EarlierRange<'a>>>{
    let Some(rows)=q.get("earlierSourceRanges")else{return Ok(Vec::new())};
    if q["acquiredSpanContinuity"]!="acquired-context-span/3"||q["retrievalContinuity"]!=true||
        !matches!(q["mode"].as_str(),Some("continue"|"revise-context")){
        return Err("E_PERMISSION: exact retained manuscript range continuation policy required".into());
    }
    let rows=rows.as_array().filter(|r|!r.is_empty()).ok_or("E_TYPE: exact retained manuscript ranges")?;
    let section=q["sectionOrdinal"].as_u64().filter(|n|*n>=4).ok_or("E_SCOPE: actual current Writer section ordinal")?;
    let mut ordered=Vec::new();let mut last=1;
    for row in rows{
        let fields=row.as_object().ok_or("E_TYPE: retained Writer source range fields")?;
        if fields.len()!=7||fields.keys().any(|k|!matches!(k.as_str(),"section"|"sha256"|"text"|"sourceBytes"|"sourceFileOffset"|"sourceRange"|"sourceFd"))||
            row["sourceRange"].as_object().is_none_or(|o|o.len()!=3||o.keys().any(|k|!matches!(k.as_str(),"startByte"|"endByte"|"sha256"))){
            return Err("E_TYPE: exact retained Writer source range fields".into());
        }
        let ordinal=row["section"].as_u64().filter(|n|*n>last&&*n<section-1).ok_or("E_SCOPE: ordered exact earlier manuscript range")?;
        let source=text(row,"text")?;if source.trim().is_empty(){return Err("E_TYPE: visible retained manuscript range".into());}
        verify_range_fd(row,b)?;
        ordered.push(EarlierRange{section:ordinal,source,digest:text(row,"sha256")?,
            start:row["sourceRange"]["startByte"].as_u64().unwrap(),end:row["sourceRange"]["endByte"].as_u64().unwrap(),
            extent:row["sourceBytes"].as_u64().unwrap(),range_sha:text(&row["sourceRange"],"sha256")?});
        last=ordinal;
    }
    Ok(ordered)
}
fn global_range_receipts(receipts:&mut [Value],ranges:&[EarlierRange<'_>])->Result<()>{
    for row in receipts{
        let ordinal=row["section"].as_u64().ok_or("E_SCOPE: exact Writer range receipt ordinal")?;
        if let Some(range)=ranges.iter().find(|r|r.section==ordinal){
            let local=row["startByte"].as_u64().ok_or("E_SCOPE: actual retained range selection")?;
            let n=row["bytes"].as_u64().ok_or("E_SCOPE: actual retained range byte count")?;
            if local.checked_add(n).is_none_or(|z|z>range.end-range.start){return Err("E_INTEGRITY: retained range exceeded".into())}
            row["startByte"]=json!(range.start+local);
            row["sourceRange"]=json!({"startByte":range.start,"endByte":range.end,"sha256":range.range_sha});
            row["sourceBytes"]=json!(range.extent);row["completeSourceStreamVerified"]=json!(true);
        }
    }
    Ok(())
}

// Manuscript facts come from the already executed acquired parser, never
// from desired Knowledge or a lexical guess. Preserve only identical claims
// across a complete frontier, with source spans independently rechecked.
fn sha_text(text:&str)->String{format!("{:x}",Sha256::digest(text.as_bytes()))}
fn pin(value:&Value)->bool{value.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|v|v.is_ascii_hexdigit()))}
fn literal_span<'a>(literal:&'a str,boundaries:&[usize],a:usize,z:usize)->Result<&'a str>{
    if a>=z||z>=boundaries.len(){return Err("E_SCOPE: narrative observation span".into());}
    Ok(&literal[boundaries[a]..boundaries[z]])
}
fn compact_narrative_observation(literal:&str,readback:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    use std::collections::BTreeMap;
    if readback["observerExecuted"]!=true||readback["literalSha256"]!=sha_text(literal)||!pin(&readback["parserProgramDigest"]){return Ok(None);}
    if let Some(windows)=readback["windowObservations"].as_array(){
        // Carry only exact, locally agreed claims from the acquired parser,
        // never transform multiple windows into alternative whole readings.
        // A claim touching a forced boundary lacks its full context.
        let mut bounds=literal.char_indices().map(|(i,_)|i).collect::<Vec<_>>();bounds.push(literal.len());
        let mut cursor=0usize;let mut claims=Vec::new();let mut alternatives=0usize;let mut forced_edges=std::collections::BTreeMap::new();let mut previous_start=0usize;
        for window in windows{
            b.charge(1,0)?;
            let start=usize::try_from(window["globalScalarStart"].as_u64().ok_or("E_SCOPE: narrative window start")?)?;
            let end=usize::try_from(window["globalScalarEnd"].as_u64().ok_or("E_SCOPE: narrative window end")?)?;
            if start!=cursor||end<=start||end>=bounds.len()||window["globalByteStart"]!=bounds[start]||window["globalByteEnd"]!=bounds[end]{
                return Err("E_INTEGRITY: narrative windows do not cover the exact literal".into());
            }
            if start>0&&window["leftBoundaryCandidate"]==false{forced_edges.insert(start,(previous_start,end));}
            previous_start=start;cursor=end;
            let observation=&window["observation"];
            if observation["parserProgramDigest"]!=readback["parserProgramDigest"]||observation.get("windowObservations").is_some(){
                return Err("E_INTEGRITY: narrative window acquired parser identity".into());
            }
            let part=&literal[bounds[start]..bounds[end]];
            if let Some(local)=compact_narrative_observation(part,observation,b)?{
                alternatives=alternatives.checked_add(local["alternatives"].as_u64().unwrap_or(0)as usize).ok_or("E_LIMIT: local narrative alternatives")?;
                for claim in local["claims"].as_array().into_iter().flatten(){
                    let a=usize::try_from(claim["span"][0].as_u64().ok_or("E_SCOPE: local narrative claim start")?)?;
                    let z=usize::try_from(claim["span"][1].as_u64().ok_or("E_SCOPE: local narrative claim end")?)?;
                    if (a==0&&start>0&&window["leftBoundaryCandidate"]!=true)||(z==end-start&&end<bounds.len()-1&&window["rightBoundaryCandidate"]!=true){continue;}
                    let mut global=claim.clone();global["span"]=json!([start+a,start+z]);claims.push(global);
                }
            }
        }
        if cursor!=bounds.len()-1{return Err("E_INCOMPLETE: narrative literal window coverage".into());}
        let mut bridge_count=0usize;
        if readback["bridgeObservationPolicy"]=="forced-primary-source-bridges/1"{
            let mut owned=std::collections::BTreeSet::new();
            let bridges=readback["bridgeObservations"].as_array().ok_or("E_TYPE: acquired narrative bridges")?;
            for bridge in bridges{
                b.charge(1,0)?;
                let scalar=|key:&str|->Result<usize>{Ok(usize::try_from(bridge[key].as_u64().ok_or("E_SCOPE: narrative bridge coordinate")?)?)};
                let a=scalar("globalScalarStart")?;let z=scalar("globalScalarEnd")?;let edge=scalar("crossesScalarBoundary")?;
                let Some(&(lo,hi))=forced_edges.get(&edge)else{return Err("E_SCOPE: bridge is not on an actual forced primary edge".into())};
                if !(lo<=a&&a<edge&&edge<z&&z<=hi&&z<bounds.len())||!owned.insert(edge)||
                    bridge["globalByteStart"]!=bounds[a]||bridge["globalByteEnd"]!=bounds[z]||bridge["crossesByteBoundary"]!=bounds[edge]{
                    return Err("E_INTEGRITY: narrative bridge original span or owner changed".into())
                }
                let observation=&bridge["observation"];
                if observation["parserProgramDigest"]!=readback["parserProgramDigest"]||observation.get("windowObservations").is_some(){
                    return Err("E_INTEGRITY: narrative bridge parser identity".into());
                }
                let literal_part=&literal[bounds[a]..bounds[z]];
                if let Some(local)=compact_narrative_observation(literal_part,observation,b)?{
                    for claim in local["claims"].as_array().into_iter().flatten(){
                        let start=a+usize::try_from(claim["span"][0].as_u64().ok_or("E_SCOPE: bridge claim start")?)?;
                        let end=a+usize::try_from(claim["span"][1].as_u64().ok_or("E_SCOPE: bridge claim end")?)?;
                        // Only literal cross-edge claims, with entire parsed
                        // clause context at both ends. No second observation
                        // count for primary material or invented continuity.
                        if !(start<edge&&edge<end)||(start==a&&a>0)||(end==z&&z<bounds.len()-1){continue}
                        let mut global=claim.clone();global["span"]=json!([start,end]);
                        if !claims.contains(&global){claims.push(global);bridge_count+=1;}
                    }
                }
            }
        }
        if claims.is_empty(){return Ok(None)}
        let mut result=json!({"schema":"asterion.writing-narrative-observation/1","literalSha256":sha_text(literal),
            "parserProgramDigest":readback["parserProgramDigest"],"alternatives":alternatives,"claims":claims,
            "windowLocalObservation":true,"crossWindowSemanticContinuityUnverified":true,"independentAcceptance":false,"canonicalWrite":false});
        if readback["bridgeObservationPolicy"]=="forced-primary-source-bridges/1"{result["crossEdgeClaimsFromSameOriginal"]=json!(bridge_count);}
        return Ok(Some(result))
    }
    if readback["boundedSearch"]["truncated"]!=false{return Ok(None)}
    let Some(readings)=readback["readings"].as_array().filter(|v|!v.is_empty())else{return Ok(None)};
    let mut bounds=literal.char_indices().map(|(i,_)|i).collect::<Vec<_>>();bounds.push(literal.len());
    let mut agreed:Option<BTreeMap<String,Value>>=None;
    for reading in readings{
        let check=&reading["check"];
        if check["completeLiteralCoverage"]!=true{return Ok(None);}
        let Some(claims)=check["claims"].as_array()else{return Ok(None)};
        let mut observed=BTreeMap::new();
        for claim in claims{
            b.charge(1,0)?;let trace=&claim["literal"];let span=&trace["span"];
            let start=usize::try_from(span["start"].as_u64().ok_or("E_SCOPE: narrative claim start")?)?;
            let end=usize::try_from(span["end"].as_u64().ok_or("E_SCOPE: narrative claim end")?)?;
            let actual=literal_span(literal,&bounds,start,end)?;
            if span["text"]!=actual{return Err("E_INTEGRITY: acquired semantic claim differs from actual literal".into());}
            let kind=trace["commitment"].as_str().ok_or("E_TYPE: actual narrative commitment")?;
            if !matches!(kind,"asserted"|"quoted"|"hypothetical")||
                (kind=="quoted"&&!trace["speaker"].as_str().is_some_and(|s|!s.is_empty()))||
                (kind!="quoted"&&!trace["speaker"].is_null()){
                return Err("E_SCOPE: narrative commitment or speaker changed".into());}
            let record=json!({"atom":claim["claim"],"commitment":kind,"speaker":trace["speaker"],
                "span":[start,end],"spanSha256":sha_text(actual)});
            let key=operative::digest_metered("writing-narrative-claim/1",&record,&mut |n|b.charge(n,0))?;
            observed.insert(key,record);
        }
        if let Some(prior)=agreed.as_mut(){prior.retain(|key,value|observed.get(key)==Some(value));}
        else{agreed=Some(observed);}
    }
    let claims=agreed.unwrap_or_default().into_values().collect::<Vec<_>>();
    if claims.is_empty(){return Ok(None);}
    Ok(Some(json!({"schema":"asterion.writing-narrative-observation/1","literalSha256":sha_text(literal),
        "parserProgramDigest":readback["parserProgramDigest"],"alternatives":readings.len(),"claims":claims,
        "independentAcceptance":false,"canonicalWrite":false})))
}

/// Attach only the compact observation produced by this exact completed
/// parser invocation. The ordinary literary distribution wire stays byte
/// compatible when no explicit document claim request was made.
fn retain_document_literal_observation(result:&mut Value,compact:Option<Value>,retain:bool)->Result<()>{
    if !retain{return Ok(())}
    if result["schema"]!="asterion.personal-literary-observation/1"||
        result["independentAcceptance"]!=false||result["canonicalWrite"]!=false{
        return Err("E_SCOPE: read-only document observation".into());
    }
    if let Some(value)=compact.as_ref(){
        if result["state"]!="observed"||value["schema"]!="asterion.writing-narrative-observation/1"||
            value["literalSha256"]!=result["literalSha256"]||value["parserProgramDigest"]!=result["parserProgramDigest"]||
            value["independentAcceptance"]!=false||value["canonicalWrite"]!=false||
            value["claims"].as_array().is_none_or(|rows|rows.is_empty()||Some(rows.len()as u64)!=result["claimCount"].as_u64()){
            return Err("E_INTEGRITY: compact document claim did not match acquired observation".into());
        }
    }else if result["state"]!="unresolved"||result["claimCount"].as_u64()!=Some(0){
        return Err("E_INCOMPLETE: unresolved document observation count".into());
    }
    result["literalObservation"]=compact.unwrap_or(Value::Null);
    result["literalObservationPolicy"]=json!("source-bound-acquired-consensus/1");
    Ok(())
}

/// Rebind carried observations to exact previous, opening or retrieved
/// section text. This is manuscript-local context, not a canonical fact
/// store, and a retained readback is not a new independent observation.
fn narrative_carriage(q:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    use std::collections::BTreeMap;
    let state_policy=state_frontier::supports(&q["characterStatePolicy"]);
    if q.get("characterStateHistory").is_some()&&!state_policy{return Err("E_PERMISSION: state history policy required".into())}
    let rows=match q.get("manuscriptSemantic"){
        Some(rows)=>rows.as_array().ok_or("E_TYPE: earlier semantic observations")?.as_slice(),
        None if state_policy&&q.get("characterStateHistory").is_some()=>&[],
        None=>return Ok(None),
    };
    if rows.is_empty()&&!state_policy{return Ok(None);}
    let ordinal=q["sectionOrdinal"].as_u64().filter(|n|*n>1).ok_or("E_TYPE: narrative section ordinal")?;
    if !matches!(q["mode"].as_str(),Some("continue"|"revise-context")){return Err("E_SCOPE: narrative carry is continuation-only".into());}
    let mut sources=BTreeMap::new();sources.insert(1,text(q,"opening")?);sources.insert(ordinal-1,text(q,"previous")?);
    for (number,source,_) in ordered_memory(q,b)?{sources.insert(number,source);}
    let mut last=0;let mut output=Vec::new();let mut anchor_bytes=0u64;
    for row in rows{
        let section=row["section"].as_u64().filter(|n|*n>last&&*n<ordinal).ok_or("E_SCOPE: ordered actual narrative source")?;last=section;
        let literal=sources.get(&section).ok_or("E_SCOPE: narrative source not in actual continuation")?;
        let observation=&row["observation"];
        if observation["schema"]!="asterion.writing-narrative-observation/1"||observation["literalSha256"]!=sha_text(literal)||
            !pin(&observation["parserProgramDigest"])||observation["canonicalWrite"]!=false||observation["independentAcceptance"]!=false{
            return Err("E_INTEGRITY: retained narrative observation is not bound to actual source".into());}
        let claims=observation["claims"].as_array().ok_or("E_TYPE: retained narrative claims")?;
        let mut bounds=literal.char_indices().map(|(i,_)|i).collect::<Vec<_>>();bounds.push(literal.len());
        let mut checked=Vec::new();
        for claim in claims{
            let span=claim["span"].as_array().filter(|a|a.len()==2).ok_or("E_TYPE: narrative claim span")?;
            let a=usize::try_from(span[0].as_u64().ok_or("E_SCOPE: narrative claim start")?)?;
            let z=usize::try_from(span[1].as_u64().ok_or("E_SCOPE: narrative claim end")?)?;
            let part=literal_span(literal,&bounds,a,z)?;
            b.charge(part.len()as u64+1,0)?;
            if claim["spanSha256"]!=sha_text(part){return Err("E_INTEGRITY: retained narrative claim source changed".into());}
            // Never transport quote/hypothesis as asserted world truth.
            let commitment=claim["commitment"].as_str().ok_or("E_TYPE: actual narrative commitment")?;
            if !matches!(commitment,"asserted"|"quoted"|"hypothetical")||
                (commitment=="quoted"&&!claim["speaker"].as_str().is_some_and(|s|!s.is_empty()))||
                (commitment!="quoted"&&!claim["speaker"].is_null()){
                return Err("E_SCOPE: narrative speaker scope changed".into());}
            let mut retained=json!({"atom":claim["atom"],"commitment":commitment,"speaker":claim["speaker"],"span":span,"spanSha256":claim["spanSha256"]});
            if state_frontier::anchored(&q["characterStatePolicy"],claim){
                // The optional literal state channel has a measured memory
                // admission; normal semantic claims remain even if this
                // anchor cannot fit, without asserting a missing state.
                if let Some(n)=anchor_bytes.checked_add(part.len()as u64).filter(|n|*n<=b.limits.memory_bytes/8){
                    anchor_bytes=n;retained["literalAnchor"]=json!(part);
                }
            }
            checked.push(retained);
        }
        if !checked.is_empty(){output.push(json!({"section":section,"literalSha256":observation["literalSha256"],
            "parserProgramDigest":observation["parserProgramDigest"],"claims":checked}));}
    }
    let state_sources=if state_policy{
        // Optional state custody must not consume the full producer grant.
        // On resource pressure preserve the ordinary retained sources.
        let work=b.limits.work;b.limits.work=b.work.saturating_add(work.saturating_sub(b.work)/12);
        let result=b.with_memory_cap(b.limits.memory_bytes/4,|b|state_frontier::history(q,ordinal,&sources,b));
        b.limits.work=work;
        match result{Ok(rows)=>rows,
            Err(error)if ["E_RESOURCE","E_BUDGET","E_LIMIT"].iter().any(|prefix|error.to_string().starts_with(prefix))=>{b.check()?;vec![]},
            Err(error)=>return Err(error)}
    }else{vec![]};
    if output.is_empty()&&state_sources.is_empty(){return Ok(None);}
    let mut carriage=json!({"schema":"asterion.writing-narrative-carriage/1","currentSection":ordinal,"sources":output,
        "epistemic":"source-bound-retained-producer-readback","independentAcceptance":false,"canonicalWrite":false});
    if q["manuscriptTrajectoryPolicy"]=="source-state-trajectories/1"{carriage["trajectoryPolicy"]=q["manuscriptTrajectoryPolicy"].clone();}
    if state_policy{carriage["characterStatePolicy"]=q["characterStatePolicy"].clone();carriage["characterStateSources"]=json!(state_sources);}
    Ok(Some(carriage))
}

impl NativeSession{
    // Keep the complete owner's brief, directions, and replacement target.
    // Only the explicitly identified continuity excerpts may contract.
    fn writing_capture(&self,q:&Value,state_reserve:Option<&str>,b:&mut Budget<'_>)->Result<(String,[usize;3],Vec<Value>)>{
        let brief=text(q,"brief")?;
        let mode=text(q,"mode")?;
        let bound=self.probe_input_slots("produce/document","tokens",b)?;
        let fit=|s:&str,b:&mut Budget<'_>|->Result<bool>{
            // Exactly the serialized captured_context read by owned_decode
            // for this signed sequence.decode graph (not textOnly).
            match self.probe_text("produce/document",&serde_json::to_string(s)?,bound,true,b){
                Ok(_)=>Ok(true),
                Err(e) if e.to_string().starts_with("E_BUDGET: actual native token sequence exceeds")=>Ok(false),
                Err(e)=>Err(e)
            }
        };
        let mut memory=ordered_memory(q,b)?;
        let ranges=ordered_ranges(q,b)?;
        for range in &ranges{memory.push((range.section,range.source,range.digest));}
        memory.sort_by_key(|row|row.0);
        if memory.windows(2).any(|w|w[0].0==w[1].0){return Err("E_SCOPE: duplicate full and ranged manuscript source".into());}
        let retrieval=q["retrievalContinuity"]==true;
        let mut focus=std::collections::BTreeMap::new();
        if matches!(q["acquiredSpanContinuity"].as_str(),Some("acquired-context-span/2"|"acquired-context-span/3")){
            for row in q["earlierContinuity"].as_array().into_iter().flatten(){
                if let Some(f)=row.get("focus"){
                    // ordered_memory already proven exact digest, boundaries
                    // and source ownership before these local offsets enter.
                    focus.insert(row["section"].as_u64().ok_or("E_SCOPE: acquired Writer span ordinal")?,
                        (usize::try_from(f["startByte"].as_u64().ok_or("E_SCOPE: acquired Writer span start")?)?,
                         usize::try_from(f["endByte"].as_u64().ok_or("E_SCOPE: acquired Writer span end")?)?));
                }
            }
        }
        for range in &ranges{focus.insert(range.section,(0,range.source.len()));}
        if !memory.is_empty()&&!matches!(mode,"continue"|"revise-context"){
            return Err("E_TYPE: only a continuation can use earlier passages".into())
        }
        if mode=="open"{
            if !fit(brief,b)?{return Err("E_CAPACITY: brief exceeds the signed Writing context".into())}
            return Ok((brief.to_owned(),[0,0,0],Vec::new()))
        }
        let direction=text(q,"direction")?;
        if mode=="revise"{
            let draft=text(q,"draft")?;
            let captured=format!("{brief}\nRevise: {direction}\nSection:\n{draft}");
            if !fit(&captured,b)?{return Err("E_CAPACITY: complete section and revision direction do not fit".into())}
            return Ok((captured,[0,0,0],Vec::new()))
        }
        if !matches!(mode,"continue"|"revise-context"){return Err("E_TYPE: unsupported Writing section action".into())}
        let opening=text(q,"opening")?;
        let previous=text(q,"previous")?;
        let revised=if mode=="revise-context"{Some((text(q,"change")?,text(q,"draft")?))}else{None};
        // Retrieval should recall entities and circumstances from the
        // previous plan/passage as well as today's direction. An outline's
        // direction can be generic even when its actual world state is not.
        let retrieval_query=retrieval.then(||format!("{brief}\n{direction}\n{previous}"));
        // Only continuity excerpts may shrink. The actual section being
        // revised, its directive and the owner's brief are never truncated.
        let base_keep=opening.len().max(previous.len()).max(revised.map_or(0,|(change,_)|change.len()));
        let mut keep=base_keep.max(memory.iter().map(|(_,source,_)|source.len()).max().unwrap_or(0));
        // Try all chosen passages intact before the existing contraction
        // schedule. This preserves an approved detail when the signed
        // tokenizer has space, even with multiple earlier passages.
        let mut try_all=memory.len()>1;
        let mut fallback=None;
        while keep!=0{
            let workload=[opening.len(),previous.len(),brief.len(),direction.len(),
                revised.map_or(0,|(change,_)|change.len()),revised.map_or(0,|(_,draft)|draft.len())]
                .into_iter().try_fold(0u64,|used,n|used.checked_add(n as u64).ok_or("E_LIMIT: Writing context"))?;
            b.charge(workload,0)?;
            let start=continuity_excerpt(opening,keep,true);
            let end=continuity_excerpt(previous,keep,false);
            let keep_each=if try_all{keep}else{keep.checked_div(memory.len()).unwrap_or(keep)};
            let (prefix,mut observed)=match earlier_context(brief,&memory,keep_each,retrieval_query.as_deref(),&focus,b){
                Ok(value)=>value,
                Err(error) if retrieval&&!focus.is_empty()&&!memory.is_empty()&&error.to_string().starts_with("E_CAPACITY:")=>{
                    memory.clear();keep=base_keep;try_all=false;continue;
                },
                Err(error) if fallback.is_some()&&error.to_string().starts_with("E_CAPACITY:")=>break,
                Err(error)=>return Err(error),
            };
            global_range_receipts(&mut observed,&ranges)?;
            let (capture,change_len)=if let Some((change,draft))=revised{
                let carry=continuity_excerpt(change,keep,false);
                (format!("{prefix}\nOpening:\n{start}\nPrevious:\n{end}\nRevised source section:\n{carry}\nRevise: {direction}\nSection:\n{draft}"),carry.len())
            }else if opening==previous&&start==end{
                (format!("{prefix}\nPrevious:\n{end}\nContinue: {direction}"),0)
            }else{(format!("{prefix}\nOpening:\n{start}\nLast:\n{end}\nContinue: {direction}"),0)};
            if fit(&capture,b)?{
                if let Some(reserve)=state_reserve{
                    if fit(&format!("{capture}{reserve}"),b)?{return Ok((capture,[start.len(),end.len(),change_len],observed))}
                    if fallback.is_none(){fallback=Some((capture,[start.len(),end.len(),change_len],observed));}
                }else{return Ok((capture,[start.len(),end.len(),change_len],observed))}
            }
            if try_all{try_all=false;}else{keep/=2;}
            // Automatically retrieved memory is opportunistic; unlike an
            // explicitly selected passage, it may be absent when the signed
            // context cannot hold it alongside required literal directives.
            if keep==0&&retrieval&&!memory.is_empty(){memory.clear();keep=base_keep;}
        }
        if let Some(fallback)=fallback{return Ok(fallback)}
        if revised.is_some(){return Err("E_CAPACITY: the complete section and its revised continuity do not fit".into());}
        Err("E_CAPACITY: no room for both continuity excerpts and the full new direction".into())
    }

    /// Re-invoke the same signed E07 production head only for actual
    /// definite authored constraint failures. Every accepted iteration
    /// strictly repairs the native trace without a verified regression.
    /// The finite failed-rule roster, not a demonstration iteration cap,
    /// terminates the search. Exact prior attempt receipts control replay.
    fn methodology_retake(&self,q:&Value,request:&Value,base_capture:&str,mut observed:Value,guidance:&Value,
        b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<(Value,String,Option<Value>,Option<Value>)>{
        let mut captured=sha_text(base_capture);
        let semantic=q["methodologyAdaptiveRevision"]=="native-verified/7";
        let frontier=semantic||q["methodologyAdaptiveRevision"]=="native-verified/6";
        let intent=frontier||matches!(q["methodologyAdaptiveRevision"].as_str(),Some("native-verified/3"|"native-verified/4"|"native-verified/5"));
        let strict=intent||q["methodologyAdaptiveRevision"]=="native-verified/2";
        if (!strict&&q["methodologyAdaptiveRevision"]!="native-verified/1")||guidance.is_null(){return Ok((observed,captured,None,None))}
        let receipt_schema=if semantic{"asterion.writing-methodology-revision/7"}else if frontier{"asterion.writing-methodology-revision/6"}else if intent{"asterion.writing-methodology-revision/3"}else if strict{"asterion.writing-methodology-revision/2"}else{"asterion.writing-methodology-revision/1"};
        let resource=|error:&str|["E_RESOURCE_EXHAUSTED:","E_BUDGET:","E_CAPACITY:","E_LIMIT:"].iter().any(|prefix|error.starts_with(*prefix));
        let replay=q.get("methodologyAdaptiveReplay");
        if let Some(replay)=replay{
            if replay["schema"]!=receipt_schema||replay["baseCaptureSha256"]!=captured||replay["attempts"].as_array().is_none(){
                return Err("E_INTEGRITY: exact retained methodology retake replay".into())
            }
        }
        let base_operation=operative::digest_metered("production-probe",&observed["result"],&mut|n|b.charge(n,0))?;
        let initial=observed["result"]["values"].as_array().and_then(|a|a.first()).ok_or("E_INCOMPLETE: initial Writing candidate")?;
        let base_literal=sha_text(text(&initial["value"],"text")?);
        if replay.is_some_and(|r|r["baseOperationDigest"]!=base_operation||r["baseLiteralSha256"]!=base_literal){
            return Err("E_INTEGRITY: methodology retake replay initial operation changed".into())
        }
        let mut attempts=Vec::new();let mut selected_evidence=None;
        let mut selection=Value::Null;
        if frontier{
            let old_work=b.limits.work;
            let replay_selection=replay.and_then(|r|r.get("initialFrontierSelection"));
            if replay_selection.is_some_and(|r|r["state"]=="resource-pending"){
                selection=replay_selection.unwrap().clone();
            }else{
                // Preserve the actual incumbent delivery and the existing
                // corrective decoder grant; native frontier comparison is
                // optional and performs no additional inference.
                b.limits.work=b.work.saturating_add(old_work.saturating_sub(b.work)/4);
                let attempt=b.with_memory_cap(b.limits.memory_bytes/2,|b|frontier_selection::choose(q,&observed["result"],guidance,b));
                b.limits.work=old_work;
                match attempt{
                    Ok((ordinal,evidence,receipt))=>{
                        if ordinal>0{
                            let values=observed["result"]["values"].as_array_mut().ok_or("E_INTEGRITY: actual Writing native frontier")?;
                            if ordinal>=values.len(){return Err("E_INTEGRITY: selected native Writing alternative".into())}
                            values.swap(0,ordinal);
                        }
                        selected_evidence=evidence;selection=receipt;
                    },
                    Err(error)if resource(&error.to_string())&&replay.is_none()=>{
                        b.check()?;selection=json!({"schema":"asterion.writing-native-frontier-selection/1","state":"resource-pending",
                            "selectedOrdinal":0,"independentAcceptance":false,"qualityAccepted":false});
                    },Err(error)=>return Err(error)
                }
            }
            if replay_selection.is_some_and(|r|r!=&selection){return Err("E_INTEGRITY: retained native frontier choice changed".into())}
        }
        let mut stop="no-definite-constraint-failure";
        let expected=replay.and_then(|r|r["attempts"].as_array());
        loop{
            b.check()?;
            if let Some(expected)=expected{
                if attempts.len()==expected.len(){stop=replay.unwrap()["stop"].as_str().ok_or("E_INTEGRITY: exact methodology replay stop")?;break}
            }
            if observed["result"]["complete"]!=true{stop="incomplete-result";break}
            let current=observed["result"]["values"].as_array().and_then(|a|a.first()).ok_or("E_INCOMPLETE: selected Writing candidate")?;
            let literal=text(&current["value"],"text")?;
            if selected_evidence.is_none(){
                match methodology::evaluate_candidate(q,literal,&current["semanticReadback"],guidance.clone(),b){
                    Ok(evidence)=>selected_evidence=Some(evidence),
                    Err(error)if resource(&error.to_string())&&replay.is_none()=>{stop="resource-pending";break},
                    Err(error)=>return Err(error)
                }
            }
            let evidence=selected_evidence.as_ref().unwrap();
            let feedback=match methodology::revision_feedback(q,literal,evidence,b){
                Ok(Some(feedback))=>feedback,Ok(None)=>{break},
                Err(error)if resource(&error.to_string())&&replay.is_none()=>{stop="resource-pending";break},Err(error)=>return Err(error)
            };
            // The complete owner capture and complete current literal are
            // indispensable. Never shorten the correction subject or invent
            // a summary to squeeze it into the acquired decoder.
            let feedback_wire=serde_json::to_string(&feedback)?;
            let capture_extent=base_capture.len().checked_add(literal.len()).and_then(|n|n.checked_add(feedback_wire.len())).and_then(|n|n.checked_add(512))
                .ok_or("E_LIMIT: actual corrective Writing context")?;
            if capture_extent as u64>b.limits.memory_bytes{
                if replay.is_some(){return Err("E_RESOURCE_EXHAUSTED: reproduce exact corrective context".into())}
                stop="actual-context-capacity-pending";break
            }
            let correction=format!("{base_capture}
Correct only actual failed authored Methodology constraints in the following draft. Preserve its narrative, scoped facts, voice and all already satisfied rules.
Actual measured failures:
{feedback_wire}
Complete draft to revise:
{literal}");
            let bound=match self.probe_input_slots("produce/document","tokens",b){
                Ok(bound)=>bound,Err(error)if resource(&error.to_string())&&replay.is_none()=>{stop="resource-pending";break},Err(error)=>return Err(error)
            };
            let serialized=serde_json::to_string(&correction)?;
            match self.probe_text("produce/document",&serialized,bound,true,b){
                Ok(_)=>{},
                Err(error)if resource(&error.to_string())&&replay.is_none()=>{stop="actual-context-capacity-pending";break},
                Err(error)=>return Err(error)
            }
            let correction_digest=sha_text(&correction);
            let mut revised_request=request.clone();revised_request["inputs"]["captured_context"]=json!(correction);
            let previous_extent=crate::native_program::value_bytes(&observed,b.limits.memory_bytes,0)?;
            let evidence_extent=crate::native_program::value_bytes(evidence,b.limits.memory_bytes,0)?;
            let (_,previous_output)=crate::native_program::canonical_extent(&observed["result"],b.limits.memory_bytes,0)?;
            let (_,evidence_output)=crate::native_program::canonical_extent(evidence,b.limits.memory_bytes,0)?;
            let (_,attempts_extent)=crate::native_program::canonical_extent(&json!(attempts),b.limits.memory_bytes,0)?;
            let (_,feedback_extent)=crate::native_program::canonical_extent(&feedback,b.limits.memory_bytes,0)?;
            let retained_output=previous_output.checked_add((literal.len()as u64).checked_mul(6).ok_or("E_LIMIT: literal receipt extent")?).and_then(|n|n.checked_add(evidence_output.checked_mul(2)?))
                .and_then(|n|n.checked_add(attempts_extent.checked_mul(2)?)).and_then(|n|n.checked_add(feedback_extent.checked_mul(2)?))
                .and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: retained Writing correction output")?;
            // Main section delivery still charges exact literal/semantic
            // digest work. Do not spend that known obligation on optional
            // retakes, even if a nested invocation runs out of budget.
            let retained_work=retained_output.checked_mul(16).and_then(|n|n.checked_add(64)).ok_or("E_LIMIT: retained Writing delivery work")?;
            let retained_memory=previous_extent.checked_mul(2).and_then(|n|n.checked_add(evidence_extent.checked_mul(2)?))
                .and_then(|n|n.checked_add(serialized.len()as u64*3)).ok_or("E_LIMIT: retained Writing correction memory")?;
            let old_output=b.limits.output_bytes;let old_work=b.limits.work;
            if old_output.saturating_sub(b.output_bytes)<=retained_output||b.limits.memory_bytes<=retained_memory||
                old_work.saturating_sub(b.work)<=retained_work{
                if replay.is_some(){return Err("E_RESOURCE_EXHAUSTED: reproduce retained methodology retake".into())}
                stop="resource-pending";break
            }
            let _retained=match self.reserve_external(retained_memory){
                Ok(held)=>held,Err(error)if resource(&error.to_string())&&replay.is_none()=>{stop="resource-pending";break},Err(error)=>return Err(error)
            };
            b.limits.output_bytes=old_output-retained_output;b.limits.work=old_work-retained_work;
            let computation=b.with_memory_cap(b.limits.memory_bytes-retained_memory,|b|{
                let alternate=self.invoke_metered(&revised_request,b,cancel.clone())?;
                if alternate["namespace"]!=self.source.namespace()||alternate["revision"]!=self.source.revision(){return Err("E_STALE: Writing changed during retake".into())}
                self.check_output_retention(&alternate["dependencies"],"local",cancel)?;
                let result=&alternate["result"];
                if !q["textSpecialistRoute"].is_null(){crate::native_session::text_specialists::writing_receipt(&q["textSpecialistRoute"],&result["textSpecialistRouting"])?;}
                let first=result["values"].as_array().and_then(|a|a.first()).ok_or("E_INCOMPLETE: no corrected Writing candidate")?;
                let alternate_literal=text(&first["value"],"text")?;
                let alternate_evidence=methodology::evaluate_candidate(q,alternate_literal,&first["semanticReadback"],guidance.clone(),b)?;
                let comparison=methodology::compare_revision_version(evidence,&alternate_evidence,strict,b)?;
                let old_observation=compact_narrative_observation(literal,&current["semanticReadback"],b)?;
                let new_observation=compact_narrative_observation(alternate_literal,&first["semanticReadback"],b)?;
                let preservation=methodology_semantic::preserve(q,literal,alternate_literal,old_observation.as_ref(),new_observation.as_ref(),evidence,&alternate_evidence,b)?;
                let candidate_digest=operative::digest_metered("production-probe",result,&mut|n|b.charge(n,0))?;
                let eligible=result["complete"]==true&&comparison["improved"]==true&&preservation["preserved"]==true;
                let receipt=json!({"priorLiteralSha256":sha_text(literal),"correctionCaptureSha256":correction_digest,"candidateLiteralSha256":sha_text(alternate_literal),
                    "candidateOperationDigest":candidate_digest,"comparison":comparison,"preservation":preservation,"selected":eligible});
                Ok((alternate,alternate_evidence,receipt))
            });
            b.limits.output_bytes=old_output;b.limits.work=old_work;
            let (alternate,alternate_evidence,mut receipt)=match computation{
                Ok(v)=>v,
                Err(error)if resource(&error.to_string())&&replay.is_none()=>{stop="resource-pending";break},
                Err(error)if error.to_string().starts_with("E_INCOMPLETE:")&&replay.is_none()=>{stop="incomplete-corrective-result";break},
                Err(error)=>return Err(error)
            };
            // The selected output must itself remain deliverable under the
            // actual remaining output grant. A larger candidate cannot
            // consume the prior result's retained delivery authority.
            if receipt["selected"]==true{
                let (_,next_result)=crate::native_program::canonical_extent(&alternate["result"],b.limits.memory_bytes,0)?;
                let (_,next_evidence)=crate::native_program::canonical_extent(&alternate_evidence,b.limits.memory_bytes,0)?;
                let next_extent=next_result.checked_add(next_evidence)
                    .and_then(|n|n.checked_add(attempts_extent+8192)).ok_or("E_LIMIT: corrected Writing output extent")?;
                if next_extent>old_output.saturating_sub(b.output_bytes)||next_extent.saturating_mul(16)>old_work.saturating_sub(b.work){
                    receipt["selected"]=json!(false);receipt["deliveryGrantInsufficient"]=json!(true);}

            }
            if expected.is_some_and(|rows|rows.get(attempts.len())!=Some(&receipt)){return Err("E_INTEGRITY: exact methodology retake outcome changed".into())}
            let accepted=receipt["selected"]==true;attempts.push(receipt);
            if !accepted{stop="no-verified-improvement";break}
            observed=alternate;selected_evidence=Some(alternate_evidence);captured=correction_digest;
        }
        let mut receipt=json!({"schema":receipt_schema,"baseCaptureSha256":sha_text(base_capture),"baseOperationDigest":base_operation,
            "baseLiteralSha256":base_literal,"attempts":attempts,"stop":stop,"selectedCaptureSha256":captured,"qualityAccepted":false,"canonicalWrite":false});
        if frontier{receipt["initialFrontierSelection"]=selection;}
        if replay.is_some_and(|r|r!=&receipt){return Err("E_INTEGRITY: exact retained methodology retake receipt changed".into())}
        // An exact replay with no extra attempts still needs its ordinary
        // selected-literal evaluation. Auxiliary evidence never substitutes
        // a different result.
        Ok((observed,captured,selected_evidence,Some(receipt)))
    }

    fn causal_trial_receiver(&self,b:&mut Budget<'_>)->Result<Value>{
        use crate::knowledge_causal_retake_trials as trial;
        let manifest=&self.source.reader.manifest().manifest;
        if manifest.profile!=Some(Profile::Executable(7))||!manifest.dependencies.is_empty(){
            return Err("E_SCOPE: exact self-contained Writing receiver".into())
        }
        let export=manifest.exports.get("produce/document").ok_or("E_SCOPE: actual signed Writing producer")?;
        let record=self.source.record("mechanisms",&export.object.to_string(),b)?.ok_or("E_SCOPE: actual retained Writing mechanism")?;
        let contract:operative::contracts::Contract=serde_json::from_value(record["payload"]["contract"].clone())?;
        if !contract.effects.is_empty()||!matches!(contract.owner_revision.as_str(),"self")&&contract.owner_revision!=self.source.revision(){
            return Err("E_PERMISSION: current pure acquired Writing only".into())
        }
        let sha=self.source.reader.preserved_sha256().ok_or("E_INTEGRITY: exact preserved Writing package")?;
        Ok(json!({"profile":"E07","operation":"produce/document","namespace":self.source.namespace(),"revision":self.source.revision(),
            "sha256":sha.to_string(),"contractFingerprint":contract.fingerprint()?,"closure":export.closure.to_string(),
            "implementation":trial::implementation_digest()}))
    }
    pub(crate) fn causal_alternative_contract(&self,b:&mut Budget<'_>)->Result<Value>{
        use crate::knowledge_causal_retake_trials as trial;
        Ok(json!({"receiver":self.causal_trial_receiver(b)?,"candidates":[trial::BASE,trial::FOCUSED],
            "comparison":"fixed-v3-exact-causal-and-control-invariants/1","qualityAccepted":false}))
    }
    /// Only the exact signed K02 selection attached to this ordinary
    /// Writing plan can choose the alternate causal repair procedure.
    fn ordinary_causal_strategy(&self,q:&Value,b:&mut Budget<'_>)->Result<Option<String>>{
        use crate::{knowledge_causal_retake_trials as trial,knowledge_methodology_alternatives as common};
        let selected=&q["causalRetakeSelection"];
        if !selected.is_object(){return Ok(None)}
        let pin=&selected["authority"];
        let mut rows=q["knowledge"].as_array().into_iter().flatten().filter(|r|r["profile"]=="K02"&&
            ["namespace","revision","sha256","manifestChunk"].iter().all(|k|r[*k]==pin[*k]));
        let Some(row)=rows.next()else{return Ok(None)};
        if rows.next().is_some(){return Ok(None)}
        let mut options=row["procedureAlternatives"].as_array().into_iter().flatten().filter(|r|r["field"]==selected["field"]&&r["policy"]["schema"]==trial::SCHEMA);
        let Some(entry)=options.next()else{return Ok(None)};
        if options.next().is_some()||entry["policy"]!=selected["policy"]||entry["estimate"]!=selected["estimate"]{return Ok(None)}
        let policy=&entry["policy"];
        if trial::validate_enrollment(row,policy).is_err(){return Ok(None)}
        let receiver=self.causal_trial_receiver(b)?;
        if !trial::selected(policy,&entry["estimate"],&receiver).unwrap_or(false){return Ok(None)}
        Ok(Some(common::policy_digest(policy)?))
    }

    /// Correct a genuine retained multi-section causal or temporal
    /// discrepancy using the same signed acquired Writer, not a rule-
    /// written replacement. Each accepted actual re-decode makes strictly
    /// fewer opposing claims while preserving unrelated narrative evidence.
    fn causal_retake(&self,q:&Value,request:&Value,base_capture:&str,mut observed:Value,mut captured:String,
        guidance:&Value,mut method_evidence:Option<Value>,carriage:Option<&Value>,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>,trial_strategy:Option<&str>)
        ->Result<(Value,String,Option<Value>,Option<Value>)>{
        use crate::knowledge_causal_retake_trials as method_trials;
        let policy=q["causalRetakePolicy"].as_str().unwrap_or("");
        let strict=policy=="scoped-causal-temporal-repair/5";
        let enrolled=strict||policy=="scoped-causal-temporal-repair/4";
        let selected_policy=if enrolled&&trial_strategy.is_none(){self.ordinary_causal_strategy(q,b)?}else{None};
        let strategy=if enrolled{trial_strategy.unwrap_or(if selected_policy.is_some(){method_trials::FOCUSED}else{method_trials::BASE})}else{method_trials::BASE};
        if !matches!(strategy,method_trials::BASE|method_trials::FOCUSED){return Err("E_SCOPE: actual supported causal repair procedure".into())}
        let revising=strict&&q["mode"]=="revise-context";
        let access=!revising&&(enrolled||policy=="scoped-causal-temporal-repair/3");
        let joint=!revising&&(access||policy=="scoped-causal-temporal-repair/2");
        if (!strict&&!joint&&policy!="scoped-causal-temporal-repair/1")||q["mode"]!="continue"&&!revising{
            return Ok((observed,captured,method_evidence,None))
        }
        let revision_anchor=if revising{Some(sha_text(text(q,"change")?))}else{None};
        let schema=if strict{"asterion.writing-causal-retake/5"}else if enrolled{"asterion.writing-causal-retake/4"}else if access{"asterion.writing-causal-retake/3"}else if joint{"asterion.writing-causal-retake/2"}else{"asterion.writing-causal-retake/1"};
        let base_digest=captured.clone();
        let base_operation=operative::digest_metered("production-probe",&observed["result"],&mut|n|b.charge(n,0))?;
        let first=observed["result"]["values"].as_array().and_then(|r|r.first()).ok_or("E_INCOMPLETE: actual Writing candidate")?;
        let base_literal=sha_text(text(&first["value"],"text")?);
        let replay=q.get("causalRetakeReplay");
        if let Some(r)=replay{
            if r["schema"]!=schema||r["baseCaptureSha256"]!=base_digest||r["baseOperationDigest"]!=base_operation||
                r["baseLiteralSha256"]!=base_literal||r["attempts"].as_array().is_none()||
                enrolled&&r["procedureStrategy"]!=strategy{return Err("E_INTEGRITY: causal retake replay base changed".into())}
        }
        let expected=replay.and_then(|r|r["attempts"].as_array());
        let resource=|error:&str|["E_RESOURCE","E_BUDGET","E_LIMIT","E_CAPACITY"].iter().any(|p|error.starts_with(p));
        // Inspect already completed actual alternatives before another
        // expensive native decode. The complete acquired comparator and
        // existing methodology obligations apply identically. Do not select
        // a merely shorter or apparently fluent reply.
        let mut existing_frontier=Value::Null;
        if strict{
            if replay.is_some_and(|r|r["existingFrontier"]["state"]=="resource-pending"){
                existing_frontier=replay.unwrap()["existingFrontier"].clone();
            }else{
                let old=b.limits.work;b.limits.work=b.work.saturating_add(old.saturating_sub(b.work)/8);
                let evaluated=b.with_memory_cap(b.limits.memory_bytes/3,|b|->Result<(Option<(usize,Option<Value>)>,Value)>{
                    let unchanged=||json!({"state":"no-comparable-completed-existing-frontier","selectedOrdinal":0});
                    let Some(carriage)=carriage else{return Ok((None,unchanged()))};
                    let Some(rows)=observed["result"]["values"].as_array().filter(|v|v.len()>1&&observed["result"]["complete"]==true)else{
                        return Ok((None,unchanged()))
                    };
                    let Some(diagnosis)=causal_retake::diagnose_version(&rows[0],carriage,joint,access,true,revision_anchor.clone(),b)?else{
                        return Ok((None,json!({"state":"no-measured-existing-incumbent-discrepancy","selectedOrdinal":0})))
                    };
                    let baseline=if !guidance.is_null(){
                        if let Some(retained)=&method_evidence{Some(retained.clone())}
                        else{let literal=text(&rows[0]["value"],"text")?;
                            Some(methodology::evaluate_candidate(q,literal,&rows[0]["semanticReadback"],guidance.clone(),b)?)}
                    }else{None};
                    let mut examined=Vec::new();let mut selected=None::<(usize,u64,Option<Value>)>;
                    for(i,row)in rows.iter().enumerate().skip(1){
                        b.branch()?;let comparison=causal_retake::compare(&diagnosis,row,b)?;
                        let literal=text(&row["value"],"text")?;
                        let mut evidence=None;let mut preserves=guidance.is_null();
                        if comparison["improved"]==true&&!guidance.is_null(){
                            let actual=methodology::evaluate_candidate(q,literal,&row["semanticReadback"],guidance.clone(),b)?;
                            if let Some(old)=&baseline{
                                let cmp=methodology::compare_revision_version(old,&actual,true,b)?;
                                preserves=cmp["lostOrObscuredRules"].as_array().is_some_and(Vec::is_empty)&&
                                    cmp["newlyExemptExactConstraints"].as_array().is_some_and(Vec::is_empty);
                            }
                            evidence=Some(actual);
                        }
                        examined.push(json!({"ordinal":i,"literalSha256":sha_text(literal),"comparison":comparison,
                            "methodologyNoVerifiedRegression":preserves}));
                        if comparison["improved"]==true&&preserves{
                            let repaired=comparison["explicitlyRepaired"].as_u64().unwrap_or(0);
                            if selected.as_ref().is_none_or(|(_,best,_)|repaired>*best){selected=Some((i,repaired,evidence));}
                        }
                    }
                    let ordinal=selected.as_ref().map(|(i,_,_)|*i).unwrap_or(0);
                    Ok((selected.map(|(i,_,m)|(i,m)),json!({"state":if ordinal>0{"actual-existing-alternative-repairs-explicit-evidence"}else{"incumbent-retained"},
                        "selectedOrdinal":ordinal,"examined":examined})))
                });
                b.limits.work=old;
                match evaluated{
                    Ok((selection,receipt))=>{
                        if let Some((ordinal,evidence))=selection{
                            observed["result"]["values"].as_array_mut().ok_or("E_INTEGRITY: actual existing causal frontier")?.swap(0,ordinal);
                            if !guidance.is_null(){method_evidence=evidence;}
                        }
                        existing_frontier=receipt;
                    },
                    Err(e)if replay.is_none()&&resource(&e.to_string())=>{
                        b.check()?;existing_frontier=json!({"state":"resource-pending","selectedOrdinal":0});
                    },Err(e)=>return Err(e)
                }
            }
            if replay.is_some_and(|r|r["existingFrontier"]!=existing_frontier){
                return Err("E_INTEGRITY: retained existing scoped narrative frontier changed".into())
            }
        }
        let mut active_strategy=strategy;
        let mut attempts=Vec::new();let mut stop=if strict{"no-measured-explicit-scoped-fact-or-causal-discrepancy"}
            else if access{"no-measured-opposing-event-or-unexplained-character-access-change"}else{"no-measured-opposing-causal-or-temporal-relation"};
        loop{
            b.check()?;
            if expected.is_some_and(|r|r.len()==attempts.len()){
                stop=replay.unwrap()["stop"].as_str().ok_or("E_INTEGRITY: retained causal retake stop")?;break
            }
            let Some(carriage)=carriage else{stop="no-acquired-prior-carriage";break};
            if observed["result"]["complete"]!=true{stop="incomplete-result";break}
            let current=observed["result"]["values"].as_array().and_then(|r|r.first()).ok_or("E_INCOMPLETE: actual corrective subject")?;
            let literal=text(&current["value"],"text")?;
            let diagnosis=match b.with_memory_cap(b.limits.memory_bytes/3,|b|causal_retake::diagnose_version(current,carriage,joint,access,strict,revision_anchor.clone(),b)){
                Ok(Some(v))=>v,Ok(None)=>break,
                Err(e)if resource(&e.to_string())&&replay.is_none()=>{stop="resource-pending";break},Err(e)=>return Err(e)
            };
            if !guidance.is_null()&&method_evidence.is_none(){
                match methodology::evaluate_candidate(q,literal,&current["semanticReadback"],guidance.clone(),b){
                    Ok(v)=>method_evidence=Some(v),
                    Err(e)if resource(&e.to_string())&&replay.is_none()=>{stop="methodology-observation-pending";break},Err(e)=>return Err(e)
                }
            }
            // The independently selected K02 procedure was qualified for
            // the older fixed event/access comparator, not for new strict
            // temporal fact/one-time occurrence constraints. Use the full
            // actual diagnosis for those new conflicts.
            if strict&&diagnosis.feedback["explicitSameTimeOrUniqueOccurrenceContradictions"].as_array().is_some_and(|r|!r.is_empty()){
                active_strategy=method_trials::BASE;
            }
            let feedback=if active_strategy==method_trials::FOCUSED{causal_retake::focused_feedback(&diagnosis)}else{diagnosis.feedback.clone()};
            let wire=serde_json::to_string(&feedback)?;
            let extent=base_capture.len().checked_add(literal.len()).and_then(|n|n.checked_add(wire.len())).and_then(|n|n.checked_add(1024))
                .ok_or("E_LIMIT: actual causal revision context extent")?;
            if extent as u64>b.limits.memory_bytes{
                if replay.is_some(){return Err("E_RESOURCE_EXHAUSTED: exact causal retake context replay".into())}
                stop="actual-context-capacity-pending";break
            }
            let focus=if active_strategy==method_trials::FOCUSED{"Take the displayed exact relation as the first corrective objective. Preserve the remaining draft; any change must still satisfy the complete independent causal comparator. "}else{""};
            let correction=if strict{
                format!("{base_capture}
{focus}Review only the actual acquired scoped discrepancies. A directly opposed, explicitly same-time narrator fact concerns the same predicate, exact typed arguments, time and scope; a different time may be a legitimate change. A one-time event discrepancy additionally requires an explicit earlier occurs-once assertion, exact occurrence and an exclusive actual time-order path. Do not treat repeated labels or a recap as another occurrence. Preserve all unrelated facts, voice, quotations and the author's intended revision. Where there is a genuine conflict, explicitly restore the retained supported fact or occurrence, not merely delete the disputed words. Do not infer persistence, direct transitive cause, or exclusivity from a name; intentional retcons and alternate perspectives remain possible. Explain actual access changes where relevant.
Actual acquired source and candidate evidence:
{wire}
Complete draft:
{literal}")
            }else if access{
                format!("{base_capture}
{focus}Review only actual scoped narrative discrepancies below. Where an unexplained same-character, same-matter access change is observed in successive passages, preserve the current asserted knowledge state and explicate its acquisition, discovery or forgetting if consistent with the owner's plot. A quote, promise, communication or someone else's knowledge does not itself establish a recipient's knowledge. Do not invent a different story state, remove a change, or equate belief with knowledge. Repair implicated event-order paths only as appropriate, preserving unrelated current claims, quotations, voice and Methodology. Intentional time loops, non-linear narration and unreliable speakers remain possible. Do not infer direct transitive cause.
Actual acquired source and current draft evidence:
{wire}
Complete draft:
{literal}")
            }else if joint{
                format!("{base_capture}
Review only actual opposing scoped event relationships below. Earlier facts and current draft can jointly create a temporal loop even when no individual new statement reverses an earlier path. Find the implicated relation and explicitly repair it where appropriate to the owner's intended plot, preserving unaffected current and earlier facts, quotations, voice and Methodology. Intentional time loops, non-linear narration and unreliable speakers remain possible. Do not equate causal dependence with chronology or infer direct transitive cause.
Actual acquired source and current draft paths:
{wire}
Complete draft:
{literal}")
            }else{format!("{base_capture}
Revise the complete draft only where appropriate to the current owner's direction. An acquired same-scope temporal or causal relation reverses a previously observed explicit event path. Preserve all other narrative, quotations, speaker perspectives, facts, voice and authored Methodology. If an intentional nonlinear plot change or unreliable narration is intended, preserve that intention. Never infer direct causation from an indirect causal chain or infer chronology from causation.
Actual acquired prior source paths:
{wire}
Complete draft:
{literal}")};
            let bound=match self.probe_input_slots("produce/document","tokens",b){
                Ok(v)=>v,Err(e)if resource(&e.to_string())&&replay.is_none()=>{stop="resource-pending";break},Err(e)=>return Err(e)
            };
            let serialized=serde_json::to_string(&correction)?;
            match self.probe_text("produce/document",&serialized,bound,true,b){
                Ok(_)=>{},Err(e)if resource(&e.to_string())&&replay.is_none()=>{stop="actual-context-capacity-pending";break},Err(e)=>return Err(e)
            }
            let mut revised_request=request.clone();
            revised_request["inputs"]["captured_context"]=json!(correction);
            let correction_digest=sha_text(&correction);
            let prior_extent=crate::native_program::value_bytes(&observed,b.limits.memory_bytes,0)?;
            let evidence_extent=if let Some(v)=&method_evidence{crate::native_program::value_bytes(v,b.limits.memory_bytes,0)?}else{0};
            let (_,result_extent)=crate::native_program::canonical_extent(&observed["result"],b.limits.memory_bytes,0)?;
            let (_,attempt_extent)=crate::native_program::canonical_extent(&json!(attempts),b.limits.memory_bytes,0)?;
            let retained_output=result_extent.checked_add(attempt_extent.saturating_mul(2)).and_then(|n|n.checked_add(evidence_extent.saturating_mul(3)))
                .and_then(|n|n.checked_add((wire.len()as u64).saturating_mul(4))).and_then(|n|n.checked_add(16384)).ok_or("E_LIMIT: actual retained causal correction result")?;
            let retained_memory=prior_extent.checked_mul(2).and_then(|n|n.checked_add(evidence_extent.saturating_mul(2)))
                .and_then(|n|n.checked_add((serialized.len()as u64).saturating_mul(3))).ok_or("E_LIMIT: actual causal retake working memory")?;
            let retained_work=retained_output.saturating_mul(16);
            let old_output=b.limits.output_bytes;let old_work=b.limits.work;
            if old_output.saturating_sub(b.output_bytes)<=retained_output||old_work.saturating_sub(b.work)<=retained_work||b.limits.memory_bytes<=retained_memory{
                if replay.is_some(){return Err("E_RESOURCE_EXHAUSTED: reproduce exact retained causal retake".into())}
                stop="resource-pending";break
            }
            let _held=match self.reserve_external(retained_memory){
                Ok(v)=>v,Err(e)if resource(&e.to_string())&&replay.is_none()=>{stop="resource-pending";break},Err(e)=>return Err(e)
            };
            b.limits.output_bytes=old_output-retained_output;b.limits.work=old_work-retained_work;
            let computation=b.with_memory_cap(b.limits.memory_bytes-retained_memory,|b|->Result<(Value,Option<Value>,Value)>{
                let mut alternative=self.invoke_metered(&revised_request,b,cancel.clone())?;
                if alternative["namespace"]!=self.source.namespace()||alternative["revision"]!=self.source.revision(){return Err("E_STALE: Writing changed during causal retake".into())}
                self.check_output_retention(&alternative["dependencies"],"local",cancel)?;
                if !q["textSpecialistRoute"].is_null(){crate::native_session::text_specialists::writing_receipt(&q["textSpecialistRoute"],&alternative["result"]["textSpecialistRouting"])?;}
                let mut candidates=Vec::new();let mut selected=None::<(usize,u64,Option<Value>)>;
                if alternative["result"]["complete"]==true{
                    for(i,row)in alternative["result"]["values"].as_array().into_iter().flatten().enumerate(){
                        b.branch()?;let literal=text(&row["value"],"text")?;
                        let comparison=causal_retake::compare(&diagnosis,row,b)?;
                        let mut evidence=None;let mut policy=Value::Null;let mut preserves_method=guidance.is_null();
                        if comparison["improved"]==true&&!guidance.is_null(){
                            let next=methodology::evaluate_candidate(q,literal,&row["semanticReadback"],guidance.clone(),b)?;
                            if let Some(old)=&method_evidence{
                                policy=methodology::compare_revision_version(old,&next,true,b)?;
                                preserves_method=policy["lostOrObscuredRules"].as_array().is_some_and(Vec::is_empty)&&
                                    policy["newlyExemptExactConstraints"].as_array().is_some_and(Vec::is_empty);
                            }
                            evidence=Some(next);
                        }
                        let accepted=comparison["improved"]==true&&preserves_method;
                        candidates.push(json!({"ordinal":i,"literalSha256":sha_text(literal),"comparison":comparison,
                            "methodologyNoVerifiedRegression":preserves_method,"methodologyComparison":policy}));
                        if accepted{
                            let repaired=comparison["explicitlyRepaired"].as_u64().unwrap_or(0);
                            if selected.as_ref().is_none_or(|(_,best,_)|repaired>*best){selected=Some((i,repaired,evidence));}
                        }
                    }
                }
                let original_digest=operative::digest_metered("production-probe",&alternative["result"],&mut|n|b.charge(n,0))?;
                let eligible=selected.is_some();let mut method=None;let mut ordinal=Value::Null;
                if let Some((i,_,evidence))=selected{
                    alternative["result"]["values"].as_array_mut().ok_or("E_INTEGRITY: actual causal alternative frontier")?.swap(0,i);
                    ordinal=json!(i);method=evidence;
                }
                let selected_digest=operative::digest_metered("production-probe",&alternative["result"],&mut|n|b.charge(n,0))?;
                let receipt=json!({"priorLiteralSha256":sha_text(literal),"correctiveCaptureSha256":correction_digest,
                    "actualCandidateFrontierDigest":original_digest,"selectedOperationDigest":selected_digest,
                    "actualDiagnosisDigest":operative::digest_metered("writing-causal-retake-diagnosis/1",&diagnosis.feedback,&mut|n|b.charge(n,0))?,
                    "candidates":candidates,"selectedOrdinal":ordinal,"selected":eligible});
                let mut receipt=receipt;
                if enrolled{
                    receipt["actualFeedbackDigest"]=json!(operative::digest_metered("writing-causal-retake-feedback/1",&feedback,&mut|n|b.charge(n,0))?);
                    receipt["actualProcedureStrategy"]=json!(active_strategy);
                }
                Ok((alternative,method,receipt))
            });
            b.limits.output_bytes=old_output;b.limits.work=old_work;
            let (alternative,next_method,mut receipt)=match computation{
                Ok(v)=>v,
                Err(e)if resource(&e.to_string())&&replay.is_none()=>{stop="resource-pending";break},Err(e)=>return Err(e)
            };
            if receipt["selected"]==true{
                let (_,n)=crate::native_program::canonical_extent(&alternative["result"],b.limits.memory_bytes,0)?;
                let (_,m)=crate::native_program::canonical_extent(&receipt,b.limits.memory_bytes,0)?;
                let needed=n.checked_add(m).and_then(|v|v.checked_add(retained_output)).ok_or("E_LIMIT: causal selected output delivery")?;
                if needed>old_output.saturating_sub(b.output_bytes)||needed.saturating_mul(16)>old_work.saturating_sub(b.work){
                    receipt["selected"]=json!(false);receipt["deliveryGrantInsufficient"]=json!(true);
                }
            }
            if expected.is_some_and(|rows|rows.get(attempts.len())!=Some(&receipt)){return Err("E_INTEGRITY: retained causal retake outcome changed".into())}
            let accepted=receipt["selected"]==true;attempts.push(receipt);
            if !accepted{
                // The tested alternative is focused repair with actual full
                // v3 fallback, not a weaker comparator or a fixed attempt
                // quota. A failed focused candidate never displaces the
                // incumbent; remaining work must admit the original route.
                if enrolled&&active_strategy==method_trials::FOCUSED{active_strategy=method_trials::BASE;continue;}
                stop="no-verified-explicit-narrative-repair";break
            }
            observed=alternative;captured=correction_digest;
            if !guidance.is_null(){method_evidence=next_method;}
        }
        let mut receipt=json!({"schema":schema,"baseOperationDigest":base_operation,"baseLiteralSha256":base_literal,"baseCaptureSha256":base_digest,
            "selectedCaptureSha256":captured,"attempts":attempts,"stop":stop,"qualityAccepted":false,"canonicalWrite":false});
        if enrolled{
            receipt["procedureStrategy"]=json!(strategy);
            receipt["enrolledProcedurePolicyDigest"]=json!(selected_policy);
            receipt["fixedComparator"]=json!(if strict{"fixed-v3-exact-causal-and-control-invariants/1-plus-explicit-scoped-facts/1"}else{"fixed-v3-exact-causal-and-control-invariants/1"});
        }
        if strict{
            receipt["existingFrontier"]=existing_frontier;
            // Do not call a missing or resource-deferred semantic reading
            // successful correction. Report actual surviving contradictions
            // only when the exact selected literal can be measured.
            let mut remaining=Value::Null;
            if !replay.is_some_and(|r|r["remainingExplicitScopedContradictions"].is_null()){
                if let Some(carriage)=carriage{
                    if let Some(row)=observed["result"]["values"].as_array().and_then(|r|r.first()){
                        let old=b.limits.work;b.limits.work=b.work.saturating_add(old.saturating_sub(b.work)/12);
                        let measured=b.with_memory_cap(b.limits.memory_bytes/4,|b|
                            causal_retake::remaining_scoped(row,carriage,revision_anchor.clone(),b));
                        b.limits.work=old;
                        match measured{Ok(v)=>remaining=json!(v),
                            Err(e)if replay.is_none()&&resource(&e.to_string())=>{b.check()?;},
                            Err(e)=>return Err(e)}
                    }
                }
            }
            receipt["remainingExplicitScopedContradictions"]=remaining;
            receipt["completeSemanticTruthEstablished"]=json!(false);
        }
        if replay.is_some_and(|r|r!=&receipt){return Err("E_INTEGRITY: exact retained causal retake receipt changed".into())}
        Ok((observed,captured,method_evidence,Some(receipt)))
    }

    /// Reobserve an evaluator-owned complete original through the very
    /// same acquired E07 parser. No supplied claims or alternate parser.
    fn causal_trial_readback(&self,literal:&str,b:&mut Budget<'_>)->Result<(Value,Value)>{
        let export=self.source.reader.manifest().manifest.exports.get("produce/document").ok_or("E_SCOPE: actual Writing observer")?;
        let mechanism_id=export.object.to_string();
        let mechanism=self.source.record("mechanisms",&mechanism_id,b)?.ok_or("E_SCOPE: acquired Writing observer")?;
        let program=operative::field(&mechanism["payload"],"program")?;
        let request=json!({"kernel":"sequence.decode","program":program,"ownerLiteraryObservation":true,
            "inputs":{"literal":literal,"literalSha256":sha_text(literal)}});
        let readback=crate::native_kernels::request(&request,&self.source,&mechanism_id,b,false,None,None,None,
            &self.acceleration_qualifications,self.inference_scratch.as_deref(),&self.trust,self.now)?;
        let observed=compact_narrative_observation(literal,&readback,b)?.ok_or("E_EVIDENCE: exact complete acquired causal reading")?;
        if observed["crossWindowSemanticContinuityUnverified"]==true{
            return Err("E_EVIDENCE: full literal semantic readback required; segmented claims cannot prove complete retake preservation".into())
        }
        Ok((readback,observed))
    }

    /// Perform one actual, complete causal procedure on an independently
    /// enrolled exact draft plus prior originals. The independent repaired
    /// original is independently parsed, but never passed to the Writer.
    /// No produced literal is returned or retained as an autonomous work.
    pub(crate) fn causal_alternative_trial(&self,request:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let bytes=crate::native_program::value_bytes(request,b.limits.memory_bytes,0)?;
        let reserve=bytes.checked_mul(4).and_then(|v|v.checked_add(65536)).ok_or("E_LIMIT: decoded independent causal case")?;
        let free=b.limits.memory_bytes.checked_sub(reserve).ok_or("E_RESOURCE_EXHAUSTED: exact causal case originals")?;
        let _held=self.reserve_external(reserve)?;
        b.with_memory_cap(free,|b|self.causal_alternative_trial_inner(request,b,cancel))
    }
    fn causal_alternative_trial_inner(&self,request:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        use crate::{knowledge_causal_retake_trials as trial,knowledge_methodology_alternatives as common};
        let policy=&request["policy"];let cases=trial::validate(policy)?;
        let receiver=self.causal_trial_receiver(b)?;
        if receiver["contractFingerprint"]!=policy["contractFingerprint"]{return Err("E_STALE: exact Writing producer contract".into())}
        let strategy=operative::field(request,"parameter")?;
        if !matches!(strategy,trial::BASE|trial::FOCUSED){return Err("E_SCOPE: signed causal trial strategy".into())}
        let authority=&request["methodology"];
        if authority["profile"]!="K02"{return Err("E_SCOPE: actual written K02 authority".into())}
        trial::validate_enrollment(authority,policy)?;
        let a=common::hash(&request["inputSha256"])?;let(z,work,lineage)=cases.get(a).ok_or("E_SCOPE: exact signed causal case")?;
        let input=common::case_doc(operative::field(request,"inputOriginal")?,a,trial::CASE,work,lineage)?;
        let control=common::case_doc(operative::field(request,"controlOriginal")?,z,trial::CONTROL,work,lineage)?;
        let case=&input["writing"];
        for key in ["brief","direction","opening","previous"]{text(case,key)?;}
        let current=case["sectionOrdinal"].as_u64().filter(|n|*n>1).ok_or("E_SCOPE: exact current continuation ordinal")?;
        let mut q=json!({"mode":"continue","brief":case["brief"],"direction":case["direction"],"opening":case["opening"],
            "previous":case["previous"],"sectionOrdinal":current,"causalRetakePolicy":"scoped-causal-temporal-repair/4",
            "retainNarrativeSemantic":true,"manuscriptTrajectoryPolicy":"source-state-trajectories/1","methodologyAdaptiveRevision":"native-verified/7",
            "knowledge":[{"profile":"K02","namespace":authority["namespace"],"revision":authority["revision"],
                "sha256":authority["sha256"],"manifestChunk":authority["manifestChunk"],
                "writtenPolicy":authority["writtenPolicy"],"writtenSourceSha256":authority["writtenSourceSha256"]}]});
        let context=&case["writingContext"];
        if context["phase"]!="production"||context["sectionOrdinal"]!=current||!context.is_object(){
            return Err("E_EVIDENCE: exact owner-enrolled ordinary section context".into())
        }
        q["writingContext"]=context.clone();
        if let Some(value)=case.get("earlierContinuity"){q["earlierContinuity"]=value.clone();q["retrievalContinuity"]=json!(true);}
        let opening=text(&q,"opening")?;let previous=text(&q,"previous")?;
        if current==2&&opening!=previous{return Err("E_EVIDENCE: contradictory original first passage".into())}
        let mut originals=BTreeMap::<u64,&str>::from([(1,opening),(current-1,previous)]);
        for (ordinal,source,_) in ordered_memory(&q,b)?{if originals.insert(ordinal,source).is_some(){return Err("E_EVIDENCE: duplicate earlier passage".into())}}
        let mut observations=Vec::new();
        for(section,literal)in originals{
            b.check()?;let(_,observation)=self.causal_trial_readback(literal,b)?;
            observations.push(json!({"section":section,"observation":observation}));
        }
        q["manuscriptSemantic"]=json!(observations);
        let carriage=narrative_carriage(&q,b)?.ok_or("E_EVIDENCE: actual acquired prior narrative carriage")?;
        let draft=text(&input,"draft")?;let desired=text(&control,"repairedLiteral")?;
        if draft==desired{return Err("E_EVIDENCE: independent control did not contain a separate repaired literal".into())}
        let(draft_readback,observed_draft)=self.causal_trial_readback(draft,b)?;
        let(control_readback,observed_control)=self.causal_trial_readback(desired,b)?;
        let baseline_row=json!({"value":{"text":draft},"semanticReadback":draft_readback});
        let control_row=json!({"value":{"text":desired},"semanticReadback":control_readback});
        let diagnosis=causal_retake::diagnose(&baseline_row,&carriage,true,true,b)?.ok_or("E_EVIDENCE: independent draft has no actual V3 repairable conflict")?;
        // Validate the repaired control separately. It may never influence
        // capture, prompt, source facts or the actual candidate decoder.
        causal_retake::compare_control(&diagnosis,&baseline_row,&control_row,b)?;
        let(base,_,_)=self.writing_capture(&q,None,b)?;
        let bound=self.probe_input_slots("produce/document","tokens",b)?;
        let(capture,guidance)=methodology::condition_capture(&q,base,b,|text,b|{
            match self.probe_text("produce/document",&serde_json::to_string(text)?,bound,true,b){
                Ok(_)=>Ok(true),Err(e)if e.to_string().starts_with("E_BUDGET: actual native token sequence exceeds")=>Ok(false),Err(e)=>Err(e)
            }
        })?;
        let initial_method=if guidance.is_null(){None}else{Some(methodology::evaluate_candidate(&q,draft,&baseline_row["semanticReadback"],guidance.clone(),b)?)};
        // The independent authored control must itself preserve the exact
        // selected Methodology, rather than reward a repair that drops it.
        if let Some(old)=&initial_method{
            let target=methodology::evaluate_candidate(&q,desired,&control_row["semanticReadback"],guidance.clone(),b)?;
            let comparison=methodology::compare_revision_version(old,&target,true,b)?;
            if !comparison["lostOrObscuredRules"].as_array().is_some_and(Vec::is_empty)||
                !comparison["newlyExemptExactConstraints"].as_array().is_some_and(Vec::is_empty){
                return Err("E_EVIDENCE: independently repaired control regresses the authored Methodology".into())
            }
        }
        let actual_request=json!({"operation":"produce/document","seed":vec![0u8;32],"inputs":{"captured_context":capture,
            "controls":{"retainManuscriptSemantics":true,"manuscriptSemanticCarry":carriage}}});
        // The baseline is the exact independently supplied original, not a
        // fabricated native production receipt. All retake alternatives are
        // produced by the actual acquired native Writer invocation.
        let observed=json!({"result":{"complete":true,"values":[baseline_row]}});
        let(selected,_,method_evidence,receipt)=self.causal_retake(&q,&actual_request,&capture,observed,sha_text(&capture),
            &guidance,initial_method.clone(),Some(&carriage),b,cancel,Some(strategy))?;
        let receipt=receipt.ok_or("E_EVIDENCE: actual complete causal trial receipt")?;
        if receipt["procedureStrategy"]!=strategy||!matches!(receipt["stop"].as_str(),Some("no-measured-opposing-event-or-unexplained-character-access-change"|"no-verified-explicit-narrative-repair"))||
            receipt["attempts"].as_array().is_none_or(|rows|rows.iter().any(|r|r["deliveryGrantInsufficient"]==true||r["candidates"].as_array().is_none_or(Vec::is_empty))){
            return Err("E_RESOURCE: actual causal procedure comparison did not finish under the current grant".into())
        }
        let row=selected["result"]["values"].as_array().and_then(|r|r.first()).ok_or("E_EVIDENCE: selected exact causal literal")?;
        let comparison=causal_retake::compare_control(&diagnosis,row,&control_row,b)?;
        let preserves_method=if let Some(old)=initial_method{
            let next=method_evidence.ok_or("E_EVIDENCE: actual readback of authored Methodology")?;
            let result=methodology::compare_revision_version(&old,&next,true,b)?;
            result["lostOrObscuredRules"].as_array().is_some_and(Vec::is_empty)&&result["newlyExemptExactConstraints"].as_array().is_some_and(Vec::is_empty)
        }else{true};
        let literal=text(&row["value"],"text")?;
        Ok(json!({"inputSha256":a,"controlSha256":z,"work":work,"independentWorkRoot":lineage,"parameter":strategy,
            "receiver":receiver,"policyDigest":common::policy_digest(policy)?,"methodologyNamespace":authority["namespace"],"methodologyRevision":authority["revision"],"methodologySourceSha256":authority["writtenSourceSha256"],"baseDraftSha256":sha_text(draft),
            "priorCarriageDigest":operative::digest("writing-causal-trial-carriage/1",&carriage)?,"priorSourceDigest":trial::prior_source_digest(case)?,"controlLiteralSha256":sha_text(desired),"parserProgramDigest":observed_draft["parserProgramDigest"],
            "controlReadbackDigest":operative::digest("writing-causal-trial-control/1",&observed_control)?,
            "selectedLiteralSha256":sha_text(literal),"actualRetakeReceiptDigest":operative::digest("writing-causal-trial-receipt/1",&receipt)?,
            "comparison":comparison,"fixedComparator":true,"controlVerifiedByFixedComparator":true,"actualComplete":true,
            "methodologyNoVerifiedRegression":preserves_method,"baseSource":"exact-independent-original-readback","qualityAccepted":false}))
    }

    /// Independent K02 read-only invocation over the actual downstream
    /// Writing literal. The caller must bind the bytes to its retained
    /// output; this session binds the opened owner, signed evaluator and
    /// observed metrics, never the producer's self-evaluation.
    pub(crate) fn written_methodology_literal(&self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        if self.output_only||self.foreign_request(q)||!self.compute||self.source.reader.authority()!=AuthorityState::Authorized||
            self.source.reader.manifest().manifest.profile!=Some(Profile::Knowledge(2))||q["expected"]!=self.source.revision(){
            return Err("E_PERMISSION: exact separately opened K02 written evaluator required".into())
        }
        let literal=text(q,"literal")?;
        let sha=sha_text(literal);
        if q["literalSha256"]!=sha{return Err("E_INTEGRITY: exact downstream literal bytes".into())}
        let (mut inputs,facts)=methodology::retained_literal_arguments(q,literal,b)?;
        let retained_semantic=if q["semanticObservationPolicy"]=="exact-retained-parser-claims/1"{
            let value=methodology_semantic::reopen(literal,&q["narrativeObservation"],&q["semanticScopes"],b)?;
            inputs["native"]["writing"]["semantic"]=value.clone();Some(value)
        }else{None};
        let case=inputs["context"].clone();
        let operation="methodology.evaluate-written";
        let export=self.source.reader.manifest().manifest.exports.get(operation).ok_or("E_INCOMPLETE: actual K02 written evaluator export")?;
        let output=self.invoke_metered(&json!({"operation":operation,"revision":self.source.revision(),"inputs":inputs}),b,cancel.clone())?;
        if output["namespace"]!=self.source.namespace()||output["revision"]!=self.source.revision()||
            output["mechanism"]!=export.object.to_string()||output["result"]["schema"]!="asterion.written-method-evaluation/1"||
            output["validatedPure"]!=true||output["acquisitionGranted"]!=false{return Err("E_INTEGRITY: actual read-only K02 evaluator result".into())}
        self.check_output_retention(&output["dependencies"],"local",&cancel)?;
        let mut result=json!({"schema":"asterion.retained-written-methodology-use/1","namespace":self.source.namespace(),
            "revision":self.source.revision(),"operation":operation,"mechanism":output["mechanism"],"contractChunk":export.contract.to_string(),
            "literalSha256":sha,"case":case,"observedFacts":facts,"evaluation":output["result"],"qualityAccepted":false,"canonicalWrite":false});
        if let Some(value)=retained_semantic{
            result["actualAcquiredSemanticOperands"]=value;
            result["conditionalOnSameAcquiredSemanticReadback"]=json!(true);
            result["independentSemanticInterpretationEstablished"]=json!(false);
        }
        b.output(&result)?;Ok(result)
    }

    /// Acquired continuous representation of an exact original manuscript
    /// literal. This reads the actual retained encoder, independently of
    /// parser availability, without retaining its entire context tensor.
    /// No text generation, inferred proposition or owner rating is returned.
    /// Read only the acquired Writer's explicitly retained source-native
    /// lexical research component. Its observations can be inspected and
    /// independently assessed; they never replace the ordinary semantic
    /// encoder, manuscript or Knowledge until separate qualification.
    pub(crate) fn writing_lexical_observation(&self,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        let manifest=&self.source.reader.manifest().manifest;
        if !self.compute||self.output_only||self.source.reader.authority()!=AuthorityState::Authorized||
            q["expected"]!=self.source.revision()||!manifest.dependencies.is_empty()||manifest.profile!=Some(Profile::Executable(7)){
            return Err("E_PERMISSION: current self-contained Writer lexical study required".into())
        }
        let literal=q["literal"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: exact lexical study literal")?;
        if q["literalSha256"]!=sha_text(literal){return Err("E_INTEGRITY: exact lexical observation source".into())}
        let export=manifest.exports.get("produce/document").ok_or("E_INCOMPLETE: signed Writer lexical study")?;
        let mechanism=self.source.record("mechanisms",&export.object.to_string(),b)?.ok_or("E_INCOMPLETE: signed Writer lexical mechanism")?;
        let source=self.source.record("objects",operative::field(&mechanism["payload"],"program")?,b)?.ok_or("E_INCOMPLETE: signed Writer lexical program")?;
        let study=&source["payload"]["writingLexicalFoundation"];
        if study["schema"]!="asterion.writing-lexical-source-study/1"{return Err("E_INCOMPLETE: signed Writer lexical study not retained".into())}
        let mut result=if study["state"]=="candidate"{
            let model=crate::writing_lexical_foundation::Foundation::from_value(&study["model"],b)?;
            let assessment=match q.get("evaluateContextPairs"){None=>false,Some(value)=>value.as_bool().ok_or("E_TYPE: explicit lexical assessment flag")?};
            let mut observed=if assessment{model.assess_context(literal,b)?}else{model.observation(literal,b)?};
            // A complete exact plaintext original can establish source-root
            // non-overlap; a projected passage or unauthenticated assertion
            // about an original cannot independently certify work-family
            // separation. Both remain diagnostic observations only.
            if assessment{
                let root=q["heldOriginalSha256"].as_str().unwrap_or("");
                let nonoverlap=root==sha_text(literal)&&study["sourceOriginalRoots"].as_array().is_some_and(|roots|roots.iter().all(|value|value.as_str()!=Some(root)));
                observed["exactOriginalRootNonoverlap"]=json!(nonoverlap);observed["independentWorkFamilyQualification"]=json!(false);
            }
            observed["modelSha256"]=study["model"]["sha256"].clone();observed["state"]=json!("candidate");observed
        }else{json!({"schema":"asterion.writing-lexical-observation/1","literalSha256":q["literalSha256"],"state":study["state"],"reason":study["reason"],"canonicalWrite":false,"semanticCompetenceQualified":false})};
        result["namespace"]=json!(self.source.namespace());result["revision"]=json!(self.source.revision());result["candidateOnly"]=json!(true);
        result["independentSemanticQualification"]=json!(false);b.output(&result)?;Ok(result)
    }
    pub(crate) fn writing_representation(&self,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        let manifest=&self.source.reader.manifest().manifest;
        if !self.compute||self.output_only||self.source.reader.authority()!=AuthorityState::Authorized||
            q["expected"]!=self.source.revision()||!manifest.dependencies.is_empty()||
            manifest.profile!=Some(Profile::Executable(7)){
            return Err("E_PERMISSION: current self-contained Writer required".into())
        }
        let literal=q["literal"].as_str().ok_or("E_TYPE: exact acquired narrative literal")?;
        if literal.is_empty()||q["literalSha256"]!=sha_text(literal){return Err("E_INTEGRITY: exact acquired narrative literal".into())}
        let export=manifest.exports.get("produce/document").ok_or("E_INCOMPLETE: signed Writer context graph")?;
        let mechanism_id=export.object.to_string();
        let mechanism=self.source.record("mechanisms",&mechanism_id,b)?.ok_or("E_INCOMPLETE: signed Writer context mechanism")?;
        let program=operative::field(&mechanism["payload"],"program")?;
        let request=json!({"kernel":"sequence.encode","program":program,"ownerNarrativeRepresentation":true,
            "inputs":{"literal":literal,"literalSha256":q["literalSha256"]}});
        let mut value=crate::native_kernels::request(&request,&self.source,&mechanism_id,b,false,None,None,None,
            &self.acceleration_qualifications,self.inference_scratch.as_deref(),&self.trust,self.now)?;
        b.check()?;
        value["namespace"]=json!(self.source.namespace());value["revision"]=json!(self.source.revision());
        value["literalSha256"]=q["literalSha256"].clone();value["encoderClosure"]=json!(export.closure.to_string());
        b.output(&value)?;Ok(value)
    }

    /// Optional source-bound document claims are not a personal rating or
    /// canonical assertion. Keep the existing literary-profile response
    /// unchanged unless the authorized caller explicitly requests literal
    /// claims; the same completed/consensus parser path serves both routes.
    /// Personal reading uses the acquired E07 parser on exact indexed
    /// source bytes. It neither generates a passage nor admits a Knowledge
    /// revision. Only agreed literal-backed predicate/role distributions
    /// leave the native boundary; unknown and truncated readings abstain.
    pub(crate) fn literary_observation(&self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        use std::collections::BTreeMap;
        let manifest=&self.source.reader.manifest().manifest;
        if !self.compute||self.output_only||self.source.reader.authority()!=AuthorityState::Authorized||
            q["expected"]!=self.source.revision()||!manifest.dependencies.is_empty()||
            manifest.profile!=Some(Profile::Executable(7)){
            return Err("E_PERMISSION: current self-contained Writing edition required".into())
        }
        let retain_literal=match q.get("retainLiteralClaims"){
            None=>false,Some(value)=>value.as_bool().ok_or("E_TYPE: explicit literal-claim retention flag")?,
        };
        let literal=q["literal"].as_str().ok_or("E_TYPE: exact literary source")?;
        if literal.is_empty()||q["literalSha256"]!=sha_text(literal){
            return Err("E_INTEGRITY: literary source literal changed".into())
        }
        let export=manifest.exports.get("produce/document").ok_or("E_INCOMPLETE: signed Writing source observer")?;
        let mechanism_id=export.object.to_string();
        let mechanism=self.source.record("mechanisms",&mechanism_id,b)?.ok_or("E_INCOMPLETE: signed Writing mechanism")?;
        let program=operative::field(&mechanism["payload"],"program")?.to_owned();
        let request=json!({"kernel":"sequence.decode","program":program,"ownerLiteraryObservation":true,
            "inputs":{"literal":literal,"literalSha256":q["literalSha256"]}});
        let readback=crate::native_kernels::request(&request,&self.source,&mechanism_id,b,false,None,None,None,
            &self.acceleration_qualifications,self.inference_scratch.as_deref(),&self.trust,self.now)?;
        b.check()?;
        if cancel.load(std::sync::atomic::Ordering::Acquire){
            return Err("E_CANCELLED: literary observation".into())
        }
        let pin=readback["parserProgramDigest"].as_str().filter(|v|v.len()==64&&v.bytes().all(|c|c.is_ascii_hexdigit()))
            .ok_or("E_INTEGRITY: literary parser identity")?;
        let compact=compact_narrative_observation(literal,&readback,b)?;
        let mut counts=BTreeMap::<(String,Vec<String>,String,bool),u64>::new();
        if let Some(observation)=&compact{
            for claim in observation["claims"].as_array().into_iter().flatten(){
                b.charge(1,0)?;
                let atom=&claim["atom"];
                let predicate=atom["predicate"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual literary predicate")?;
                let roles=atom["arguments"].as_array().ok_or("E_TYPE: actual literary arguments")?.iter()
                    .map(|a|a["type"].as_str().filter(|v|!v.is_empty()).map(str::to_owned).ok_or("E_TYPE: actual literary role".into()))
                    .collect::<Result<Vec<_>>>()?;
                let commitment=claim["commitment"].as_str().ok_or("E_TYPE: actual literary commitment")?;
                let negative=atom["negative"].as_bool().ok_or("E_TYPE: actual literary polarity")?;
                let count=counts.entry((predicate.to_owned(),roles,commitment.to_owned(),negative)).or_default();
                *count=count.checked_add(1).ok_or("E_LIMIT: literary claim distribution")?;
            }
        }
        let claim_count=counts.values().try_fold(0u64,|sum,n|sum.checked_add(*n).ok_or("E_LIMIT: literary claim count"))?;
        let profiles=counts.into_iter().map(|((predicate,roles,commitment,negative),count)|json!({
            "predicate":predicate,"argumentRoles":roles,"commitment":commitment,"negative":negative,"count":count
        })).collect::<Vec<_>>();
        let mut result=json!({"schema":"asterion.personal-literary-observation/1","namespace":self.source.namespace(),
            "revision":self.source.revision(),"literalSha256":q["literalSha256"],"parserProgramDigest":pin,
            "state":if claim_count>0{"observed"}else{"unresolved"},"claimCount":claim_count,"profile":profiles,
            "crossWindowSemanticContinuityUnverified":readback["crossWindowSemanticContinuityUnverified"]==true,
            "independentAcceptance":false,"canonicalWrite":false});
        if let Some(book)=q.get("bookSha256"){
            let book=book.as_str().ok_or("E_TYPE: exact indexed book identity")?;
            let relationships=personal_literary_relations::profile(book,compact.as_ref(),&mut |n|b.charge(n,0))?;
            result["bookSha256"]=json!(book);
            result["relationships"]=json!(relationships);
            result["relationshipSemantics"]=json!("exact-opaque-entity-recurrence/1");
        }
        // The acquired parser's Unicode spans and complete consensus were
        // independently rechecked above. No claim identity, truth, or
        // cross-window semantics is established by this opt-in readback.
        retain_document_literal_observation(&mut result,compact,retain_literal)?;
        b.output(&result)?;Ok(result)
    }

    pub(crate) fn writing_section(&self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let manifest=&self.source.reader.manifest().manifest;
        if !self.compute||self.output_only||self.source.reader.authority()!=AuthorityState::Authorized||
            q["expected"]!=self.source.revision()||!manifest.dependencies.is_empty()||
            manifest.profile!=Some(Profile::Executable(7))||!manifest.exports.contains_key("produce/document"){
            return Err("E_PERMISSION: current self-contained Writing edition required".into())
        }
        let bytes=crate::native_program::value_bytes(q,b.limits.memory_bytes,0)?;
        let reserve=bytes.checked_mul(5).and_then(|v|v.checked_add(65536)).ok_or("E_LIMIT: writing request")?;
        let free=b.limits.memory_bytes.checked_sub(reserve).ok_or("E_RESOURCE_EXHAUSTED: Writing context")?;
        let _held=self.reserve_external(reserve)?;
        b.with_memory_cap(free,|b|{
            let state_policy=state_frontier::supports(&q["characterStatePolicy"])&&state_frontier::mode(q);
            let early_carriage=if state_policy{narrative_carriage(q,b)?}else{None};
            // Reserve room for the first actual compact state group by
            // contracting optional prose excerpts. The signed tokenizer
            // checks the exact combined byte sequence, not a fixed quota.
            // If no combined capture fits, the original base is preserved.
            let state_reserve=if let Some(carriage)=&early_carriage{
                if q.get("characterStateReplay").is_some()&&q["characterStateReplay"]["reserveDigest"].is_null(){None}else{
                    let work=b.limits.work;b.limits.work=b.work.saturating_add(work.saturating_sub(b.work)/12);
                    let result=b.with_memory_cap(b.limits.memory_bytes/4,|b|
                        state_frontier::condition(String::new(),carriage,true,None,b,|text,b|{
                            if !state_frontier::open(&q["characterStatePolicy"]){return Ok(true)}
                            let bound=self.probe_input_slots("produce/document","tokens",b)?;
                            match self.probe_text("produce/document",&serde_json::to_string(text)?,bound,true,b){
                                Ok(_)=>Ok(true),Err(e)if e.to_string().starts_with("E_BUDGET: actual native token sequence exceeds")=>Ok(false),Err(e)=>Err(e)
                            }
                        }));
                    b.limits.work=work;
                    match result{
                        Ok((text,_))if !text.is_empty()=>Some(text),Ok(_)=>None,
                        Err(error)if ["E_RESOURCE","E_BUDGET","E_LIMIT"].iter().any(|p|error.to_string().starts_with(p))=>{b.check()?;None},
                        Err(error)=>return Err(error)
                    }
                }
            }else{None};
            let reserve_digest=state_reserve.as_deref().map(sha_text);
            if let Some(replay)=q.get("characterStateReplay"){
                if replay["reserveDigest"]!=json!(reserve_digest){return Err("E_INTEGRITY: exact retained state context reservation changed".into())}
            }
            let (base,carry,earlier)=self.writing_capture(q,state_reserve.as_deref(),b)?;
            let (capture,methodology_guidance)=if q["knowledge"].as_array().is_some_and(|rows|rows.iter().any(|row|row["writtenPolicy"].is_object())){
                let bound=self.probe_input_slots("produce/document","tokens",b)?;
                methodology::condition_capture(q,base,b,|text,b|{
                    match self.probe_text("produce/document",&serde_json::to_string(text)?,bound,true,b){
                        Ok(_)=>Ok(true),
                        Err(e) if e.to_string().starts_with("E_BUDGET: actual native token sequence exceeds")=>Ok(false),
                        Err(e)=>Err(e)
                    }
                })?
            }else{(base,Value::Null)};
            let (capture,bound_preparation)=if q["sourceProcedurePreparationReplay"]["state"]=="resource-pending"{
                (capture,q["sourceProcedurePreparationReplay"].clone())
            }else if q["sourceProcedureExecution"]=="observed-native/1"&&
                q["knowledge"].as_array().into_iter().flatten().any(|row|row["authoredProcedureIntent"]["procedures"].as_array().into_iter().flatten().any(|p|p["operationBindings"].as_array().is_some_and(|v|!v.is_empty()))){
                let old=b.limits.work;
                b.limits.work=b.work.saturating_add(old.saturating_sub(b.work)/4);
                let result=b.with_memory_cap(b.limits.memory_bytes/3,|b|procedure_execution::prepare_bound(self,q,capture.clone(),b,&cancel));
                b.limits.work=old;
                match result{
                    Ok(value)=>value,
                    Err(error)if ["E_RESOURCE","E_BUDGET","E_LIMIT","E_CAPACITY"].iter().any(|p|error.to_string().starts_with(p))=>{
                        b.check()?;(capture,json!({"state":"resource-pending"}))
                    },Err(error)=>return Err(error)
                }
            }else{(capture,Value::Null)};
            if q.get("sourceProcedurePreparationReplay").is_some_and(|r|r!=&bound_preparation){
                return Err("E_INTEGRITY: exact retained bound procedure preparation changed".into())
            }
            let carriage=if state_policy{early_carriage}else{None};
            // Reserve a small independent portion of the actual graph
            // budget for compact character states BEFORE general relation
            // guidance uses the remaining learned context capacity.
            let (capture,mut character_state_receipt)=if state_policy{
                if let Some(carriage)=&carriage{
                    let work=b.limits.work;b.limits.work=b.work.saturating_add(work.saturating_sub(b.work)/10);
                    let result=b.with_memory_cap(b.limits.memory_bytes/4,|b|{
                        let bound=self.probe_input_slots("produce/document","tokens",b)?;
                        state_frontier::condition(capture.clone(),carriage,false,q.get("characterStateReplay"),b,|value,b|{
                            match self.probe_text("produce/document",&serde_json::to_string(value)?,bound,true,b){
                                Ok(_)=>Ok(true),Err(e)if e.to_string().starts_with("E_BUDGET: actual native token sequence exceeds")=>Ok(false),Err(e)=>Err(e)
                            }
                        })
                    });
                    b.limits.work=work;
                    match result{
                        Ok(v)=>v,
                        Err(error)if ["E_RESOURCE","E_BUDGET","E_LIMIT"].iter().any(|p|error.to_string().starts_with(p))=>{
                            b.check()?;(capture,json!({"schema":state_frontier::schema(&q["characterStatePolicy"]),"state":"resource-pending","qualityAccepted":false,"canonicalWrite":false}))
                        },Err(error)=>return Err(error)
                    }
                }else{(capture,Value::Null)}
            }else{(capture,Value::Null)};
            if !character_state_receipt.is_null(){character_state_receipt["reserveDigest"]=json!(reserve_digest);}
            if q.get("characterStateReplay").is_some_and(|r|r!=&character_state_receipt){return Err("E_INTEGRITY: exact retained character state context changed".into())}
            let (capture,future_receipt)=if q["plannedFuturePolicy"]=="actual-outline-intent/1"&&matches!(q["mode"].as_str(),Some("open"|"continue")){
                let old=b.limits.work;
                b.limits.work=b.work.saturating_add(old.saturating_sub(b.work)/8);
                let attempt=b.with_memory_cap(b.limits.memory_bytes/4,|b|{
                    let bound=self.probe_input_slots("produce/document","tokens",b)?;
                    future_outline::condition(capture.clone(),q,b,|value,b|{
                        match self.probe_text("produce/document",&serde_json::to_string(value)?,bound,true,b){
                            Ok(_)=>Ok(true),Err(e)if e.to_string().starts_with("E_BUDGET: actual native token sequence exceeds")=>Ok(false),Err(e)=>Err(e)
                        }
                    })
                });
                b.limits.work=old;
                match attempt{
                    Ok(v)=>v,
                    Err(e)if ["E_RESOURCE","E_BUDGET","E_LIMIT"].iter().any(|p|e.to_string().starts_with(p))=>{
                        b.check()?;(capture,json!({"schema":"asterion.writing-future-outline-context/1","state":"resource-pending","futureEventsAsserted":false,"canonicalWrite":false,"qualityAccepted":false}))
                    },Err(e)=>return Err(e)
                }
            }else{(capture,Value::Null)};
            let carriage=if state_policy{carriage}else{narrative_carriage(q,b)?};
            let (capture,agenda_receipt)=if matches!(q["manuscriptAgendaPolicy"].as_str(),Some("same-scope-questions/1"|"attributed-perspectives/2"|"scoped-event-dependencies/3"|"focused-event-recall/4"|"character-objective-recall/5"|"character-information-access/6"|"open-relational-recall/7"))&&q["mode"]=="continue"{
                if let Some(carriage)=&carriage{
                    // Optional agenda preparation cannot consume the
                    // producer's remaining working grant. Keep the exact
                    // incumbent capture when this phase cannot be admitted.
                    let old_work=b.limits.work;
                    b.limits.work=b.work.saturating_add(old_work.saturating_sub(b.work)/8);
                    let attempt=b.with_memory_cap(b.limits.memory_bytes/4,|b|{
                        let relational=q["manuscriptAgendaPolicy"]=="open-relational-recall/7";
                        let access=relational||q["manuscriptAgendaPolicy"]=="character-information-access/6";
                        let goals=access||q["manuscriptAgendaPolicy"]=="character-objective-recall/5";
                        let focused=goals||q["manuscriptAgendaPolicy"]=="focused-event-recall/4";
                        let rows=if focused{agenda::focused_questions(carriage,b)?}else if q["manuscriptAgendaPolicy"]=="scoped-event-dependencies/3"{agenda::event_questions(carriage,b)?}else if q["manuscriptAgendaPolicy"]=="attributed-perspectives/2"{agenda::combined_questions(carriage,b)?}else{agenda::questions(carriage,b)?};
                        if rows.is_empty()&&!goals{return Ok(None)}
                        let bound=self.probe_input_slots("produce/document","tokens",b)?;
                        if capture.len()as u64>b.limits.memory_bytes/2{return Err("E_RESOURCE_EXHAUSTED: retained continuity capture".into())}
                        let fits=|value:&str,b:&mut Budget<'_>|{
                            match self.probe_text("produce/document",&serde_json::to_string(value)?,bound,true,b){
                                Ok(_)=>Ok(true),
                                Err(e)if e.to_string().starts_with("E_BUDGET: actual native token sequence exceeds")=>Ok(false),
                                Err(e)=>Err(e)
                            }
                        };
                        if relational{agenda::relational_condition(capture.clone(),&rows,carriage,b,fits).map(Some)}
                        else if access{agenda::access_condition(capture.clone(),&rows,carriage,b,fits).map(Some)}
                        else if goals{agenda::goal_condition(capture.clone(),&rows,carriage,b,fits).map(Some)}
                        else if focused{agenda::focused_condition(capture.clone(),&rows,carriage,b,fits).map(Some)}
                        else{agenda::condition(capture.clone(),&rows,b,fits).map(Some)}
                    });
                    b.limits.work=old_work;
                    match attempt{
                        Ok(Some(result))=>result,Ok(None)=>(capture,Value::Null),
                        Err(error)if ["E_RESOURCE","E_BUDGET","E_LIMIT"].iter().any(|prefix|error.to_string().starts_with(prefix))=>{
                            b.check()?;(capture,json!({"schema":"asterion.writing-continuity-agenda/1","state":"resource-pending",
                                "qualityAccepted":false,"canonicalWrite":false,"outputVetoed":false}))
                        },Err(error)=>return Err(error)
                    }
                }else{(capture,Value::Null)}
            }else{(capture,Value::Null)};
            let mut inputs=json!({"captured_context":capture});
            if let Some(rules)=q.get("knowledge"){
                let mut associations=Vec::new();
                for row in rules.as_array().ok_or("E_TYPE: actual Writing Knowledge roster")?{
                    if row["relations"].is_object(){
                        let mut row=row.clone();row.as_object_mut().unwrap().remove("writtenPolicy");row.as_object_mut().unwrap().remove("writtenSourceSha256");row.as_object_mut().unwrap().remove("authoredProcedureIntent");row.as_object_mut().unwrap().remove("procedureAlternatives");
                        associations.push(row);
                    }else if row["writtenPolicy"].is_null(){return Err("E_TYPE: writing Knowledge has neither observed relations nor authored policy".into());}
                }
                if !associations.is_empty(){
                    if let Some(carriage)=&carriage{associations[0]["manuscriptNarrative"]=carriage.clone();}
                    inputs["visualKnowledge"]=json!(associations);
                }
            }
            if q["retainNarrativeSemantic"]==true{
                inputs["controls"]=json!({"retainManuscriptSemantics":true});
                let selected_vocab=inputs["visualKnowledge"].as_array().is_some_and(|rows|rows.iter().any(|row|row["relations"]["semanticMemory"]["signatures"].as_object().is_some_and(|s|!s.is_empty())));
                if !selected_vocab{if let Some(carriage)=&carriage{inputs["controls"]["manuscriptSemanticCarry"]=carriage.clone();}}
            }
            let specialist_route=&q["textSpecialistRoute"];
            if !specialist_route.is_null(){
                self.validate_text_specialist_route("E07",specialist_route,b)?;
                inputs["controls"]["textSpecialistRoute"]=specialist_route.clone();
            }
            let mut request=json!({"operation":"produce/document","seed":vec![0u8;32]});
            request["inputs"]=inputs;
            let mut observed=self.invoke_metered(&request,b,cancel.clone())?;
            if observed["namespace"]!=self.source.namespace()||observed["revision"]!=self.source.revision(){
                return Err("E_STALE: Writing changed during generation".into())
            }
            self.check_output_retention(&observed["dependencies"],"local",&cancel)?;
            if !specialist_route.is_null(){crate::native_session::text_specialists::writing_receipt(specialist_route,&observed["result"]["textSpecialistRouting"])?;}
            let mut temporal_receipt=Value::Null;
            let relational_frontier=q["temporalFrontierPolicy"]=="scoped-relational-frontier/2";
            if (relational_frontier||q["temporalFrontierPolicy"]=="scoped-transitive-repair/1")&&q["mode"]=="continue"&&methodology_guidance.is_null(){
                let before=operative::digest_metered("production-probe",&observed["result"],&mut|n|b.charge(n,0))?;
                let old=b.limits.work;let replay=q.get("temporalFrontierReplay");
                let decision=if replay.is_some_and(|r|r["state"]=="resource-pending"){
                    Ok((0,replay.unwrap().clone()))
                }else{
                    b.limits.work=b.work.saturating_add(old.saturating_sub(b.work)/8);
                    let attempt=b.with_memory_cap(b.limits.memory_bytes/4,|b|if relational_frontier{
                        temporal_frontier::choose_relational(&observed["result"],carriage.as_ref(),b)
                    }else{temporal_frontier::choose(&observed["result"],carriage.as_ref(),b)});
                    b.limits.work=old;attempt
                };
                match decision{
                    Ok((ordinal,mut receipt))=>{
                        receipt["originalOperationDigest"]=json!(before);
                        if replay.is_some_and(|r|r!=&receipt){return Err("E_INTEGRITY: retained Writing temporal frontier changed".into())}
                        if ordinal>0{observed["result"]["values"].as_array_mut().ok_or("E_INTEGRITY: actual Writing frontier")?.swap(0,ordinal);}
                        temporal_receipt=receipt;
                    },
                    Err(e)if replay.is_none()&&["E_RESOURCE","E_BUDGET","E_LIMIT"].iter().any(|p|e.to_string().starts_with(p))=>{
                        b.check()?;temporal_receipt=json!({"schema":if relational_frontier{"asterion.writing-temporal-frontier/2"}else{"asterion.writing-temporal-frontier/1"},"state":"resource-pending",
                            "selectedOrdinal":0,"originalOperationDigest":before,"qualityAccepted":false,"canonicalWrite":false});
                    },Err(e)=>return Err(e)
                }
            }
            let procedure_receipt=if q["sourceProcedureExecution"]=="observed-native/1"&&q["sourceProcedureReplay"]["state"]=="resource-pending"{
                // Preserve a previously retained baseline rather than
                // silently introducing a new successful procedure on replay.
                let pending=&q["sourceProcedureReplay"];
                if pending["schema"]!="asterion.writing-source-procedure-execution/1"||pending["qualityAccepted"]!=false||
                    pending["canonicalWrite"]!=false{return Err("E_INTEGRITY: exact procedure pending receipt".into())}
                pending.clone()
            }else if q["sourceProcedureExecution"]=="observed-native/1"{
                let old=b.limits.work;
                b.limits.work=b.work.saturating_add(old.saturating_sub(b.work)/3);
                let execution=b.with_memory_cap(b.limits.memory_bytes/3,|b|procedure_execution::execute(self,q,&request,&observed,&bound_preparation,b,&cancel));
                b.limits.work=old;
                let receipt=match execution{
                    Ok((next,receipt))=>{if let Some((value,capture))=next{observed=value;request["inputs"]["captured_context"]=json!(capture);}receipt},
                    Err(error)if ["E_RESOURCE","E_BUDGET","E_LIMIT","E_CAPACITY"].iter().any(|p|error.to_string().starts_with(p))=>{
                        b.check()?;json!({"schema":"asterion.writing-source-procedure-execution/1","state":"resource-pending","qualityAccepted":false,"canonicalWrite":false})
                    },Err(error)=>return Err(error)
                };
                if q.get("sourceProcedureReplay").is_some_and(|prior|prior!=&receipt){
                    return Err("E_INTEGRITY: exact retained procedure execution changed".into())
                }
                receipt
            }else{Value::Null};
            let base_capture=request["inputs"]["captured_context"].as_str().ok_or("E_INTEGRITY: actual Writing capture")?;
            let (observed,input_digest,retake_evidence,retake_receipt)=self.methodology_retake(q,&request,base_capture,observed,&methodology_guidance,b,&cancel)?;
            let (observed,input_digest,retake_evidence,causal_receipt)=self.causal_retake(q,&request,base_capture,observed,input_digest,&methodology_guidance,
                retake_evidence,carriage.as_ref(),b,&cancel,None)?;
            let result=&observed["result"];
            if !specialist_route.is_null(){crate::native_session::text_specialists::writing_receipt(specialist_route,&result["textSpecialistRouting"])?;}
            let first=result["values"].as_array().and_then(|a|a.first()).ok_or("E_INCOMPLETE: no finished Writing literal")?;
            let literal=text(&first["value"],"text")?;
            b.charge(literal.len()as u64*16,0)?;
            let digest=operative::digest_metered("production-probe",result,&mut |n|b.charge(n,0))?;
            let mut answer=json!({"schema":"asterion.writing-section/1","revision":self.source.revision(),
                "namespace":self.source.namespace(),"operationDigest":digest,"capturedSha256":input_digest,
                "carryBytes":[carry[0],carry[1]],"literalSha256":format!("{:x}",Sha256::digest(literal.as_bytes())),
                "text":literal,"complete":result["complete"]==true,"qualityAccepted":false,"canonicalWrite":false});
            if !specialist_route.is_null(){answer["textSpecialistRouting"]=result["textSpecialistRouting"].clone();}
            if q["retainNarrativeSemantic"]==true{
                if let Some(observation)=compact_narrative_observation(literal,&first["semanticReadback"],b)?{answer["narrativeObservation"]=observation;}
                if let Some(report)=result["semanticProduction"].get("manuscriptNarrative"){answer["narrativeConditioning"]=report.clone();}
            }
            if !agenda_receipt.is_null(){answer["narrativeAgenda"]=agenda_receipt;}
            if !character_state_receipt.is_null(){answer["characterStateContext"]=character_state_receipt;}
            if !future_receipt.is_null(){answer["futureOutlineConditioning"]=future_receipt;}
            if !temporal_receipt.is_null(){answer["temporalFrontierSelection"]=temporal_receipt;}
            if !procedure_receipt.is_null(){answer["sourceProcedureExecution"]=procedure_receipt;}
            if !bound_preparation.is_null(){answer["sourceProcedurePreparation"]=bound_preparation;}
            if let Some(receipt)=retake_receipt{answer["methodologyAdaptiveEvidence"]=receipt;}
            if let Some(receipt)=causal_receipt{answer["causalRetakeEvidence"]=receipt;}
            if !methodology_guidance.is_null(){
                let pending=||json!({"schema":"asterion.writing-methodology-observation/1","state":"resource-pending",
                    "literalSha256":answer["literalSha256"],"qualityAccepted":false,"canonicalWrite":false,"outputVetoed":false});
                let evaluation=if let Some(evidence)=retake_evidence{Ok(evidence)}else{methodology::evaluate_candidate(q,literal,&first["semanticReadback"],methodology_guidance,b)};
                let evidence=match evaluation{
                    Ok(evidence)=>{
                        let remaining=b.limits.output_bytes.saturating_sub(b.output_bytes);
                        let (_,extent)=crate::native_program::canonical_extent(&answer,b.limits.memory_bytes,0)?;
                        if crate::native_program::canonical_extent(&evidence,b.limits.memory_bytes,0).ok()
                            .and_then(|(_,n)|n.checked_add(extent)?.checked_add(64)).is_some_and(|n|n<=remaining){evidence}else{pending()}
                    },
                    Err(error) if ["E_RESOURCE_EXHAUSTED:","E_BUDGET:"].iter().any(|prefix|error.to_string().starts_with(*prefix))=>pending(),
                    Err(error)=>return Err(error),
                };
                answer["writtenMethodologyEvidence"]=evidence;
            }
            if carry[2]>0{answer["revisedContextBytes"]=json!(carry[2]);}
            if !earlier.is_empty(){answer["earlierContinuity"]=json!(earlier);}
            b.output(&answer)?;
            Ok(answer)
        })
    }
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn continuity_never_splits_unicode(){
        assert_eq!(excerpt("là",2,true),"l");
        assert_eq!(excerpt("là",2,false),"à");
        assert_eq!(excerpt("abc",5,true),"abc");
    }

    #[test]
    fn exact_anchor_keeps_unicode_and_significant_text_with_outer_whitespace(){
        assert_eq!(continuity_excerpt("  日続",1,true),"  日");
        assert_eq!(continuity_excerpt("前日  ",1,false),"日  ");
        assert_eq!(continuity_excerpt("é\u{3000}",1,false),"é\u{3000}");
        assert_eq!(continuity_excerpt("前日  ",100,false),"前日  ");
    }

    #[test]
    fn earlier_context_retains_full_evidence_when_it_fits_and_exact_suffix_when_it_does_not()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(operative::Limits::signed_construction(),&cancel);
        let passages=["first fact: café  ","second fact: 日本  "];
        let digests=passages.map(|s|format!("{:x}",Sha256::digest(s.as_bytes())));
        let rows=[(2,passages[0],digests[0].as_str()),(3,passages[1],digests[1].as_str())];
        let (full,receipts)=earlier_context("Keep all witnesses.",&rows,passages.iter().map(|s|s.len()).max().unwrap(),None,&std::collections::BTreeMap::new(),&mut budget)?;
        assert!(passages.iter().all(|source|full.contains(source)));
        for (i,pin) in receipts.iter().enumerate(){
            assert_eq!(pin["bytes"],passages[i].len());
            assert_eq!(pin["excerptSha256"],digests[i]);
        }
        let (narrow,receipts)=earlier_context("Keep all witnesses.",&rows,1,None,&std::collections::BTreeMap::new(),&mut budget)?;
        for (i,pin) in receipts.iter().enumerate(){
            let bytes=usize::try_from(pin["bytes"].as_u64().unwrap())?;
            let suffix=&passages[i][passages[i].len()-bytes..];
            assert!(!suffix.trim().is_empty()&&narrow.contains(suffix));
            assert_eq!(pin["sourceSha256"],digests[i]);
            assert_eq!(pin["excerptSha256"],format!("{:x}",Sha256::digest(suffix.as_bytes())));
        }
        Ok(())
    }
    #[test]
    fn acquired_focus_changes_actual_capture_not_only_receipt()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits::default(),&cancel);
        let source="The repeated phrase draws attention. 手紙を隠した。 The repeated phrase returns.";
        let exact="手紙を隠した。";let start=source.find(exact).unwrap();let end=start+exact.len();
        let digest=sha_text(source);
        let rows=[(2,source,digest.as_str())];
        let focus=std::collections::BTreeMap::from([(2,(start,end))]);
        let (captured,r)=earlier_context("Continue.",&rows,exact.len(),Some("repeated phrase"),&focus,&mut b)?;
        assert!(captured.contains(exact));assert_eq!(r[0]["excerptSha256"],sha_text(exact));
        let request=json!({"sectionOrdinal":4,"retrievalContinuity":true,"acquiredSpanContinuity":"acquired-context-span/2",
            "earlierContinuity":[{"section":2,"text":source,"sha256":digest,"focus":{"startByte":start,"endByte":end,"sha256":sha_text(exact)}}]});
        assert_eq!(ordered_memory(&request,&mut b)?.len(),1);
        let mut invalid=request;invalid["earlierContinuity"][0]["focus"]["startByte"]=json!(start+1);
        assert!(ordered_memory(&invalid,&mut b).is_err());
        Ok(())
    }
    #[test]
    fn automatic_memory_uses_relevant_middle_literal_with_exact_utf8_range()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits::default(),&cancel);
        let source="Ａ first unrelated scene. Héloïse found the amber compass in a drawer. More irrelevant dialogue about dinner.";
        let (offset,part)=relevant_excerpt(source,"Héloïse amber compass",35,&mut b)?;
        assert!(part.contains("amber compass"));assert_eq!(&source[offset..offset+part.len()],part);
        assert!(offset>0&&offset+part.len()<source.len());
        Ok(())
    }
    #[test]
    fn automatic_memory_uses_pairs_in_unsegmented_japanese()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits::default(),&cancel);
        let source="昨日の会議は終わった。彼女は赤い宝石を隠した。夕食を食べた。";
        let (_,part)=relevant_excerpt(source,"赤い宝石",24,&mut b)?;
        assert!(part.contains("赤い宝石"));Ok(())
    }
    #[test]
    fn automatic_memory_uses_pairs_in_thai_and_hangul()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits::default(),&cancel);
        for (source,query) in [
            ("อาหารเย็นเสร็จแล้ว เขาเก็บแผนที่ไว้ในกระเป๋า แล้วกลับบ้าน","แผนที่"),
            ("오늘저녁식사를했다. 그녀는비밀지도를숨겼다. 집으로갔다.","비밀지도")
        ]{
            let (offset,literal)=relevant_excerpt(source,query,27,&mut b)?;
            assert!(literal.contains(query));assert_eq!(&source[offset..offset+literal.len()],literal);
        }
        Ok(())
    }
    #[test]
    fn automatic_memory_matches_canonically_equivalent_words_without_rewriting_source()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits::default(),&cancel);
        let source="Unrelated introduction. He\u{301}loi\u{308}se hid the map. Irrelevant ending.";
        let (offset,literal)=relevant_excerpt(source,"Héloïse",20,&mut b)?;
        assert!(literal.contains("He\u{301}loi\u{308}se"));assert_eq!(&source[offset..offset+literal.len()],literal);Ok(())
    }

    #[test]
    fn narrative_window_carry_uses_global_unicode_positions_without_promoting_boundary_fragments()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let parser="a".repeat(64);let first="雪。";let second="The key fell.";let literal=format!("{first}{second}");
        let window=|part:&str,start:usize,byte_start:usize,left:bool,right:bool,span_start:usize,span_end:usize|{
            let span=part.chars().skip(span_start).take(span_end-span_start).collect::<String>();
            json!({"globalScalarStart":start,"globalScalarEnd":start+part.chars().count(),"globalByteStart":byte_start,"globalByteEnd":byte_start+part.len(),
                "leftBoundaryCandidate":left,"rightBoundaryCandidate":right,"observation":{"literalSha256":sha_text(part),"parserProgramDigest":parser,
                    "observerExecuted":true,"boundedSearch":{"truncated":false},"readings":[{"check":{"completeLiteralCoverage":true,
                    "claims":[{"claim":{"predicate":"test"},"literal":{"commitment":"asserted","speaker":null,"span":{"start":span_start,"end":span_end,"text":span}}}]}}]}})
        };
        let receipt=json!({"literalSha256":sha_text(&literal),"parserProgramDigest":parser,"observerExecuted":true,"windowObservations":[
            window(first,0,0,true,false,0,2),window(second,2,first.len(),false,true,4,7)]});
        let carried=compact_narrative_observation(&literal,&receipt,&mut b)?.unwrap();
        assert_eq!(carried["claims"].as_array().unwrap().len(),1);assert_eq!(carried["claims"][0]["span"],json!([6,9]));
        assert_eq!(carried["claims"][0]["spanSha256"],sha_text("key"));assert_eq!(carried["crossWindowSemanticContinuityUnverified"],true);Ok(())
    }

    #[test]
    fn exact_bridge_recovers_cross_edge_event_relation_without_double_counting()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let literal="雪。A left before B arrived. End.";
        let mut bounds=literal.char_indices().map(|(i,_)|i).collect::<Vec<_>>();bounds.push(literal.len());
        let parser="a".repeat(64);let edge=11;let final_scalar=bounds.len()-1;
        let row=|a:usize,z:usize,left:bool,right:bool,claims:Vec<Value>|json!({
            "globalScalarStart":a,"globalScalarEnd":z,"globalByteStart":bounds[a],"globalByteEnd":bounds[z],
            "leftBoundaryCandidate":left,"rightBoundaryCandidate":right,"observation":{"literalSha256":sha_text(&literal[bounds[a]..bounds[z]]),
                "parserProgramDigest":parser,"observerExecuted":true,"boundedSearch":{"truncated":false},
                "readings":[{"check":{"completeLiteralCoverage":true,"claims":claims}}]}});
        let atom=json!({"predicate":"before","scope":"chapter","negative":false,
            "arguments":[{"entity":"leave","type":"event"},{"entity":"arrive","type":"event"}]});
        let exact=json!({"claim":atom,"literal":{"commitment":"asserted","speaker":null,
            "span":{"start":1,"end":25,"text":&literal[bounds[2]..bounds[26]]}}});
        let mut bridge=row(1,final_scalar,true,true,vec![exact]);bridge["crossesScalarBoundary"]=json!(edge);bridge["crossesByteBoundary"]=json!(bounds[edge]);
        let mut readback=json!({"literalSha256":sha_text(literal),"parserProgramDigest":parser,"observerExecuted":true,
            "windowObservations":[row(0,edge,true,false,vec![]),row(edge,final_scalar,false,true,vec![])],
            "bridgeObservationPolicy":"forced-primary-source-bridges/1","bridgeObservations":[bridge]});
        let recovered=compact_narrative_observation(literal,&readback,&mut b)?.unwrap();
        assert_eq!(recovered["claims"][0]["span"],json!([2,26]));assert_eq!(recovered["crossEdgeClaimsFromSameOriginal"],1);
        assert_eq!(recovered["claims"][0]["atom"]["predicate"],"before");
        assert_eq!(recovered["claims"][0]["spanSha256"],sha_text(&literal[bounds[2]..bounds[26]]));
        readback["bridgeObservations"][0]["crossesByteBoundary"]=json!(edge);
        assert!(compact_narrative_observation(literal,&readback,&mut b).is_err());Ok(())
    }

    #[test]
    fn narrative_observation_requires_complete_consensus_and_exact_retained_source()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let literal="A found the key. B said it was lost.";
        let parser="a".repeat(64);
        let claim=|predicate:&str,start:usize,end:usize,kind:&str,speaker:Value|json!({"claim":{"predicate":predicate,"scope":"scene-one","negative":false,"arguments":[{"entity":"key","type":"object"}]},
            "literal":{"commitment":kind,"speaker":speaker,"span":{"start":start,"end":end,"text":literal.chars().skip(start).take(end-start).collect::<String>()}}});
        let shared=claim("found",0,16,"asserted",Value::Null);
        let quote=claim("lost",17,literal.chars().count(),"quoted",json!("B"));
        let other=claim("hidden",17,literal.chars().count(),"quoted",json!("B"));
        let readback=json!({"observerExecuted":true,"boundedSearch":{"truncated":false},"literalSha256":sha_text(literal),"parserProgramDigest":parser,
            "readings":[{"check":{"completeLiteralCoverage":true,"claims":[shared,quote]}},{"check":{"completeLiteralCoverage":true,"claims":[shared,other]}}]});
        let observation=compact_narrative_observation(literal,&readback,&mut b)?.unwrap();
        assert_eq!(observation["claims"].as_array().unwrap().len(),1);assert_eq!(observation["claims"][0]["atom"]["predicate"],"found");
        let q=json!({"mode":"continue","sectionOrdinal":2,"opening":literal,"previous":literal,"manuscriptSemantic":[{"section":1,"observation":observation}]});
        let carry=narrative_carriage(&q,&mut b)?.unwrap();assert_eq!(carry["sources"][0]["claims"][0]["commitment"],"asserted");
        let mut changed=q;changed["previous"]=json!("The key was never found.");assert!(narrative_carriage(&changed,&mut b).is_err());
        let mut truncated=readback;truncated["boundedSearch"]["truncated"]=json!(true);assert!(compact_narrative_observation(literal,&truncated,&mut b)?.is_none());Ok(())
    }
    #[test]
    fn document_literal_readback_is_opt_in_and_bound_to_exact_acquired_observation()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let literal="雪。The instrument remains closed.";let parser="d".repeat(64);let start=2;let end=literal.chars().count();
        let span=literal.chars().skip(start).take(end-start).collect::<String>();
        let row=json!({"observerExecuted":true,"boundedSearch":{"truncated":false},"literalSha256":sha_text(literal),"parserProgramDigest":parser,
            "readings":[{"check":{"completeLiteralCoverage":true,"claims":[{"claim":{"predicate":"open","scope":"scene","negative":true,
                "arguments":[{"entity":"instrument","type":"object"}]},"literal":{"commitment":"asserted","speaker":null,"span":{"start":start,"end":end,"text":span}}}]}}]});
        let compact=compact_narrative_observation(literal,&row,&mut b)?.unwrap();
        let base=json!({"schema":"asterion.personal-literary-observation/1","literalSha256":sha_text(literal),"parserProgramDigest":parser,
            "state":"observed","claimCount":1,"independentAcceptance":false,"canonicalWrite":false});
        let mut unchanged=base.clone();retain_document_literal_observation(&mut unchanged,Some(compact.clone()),false)?;
        assert_eq!(unchanged,base);
        let mut observed=base.clone();retain_document_literal_observation(&mut observed,Some(compact.clone()),true)?;
        assert_eq!(observed["literalObservation"],compact);assert_eq!(observed["literalObservationPolicy"],"source-bound-acquired-consensus/1");
        assert_eq!(observed["literalObservation"]["claims"][0]["span"],json!([start,end]));
        let mut stale=base.clone();stale["literalSha256"]=json!(sha_text("Changed original"));
        assert!(retain_document_literal_observation(&mut stale,Some(compact.clone()),true).is_err());
        let mut wrong_count=base.clone();wrong_count["claimCount"]=json!(2);assert!(retain_document_literal_observation(&mut wrong_count,Some(compact),true).is_err());
        let mut unknown=base;unknown["state"]=json!("unresolved");unknown["claimCount"]=json!(0);retain_document_literal_observation(&mut unknown,None,true)?;
        assert!(unknown["literalObservation"].is_null());Ok(())
    }

}
