//! One-pass strict JSON population scan with exact byte retention. The
//! original document may exceed memory: only raw blocks, open-object key
//! sets and one bounded selected record occupy the active working set.
use super::*;
use serde::de::{self,DeserializeSeed};
use std::{cell::{Cell,RefCell},io::{self,Read}};

const BLOCK:usize=64<<10;
struct Window{position:Cell<u64>,limit:Cell<u64>,allowance:u64}
impl Window{
    fn arm(&self){self.limit.set(self.position.get().saturating_add(self.allowance));}
    fn unlimit(&self){self.limit.set(u64::MAX);}
}
fn io_error(error:impl std::fmt::Display)->io::Error{io::Error::other(error.to_string())}
struct Capture<'a,R,F,G>{
    input:R,window:&'a Window,extent:u64,loaded:u64,buffer:Vec<u8>,first:usize,last:usize,
    sha:Sha256,reserve:F,retain:G,
}
impl<R:Read,F:FnMut(u64)->Result<()>,G:FnMut(u64,&[u8])->Result<()>> Read for Capture<'_,R,F,G>{
    fn read(&mut self,out:&mut [u8])->io::Result<usize>{
        if out.is_empty()||self.window.position.get()==self.extent{return Ok(0);}
        let allowance=self.window.limit.get().saturating_sub(self.window.position.get());
        if allowance==0{return Err(io_error("E_RESOURCE_EXHAUSTED: one Fusion JSON token or selected record exceeds the active parse grant"));}
        if self.first==self.last{
            let size=usize::try_from((self.extent-self.loaded).min(BLOCK as u64)).map_err(io_error)?;
            if size==0{return Err(io_error("E_INTEGRITY: original JSON stream frontier"));}
            (self.reserve)(size as u64).map_err(io_error)?;
            self.input.read_exact(&mut self.buffer[..size])?;
            self.sha.update(&self.buffer[..size]);
            (self.retain)(self.loaded,&self.buffer[..size]).map_err(io_error)?;
            self.loaded+=size as u64;self.first=0;self.last=size;
        }
        let n=out.len().min(self.last-self.first).min(usize::try_from(allowance).unwrap_or(usize::MAX));
        out[..n].copy_from_slice(&self.buffer[self.first..self.first+n]);self.first+=n;
        self.window.position.set(self.window.position.get()+n as u64);Ok(n)
    }
}
type Emit<'a>=dyn FnMut(&str,&Value,&str)->Result<()>+'a;
struct Enumeration<'a>{
    groups:BTreeMap<String,Value>,seen:BTreeSet<String>,authority:BTreeMap<String,Value>,seen_authority:BTreeSet<String>,
    window:&'a Window,emit:&'a mut Emit<'a>,
    count:u64,keys:u64,key_limit:u64,
}
impl Enumeration<'_>{
    fn row(&mut self,path:&str,row:&Value,field:&str)->Result<()>{
        if !row.is_object()||operative::field(row,field)?.is_empty(){return Err("E_IDENTITY: original JSON record has no exact canonical identity".into());}
        (self.emit)(path,row,field)?;self.count=self.count.checked_add(1).ok_or("E_LIMIT: exact source population")?;Ok(())
    }
    fn mark(&mut self,path:&str)->Result<()>{
        if !self.seen.insert(path.to_owned()){return Err("E_CONFLICT: source population reached twice".into());}Ok(())
    }
    // A selected record may itself contain separately declared child
    // populations. They are checked against the actual parsed record, never
    // skipped or enumerated a second time by the outer stream visitor.
    fn captured(&mut self,path:&str,value:&Value,include_self:bool)->Result<()>{
        let prefix=format!("{path}/");
        for(locator,expected)in &self.authority{
            if (include_self&&locator==path)||locator.starts_with(&prefix){
                let relative=locator.strip_prefix(path).ok_or("E_INTEGRITY: authority evidence locator")?;
                if value.pointer(relative)!=Some(expected)||!self.seen_authority.insert(locator.clone()){
                    return Err("E_INTEGRITY: actual raw authority value differs from its pinned evidence or was visited twice".into());
                }
            }
        }
        let matches=self.groups.iter().filter(|(p,_)|(include_self&&p.as_str()==path)||p.starts_with(&prefix))
            .map(|(p,g)|(p.clone(),g.clone())).collect::<Vec<_>>();
        for (locator,group) in matches{
            let relative=locator.strip_prefix(path).ok_or("E_INTEGRITY: source record pointer")?;
            let selected=value.pointer(relative).ok_or("E_INTEGRITY: declared nested source population not found")?;
            self.mark(&locator)?;
            let field=operative::field(&group,"idField")?;
            match group["kind"].as_str(){
                Some("array")=>{
                    let rows=selected.as_array().ok_or("E_SCHEMA: expected original JSON record array")?;
                    if Some(rows.len()as u64)!=group["count"].as_u64(){return Err("E_INTEGRITY: original source record count differs from pin".into());}
                    for(i,row)in rows.iter().enumerate(){self.row(&format!("{locator}/{i}"),row,field)?;}
                },
                Some("object")=>{if group["count"]!=1{return Err("E_SCHEMA: single original object count".into());}self.row(&locator,selected,field)?;},
                _=>return Err("E_SCHEMA: source population layout".into()),
            }
        }Ok(())
    }
}
fn child(path:&str,key:&str)->Result<String>{
    let escaped=key.replace('~',"~0").replace('/',"~1");
    let result=format!("{path}/{escaped}");
    if result.len()>4096{return Err("E_RESOURCE: source record locator extent".into());}Ok(result)
}
struct Seed<'s,'a>{index:&'s mut Enumeration<'a>,path:String}
impl<'de> DeserializeSeed<'de> for Seed<'_,'_>{
    type Value=();
    fn deserialize<D:Deserializer<'de>>(self,d:D)->std::result::Result<(),D::Error>{
        self.index.window.arm();
        if self.index.authority.contains_key(&self.path)||self.index.groups.get(&self.path).is_some_and(|group|group["kind"]=="object"){
            let Strict(value)=Strict::deserialize(d)?;
            self.index.captured(&self.path,&value,true).map_err(de::Error::custom)
        }else{d.deserialize_any(Scan{index:self.index,path:self.path})}
    }
}
struct Scan<'s,'a>{index:&'s mut Enumeration<'a>,path:String}
impl Scan<'_,'_>{
    fn primitive<E:de::Error>(self)->std::result::Result<(),E>{
        if self.index.groups.contains_key(&self.path){return Err(E::custom("E_SCHEMA: declared population is not its pinned array or object"));}
        Ok(())
    }
}
impl<'de> Visitor<'de> for Scan<'_,'_>{
    type Value=();
    fn expecting(&self,f:&mut fmt::Formatter<'_>)->fmt::Result{f.write_str("strict streamed Fusion JSON")}
    fn visit_bool<E:de::Error>(self,_:bool)->std::result::Result<(),E>{self.primitive()}
    fn visit_i64<E:de::Error>(self,_:i64)->std::result::Result<(),E>{self.primitive()}
    fn visit_u64<E:de::Error>(self,_:u64)->std::result::Result<(),E>{self.primitive()}
    fn visit_f64<E:de::Error>(self,_:f64)->std::result::Result<(),E>{self.primitive()}
    fn visit_str<E:de::Error>(self,_:&str)->std::result::Result<(),E>{self.primitive()}
    fn visit_unit<E:de::Error>(self)->std::result::Result<(),E>{self.primitive()}
    fn visit_seq<A:SeqAccess<'de>>(self,mut a:A)->std::result::Result<(),A::Error>{
        let mut ordinal=0u64;
        if let Some(group)=self.index.groups.get(&self.path).cloned(){
            if group["kind"]!="array"{return Err(de::Error::custom("E_SCHEMA: declared array population"));}
            self.index.mark(&self.path).map_err(de::Error::custom)?;
            let field=operative::field(&group,"idField").map_err(de::Error::custom)?;
            let expected=group["count"].as_u64().ok_or_else(||de::Error::custom("E_SCHEMA: source population count"))?;
            loop{
                self.index.window.arm();
                let Some(Strict(value))=a.next_element::<Strict>()? else{break;};
                if ordinal>=expected{return Err(de::Error::custom("E_INTEGRITY: original source population exceeds declared count"));}
                let path=child(&self.path,&ordinal.to_string()).map_err(de::Error::custom)?;
                self.index.row(&path,&value,field).map_err(de::Error::custom)?;
                self.index.captured(&path,&value,true).map_err(de::Error::custom)?;
                ordinal=ordinal.checked_add(1).ok_or_else(||de::Error::custom("E_LIMIT: source ordinal"))?;
            }
            if ordinal!=expected{return Err(de::Error::custom("E_INTEGRITY: original source population count differs"));}
        }else{
            loop{
                self.index.window.arm();
                let path=child(&self.path,&ordinal.to_string()).map_err(de::Error::custom)?;
                if a.next_element_seed(Seed{index:&mut *self.index,path})?.is_none(){break;}
                ordinal=ordinal.checked_add(1).ok_or_else(||de::Error::custom("E_LIMIT: source ordinal"))?;
            }
        }Ok(())
    }
    fn visit_map<A:MapAccess<'de>>(self,mut a:A)->std::result::Result<(),A::Error>{
        if self.index.groups.contains_key(&self.path){return Err(de::Error::custom("E_SCHEMA: expected original record array"));}
        let mut names=BTreeSet::<String>::new();let mut reserved=0u64;
        loop{
            self.index.window.arm();
            let Some(key)=a.next_key::<String>()? else{break;};
            let cost=(key.len()as u64).checked_add(128).ok_or_else(||de::Error::custom("E_LIMIT: source object key extent"))?;
            self.index.keys=self.index.keys.checked_add(cost).filter(|n|*n<=self.index.key_limit).ok_or_else(||de::Error::custom("E_RESOURCE_EXHAUSTED: open JSON object keys"))?;
            reserved+=cost;
            let path=child(&self.path,&key).map_err(de::Error::custom)?;
            if !names.insert(key){return Err(de::Error::custom("duplicate legacy JSON key"));}
            self.index.window.arm();
            a.next_value_seed(Seed{index:&mut *self.index,path})?;
        }
        self.index.keys-=reserved;Ok(())
    }
}
pub(super) fn retain(store:&mut Store<'_,'_,'_>,mut input:impl Read,name:&str,entry:&Value,mut pending:MerkleMap,replay:bool)
    ->Result<(Option<Digest>,MerkleMap,u64)>{
    let extent=entry["bytes"].as_u64().ok_or("E_SCHEMA: original member extent")?;
    let memory=store.budget.borrow().limits.memory_bytes;
    if memory<2<<20||extent>store.budget.borrow().limits.read_bytes.saturating_sub(store.budget.borrow().read_bytes){
        return Err("E_RESOURCE_EXHAUSTED: original JSON streaming grant".into());
    }
    let window=Window{position:Cell::new(0),limit:Cell::new(0),allowance:memory/32};
    window.arm();
    let shared=RefCell::new(store);
    let mut blocks=MerkleMap::default();
    let mut capture=Capture{input:&mut input,window:&window,extent,loaded:0,buffer:vec![0;BLOCK],first:0,last:0,sha:Sha256::new(),
        reserve:|size:u64|->Result<()>{shared.borrow().budget.borrow_mut().charge(size.checked_mul(4).ok_or("E_LIMIT: streaming parse work")?,size)},
        retain:|offset:u64,bytes:&[u8]|->Result<()>{
            if !replay{
                let mut held=shared.borrow_mut();let store=&mut **held;
                let hash=store.put(ChunkKind::NATIVE,bytes)?;
                blocks=blocks.insert(store,&offset.to_be_bytes(),hash)?;
            }Ok(())
        }};
    let groups=entry["populations"].as_array().map(|rows|rows.iter().map(|group|Ok((operative::field(group,"pointer")?.to_owned(),group.clone())))
        .collect::<Result<BTreeMap<_,_>>>()).transpose()?.unwrap_or_default();
    let authority=entry.get("authorityValues").and_then(Value::as_object).map(|values|values.iter().map(|(k,v)|(k.clone(),v.clone())).collect::<BTreeMap<_,_>>()).unwrap_or_default();
    let mut emit=|pointer:&str,row:&Value,field:&str|->Result<()>{
        if replay{return Ok(());}
        let mut held=shared.borrow_mut();let store=&mut **held;
        store.budget.borrow_mut().charge(1,0)?;
        let key=origin_key(name,pointer);
        if pending.get(store,&key)?.is_some(){return Err("E_CONFLICT: overlapping original JSON record declarations".into());}
        let record=json!({"member":name,"pointer":pointer,"canonicalId":operative::field(row,field)?,"precedence":entry["precedence"],"record":row});
        let hash=raw_put(store,&record)?;pending=pending.insert(store,&key,hash)?;Ok(())
    };
    let count={
        let mut enumeration=Enumeration{groups,seen:BTreeSet::new(),authority,seen_authority:BTreeSet::new(),window:&window,emit:&mut emit,count:0,keys:0,key_limit:memory/16};
        let mut decoder=serde_json::Deserializer::from_reader(&mut capture);
        Seed{index:&mut enumeration,path:String::new()}.deserialize(&mut decoder)?;
        window.unlimit();decoder.end()?;
        if enumeration.seen.len()!=enumeration.groups.len()||enumeration.seen_authority.len()!=enumeration.authority.len(){
            return Err("E_INCOMPLETE: not every declared original population and authority value was actually encountered".into());
        }
        enumeration.count
    };
    if capture.loaded!=extent||window.position.get()!=extent||entry["sha256"]!=format!("{:x}",capture.sha.clone().finalize()){
        return Err("E_INTEGRITY: streamed original member extent or checksum differs from owner pin".into());
    }
    drop(capture);
    shared.borrow().budget.borrow_mut().charge(1,1)?;
    let mut tail=[0u8;1];if input.read(&mut tail)?!=0{return Err("E_INTEGRITY: source exceeds pinned member extent".into());}
    Ok((blocks.root,pending,count))
}

#[cfg(test)]
mod future_stream_fixtures{
    use super::*;
    #[test]fn stream_population_is_independent_of_chunk_boundaries(){
        let directory=tempfile::tempdir().unwrap();
        let mut writer=Writer::create(directory.path().join("stream.ast"),crate::neutral::container::ReadLimits::default()).unwrap();
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(operative::Limits{work:100_000_000,read_bytes:64<<20,output_bytes:64<<20,..Default::default()},&cancel);
        let mut store=Store{writer:&mut writer,budget:RefCell::new(&mut budget)};
        let bytes=format!("{{\"padding\":\"{}\",\"rows\":[{{\"id\":\"CH000001\"}},{{\"id\":\"CH000002\"}}]}}","x".repeat(BLOCK+11)).into_bytes();
        let entry=json!({"role":"original","precedence":0,"bytes":bytes.len(),"sha256":format!("{:x}",Sha256::digest(&bytes)),
            "populations":[{"pointer":"/rows","kind":"array","idField":"id","count":2}]});
        let(root,pending,count)=retain(&mut store,bytes.as_slice(),"characters.json",&entry,MerkleMap::default(),false).unwrap();
        assert_eq!(count,2);let root=MerkleMap{root};
        assert_eq!(store.get(root.get(&store,&0u64.to_be_bytes()).unwrap().unwrap()).unwrap().bytes,&bytes[..BLOCK]);
        let hash=pending.get(&store,&origin_key("characters.json","/rows/1")).unwrap().unwrap();
        assert_eq!(raw_json(&store,hash).unwrap()["record"]["id"],"CH000002");
    }
}
