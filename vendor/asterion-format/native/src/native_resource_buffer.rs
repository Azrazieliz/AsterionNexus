//! Host-owned byte capabilities for ordinary retained results and immutable
//! task checkpoints. They share every existing resource range interface.
use super::*;

#[derive(Clone,Debug)]
pub(super) enum NativeBuffer{Inline(Vec<u8>),Checkpoint(Arc<operative::tasks::HistoricalBuffer>)}
impl NativeBuffer{
    pub(super) fn len(&self)->u64{match self{Self::Inline(bytes)=>bytes.len()as u64,Self::Checkpoint(buffer)=>buffer.bytes()}}
    pub(super) fn resident_bytes(&self)->Result<u64>{match self{Self::Inline(bytes)=>Ok(bytes.capacity()as u64+64),Self::Checkpoint(buffer)=>buffer.resident_bytes()}}
    pub(super) fn descriptor(&self)->Value{match self{Self::Inline(bytes)=>json!({"nativeBytes":bytes}),Self::Checkpoint(buffer)=>buffer.descriptor()}}
    pub(super) fn read(&self,start:u64,end:u64,b:&mut Budget<'_>)->Result<Vec<u8>>{
        if start>end||end>self.len()||end-start>b.limits.memory_bytes/4||end-start>b.limits.output_bytes{return Err("E_RESOURCE_EXHAUSTED: actual retained resource slice".into());}
        match self{Self::Inline(bytes)=>{b.charge((end-start).div_ceil(64)+1,0)?;Ok(bytes[usize::try_from(start)?..usize::try_from(end)?].to_vec())},Self::Checkpoint(buffer)=>buffer.read(start,end,b)}
    }
    pub(super) fn same(&self,other:&Self,b:&mut Budget<'_>)->Result<bool>{
        use sha2::{Digest as HashDigest,Sha256};
        if self.len()!=other.len(){return Ok(false);}match(self,other){
            (Self::Inline(left),Self::Inline(right))=>{b.charge((left.len()as u64).div_ceil(16)+1,0)?;Ok(left==right)},
            (Self::Checkpoint(left),Self::Checkpoint(right))=>Ok(left.sha256()==right.sha256()),
            (Self::Inline(bytes),Self::Checkpoint(buffer))|(Self::Checkpoint(buffer),Self::Inline(bytes))=>{
                b.charge((bytes.len()as u64).div_ceil(16)+1,0)?;Ok(format!("{:x}",Sha256::digest(bytes))==buffer.sha256())},
        }
    }
    pub(super) fn captured_extent(&self)->Result<u64>{match self{Self::Inline(bytes)=>(bytes.len()as u64).checked_mul(64).ok_or_else(||"E_LIMIT: actual captured bytes".into()),
        Self::Checkpoint(buffer)=>crate::native_program::value_bytes(&buffer.descriptor(),u64::MAX,0)}}
}

pub(super) type RestoredBuffers=BTreeMap<(String,String,String),NativeBuffer>;
pub(super) struct RestoredProduction{pub(super) invocation:Value,pub(super) buffers:RestoredBuffers}
