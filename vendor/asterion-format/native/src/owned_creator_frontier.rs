//! Prefix-validity of the compact native preorder transport. JSON syntax
//! alone cannot establish that its flat rows form one connected value.
use crate::{owned_inference::Budget,Result};
use serde_json::Value;
use std::sync::atomic::AtomicBool;

const MAX_TREE_DEPTH:usize=256;
const MIN_ROW_BYTES:usize=7; // {"a":0} (no separators counted)
#[derive(Clone,Copy,Debug)] struct Frame { remaining:usize, root:bool }
#[derive(Clone,Copy,PartialEq,Eq,Debug)] enum Expect { Root, Data, Derivative, Any }

#[derive(Clone,Debug)]
pub(super) struct Frontier {
    depth:usize, quoted:bool, escaped:bool, nodes:bool, closed:bool,
    start:Option<usize>, rows:usize, pending:usize, frames:Vec<Frame>,
    root_count:usize, data_at:Option<usize>, derivative_at:Option<usize>, blueprint:bool,
}
impl Frontier {
    pub(super) fn new(blueprint:bool)->Self{Self{depth:0,quoted:false,escaped:false,nodes:false,closed:false,
        start:None,rows:0,pending:1,frames:Vec::new(),root_count:0,data_at:None,derivative_at:None,blueprint}}
    pub(super) fn bytes(&self)->u64{256+(self.frames.capacity() as u64)*std::mem::size_of::<Frame>() as u64*2}
    fn expected(&self)->Expect{
        if self.rows==0{return Expect::Root;}
        if let Some(frame)=self.frames.last().filter(|f|f.root){
            let next=self.root_count-frame.remaining;
            if self.blueprint&&self.data_at==Some(next){return Expect::Data;}
            if self.derivative_at==Some(next){return Expect::Derivative;}
        }
        Expect::Any
    }
    /// A sound lower bound only. The JSON grammar also supplies its own
    /// suffix bound; this one accounts for actual unfilled child slots.
    pub(super) fn remaining(&self)->usize{
        self.pending.saturating_sub(usize::from(self.start.is_some())).saturating_mul(MIN_ROW_BYTES)
    }
    pub(super) fn complete(&self)->bool{self.closed&&self.pending==0&&self.start.is_none()}
    fn accept_row(&mut self,row:&Value,derivative:&str)->bool{
        let Some(m)=row.as_object().filter(|x|x.len()==1)else{return false;};
        let (tag,value)=m.iter().next().unwrap();
        let expected=self.expected();
        if matches!(expected,Expect::Root|Expect::Data)&&tag!="o"{return false;}
        if expected==Expect::Derivative&&(tag!="s"||value.as_str()!=Some(derivative)){return false;}
        let children=match tag.as_str(){
            "o"=>{
                let Some(keys)=value.as_array()else{return false;};
                let mut unique=std::collections::BTreeSet::new();
                for key in keys{
                    let Some(key)=key.as_str()else{return false;};
                    if !unique.insert(key){return false;}
                }
                if expected==Expect::Root {
                    self.root_count=keys.len();
                    self.data_at=keys.iter().position(|k|k.as_str()==Some("data"));
                    self.derivative_at=keys.iter().position(|k|k.as_str()==Some("derivative"));
                    if self.data_at.is_none()||self.derivative_at.is_none(){return false;}
                }
                keys.len()
            },
            "a"=>{let Some(n)=value.as_u64().and_then(|v|usize::try_from(v).ok())else{return false;};n},
            "s" if value.is_string()=>0,
            "i" if value.is_i64()||value.is_u64()=>0,
            "n" if value.is_f64()=>0,
            "b" if value.is_boolean()=>0,
            "z" if value.is_null()=>0,
            _=>return false,
        };
        let Some(next)=self.pending.checked_sub(1).and_then(|n|n.checked_add(children))else{return false;};
        if self.rows>0{
            let Some(frame)=self.frames.last_mut()else{return false;};
            if frame.remaining==0{return false;}
            frame.remaining-=1;
        }
        if children>0{
            if self.frames.len()>=MAX_TREE_DEPTH{return false;}
            self.frames.push(Frame{remaining:children,root:self.rows==0});
        }
        while self.frames.last().is_some_and(|frame|frame.remaining==0){self.frames.pop();}
        self.pending=next;self.rows+=1;true
    }
    /// Try exactly one tokenizer extension. The ordinary grammar is still
    /// authoritative for syntax. This checks only connectedness, type
    /// fidelity and the exact declared derivative, not domain content.
    pub(super) fn extend(&self,raw:&[u8],piece:&[u8],derivative:&str,b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        b.with_live_scope(|b|{
            b.reserve(self.bytes().saturating_add(1024))?;
            b.charge(piece.len() as u64+self.frames.len() as u64+1,c)?;
            let mut next=self.clone();
            for(i,&byte)in piece.iter().enumerate(){
                let pos=raw.len()+i;
                if let Some(start)=next.start{
                    let offset=pos-start;
                    // The serializer's derivative label is canonical. The
                    // two mandatory typed root children are structurally known.
                    if next.expected()==Expect::Derivative {
                        let prefix=b"{\"s\":\"";
                        let expected=if offset<prefix.len(){prefix.get(offset)}
                            else if offset-prefix.len()<derivative.len(){derivative.as_bytes().get(offset-prefix.len())}
                            else{b"\"}".get(offset-prefix.len()-derivative.len())};
                        if expected!=Some(&byte){return Ok(None);}
                    }else if matches!(next.expected(),Expect::Root|Expect::Data){
                        let prefix=b"{\"o\":";
                        if offset<prefix.len()&&prefix[offset]!=byte{return Ok(None);}
                    }
                }
                if next.quoted{
                    if next.escaped{next.escaped=false;}else if byte==b'\\'{next.escaped=true;}else if byte==b'"'{next.quoted=false;}
                    continue;
                }
                if byte==b'"'{next.quoted=true;continue;}
                match byte{
                    b'['=>{if next.depth==1 {
                        if next.nodes||next.closed{return Ok(None);}next.nodes=true;
                    }next.depth+=1;},
                    b'{'=>{
                        if next.nodes&&next.depth==2 {
                            if next.pending==0||next.start.is_some(){return Ok(None);}
                            next.start=Some(pos);
                        }
                        next.depth+=1;
                    },
                    b'}'=>{
                        if next.depth==0{return Ok(None);}
                        if next.nodes&&next.depth==3{
                            let Some(start)=next.start else{return Ok(None);};
                            let len=pos-start+1;
                            let scratch=(len as u64).checked_mul(128).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: compact row parsing")?;
                            b.reserve(scratch)?;b.charge(len as u64*8+1,c)?;
                            let mut bytes=Vec::with_capacity(len);
                            if start<raw.len(){bytes.extend_from_slice(&raw[start..]);bytes.extend_from_slice(&piece[..=i]);}
                            else{bytes.extend_from_slice(&piece[start-raw.len()..=i]);}
                            let valid=serde_json::from_slice::<crate::owned_json::StrictValue>(&bytes).ok()
                                .is_some_and(|v|next.accept_row(&v.0,derivative));
                            b.release(scratch);
                            if !valid{return Ok(None);}
                            next.start=None;
                        }
                        next.depth-=1;
                    },
                    b']'=>{
                        if next.depth==0{return Ok(None);}
                        if next.nodes&&next.depth==2{
                            if next.pending!=0||next.start.is_some(){return Ok(None);}
                            next.nodes=false;next.closed=true;
                        }
                        next.depth-=1;
                    },
                    b',' if next.nodes&&next.depth==2&&next.pending==0=>return Ok(None),
                    _=>{},
                }
            }
            Ok(Some(next))
        })
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    fn walk(s:&str)->Result<Option<Frontier>>{let mut b=Budget::new(1<<24,100_000_000);let c=AtomicBool::new(false);
        let mut f=Frontier::new(true);for(i,byte)in s.bytes().enumerate(){let Some(n)=f.extend(&s.as_bytes()[..i],&[byte],"K02",&mut b,&c)?else{return Ok(None);};f=n;}Ok(Some(f))}
    #[test]fn rejects_disconnected_or_unfilled_rows_during_generation()->Result<()>{
        let good=r#"{"derivative":"K02","nodes":[{"o":["data","derivative"]},{"o":[]},{"s":"K02"}]}"#;
        assert!(walk(good)?.unwrap().complete());
        assert!(walk(r#"{"nodes":[{"o":["data","derivative"]},{"o":[]},{"s":"K02"},{"z":null}],"derivative":"K02"}"#)?.is_none());
        assert!(walk(r#"{"nodes":[{"o":["data","derivative"]},{"o":[]}],"derivative":"K02"}"#)?.is_none());
        assert!(walk(r#"{"nodes":[{"o":["data","derivative"]},{"o":[]},{"s":"K03"}],"derivative":"K02"}"#)?.is_none());
        assert!(walk(r#"{"nodes":[{"o":["data","derivative"]},{"o":["x","x"]}"#)?.is_none());
        assert!(walk(r#"{"nodes":[{"o":["data","derivative"]},{"a":0}"#)?.is_none());
        Ok(())
    }
    #[test]fn counts_nested_children_and_handles_escaped_strings()->Result<()>{
        let partial=r#"{"nodes":[{"o":["data","derivative"]},{"o":["x"]},{"a":3},{"s":"escaped \" [ }"}"#;
        let f=walk(partial)?.unwrap();assert_eq!(f.pending,3);assert_eq!(f.remaining(),21);
        let full=format!("{partial},{{\"i\":4}},{{\"z\":null}},{{\"s\":\"K02\"}}],\"derivative\":\"K02\"}}");
        assert!(walk(&full)?.unwrap().complete());Ok(())
    }
}
