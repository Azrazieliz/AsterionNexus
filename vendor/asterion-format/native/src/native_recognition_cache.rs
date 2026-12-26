//! Process-authenticated, disposable fit reuse. An opaque receipt covers
//! exact producer edition, immutable source-group representation and
//! derived numerical state. No retained secret is exported or persisted;
//! after process restart a cached receipt simply causes ordinary refitting.
use super::{Budget,Result,Value,json};
use sha2::{Digest,Sha256};
use std::sync::{OnceLock,atomic::AtomicBool};
static KEY:OnceLock<[u8;32]>=OnceLock::new();
fn key()->Option<&'static [u8;32]>{
    if let Some(k)=KEY.get(){return Some(k);}
    let mut secret=[0;32];getrandom::fill(&mut secret).ok()?;
    let _=KEY.set(secret);KEY.get()
}
fn hex(bytes:&[u8])->String{bytes.iter().map(|b|format!("{b:02x}")).collect()}
pub(super) fn field(h:&mut Sha256,value:&str){h.update((value.len()as u64).to_le_bytes());h.update(value.as_bytes());}
pub(super) fn group(h:&mut Sha256,scope:&str,term:&str,source:&str,positive:bool,count:u64,x:&[f64]){
    field(h,scope);field(h,term);field(h,source);h.update([u8::from(positive)]);
    h.update(count.to_le_bytes());h.update((x.len()as u64).to_le_bytes());
    for v in x{h.update(if *v==0.{0}else{v.to_bits()}.to_le_bytes());}
}
pub(super) fn finish(h:Sha256)->String{hex(&h.finalize())}
/// Canonical structured value hashing, including equivalent exact JSON
/// integers/floats as their common binary64 value. Android's JSONObject
/// may serialize 1.0 as 1 on the round trip. Integers not exactly
/// representable as binary64 retain their exact integer spelling.
pub(super) fn wire(h:&mut Sha256,value:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.charge(1,c)?;
    match value{
        Value::Null=>h.update([0]),
        Value::Bool(v)=>h.update([1,u8::from(*v)]),
        Value::Number(v)=>{
            let wide=v.as_u64().is_some_and(|n|n>9_007_199_254_740_992)||
                v.as_i64().is_some_and(|n|n< -9_007_199_254_740_992);
            if wide{h.update([2]);let s=v.to_string();b.charge(s.len()as u64,c)?;field(h,&s);}
            else{h.update([3]);let n=v.as_f64().filter(|n|n.is_finite()).ok_or("E_NUMERIC: cached numerical state")?;
                h.update(if n==0.{0}else{n.to_bits()}.to_le_bytes());}
        }
        Value::String(v)=>{h.update([4]);b.charge(v.len()as u64,c)?;field(h,v);}
        Value::Array(v)=>{h.update([5]);h.update((v.len()as u64).to_le_bytes());for x in v{wire(h,x,b,c)?;}}
        Value::Object(v)=>{
            h.update([6]);h.update((v.len()as u64).to_le_bytes());
            // serde_json's native map is ordered in the current build.
            // Sorting explicitly also supports preserve_order builds.
            let mut keys=v.keys().collect::<Vec<_>>();keys.sort_unstable();
            for key in keys{b.charge(key.len()as u64,c)?;field(h,key);wire(h,&v[key],b,c)?;}
        }
    }Ok(())
}
fn mac(edition:&str,kind:&str,digest:&str,value:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<String>>{
    let Some(key)=key()else{return Ok(None);};
    // RFC 2104 HMAC-SHA256 with a fresh process-local 256-bit key.
    let mut ipad=[0x36;64];let mut opad=[0x5c;64];
    for(i,k)in key.iter().enumerate(){ipad[i]^=k;opad[i]^=k;}
    let mut inner=Sha256::new();inner.update(ipad);field(&mut inner,"asterion.e08-fit-cache/1");
    field(&mut inner,edition);field(&mut inner,kind);field(&mut inner,digest);wire(&mut inner,value,b,c)?;
    let mut outer=Sha256::new();outer.update(opad);outer.update(inner.finalize());Ok(Some(finish(outer)))
}
pub(super) fn receipt(edition:&str,kind:&str,digest:&str,value:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    Ok(json!({"sourceDigest":digest,"seal":mac(edition,kind,digest,value,b,c)?}))
}
pub(super) fn valid(edition:&str,kind:&str,digest:&str,value:&Value,receipt:&Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if receipt["sourceDigest"]!=digest{return Ok(false);}
    let Some(expected)=receipt["seal"].as_str().filter(|v|v.len()==64)else{return Ok(false);};
    let Some(actual)=mac(edition,kind,digest,value,b,c)?else{return Ok(false);};
    Ok(actual.bytes().zip(expected.bytes()).fold(0u8,|diff,(x,y)|diff|(x^y))==0)
}
