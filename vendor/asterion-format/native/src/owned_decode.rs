//! Deterministic constrained decoding using an actual file-owned tensor model,
//! byte-complete tokenizer and native value grammar. No linguistic semantics,
//! domain response templates or learned weights reside in this generic kernel.
use crate::{owned_inference::{self,Budget,ParameterSource,Tensor},Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
#[path="owned_decode_semantic.rs"]mod semantic;
#[path="owned_decode_writing_representation.rs"]mod writing_representation;

#[derive(Clone,Copy,Debug,Eq,PartialEq,Ord,PartialOrd)]
struct Cursor { atom:usize, offset:usize }
#[derive(Clone)]
enum Atom { NumberEnd(Value), Literal(Vec<u8>), Bytes(BTreeSet<u8>), Text{maximum:usize}, Choice(Vec<Vec<Cursor>>), Repeat{value:Vec<Cursor>,minimum:usize,maximum:usize},
    Fields{values:Vec<Vec<Cursor>>,required:Vec<bool>,comma:Cursor},
    UnorderedFields{values:Vec<Vec<Cursor>>,required:Vec<bool>,comma:Cursor} }
type State=Vec<Cursor>;
type States=BTreeSet<State>;
struct Grammar { guide:bool,atoms:Vec<Atom>,root:Vec<Cursor>,max_states:usize }
const CURSOR_BYTES:u64=std::mem::size_of::<Cursor>()as u64;
fn state_memory(count:usize)->Result<u64>{
    (count as u64).checked_mul(CURSOR_BYTES).and_then(|n|n.checked_add(192)).ok_or_else(||"E_LIMIT: grammar cursor stack memory".into())
}
fn states_memory(states:&States)->Result<u64>{
    states.iter().try_fold(128u64,|sum,state|sum.checked_add(state_memory(state.capacity())?).ok_or_else(||"E_LIMIT: grammar frontier memory".into()))
}
fn push_state(queue:&mut Vec<State>,parts:&[&[Cursor]],budget:&mut Budget,c:&AtomicBool)->Result<()>{
    let count=parts.iter().try_fold(0usize,|sum,part|sum.checked_add(part.len()).ok_or("E_LIMIT: grammar cursor stack"))?;
    budget.charge(count as u64+1,c)?;
    budget.reserve(state_memory(count)?)?;
    let mut next=Vec::new();next.try_reserve_exact(count)?;
    if next.capacity()>count{return Err("E_LIMIT: exact grammar state allocation".into());}
    for part in parts{next.extend_from_slice(part);}
    queue.push(next);Ok(())
}
fn size(value:&Value,key:&str)->Result<usize>{Ok(usize::try_from(value[key].as_u64().ok_or_else(||format!("E_SCHEMA: {key}"))?)?)}
fn literal_bytes(value:&Value)->Result<Vec<u8>>{Ok(serde_json::to_vec(value)?)}
// Offset 1..=3 is a count of pending continuation bytes. Four leading
// bytes impose a narrower first continuation range (no overlong scalars,
// UTF-16 surrogates, or values above U+10FFFF). State belongs to the beam,
// not the tokenizer: a single scalar can span multiple BPE pieces.
fn scalar_byte(offset:usize,byte:u8)->Option<(usize,usize)>{
    match (offset,byte){
        (0,0x20..=0x7f) if !matches!(byte,b'"'|b'\\')=>Some((0,0)),
        (0,0xc2..=0xdf)=>Some((1,1)),
        (0,0xe0|0xed)=>Some((byte as usize,2)),
        (0,0xe1..=0xef)=>Some((2,2)),
        (0,0xf0|0xf4)=>Some((byte as usize,3)),
        (0,0xf1..=0xf3)=>Some((3,3)),
        (0xe0,0xa0..=0xbf)|(0xed,0x80..=0x9f)=>Some((1,1)),
        (0xf0,0x90..=0xbf)|(0xf4,0x80..=0x8f)=>Some((2,2)),
        (1..=3,0x80..=0xbf)=>Some((offset-1,offset-1)),
        _=>None,
    }
}
impl Grammar {
    fn new(schema:&Value,max_states:usize,guide:bool)->Result<Self>{let mut grammar=Self{guide,atoms:Vec::new(),root:Vec::new(),max_states};grammar.root=grammar.schema(schema,32)?;Ok(grammar)}
    fn atom(&mut self,atom:Atom)->Cursor{let id=self.atoms.len();self.atoms.push(atom);Cursor{atom:id,offset:0}}
    fn literal(&mut self,bytes:&[u8])->Cursor{self.atom(Atom::Literal(bytes.to_vec()))}
    fn bytes(&mut self,bytes:&[u8])->Cursor{self.atom(Atom::Bytes(bytes.iter().copied().collect()))}
    fn schema(&mut self,s:&Value,depth:usize)->Result<Vec<Cursor>>{
        if depth==0{return Err("E_SCHEMA: grammar depth".into());}
        if let Some(value)=s.get("const"){return Ok(vec![self.atom(Atom::Literal(literal_bytes(value)?))]);}
        if let Some(values)=s["enum"].as_array(){if values.is_empty(){return Err("E_SCHEMA: empty value domain".into());}
            let mut alternatives=Vec::new();for value in values{alternatives.push(vec![self.atom(Atom::Literal(literal_bytes(value)?))]);}return Ok(vec![self.atom(Atom::Choice(alternatives))]);}
        if let Some(values)=s["oneOf"].as_array(){let mut alternatives=Vec::new();for value in values{alternatives.push(self.schema(value,depth-1)?);}return Ok(vec![self.atom(Atom::Choice(alternatives))]);}
        match s["type"].as_str().ok_or("E_SCHEMA: value type")?{
            "object"=>{
                let empty=serde_json::Map::new();let properties=match s.get("properties"){Some(value)=>value.as_object().ok_or("E_SCHEMA: fields")?,None=>&empty};
                let required=if let Some(source)=s.get("required"){source.as_array().ok_or("E_SCHEMA: required field list")?.iter()
                    .map(|value|value.as_str().ok_or("E_SCHEMA: required field name")).collect::<std::result::Result<BTreeSet<_>,_>>()?}
                    else{properties.keys().map(String::as_str).collect()};
                if required.iter().any(|key|!properties.contains_key(*key)){return Err("E_SCHEMA: required field is undeclared".into());}
                if let Some(additional)=s.get("additionalProperties").filter(|value|value.is_object()){
                    if !properties.is_empty()||!required.is_empty()||s["propertyNames"]["type"]!="string"{return Err("E_SCHEMA: exclusive bounded native map schema".into());}
                    let minimum=usize::try_from(s["minProperties"].as_u64().unwrap_or(0))?;let maximum=size(s,"maxProperties")?;
                    if minimum>maximum{return Err("E_SCHEMA: native map bounds".into());}if maximum==0{return Ok(vec![self.literal(b"{}")]);}
                    let mut element=self.schema(&s["propertyNames"],depth-1)?;element.push(self.literal(b":"));element.extend(self.schema(additional,depth-1)?);
                    let mut continuation=vec![self.literal(b",")];continuation.extend(element.clone());
                    let repeated=self.atom(Atom::Repeat{value:continuation,minimum:minimum.saturating_sub(1),maximum:maximum-1});let mut nonempty=element;nonempty.push(repeated);
                    let middle=if minimum==0{vec![self.atom(Atom::Choice(vec![Vec::new(),nonempty]))]}else{nonempty};
                    let mut sequence=vec![self.literal(b"{")];sequence.extend(middle);sequence.push(self.literal(b"}"));return Ok(sequence);
                }
                if s.get("additionalProperties").is_some_and(|value|value!=&Value::Bool(false)){return Err("E_SCHEMA: untyped additional fields".into());}
                let mut fields=Vec::new();let mut mandatory=Vec::new();let sorted:BTreeMap<_,_>=properties.iter().collect();
                for(key,value)in sorted{let mut encoded=serde_json::to_vec(key)?;encoded.push(b':');let mut field=vec![self.atom(Atom::Literal(encoded))];
                    field.extend(self.schema(value,depth-1)?);fields.push(field);mandatory.push(required.contains(key.as_str()));}
                let open=self.literal(b"{");let comma=self.literal(b",");let fields=if fields.len()<usize::BITS as usize{
                    self.atom(Atom::UnorderedFields{values:fields,required:mandatory,comma})
                }else{self.atom(Atom::Fields{values:fields,required:mandatory,comma})};let close=self.literal(b"}");Ok(vec![open,fields,close])
            },
            "array"=>{
                let minimum=s["minItems"].as_u64().unwrap_or(0)as usize;let maximum=size(s,"maxItems")?;
                if minimum>maximum{return Err("E_SCHEMA: array bounds".into());}
                if let Some(prefix)=s.get("prefixItems"){
                    let rows=prefix.as_array().ok_or("E_SCHEMA: bounded array prefix")?;
                    if rows.len()>minimum{return Err("E_SCHEMA: required array prefix exceeds minimum extent".into());}
                    if !rows.is_empty(){
                        let mut sequence=vec![self.literal(b"[")];
                        for(i,row)in rows.iter().enumerate(){if i!=0{sequence.push(self.literal(b","));}sequence.extend(self.schema(row,depth-1)?);}
                        if maximum>rows.len(){
                            let mut continuation=vec![self.literal(b",")];continuation.extend(self.schema(&s["items"],depth-1)?);
                            let repeated=self.atom(Atom::Repeat{value:continuation,minimum:minimum-rows.len(),maximum:maximum-rows.len()});
                            sequence.push(repeated);
                        }
                        sequence.push(self.literal(b"]"));return Ok(sequence);
                    }
                }
                if maximum==0{return Ok(vec![self.literal(b"[]")]);}
                let element=self.schema(&s["items"],depth-1)?;let mut continuation=vec![self.literal(b",")];continuation.extend(element.clone());
                let repeated=self.atom(Atom::Repeat{value:continuation,minimum:minimum.saturating_sub(1),maximum:maximum-1});let mut nonempty=element;nonempty.push(repeated);
                let middle=if minimum==0{vec![self.atom(Atom::Choice(vec![Vec::new(),nonempty]))]}else{nonempty};
                let mut sequence=vec![self.literal(b"[")];sequence.extend(middle);sequence.push(self.literal(b"]"));Ok(sequence)
            },
            "string"=>{
                let minimum=s["minLength"].as_u64().unwrap_or(0)as usize;let maximum=size(s,"maxLength")?;if minimum>maximum{return Err("E_SCHEMA: string bounds".into());}
                if s["format"]=="canonical-uint64"{
                    if maximum==0{return Err("E_SCHEMA: canonical integer text extent".into());}let digit=self.bytes(b"0123456789");let nonzero=self.bytes(b"123456789");
                    let rest=self.atom(Atom::Repeat{value:vec![digit],minimum:0,maximum:maximum.min(20)-1});let zero=self.literal(b"0");
                    let integer=self.atom(Atom::Choice(vec![vec![zero],vec![nonzero,rest]]));let open=self.literal(b"\"");let close=self.literal(b"\"");return Ok(vec![open,integer,close]);
                }
                if s.get("format").is_some(){return Err("E_SCHEMA: unknown native string format".into());}
                let plain=self.atom(Atom::Text{maximum});
                let escape=vec![self.literal(b"\\"),self.bytes(b"\"\\/bfnrt")];let mut unicode=vec![self.literal(b"\\u")];for _ in 0..4{unicode.push(self.bytes(b"0123456789abcdefABCDEF"));}
                let character=self.atom(Atom::Choice(vec![vec![plain],escape,unicode]));let repeat=self.atom(Atom::Repeat{value:vec![character],minimum,maximum});
                Ok(vec![self.literal(b"\""),repeat,self.literal(b"\"")])
            },
            "integer"|"number"=>{
                let digits=s["maxDigits"].as_u64().unwrap_or(20)as usize;if digits==0||digits>128{return Err("E_SCHEMA: numeric digit bounds".into());}
                let digit=self.bytes(b"0123456789");let nonzero=self.bytes(b"123456789");let rest=self.atom(Atom::Repeat{value:vec![digit],minimum:0,maximum:digits-1});let zero=self.literal(b"0");
                let integer=self.atom(Atom::Choice(vec![vec![zero],vec![nonzero,rest]]));let minus=self.literal(b"-");let sign=self.atom(Atom::Choice(vec![Vec::new(),vec![minus]]));let mut sequence=vec![sign,integer];
                if s["type"]=="number"{
                    let point=self.literal(b".");let fraction=self.atom(Atom::Repeat{value:vec![digit],minimum:1,maximum:digits});sequence.push(self.atom(Atom::Choice(vec![Vec::new(),vec![point,fraction]])));
                    let marker=self.bytes(b"eE");let plus=self.literal(b"+");let minus=self.literal(b"-");let sign=self.atom(Atom::Choice(vec![Vec::new(),vec![plus],vec![minus]]));
                    let exponent=self.atom(Atom::Repeat{value:vec![digit],minimum:1,maximum:digits});sequence.push(self.atom(Atom::Choice(vec![Vec::new(),vec![marker,sign,exponent]])));
                }
                if self.guide{
                    // Keep the extension branch for fractional or exponential
                    // continuations. Only a *terminated* scalar must be legal.
                    sequence.push(self.atom(Atom::NumberEnd(s.clone())));
                }
                Ok(sequence)
            },
            "boolean"=>{let yes=self.literal(b"true");let no=self.literal(b"false");Ok(vec![self.atom(Atom::Choice(vec![vec![yes],vec![no]]))])},
            "null"=>Ok(vec![self.literal(b"null")]),
            _=>Err("E_SCHEMA: unsupported/unbounded native value".into()),
        }
    }
    /// A lower bound only: longest vocabulary pieces may be unusable for
    /// this grammar. Never allocate a larger tensor or synthesize a value to
    /// satisfy a schema the admitted graph cannot possibly finish.
    fn minimum_bytes(&self,budget:&mut Budget,c:&AtomicBool)->Result<(usize,Vec<usize>)>{
        let mut lengths=Vec::<usize>::new();lengths.try_reserve_exact(self.atoms.len())?;
        budget.reserve((self.atoms.len()as u64).checked_mul(8).ok_or("E_LIMIT: grammar size index")?)?;
        let sum=|rows:&[Cursor],known:&[usize]|->Result<usize>{rows.iter().try_fold(0usize,|n,at|
            n.checked_add(*known.get(at.atom).ok_or("E_INVARIANT: grammar size order")?).ok_or_else(||"E_LIMIT: minimum grammar extent".into()))};
        for atom in &self.atoms{
            budget.charge(1,c)?;
            let count=match atom{
                Atom::NumberEnd(_)=>0,Atom::Literal(bytes)=>bytes.len(),Atom::Bytes(_)|Atom::Text{..}=>1,
                Atom::Choice(rows)=>rows.iter().map(|row|sum(row,&lengths)).collect::<Result<Vec<_>>>()?.into_iter().min()
                    .ok_or("E_SCHEMA: empty grammar choice")?,
                Atom::Repeat{value,minimum,..}=>sum(value,&lengths)?.checked_mul(*minimum).ok_or("E_LIMIT: minimum repeated extent")?,
                Atom::Fields{values,required,..}|Atom::UnorderedFields{values,required,..}=>{
                    let mut n=0usize;let mut fields=0usize;
                    for(row,yes)in values.iter().zip(required){if *yes{fields+=1;n=n.checked_add(sum(row,&lengths)?).ok_or("E_LIMIT: minimum object extent")?;}}
                    n.checked_add(fields.saturating_sub(1)).ok_or("E_LIMIT: minimum object delimiters")?
                },
            };lengths.push(count);
        }
        Ok((sum(&self.root,&lengths)?,lengths))
    }
    // A lower bound on *remaining* structural work. Optional properties,
    // extra digits, extra elements and arbitrary field order cannot masquerade
    // as progress towards closing the required structure.
    fn remaining(&self,states:&States,lengths:&[usize],budget:&mut Budget,c:&AtomicBool)->Result<usize>{
        let sum=|row:&[Cursor]|row.iter().fold(0usize,|n,v|n.saturating_add(lengths[v.atom]));
        let mut least=usize::MAX;
        for stack in states{
            budget.charge(stack.len()as u64+1,c)?;
            let mut left=0usize;
            for x in stack{
                let n=match &self.atoms[x.atom]{
                    Atom::Literal(bytes)=>bytes.len().saturating_sub(x.offset),
                    Atom::Repeat{value,minimum,..}=>sum(value).saturating_mul(minimum.saturating_sub(x.offset)),
                    Atom::UnorderedFields{values,required,..}|Atom::Fields{values,required,..}=>{
                        let unordered=matches!(&self.atoms[x.atom],Atom::UnorderedFields{..});
                        let mut prior=if unordered{x.offset!=0}else{x.offset%2==1};
                        let mut pending=0usize;
                        for(i,row)in values.iter().enumerate(){
                            budget.charge(row.len()as u64+1,c)?;
                            let emitted=if unordered{x.offset&(1usize<<i)!=0}else{i<x.offset/2};
                            if !emitted&&required[i]{
                                pending=pending.saturating_add(sum(row)).saturating_add(usize::from(prior));prior=true;
                            }
                        }
                        pending
                    },
                    _=>lengths[x.atom],
                };
                left=left.saturating_add(n);
            }
            least=least.min(left)
        }
        Ok(least)
    }
    fn closure(&self,states:States,budget:&mut Budget,c:&AtomicBool)->Result<States>{
        self.close_after(states,&[],&[],budget,c)
    }
    fn close_after(&self,states:States,prefix:&[u8],piece:&[u8],budget:&mut Budget,c:&AtomicBool)->Result<States>{
        budget.with_live_scope(|budget|{
            budget.reserve(states_memory(&states)?)?;
            let mut queue:Vec<_>=states.into_iter().collect();let(mut seen,mut result)=(BTreeSet::new(),BTreeSet::new());
            while let Some(state)=queue.pop(){
                budget.charge(state.len()as u64+1,c)?;
                if seen.contains(&state){continue;}
                if seen.len()>=self.max_states{return Err("E_BUDGET: grammar states".into());}
                budget.reserve(state_memory(state.len())?)?;seen.insert(state.clone());
                let Some(first)=state.first()else{result.insert(state);continue;};let rest=&state[1..];
                match &self.atoms[first.atom]{
                    Atom::NumberEnd(schema)=>{
                        // At most 128 digits in each of integer, fraction
                        // and exponent plus their independent separators.
                        let mut number=[0u8;392];let mut start=number.len();
                        for &byte in piece.iter().rev().chain(prefix.iter().rev()){
                            if !matches!(byte,b'0'..=b'9'|b'-'|b'+'|b'.'|b'e'|b'E'){break}
                            start=start.checked_sub(1).ok_or("E_LIMIT: scalar extent")?;
                            number[start]=byte;
                        }
                        budget.charge(32+(number.len()-start)as u64*8,c)?;
                        if let Ok(crate::owned_json::StrictValue(value))=serde_json::from_slice(&number[start..]){
                            if valid(&value,schema){push_state(&mut queue,&[rest],budget,c)?;}
                        }
                    },
                    Atom::Choice(choices)=>for choice in choices{push_state(&mut queue,&[choice,rest],budget,c)?;},
                    Atom::Repeat{value,minimum,maximum}=>{
                        if first.offset>=*minimum{push_state(&mut queue,&[rest],budget,c)?;}
                        if first.offset<*maximum{let cursor=[Cursor{atom:first.atom,offset:first.offset+1}];
                            push_state(&mut queue,&[value,&cursor,rest],budget,c)?;}
                    },
                    Atom::UnorderedFields{values,required,comma}=>{
                        // Each beam records fields already emitted. Preserve
                        // semantic object order flexibility without duplicating
                        // fields or accepting absent mandatory mechanisms.
                        let seen=first.offset;
                        if required.iter().enumerate().all(|(i,yes)|!*yes||seen&(1usize<<i)!=0){
                            push_state(&mut queue,&[rest],budget,c)?;
                        }
                        for(i,value)in values.iter().enumerate(){
                            if seen&(1usize<<i)!=0{continue;}
                            let separator=[*comma];let suffix=[Cursor{atom:first.atom,offset:seen|(1usize<<i)}];
                            push_state(&mut queue,&[&separator[..usize::from(seen!=0)],value,&suffix,rest],budget,c)?;
                        }
                    },
                    Atom::Fields{values,required,comma}=>{
                        let index=first.offset/2;let nonempty=first.offset%2!=0;
                        if index==values.len(){push_state(&mut queue,&[rest],budget,c)?;}
                        else{
                            let offset=index.checked_add(1).and_then(|index|index.checked_mul(2)).ok_or("E_LIMIT: native field cursor")?;
                            if !required[index]{let skip=[Cursor{atom:first.atom,offset:offset+usize::from(nonempty)}];
                                push_state(&mut queue,&[&skip,rest],budget,c)?;}
                            let separator=[*comma];let suffix=[Cursor{atom:first.atom,offset:offset+1}];
                            push_state(&mut queue,&[&separator[..usize::from(nonempty)],&values[index],&suffix,rest],budget,c)?;
                        }
                    },
                    Atom::Literal(bytes)if first.offset==bytes.len()=>push_state(&mut queue,&[rest],budget,c)?,
                    _=>{result.insert(state);},
                }
            }Ok(result)
        })
    }
    fn step(&self,states:&States,byte:u8,prefix:&[u8],piece:&[u8],budget:&mut Budget,c:&AtomicBool)->Result<States>{
        budget.with_live_scope(|budget|{
            let mut next=BTreeSet::new();
            for state in states{
                budget.charge(state.len()as u64+1,c)?;
                let Some(first)=state.first()else{continue;};
                match &self.atoms[first.atom]{
                    Atom::Literal(bytes)if bytes.get(first.offset)==Some(&byte)=>{
                        budget.reserve(state_memory(state.len())?)?;
                        let mut value=state.clone();value[0].offset+=1;next.insert(value);
                    },
                    Atom::Text{maximum}=>{
                        let Some((pending,remaining))=scalar_byte(first.offset,byte)else{continue;};
                        // The string schema uses UTF-8 byte lengths. The
                        // enclosing Repeat has already counted the lead byte.
                        let used=state.get(1).ok_or("E_INVARIANT: text repeat")?.offset
                            .checked_add(usize::from(first.offset!=0)).ok_or("E_LIMIT: text length")?;
                        if used>*maximum||remaining>*maximum-used{continue;}
                        budget.reserve(state_memory(state.len())?)?;
                        let mut value=state.clone();value[1].offset=used;
                        if pending==0{value.remove(0);}else{value[0].offset=pending;}
                        next.insert(value);
                    },
                    Atom::Bytes(allowed)if allowed.contains(&byte)=>{
                        budget.reserve(state_memory(state.len()-1)?)?;next.insert(state[1..].to_vec());
                    },
                    _=>{},
                }
            }
            self.close_after(next,prefix,piece,budget,c)
        })
    }
    /// A closed frontier can only consume a byte at a literal, byte set or
    /// UTF-8 text cursor. Reject impossible first bytes before traversing the
    /// entire frontier for every vocabulary piece. This is a necessary
    /// condition only: step/close_after still validate the complete piece,
    /// number endings, UTF-8 extent and every alternative.
    fn first_bytes(&self,states:&States,budget:&mut Budget,c:&AtomicBool)->Result<[bool;256]>{
        let mut allowed=[false;256];let mut text_offsets=[false;256];
        for state in states{
            budget.charge(1,c)?;
            let Some(first)=state.first()else{continue};
            match &self.atoms[first.atom]{
                Atom::Literal(bytes)=>if let Some(&byte)=bytes.get(first.offset){allowed[byte as usize]=true;},
                Atom::Bytes(bytes)=>{budget.charge(bytes.len()as u64,c)?;for &byte in bytes{allowed[byte as usize]=true;}},
                Atom::Text{..}=>{
                    let offset=first.offset;
                    if offset>=text_offsets.len(){return Err("E_INVARIANT: UTF-8 cursor offset".into());}
                    if !text_offsets[offset]{
                        text_offsets[offset]=true;budget.charge(256,c)?;
                        for byte in 0..=255u8{if scalar_byte(offset,byte).is_some(){allowed[byte as usize]=true;}}
                    }
                },
                // Epsilon nodes are removed by close_after; an unrecognized
                // frontier never gains an admission shortcut.
                _=>return Ok([true;256]),
            }
        }
        Ok(allowed)
    }
    fn consume(&self,states:&States,prefix:&[u8],bytes:&[u8],budget:&mut Budget,c:&AtomicBool)->Result<States>{
        budget.with_live_scope(|budget|{
            let Some(&first)=bytes.first()else{budget.reserve(states_memory(states)?)?;return Ok(states.clone());};
            // step borrows the original closed frontier; cloning it first
            // repeated an allocation and traversal for every vocabulary piece.
            let mut state=self.step(states,first,prefix,&bytes[..1],budget,c)?;
            let mut held=states_memory(&state)?;budget.reserve(held)?;
            for (i,&byte) in bytes.iter().enumerate().skip(1){
                if state.is_empty(){break;}
                let next=self.step(&state,byte,prefix,&bytes[..=i],budget,c)?;
                state=next;budget.release(held);
                held=states_memory(&state)?;budget.reserve(held)?;
            }
            Ok(state)
        })
    }
}

/// Admission of the flat typed tree used by the full-file compiler.
/// Equivalent to tree.decode's forward child, unique parent and exact
/// node-identity invariants. A malformed syntax-complete tree must not set
/// the finished beam score and prematurely suppress a viable alternative.
fn valid_native_tree(value:&Value)->bool{
    if value["root"]!=0{return false;}
    let Some(nodes)=value["nodes"].as_array().filter(|rows|!rows.is_empty())else{return false;};
    if nodes[0]["kind"]!="object"{return false;}
    let mut seen=vec![false;nodes.len()];seen[0]=true;
    for(index,node)in nodes.iter().enumerate(){
        if node["id"].as_u64()!=Some(index as u64){return false;}
        let Some(kind)=node["kind"].as_str()else{return false;};
        let mut child=|value:&Value|{
            let Some(at)=value.as_u64().and_then(|at|usize::try_from(at).ok())else{return false;};
            if at<=index||at>=seen.len()||seen[at]{return false;}
            seen[at]=true;true
        };
        if kind=="array"{
            let Some(items)=node["items"].as_array()else{return false;};
            if !items.iter().all(&mut child){return false;}
        }else if kind=="object"{
            let Some(entries)=node["entries"].as_array()else{return false;};
            let mut keys=BTreeSet::new();
            for entry in entries{
                let Some(key)=entry["key"].as_str()else{return false;};
                if !keys.insert(key)||!child(&entry["value"]){return false;}
            }
        }else if !matches!(kind,"null"|"boolean"|"integer"|"number"|"string"){return false;}
    }
    seen.iter().all(|v|*v)
}
pub(crate) fn valid(value:&Value,s:&Value)->bool{
    if s["nativeTree"]==true&&!valid_native_tree(value){return false;}
    if let Some(constant)=s.get("const"){return value==constant;}
    if let Some(values)=s["enum"].as_array(){return values.contains(value);}
    if let Some(values)=s["oneOf"].as_array(){return values.iter().filter(|s|valid(value,s)).count()==1;}
    match s["type"].as_str(){
        Some("object")=>value.as_object().is_some_and(|v|{
            let empty=serde_json::Map::new();let p=match s.get("properties"){Some(value)=>match value.as_object(){Some(value)=>value,None=>return false},None=>&empty};
            let required=if let Some(source)=s.get("required"){let Some(source)=source.as_array()else{return false;};let mut required=BTreeSet::new();
                for key in source{let Some(key)=key.as_str()else{return false;};required.insert(key);}required}else{p.keys().map(String::as_str).collect()};
            if let Some(additional)=s.get("additionalProperties").filter(|value|value.is_object()){
                return p.is_empty()&&required.is_empty()&&(v.len()as u64)>=s["minProperties"].as_u64().unwrap_or(0)
                    &&s["maxProperties"].as_u64().is_some_and(|maximum|(v.len()as u64)<=maximum)
                    &&v.iter().all(|(key,value)|valid(&json!(key),&s["propertyNames"])&&valid(value,additional));
            }
            !s.get("additionalProperties").is_some_and(|value|value!=&Value::Bool(false))&&required.iter().all(|key|v.contains_key(*key))
                &&v.iter().all(|(key,value)|p.get(key).is_some_and(|schema|valid(value,schema)))
        }),
        Some("array")=>value.as_array().is_some_and(|v|{
            let minimum=s["minItems"].as_u64().unwrap_or(0)as usize;
            let prefix=match s.get("prefixItems"){Some(rows)=>match rows.as_array(){Some(rows)if rows.len()<=minimum=>rows.as_slice(),_=>return false},None=>&[]};
            v.len()>=minimum&&v.len()<=s["maxItems"].as_u64().unwrap_or(0)as usize
                &&v.iter().enumerate().all(|(i,value)|valid(value,prefix.get(i).unwrap_or(&s["items"])))
        }),
        Some("string")=>value.as_str().is_some_and(|v|v.len()>=s["minLength"].as_u64().unwrap_or(0)as usize&&v.len()<=s["maxLength"].as_u64().unwrap_or(0)as usize
            &&if s["format"]=="canonical-uint64"{v.parse::<u64>().is_ok_and(|number|number.to_string()==v)}else{s.get("format").is_none()}),
        Some("integer")|Some("number")=>{
            if s["type"]=="integer"&&value.as_i64().is_none()&&value.as_u64().is_none(){return false;}
            if !value.is_number()||value.as_f64().is_none_or(|value|!value.is_finite()){return false;}
            for(key,lower,exclusive)in[("minimum",true,false),("maximum",false,false),("exclusiveMinimum",true,true),("exclusiveMaximum",false,true)]{
                if let Some(bound)=s.get(key){let Ok(Some(order))=crate::operative::contracts::exact_real_compare(value,bound)else{return false;};
                    if order==std::cmp::Ordering::Equal&&exclusive||order==if lower{std::cmp::Ordering::Less}else{std::cmp::Ordering::Greater}{return false;}}
            }true
        },Some("boolean")=>value.is_boolean(),Some("null")=>value.is_null(),_=>false,
    }
}

#[path="owned_causal.rs"] mod causal;
#[path="owned_creator_windows.rs"] pub(crate) mod creator_windows;
#[path="owned_creator_tree.rs"] pub(crate) mod creator_tree;
#[path="owned_creator_frontier.rs"] mod creator_frontier;
#[derive(Clone)]
struct Beam{remaining:usize,score:f64,tokens:Vec<usize>,states:States,raw:Vec<u8>,held:u64,parent:Option<std::rc::Rc<causal::Prefix>>,tree:Option<creator_frontier::Frontier>}
fn beam_memory(tokens:usize,raw:usize,states:&States)->Result<u64>{
    let arrays=(tokens as u64).checked_mul(std::mem::size_of::<usize>()as u64)
        .and_then(|n|n.checked_add(raw as u64)).and_then(|n|n.checked_mul(2)).ok_or("E_LIMIT: beam token/prefix arrays")?;
    states_memory(states)?.checked_add(arrays).and_then(|n|n.checked_add(512)).ok_or_else(||"E_LIMIT: live beam state".into())
}
fn beam_order(a:&Beam,b:&Beam)->std::cmp::Ordering{b.score.total_cmp(&a.score).then_with(||a.tokens.cmp(&b.tokens))}
fn insert_beam(next:&mut Vec<Beam>,candidate:Beam,maximum:usize,discarded:&mut f64,budget:&mut Budget){
    let position=next.partition_point(|entry|beam_order(entry,&candidate)!=std::cmp::Ordering::Greater);
    if next.len()<maximum{next.insert(position,candidate);return}
    // Reserve one existing lane for the prefix nearest structural completion.
    // Other lanes and final results always use measured log probability.
    let mut drop_at=maximum;
    if maximum>1{
        let mut best=(candidate.remaining,position);
        for(i,v) in next.iter().enumerate(){best=best.min((v.remaining,i+usize::from(i>=position)));}
        if best.1==maximum{drop_at-=1}
    }
    if position==drop_at{*discarded=discarded.max(candidate.score);budget.release(candidate.held);return}
    let old=next.remove(drop_at-usize::from(position<drop_at));
    *discarded=discarded.max(old.score);budget.release(old.held);
    next.insert(position-usize::from(drop_at<position),candidate);
}
// Decide the same sorted beam slot before copying a candidate's entire
// native token/prefix arrays. Score ties still compare exact tokens; the
// structural lane uses the existing remaining-grammar rule. Only rejected
// candidates avoid allocation, never an admissible surviving alternative.
#[derive(Debug,PartialEq,Eq)]
enum BeamSlot{Reject,Insert(usize),Replace{remove:usize,insert:usize}}
fn lazy_slot(next:&[Beam],score:f64,prefix:&[usize],token:usize,remaining:usize,maximum:usize,
    b:&mut Budget,c:&AtomicBool)->Result<BeamSlot>{
    use std::cmp::Ordering;
    let mut low=0usize;let mut high=next.len();
    while low<high{
        let middle=low+(high-low)/2;let entry=&next[middle];b.charge(1,c)?;
        let mut order=score.total_cmp(&entry.score);
        if order==Ordering::Equal{
            let mut a=entry.tokens.iter().copied();let mut z=prefix.iter().copied().chain(std::iter::once(token));
            loop{
                b.charge(1,c)?;
                match(a.next(),z.next()){
                    (Some(x),Some(y))=>{order=x.cmp(&y);if order!=Ordering::Equal{break;}},
                    (None,None)=>break,(None,Some(_))=>{order=Ordering::Less;break},(Some(_),None)=>{order=Ordering::Greater;break},
                }
            }
        }
        if order!=Ordering::Greater{low=middle+1;}else{high=middle;}
    }
    let position=low;
    if next.len()<maximum{return Ok(BeamSlot::Insert(position));}
    let mut drop_at=maximum;
    if maximum>1{
        let mut best=(remaining,position);
        for(i,v)in next.iter().enumerate(){b.charge(1,c)?;best=best.min((v.remaining,i+usize::from(i>=position)));}
        if best.1==maximum{drop_at-=1;}
    }
    if position==drop_at{return Ok(BeamSlot::Reject);}
    Ok(BeamSlot::Replace{remove:drop_at-usize::from(position<drop_at),insert:position-usize::from(drop_at<position)})
}
fn apply_slot(next:&mut Vec<Beam>,candidate:Beam,slot:BeamSlot,discarded:&mut f64,b:&mut Budget){
    match slot{
        BeamSlot::Reject=>{*discarded=discarded.max(candidate.score);b.release(candidate.held);},
        BeamSlot::Insert(position)=>next.insert(position,candidate),
        BeamSlot::Replace{remove,insert}=>{
            let old=next.remove(remove);*discarded=discarded.max(old.score);b.release(old.held);
            next.insert(insert,candidate);
        },
    }
}
struct Finished{score:f64,value:Value,tokens:Vec<usize>}
fn tensor(value:&Value)->Result<Tensor>{
    let shape=value["shape"].as_array().ok_or("E_TYPE: native context shape")?.iter().map(|n|Ok(usize::try_from(n.as_u64().ok_or("E_TYPE: native dimension")?)?)).collect::<Result<_>>()?;
    let values=value["values"].as_array().ok_or("E_TYPE: native context values")?.iter().map(|n|n.as_f64().filter(|v|v.is_finite()).map(|v|v as f32).ok_or_else(||"E_TYPE: native numeric context".into())).collect::<Result<_>>()?;
    Tensor::new(shape,values)
}

// Merge order is (rank, current left position). The surviving left byte
// offsets preserve order exactly even after the intervening bytes disappear.
// Only two neighboring pairs can be invalidated and recreated by a merge.
fn adjacent_merges(tokens:&mut Vec<usize>,ranks:&BTreeMap<(usize,usize),(usize,usize)>,budget:&mut Budget,c:&AtomicBool)->Result<bool>{
    use std::{cmp::Reverse,collections::BinaryHeap};
    let n=tokens.len();
    if n<128||ranks.is_empty(){return Ok(false)}
    let events=n.checked_mul(3).ok_or("E_LIMIT: tokenizer event count")?;
    let scratch=(n as u64).checked_mul(8*std::mem::size_of::<usize>() as u64).and_then(|v|v.checked_add(1024))
        .ok_or("E_LIMIT: tokenizer neighbors")?;
    if scratch>budget.max_bytes.saturating_sub(budget.live_bytes){return Ok(false)}
    budget.with_live_scope(|b|{
        b.reserve(scratch)?;
        b.charge(n as u64*3,c)?;
        let mut next=Vec::<usize>::new();next.try_reserve_exact(n)?;
        let mut prev=Vec::<usize>::new();prev.try_reserve_exact(n)?;
        let mut heap=BinaryHeap::<Reverse<(usize,usize)>>::new();heap.try_reserve_exact(events)?;
        if next.capacity()>n||prev.capacity()>n||heap.capacity()>events{return Err("E_LIMIT: tokenizer allocation extent".into())}
        let lookup=u64::from(ranks.len().ilog2())+2;
        let levels=u64::from(events.ilog2())+2;
        for i in 0..n{
            next.push(i+1);prev.push(if i==0{n}else{i-1});
            b.charge(lookup,c)?;
            if i+1<n{
                if let Some(&(rank,_))=ranks.get(&(tokens[i],tokens[i+1])){
                    b.charge(levels,c)?;heap.push(Reverse((rank,i)));
                }
            }
        }
        while !heap.is_empty(){
            b.charge(2*levels+lookup,c)?;
            let Reverse((rank,i))=heap.pop().ok_or("E_INTEGRITY: tokenizer queue")?;
            let j=next[i];
            if j==n{continue}
            let Some(&(actual,token))=ranks.get(&(tokens[i],tokens[j])) else{continue};
            if actual!=rank{continue}
            let right=next[j];
            tokens[i]=token;next[i]=right;next[j]=n;
            if right<n{prev[right]=i;}
            for left in [prev[i],i]{
                if left==n||next[left]==n{continue}
                b.charge(lookup,c)?;
                if let Some(&(r,_))=ranks.get(&(tokens[left],tokens[next[left]])){
                    b.charge(levels,c)?;heap.push(Reverse((r,left)));
                }
            }
        }
        b.charge(n as u64,c)?;
        let(mut i,mut write)=(0,0);
        while i<n{tokens[write]=tokens[i];write+=1;i=next[i];}
        tokens.truncate(write);
        Ok(true)
    })
}

fn encode_bytes(raw:&[u8],tokenizer:&Value,pieces:&BTreeMap<usize,Vec<u8>>,budget:&mut Budget,c:&AtomicBool)->Result<Vec<usize>>{
    let offset=usize::try_from(tokenizer["byte_offset"].as_u64().unwrap_or(8))?;
    let first_merge=offset.checked_add(256).ok_or("E_LIMIT: tokenizer byte identities")?;
    let bytes=(raw.len()as u64).checked_mul(4*std::mem::size_of::<usize>()as u64).and_then(|n|n.checked_add(4096))
        .ok_or("E_LIMIT: actual tokenizer sequence workspace")?;
    budget.reserve(bytes)?;
    budget.charge(raw.len()as u64+256,c)?;
    let mut tokens=raw.iter().map(|b|offset+*b as usize).collect::<Vec<_>>();
    for byte in 0..=255u8{if pieces.get(&(offset+byte as usize)).map(Vec::as_slice)!=Some(&[byte][..]){return Err("E_MODEL: tokenizer is not byte complete".into());}}
    let mut ranks=BTreeMap::new();
    if let Some(merges)=tokenizer["merges"].as_array(){
        budget.reserve((merges.len()as u64).checked_mul(192).ok_or("E_LIMIT: tokenizer rank table")?)?;
        for(rank,pair)in merges.iter().enumerate(){
        let pair=pair.as_array().filter(|x|x.len()==2).ok_or("E_MODEL: BPE merge")?;
        let a=usize::try_from(pair[0].as_u64().ok_or("E_MODEL: BPE token")?)?;let b=usize::try_from(pair[1].as_u64().ok_or("E_MODEL: BPE token")?)?;
        let token=first_merge.checked_add(rank).ok_or("E_LIMIT: BPE merge identity")?;
        let left=pieces.get(&a).ok_or("E_MODEL: BPE source")?;
        let right=pieces.get(&b).ok_or("E_MODEL: BPE source")?;
        let extent=left.len().checked_add(right.len()).ok_or("E_LIMIT: expected BPE byte extent")?;
        budget.charge(extent as u64+1,c)?;
        let matches=pieces.get(&token).is_some_and(|slice|{
            slice.len()==extent&&slice.starts_with(left)&&slice.ends_with(right)
        });
        if !matches||ranks.insert((a,b),(rank,token)).is_some(){return Err("E_MODEL: BPE merge closure".into());}
    }}
    if !adjacent_merges(&mut tokens,&ranks,budget,c)?{
        loop{
            budget.charge(u64::try_from(tokens.len())?,c)?;let mut selected=None;
            for i in 0..tokens.len().saturating_sub(1){if let Some(&(rank,token))=ranks.get(&(tokens[i],tokens[i+1])){
                let candidate=(rank,i,token);if selected.is_none_or(|old|candidate<old){selected=Some(candidate);}
            }}
            let Some((_,index,token))=selected else{break;};tokens[index]=token;tokens.remove(index+1);
        }
    }
    let mut result=vec![size(tokenizer,"bos")?];result.extend(tokens);result.push(size(tokenizer,"eos")?);Ok(result)
}

fn token_pieces(tokenizer:&Value)->Result<BTreeMap<usize,Vec<u8>>>{
    let bos=size(tokenizer,"bos")?;let eos=size(tokenizer,"eos")?;let pad=size(tokenizer,"pad")?;
    if bos==eos||bos==pad||eos==pad{return Err("E_MODEL: distinct tokenizer role identities".into());}
    tokenizer["pieces"].as_object().ok_or("E_MODEL: owned tokenizer pieces")?.iter().map(|(key,value)|{
        let key=key.parse::<usize>()?;let raw=value.as_array().ok_or("E_MODEL: token bytes")?.iter().map(|x|Ok(u8::try_from(x.as_u64().ok_or("E_MODEL: token byte")?)?)).collect::<Result<Vec<_>>>()?;
        if raw.is_empty()||key==eos||key==bos||key==pad||key>16_777_216{return Err("E_MODEL: token table roles/precision".into());}Ok((key,raw))
    }).collect()
}

/// Literal byte-complete tokens from an already validated acquired
/// tokenizer. This is observation preparation, not a learned content
/// classifier or a fabricated semantic label.
pub(crate) fn literal_observed_tokens(raw:&[u8],tokenizer:&Value,budget:&mut Budget,c:&AtomicBool)->Result<Vec<usize>>{
    budget.with_live_scope(|b|{
        let memory=crate::native_program::value_bytes(tokenizer,b.max_bytes,0)?;
        b.reserve(memory.checked_mul(4).ok_or("E_LIMIT: actual tokenizer observation workspace")?)?;
        b.charge(memory.div_ceil(16)+1,c)?;
        let pieces=token_pieces(tokenizer)?;
        encode_bytes(raw,tokenizer,&pieces,b,c)
    })
}

/// Encode actual user text/captured input with the owning file's acquired
/// tokenizer and intent network. Native knowledge must enter separate typed
/// numeric/callable ports; this function is not inter-model prompt exchange.
pub fn encode(program:&Value,inputs:&Value,source:&dyn ParameterSource,budget:&mut Budget,cancel:&AtomicBool)->Result<Value>{
    budget.with_live_scope(|budget|encode_metered(program,inputs,source,budget,cancel,false))
}
pub(crate) fn narrative_representation(program:&Value,literal:&str,source:&dyn ParameterSource,budget:&mut Budget,cancel:&AtomicBool)->Result<Value>{
    let name=program["context_encode"]["input"].as_str().ok_or("E_MODEL: actual Writing representation input")?;
    let inputs=json!({(name):literal});
    budget.with_live_scope(|budget|encode_metered(program,&inputs,source,budget,cancel,true))
}
fn encode_metered(program:&Value,inputs:&Value,source:&dyn ParameterSource,budget:&mut Budget,cancel:&AtomicBool,compact:bool)->Result<Value>{
    if program["version"]!=1||program["origin"]!="asterion-developed"{return Err("E_MODEL: owned context program".into());}
    let tokenizer=&program["tokenizer"];
    let bytes=crate::native_program::value_bytes(tokenizer,budget.max_bytes,0)?;
    budget.reserve(bytes.checked_mul(4).ok_or("E_LIMIT: actual tokenizer table memory")?)?;
    budget.charge(bytes.div_ceil(16)+1,cancel)?;
    let pieces=token_pieces(tokenizer)?;let encoder=&program["encoder"];
    let binding=&program["context_encode"];let context_name=binding["input"].as_str().ok_or("E_MODEL: captured context input")?;
    let context=inputs.get(context_name).ok_or("E_CONTEXT: actual user input missing")?;
    let context_bytes=crate::native_program::value_bytes(context,budget.max_bytes,0)?;
    budget.reserve(context_bytes.checked_mul(8).ok_or("E_LIMIT: encoded native context workspace")?)?;
    budget.charge(context_bytes.div_ceil(8)+1,cancel)?;
    let bytes=if binding["textOnly"]==true{context.as_str().ok_or("E_TYPE: actual user text")?.as_bytes().to_vec()}else{serde_json::to_vec(context)?};
    let tokens=encode_bytes(&bytes,tokenizer,&pieces,budget,cancel)?;
    if program["encode_only"]==true{
        if compact{return Err("E_MODEL: acquired Writer representation requires actual learned encoder".into())}
        let capacity=size(program,"token_capacity")?;if tokens.len()>capacity{return Err("E_BUDGET: actual native token sequence exceeds its admitted capacity".into());}
        budget.reserve((capacity as u64).checked_mul(128).ok_or("E_LIMIT: native token and mask projection")?)?;
        let pad=size(tokenizer,"pad")?;let mut values=vec![pad;capacity];
        for(index,&token)in tokens.iter().enumerate(){if token>16_777_216{return Err("E_MODEL: exact native token identity".into());}values[index]=token;}
        budget.charge(u64::try_from(capacity)?,cancel)?;
        return Ok(json!({"tokens":{"shape":[1,capacity],"values":values},"mask":{"shape":[1,1,1,capacity],"values":(0..capacity).map(|i|if i<tokens.len(){1}else{0}).collect::<Vec<_>>()},"tokenCount":tokens.len()}));
    }
    let encoder_input=binding["token_input"].as_str().ok_or("E_MODEL: context token binding")?;
    let encoder_shape=encoder["inputs"][encoder_input]["shape"].as_array().filter(|s|s.len()==2&&s[0]==1).ok_or("E_MODEL: context encoder shape")?;
    let trained=usize::try_from(encoder_shape[1].as_u64().ok_or("E_MODEL: context capacity")?)?;
    let dynamic=program["creatorWindowPolicy"]=="complete-row-separable/1";
    let pad=size(tokenizer,"pad")?;
    // A compact learned observation never encodes synthetic padded rows
    // when the actual signed encoder proves they cannot affect any source
    // rows. Old unrecognized topologies keep their literal normal graph.
    let crop=compact&&tokens.len()<trained&&tokens.len()>=3&&!tokens.contains(&pad)&&
        writing_representation::masked_encoder(encoder,encoder_input,pad,trained);
    let capacity=if crop{tokens.len()}else if dynamic{trained.max(tokens.len())}else{trained};
    if tokens.len()>capacity{return Err("E_BUDGET: complete context exceeds owned admitted capacity".into());}
    let expanded=if capacity!=trained{Some(creator_windows::resize(encoder,
        &BTreeMap::from([(encoder_input.to_owned(),vec![1,capacity])]),encoder_input,budget,cancel)?)}else{None};
    let encoder=expanded.as_ref().unwrap_or(encoder);
    budget.reserve((capacity as u64).checked_mul(96).ok_or("E_LIMIT: native encoder input and mask workspace")?)?;
    let mut values=vec![pad as f32;capacity];for(index,&token)in tokens.iter().enumerate(){if token>16_777_216{return Err("E_MODEL: token index precision".into());}values[index]=token as f32;}
    let arguments=BTreeMap::from([(encoder_input.into(),Tensor::new(vec![1,capacity],values)?)]);
    let encoded=owned_inference::execute(encoder,&arguments,source,budget,cancel)?;
    let output_name=binding["output"].as_str().ok_or("E_MODEL: context output port")?;let output=encoded.get(output_name).ok_or("E_MODEL: actual encoded context missing")?;
    if compact{
        let mut result=writing_representation::pool(output,tokens.len(),budget,cancel)?;
        result["admittedEncoderRows"]=json!(trained);result["executedEncoderRows"]=json!(capacity);
        result["maskedPaddingRemoved"]=json!(crop);return Ok(result)
    }
    budget.reserve(output.bytes()?.checked_mul(24).ok_or("E_LIMIT: typed encoded context result and projection")?)?;
    Ok(json!({"context":{"shape":output.shape,"values":output.values},"mask":{"shape":[1,1,1,capacity],"values":(0..capacity).map(|i|if i<tokens.len(){1}else{0}).collect::<Vec<_>>()},"tokenCount":tokens.len()}))
}

/// A forward program may use a fixed admitted token capacity. Causal attention
/// makes the logits at the actual final prefix token independent of later PAD
/// positions. Exhausting capacity yields incomplete, never implicit truncation.
pub(crate) fn observe_owner_literary_source(program:&Value,literal:&str,source:&dyn ParameterSource,budget:&mut Budget,cancel:&AtomicBool)->Result<Value>{
    semantic::observe_owner_literary_source(program,literal,source,budget,cancel)
}

pub fn decode(program:&Value,inputs:&Value,source:&dyn ParameterSource,budget:&mut Budget,cancel:&AtomicBool)->Result<Value>{
    budget.with_live_scope(|budget|{
        if let Some(result)=semantic::decode(program,inputs,source,budget,cancel)?{Ok(result)}
        else{decode_metered(program,inputs,source,budget,cancel)}
    })
}
#[derive(Clone,Copy)]
enum DecodePhase{Setup=0,Causal=1,Grammar=2,Ranking=3,Validation=4}
struct DecodeWork{
    counts:[u64;5],phase:DecodePhase,last:u64,round:usize,depth:usize,emitted:usize,minimum:usize,nearest:Option<usize>,capacity:usize,
}
impl DecodeWork{
    fn new(work:u64)->Self{Self{counts:[0;5],phase:DecodePhase::Setup,last:work,round:0,depth:0,emitted:0,minimum:0,nearest:None,capacity:0}}
    fn switch(&mut self,phase:DecodePhase,work:u64){
        self.counts[self.phase as usize]=self.counts[self.phase as usize].saturating_add(work.saturating_sub(self.last));
        self.phase=phase;self.last=work;
    }
    fn receipt(&self)->Value{json!({"setup":self.counts[0],"causal":self.counts[1],"grammar":self.counts[2],
        "ranking":self.counts[3],"validation":self.counts[4],"round":self.round,"tokenDepth":self.depth,"emittedBytes":self.emitted,
        "minimumContentBytes":self.minimum,"nearestRemainingBytes":self.nearest,"capacity":self.capacity})}
}
fn decode_metered(program:&Value,inputs:&Value,source:&dyn ParameterSource,budget:&mut Budget,cancel:&AtomicBool)->Result<Value>{
    let mut trace=DecodeWork::new(budget.work);
    let result=decode_traced(program,inputs,source,budget,cancel,&mut trace);
    trace.switch(trace.phase,budget.work);
    let creator=program["creatorWindowPolicy"]=="complete-row-separable/1";
    match result{
        Ok(mut result)=>{if creator{result["bounded_search"]["workAttribution"]=trace.receipt();}Ok(result)},
        Err(failure)if creator&&failure.to_string().starts_with("E_BUDGET: owned inference work")=>
            Err(format!("E_BUDGET: owned inference work; decode attribution {}",trace.receipt()).into()),
        Err(failure)=>Err(failure),
    }
}
fn decode_traced(program:&Value,inputs:&Value,source:&dyn ParameterSource,budget:&mut Budget,cancel:&AtomicBool,trace:&mut DecodeWork)->Result<Value>{
    if program["version"]!=1||program["origin"]!="asterion-developed"{return Err("E_MODEL: owned decode program".into());}
    let policy=&program["policy"];let beam_width=size(policy,"beam_width")?;let mut max_tokens=size(policy,"max_tokens")?;let max_states=size(policy,"max_grammar_states")?;let maximum_results=size(policy,"max_interpretations")?;
    let margin=policy["plausibility_log_margin"].as_f64().filter(|x|x.is_finite()&&*x>=0.0).ok_or("E_POLICY: plausibility margin")?;
    if beam_width==0||max_tokens==0||max_states==0||maximum_results==0{return Err("E_POLICY: decode limits".into());}
    let tokenizer=&program["tokenizer"];
    let tokenizer_bytes=crate::native_program::value_bytes(tokenizer,budget.max_bytes,0)?;
    budget.reserve(tokenizer_bytes.checked_mul(4).ok_or("E_LIMIT: tokenizer projection workspace")?)?;
    budget.charge(tokenizer_bytes.div_ceil(16)+1,cancel)?;
    let bos=size(tokenizer,"bos")?;let eos=size(tokenizer,"eos")?;let pad=size(tokenizer,"pad")?;
    let pieces=token_pieces(tokenizer)?;
    // The calling owned program may derive a value grammar from a pinned native
    // catalog. This affects admissible structure, never linguistic logits or
    // authority: the caller's owned compiler still grounds every decoded value.
    let schema=if let Some(port)=program["schema_input"].as_str(){inputs.get(port).ok_or("E_CONTEXT: owned native value schema missing")?}else{&program["schema"]};
    let tree_derivative=if schema["compactNativeTree"]==true{
        Some(schema["properties"]["derivative"]["const"].as_str().ok_or("E_SCHEMA: compact Creator derivative")?)
    }else{None};
    let schema_extent=crate::native_program::value_bytes(schema,budget.max_bytes,0)?;
    budget.reserve(schema_extent.checked_mul(24).and_then(|n|n.checked_add(16384)).ok_or("E_LIMIT: decoded grammar compilation workspace")?)?;
    budget.charge(schema_extent.div_ceil(4)+1,cancel)?;
    let guide=policy["structural_progress"]==true;
    let grammar=Grammar::new(schema,max_states,guide)?;
    let forward=&program["forward"];let token_input=program["token_input"].as_str().ok_or("E_MODEL: decoder token input")?;let logits_output=program["logits_output"].as_str().ok_or("E_MODEL: decoder logits output")?;
    let shape=forward["inputs"][token_input]["shape"].as_array().ok_or("E_MODEL: token input shape")?;
    if shape.len()!=2||shape[0]!=1{return Err("E_MODEL: deterministic decode token shape".into());}let mut capacity=usize::try_from(shape[1].as_u64().ok_or("E_MODEL: token capacity")?)?;
    let trained_capacity=capacity;
    let input_bytes=crate::native_program::value_bytes(inputs,budget.max_bytes,0)?;
    budget.reserve(input_bytes.checked_mul(4).ok_or("E_LIMIT: retained context projection")?)?;
    budget.charge(input_bytes.div_ceil(16)+1,cancel)?;
    let associations=if program["observedAssociations"]==true{&inputs["visualKnowledge"]}else{&Value::Null};
    if !associations.is_null(){budget.charge(input_bytes,cancel)?;}
    let guidance=crate::knowledge_relations::Guidance::bind(associations,inputs["captured_context"].as_str().unwrap_or_default(),budget,cancel)?;

    let mut prepared=inputs.clone();
    let mut cropped_context=false;
    if let Some(encoder)=program.get("encoder"){
        let binding=&program["context_encode"];
        let context_name=binding["input"].as_str().ok_or("E_MODEL: captured context input")?;
        let encoded_input=inputs.get(context_name).ok_or("E_CONTEXT: captured complete context missing")?;
        let extent=crate::native_program::value_bytes(encoded_input,budget.max_bytes,0)?;
        budget.reserve(extent.checked_mul(8).ok_or("E_LIMIT: captured decoder context workspace")?)?;
        budget.charge(extent.div_ceil(8)+1,cancel)?;
        let bytes=serde_json::to_vec(encoded_input)?;
        let encoded=encode_bytes(&bytes,tokenizer,&pieces,budget,cancel)?;
        let encoder_input=binding["token_input"].as_str().ok_or("E_MODEL: context token binding")?;
        let encoder_shape=encoder["inputs"][encoder_input]["shape"].as_array().filter(|s|s.len()==2&&s[0]==1).ok_or("E_MODEL: context encoder shape")?;
        let admitted=usize::try_from(encoder_shape[1].as_u64().ok_or("E_MODEL: context capacity")?)?;
        if encoded.len()>admitted{return Err("E_BUDGET: complete captured context exceeds admitted capacity; no truncation".into());}
        // New Writing editions may eliminate PAD query rows and the matching
        // cross-attention key extent. This is a true computation reduction,
        // not a new token ceiling or removal of any source token/weight.
        // Old signed editions preserve their serving extent.
        cropped_context=program["writingContextPolicy"]=="exact-masked-context-rows/1"&&encoded.len()<admitted&&
            encoded.len()>=3&&!encoded.contains(&pad)&&writing_representation::masked_encoder(encoder,encoder_input,pad,admitted)&&
            writing_representation::masked_decoder(forward,token_input,admitted);
        let context_rows=if cropped_context{encoded.len()}else{admitted};
        let resized_encoder=if cropped_context{Some(creator_windows::resize(encoder,
            &BTreeMap::from([(encoder_input.to_owned(),vec![1,context_rows])]),encoder_input,budget,cancel)?)}else{None};
        let encoder=resized_encoder.as_ref().unwrap_or(encoder);
        budget.reserve((context_rows as u64).checked_mul(96).ok_or("E_LIMIT: captured decoder token and mask workspace")?)?;
        let mut token_values=vec![pad as f32;context_rows];for(i,token)in encoded.iter().enumerate(){token_values[i]=*token as f32;}
        let encoder_arguments=BTreeMap::from([(encoder_input.into(),Tensor::new(vec![1,context_rows],token_values)?)]);
        let encoded_output=owned_inference::execute(encoder,&encoder_arguments,source,budget,cancel)?;
        let output_name=binding["output"].as_str().ok_or("E_MODEL: encoded context output")?;
        let value=encoded_output.get(output_name).ok_or("E_MODEL: context encoder returned no native value")?;
        let port=binding["native_port"].as_str().ok_or("E_MODEL: native context destination")?;
        budget.reserve(value.bytes()?.checked_mul(24).ok_or("E_LIMIT: captured typed context output workspace")?)?;
        prepared[port]=json!({"shape":value.shape,"values":value.values});
        let mask_port=binding["mask_port"].as_str().ok_or("E_MODEL: context mask port")?;
        prepared[mask_port]=json!({"shape":[1,1,1,context_rows],"values":(0..context_rows).map(|i|if i<encoded.len(){1}else{0}).collect::<Vec<_>>()});
    }
    let mut fixed=BTreeMap::new();let mut fixed_bytes=0u64;
    for (forward_name,input_name)in program["context_inputs"].as_object().ok_or("E_MODEL: native context binding")?{
        let name=input_name.as_str().ok_or("E_MODEL: context port")?;let input=&prepared[name];
        let count=input["values"].as_array().ok_or("E_TYPE: captured numerical context values")?.len()as u64;
        let bytes=count.checked_mul(4).and_then(|n|n.checked_add(512+forward_name.len()as u64)).ok_or("E_LIMIT: native fixed decoder tensors")?;
        budget.reserve(bytes)?;budget.charge(count+1,cancel)?;
        fixed_bytes=fixed_bytes.checked_add(bytes).ok_or("E_LIMIT: aggregate fixed decoder tensors")?;
        fixed.insert(forward_name.clone(),tensor(input)?);
    }
    let dynamic=program["creatorWindowPolicy"]=="complete-row-separable/1"&&policy["windowPolicy"]=="complete-row-separable/1";
    let expanded=if dynamic{
        let native=fixed.get("native").ok_or("E_MODEL: Creator native context")?;
        let mask=fixed.get("native_mask").ok_or("E_MODEL: Creator context mask")?;
        if native.shape.len()!=3||mask.shape!=[1,1,1,native.shape[1]]{return Err("E_MODEL: complete Creator native context".into());}
        capacity=creator_windows::search_capacity(forward,token_input,native.shape[1],trained_capacity,beam_width,budget)?;
        max_tokens=capacity;
        let changes=BTreeMap::from([(token_input.to_owned(),vec![1,capacity]),
            ("native".to_owned(),native.shape.clone()),("native_mask".to_owned(),mask.shape.clone())]);
        Some(creator_windows::resize(forward,&changes,token_input,budget,cancel)?)
    }else if cropped_context{
        let native=fixed.get("native").ok_or("E_MODEL: actual cropped Writer context")?;
        let mask=fixed.get("native_mask").ok_or("E_MODEL: actual cropped Writer context mask")?;
        if native.shape.len()!=3||mask.shape!=[1,1,1,native.shape[1]]{return Err("E_MODEL: exact unpadded Writer native context".into())}
        let changes=BTreeMap::from([("native".to_owned(),native.shape.clone()),("native_mask".to_owned(),mask.shape.clone())]);
        Some(creator_windows::resize(forward,&changes,token_input,budget,cancel)?)
    }else{None};
    let forward=expanded.as_ref().unwrap_or(forward);
    let prefix=inputs.get("prefix_tokens").map(|v|v.as_array().ok_or("E_TYPE: prefix tokens")?.iter().map(|n|Ok(usize::try_from(n.as_u64().ok_or("E_TYPE: prefix token")?)?)).collect::<Result<Vec<_>>>()).transpose()?.unwrap_or_else(||vec![bos]);
    if prefix.is_empty()||prefix.len()>capacity{return Err("E_BUDGET: initial token capacity".into());}
    trace.switch(DecodePhase::Grammar,budget.work);
    let (minimum_bytes,lengths)=grammar.minimum_bytes(budget,cancel)?;
    trace.minimum=minimum_bytes;trace.nearest=guide.then_some(minimum_bytes);trace.capacity=capacity;
    let maximum_piece=pieces.values().map(Vec::len).max().filter(|n|*n>0).ok_or("E_MODEL: empty owned vocabulary")?;
    let minimum_tokens=minimum_bytes.div_ceil(maximum_piece).checked_add(1).ok_or("E_LIMIT: minimum decode steps")?;
    let available=max_tokens.min(capacity-prefix.len()+1);
    if minimum_tokens>available{
        return Ok(json!({"complete":false,"values":[],"decode_policy":policy["revision"],
            "bounded_search":{"beam":beam_width,"tokens":max_tokens,"truncated":true,
                "reason":"schema-exceeds-owned-token-capacity","minimumContentBytes":minimum_bytes,
                "minimumStepsIncludingStop":minimum_tokens,"availableSteps":available,"graphTokenCapacity":capacity}}));
    }
    let initial=grammar.closure(BTreeSet::from([grammar.root.clone()]),budget,cancel)?;
    let slots=(beam_width as u64).checked_mul(2*std::mem::size_of::<Beam>()as u64).ok_or("E_LIMIT: simultaneous beam frontiers")?;
    budget.reserve(slots)?;
    let initial_tree=tree_derivative.map(|_|creator_frontier::Frontier::new(schema["knowledgeDomain"].as_str()));
    let held=beam_memory(prefix.capacity(),0,&initial)?.checked_add(initial_tree.as_ref().map_or(0,|t|t.bytes())).ok_or("E_LIMIT: initial Creator tree frontier")?;budget.reserve(held)?;
    let mut beams=Vec::new();beams.try_reserve_exact(beam_width)?;
    beams.push(Beam{remaining:minimum_bytes,score:0.0,tokens:prefix,states:initial,raw:Vec::new(),held,parent:None,tree:initial_tree});
    let mut finished=Vec::<Finished>::new();let mut discarded=f64::NEG_INFINITY;let mut incomplete=false;let mut capacity_exhausted=false;
    drop(prepared);
    trace.switch(DecodePhase::Causal,budget.work);
    let plan=causal::Plan::prepare(forward,token_input,logits_output,&fixed,capacity,pad,beam_width,source,budget,cancel)?;
    if dynamic&&capacity>trained_capacity&&plan.is_none(){
        return Err("E_BUDGET: expanded Creator window requires budget-admitted causal execution; no truncated result".into());
    }
    let mut pruned=0u64;let mut tree_pruned=0u64;let mut nearest=minimum_bytes;
    for round in 0..max_tokens{
        trace.round=round;trace.switch(DecodePhase::Ranking,budget.work);
        let mut expanded=Vec::new();expanded.try_reserve_exact(beam_width)?;
        for beam in beams.drain(..){
            trace.depth=beam.tokens.len();trace.emitted=beam.raw.len();trace.nearest=guide.then_some(nearest);
            trace.switch(DecodePhase::Causal,budget.work);
            budget.charge(1,cancel)?;
            if beam.tokens.len()>capacity{incomplete=true;capacity_exhausted=true;budget.release(beam.held);continue;}
            let (logits,parent)=if let Some(plan)=&plan{
                let (row,history)=plan.logits(&beam.tokens,beam.parent.as_deref(),budget,cancel)?;
                (row,Some(history))
            }else{
                // Unproven graphs, paged plans and declared hardware routes
                // retain the original checked, full-capacity implementation.
                let tensor=budget.with_live_scope(|budget|{
                    let arguments_bytes=fixed_bytes.checked_add((capacity as u64).checked_mul(4).ok_or("E_LIMIT: decode token tensor")?)
                        .and_then(|n|n.checked_add(512)).ok_or("E_LIMIT: native decoder argument copy")?;
                    budget.reserve(arguments_bytes)?;
                    let mut arguments=fixed.clone();let mut tokens=vec![pad as f32;capacity];
                    for(index,&token)in beam.tokens.iter().enumerate(){if token>16_777_216{return Err("E_MODEL: f32 token index precision".into());}tokens[index]=token as f32;}
                    arguments.insert(token_input.into(),Tensor::new(vec![1,capacity],tokens)?);
                    let mut output=owned_inference::execute(forward,&arguments,source,budget,cancel)?;
                    let output_bytes=output.values().try_fold(0u64,|sum,tensor|->Result<u64>{
                        sum.checked_add(tensor.bytes()?).and_then(|n|n.checked_add(512)).ok_or_else(||"E_LIMIT: retained decoder logits".into())
                    })?;budget.reserve(output_bytes)?;
                    let logits=output.remove(logits_output).ok_or("E_MODEL: decoder logits missing")?;
                    if logits.shape.len()!=3||logits.shape[0]!=1||logits.shape[1]!=capacity{return Err("E_MODEL: decoder logits dimensions".into());}
                    Ok(logits)
                })?;
                (tensor,None)
            };
            let output_bytes=logits.bytes()?.checked_add(512).ok_or("E_LIMIT: beam logits")?;
            budget.reserve(output_bytes)?;
            let vocabulary=logits.shape[2];if eos>=vocabulary{return Err("E_MODEL: stop token outside vocabulary".into());}
            budget.charge((vocabulary as u64).checked_mul(4).ok_or("E_LIMIT: logit normalization work")?,cancel)?;
            let start=if plan.is_some(){0}else{(beam.tokens.len()-1)*vocabulary};let row=&logits.values[start..start+vocabulary];let max=row.iter().copied().fold(f32::NEG_INFINITY,f32::max)as f64;
            let normalizer=libm::log(row.iter().map(|x|libm::exp(*x as f64-max)).sum::<f64>())+max;
            trace.switch(DecodePhase::Validation,budget.work);
            if beam.states.contains(&Vec::new())&&beam.tree.as_ref().is_none_or(|t|t.complete()){
                let parsed=(beam.raw.len()as u64).checked_mul(128).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: completed decode projection")?;
                budget.reserve(parsed)?;budget.charge((beam.raw.len()as u64).div_ceil(8)+1,cancel)?;
                if let Ok(crate::owned_json::StrictValue(value))=serde_json::from_slice(&beam.raw){
                    if schema["nativeTree"]==true||schema["compactNativeTree"]==true{
                        // Linear child visitation and ordered duplicate-key
                        // comparison have real work; account for the whole
                        // parsed representation before admitting the tree.
                        budget.charge((beam.raw.len()as u64).saturating_mul(8).saturating_add(512),cancel)?;
                    }
                    let admitted=if valid(&value,schema) {
                        if schema["semanticBlueprintTree"]==true{creator_tree::expand_blueprint(&value).ok()}
                        else if schema["compactNativeTree"]==true{creator_tree::expand(&value).ok()}else{Some(value)}
                    }else{None};
                    if let Some(value)=admitted{
                        let held=crate::native_program::value_bytes(&value,budget.max_bytes,0)?.checked_mul(4)
                            .and_then(|n|n.checked_add((beam.tokens.len()as u64+1)*16+512)).ok_or("E_LIMIT: finished decode retention")?;
                        budget.reserve(held)?;
                        let mut tokens=beam.tokens.clone();tokens.push(eos);
                        finished.push(Finished{score:beam.score+row[eos]as f64-normalizer,value,tokens});
                    }
                }
                budget.release(parsed);
            }
            if beam.tokens.len()>=capacity&&beam.states.iter().any(|state|!state.is_empty()){capacity_exhausted=true;incomplete=true;}
            let frontier_bytes=if !guide&&guidance.active(){guidance.frontier_bytes()?}else{0};
            let frontier=if frontier_bytes>0{
                budget.reserve(frontier_bytes)?;
                budget.charge(guidance.frontier_work(beam.raw.len())?,cancel)?;
                Some(guidance.frontier(&beam.raw))
            }else{None};
            trace.switch(DecodePhase::Grammar,budget.work);
            let first_bytes=grammar.first_bytes(&beam.states,budget,cancel)?;
            for (&token,piece)in pieces.iter().filter(|_|beam.tokens.len()<capacity){
                trace.switch(DecodePhase::Grammar,budget.work);
                budget.charge(1,cancel)?;
                if token>=vocabulary{return Err("E_MODEL: owned tokenizer exceeds output vocabulary".into());}
                if piece.first().is_some_and(|byte|!first_bytes[*byte as usize]){continue;}
                let states=grammar.consume(&beam.states,&beam.raw,piece,budget,cancel)?;if states.is_empty(){continue;}
                let tree=if let (Some(frontier),Some(derivative))=(&beam.tree,tree_derivative){
                    let Some(next)=frontier.extend(&beam.raw,piece,derivative,budget,cancel)?else{tree_pruned+=1;continue;};
                    Some(next)
                }else{None};
                let tree_bytes=tree.as_ref().map_or(0,|t|t.bytes());budget.reserve(tree_bytes)?;
                let remaining=if guide{grammar.remaining(&states,&lengths,budget,cancel)?.max(tree.as_ref().map_or(0,|t|t.remaining()))}else{0};
                if guide{
                    nearest=nearest.min(remaining);trace.nearest=Some(nearest);
                    let slots=(capacity-beam.tokens.len()-1).min(max_tokens.saturating_sub(round+2));
                    if remaining.div_ceil(maximum_piece)>slots||round+1>=max_tokens{
                        budget.release(tree_bytes);pruned+=1;incomplete=true;capacity_exhausted=true;continue
                    }
                }
                trace.switch(DecodePhase::Ranking,budget.work);
                let score=beam.score+row[token]as f64-normalizer;
                // Guidance that depends on the actual enlarged raw prefix
                // retains the checked original path. E09's structural
                // frontier already knows the exact remaining lower bound.
                let slot=if guide||!guidance.active(){
                    let transient=states_memory(&states)?;budget.reserve(transient)?;
                    let selected=lazy_slot(&expanded,score,&beam.tokens,token,remaining,beam_width,budget,cancel);
                    budget.release(transient);
                    let selected=selected?;
                    if selected==BeamSlot::Reject{budget.release(tree_bytes);discarded=discarded.max(score);continue;}
                    Some(selected)
                }else{None};
                let count=beam.raw.len().checked_add(piece.len()).ok_or("E_LIMIT: actual decoded byte extent")?;
                let held=beam_memory(beam.tokens.len().checked_add(1).ok_or("E_LIMIT: native token count")?,count,&states)?
                    .checked_add(tree_bytes).ok_or("E_LIMIT: Creator tree beam")?;
                budget.reserve(held-tree_bytes)?;
                budget.charge((count as u64).checked_add(beam.tokens.len()as u64+1).and_then(|n|n.checked_add(expanded.len()as u64))
                    .ok_or("E_LIMIT: beam copy and insertion work")?,cancel)?;
                let mut tokens=Vec::new();tokens.try_reserve_exact(beam.tokens.len()+1)?;
                tokens.extend_from_slice(&beam.tokens);tokens.push(token);
                let mut raw=Vec::new();raw.try_reserve_exact(count)?;raw.extend_from_slice(&beam.raw);raw.extend_from_slice(piece);
                let remaining=if let Some(progress)=frontier.as_ref(){
                    budget.charge(guidance.remaining_work(count)?,cancel)?;
                    guidance.remaining(&raw,progress)
                }else{remaining};
                let candidate=Beam{remaining,score,tokens,states,raw,held,parent:parent.clone(),tree};
                if let Some(slot)=slot{apply_slot(&mut expanded,candidate,slot,&mut discarded,budget);}
                else{insert_beam(&mut expanded,candidate,beam_width,&mut discarded,budget);}
            }
            drop(frontier);budget.release(frontier_bytes);
            drop(logits);budget.release(output_bytes);budget.release(beam.held);
        }
        if expanded.is_empty(){break;}
        if let Some(best)=finished.iter().map(|f|f.score).max_by(f64::total_cmp){
            expanded.retain(|candidate|{if candidate.score>=best-margin{true}else{budget.release(candidate.held);false}});
        }
        beams=expanded;if beams.is_empty(){break;}
    }
    trace.switch(DecodePhase::Validation,budget.work);
    if !beams.is_empty(){incomplete=true;}
    let best=finished.iter().map(|f|f.score).max_by(f64::total_cmp).unwrap_or(f64::NEG_INFINITY);
    incomplete|=discarded.is_finite()&&discarded>=best-margin;
    finished.sort_by(|a,b|b.score.total_cmp(&a.score).then_with(||a.tokens.cmp(&b.tokens)));
    let mut seen=BTreeSet::new();let mut unique=Vec::new();let mut distinct=0usize;
    for result in finished{if result.score>=best-margin{
        let key=serde_json::to_vec(&result.value)?;if !seen.insert(key){continue;}distinct+=1;
        // finished is already ordered by measured native log probability.
        // Deduplication must preserve that order rather than re-sort by JSON.
        if unique.len()<maximum_results{unique.push(json!({"value":result.value,"log_probability":result.score,"tokens":result.tokens}));}
    }}
    if !associations.is_null(){
        guidance.annotation_budget(unique.len(),capacity,budget,cancel)?;
        guidance.annotate(&mut unique);
    }
    if distinct>maximum_results||unique.is_empty(){incomplete=true;}
    let reason=if unique.is_empty(){if capacity_exhausted{"owned-token-capacity-exhausted"}else{"no-complete-value-in-bounded-search"}}
        else if incomplete{"alternatives-remain-unevaluated"}else{"completed"};
    Ok(json!({"complete":!incomplete,"values":unique,
        "decode_policy":policy["revision"],"bounded_search":{"beam":beam_width,"tokens":max_tokens,"truncated":incomplete,
            "reason":reason,"graphTokenCapacity":capacity,"minimumContentBytes":minimum_bytes,"capacityExhausted":capacity_exhausted,
            "structuralProgress":guide,"capacityPruned":pruned,"invalidTreePrefixesPruned":tree_pruned,"nearestRemainingBytes":if guide{Some(nearest)}else{None},
            "distinctCompletedValues":distinct}}))
}


#[cfg(test)]
mod future_frontier_admission{
    use super::*;
    #[test]fn first_byte_admission_preserves_exact_successors_and_piece_traversal()->Result<()>{
        let cancel=AtomicBool::new(false);
        // A fixture with required/optional fields, escapes, multibyte text,
        // a bounded number and a union. The complete validator still owns
        // field order, number termination and the UTF-8 byte extent.
        let schema=json!({"type":"object","properties":{
            "name":{"type":"string","maxLength":20},
            "value":{"oneOf":[{"const":"x"},{"type":"integer","minimum":-3,"maximum":20,"maxDigits":2}]},
            "optional":{"type":"boolean"}},"required":["name","value"],"additionalProperties":false});
        let grammar=Grammar::new(&schema,4096,true)?;
        let samples=[br#"{"name":"x","value":5}"#.as_slice(),br#"{"optional":true,"value":-3,"name":"\u0041"}"#.as_slice(),
            r#"{"value":"x","name":"é😀"}"#.as_bytes()];
        for sample in samples{
            let mut budget=Budget::new(64<<20,100_000_000);
            let mut frontier=grammar.closure(BTreeSet::from([grammar.root.clone()]),&mut budget,&cancel)?;
            for (index,&byte) in sample.iter().enumerate(){
                let mask=grammar.first_bytes(&frontier,&mut budget,&cancel)?;
                for next in 0..=255u8{
                    let baseline=grammar.step(&frontier,next,&sample[..index],&[next],&mut budget,&cancel)?;
                    if !baseline.is_empty(){assert!(mask[next as usize],"admitted byte {next} at {index}");}
                    let actual=grammar.consume(&frontier,&sample[..index],&[next],&mut budget,&cancel)?;
                    assert_eq!(actual,baseline);
                }
                let suffix=&sample[index..(index+4).min(sample.len())];
                let mut baseline=frontier.clone();
                for (i,&next) in suffix.iter().enumerate(){baseline=grammar.step(&baseline,next,&sample[..index],&suffix[..=i],&mut budget,&cancel)?;if baseline.is_empty(){break;}}
                assert_eq!(grammar.consume(&frontier,&sample[..index],suffix,&mut budget,&cancel)?,baseline);
                frontier=grammar.step(&frontier,byte,&sample[..index],&[byte],&mut budget,&cancel)?;
                assert!(!frontier.is_empty());
            }
            assert!(frontier.contains(&Vec::new()));
        }
        Ok(())
    }
    #[test]fn lazy_ranking_matches_eager_beams_including_ties_and_structural_lane()->Result<()>{
        let c=AtomicBool::new(false);
        for width in [1,2,4,8]{
            let mut a=Vec::new();let mut z=Vec::new();let mut da=f64::NEG_INFINITY;let mut dz=da;
            let mut ba=Budget::new(64<<20,10_000_000);let mut bz=Budget::new(64<<20,10_000_000);
            for i in 0..250usize{
                let prefix=vec![1,(i*7)%11,(i*3)%13];let token=(i*11)%23;
                let score=-(((i*17)%19)as f64);let remaining=(i*13)%29;let mut tokens=prefix.clone();tokens.push(token);
                let beam=Beam{remaining,score,tokens,states:BTreeSet::new(),raw:vec![],held:64,parent:None,tree:None};
                ba.reserve(beam.held)?;insert_beam(&mut a,beam.clone(),width,&mut da,&mut ba);
                let slot=lazy_slot(&z,score,&prefix,token,remaining,width,&mut bz,&c)?;
                if slot==BeamSlot::Reject{dz=dz.max(score);}else{bz.reserve(beam.held)?;apply_slot(&mut z,beam,slot,&mut dz,&mut bz);}
                assert_eq!(a.iter().map(|v|(&v.tokens,v.score,v.remaining)).collect::<Vec<_>>(),z.iter().map(|v|(&v.tokens,v.score,v.remaining)).collect::<Vec<_>>());
                assert_eq!(da,dz);assert_eq!(ba.live_bytes,bz.live_bytes);
            }
        }
        Ok(())
    }
    #[test]fn malformed_complete_tree_cannot_enter_the_finished_frontier(){
        let valid=json!({"root":0,"nodes":[{"id":0,"kind":"object","entries":[{"key":"source","value":1},{"key":"methods","value":2}]},
            {"id":1,"kind":"string","value":"original"},{"id":2,"kind":"array","items":[3]},{"id":3,"kind":"integer","value":7}]});
        assert!(valid_native_tree(&valid));
        let mut duplicate=valid.clone();duplicate["nodes"][0]["entries"][1]["value"]=json!(1);
        assert!(!valid_native_tree(&duplicate));
        let mut bad_id=valid.clone();bad_id["nodes"][2]["id"]=json!(3);
        assert!(!valid_native_tree(&bad_id));
        let mut back=valid.clone();back["nodes"][2]["items"][0]=json!(0);
        assert!(!valid_native_tree(&back));
        let mut duplicate_key=valid.clone();duplicate_key["nodes"][0]["entries"][1]["key"]=json!("source");
        assert!(!valid_native_tree(&duplicate_key));
    }
    #[test]fn required_array_prefix_is_checked_by_traversal_and_validation()->Result<()>{
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(64<<20,10_000_000);
        let schema=json!({"type":"array","minItems":2,"maxItems":3,
            "prefixItems":[{"type":"object","properties":{"id":{"const":0},"kind":{"const":"object"}}}],
            "items":{"type":"integer","minimum":1,"maximum":9,"maxDigits":1}});
        let grammar=Grammar::new(&schema,1024,true)?;
        for (literal,expected) in [(br#"[{"id":0,"kind":"object"},2]"#.as_slice(),true),
            (br#"[{"kind":"object","id":0},2,9]"#.as_slice(),true),(b"[null,2]".as_slice(),false),
            (br#"[{"id":0,"kind":"object"}]"#.as_slice(),false),(br#"[{"id":1,"kind":"object"},2]"#.as_slice(),false)]{
            let initial=grammar.closure(BTreeSet::from([grammar.root.clone()]),&mut budget,&cancel)?;
            let state=grammar.consume(&initial,&[],literal,&mut budget,&cancel)?;
            assert_eq!(state.contains(&Vec::new()),expected);
            let value:Value=serde_json::from_slice(literal)?;
            assert_eq!(valid(&value,&schema),expected);
        }
        Ok(())
    }
    #[test]fn a_denied_grammar_expansion_restores_temporary_live_bytes_without_refunding_work()->Result<()>{
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(1024,100_000);
        budget.reserve(32)?;
        let grammar=Grammar{guide:false,atoms:vec![Atom::Choice(vec![vec![Cursor{atom:1,offset:0}];16]),Atom::Literal(b"x".to_vec())],
            root:vec![Cursor{atom:0,offset:0}],max_states:20};
        assert!(grammar.closure(BTreeSet::from([grammar.root.clone()]),&mut budget,&cancel).is_err());
        assert_eq!(budget.live_bytes,32);assert!(budget.work>0);
        Ok(())
    }
}

#[cfg(test)]
mod compact_creator_contract_tests{
    use super::*;
    use std::io::Read;
    #[test]fn complete_file_compact_provider_admits_typed_preorder()->Result<()>{
        let mut raw=Vec::new();
        flate2::read::GzDecoder::new(include_bytes!("creator_provider_k02.json.gz").as_slice()).read_to_end(&mut raw)?;
        let bundle:Value=serde_json::from_slice(&raw)?;
        let wire=json!({"derivative":"K02","nodes":[{"o":["assertions","content","data","derivative","discovery","exports","mechanisms","objects","operations","relations","uncertainty"]},
            {"a":0},{"o":[]},{"o":["f","i"]},{"n":1.0},{"i":1},{"s":"K02"},{"o":[]},{"o":[]},{"a":0},{"a":0},{"o":[]},{"a":0},{"a":1},{"s":"é"}]});
        let schema=&bundle["value_schema"];
        let tree=creator_tree::expand(&wire)?;
        let wire=if schema["semanticBlueprintTree"]==true{creator_tree::compact_blueprint(&tree)?}else{wire};
        let g=Grammar::new(schema,4096,true)?;
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<26,100_000_000);
        let bytes=serde_json::to_vec(&wire)?;
        let initial=g.closure(BTreeSet::from([g.root.clone()]),&mut b,&c)?;
        assert!(g.consume(&initial,&[],&bytes,&mut b,&c)?.contains(&Vec::new()));
        assert!(valid(&wire,schema));
        // Real grammar and incremental connectedness must accept the same
        // typed proposal for arbitrary tokenizer piece boundaries.
        for stride in [1,3,11,bytes.len()] {
            let mut f=creator_frontier::Frontier::new(schema["knowledgeDomain"].as_str());
            let mut cursor=0;
            while cursor<bytes.len(){
                let end=(cursor+stride).min(bytes.len());
                f=f.extend(&bytes[..cursor],&bytes[cursor..end],"K02",&mut b,&c)?
                    .ok_or("E_TREE: actual compact teacher frontier rejected")?;
                cursor=end;
            }
            assert!(f.complete());
        }
        let rebuilt=if schema["semanticBlueprintTree"]==true{creator_tree::expand_blueprint(&wire)?}else{creator_tree::expand(&wire)?};
        assert_eq!(rebuilt,tree);
        let mut broken=wire;broken["nodes"].as_array_mut().unwrap().pop();
        assert!(if schema["semanticBlueprintTree"]==true{creator_tree::expand_blueprint(&broken).is_err()}else{creator_tree::expand(&broken).is_err()});
        Ok(())
    }
}
