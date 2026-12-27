//! Share explicitly authored *inheritable* semantic/physical affordances
//! along the actual K02 taxonomy. A taxonomy's mere grouping is not a
//! physical law. Only a signed branch's explicit declaration can transfer,
//! and an exact direct lexical fact always takes precedence. The original
//! frozen atom remains byte-identical; inherited evidence is a separate
//! source record, not a rewrite of its definition.
use super::{Budget,Result,Value,json,strings,selectable_leaf};
use std::collections::{BTreeMap,BTreeSet,VecDeque};

const FIELD:&str="inheritableAffordances";
pub(super) struct Index<'a>{
    nodes:&'a BTreeMap<String,Value>,
    parents:BTreeMap<&'a str,BTreeSet<&'a str>>,
}
fn valid_path(path:&str)->bool{
    // These fields identify this *particular* source atom or region, not
    // shared category semantics. They must never be inherited as a new
    // leaf's identity, native geometry, or scene-binding authority.
    path.starts_with('/')&&path.len()>1&&
        !matches!(path.split('/').nth(1),Some("id"|"name"|"label"|"children"|"leaves"|"kind"|"canonical"|"selectable"|"eligible"|"sceneBinding"|"inheritableAffordances"))&&
        !path.as_bytes().iter().enumerate().any(|(i,&c)|c==b'~'&&!matches!(path.as_bytes().get(i+1),Some(b'0'|b'1')))
}
// A direct explicit null, scalar parent or array is authoritative. A
// missing child of a direct nonempty object can still inherit that exact
// child's separately authored value; do not splice through another type.
fn direct_blocks(native:&Value,path:&str)->bool{
    if native.pointer(path).is_some(){return true}
    let mut prefix=path;
    while let Some((parent,_))=prefix.rsplit_once('/'){
        if parent.is_empty(){break}
        if let Some(value)=native.pointer(parent){if !value.is_object(){return true}}
        prefix=parent;
    }
    false
}
fn reserve(held:&mut u64,n:u64,b:&Budget<'_>)->Result<()>{
    *held=held.checked_add(n).filter(|n|*n<=b.limits.memory_bytes/8).ok_or("E_RESOURCE_EXHAUSTED: Theme affordance inheritance index")?;Ok(())
}
impl<'a> Index<'a>{
    pub(super) fn new(nodes:&'a BTreeMap<String,Value>,roots:&[String],b:&mut Budget<'_>)->Result<Option<Self>>{
        let mut declared=false;
        for row in nodes.values(){b.charge(1,0)?;declared|=row.get(FIELD).is_some();}
        if !declared{return Ok(None)}
        let mut parents=BTreeMap::<&str,BTreeSet<&str>>::new();let mut seen=BTreeSet::new();let mut pending=VecDeque::new();let mut held=0;
        for root in roots{
            let (id,_)=nodes.get_key_value(root).ok_or("E_REFERENT: authored Theme inheritance root")?;
            pending.push_back(id.as_str());
        }
        while let Some(id)=pending.pop_front(){
            b.branch()?;
            if !seen.insert(id){continue}
            reserve(&mut held,id.len()as u64+128,b)?;
            let row=&nodes[id];
            if selectable_leaf(row,id){continue}
            if let Some(values)=row.get(FIELD){
                let fields=values.as_object().ok_or("E_TYPE: explicitly inheritable atom affordances")?;
                for path in fields.keys(){b.charge(path.len()as u64+1,0)?;if !valid_path(path){return Err("E_SCOPE: exact semantic inheritance affordance pointer required".into());}}
            }
            for key in ["children","leaves"]{for child in strings(&row[key])?{
                b.charge(1,0)?;
                let (candidate,_)=nodes.get_key_value(&child).ok_or("E_REFERENT: actual authored inheritance child")?;
                let child=candidate.as_str();
                if parents.entry(child).or_default().insert(id){
                    reserve(&mut held,child.len()as u64+id.len()as u64+192,b)?;
                    pending.push_back(child);
                }
            }}
        }
        Ok(Some(Self{nodes,parents}))
    }
    /// The closest declaration on *each independent parent path* is the
    /// authority. No arbitrary parent order, path length or majority vote
    /// settles incompatible declarations. An explicit null is an authored
    /// opt-out for this path; it does not become a synthetic zero value.
    pub(super) fn resolve(&self,leaf:&str,b:&mut Budget<'_>)->Result<Value>{
        let native=self.nodes.get(leaf).ok_or("E_REFERENT: actual selected Theme atom")?;
        let mut keys=BTreeSet::<&str>::new();let mut visited=BTreeSet::new();let mut held=0u64;
        let mut pending=self.parents.get(leaf).into_iter().flatten().copied().collect::<VecDeque<_>>();
        while let Some(id)=pending.pop_front(){
            b.branch()?;if !visited.insert(id){continue}
            reserve(&mut held,id.len()as u64+64,b)?;
            if let Some(fields)=self.nodes[id][FIELD].as_object(){for key in fields.keys(){
                b.charge(key.len()as u64+1,0)?;
                if !direct_blocks(native,key)&&keys.insert(key){reserve(&mut held,key.len()as u64+64,b)?;}
            }}
            for parent in self.parents.get(id).into_iter().flatten(){b.charge(1,0)?;pending.push_back(parent);}
        }
        let mut resolved=serde_json::Map::new();
        for path in keys{
            let mut frontier=BTreeMap::<&str,&Value>::new();let mut visited=BTreeSet::new();
            let mut pending=self.parents.get(leaf).into_iter().flatten().copied().collect::<VecDeque<_>>();
            while let Some(id)=pending.pop_front(){
                b.branch()?;if !visited.insert(id){continue}
                if let Some(value)=self.nodes[id][FIELD].get(path){
                    frontier.insert(id,value);continue
                }
                for parent in self.parents.get(id).into_iter().flatten(){b.charge(1,0)?;pending.push_back(parent);}
            }
            let Some(first)=frontier.values().next()else{continue};
            let consistent=frontier.values().all(|v|v==first);
            let sources=frontier.iter().map(|(id,value)|json!({"ancestor":id,"declaredAffordance":value})).collect::<Vec<_>>();
            let mut item=json!({"state":if !consistent{"conflict"}else if first.is_null(){"withheld"}else{"inherited"},
                "sources":sources});
            if consistent&&!first.is_null(){item["value"]=(*first).clone();}
            let extent=crate::native_program::value_bytes(&item,b.limits.memory_bytes,0)?;
            reserve(&mut held,extent+path.len()as u64+128,b)?;
            b.charge(extent.div_ceil(16)+1,0)?;
            resolved.insert(path.to_owned(),item);
        }
        Ok(Value::Object(resolved))
    }
}
// Direct definitions are never shadowed by derived evidence. Missing or
// conflicting inherited values remain missing for relation matching.
pub(super) fn actual<'a>(atom:&'a Value,path:&str)->Option<&'a Value>{
    if let Some(value)=atom["native"].pointer(path){return Some(value)}
    if direct_blocks(&atom["native"],path)||!valid_path(path){return None}
    let row=&atom["inheritedAffordances"][path];
    if row["state"]=="inherited"{row.get("value").filter(|v|!v.is_null())}else{None}
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]
    fn independent_parent_conflict_and_null_optout_are_not_reinterpreted()->Result<()>{
        let mut nodes=BTreeMap::from([
            ("a".into(),json!({"children":["middle"],"inheritableAffordances":{"/fragment/type":"lamp","/fragment/range":8}})),
            ("middle".into(),json!({"leaves":["leaf"],"inheritableAffordances":{"/fragment/range":null}})),
            ("b".into(),json!({"leaves":["leaf"],"inheritableAffordances":{"/fragment/type":"mirror"}})),
            ("unreachable".into(),json!({"leaves":["leaf"],"inheritableAffordances":{"/fragment/other":6}})),
            ("leaf".into(),json!({"kind":"leaf","name":"object"})),
        ]);
        let roots=vec!["a".into(),"b".into()];let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&c);
        let index=Index::new(&nodes,&roots,&mut b)?.unwrap();
        let inherited=index.resolve("leaf",&mut b)?;
        assert_eq!(inherited["/fragment/type"]["state"],"conflict");
        assert_eq!(inherited["/fragment/range"]["state"],"withheld");
        assert!(inherited.get("/fragment/other").is_none());
        let mut selected=json!({"native":nodes["leaf"],"inheritedAffordances":inherited});
        assert!(actual(&selected,"/fragment/type").is_none());
        selected["native"]["fragment"]=json!({"type":"mirror"});
        assert_eq!(actual(&selected,"/fragment/type"),Some(&json!("mirror")));
        drop(index);
        nodes.get_mut("a").unwrap()["inheritableAffordances"]["/sceneBinding/regionId"]=json!("other");
        assert!(Index::new(&nodes,&roots,&mut b).is_err());
        Ok(())
    }
}
