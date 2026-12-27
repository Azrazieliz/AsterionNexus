//! Native-host equivalent of Direct Creator text preparation. Exact Unicode
//! windows, actual acquired interpretation output, and original byte locations.
//! No inferred identity, no independent acceptance, no source modification.
use crate::{operative::Budget,Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};

pub(super) fn sha(text:&str)->String{format!("{:x}",Sha256::digest(text.as_bytes()))}
pub(super) fn exact_original<'a>(native:&'a Value,root:&str,bytes:u64,b:&mut Budget<'_>)->Result<Option<&'a str>>{
    let mut matched=None;
    for observation in native["observations"].as_array().into_iter().flatten(){
        b.branch()?;let selection=&observation["selection"];
        let Some(text)=selection["text"].as_str()else{continue};
        if selection["start"]!=0||selection["units"]!="Unicode scalar positions"||text.len()as u64!=bytes{continue;}
        b.charge(bytes.div_ceil(8)+1,0)?;
        if selection["end"]!=text.chars().count()||sha(text)!=root{continue;}
        if matched.replace(text).is_some(){return Ok(None)}
    }
    Ok(matched)
}
#[derive(Clone,Copy)]pub(super) struct Window<'a>{pub start:usize,pub end:usize,pub text:&'a str,pub left:bool,pub right:bool}
pub(super) struct Windows<'a>{source:&'a str,capacity:usize,at:usize,left:bool}
impl<'a> Windows<'a>{pub(super) fn new(source:&'a str,capacity:usize)->Self{Self{source,capacity,at:0,left:true}}}
impl<'a> Iterator for Windows<'a>{type Item=Result<Window<'a>>;fn next(&mut self)->Option<Self::Item>{
    if self.at>=self.source.len(){return None;}
    let start=self.at;let left=self.left;let mut end=start;let mut sentence=None;
    for(i,ch)in self.source[start..].char_indices(){
        let extent=i+ch.len_utf8();if extent>self.capacity{break;}
        end=start+extent;if matches!(ch,'\n'|'.'|'!'|'?'|'。'|'！'|'？'){sentence=Some(end);}
    }
    if end==start{self.at=self.source.len();return Some(Err("E_RESOURCE: acquired text extent cannot represent one Unicode scalar".into()))}
    let right=end==self.source.len()||sentence.is_some();
    if end!=self.source.len(){if let Some(z)=sentence{end=z;}}
    self.at=end;self.left=right;Some(Ok(Window{start,end,text:&self.source[start..end],left,right}))
}}
pub(super) fn bridge<'a>(source:&'a str,a:Window<'a>,z:Window<'a>,capacity:usize)->Option<Window<'a>>{
    if a.end!=z.start||capacity<2{return None;}
    let suffix=|n:usize|{let mut start=a.end.saturating_sub(n).max(a.start);while start<a.end&&!source.is_char_boundary(start){start+=1}start};
    let prefix=|n:usize|{let mut end=z.start.saturating_add(n).min(z.end);while end>z.start&&!source.is_char_boundary(end){end-=1}end};
    let first=suffix(capacity/2);let end=prefix(capacity-(a.end-first));if end==z.start{return None;}
    let start=suffix(capacity-(end-z.start));if start==a.end{return None;}
    Some(Window{start,end,text:&source[start..end],left:start==a.start&&a.left,right:end==z.end&&z.right})
}
pub(super) fn schema(tokens:u64)->Result<Value>{
    if tokens<=2{return Err("E_MODEL: acquired text decoder extent".into());}
    let max=tokens.checked_mul(64).ok_or("E_LIMIT: text interpretation schema")?;
    let scalars=json!([{"type":"string","maxLength":max},{"type":"number"},{"type":"boolean"},{"type":"null"}]);
    let mut values=scalars.as_array().unwrap().clone();values.push(json!({"type":"array","maxItems":tokens,"items":{"oneOf":scalars}}));
    Ok(json!({"type":"object","minProperties":1,"maxProperties":tokens,"propertyNames":{"type":"string","minLength":1,"maxLength":max},
        "additionalProperties":{"oneOf":values}}))
}
// Exact per-window shared literal preparation. Each distinct hypothesis is
// scanned once, including overlapping matches; role and alternative aliases
// reuse that byte-coordinate index. KMP failure links avoid suffix rescans.
use std::collections::BTreeMap;
struct LiteralIndex<'a>{text:&'a str,spans:BTreeMap<String,Vec<(usize,usize)>>,work_end:u64,memory_end:u64,used:u64}
impl LiteralIndex<'_>{
    fn work(&self,b:&mut Budget<'_>,work:u64)->Result<()>{
        if b.work.checked_add(work).is_none_or(|n|n>self.work_end){return Err("E_RESOURCE_EXHAUSTED: exact literal preparation work".into())}
        b.charge(work,0)
    }
    fn memory(&mut self,n:u64)->Result<()>{
        self.used=self.used.checked_add(n).filter(|n|*n<=self.memory_end).ok_or("E_RESOURCE_EXHAUSTED: exact literal preparation memory")?;Ok(())
    }
    fn prepare(&mut self,literal:&str,b:&mut Budget<'_>)->Result<()>{
        self.work(b,literal.len()as u64+1)?;
        if self.spans.contains_key(literal){return Ok(())}
        let pattern=literal.as_bytes();
        let cost=(pattern.len()as u64).checked_mul(9).and_then(|n|n.checked_add(128)).ok_or("E_RESOURCE_EXHAUSTED: literal index extent")?;
        self.memory(cost)?;
        let mut failure=vec![0usize;pattern.len()];let mut state=0;
        for i in 1..pattern.len(){
            self.work(b,1)?;
            while state>0&&pattern[state]!=pattern[i]{self.work(b,1)?;state=failure[state-1];}
            if pattern[state]==pattern[i]{state+=1;}failure[i]=state;
        }
        state=0;let mut spans=Vec::new();let text=self.text;
        for(i,&byte)in text.as_bytes().iter().enumerate(){
            self.work(b,1)?;
            while state>0&&pattern[state]!=byte{self.work(b,1)?;state=failure[state-1];}
            if pattern[state]==byte{state+=1;}
            if state==pattern.len(){
                let end=i+1;let start=end-pattern.len();
                if !text.is_char_boundary(start)||!text.is_char_boundary(end){return Err("E_INTEGRITY: UTF-8 literal boundary".into())}
                self.memory(32)?;spans.push((start,end));state=failure[state-1];
            }
        }
        self.spans.insert(literal.to_owned(),spans);Ok(())
    }
    fn support(&mut self,value:&Value,path:&str,out:&mut Vec<Value>,b:&mut Budget<'_>,depth:u32)->Result<()>{
        if depth>b.limits.depth{return Err("E_RESOURCE_EXHAUSTED: literal nesting".into())}
        self.work(b,path.len()as u64+1)?;
        match value{
            Value::Object(m)=>for(key,v)in m{self.support(v,&format!("{path}/{}",key.replace('~',"~0").replace('/',"~1")),out,b,depth+1)?;},
            Value::Array(a)=>for(i,v)in a.iter().enumerate(){self.support(v,&format!("{path}/{i}"),out,b,depth+1)?;},
            Value::String(literal)if !literal.is_empty()=>{
                self.prepare(literal,b)?;
                let n=self.spans[literal].len()as u64;
                self.memory(n.checked_mul(path.len()as u64+256).ok_or("E_RESOURCE_EXHAUSTED: literal witness extent")?)?;
                self.work(b,n.checked_mul(path.len()as u64+1).ok_or("E_RESOURCE_EXHAUSTED: literal witness work")?)?;
                for &(start,end)in &self.spans[literal]{out.push(json!({"path":path,"startByte":start,"endByte":end}));}
            },_=>{}
        }Ok(())
    }
}
pub(super) fn alternatives_with_grant(output:&Value,text:&str,b:&mut Budget<'_>,work_end:u64,memory_end:u64)->Result<Value>{
    let mut index=LiteralIndex{text,spans:BTreeMap::new(),work_end:work_end.min(b.limits.work),memory_end:memory_end.min(b.limits.memory_bytes),used:0};
    let mut values=Vec::new();
    for row in output["values"].as_array().into_iter().flatten(){
        b.branch()?;let value=&row["value"];if value.as_object().is_none_or(|m|m.is_empty()){continue;}
        index.memory(crate::native_program::value_bytes(value,index.memory_end,0)?.saturating_add(128))?;
        let mut literal=Vec::new();index.support(value,"",&mut literal,b,0)?;
        values.push(json!({"value":value,"literalSupport":literal,"searchComplete":output["complete"]==true,"independentlyAccepted":false}));
    }
    Ok(json!(values))
}
#[cfg(test)]fn alternatives(output:&Value,text:&str,b:&mut Budget<'_>)->Result<Value>{
    let work=b.limits.work;let memory=b.limits.memory_bytes;
    alternatives_with_grant(output,text,b,work,memory)
}
#[cfg(test)]mod tests{
    use super::*;use std::sync::atomic::AtomicBool;
    #[test]fn repetitive_overlapping_literals_share_exact_work_and_keep_all_roles()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(Default::default(),&c);
        let text=format!("{}雪雪雪","a".repeat(4096));
        let output=json!({"complete":true,"values":[{"value":{"x":"aa","y":"aa","z":"雪雪"}},{"value":{"x":"aa"}}]});
        let result=alternatives(&output,&text,&mut b)?;
        assert_eq!(result[0]["literalSupport"].as_array().unwrap().len(),4095*2+2);
        assert_eq!(result[1]["literalSupport"].as_array().unwrap().len(),4095);
        assert_eq!(result[0]["literalSupport"][4095*2],json!({"path":"/z","startByte":4096,"endByte":4102}));
        // Previous suffix-based accounting alone exceeded 25 million
        // work units on the repeated aa roles; exact shared scan remains
        // proportional to original bytes and required output witnesses.
        assert!(b.work<100_000);
        let mut restricted=Budget::new(Default::default(),&c);
        let m=restricted.limits.memory_bytes;
        assert!(alternatives_with_grant(&output,&text,&mut restricted,100,m).is_err());
        Ok(())
    }
    #[test]fn only_exact_complete_utf8_original_is_eligible_for_inference()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(Default::default(),&c);let raw="雪 and 🌸";
        let native=json!({"observations":[{"selection":{"text":raw,"start":0,"end":raw.chars().count(),"units":"Unicode scalar positions"}}]});
        assert_eq!(exact_original(&native,&sha(raw),raw.len()as u64,&mut b)?,Some(raw));
        assert_eq!(exact_original(&native,&sha("different"),raw.len()as u64,&mut b)?,None);
        assert_eq!(exact_original(&native,&sha(raw),raw.len()as u64-1,&mut b)?,None);Ok(())
    }
    #[test]fn native_windows_and_bridge_keep_every_original_unicode_byte()->Result<()>{
        let raw="雪。 A very long unfamiliar sentence. 雪 later fell.";
        let pages=Windows::new(raw,17).collect::<Result<Vec<_>>>()?;
        assert_eq!(pages.iter().map(|p|p.text).collect::<String>(),raw);
        assert!(pages[0].right);for pair in pages.windows(2){let edge=bridge(raw,pair[0],pair[1],17).unwrap();assert_eq!(edge.text,&raw[edge.start..edge.end]);assert!(edge.start<pair[0].end&&edge.end>pair[0].end&&edge.end-edge.start<=17);}
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Default::default(),&cancel);
        let result=alternatives(&json!({"complete":false,"values":[{"value":{"subject":"雪"}}]}),"雪 and 雪",&mut b)?;
        assert_eq!(result[0]["literalSupport"],json!([{"path":"/subject","startByte":0,"endByte":3},{"path":"/subject","startByte":8,"endByte":11}]));
        assert_eq!(result[0]["searchComplete"],false);Ok(())
    }
}
