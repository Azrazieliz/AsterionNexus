//! Exact K06 responsive state projection, distinct from optical flow. A
//! disposable original-bound descriptor avoids a duration-sized JSON request.
use super::*;
use std::io::{Read,Seek,SeekFrom};
pub(super) struct Bank{file:std::fs::File,laws:usize,frames:usize,sha:String,bytes:u64,next:usize,consumed:Sha256}
impl Bank{
    pub fn open(mut file:std::fs::File,meta:&Value,source:&str,frames:usize,fps:usize,closed:bool,b:&mut Numeric,c:&AtomicBool)->Result<Self>{
        let laws=rows(&meta["laws"])?;let bytes=(frames as u64).checked_mul(laws.len()as u64).and_then(|n|n.checked_mul(16*17)).ok_or("E_LIMIT: actual K06 responsive bank extent")?;
        if meta["schema"]!="e04.actual-k06-responsive-bank/1"||meta["source"]!=source||index(&meta["frames"])?!=frames||index(&meta["fps"])?!=fps||meta["loop"]!=closed||laws.is_empty()||meta["bytes"].as_u64()!=Some(bytes)||file.metadata()?.len()!=bytes{return Err("E_BINDING: exact actual K06 receiver and clock".into());}
        let mut unique=BTreeSet::new();for law in laws{if law["profile"]!="K06"||!unique.insert(law["sha256"].as_str().ok_or("E_BINDING: exact K06 source")?)||["sha256","revision","manifestChunk"].iter().any(|k|law[*k].as_str().is_none_or(|v|v.len()!=64||!v.bytes().all(|v|v.is_ascii_hexdigit()))){return Err("E_BINDING: exact responsive Knowledge identity".into());}}
        let mut remaining=bytes;let mut hash=Sha256::new();let mut block=[0u8;8192];
        while remaining>0{let n=remaining.min(block.len()as u64)as usize;b.charge(n as u64,c)?;file.read_exact(&mut block[..n])?;hash.update(&block[..n]);remaining-=n as u64;}
        let sha=format!("{:x}",hash.finalize());if meta["sha256"]!=sha{return Err("E_INTEGRITY: actual K06 response bytes changed".into());}
        file.seek(SeekFrom::Start(0))?;b.reserve((laws.len()as u64).checked_mul(1024).ok_or("E_LIMIT: actual responsive field frame")?)?;
        Ok(Self{file,laws:laws.len(),frames,sha,bytes,next:0,consumed:Sha256::new()})
    }
    pub fn frame(&mut self,frame:usize,b:&mut Numeric,c:&AtomicBool)->Result<Vec<[Option<[f64;2]>;16]>>{
        if frame!=self.next||frame>=self.frames{return Err("E_CLOCK: responsive state sample outside actual clock".into());}
        self.next+=1;
        let mut values=Vec::with_capacity(self.laws);for _ in 0..self.laws{let mut row=[None;16];for value in &mut row{b.charge(64,c)?;let mut data=[0u8;17];self.file.read_exact(&mut data)?;self.consumed.update(data);
            let x=f64::from_le_bytes(data[1..9].try_into()?);let y=f64::from_le_bytes(data[9..17].try_into()?);
            *value=match data[0]{0 if x==0.&&y==0.=>None,1 if x.is_finite()&&y.is_finite()=>Some([x,y]),_=>return Err("E_EVIDENCE: actual finite responsive displacement sample".into())};
        }values.push(row);}Ok(values)
    }
    pub fn proof(&self)->Result<Value>{if self.next!=self.frames||format!("{:x}",self.consumed.clone().finalize())!=self.sha||self.file.metadata()?.len()!=self.bytes{return Err("E_INTEGRITY: consumed K06 response changed".into());}Ok(json!({"bankSha256":self.sha,"bytes":self.bytes,"actualLaws":self.laws,"frames":self.frames,"absoluteRestScreenDisplacement":true,"opticalFlowClaimed":false,"depthMotionIndependentlyObserved":false}))}
}
