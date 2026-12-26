//! Bounded reusable noninvertible acoustic observations. No original audio,
//! score or derived teacher-forcing tensors are retained. The live caller
//! must independently admit the original and its remember/learn authority.
use crate::Result;
use serde_json::Value;
use sha2::{Digest,Sha256};
use std::{collections::BTreeMap,sync::{Mutex,OnceLock}};
type Key=[u8;32];
struct Row{source:String,value:Value,bytes:u64,clock:u64}
#[derive(Default)]struct Cache{rows:BTreeMap<Key,Row>,bytes:u64,clock:u64}
impl Cache{
    fn trim(&mut self,maximum:u64){while self.bytes>maximum{
        let Some(key)=self.rows.iter().min_by_key(|(_,r)|r.clock).map(|(k,_)|*k)else{self.bytes=0;break;};
        if let Some(row)=self.rows.remove(&key){self.bytes=self.bytes.saturating_sub(row.bytes)}
    }}
    fn revoke(&mut self,source:&str){self.rows.retain(|_,r|{if r.source==source{self.bytes=self.bytes.saturating_sub(r.bytes);false}else{true}})}
}
static CACHE:OnceLock<Mutex<Cache>>=OnceLock::new();
fn cache()->&'static Mutex<Cache>{CACHE.get_or_init(||Mutex::new(Cache::default()))}
/// Exact float bits and valid support, not a feature hash. An original can
/// have several different scale/visit windows; only the same actual numeric
/// input can reuse an observation. All scope strings are length delimited.
pub(super) fn key(scope:&[&str],shape:&[usize],rate:usize,mono:bool,media:&[f32],valid:&[f32],charge:&dyn Fn(u64)->Result<()>)->Result<Key>{
    let mut h=Sha256::new();h.update(b"asterion.noninvertible-acoustic-observation/1");
    for value in scope{charge(value.len()as u64)?;h.update((value.len()as u64).to_le_bytes());h.update(value.as_bytes());}
    h.update((shape.len()as u64).to_le_bytes());for axis in shape{h.update((*axis as u64).to_le_bytes());}h.update((rate as u64).to_le_bytes());h.update([u8::from(mono)]);
    for values in [media,valid]{h.update((values.len()as u64).to_le_bytes());for block in values.chunks(4096){charge(block.len()as u64)?;for v in block{h.update(v.to_bits().to_le_bytes());}}}
    Ok(h.finalize().into())
}
pub(super) fn revoke(source:&str){if let Ok(mut c)=cache().lock(){c.revoke(source)}}
pub(super) fn get(key:&Key,maximum:u64)->Option<(Value,u64)>{
    let mut c=cache().lock().ok()?;c.trim(maximum);c.clock=c.clock.saturating_add(1);let tick=c.clock;
    c.rows.get_mut(key).map(|row|{row.clock=tick;(row.value.clone(),row.bytes)})
}
pub(super) fn insert(key:Key,source:&str,value:&Value,reported_bytes:u64,maximum:u64)->Result<()> {
    // Include map/key/identity overhead, not just serialized feature bytes.
    let bytes=reported_bytes.checked_add(source.len()as u64+512).ok_or("E_LIMIT: exact acoustic observation cache extent")?;
    if bytes>maximum{return Ok(())}if let Ok(mut c)=cache().lock(){
        c.trim(maximum);if c.rows.contains_key(&key){return Ok(())}
        c.trim(maximum-bytes);c.clock=c.clock.saturating_add(1);let clock=c.clock;
        c.bytes=c.bytes.checked_add(bytes).ok_or("E_LIMIT: exact acoustic observation residency")?;
        c.rows.insert(key,Row{source:source.into(),value:value.clone(),bytes,clock});
    }Ok(())
}

#[cfg(test)]mod tests{
    use super::*;
    use serde_json::json;
    #[test]fn changed_original_bits_clock_support_or_rights_never_reuse()->Result<()>{
        let source="original-nonmusical-fixture";let scope=[source,"grant-a","right-a","sample-a","revision-a"];
        let raw=[0.1,0.,-0.1,0.2];let mut mask=[1.,1.,1.,1.];let mut changed=raw;
        let pin=key(&scope,&[1,2,2],48000,false,&raw,&mask,&|_|Ok(()))?;
        let value=json!({"coarseEnergy":42,"bands":[1,2,3],"notWaveform":true});
        insert(pin,source,&value,4096,65536)?;assert_eq!(get(&pin,65536).unwrap().0,value);
        changed[0]=f32::from_bits(raw[0].to_bits()+1);assert_ne!(pin,key(&scope,&[1,2,2],48000,false,&changed,&mask,&|_|Ok(()))?);
        mask[0]=0.;assert_ne!(pin,key(&scope,&[1,2,2],48000,false,&raw,&mask,&|_|Ok(()))?);
        assert_ne!(pin,key(&scope,&[1,2,2],44100,false,&raw,&[1.;4],&|_|Ok(()))?);
        assert_ne!(pin,key(&[source,"grant-b","right-a","sample-a","revision-a"],&[1,2,2],48000,false,&raw,&[1.;4],&|_|Ok(()))?);
        revoke(source);assert!(get(&pin,65536).is_none());Ok(())
    }
}
