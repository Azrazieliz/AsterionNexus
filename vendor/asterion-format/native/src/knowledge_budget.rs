//! Preflight retained JSON without serializing or cloning the value being
//! measured. Unicode lengths follow the neutral canonical encoder exactly.
use crate::Result;
use serde_json::Value;
use std::sync::atomic::{AtomicBool,Ordering};

fn take(left:&mut usize,n:usize)->Result<()>{
    *left=left.checked_sub(n).ok_or("E_LIMIT: knowledge composition bytes")?;Ok(())
}
fn string(s:&str,left:&mut usize,c:&AtomicBool)->Result<()>{
    // Canonical strings never occupy fewer bytes than their UTF-8 input.
    if s.len().checked_add(2).is_none_or(|n|n>*left){return Err("E_LIMIT: knowledge composition bytes".into());}
    take(left,2)?;
    for (i,ch) in s.chars().enumerate(){
        if i%4096==0&&c.load(Ordering::Relaxed){return Err("E_CANCELLED".into());}
        let n=match ch{
            '"'|'\\'|'\u{8}'|'\u{c}'|'\n'|'\r'|'\t'=>2,
            '\u{0}'..='\u{1f}'=>6,
            '\u{20}'..='\u{7e}'=>1,
            _=>6*ch.len_utf16(),
        };take(left,n)?;
    }Ok(())
}
fn walk(v:&Value,left:&mut usize,float:bool,null_floats:bool,c:&AtomicBool,depth:usize)->Result<()>{
    if c.load(Ordering::Relaxed){return Err("E_CANCELLED".into());}
    if depth>192{return Err("E_LIMIT: knowledge value depth".into());}
    match v{
        Value::Null=>take(left,4)?,Value::Bool(b)=>take(left,if *b{4}else{5})?,
        Value::String(s)=>string(s,left,c)?,
        Value::Number(n)=>{
            if n.is_f64(){if !float||!n.as_f64().is_some_and(f64::is_finite){return Err("E_TYPE: knowledge numerical value".into());}}
            else if !n.as_i64().is_some_and(|i|i.unsigned_abs()<=9_007_199_254_740_991){return Err("E_TYPE: knowledge integer value".into());}
            take(left,if n.is_f64()&&null_floats {4}else{n.to_string().len()})?;
        },
        Value::Array(a)=>{
            take(left,2+a.len().saturating_sub(1))?;
            for v in a{walk(v,left,float,null_floats,c,depth+1)?;}
        },
        Value::Object(m)=>{
            take(left,2+m.len().saturating_sub(1))?;
            for(k,v)in m{string(k,left,c)?;take(left,1)?;walk(v,left,float,null_floats,c,depth+1)?;}
        },
    }Ok(())
}
pub(crate) fn size(v:&Value,limit:usize,float:bool,c:&AtomicBool)->Result<usize>{
    let mut left=limit;walk(v,&mut left,float,false,c,0)?;Ok(limit-left)
}
/// Extent of the numerical evidence body, before allocating a cloned body or
/// any float sidecar. Every finite floating scalar will occupy a null slot.
pub(crate) fn null_float_size(v:&Value,limit:usize,c:&AtomicBool)->Result<usize>{
    let mut left=limit;walk(v,&mut left,true,true,c,0)?;Ok(limit-left)
}
pub(super) struct Budget<'a>{limit:usize,used:usize,cancel:&'a AtomicBool}
impl<'a> Budget<'a>{
    pub fn new(limit:usize,cancel:&'a AtomicBool)->Self{Self{limit,used:0,cancel}}
    pub fn remaining(&self)->usize{self.limit-self.used}
    pub fn charge(&mut self,v:&Value,float:bool)->Result<()>{self.used+=size(v,self.remaining(),float,self.cancel)?;Ok(())}
    pub fn replace(&mut self,old:&Value,new:&Value,float:bool)->Result<()>{
        let old=size(old,self.used,float,self.cancel)?;
        let new=size(new,self.remaining()+old,float,self.cancel)?;
        self.used=self.used-old+new;Ok(())
    }
    pub fn field(&mut self,key:&str,value:&Value,nonempty:bool,float:bool)->Result<()>{
        let mut left=self.remaining();string(key,&mut left,self.cancel)?;
        take(&mut left,1+usize::from(nonempty))?;walk(value,&mut left,float,false,self.cancel,0)?;
        self.used=self.limit-left;Ok(())
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    use serde_json::json;
    #[test]
    fn canonical_size_matches_escaped_keys_and_values_without_output_allocation(){
        let c=AtomicBool::new(false);
        for value in [json!({"é😀":"\u{7f}\n\u{0}\\\"","values":[null,true,false,-9007199254740991i64]}),json!([]),json!("plain")]{
            let size=crate::canonical(&value).unwrap().len();
            assert_eq!(super::size(&value,size,false,&c).unwrap(),size);
            assert!(super::size(&value,size-1,false,&c).is_err());
        }
        assert!(super::size(&json!(0.25),100,false,&c).is_err());
        assert_eq!(super::size(&json!(0.25),100,true,&c).unwrap(),4);
    }
}
