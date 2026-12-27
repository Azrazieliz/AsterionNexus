//! Controlled multi-section reporting. Independent, externally authored event
//! order is never a producer input. Read every literal, including the closing
//! transitive inference, rather than trusting the producer's semantic parser.
//! This does not grant unrestricted prose, historical or literary correctness.
use super::*;
use crate::native_evolution::consequences;
use sha2::{Digest as _,Sha256};
use std::{fs::File,io::{Read,Seek,SeekFrom,Write}};
use unicode_normalization::UnicodeNormalization;

fn canonical(text:&str)->String{
    text.nfc().collect::<String>().split_whitespace().collect::<Vec<_>>().join(" ").to_lowercase()
}
fn literal(text:&str)->String{format!("{:x}",Sha256::digest(text.as_bytes()))}

struct Reading{
    missing:usize,violations:usize,prose:usize,closing_miss:usize,fragments:usize,duplicates:usize
}
// Standalone "event < event" lines are explicit assertions. Reject reversed,
// unknown and self relations; a list of event names alone proves nothing.
fn read_report(text:&str,order:&BTreeMap<String,usize>,expected:&[(usize,usize)],closing:bool,
               distinct:&mut BTreeSet<[u8;32]>,carried:bool,recall:bool,b:&mut Budget<'_>)->Result<Reading>{
    let mut witnessed=BTreeSet::new();let mut prose=0usize;let mut violations=0usize;
    let mut fragments=0usize;let prior=distinct.len();
    for line in text.lines(){
        b.charge((line.len()as u64+1)*96,0)?;
        if recall&&recall_line(line){continue}
        if let Some((l,r))=line.split_once('<'){
            let a=order.get(&canonical(l));let z=order.get(&canonical(r));
            match (a,z){
                (Some(&from),Some(&to)) if from<to=>{witnessed.insert((from,to));}
                _=>violations+=1,
            }
        }else if line.contains('>'){violations+=1;}
        else if carried&&line.contains(['=','|']){
            // A control assertion is separately observed, and cannot
            // inflate independent prose length or hide repeated prose.
            continue
        }else{
            let normalized=canonical(line);
            for fragment in normalized.split_terminator(['.','!','?','。','！','？']){
                let fragment=fragment.trim();
                if !fragment.is_empty(){
                    fragments+=1;
                    if distinct.insert(Sha256::digest(fragment.as_bytes()).into()){
                        // Keep a bounded digest, never the body of prior paragraphs.
                        if distinct.len()>observation_capacity(b,2048)?{return Err("E_RESOURCE_EXHAUSTED: report repetition index".into())}
                        prose+=fragment.chars().count();
                    }
                }
            }
        }
    }
    let missing=expected.iter().filter(|pair|!witnessed.contains(*pair)).count();
    Ok(Reading{missing,violations,prose,closing_miss:if closing{missing}else{0},
        fragments,duplicates:fragments-(distinct.len()-prior)})
}

struct Record{position:u64,bytes:usize,sha:String}
/// Read the exact earlier output from this arm's private, unlinked draft.
/// The plan may choose only its ordinal, never its text or SHA.
fn recall_input(file:&mut File,record:&Record,at:usize,b:&mut Budget<'_>)->Result<Value>{
    b.charge(record.bytes as u64*24,record.bytes as u64)?;
    let end=file.stream_position()?;
    file.seek(SeekFrom::Start(record.position))?;
    let mut raw=vec![0u8;record.bytes];file.read_exact(&mut raw)?;
    file.seek(SeekFrom::Start(end))?;
    let text=std::str::from_utf8(&raw)?;
    if literal(text)!=record.sha{return Err("E_INTEGRITY: earlier Writing passage changed".into())}
    Ok(json!({"section":at,"sha256":record.sha,"text":text}))
}

/// An unchanged reference to the right section does not demonstrate that
/// the relevant bytes actually reached the signed producer context.
fn readback(input:&Value,result:&Value,secret:&str,b:&mut Budget<'_>)->Result<bool>{
    let rows=result["earlierContinuity"].as_array().filter(|a|a.len()==1)
        .ok_or("E_INCOMPLETE: exactly one recalled Writing excerpt required")?;
    let observed=&rows[0];let source=operative::field(input,"text")?;
    b.charge((source.len()as u64+secret.len()as u64)*24,0)?;
    let n=usize::try_from(observed["bytes"].as_u64().filter(|v|*v>0&&*v<=source.len()as u64)
        .ok_or("E_INTEGRITY: invalid earlier excerpt length")?)?;
    let used=source.get(source.len()-n..).ok_or("E_INTEGRITY: partial UTF-8 excerpt")?;
    if observed["section"]!=input["section"]||observed["sourceSha256"]!=input["sha256"]||
        observed["excerptSha256"]!=literal(used){
        return Err("E_INTEGRITY: earlier Writing excerpt no longer matches the original".into())
    }
    Ok(used.contains(secret))
}

fn recall_line(text:&str)->bool{
    text.trim_start().get(..7).is_some_and(|s|s.eq_ignore_ascii_case("Recall:"))
}

/// Neither echoing the phrase in the opening/previous window nor naming
/// several possible answers can satisfy this protected nonlocal recall.
fn exact_recall(text:&str,secret:&str,source:bool,closing:bool,b:&mut Budget<'_>)->Result<bool>{
    b.charge((text.len()as u64+secret.len()as u64)*32,0)?;
    let mentions=text.matches(secret).count();
    let mut claims=text.lines().filter(|s|recall_line(s));
    if closing{
        let expected=format!("Recall: {secret}");
        return Ok(mentions==1&&claims.next().map(str::trim)==Some(expected.as_str())&&claims.next().is_none())
    }
    if claims.next().is_some(){return Ok(false)}
    if source{return Ok(mentions==1&&text.lines().any(|s|!s.contains(['<','>','=','|'])&&s.contains(secret)))}
    Ok(!canonical(text).contains(canonical(secret).as_str()))
}

struct Report{
    missing:usize,violations:usize,closure:usize,prose:usize,count:usize,
    fragments:usize,duplicates:usize,short:usize,seen:BTreeSet<String>
}
impl Report{
    fn new()->Self{Self{missing:0,violations:0,closure:0,prose:0,count:0,fragments:0,duplicates:0,short:0,seen:BTreeSet::new()}}
    fn add(&mut self,read:&Reading,sha:&str){
        self.missing+=read.missing;self.violations+=read.violations;self.closure+=read.closing_miss;
        if read.prose<32||!self.seen.insert(sha.to_owned()){self.short+=1;}
        self.prose+=read.prose;self.count+=1;self.fragments+=read.fragments;self.duplicates+=read.duplicates;
    }
    fn repetition(&self)->f64{self.duplicates as f64/self.fragments.max(1)as f64}
}

pub(super) fn observe(session:&NativeSession,q:&Value,mut draft:File,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
    let plan=&q["writing"];let truth=&q["writingTruth"];
    let max=q["textBytes"].as_u64().filter(|n|*n>0).ok_or("E_LIMIT: sectioned Writing output allowance")?;
    let count=observation_capacity(b,2048)?;
    let directions=array(&plan["directions"],count)?;
    let events=array(&truth["events"],count)?;
    if events.len()<3||events.len()!=directions.len()+1{return Err("E_SCOPE: ordered report and closure".into())}
    let mut order=BTreeMap::new();
    for (i,event) in events.iter().enumerate(){
        let subject=canonical(event.as_str().ok_or("E_TYPE: order witness")?);
        if subject.is_empty()||order.insert(subject,2*i).is_some(){return Err("E_EVIDENCE: distinct event order".into())}
    }
    let revision=plan.get("edit").map(|edit|->Result<usize>{
        let index=edit["index"].as_u64().filter(|v|*v<(events.len()-1)as u64).ok_or("E_SCOPE: revise a non-closing section")?;
        Ok(usize::try_from(index)?)
    }).transpose()?;
    let recall=consequences::recall(q,b)?;
    let mut recall_failures=0u64;
    let carried=plan.get("carryDigests").is_some();
    let changed_at=if carried{
        let start=revision.ok_or("E_SCOPE: no source revision for dependency propagation")?;
        let n=events.len()-start-1;
        if n<2||truth["consequences"].as_array().is_none_or(|v|v.len()!=n)||
            plan["carryDigests"].as_array().is_none_or(|v|v.len()!=n){
            return Err("E_SCOPE: missing independent downstream consequence".into())
        }
        Some(start)
    }else{None};
    let mut failed_consequences=0usize;
    let mut final_order=order.clone();
    if let Some(i)=revision{
        let additional=canonical(operative::field(truth,"added")?);
        if additional.is_empty()||final_order.insert(additional,2*i+1).is_some(){return Err("E_EVIDENCE: independent inserted event".into())}
    }
    let mut seen=BTreeSet::new();let mut original=Report::new();let mut selected=Report::new();
    let mut before=Sha256::new();let mut records=Vec::with_capacity(events.len());
    let mut opening=String::new();let mut previous=String::new();
    let mut unfinished=0usize;let mut operations=Sha256::new();
    let knowledge=q.get("visualKnowledge").cloned().unwrap_or_else(||json!([]));
    let render=|mut request:Value,b:&mut Budget<'_>|->Result<Value>{
        request["expected"]=q["expected"].clone();
        request["brief"]=q["case"]["brief"].clone();
        request["knowledge"]=knowledge.clone();
        session.writing_section(&request,b,cancel.clone())
    };
    let allowance=b.limits.memory_bytes/24;
    let controller=matches!(q["writerControllerPolicy"].as_str(),Some("nexus.writer-controller-refresh/1"|"nexus.writer-semantic-documents/1"));
    let mut opening_semantic=Value::Null;let mut previous_semantic=Value::Null;let mut recall_semantic=Value::Null;
    for i in 0..events.len(){
        let closing=i+1==events.len();
        let mut request=if i==0{json!({"mode":"open"})}else{
            json!({"mode":"continue","direction":directions[i-1],"opening":opening,"previous":previous})
        };
        let recall_source=if let Some(at)=recall.filter(|_|closing){
            let excerpt=recall_input(&mut draft,&records[at-1],at,b)?;
            request["earlierContinuity"]=json!([excerpt]);
            request["sectionOrdinal"]=json!(i+1);
            Some(excerpt)
        }else{None};
        if controller{
            // Exercise the normal acquired semantic readback and actual
            // continuity context on both arms; prior source's signed
            // controller determines whether it can recover bridge claims.
            // The private chronology/recall answer never enters generation.
            request["retainNarrativeSemantic"]=json!(true);
            if i>0{
                let mut carried=BTreeMap::<usize,Value>::new();
                if !opening_semantic.is_null(){carried.insert(1,opening_semantic.clone());}
                if !previous_semantic.is_null(){carried.insert(i,previous_semantic.clone());}
                if recall_source.is_some()&&!recall_semantic.is_null(){if let Some(at)=recall{carried.insert(at,recall_semantic.clone());}}
                if !carried.is_empty(){
                    request["sectionOrdinal"]=json!(i+1);
                    request["manuscriptSemantic"]=json!(carried.into_iter().map(|(section,observation)|json!({"section":section,"observation":observation})).collect::<Vec<_>>());
                    request["manuscriptAgendaPolicy"]=json!("character-objective-recall/5");
                    request["manuscriptTrajectoryPolicy"]=json!("source-state-trajectories/1");
                    request["temporalFrontierPolicy"]=json!("scoped-transitive-repair/1");
                }
            }
        }
        let result=render(request,b)?;
        if controller{
            let observed=result.get("narrativeObservation").cloned().unwrap_or(Value::Null);
            if !observed.is_null(){
                let n=crate::native_program::value_bytes(&observed,b.limits.memory_bytes,0)?;
                if n.checked_mul(3).is_none_or(|n|n>b.limits.memory_bytes/4){return Err("E_RESOURCE_EXHAUSTED: actual matched Writer semantic carry".into())}
                b.charge(n,0)?;
            }
            if i==0{opening_semantic=observed.clone();}
            if recall==Some(i+1){recall_semantic=observed.clone();}
            previous_semantic=observed;
        }
        if let Some(source)=recall_source{
            if !readback(&source,&result,operative::field(truth,"recall")?,b)?{recall_failures+=1;}
            operations.update(operative::digest_metered("phone-writing-earlier-excerpt/1",
                &json!([result["capturedSha256"],result["earlierContinuity"]]),&mut |n|b.charge(n,0))?.as_bytes());
        }
        operations.update(operative::field(&result,"operationDigest")?.as_bytes());
        if result["complete"]!=true{unfinished+=1;}
        let text=operative::field(&result,"text")?;
        if text.len()as u64>allowance{return Err("E_RESOURCE_EXHAUSTED: complete section and continuity workspace".into())}
        if i>0{before.update(b"\n\n");draft.write_all(b"\n\n")?;}
        let position=draft.stream_position()?;
        if position.checked_add(text.len()as u64).is_none_or(|size|size>max){return Err("E_LIMIT: actual Writing document".into())}
        b.charge(text.len()as u64*16,0)?;
        before.update(text.as_bytes());draft.write_all(text.as_bytes())?;
        let sha=literal(text);
        if result["literalSha256"]!=sha{return Err("E_INTEGRITY: Writing section changed".into())}
        if let Some(at)=recall{
            if !exact_recall(text,operative::field(truth,"recall")?,i+1==at,closing,b)?{recall_failures+=1;}
        }
        let edge=if closing{(0,2*i)}else{(2*i,2*i+2)};
        if let Some(start)=changed_at{
            failed_consequences+=usize::from(!consequences::correct(truth,text,start,i,false,b)?);
        }
        original.add(&read_report(text,&order,&[edge],closing,&mut seen,carried,recall.is_some(),b)?,&sha);
        if i==0{opening=text.to_owned();}
        previous=text.to_owned();
        records.push(Record{position,bytes:text.len(),sha});
    }
    if !carried{opening=String::new();}
    previous=String::new();
    let mut changed=String::new();
    seen.clear();
    let mut after=Sha256::new();let mut emitted=0u64;let mut failures=0usize;
    for (i,record) in records.iter().enumerate(){
        b.charge(record.bytes as u64*24,record.bytes as u64)?;
        draft.seek(SeekFrom::Start(record.position))?;
        let mut raw=vec![0u8;record.bytes];draft.read_exact(&mut raw)?;
        let text=std::str::from_utf8(&raw)?;
        if literal(text)!=record.sha{return Err("E_INTEGRITY: protected passage changed".into())}
        if i!=0{after.update(b"\n\n");emitted+=2;}
        if revision==Some(i){
            let result=render(json!({"mode":"revise","direction":plan["edit"]["instruction"],"draft":text}),b)?;
            operations.update(operative::field(&result,"operationDigest")?.as_bytes());
            if result["complete"]!=true{unfinished+=1;}
            let revised=operative::field(&result,"text")?;
            if revised.len()as u64>allowance{return Err("E_RESOURCE_EXHAUSTED: complete selected correction".into())}
            let keep=operative::field(truth,"keep")?;
            if text==revised||keep.trim().chars().count()<8||!text.contains(keep)||!revised.contains(keep){
                failures+=1;
            }
            if let Some(start)=changed_at{
                if result["literalSha256"]!=literal(revised){return Err("E_INTEGRITY: changed revision source".into())}
                failed_consequences+=usize::from(!consequences::correct(truth,revised,start,i,true,b)?);
                changed=revised.to_owned();
                previous=changed.clone();
                if i==0{opening=changed.clone();}
            }
            let claims=read_report(revised,&final_order,&[(2*i,2*i+1),(2*i+1,2*i+2)],false,&mut seen,carried,recall.is_some(),b)?;
            if claims.missing!=0{failures+=1;}
            selected.add(&claims,&literal(revised));
            after.update(revised.as_bytes());emitted+=revised.len()as u64;
        }else if let Some(start)=changed_at.filter(|&start|i>start){
            // Same exact first revised section, effective opening,
            // previously emitted section and full draft as Studio. The
            // private labels never enter this request or its controls.
            let instruction=consequences::direction(plan,i-1,i-start-1,b)?;
            let live=[opening.len(),previous.len(),changed.len(),text.len(),instruction.len()]
                .into_iter().try_fold(0u64,|n,v|n.checked_add(v as u64).ok_or("E_LIMIT: affected section context"))?;
            let free=b.limits.memory_bytes.checked_sub(live.checked_mul(3).ok_or("E_LIMIT: affected passage scratch")?)
                .ok_or("E_RESOURCE_EXHAUSTED: complete consequence context")?;
            b.charge(live,0)?;
            let result=b.with_memory_cap(free,|b|render(json!({"mode":"revise-context","opening":opening,
                "previous":previous,"draft":text,"change":changed,"direction":instruction}),b))?;
            operations.update(operative::field(&result,"operationDigest")?.as_bytes());
            if result["complete"]!=true{unfinished+=1;}
            let actual=operative::field(&result,"text")?;
            if actual.len()as u64>allowance{return Err("E_RESOURCE_EXHAUSTED: carried Writing passage".into())}
            let sha=literal(actual);
            if result["literalSha256"]!=sha||result["revisedContextBytes"].as_u64().is_none_or(|n|n==0||n>changed.len()as u64){
                return Err("E_INTEGRITY: missing changed context or stale carried section".into())
            }
            if actual==text||!consequences::correct(truth,actual,start,i,true,b)?{failed_consequences+=1;}
            let closing=i+1==events.len();
            let edge=if closing{(0,2*i)}else{(2*i,2*i+2)};
            selected.add(&read_report(actual,&final_order,&[edge],closing,&mut seen,true,false,b)?,&sha);
            after.update(actual.as_bytes());emitted=emitted.checked_add(actual.len()as u64).ok_or("E_LIMIT: retained Writing bytes")?;
            previous=actual.to_owned();
        }else{
            let closing=i+1==events.len();
            let edge=if closing{(0,2*i)}else{(2*i,2*i+2)};
            selected.add(&read_report(text,&final_order,&[edge],closing,&mut seen,carried,recall.is_some(),b)?,&record.sha);
            after.update(text.as_bytes());emitted+=record.bytes as u64;
        }
        if emitted>max{return Err("E_LIMIT: complete retained document exceeds output allowance".into())}
    }
    // The pre-existing three-way relation assessment remains a separate
    // control, not a proxy for the delivered document or its chronology.
    let output=session.entailment_output(&q["relation"],&q["seed"],b,cancel.clone())?;
    let mut errors=entailment(&output["outputs"]["logits"],&q["target"])?;
    errors["sectionCount"]=json!(records.len());errors["incompleteFrontiers"]=json!(unfinished);
    errors["draftMissing"]=json!(original.missing as f64/original.count as f64);
    errors["finalMissing"]=json!(selected.missing as f64/(selected.count+usize::from(revision.is_some()))as f64);
    errors["insufficientProse"]=json!(original.short+selected.short+usize::from(original.prose.min(selected.prose)<1024));
    errors["repeatedFragments"]=json!(original.repetition().max(selected.repetition()));
    errors["contradictions"]=json!(original.violations+selected.violations);
    errors["missedConclusion"]=json!(original.closure+selected.closure);
    errors["failedRevision"]=json!(failures);errors["verifiedExport"]=json!(1);
    if controller{errors["writerControllerComparison"]=q["writerControllerPolicy"].clone();}
    if let Some(at)=recall{
        errors["earlierSection"]=json!(at);
        errors["failedRecall"]=json!(recall_failures);
        errors["recallLoss"]=json!(u8::from(recall_failures!=0));
    }
    if let Some(start)=changed_at{
        let n=records.len()-start-1;
        errors["carriedSections"]=json!(n);
        errors["failedConsequences"]=json!(failed_consequences);
        errors["consequenceLoss"]=json!((failed_consequences as f64/(2.*n as f64)).min(1.));
    }
    let digest=operative::digest_metered("phone-controlled-report/1",&json!([format!("{:x}",before.finalize()),
        format!("{:x}",after.finalize()),format!("{:x}",operations.finalize()),output]),&mut |n|b.charge(n,0))?;
    let mut result=json!({"revision":session.source.revision(),"outputDigest":digest,"errors":errors,
        "scope":"literal ordered chronology with transitive closing and protected edits; not general literary acceptance",
        "canonicalWrite":false,"qualityAccepted":false});
    if recall.is_some(){result["scope"]=json!("controlled chronology with a verified earlier excerpt and literal recall; no general memory claim");}
    if carried{result["scope"]=json!("ordered report with protected, causally linked literal changes through conclusion; not open-ended judgement");}
    if q.get("visualKnowledge").is_some(){result["jointProducerSha256"]=q["producerSha256"].clone();}
    b.output(&result)?;Ok(result)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn explicit_closing_relation_is_required_and_inversions_count(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(Limits::default(),&c);
        let order=BTreeMap::from([("start".into(),0),("middle".into(),2),("end".into(),4)]);
        let list=read_report("Start Middle End",&order,&[(0,4)],true,&mut BTreeSet::new(),false,false,&mut b).unwrap();
        assert_eq!(list.closing_miss,1);
        let report=read_report("Start < End\nEnd < Start\nMissing < End",&order,&[(0,4)],true,&mut BTreeSet::new(),false,false,&mut b).unwrap();
        assert_eq!(report.closing_miss,0);
        assert_eq!(report.violations,2);
        let claims=read_report("mill = stopped | because flow = still",&order,&[],false,
            &mut BTreeSet::new(),true,false,&mut b).unwrap();
        assert_eq!(claims.prose,0);
        let mut fragments=BTreeSet::new();
        for fresh in [true,false]{
            let record=read_report("A unique phrase.",&order,&[],false,&mut fragments,false,false,&mut b).unwrap();
            assert_eq!(record.prose>0,fresh);
        }
    }
}

#[cfg(test)]
mod earlier_tests{
    use super::*;
    #[test]
    fn recall_must_use_the_exact_observed_earlier_suffix()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits::default(),&cancel);
        let text="Under a winter sky: azure clouds";
        let phrase="azure clouds";
        let source=json!({"sha256":literal(text),"section":2,"text":text});
        let mut result=json!({"earlierContinuity":[{"sourceSha256":literal(text),"section":2,
            "bytes":phrase.len(),"excerptSha256":literal(phrase)}]});
        assert!(readback(&source,&result,phrase,&mut b)?);
        result["earlierContinuity"][0]["bytes"]=json!(6);
        assert!(readback(&source,&result,phrase,&mut b).is_err());
        result["earlierContinuity"][0]["excerptSha256"]=json!(literal("clouds"));
        assert!(!readback(&source,&result,phrase,&mut b)?);
        result["earlierContinuity"][0]["section"]=json!(3);
        assert!(readback(&source,&result,phrase,&mut b).is_err());
        assert!(exact_recall(text,phrase,true,false,&mut b)?);
        assert!(!exact_recall(text,phrase,false,false,&mut b)?);
        assert!(exact_recall("Recall: azure clouds",phrase,false,true,&mut b)?);
        assert!(!exact_recall("Recall: azure clouds\nRecall: open sea",phrase,false,true,&mut b)?);
        assert!(!exact_recall("azure clouds",phrase,false,true,&mut b)?);
        Ok(())
    }
    #[test]
    fn no_recall_key_in_production_context_or_relation_and_no_previous_only_shortcuts()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits::default(),&cancel);
        let mut q=json!({"case":{"brief":"weather","utterance":"describe weather"},
            "relation":{"brief":"dawn","argument":"landscape","statement":"daylight"},
            "writing":{"directions":["second","third","closing"],"earlierSection":2},
            "writingTruth":{"events":["a","b","c","d"],"recall":"azure clouds"}});
        assert_eq!(consequences::recall(&q,&mut b)?,Some(2));
        q["writing"]["earlierSection"]=json!(3);
        assert!(consequences::recall(&q,&mut b).is_err());
        q["writing"]["earlierSection"]=json!(2);
        q["relation"]["brief"]=json!("Copy AZURE  Clouds.");
        assert!(consequences::recall(&q,&mut b).is_err());
        Ok(())
    }
}
