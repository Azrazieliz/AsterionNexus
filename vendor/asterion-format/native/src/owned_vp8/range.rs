//! Bounded immutable VP8 arithmetic partition input. No file or network
//! authority is acquired here. The underlying ImageByteSource owns all reads.
use super::{DecodingError,TreeNode};
use crate::Result as AResult;
use super::super::ImageByteSource;
use std::{cell::RefCell,rc::Rc,sync::atomic::{AtomicBool,Ordering}};
const BLOCK:usize=8192;

#[derive(Clone)]
pub(crate) struct SharedSource<'a>{inner:Rc<RefCell<&'a mut dyn ImageByteSource>>}
impl<'a> SharedSource<'a>{
    pub(crate) fn new(source:&'a mut dyn ImageByteSource)->Self{Self{inner:Rc::new(RefCell::new(source))}}
}
impl ImageByteSource for SharedSource<'_>{
    fn len(&self)->usize{self.inner.borrow().len()}
    fn read_at(&mut self,offset:usize,out:&mut[u8])->AResult<()>{
        self.inner.try_borrow_mut().map_err(|_|"E_INVARIANT: concurrent VP8 source read")?.read_at(offset,out)
    }
}
pub(super) struct RangeInput<'a>{
    source:SharedSource<'a>,start:usize,at:usize,end:usize,cache_at:usize,cache_len:usize,cache:Vec<u8>,cancel:&'a AtomicBool,
}
impl<'a> RangeInput<'a>{
    pub(super) fn new(source:SharedSource<'a>,start:usize,end:usize,cancel:&'a AtomicBool)->Result<Self,DecodingError>{
        if start>end||end>source.len(){return Err(DecodingError::BitStreamError);}
        Ok(Self{source,start,at:start,end,cache_at:0,cache_len:0,cache:Vec::new(),cancel})
    }
    pub(super) fn remaining(&self)->usize{self.end-self.at}
    pub(super) fn take(&mut self,n:usize)->Result<Self,DecodingError>{
        let end=self.at.checked_add(n).filter(|v|*v<=self.end).ok_or(DecodingError::BitStreamError)?;
        let result=Self::new(self.source.clone(),self.at,end,self.cancel)?;self.at=end;Ok(result)
    }
    pub(super) fn byte(&mut self)->Result<Option<u8>,DecodingError>{
        if self.cancel.load(Ordering::Relaxed){return Err(DecodingError::Source("E_CANCELLED: VP8 range".into()));}
        if self.at==self.end{return Ok(None);}
        if self.cache_len==0||self.at<self.cache_at||self.at-self.cache_at>=self.cache_len{
            self.cache_at=self.start+(self.at-self.start)/BLOCK*BLOCK;
            self.cache_len=(self.end-self.cache_at).min(BLOCK);
            if self.cache.capacity()<BLOCK{self.cache.try_reserve_exact(BLOCK-self.cache.len()).map_err(|_|DecodingError::Source("E_RESOURCE_EXHAUSTED: VP8 range cache".into()))?;}
            self.cache.resize(self.cache_len,0);
            self.source.read_at(self.cache_at,&mut self.cache).map_err(|e|DecodingError::Source(e.to_string()))?;
        }
        let value=self.cache[self.at-self.cache_at];self.at+=1;Ok(Some(value))
    }
    pub(super) fn read_exact(&mut self,out:&mut[u8])->Result<(),DecodingError>{
        if out.len()>self.remaining(){return Err(DecodingError::BitStreamError);}
        for value in out{*value=self.byte()?.ok_or(DecodingError::BitStreamError)?;}Ok(())
    }
    pub(super) fn u16(&mut self)->Result<u16,DecodingError>{let mut a=[0u8;2];self.read_exact(&mut a)?;Ok(u16::from_le_bytes(a))}
    pub(super) fn u24(&mut self)->Result<u32,DecodingError>{let mut a=[0u8;4];self.read_exact(&mut a[..3])?;Ok(u32::from_le_bytes(a))}
}
#[must_use]
pub(super) struct BitResult<T>(T);
#[must_use]
pub(super) struct Accumulator;
impl<T> BitResult<T>{pub(super) fn or_accumulate(self,_:&mut Accumulator)->T{self.0}}

/// VP8 boolean decoder, RFC 6386 section 7. The arithmetic equations are
/// the same as the cold path in image-webp v0.2.4. Unlike its whole-partition
/// allocation, this implementation reads one bounded immutable range at a time.
/// The single zero-byte EOF convention matches the upstream generic decoder;
/// another required byte, failed read, or cancellation invalidates the result.
pub(super) struct ArithmeticDecoder<'a>{
    input:Option<RangeInput<'a>>,value:u64,range:u32,bit_count:i32,zero_tail:bool,error:Option<String>,
}
impl<'a> ArithmeticDecoder<'a>{
    pub(super) fn new()->Self{Self{input:None,value:0,range:255,bit_count:-8,zero_tail:false,error:None}}
    pub(super) fn init(&mut self,input:RangeInput<'a>)->Result<(),DecodingError>{
        *self=Self::new();self.input=Some(input);Ok(())
    }
    pub(super) fn start_accumulated_result(&self)->Accumulator{Accumulator}
    pub(super) fn check<T>(&self,_:Accumulator,value:T)->Result<T,DecodingError>{
        if let Some(error)=&self.error{Err(DecodingError::Source(error.clone()))}else{Ok(value)}
    }
    fn bit(&mut self,probability:u8)->bool{
        if self.error.is_some(){return false;}
        if self.bit_count<0{
            let read=match &mut self.input{Some(input)=>input.byte(),None=>Err(DecodingError::BitStreamError)};
            let byte=match read{
                Ok(Some(byte))=>byte,
                Ok(None) if !self.zero_tail=>{self.zero_tail=true;0},
                Ok(None)=>{self.error=Some("E_TRUNCATED: VP8 arithmetic partition".into());return false;},
                Err(error)=>{self.error=Some(error.to_string());return false;},
            };
            self.value=(self.value<<8)|u64::from(byte);self.bit_count+=8;
        }
        let split=1+(((self.range-1)*u32::from(probability))>>8);
        let bigsplit=u64::from(split)<<self.bit_count;
        let result=if self.value>=bigsplit{self.range-=split;self.value-=bigsplit;true}else{self.range=split;false};
        if self.range==0{self.error=Some("E_INTEGRITY: zero VP8 arithmetic range".into());return false;}
        let shift=self.range.leading_zeros().saturating_sub(24);self.range<<=shift;self.bit_count-=shift as i32;
        result
    }
    pub(super) fn read_bool(&mut self,p:u8)->BitResult<bool>{BitResult(self.bit(p))}
    pub(super) fn read_flag(&mut self)->BitResult<bool>{self.read_bool(128)}
    pub(super) fn read_literal(&mut self,n:u8)->BitResult<u8>{
        let mut v=0u8;for _ in 0..n{v=(v<<1)|u8::from(self.bit(128));}BitResult(v)
    }
    pub(super) fn read_optional_signed_value(&mut self,n:u8)->BitResult<i32>{
        if !self.bit(128){return BitResult(0);}
        let magnitude=i32::from(self.read_literal(n).0);BitResult(if self.bit(128){-magnitude}else{magnitude})
    }
    pub(super) fn read_with_tree<const N:usize>(&mut self,tree:&[TreeNode;N])->BitResult<i8>{
        self.read_with_tree_with_first_node(tree,tree[0])
    }
    pub(super) fn read_with_tree_with_first_node(&mut self,tree:&[TreeNode],mut node:TreeNode)->BitResult<i8>{
        for _ in 0..tree.len(){
            let branch=if self.bit(node.prob){node.right}else{node.left};
            if branch&0x80!=0{return BitResult(TreeNode::value_from_branch(branch));}
            if let Some(next)=tree.get(usize::from(branch)){node=*next;}else{break;}
        }
        self.error=Some("E_INTEGRITY: VP8 probability tree".into());BitResult(0)
    }
}
