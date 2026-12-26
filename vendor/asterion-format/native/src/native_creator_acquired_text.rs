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
fn support(value:&Value,path:&str,text:&str,out:&mut Vec<Value>,b:&mut Budget<'_>)->Result<()>{
    b.charge(path.len()as u64+1,0)?;match value{
        Value::Object(m)=>for(key,v)in m{support(v,&format!("{path}/{}",key.replace('~',"~0").replace('/',"~1")),text,out,b)?;},
        Value::Array(a)=>for(i,v)in a.iter().enumerate(){support(v,&format!("{path}/{i}"),text,out,b)?;},
        Value::String(literal)if !literal.is_empty()=>{
            // Every possible exact original occurrence, including overlapping
            // matches. No semantic source assertion is inferred by matching.
            let mut cursor=0usize;
            loop{
                b.charge(text.len().saturating_sub(cursor)as u64+1,0)?;
                let Some(found)=text[cursor..].find(literal)else{break};let start=cursor+found;let end=start+literal.len();
                out.push(json!({"path":path,"startByte":start,"endByte":end}));
                cursor=start+text[start..].chars().next().unwrap().len_utf8();
            }
        },_=>{}
    }Ok(())
}
pub(super) fn alternatives(output:&Value,text:&str,b:&mut Budget<'_>)->Result<Value>{
    let mut values=Vec::new();
    for row in output["values"].as_array().into_iter().flatten(){
        b.branch()?;let value=&row["value"];if value.as_object().is_none_or(|m|m.is_empty()){continue;}
        let mut literal=Vec::new();support(value,"",text,&mut literal,b)?;
        values.push(json!({"value":value,"literalSupport":literal,"searchComplete":output["complete"]==true,"independentlyAccepted":false}));
    }
    Ok(json!(values))
}
#[cfg(test)]mod tests{
    use super::*;use std::sync::atomic::AtomicBool;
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
