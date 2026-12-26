//! Prefix-validity of the compact native preorder transport. JSON syntax
//! alone cannot establish that its flat rows form one connected value.
use crate::{owned_inference::Budget,Result};
use serde_json::Value;
use std::sync::atomic::AtomicBool;

const MAX_TREE_DEPTH:usize=256;
const MIN_ROW_BYTES:usize=7; // {"a":0} (no separators counted)
#[derive(Clone,Copy,Debug)] struct Frame { remaining:usize, role:Expect }
#[derive(Clone,Copy,PartialEq,Eq,Debug)] enum Expect { Root, Data, Object, Array, Derivative, Any }

#[derive(Clone,Debug)]
pub(super) struct Frontier {
    depth:usize, quoted:bool, escaped:bool, nodes:bool, closed:bool,
    start:Option<usize>, rows:usize, pending:usize, frames:Vec<Frame>,
    root_roles:Vec<Expect>, data_roles:Vec<Expect>, domain:Option<String>,
}
impl Frontier {
    pub(super) fn new(domain:Option<&str>)->Self{Self{depth:0,quoted:false,escaped:false,nodes:false,closed:false,
        start:None,rows:0,pending:1,frames:Vec::new(),root_roles:Vec::new(),data_roles:Vec::new(),
        domain:domain.map(str::to_owned)}}
    pub(super) fn bytes(&self)->u64{256+(self.frames.capacity() as u64)*std::mem::size_of::<Frame>() as u64*2+
        ((self.root_roles.capacity()+self.data_roles.capacity())as u64)*2+self.domain.as_ref().map_or(0,|s|s.capacity()as u64)}
    fn expected(&self)->Expect{
        if self.rows==0{return Expect::Root;}
        if let Some(frame)=self.frames.last(){
            let roles=match frame.role{Expect::Root=>Some(&self.root_roles),
                Expect::Data=>Some(&self.data_roles),_=>None};
            if let Some(roles)=roles{return roles[roles.len()-frame.remaining];}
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
        if matches!(expected,Expect::Root|Expect::Data|Expect::Object)&&tag!="o"{return false;}
        if expected==Expect::Array&&tag!="a"{return false;}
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
                    if !unique.contains("data")||!unique.contains("derivative"){return false;}
                    // These are the existing complete-file compiler's
                    // collection interfaces, not semantic admission rules.
                    // Extension fields are still preserved without a guessed type.
                    self.root_roles=keys.iter().map(|key|match key.as_str().unwrap(){
                        "data" if self.domain.is_some()=>Expect::Data,
                        "data"|"content"|"discovery"|"exports"|"operations"=>Expect::Object,
                        "assertions"|"mechanisms"|"objects"|"relations"|"uncertainty"=>Expect::Array,
                        "derivative"=>Expect::Derivative,
                        _=>Expect::Any,
                    }).collect();
                }
                if expected==Expect::Data{
                    // The selected complete-file compiler reads this existing
                    // specialist member. Do not rank empty/other-domain data
                    // as a completed candidate, or prune valid alternatives.
                    let domain=self.domain.as_deref().unwrap();
                    if !unique.contains(domain){return false;}
                    self.data_roles=keys.iter().map(|key|if key.as_str()==Some(domain){
                        Expect::Object}else{Expect::Any}).collect();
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
            self.frames.push(Frame{remaining:children,role:expected});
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
                    }else if matches!(next.expected(),Expect::Root|Expect::Data|Expect::Object|Expect::Array){
                        let prefix=if next.expected()==Expect::Array{b"{\"a\":"}else{b"{\"o\":"};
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
        let mut f=Frontier::new(None);for(i,byte)in s.bytes().enumerate(){let Some(n)=f.extend(&s.as_bytes()[..i],&[byte],"K02",&mut b,&c)?else{return Ok(None);};f=n;}Ok(Some(f))}
    #[test]fn rejects_disconnected_or_unfilled_rows_during_generation()->Result<()>{
        let good=r#"{"derivative":"K02","nodes":[{"o":["data","derivative"]},{"o":[]},{"s":"K02"}]}"#;
        assert!(walk(good)?.unwrap().complete());
        assert!(walk(r#"{"nodes":[{"o":["data","derivative"]},{"o":[]},{"s":"K02"},{"z":null}],"derivative":"K02"}"#)?.is_none());
        assert!(walk(r#"{"nodes":[{"o":["data","derivative"]},{"o":[]}],"derivative":"K02"}"#)?.is_none());
        assert!(walk(r#"{"nodes":[{"o":["data","derivative"]},{"o":[]},{"s":"K03"}],"derivative":"K02"}"#)?.is_none());
        assert!(walk(r#"{"nodes":[{"o":["data","derivative"]},{"o":["x","x"]}"#)?.is_none());
        assert!(walk(r#"{"nodes":[{"o":["data","derivative"]},{"a":0}"#)?.is_none());
        assert!(walk(r#"{"nodes":[{"o":["data","derivative","assertions"]},{"o":[]},{"s":"K02"},{"i":6}"#)?.is_none());
        assert!(walk(r#"{"nodes":[{"o":["data","derivative","operations"]},{"o":[]},{"s":"K02"},{"s":"bad"}"#)?.is_none());
        let extension=r#"{"nodes":[{"o":["data","derivative","operations","assertions","custom"]},{"o":[]},{"s":"K02"},{"o":[]},{"a":0},{"n":1.0}],"derivative":"K02"}"#;
        assert!(walk(extension)?.unwrap().complete());
        Ok(())
    }
    #[test]fn exact_specialist_member_is_not_an_empty_data_candidate()->Result<()>{
        for (profile,domain) in [("K01","character"),("K02","methodology"),("K03","theme"),
            ("K04","style"),("K05","artist"),("K06","motion")]{
            let run=|s:&str|->Result<Option<Frontier>>{let mut b=Budget::new(1<<24,100_000_000);
                let c=AtomicBool::new(false);let mut f=Frontier::new(Some(domain));
                for (i,byte) in s.bytes().enumerate(){let Some(n)=f.extend(&s.as_bytes()[..i],&[byte],profile,&mut b,&c)?else{return Ok(None);};f=n;}Ok(Some(f))};
            let valid=serde_json::json!({"derivative":profile,"nodes":[{"o":["data","derivative"]},
                {"o":["custom",domain]},{"a":0},{"o":["arbitrary"]},{"s":"retained knowledge"},{"s":profile}]});
            assert!(run(&valid.to_string())?.unwrap().complete());
            for data in [serde_json::json!({"o":[]}),serde_json::json!({"o":["wrong"]})] {
                let invalid=serde_json::json!({"derivative":profile,"nodes":[{"o":["data","derivative"]},data]});
                assert!(run(&invalid.to_string())?.is_none());
            }
            let wrong=serde_json::json!({"derivative":profile,"nodes":[{"o":["data","derivative"]},
                {"o":[domain]},{"a":0},{"s":profile}]});
            assert!(run(&wrong.to_string())?.is_none());
        } Ok(())
    }
    #[test]fn counts_nested_children_and_handles_escaped_strings()->Result<()>{
        let partial=r#"{"nodes":[{"o":["data","derivative"]},{"o":["x"]},{"a":3},{"s":"escaped \" [ }"}"#;
        let f=walk(partial)?.unwrap();assert_eq!(f.pending,3);assert_eq!(f.remaining(),21);
        let full=format!("{partial},{{\"i\":4}},{{\"z\":null}},{{\"s\":\"K02\"}}],\"derivative\":\"K02\"}}");
        assert!(walk(&full)?.unwrap().complete());Ok(())
    }
}
