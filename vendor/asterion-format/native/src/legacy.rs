//! Read the original indexed header in place and verify its original whole-file pins.
use crate::{persistence::ident, session::string, Result, META};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::{
    collections::{BTreeMap, BTreeSet},
    fs::File,
    io::{Read, Seek, SeekFrom, Write},
};
pub(crate) struct Legacy {
    file: File,
    pub id: String,
    pub manifest: Value,
    extents: BTreeMap<String, (u64, u64)>,
    types: BTreeMap<String, String>,
}
fn digest(s: &str) -> bool {
    s.len() == 64
        && s.bytes()
            .all(|b| b.is_ascii_digit() || matches!(b, b'a'..=b'f'))
}
impl Legacy {
    pub fn open(mut file: File, header: [u8; 16]) -> Result<Self> {
        if &header[..12] != b"ASTERION\0\x01\0\0" {
            return Err("E_HEADER: unsupported legacy version".into());
        }
        let n = u32::from_be_bytes(header[12..].try_into()?) as usize;
        if n > 8 << 20 {
            return Err("E_LIMIT: legacy manifest".into());
        }
        let mut raw = vec![0; n];
        file.read_exact(&mut raw)?;
        let m=crate::legacy_metadata::parse(&raw,None,crate::operative::Limits::default().memory_bytes)?;
        if !ident(string(&m, "id")?) {
            return Err("E_ENCODING: legacy manifest".into());
        }
        let total = file.metadata()?.len();
        let mut hash = Sha256::new();
        hash.update(header);
        hash.update(&raw);
        drop(raw);
        std::io::copy(&mut file, &mut hash)?;
        let revision = format!("{:x}", hash.finalize());
        let prefix = 16 + n as u64;
        let mut pos = prefix;
        let mut extents = BTreeMap::new();
        let mut used = BTreeSet::new();
        let arr = |k: &str| {
            m[k].as_array()
                .filter(|v| v.len() <= 100000)
                .ok_or("E_INDEX: legacy array")
        };
        let count=["blocks","objects","resources","dependencies","entrypoints"].iter().try_fold(0u64,|sum,key|->Result<u64>{
            Ok(sum.checked_add(arr(key)?.len()as u64).ok_or("E_LIMIT: compatibility index length")?)
        })?;
        let ceiling=crate::operative::Limits::default().memory_bytes;
        let copied=crate::native_program::value_bytes(&m,ceiling,0)?;
        let maximum=crate::legacy_metadata::free_after(&m)?;
        if count.checked_mul(768).and_then(|n|n.checked_add(copied)).is_none_or(|peak|peak>maximum){
            return Err("E_RESOURCE_EXHAUSTED: legacy index and manifest overlap".into());
        }
        let mut prev = "";
        for e in arr("blocks")? {
            let key = string(e, "hash")?;
            let len = e["length"].as_u64().ok_or("E_INDEX")?;
            if key <= prev || !digest(key) || e["offset"].as_u64() != Some(pos - prefix) {
                return Err("E_INDEX: legacy extent".into());
            }
            prev = key;
            extents.insert(key.into(), (pos, len));
            pos = pos
                .checked_add(len)
                .filter(|p| *p <= total)
                .ok_or("E_INDEX")?;
        }
        if pos != total {
            return Err("E_INDEX: trailing legacy data".into());
        }
        let profile = string(&m, "profile")?;
        if !["asset", "state", "model", "intelligence", "knowledge"].contains(&profile)
            || !m["metadata"].is_object()
        {
            return Err("E_SCHEMA: legacy profile".into());
        }
        let mut index = json!({"version":1,"id":m["id"],"profile":if profile=="state"{"model"}else{profile},"legacyProfile":profile,"metadata":m["metadata"],"objects":{},"resources":{},"embedded":{},"dependencies":{},"entrypoints":m["entrypoints"],"parent":null,"legacyRevision":m["revision"]});
        let mut types = BTreeMap::new();
        for k in ["objects", "resources", "dependencies"] {
            let mut prev = "";
            for e in arr(k)? {
                let name = string(e, "id")?;
                let key = string(e, "hash")?;
                if !ident(name) || prev >= name || !digest(key) {
                    return Err("E_INDEX".into());
                }
                prev = name;
                if k == "dependencies" {
                    if m["id"] == name {
                        return Err("E_DEP: self import".into());
                    }
                    index[k][name] = json!(key);
                    continue;
                }
                let (_, len) = extents.get(key).ok_or("E_INDEX")?;
                used.insert(key);
                if k == "resources" {
                    index[k][name] = json!({"size":len,"hash":key});
                } else {
                    types.insert(name.into(), string(e, "type")?.into());
                    index[k][name] = json!(key);
                }
            }
        }
        let mut last = "";
        for e in arr("entrypoints")? {
            let id = e.as_str().ok_or("E_SCHEMA")?;
            if id <= last || types.get(id).map(String::as_str) != Some("core:operator") {
                return Err("E_SCHEMA: legacy entrypoint".into());
            }
            last = id;
        }
        if used.len() != extents.len() {
            return Err("E_INDEX: unreferenced block".into());
        }
        Ok(Self {
            file,
            id: revision,
            manifest: index,
            extents,
            types,
        })
    }
    pub fn object(&self, id: &str) -> Result<Value> {
        let key = self.manifest["objects"][id]
            .as_str()
            .ok_or("E_DEFINITION")?;
        let (off, n) = self.extents[key];
        if n > META as u64 {
            return Err("E_LIMIT: legacy object".into());
        }
        let index=(self.extents.len() as u64).checked_add(self.types.len()as u64).and_then(|n|n.checked_mul(512))
            .ok_or("E_LIMIT: retained v1 index")?;
        let maximum=crate::legacy_metadata::free_after(&self.manifest)?.checked_sub(index)
            .filter(|free|n<=*free).ok_or("E_RESOURCE_EXHAUSTED: legacy index and object record")?;
        let mut b = vec![0; n as usize];
        let mut f = self.file.try_clone()?;
        f.seek(SeekFrom::Start(off))?;
        f.read_exact(&mut b)?;
        let o=crate::legacy_metadata::parse(&b,Some(key),maximum)?;
        if o["id"] != id || Some(string(&o, "type")?) != self.types.get(id).map(String::as_str) {
            return Err("E_INTEGRITY: legacy object".into());
        }
        Ok(o)
    }
    pub fn range_bounded(&self,id:&str,start:u64,end:u64,mut out:impl Write,b:&mut crate::operative::Budget<'_>)->Result<()>{
        let key=self.manifest["resources"][id]["hash"].as_str().ok_or("E_DEP: legacy resource")?;
        let (off,n)=self.extents[key];
        if start>end||end>n{return Err("E_RANGE".into());}
        if start==end{return b.check();}
        let selected=end-start;
        let retained=crate::native_program::value_bytes(&self.manifest,b.limits.memory_bytes,0)?;
        let directory=(self.extents.len() as u64).checked_add(self.types.len()as u64).and_then(|n|n.checked_mul(512))
            .ok_or("E_LIMIT: legacy resource directory")?;
        let spool_limit=selected.min(1<<20);
        let live=retained.checked_add(directory).and_then(|bytes|bytes.checked_add(64<<10))
            .and_then(|bytes|bytes.checked_add(2*spool_limit)).ok_or("E_LIMIT: legacy resource and verification spool")?;
        if live>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: legacy retained resource and verification spool".into());}
        if b.output_bytes.checked_add(selected.checked_mul(2).ok_or("E_LIMIT: verification and returned range extents")?)
            .is_none_or(|bytes|bytes>b.limits.output_bytes){
            return Err("E_RESOURCE_EXHAUSTED: verified legacy spool and output extent".into());
        }
        let physical=n.checked_add(selected).ok_or("E_LIMIT: legacy resource verification read")?;
        if b.read_bytes.checked_add(physical).is_none_or(|bytes|bytes>b.limits.read_bytes){
            return Err("E_RESOURCE_EXHAUSTED: the v1 source requires a whole-resource hash before selecting bytes".into());
        }
        b.charge(1,0)?;
        let mut f=self.file.try_clone()?;
        f.seek(SeekFrom::Start(off))?;
        let mut tmp=tempfile::spooled_tempfile(usize::try_from(spool_limit)?);
        let mut hash=Sha256::new();
        let mut buf=[0;65536];let mut pos=0;
        while pos<n{
            let next=(n-pos).min(buf.len()as u64)as usize;
            b.charge((next as u64).div_ceil(8)+1,next as u64)?;
            f.read_exact(&mut buf[..next])?;
            hash.update(&buf[..next]);
            let (a,z)=(start.max(pos),end.min(pos+next as u64));
            if a<z{
                crate::native_storage::retain(b,z-a)?;
                tmp.write_all(&buf[(a-pos)as usize..(z-pos)as usize])?;
            }
            pos+=next as u64;
        }
        if format!("{:x}",hash.finalize())!=key{return Err("E_INTEGRITY: legacy resource".into());}
        b.check()?;tmp.rewind()?;
        let mut left=selected;
        while left>0{
            let next=usize::try_from(left.min(buf.len()as u64))?;
            b.charge((next as u64).div_ceil(16)+1,next as u64)?;
            tmp.read_exact(&mut buf[..next])?;
            crate::native_storage::retain(b,next as u64)?;
            out.write_all(&buf[..next])?;
            left-=next as u64;
        }
        Ok(())
    }

}

#[cfg(test)]
mod future_range_meter{
    use super::*;
    use crate::operative::{Budget,Limits};
    #[test]fn a_tiny_historical_range_cannot_skip_the_whole_resource_debit()->Result<()>{
        let bytes=b"exact authoritative resource";
        let digest=format!("{:x}",Sha256::digest(bytes));
        let mut file=tempfile::tempfile()?;file.write_all(bytes)?;file.rewind()?;
        let reader=Legacy{file,id:"unit".into(),manifest:json!({"resources":{"image":{"hash":digest}}}),
            extents:BTreeMap::from([(digest,(0,bytes.len()as u64))]),types:BTreeMap::new()};
        let mut limits=Limits::default();limits.read_bytes=1;
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(limits,&cancel);let mut output=Vec::new();
        assert!(reader.range_bounded("image",1,2,&mut output,&mut b).is_err());
        assert!(output.is_empty());assert_eq!(b.read_bytes,0);
        b.limits.read_bytes=bytes.len()as u64+1;
        reader.range_bounded("image",1,2,&mut output,&mut b)?;
        assert_eq!(output,&bytes[1..2]);
        assert_eq!(b.read_bytes,bytes.len()as u64+1);
        assert_eq!(b.output_bytes,2);
        Ok(())
    }
}
