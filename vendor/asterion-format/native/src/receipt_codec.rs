//! Lossless evidence storage for runtime JSON containing finite IEEE-754 values.
//! The neutral canonical format stays unchanged. Ordinary integer-only receipts
//! remain byte-for-byte identical; typed numerical receipts use an explicit codec.
use crate::{knowledge::memory_budget, Result};
use serde_json::{json, Map, Number, Value};
use std::sync::atomic::{AtomicBool,Ordering};

const CODEC: &str = "canonical-json-f64/1";
fn check(cancel:&AtomicBool)->Result<()> {
    if cancel.load(Ordering::Relaxed) {Err("E_CANCELLED".into())} else {Ok(())}
}

/// Canonical scalar order, without cloning values or keys. The containing JSON
/// extent is checked before this traversal allocates its sorted key references.
fn visit<F>(value:&Value,ordinal:&mut u64,depth:usize,cancel:&AtomicBool,scalar:&mut F)->Result<()>
where F:FnMut(&Value,u64)->Result<()> {
    check(cancel)?;
    if depth>192 {return Err("E_LIMIT: numerical receipt depth".into());}
    match value {
        Value::Array(values)=>for v in values {visit(v,ordinal,depth+1,cancel,scalar)?;},
        Value::Object(map)=>{
            let mut keys=map.keys().collect::<Vec<_>>();
            keys.sort_by(|a,b|a.encode_utf16().cmp(b.encode_utf16()));
            check(cancel)?;
            for key in keys {visit(&map[key],ordinal,depth+1,cancel,scalar)?;}
        },
        _=>{
            scalar(value,*ordinal)?;
            *ordinal=ordinal.checked_add(1).filter(|n|*n<=9_007_199_254_740_991)
                .ok_or("E_LIMIT: receipt extent")?;
        },
    }
    check(cancel)
}
fn walk<F>(value:&mut Value,ordinal:&mut u64,depth:usize,cancel:&AtomicBool,scalar:&mut F)->Result<()>
where F:FnMut(&mut Value,u64)->Result<()> {
    check(cancel)?;
    if depth>192 {return Err("E_LIMIT: numerical receipt depth".into());}
    match value {
        Value::Array(values)=>for v in values {walk(v,ordinal,depth+1,cancel,scalar)?;},
        Value::Object(map)=>{
            let mut keys=map.keys().cloned().collect::<Vec<_>>();
            keys.sort_by(|a,b|a.encode_utf16().cmp(b.encode_utf16()));
            check(cancel)?;
            for key in keys {walk(map.get_mut(&key).ok_or("E_EVIDENCE: receipt key")?,ordinal,depth+1,cancel,scalar)?;}
        },
        _=>{scalar(value,*ordinal)?;*ordinal=ordinal.checked_add(1).ok_or("E_LIMIT: receipt extent")?;},
    }
    check(cancel)
}
fn add_extent(bytes:&mut usize,n:usize,limit:usize)->Result<()> {
    *bytes=bytes.checked_add(n).filter(|n|*n<=limit).ok_or("E_LIMIT: numerical receipt encoding")?;Ok(())
}
fn preflight(value:&Value,limit:usize,cancel:&AtomicBool)->Result<(usize,usize)> {
    // First bound all metadata and the null-substituted body without allocating
    // output, then count the exact ordinal-dependent sidecar bytes.
    let mut bytes=memory_budget::null_float_size(value,limit,cancel)?;
    let mut floats=0usize;
    visit(value,&mut 0,0,cancel,&mut |value,ordinal| {
        if value.is_f64() {
            // {"body":BODY,"f64":[PAIRS]} contributes 16 wrapper bytes and
            // two array delimiters. A pair has 21 fixed bytes plus its ordinal.
            if floats==0 {add_extent(&mut bytes,18,limit)?;}
            let digits=if ordinal==0 {1}else{ordinal.ilog10()as usize+1};
            add_extent(&mut bytes,21+digits+usize::from(floats>0),limit)?;
            floats+=1;
        }
        Ok(())
    })?;
    Ok((bytes,floats))
}

/// A separate encoding discriminator prevents collisions with authored JSON
/// that happens to contain codec-like keys or strings. Nulls remain distinct.
/// No body clone or sidecar allocation occurs until the exact encoded extent
/// fits the current host grant. The limit covers JSON content, not process RSS.
pub(crate) fn encode(value:&Value,limit:usize,cancel:&AtomicBool)->Result<(Value,Option<&'static str>)> {
    let (_,count)=preflight(value,limit,cancel)?;
    check(cancel)?;
    let mut body=value.clone();
    check(cancel)?;
    if count==0 {return Ok((body,None));}
    let mut floats=Vec::with_capacity(count);
    walk(&mut body,&mut 0,0,cancel,&mut |v,ordinal| {
        if v.is_f64() {
            let f=v.as_f64().filter(|f|f.is_finite()).ok_or("E_TYPE: nonfinite numerical receipt")?;
            floats.push(json!([ordinal,format!("{:016x}",f.to_bits())]));
            *v=Value::Null;
        }
        Ok(())
    })?;
    let mut encoded=Map::new();
    encoded.insert("body".into(),body);
    encoded.insert("f64".into(),Value::Array(floats));
    check(cancel)?;
    Ok((Value::Object(encoded),Some(CODEC)))
}
fn slot(value:&Value)->Result<(u64,f64)> {
    let pair=value.as_array().filter(|p|p.len()==2).ok_or("E_EVIDENCE: numerical receipt slot")?;
    let index=pair[0].as_u64().ok_or("E_EVIDENCE: numerical receipt ordinal")?;
    let hex=pair[1].as_str().filter(|s|s.len()==16&&s.bytes().all(|c|c.is_ascii_digit()||(b'a'..=b'f').contains(&c)))
        .ok_or("E_EVIDENCE: numerical bit pattern")?;
    let number=f64::from_bits(u64::from_str_radix(hex,16)?);
    if !number.is_finite() {return Err("E_EVIDENCE: nonfinite receipt slot".into());}
    Ok((index,number))
}
pub(crate) fn decode(value:&Value,encoding:Option<&str>,limit:usize,cancel:&AtomicBool)->Result<Value> {
    check(cancel)?;
    let Some(encoding)=encoding else {
        memory_budget::size(value,limit,false,cancel)?;
        let decoded=value.clone();check(cancel)?;return Ok(decoded);
    };
    if encoding!=CODEC||value.as_object().is_none_or(|m|m.len()!=2||!m.contains_key("body")||!m.contains_key("f64")) {
        return Err("E_CAPABILITY: numerical receipt encoding".into());
    }
    memory_budget::size(value,limit,false,cancel)?;
    let floats=value["f64"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: numerical receipt slots")?;
    let mut previous=None;
    for pair in floats {
        check(cancel)?;
        let(index,_)=slot(pair)?;
        if previous.is_some_and(|p|index<=p) {return Err("E_EVIDENCE: duplicate or unordered numerical slots".into());}
        previous=Some(index);
    }
    // Validate every replacement against the borrowed body before cloning it.
    // The existing sidecar stays borrowed; no second slot vector is allocated.
    let mut at=0;
    visit(&value["body"],&mut 0,0,cancel,&mut |v,ordinal| {
        if floats.get(at).is_some_and(|pair|pair[0].as_u64()==Some(ordinal)) {
            if !v.is_null() {return Err("E_EVIDENCE: numerical slot replaces non-null content".into());}
            at+=1;
        }
        Ok(())
    })?;
    if at!=floats.len() {return Err("E_EVIDENCE: numerical slot outside receipt".into());}
    check(cancel)?;
    let mut body=value["body"].clone();let mut at=0;
    walk(&mut body,&mut 0,0,cancel,&mut |v,ordinal| {
        if floats.get(at).is_some_and(|pair|pair[0].as_u64()==Some(ordinal)) {
            let(_,number)=slot(&floats[at])?;
            *v=Value::Number(Number::from_f64(number).ok_or("E_EVIDENCE: numerical slot")?);at+=1;
        }
        Ok(())
    })?;
    check(cancel)?;
    Ok(body)
}

#[cfg(test)]
mod tests {
    use super::*;
    const LIMIT:usize=8<<20;
    #[test]
    fn exact_float_bits_nulls_authored_tags_and_legacy_receipts_are_distinct() {
        let c=AtomicBool::new(false);
        let original=json!({"zero":-0.0,"numbers":[0.1,2.0,null,7],"tag":{"body":null,"f64":[[0,"8000000000000000"]]}});
        let(encoded,kind)=encode(&original,LIMIT,&c).unwrap();
        let exact=crate::canonical(&encoded).unwrap().len();
        assert_eq!(preflight(&original,LIMIT,&c).unwrap().0,exact);
        assert_eq!(encode(&original,exact,&c).unwrap(),(encoded.clone(),kind));
        assert!(encode(&original,exact-1,&c).is_err());
        let decoded=decode(&encoded,kind,LIMIT,&c).unwrap();
        assert_eq!(decoded["zero"].as_f64().unwrap().to_bits(),(-0.0f64).to_bits());
        assert_eq!(encode(&decoded,LIMIT,&c).unwrap(),(encoded,kind));
        assert_eq!(decoded["tag"],original["tag"]);assert!(decoded["numbers"][2].is_null());
        let legacy=json!({"result":[7,true,null,"ordinary"]});
        assert_eq!(encode(&legacy,LIMIT,&c).unwrap(),(legacy.clone(),None));
        assert_eq!(decode(&legacy,None,LIMIT,&c).unwrap(),legacy);
    }
    #[test]
    fn malformed_numerical_evidence_is_rejected() {
        let c=AtomicBool::new(false);
        for value in [json!({"body":null,"f64":[[0,"7ff0000000000000"]]}),
            json!({"body":7,"f64":[[0,"3ff0000000000000"]]}),
            json!({"body":null,"f64":[[1,"3ff0000000000000"]]}),
            json!({"body":[null,null],"f64":[[0,"3ff0000000000000"],[0,"3ff0000000000000"]]})] {
            assert!(decode(&value,Some(CODEC),LIMIT,&c).is_err());
        }
        assert!(encode(&json!(u64::MAX),LIMIT,&c).is_err());
    }
    #[test]
    fn oversized_float_sidecars_and_cancellation_stop_before_encoding_or_decoding() {
        let c=AtomicBool::new(false);
        let floats=json!(vec![0.0;4096]);
        // The 20,481-byte null body fits, but its exact scalar sidecar does not.
        assert_eq!(memory_budget::null_float_size(&floats,32_768,&c).unwrap(),20_481);
        assert!(encode(&floats,32_768,&c).unwrap_err().to_string().contains("E_LIMIT: numerical receipt encoding"));
        let(encoded,kind)=encode(&floats,LIMIT,&c).unwrap();
        assert!(decode(&encoded,kind,32_768,&c).unwrap_err().to_string().contains("E_LIMIT"));
        c.store(true,Ordering::Relaxed);
        assert!(encode(&floats,LIMIT,&c).unwrap_err().to_string().contains("E_CANCELLED"));
        assert!(decode(&encoded,kind,LIMIT,&c).unwrap_err().to_string().contains("E_CANCELLED"));
        // Cancellation raised while traversing an already admitted value is
        // observed before the next scalar or successful traversal return.
        c.store(false,Ordering::Relaxed);
        let error=visit(&floats,&mut 0,0,&c,&mut |_,ordinal| {
            if ordinal==100 {c.store(true,Ordering::Relaxed);}Ok(())
        }).unwrap_err().to_string();
        assert!(error.contains("E_CANCELLED"));
    }
}
