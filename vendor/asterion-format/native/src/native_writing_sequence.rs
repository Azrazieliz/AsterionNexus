//! One signed Writing operation per ordered section. This path is used by
//! ordinary Studio and by private observation. It never consumes an answer
//! key, semantic judgement or observation. It cannot write a document.
use super::*;
use sha2::{Digest as _,Sha256};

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
fn continuity_excerpt(s:&str,n:usize,opening:bool)->&str{
    if n>=s.len(){return s}
    let trimmed=if opening{s.trim_start()}else{s.trim_end()};
    let visible=if opening{trimmed.chars().next()}else{trimmed.chars().next_back()};
    let minimum=s.len()-trimmed.len()+visible.map_or(0,char::len_utf8);
    excerpt(s,n.max(minimum),opening)
}

fn earlier_context(brief:&str,memory:&[(u64,&str,&str)],keep:usize,b:&mut Budget<'_>)->Result<(String,Vec<Value>)>{
    if memory.is_empty(){return Ok((brief.to_owned(),Vec::new()))}
    let mut prefix=format!("{brief}\nEarlier passages:");
    let mut observed=Vec::new();
    for (ordinal,source,digest) in memory{
        b.charge(source.len() as u64,0)?;
        let passage=continuity_excerpt(source,keep,false);
        if passage.trim().is_empty(){return Err("E_CAPACITY: no room for all chosen Writing passages".into())}
        prefix.push_str(&format!("\nSection {ordinal}:\n{passage}"));
        observed.push(json!({"section":ordinal,"sourceSha256":digest,"bytes":passage.len(),
            "excerptSha256":format!("{:x}",Sha256::digest(passage.as_bytes()))}));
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
        if row.as_object().map_or(0,|obj|obj.len())!=3 {return Err("E_TYPE: earlier Writing passage fields".into())}
        let ordinal=row["section"].as_u64().ok_or("E_TYPE: earlier Writing ordinal")?;
        let source=text(row,"text")?;
        let digest=text(row,"sha256")?;
        b.charge(source.len() as u64,0)?;
        if ordinal<=last||ordinal>=section-1||format!("{:x}",Sha256::digest(source.as_bytes()))!=digest{
            return Err("E_PERMISSION: unordered, duplicate or unbound Writing passage".into())
        }
        last=ordinal;
        ordered.push((ordinal,source,digest));
    }
    Ok(ordered)
}
impl NativeSession{
    // Keep the complete owner's brief, directions, and replacement target.
    // Only the explicitly identified continuity excerpts may contract.
    fn writing_capture(&self,q:&Value,b:&mut Budget<'_>)->Result<(String,[usize;3],Vec<Value>)>{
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
        let memory=ordered_memory(q,b)?;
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
        // Only continuity excerpts may shrink. The actual section being
        // revised, its directive and the owner's brief are never truncated.
        let mut keep=opening.len().max(previous.len()).max(revised.map_or(0,|(change,_)|change.len()))
            .max(memory.iter().map(|(_,source,_)|source.len()).max().unwrap_or(0));
        // Try all chosen passages intact before the existing contraction
        // schedule. This preserves an approved detail when the signed
        // tokenizer has space, even with multiple earlier passages.
        let mut try_all=memory.len()>1;
        while keep!=0{
            let workload=[opening.len(),previous.len(),brief.len(),direction.len(),
                revised.map_or(0,|(change,_)|change.len()),revised.map_or(0,|(_,draft)|draft.len())]
                .into_iter().try_fold(0u64,|used,n|used.checked_add(n as u64).ok_or("E_LIMIT: Writing context"))?;
            b.charge(workload,0)?;
            let start=continuity_excerpt(opening,keep,true);
            let end=continuity_excerpt(previous,keep,false);
            let keep_each=if try_all{keep}else{keep.checked_div(memory.len()).unwrap_or(keep)};
            let (prefix,observed)=earlier_context(brief,&memory,keep_each,b)?;
            let (capture,change_len)=if let Some((change,draft))=revised{
                let carry=continuity_excerpt(change,keep,false);
                (format!("{prefix}\nOpening:\n{start}\nPrevious:\n{end}\nRevised source section:\n{carry}\nRevise: {direction}\nSection:\n{draft}"),carry.len())
            }else if opening==previous&&start==end{
                (format!("{prefix}\nPrevious:\n{end}\nContinue: {direction}"),0)
            }else{(format!("{prefix}\nOpening:\n{start}\nLast:\n{end}\nContinue: {direction}"),0)};
            if fit(&capture,b)?{return Ok((capture,[start.len(),end.len(),change_len],observed))}
            if try_all{try_all=false;}else{keep/=2;}
        }
        if revised.is_some(){return Err("E_CAPACITY: the complete section and its revised continuity do not fit".into());}
        Err("E_CAPACITY: no room for both continuity excerpts and the full new direction".into())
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
            let (capture,carry,earlier)=self.writing_capture(q,b)?;
            let input_digest=format!("{:x}",Sha256::digest(capture.as_bytes()));
            let mut inputs=json!({"captured_context":capture});
            if let Some(rules)=q.get("knowledge"){
                if !rules.as_array().ok_or("E_TYPE: Writing relations")?.is_empty(){inputs["visualKnowledge"]=rules.clone();}
            }
            let mut request=json!({"operation":"produce/document","seed":vec![0u8;32]});
            request["inputs"]=inputs;
            let observed=self.invoke_metered(&request,b,cancel.clone())?;
            if observed["namespace"]!=self.source.namespace()||observed["revision"]!=self.source.revision(){
                return Err("E_STALE: Writing changed during generation".into())
            }
            self.check_output_retention(&observed["dependencies"],"local",&cancel)?;
            let result=&observed["result"];
            let first=result["values"].as_array().and_then(|a|a.first()).ok_or("E_INCOMPLETE: no finished Writing literal")?;
            let literal=text(&first["value"],"text")?;
            b.charge(literal.len()as u64*16,0)?;
            let digest=operative::digest_metered("production-probe",result,&mut |n|b.charge(n,0))?;
            let mut answer=json!({"schema":"asterion.writing-section/1","revision":self.source.revision(),
                "namespace":self.source.namespace(),"operationDigest":digest,"capturedSha256":input_digest,
                "carryBytes":[carry[0],carry[1]],"literalSha256":format!("{:x}",Sha256::digest(literal.as_bytes())),
                "text":literal,"complete":result["complete"]==true,"qualityAccepted":false,"canonicalWrite":false});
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
        let (full,receipts)=earlier_context("Keep all witnesses.",&rows,passages.iter().map(|s|s.len()).max().unwrap(),&mut budget)?;
        assert!(passages.iter().all(|source|full.contains(source)));
        for (i,pin) in receipts.iter().enumerate(){
            assert_eq!(pin["bytes"],passages[i].len());
            assert_eq!(pin["excerptSha256"],digests[i]);
        }
        let (narrow,receipts)=earlier_context("Keep all witnesses.",&rows,1,&mut budget)?;
        for (i,pin) in receipts.iter().enumerate(){
            let bytes=usize::try_from(pin["bytes"].as_u64().unwrap())?;
            let suffix=&passages[i][passages[i].len()-bytes..];
            assert!(!suffix.trim().is_empty()&&narrow.contains(suffix));
            assert_eq!(pin["sourceSha256"],digests[i]);
            assert_eq!(pin["excerptSha256"],format!("{:x}",Sha256::digest(suffix.as_bytes())));
        }
        Ok(())
    }
}
