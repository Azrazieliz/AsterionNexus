//! Literal document ranges shared by native, Android and web interaction.
//! Offsets count Unicode scalar values in the exact retained string. They are
//! never DOM/UTF-16 offsets, normalized quotations or guessed semantic spans.
use super::Budget;
use crate::Result;
use serde::{Deserialize,Serialize};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};

#[derive(Clone,Debug,Serialize,Deserialize,PartialEq)]
#[serde(deny_unknown_fields)]
pub struct Selection {
    pub path:String,pub sha256:String,pub start:u64,pub end:u64,pub text:String,
    /// Actual overlapping native records. Their recorded uncertainty and
    /// evidence states are preserved; presence is not a truth endorsement.
    pub links:Vec<Value>,
}
struct Memory{used:u64,maximum:u64}
impl Memory{
    fn add(&mut self,bytes:u64)->Result<()>{self.used=self.used.checked_add(bytes).filter(|n|*n<=self.maximum)
        .ok_or("E_RESOURCE_EXHAUSTED: document range and semantic context memory")?;Ok(())}
    fn copy(&mut self,value:&Value,b:&mut Budget<'_>)->Result<Value>{
        let bytes=crate::native_program::value_bytes(value,self.maximum.saturating_sub(self.used),0)?;
        self.add(bytes)?;b.charge(bytes.div_ceil(16)+1,0)?;Ok(value.clone())
    }
}
pub fn body(record:&Value)->(&str,&Value){
    for key in ["payload","value","native"]{if let Some(value)=record.get(key){return(match key{"payload"=>"/payload","value"=>"/value",_=>"/native"},value);}}
    ("",record)
}
pub fn available(record:&Value)->bool{
    let(_,value)=body(record);value.is_string()||value["text"].is_string()||["blocks","paragraphs","passages"].iter()
        .any(|key|value[*key].as_array().is_some_and(|rows|rows.iter().any(|row|row["text"].is_string())))
}
fn source<'a>(record:&'a Value,path:Option<&str>)->Result<(String,&'a str)>{
    let(root,value)=body(record);
    if let Some(path)=path{
        // A string from another envelope field cannot masquerade as authored
        // text. The actual path remains subject to the caller's read lease.
        if !(path==root||path.strip_prefix(root).is_some_and(|tail|tail.starts_with('/')))||path.len()>4096{
            return Err("E_SCOPE: selected text must belong to the native content".into());
        }
        return Ok((path.into(),record.pointer(path).and_then(Value::as_str).ok_or("E_TYPE: selected native text field")?));
    }
    if let Some(text)=value.as_str(){return Ok((root.into(),text));}
    if let Some(text)=value["text"].as_str(){return Ok((format!("{root}/text"),text));}
    for key in ["blocks","paragraphs","passages"]{
        if let Some(rows)=value[key].as_array(){for(index,row)in rows.iter().enumerate(){if let Some(text)=row["text"].as_str(){return Ok((format!("{root}/{key}/{index}/text"),text));}}}
    }
    Err("E_UNAVAILABLE: actual authored text is absent".into())
}
fn hash(text:&str,b:&mut Budget<'_>)->Result<String>{
    b.charge((text.len()as u64).checked_mul(4).and_then(|n|n.checked_add(64)).ok_or("E_LIMIT: text hashing work")?,0)?;
    let mut digest=Sha256::new();for chunk in text.as_bytes().chunks(65536){b.check()?;digest.update(chunk);}Ok(format!("{:x}",digest.finalize()))
}
pub fn scalar_slice<'a>(text:&'a str,start:u64,end:u64,b:&mut Budget<'_>)->Result<&'a str>{
    if start>end{return Err("E_RANGE: reversed document range".into());}
    let mut begin=None;let mut finish=None;let mut count=0u64;
    for(index,_)in text.char_indices(){
        if count%4096==0{b.charge(4096.min(end.saturating_sub(count).saturating_add(1)),0)?;}
        if count==start{begin=Some(index);}if count==end{finish=Some(index);break;}count+=1;
    }
    if count==start&&begin.is_none(){begin=Some(text.len());}
    if count==end&&finish.is_none(){finish=Some(text.len());}
    match(begin,finish){(Some(a),Some(z))=>Ok(&text[a..z]),_=>Err("E_RANGE: selected document interval exceeds actual text".into())}
}
fn count(text:&str,b:&mut Budget<'_>)->Result<u64>{
    let mut total=0u64;for part in text.as_bytes().chunks(65536){b.charge(part.len()as u64,0)?;}
    for _ in text.chars(){if total%4096==0{b.check()?;}total=total.checked_add(1).ok_or("E_LIMIT: document scalar count")?;}Ok(total)
}
fn overlap(a:u64,z:u64,start:u64,end:u64)->bool{a<end&&start<z}
fn extent(value:&Value)->Result<(u64,u64)>{
    let start=value["start"].as_u64().ok_or("E_TYPE: native text span start")?;
    let end=value["end"].as_u64().filter(|end|*end>=start).ok_or("E_RANGE: native text span end")?;Ok((start,end))
}
fn add_link(links:&mut Vec<Value>,path:&str,kind:&str,start:u64,end:u64,record:&Value,memory:&mut Memory,b:&mut Budget<'_>)->Result<()>{
    if links.len()>=1024{return Err("E_RESOURCE_EXHAUSTED: select a narrower range for complete native context".into());}
    memory.add(4096+path.len()as u64)?;let native=memory.copy(record,b)?;
    links.try_reserve(1)?;links.push(json!({"path":path,"kind":kind,"start":start,"end":end,"native":native}));Ok(())
}
fn semantic_links(text:&str,semantic:&Value,path:&str,offset:u64,start:u64,end:u64,links:&mut Vec<Value>,
    evidence:(&str,&Value),memory:&mut Memory,b:&mut Budget<'_>)->Result<()>{
    // Both the ordinary duplex parser and long-document passages retain the
    // complete accepted readings. No inferred clause is added by this viewer.
    let readings=semantic["readings"].as_array().or_else(||semantic.as_array());
    if let Some(readings)=readings{for(index,reading)in readings.iter().enumerate(){
        let entry=reading.get("reading").or_else(||reading.get("value")).unwrap_or(reading);
        if let Some(clauses)=entry["clauses"].as_array(){for(ordinal,clause)in clauses.iter().enumerate(){b.charge(1,0)?;
            let(a,z)=extent(&clause["span"])?;let absolute_a=offset.checked_add(a).ok_or("E_LIMIT: document semantic offset")?;
            let absolute_z=offset.checked_add(z).ok_or("E_LIMIT: document semantic offset")?;
            if !overlap(absolute_a,absolute_z,start,end){continue;}
            if clause["span"]["text"].as_str()!=Some(scalar_slice(text,a,z,b)?){return Err("E_INTEGRITY: retained semantic span no longer matches authored text".into());}
            let wrapper=if reading.get("reading").is_some(){"/reading"}else if reading.get("value").is_some(){"/value"}else{""};
            let rows=if semantic.is_array(){""}else{"/readings"};
            add_link(links,&format!("{path}{rows}/{index}{wrapper}/clauses/{ordinal}"),"clause",absolute_a,absolute_z,clause,memory,b)?;
            if let Some(claims)=clause["claims"].as_array(){for claim in claims{
                b.charge(1,0)?;
                let (table,kind)=match claim["kind"].as_str(){
                    Some("source-assertion")=>("assertions","attributed-source-evidence"),
                    Some("conditional-source")=>("conclusions","conditional-source-inference"),
                    _=>continue,
                };
                let id=claim["reference"].as_str().filter(|v|!v.is_empty()&&v.len()<=256).ok_or("E_INTEGRITY: actual factual text reference")?;
                let item=evidence.1[table].get(id).ok_or("E_INTEGRITY: linked factual evidence is missing from this retained text")?;
                let token=id.replace('~',"~0").replace('/',"~1");
                add_link(links,&format!("{}/factualContext/{table}/{token}",evidence.0),kind,absolute_a,absolute_z,item,memory,b)?;
            }}
        }}
    }}Ok(())
}
fn actual_links(record:&Value,path:&str,text:&str,start:u64,end:u64,memory:&mut Memory,b:&mut Budget<'_>)->Result<Vec<Value>>{
    let(root,content)=body(record);let mut links=Vec::new();
    let evidence=(root,&content["factualContext"]);
    if path==format!("{root}/text"){
        if let Some(passages)=content["passages"].as_array(){for(index,passage)in passages.iter().enumerate(){b.charge(1,0)?;
            let(a,z)=extent(passage)?;if !overlap(a,z,start,end){continue;}
            let literal=scalar_slice(text,a,z,b)?;
            if passage["text"].as_str()!=Some(literal){return Err("E_INTEGRITY: passage correspondence disagrees with actual authored text".into());}
            let pointer=format!("{root}/passages/{index}");add_link(&mut links,&pointer,"passage",a,z,passage,memory,b)?;
            semantic_links(literal,&passage["semantic"],&format!("{pointer}/semantic"),a,start,end,&mut links,evidence,memory,b)?;
        }}
        semantic_links(text,&content["duplexSemantics"]["semantic"],&format!("{root}/duplexSemantics/semantic"),0,start,end,&mut links,evidence,memory,b)?;
    }else if let Some(parent)=path.strip_suffix("/text").and_then(|parent|record.pointer(parent).map(|value|(parent,value))){
        semantic_links(text,&parent.1["semantic"],&format!("{}/semantic",parent.0),0,start,end,&mut links,evidence,memory,b)?;
    }
    let revision_side=if path==format!("{root}/text"){Some("target")}else if path==format!("{root}/structuralRevision/originalText"){Some("source")}else{None};
    if let Some(side)=revision_side{if let Some(rows)=content["structuralRevision"]["correspondence"].as_array(){
        for(index,row)in rows.iter().enumerate(){b.charge(1,0)?;if row[side].is_null(){continue;}
            let pair=row[side].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual editorial correspondence interval")?;
            let(a,z)=(pair[0].as_u64().ok_or("E_TYPE: editorial start")?,pair[1].as_u64().ok_or("E_TYPE: editorial end")?);
            if a>z{return Err("E_RANGE: reversed editorial correspondence".into());}if !overlap(a,z,start,end){continue;}
            scalar_slice(text,a,z,b)?;
            add_link(&mut links,&format!("{root}/structuralRevision/correspondence/{index}"),
                if side=="source"{"original-revision-unit"}else{"revised-unit"},a,z,row,memory,b)?;
        }
    }}
    Ok(links)
}
pub fn select(record:&Value,path:&str,start:u64,end:u64,expected_hash:&str,expected_text:&str,b:&mut Budget<'_>)->Result<Selection>{
    if start==end||path.len()>4096{return Err("E_RANGE: select nonempty authored text".into());}
    let(path,text)=source(record,Some(path))?;let sha256=hash(text,b)?;
    if expected_hash!=sha256{return Err("E_STALE: selected document text digest changed".into());}
    let literal=scalar_slice(text,start,end,b)?;
    if literal!=expected_text{return Err("E_INTEGRITY: selected quotation differs from the native Unicode interval".into());}
    let mut memory=Memory{used:0,maximum:b.limits.memory_bytes};memory.add((literal.len()as u64).checked_mul(3).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: selected text retention")?)?;
    let links=actual_links(record,&path,text,start,end,&mut memory,b)?;
    Ok(Selection{path,sha256,start,end,text:literal.into(),links})
}
pub fn verify(record:&Value,selection:&Selection,b:&mut Budget<'_>)->Result<()>{
    let actual=select(record,&selection.path,selection.start,selection.end,&selection.sha256,&selection.text,b)?;
    if actual!=*selection{return Err("E_INTEGRITY: contextual text bindings differ from the actual retained source".into());}Ok(())
}
/// Convert independently verified whole-document or passage-local selection
/// coordinates to the exact retained revision range.
pub(crate) fn absolute_revision_range(record:&Value,selection:&Selection,b:&mut Budget<'_>)->Result<(u64,u64,Vec<Value>)>{
    verify(record,selection,b)?;
    let(root,content)=body(record);
    let whole=content["text"].as_str().ok_or("E_TYPE: actual whole retained revision document")?;
    let passages=content["passages"].as_array().ok_or("E_TYPE: actual retained revision passages")?;
    let mut bounds=(selection.path==format!("{root}/text")).then_some((selection.start,selection.end));
    if bounds.is_none(){
        for(index,passage)in passages.iter().enumerate(){b.charge(1,0)?;
            if selection.path==format!("{root}/passages/{index}/text"){
                let(a,z)=extent(passage)?;
                let start=a.checked_add(selection.start).ok_or("E_LIMIT: absolute selected text start")?;
                let end=a.checked_add(selection.end).filter(|end|*end<=z).ok_or("E_INTEGRITY: selected text lies outside its retained passage")?;
                bounds=Some((start,end));break;
            }
        }
    }
    let(start,end)=bounds.ok_or("E_SCOPE: select the full document text or an actual retained passage text field")?;
    if scalar_slice(whole,start,end,b)?!=selection.text.as_str(){return Err("E_INTEGRITY: passage selection disagrees with literal document".into());}
    let mut units=Vec::new();let mut retained=0u64;
    for passage in passages{b.charge(1,0)?;let(a,z)=extent(passage)?;
        if overlap(a,z,start,end){
            let id=super::field(passage,"id")?;
            retained=retained.checked_add(id.len()as u64+64).filter(|n|*n<=b.limits.memory_bytes/8)
                .ok_or("E_RESOURCE_EXHAUSTED: exact selected passage identities")?;
            units.try_reserve(1)?;units.push(json!(id));
        }}
    if units.is_empty(){return Err("E_SCOPE: selected text has no actual retained document unit".into());}
    Ok((start,end,units))
}
pub fn read(record:&Value,q:&Value,b:&mut Budget<'_>)->Result<Value>{
    let(path,text)=source(record,q["textPath"].as_str())?;
    let characters=count(text,b)?;let start=q["start"].as_u64().unwrap_or(0);
    let maximum=q["maximumCharacters"].as_u64().unwrap_or(8192);
    if maximum==0||maximum>65536{return Err("E_LIMIT: bounded native text page".into());}
    let end=start.checked_add(maximum).ok_or("E_LIMIT: text page overflow")?.min(characters);
    let literal=scalar_slice(text,start,end,b)?;let sha256=hash(text,b)?;
    if q.get("sha256").is_some_and(|expected|expected!=&sha256){return Err("E_STALE: document cursor digest changed".into());}
    let mut memory=Memory{used:0,maximum:b.limits.memory_bytes};memory.add((literal.len()as u64).checked_mul(3).and_then(|n|n.checked_add(16384)).ok_or("E_LIMIT: text page retention")?)?;
    let(root,content)=body(record);let structure_start=usize::try_from(q["structureAfter"].as_u64().unwrap_or(0))?;
    let structure_limit=usize::try_from(q["structureLimit"].as_u64().unwrap_or(32))?;
    if structure_limit==0||structure_limit>128{return Err("E_LIMIT: native document structure page".into());}
    let mut structure=Vec::new();let mut total=0usize;
    let key=if content["passages"].is_array()&&content["text"].is_string(){"passages"}else if content["blocks"].is_array(){"blocks"}else{"paragraphs"};
    if let Some(rows)=content[key].as_array(){total=rows.len();for(index,row)in rows.iter().enumerate().skip(structure_start).take(structure_limit){b.charge(1,0)?;
        let Some(row_text)=row["text"].as_str()else{continue;};let shared=key=="passages";
        let(a,z)=if shared{let(a,z)=extent(row)?;let full=content["text"].as_str().ok_or("E_TYPE: whole native document")?;
            if scalar_slice(full,a,z,b)?!=row_text{return Err("E_INTEGRITY: native structural navigation does not match the document".into());}(a,z)
        }else{(0,count(row_text,b)?)};
        let pointer=if shared{format!("{root}/text")}else{format!("{root}/{key}/{index}/text")};
        let title=row["title"].as_str().or_else(||row["label"].as_str()).or_else(||(row["kind"]=="heading").then_some(row_text)).unwrap_or("");
        memory.add(4096+pointer.len()as u64+title.len()as u64)?;structure.try_reserve(1)?;
        structure.push(json!({"textPath":pointer,"start":a,"end":z,"title":title,"kind":row["kind"],"id":row["id"],"index":index}));
    }}
    let next_structure=structure_start.checked_add(structure_limit).ok_or("E_LIMIT: text structure cursor")?;
    Ok(json!({"schema":"asterion.native-text/1","offsetUnit":"unicode-scalar","textPath":path,"sha256":sha256,
        "start":start,"end":end,"characters":characters,"text":literal,"next":if end<characters{Some(end)}else{None},
        "structure":structure,"structureNext":if next_structure<total{Some(next_structure)}else{None},"structureTotal":total}))
}

#[cfg(test)]
mod tests{
    use super::*;use crate::operative::Limits;use std::sync::atomic::AtomicBool;
    #[test]
    fn unicode_range_is_literal_and_cannot_substitute_utf16_or_normalized_quotes(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let record=json!({"payload":{"text":"A🦉e\u{301}日\r\nZ"}});let page=read(&record,&json!({"maximumCharacters":4}),&mut b).unwrap();
        assert_eq!(page["text"],"A🦉e\u{301}");assert_eq!(page["end"],4);assert_eq!(page["characters"],8);
        let selection=select(&record,"/payload/text",1,4,page["sha256"].as_str().unwrap(),"🦉e\u{301}",&mut b).unwrap();
        verify(&record,&selection,&mut b).unwrap();
        assert!(select(&record,"/payload/text",1,5,&selection.sha256,"🦉e\u{301}",&mut b).is_err());
        assert!(select(&record,"/payload/text",1,4,&selection.sha256,"🦉é",&mut b).is_err());
    }
    #[test]
    fn actual_semantic_context_is_preserved_and_injected_claims_or_stale_text_fail(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let record=json!({"payload":{"text":"雨が降る。","passages":[{"id":"p1","start":0,"end":5,"text":"雨が降る。",
            "semantic":{"readings":[{"reading":{"clauses":[{"span":{"start":0,"end":5,"text":"雨が降る。"},"commitment":"hypothetical","claims":[]}]}}]}}]}});
        let page=read(&record,&json!({}),&mut b).unwrap();let selected=select(&record,"/payload/text",0,2,page["sha256"].as_str().unwrap(),"雨が",&mut b).unwrap();
        assert_eq!(selected.links.len(),2);assert_eq!(selected.links[1]["native"]["commitment"],"hypothetical");
        let mut forged=selected.clone();forged.links[1]["native"]["commitment"]=json!("asserted");assert!(verify(&record,&forged,&mut b).is_err());
        let mut changed=record;changed["payload"]["text"]=json!("晴れている。");assert!(verify(&changed,&selected,&mut b).is_err());
    }
    #[test]
    fn passage_selection_rebases_and_source_assertions_link_exact_retained_evidence(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let record=json!({"payload":{"text":"Old\n\n新雪","passages":[{"id":"a","start":0,"end":3,"text":"Old"},
            {"id":"b","start":5,"end":7,"text":"新雪","semantic":{"readings":[{"reading":{"clauses":[{
                "span":{"start":0,"end":2,"text":"新雪"},"commitment":"asserted","claims":[{"kind":"source-assertion","reference":"literal/ref"}]
            }]}}]}}],"factualContext":{"assertions":{"literal/ref":{"anchor":{"sha256":"observed"},"origin":"parser-observation-not-world-fact"}}}}});
        let path="/payload/passages/1/text";let page=read(&record,&json!({"textPath":path}),&mut b).unwrap();
        let selection=select(&record,path,1,2,page["sha256"].as_str().unwrap(),"雪",&mut b).unwrap();
        assert_eq!(absolute_revision_range(&record,&selection,&mut b).unwrap(),(6,7,vec![json!("b")]));
        assert_eq!(selection.links[1]["path"],"/payload/factualContext/assertions/literal~1ref");
        assert_eq!(selection.links[1]["kind"],"attributed-source-evidence");
        let mut stale=record;stale["payload"]["text"]=json!("Old\n\n新月");
        assert!(absolute_revision_range(&stale,&selection,&mut b).is_err());
    }
    #[test]
    fn text_pages_obey_work_memory_and_cancellation(){
        let record=json!({"payload":{"text":"Actual retained text."}});let cancel=AtomicBool::new(false);
        let mut limits=Limits::default();limits.work=1;assert!(read(&record,&json!({}),&mut Budget::new(limits,&cancel)).is_err());
        let mut limits=Limits::default();limits.memory_bytes=128;assert!(read(&record,&json!({}),&mut Budget::new(limits,&cancel)).is_err());
        cancel.store(true,std::sync::atomic::Ordering::Release);assert!(read(&record,&json!({}),&mut Budget::new(Limits::default(),&cancel)).is_err());
    }
}
