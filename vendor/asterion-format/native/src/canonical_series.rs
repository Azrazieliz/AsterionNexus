//! K07's native canonical series/franchise index. The Merkle roots belong to
//! the existing K07 revision; they are not a second taxonomy database.
//! Canonical SE codes and internal qualified UUIDs are distinct. All changes
//! are staged by the same locked native constructor that publishes the K07
//! manifest, so counters and records advance atomically under its parent CAS.
use crate::{neutral::{cbor,Chunk,ChunkKind,ChunkRead,ChunkWrite,container::{Writer,Reader,AuthorityState},
    closure::ChunkRef,identity::{Digest,NamespaceId,SemanticId,Profile},merkle::{MerkleMap,RangeCursor}},
    native_session::{native_value,projection},operative::{self,Budget},Result};
use serde_json::{json,Value};
use sha2::{Digest as HashDigest,Sha256};
use std::{cell::{Cell,RefCell},collections::{BTreeMap,BTreeSet},io::Read,
    str::FromStr,sync::atomic::{AtomicBool,Ordering}};
use unicode_normalization::UnicodeNormalization;

const MAX_SOURCE:u64=64<<20;
const MAX_SERIES:usize=200_000;
const MAX_ALIASES:usize=4096;
#[path="canonical_series_external.rs"]pub(crate) mod external;

pub(crate) use crate::native_storage::Store;
#[derive(Default)]
struct Index{ids:MerkleMap,names:MerkleMap,branches:MerkleMap,base:u64,count:u64,source:Value}
pub(crate) fn normalize(text:&str)->Result<String>{
    if text.is_empty()||text.len()>2048||text.contains('\0'){return Err("E_TYPE: canonical series name extent".into());}
    let normalized=text.nfc().collect::<String>().to_lowercase();
    let result=normalized.split_whitespace().collect::<Vec<_>>().join(" ");
    if result.is_empty()||result.len()>4096{return Err("E_TYPE: canonical series name".into());}Ok(result)
}
fn parse(code:&str)->Result<(u64,Option<u64>)>{
    let tail=code.strip_prefix("SE").ok_or("E_ID: canonical SE namespace")?;
    let (base,child)=tail.split_once('-').map_or((tail,None),|(a,b)|(a,Some(b)));
    if base.len()<4||!base.bytes().all(|b|b.is_ascii_digit()){return Err("E_ID: canonical SE base".into());}
    let ordinal=base.parse::<u64>()?;
    if ordinal==0||format!("{ordinal:04}")!=base{return Err("E_ID: noncanonical SE ordinal".into());}
    let child=child.map(|s|->Result<u64>{let n=s.parse::<u64>()?;
        if n==0||n.to_string()!=s{return Err("E_ID: canonical franchise suffix".into());}Ok(n)}).transpose()?;
    Ok((ordinal,child))
}
fn base_code(base:u64)->String{format!("SE{base:04}")}
fn string_list(v:&Value)->Result<Vec<String>>{
    let values=v.as_array().filter(|v|v.len()<=MAX_ALIASES).ok_or("E_TYPE: canonical series alias array")?;
    values.iter().map(|v|{let s=v.as_str().ok_or("E_TYPE: canonical series alias")?;normalize(s)?;Ok(s.to_owned())}).collect()
}
fn names(payload:&Value)->Result<BTreeSet<String>>{
    let mut result=BTreeSet::from([normalize(operative::field(payload,"canonical_name")?)?]);
    for alias in string_list(&payload["aliases"])?{result.insert(normalize(&alias)?);}Ok(result)
}
fn validate(payload:&Value)->Result<(String,String,u64,Option<u64>)>{
    let code=operative::field(payload,"series_code")?.to_owned();let (base,child)=parse(&code)?;
    let franchise=operative::field(payload,"franchise")?.to_owned();
    let (_,franchise_child)=parse(&franchise)?;
    // Existing unsuffixed series can belong to a different franchise root.
    // Only the suffixed namespace fixes its franchise from the code itself.
    if franchise_child.is_some()||(child.is_some()&&franchise!=base_code(base)){
        return Err("E_RELATION: series franchise contradicts canonical SE identifier".into());
    }
    if payload["verified"].as_bool().is_none(){return Err("E_TYPE: canonical verification state".into());}
    if payload.get("lifecycle").is_some()&&!matches!(payload["lifecycle"].as_str(),Some("active"|"retired")){
        return Err("E_TYPE: canonical series lifecycle".into());
    }
    names(payload)?;Ok((code,franchise,base,child))
}
pub(crate) fn map_ref(store:&impl ChunkRead,map:MerkleMap)->Result<Value>{
    let Some(hash)=map.root else{return Ok(Value::Null);};let chunk=store.get(hash)?;
    if chunk.kind!=ChunkKind::MERKLE{return Err("E_INTEGRITY: canonical series index root".into());}
    Ok(json!({"chunk":hash.to_string(),"kind":chunk.kind.0,"bytes":chunk.bytes.len()}))
}
pub(crate) fn read_map(store:&impl ChunkRead,v:&Value)->Result<MerkleMap>{
    if v.is_null(){return Ok(MerkleMap::default());}
    let reference=ChunkRef::from_value(&native_value(v)?)?;
    if reference.kind!=ChunkKind::MERKLE{return Err("E_INTEGRITY: canonical series index kind".into());}
    reference.verify(&store.get(reference.digest)?)?;Ok(MerkleMap{root:Some(reference.digest)})
}
pub(crate) fn raw_json(store:&impl ChunkRead,hash:Digest)->Result<Value>{
    let chunk=store.get(hash)?;if chunk.kind!=ChunkKind::NATIVE{return Err("E_INTEGRITY: canonical series native index value".into());}
    Ok(serde_json::from_slice(&chunk.bytes)?)
}
pub(crate) fn raw_put(store:&mut impl ChunkWrite,v:&Value)->Result<Digest>{store.put(ChunkKind::NATIVE,&serde_json::to_vec(v)?)}
impl Index{
    fn load(store:&impl ChunkRead,v:&Value)->Result<Self>{
        if v["schema"]!="asterion.k07.series-index/1"||v["source"]["admission"]!="owner-authorized-namespace-snapshot"{
            return Err("E_AUTHORITY: no admitted canonical series namespace".into());
        }
        Ok(Self{ids:read_map(store,&v["ids"])?,names:read_map(store,&v["names"])?,branches:read_map(store,&v["branches"])?,
            base:v["baseHighWater"].as_u64().ok_or("E_TYPE: series base high water")?,
            count:v["count"].as_u64().ok_or("E_TYPE: series index count")?,source:v["source"].clone()})
    }
    fn value(&self,store:&impl ChunkRead)->Result<Value>{Ok(json!({"schema":"asterion.k07.series-index/1",
        "ids":map_ref(store,self.ids)?,"names":map_ref(store,self.names)?,"branches":map_ref(store,self.branches)?,
        "baseHighWater":self.base,"count":self.count,"source":self.source}))}
    fn lookup(&self,store:&impl ChunkRead,code:&str)->Result<Option<(Digest,Value)>>{
        let Some(hash)=self.ids.get(store,code.as_bytes())? else{return Ok(None);};
        let chunk=store.get(hash)?;if chunk.kind!=ChunkKind::OBJECT{return Err("E_INTEGRITY: canonical series object index".into());}
        let record=projection(&cbor::decode(&chunk.bytes,Default::default())?)?;
        if record["type"]!="taxonomy:series"||record["payload"]["series_code"]!=code{return Err("E_INTEGRITY: series ID index mismatch".into());}
        Ok(Some((hash,record)))
    }
    fn owners(&self,store:&impl ChunkRead,name:&str)->Result<BTreeSet<String>>{
        let Some(hash)=self.names.get(store,name.as_bytes())? else{return Ok(BTreeSet::new());};
        Ok(string_list(&raw_json(store,hash)?)?.into_iter().collect())
    }
    fn set_name(&mut self,store:&mut impl ChunkWrite,name:&str,code:&str,add:bool)->Result<()>{
        let mut owners=self.owners(store,name)?;
        if add{owners.insert(code.to_owned());}else if !owners.remove(code){return Err("E_INTEGRITY: missing existing canonical name binding".into());}
        if owners.is_empty(){self.names=self.names.remove(store,name.as_bytes())?;}else{
            if owners.len()>MAX_ALIASES{return Err("E_LIMIT: ambiguous canonical series name owners".into());}
            let hash=raw_put(store,&json!(owners))?;self.names=self.names.insert(store,name.as_bytes(),hash)?;
        }Ok(())
    }
    fn branch_high(&self,store:&impl ChunkRead,franchise:&str)->Result<u64>{
        self.branches.get(store,franchise.as_bytes())?.map(|hash|raw_json(store,hash)?
            .as_u64().ok_or_else(||"E_INTEGRITY: franchise high water".into())).transpose().map(|n|n.unwrap_or(0))
    }
    fn set_high(&mut self,store:&mut impl ChunkWrite,base:u64,child:Option<u64>)->Result<()>{
        self.base=self.base.max(base);
        if let Some(child)=child{let root=base_code(base);let high=self.branch_high(store,&root)?.max(child);
            let hash=raw_put(store,&json!(high))?;self.branches=self.branches.insert(store,root.as_bytes(),hash)?;}
        Ok(())
    }
    fn add(&mut self,store:&mut impl ChunkWrite,record:&Value)->Result<()>{
        let payload=&record["payload"];let(code,_,base,child)=validate(payload)?;
        if self.lookup(store,&code)?.is_some(){return Err("E_IDENTITY: duplicate canonical series ID".into());}
        let hash=store.put(ChunkKind::OBJECT,&cbor::encode(&native_value(record)?,Default::default())?)?;
        self.ids=self.ids.insert(store,code.as_bytes(),hash)?;
        for name in names(payload)?{self.set_name(store,&name,&code,true)?;}
        self.set_high(store,base,child)?;
        self.count=self.count.checked_add(1).ok_or("E_LIMIT: canonical series population")?;Ok(())
    }
    fn replace(&mut self,store:&mut impl ChunkWrite,old:&Value,next:&Value)->Result<()>{
        let (code,franchise,_,_)=validate(&old["payload"])?;
        let(next_code,next_franchise,_,_)=validate(&next["payload"])?;
        if next_code!=code||next_franchise!=franchise||next["id"]!=old["id"]{return Err("E_IDENTITY: series canonical identity/franchise changed".into());}
        let previous_names=names(&old["payload"])?;let next_names=names(&next["payload"])?;
        for name in previous_names.difference(&next_names){self.set_name(store,name,&code,false)?;}
        for name in next_names.difference(&previous_names){self.set_name(store,name,&code,true)?;}
        let hash=store.put(ChunkKind::OBJECT,&cbor::encode(&native_value(next)?,Default::default())?)?;
        self.ids=self.ids.insert(store,code.as_bytes(),hash)?;Ok(())
    }
    fn has_active_members(&self,store:&impl ChunkRead,franchise:&str,budget:&RefCell<&mut Budget<'_>>)->Result<bool>{
        // Historical unsuffixed SE records can belong to another franchise;
        // restricting this guard to a lexical suffix would miss those links.
        let mut cursor=None;
        loop{
            let maximum=usize::try_from(budget.borrow().limits.work.saturating_sub(budget.borrow().work))?;
            let cancel=budget.borrow().cancellation();let page=self.ids.range(store,&[],None,cursor.as_ref(),128,maximum,cancel)?;
            for(_,hash)in page.entries{
                let chunk=store.get(hash)?;let row=crate::native_session::decode_projection(&chunk.bytes,budget.borrow().limits.memory_bytes/2)?;
                if row["payload"]["franchise"]==franchise&&row["payload"]["series_code"]!=franchise&&row["payload"]["lifecycle"]!="retired"{return Ok(true);}
            }
            cursor=page.next;if cursor.is_none(){return Ok(false);}
        }
    }
}
fn public_entry(hash:Digest,record:&Value)->Value{
    let mut value=record["payload"].clone();value["canonicalId"]=record["payload"]["series_code"].clone();
    value["object"]=record["id"].clone();value["entryDigest"]=json!(hash.to_string());
    value["lifecycle"]=json!(record["payload"]["lifecycle"].as_str().unwrap_or("active"));
    if value.get("relationships").is_none(){value["relationships"]=json!([]);}value
}
fn checked_entry(store:&impl ChunkRead,objects:MerkleMap,namespace:NamespaceId,index:&Index,code:&str)->Result<Option<(Digest,Value)>>{
    let Some((hash,entry))=index.lookup(store,code)? else{return Ok(None);};
    let identity=SemanticId::from_str(operative::field(&entry,"id")?)?;
    if identity.namespace!=namespace||entry["authority"]!=namespace.to_string()||
        objects.get(store,&identity.key())?!=Some(hash){
        return Err("E_INTEGRITY: canonical SE index does not match signed semantic record".into());
    }
    validate(&entry["payload"])?;Ok(Some((hash,entry)))
}

/// Machine-facing catalog reads use the signed revision's actual persistent
/// index. An unrestricted catalog selector is needed for name resolution and
/// population metadata: partial leases must not disclose hidden alias owners.
pub(crate) fn query(reader:&Reader,q:&Value,lease:&operative::leases::Lease,now:u64,budget:&mut Budget<'_>)->Result<Value>{
    query_inner(reader,q,lease,now,budget,None)
}
// Only an already verified signed E09 population checkpoint can supply
// this position. The live K07 read lease is still checked below; the old
// ephemeral lease fingerprint is not treated as a durable resume grant.
pub(crate) fn population_page(reader:&Reader,after:Option<&str>,limit:u64,lease:&operative::leases::Lease,now:u64,budget:&mut Budget<'_>)->Result<Value>{
    query_inner(reader,&json!({"revision":reader.revision().to_string(),"mode":"page","limit":limit}),
        lease,now,budget,after)
}
fn query_inner(reader:&Reader,q:&Value,lease:&operative::leases::Lease,now:u64,budget:&mut Budget<'_>,signed_position:Option<&str>)->Result<Value>{
    let manifest=&reader.manifest().manifest;
    let namespace=manifest.namespace;let revision=reader.revision().to_string();
    lease.check(&namespace.to_string(),&revision,"query",now)?;
    if q["mode"]!="get"{lease.select("*","")?;}
    if manifest.profile!=Some(Profile::Knowledge(7))||reader.authority()!=AuthorityState::Authorized||q["revision"]!=revision{
        return Err("E_AUTHORITY: exact authorized K07 catalog revision required".into());
    }
    let root=manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: K07 profile export")?.object;
    if q["mode"]!="get"{lease.select(&root.to_string(),"")?;}
    let objects=MerkleMap{root:manifest.semantic_roots.get("objects").copied()};
    let memory=budget.limits.memory_bytes;let maximum=usize::try_from(budget.limits.work.saturating_sub(budget.work))?;
    let cancel=budget.cancellation();let retained=Cell::new(0u64);
    let store=reader.checked(|reference|{
        budget.charge(reference.raw_bytes.div_ceil(64)+1,reference.raw_bytes)?;
        memory.checked_sub(retained.get()).map(|n|n/4).filter(|n|*n>=65536)
            .ok_or_else(||"E_RESOURCE_EXHAUSTED: catalog retained results".into())
    },cancel);
    if q["mode"]!="questionLookupPage"{reader.verify_semantic_index("objects",&store,maximum,usize::try_from(memory/2)?,cancel)?;}
    let hash=objects.get(&store,&root.key())?.ok_or("E_INTEGRITY: canonical profile root")?;
    let chunk=store.get(hash)?;
    if chunk.kind!=ChunkKind::OBJECT{return Err("E_INTEGRITY: canonical profile object kind".into());}
    let profile=projection(&cbor::decode_bounded(&chunk.bytes,Default::default(),usize::try_from(memory/8)?)?)?;
    if profile["id"]!=root.to_string(){return Err("E_INTEGRITY: canonical profile identity".into());}
    let held=crate::native_program::value_bytes(&profile,memory,0)?.checked_add(chunk.bytes.len()as u64).ok_or("E_LIMIT: canonical profile extent")?;
    if held>memory/3{return Err("E_RESOURCE_EXHAUSTED: canonical profile workspace".into());}
    retained.set(held);
    let index=Index::load(&store,&profile["payload"]["data"]["taxonomy"]["seriesIndex"])?;
    if q["mode"]=="allocation"{
        let parent=q["parentId"].as_str();
        let high=if let Some(parent)=parent{
            let(_,child)=parse(parent)?;
            if child.is_some()||index.lookup(&store,parent)?.is_none_or(|(_,entry)|entry["payload"]["franchise"]!=parent||entry["payload"]["lifecycle"]=="retired"){
                return Err("E_RELATION: existing canonical franchise root required".into());
            }index.branch_high(&store,parent)?
        }else{index.base};
        let ordinal=high.checked_add(1).ok_or("E_LIMIT: canonical SE ordinal")?;
        let code=parent.map(|parent|format!("{parent}-{ordinal}")).unwrap_or_else(||base_code(ordinal));
        let result=json!({"canonicalNamespace":"SE","highWater":high,"canonicalId":code,"revision":revision,"allocated":false,"complete":true});
        drop(store);budget.output(&result)?;return Ok(result);
    }
    let mut entries=Vec::new();let mut next=Value::Null;
    let mode=operative::field(q,"mode")?;
    let mut push=|hash:Digest,entry:Value|->Result<()>{
        lease.select(operative::field(&entry,"id")?,"")?;
        let row=public_entry(hash,&entry);
        let extent=crate::native_program::value_bytes(&row,memory,0)?.checked_add(512).ok_or("E_LIMIT: series result extent")?;
        retained.set(retained.get().checked_add(extent).filter(|n|*n<=memory/2).ok_or("E_RESOURCE_EXHAUSTED: series result page")?);
        entries.push(row);Ok(())
    };
    match mode{
        "get"=>{
            let code=operative::field(q,"canonicalId")?;parse(code)?;
            if let Some((hash,entry))=checked_entry(&store,objects,namespace,&index,code)?{push(hash,entry)?;}
        },
        "questionLookupPage"=>{
            let name=normalize(operative::field(q,"name")?)?;
            let limit=q["limit"].as_u64().filter(|n|(1..=512).contains(n)).ok_or("E_LIMIT: series question page")?as usize;
            let plan=operative::digest("canonical-series-question/1",&json!({"revision":revision,"name":name,
                "root":index.names.root.map(|h|h.to_string())}))?;
            let after=q.get("cursor").filter(|v|!v.is_null()).map(|cursor|->Result<String>{
                if cursor["revision"]!=revision||cursor["query"]!=plan{return Err("E_STALE: series question cursor".into());}
                let code=operative::field(cursor,"after")?;parse(code)?;Ok(code.into())
            }).transpose()?;
            let owners=index.owners(&store,&name)?;
            let mut selected=owners.iter().filter(|code|after.as_ref().is_none_or(|old|*code>old));
            let mut last=None;
            for code in selected.by_ref().take(limit){
                let(hash,entry)=checked_entry(&store,objects,namespace,&index,code)?.ok_or("E_INTEGRITY: dangling series alias")?;
                if !names(&entry["payload"])?.contains(&name){return Err("E_INTEGRITY: series alias posting no longer belongs to canonical record".into());}
                push(hash,entry)?;last=Some(code);
            }
            if selected.next().is_some(){next=json!({"revision":revision,"query":plan,"after":last.ok_or("E_INTEGRITY: series question cursor")?});}
        },
        "resolve"=>{
            let name=normalize(operative::field(q,"name")?)?;
            let owners=index.owners(&store,&name)?;
            for code in owners{
                let(hash,entry)=checked_entry(&store,objects,namespace,&index,&code)?.ok_or("E_INTEGRITY: dangling series alias")?;
                if !names(&entry["payload"])?.contains(&name){return Err("E_INTEGRITY: series alias posting no longer belongs to canonical record".into());}
                push(hash,entry)?;
            }
        },
        "page"=>{
            let limit=q["limit"].as_u64().filter(|n|(1..=512).contains(n)).ok_or("E_LIMIT: canonical series page")? as usize;
            let plan=operative::digest("canonical-series-page/1",&json!({"revision":revision,"root":index.ids.root.map(|h|h.to_string()),"lease":lease.fingerprint()?}))?;
            let cursor=if let Some(code)=signed_position{
                parse(code)?;
                if checked_entry(&store,objects,namespace,&index,code)?.is_none(){
                    return Err("E_STALE: signed E09 population resume position absent from exact K07".into());
                }
                Some(RangeCursor{root:index.ids.root,after:code.as_bytes().to_vec(),end_exclusive:None})
            }else{
                q.get("cursor").filter(|v|!v.is_null()).map(|cursor|->Result<RangeCursor>{
                    if cursor["revision"]!=revision||cursor["query"]!=plan{return Err("E_STALE: canonical series page cursor".into());}
                    let code=operative::field(cursor,"after")?;parse(code)?;
                    Ok(RangeCursor{root:index.ids.root,after:code.as_bytes().to_vec(),end_exclusive:None})
                }).transpose()?
            };
            // Verify the exact signed index's full ordering before claiming a
            // complete scan. A resource-limited query fails rather than
            // returning a silently truncated or invented population.
            let verification=index.ids.verify_bounded(&store,maximum,usize::try_from(memory/4)?,cancel)?;
            if verification.entries!=index.count{return Err("E_INTEGRITY: canonical series population count".into());}
            let page=index.ids.range(&store,&[],None,cursor.as_ref(),limit,maximum,cancel)?;
            for(key,hash)in page.entries{
                let code=std::str::from_utf8(&key)?;
                let(actual,entry)=checked_entry(&store,objects,namespace,&index,code)?.ok_or("E_INTEGRITY: series page entry absent")?;
                if actual!=hash{return Err("E_INTEGRITY: series page entry digest".into());}
                push(hash,entry)?;
            }
            if let Some(cursor)=page.next{
                next=json!({"revision":revision,"query":plan,"after":std::str::from_utf8(&cursor.after)?});
            }
        },
        _=>return Err("E_UNSUPPORTED: canonical series query mode".into()),
    }
    drop(push);drop(store);
    let state=if mode=="resolve"{match entries.len(){0=>"not-found",1=>if entries[0]["lifecycle"]=="retired"{"retired"}else{"resolved"},_=>"ambiguous"}}
        else if entries.is_empty(){"not-found"}else{"available"};
    let count=if mode=="get"{entries.len()as u64}else{index.count};
    let result=json!({"namespace":namespace.to_string(),"revision":revision,"state":state,"entries":entries,
        "next":next,"complete":next.is_null(),"count":count,"order":"canonical-code-lexical",
        "canonicalAuthority":"pinned-signed-K07","ownerWrite":false});
    budget.output(&result)?;Ok(result)
}

/// Direct generic construction/reconciliation must not mutate the index or
/// its records independently. Only the dedicated guarded owner maintenance
/// changes all affected roots in the same revision.
pub(crate) fn protect_generic_change(old:Option<&Value>,new:&Value)->Result<()>{
    crate::canonical_catalog::protect_generic_change(old,new)?;
    let prior=old.unwrap_or(&Value::Null);
    if (prior["type"]=="taxonomy:series"||new["type"]=="taxonomy:series")&&prior!=new{
        return Err("E_PERMISSION: canonical series records require indexed maintenance".into());
    }
    let before=&prior["payload"]["data"]["taxonomy"]["seriesIndex"];
    let after=&new["payload"]["data"]["taxonomy"]["seriesIndex"];
    if before!=after{return Err("E_PERMISSION: canonical series index requires indexed maintenance".into());}
    Ok(())
}
fn record(namespace:NamespaceId,payload:Value,object:Option<&str>)->Result<Value>{
    let id=match object{Some(id)=>SemanticId::from_str(id)?,None=>SemanticId::mint(namespace)?};
    if id.namespace!=namespace{return Err("E_AUTHORITY: foreign canonical series semantic object".into());}
    let id=id.to_string();
    Ok(json!({"id":id,"kind":"Object","type":"taxonomy:series","authority":namespace.to_string(),"payload":payload}))
}
fn insert_record(records:&mut BTreeMap<String,Value>,record:Value)->Result<()>{
    let id=operative::field(&record,"id")?.to_owned();
    if records.insert(id,record).is_some(){return Err("E_IDENTITY: native series object collision".into());}Ok(())
}
pub(crate) fn owner_provenance(action:&Value)->Result<Value>{
    let intent=operative::field(action,"intent")?;
    let evidence=action["evidence"].as_array().filter(|a|!a.is_empty()).ok_or("E_EVIDENCE: series owner correction evidence")?;
    if evidence.iter().any(|e|e.as_str().is_none_or(str::is_empty)){return Err("E_EVIDENCE: canonical series evidence references".into());}
    Ok(json!({"authority":"file-owner","intent":intent,"evidence":evidence,"admission":"owner-authorized"}))
}

pub(crate) struct SnapshotPublication{pub objects:MerkleMap,pub replacements:MerkleMap}
pub(crate) enum Maintenance{Unchanged(Value),Changed{root:Value,records:BTreeMap<String,Value>,evidence:BTreeSet<Digest>,receipt:Value,publication:Option<SnapshotPublication>}}

/// General canonical relationships resolve legacy SE records in this exact
/// signed K07 authority. The generalized catalog never allocates a second SE
/// counter or replaces the already admitted franchise conventions.
pub(crate) fn legacy_entry(store:&impl ChunkRead,taxonomy:&Value,code:&str)->Result<Option<(Digest,Value)>>{
    parse(code)?;
    if taxonomy["seriesIndex"].is_null(){return Ok(None);}
    Index::load(store,&taxonomy["seriesIndex"])?.lookup(store,code)
}
pub(crate) fn maintain(writer:&mut Writer,root:&Value,action:&Value,namespace:NamespaceId,budget:&mut Budget<'_>)->Result<Maintenance>{
    crate::canonical_catalog::require_mutable_native_view(&root["payload"]["data"]["taxonomy"])?;
    if root["payload"]["data"]["taxonomy"]["externalAuthority"]["mode"]=="external-authority"&&action["operation"]!="import"{
        return Err("E_PERMISSION: external SE authority cannot be independently edited or allocated in a replica".into());
    }
    let mut store=Store{writer,budget:RefCell::new(budget)};
    let taxonomy=&root["payload"]["data"]["taxonomy"];
    if !taxonomy.is_object(){return Err("E_TYPE: actual K07 taxonomy profile required".into());}
    let mut records=BTreeMap::new();let mut evidence=BTreeSet::new();let mut next_root=root.clone();
    let operation=operative::field(action,"operation")?;
    let(mut index,receipt)=if operation=="import"{
        if !taxonomy["seriesIndex"].is_null()||!taxonomy["series"].is_null(){return Err("E_CONFLICT: existing canonical series authority requires reconciliation, not replacement".into());}
        if action["ownerAdmitsCompleteNamespace"]!=true{return Err("E_AUTHORITY: complete canonical namespace admission required before sequential allocation".into());}
        let declared=action["count"].as_u64().filter(|n|*n>0&&*n<=MAX_SERIES as u64).ok_or("E_LIMIT: canonical series source count")?;
        let source_revision=operative::field(action,"sourceRevision")?;
        let expected=operative::field(action,"sha256")?;
        if source_revision.is_empty()||expected.len()!=64{return Err("E_EVIDENCE: pinned series source".into());}
        let mut input=std::fs::File::open(operative::field(action,"sourcePath")?)?;
        let size=input.metadata()?.len();
        {let mut budget=store.budget.borrow_mut();
            if size==0||size>MAX_SOURCE||size.checked_mul(10).is_none_or(|n|n>budget.limits.memory_bytes/2){return Err("E_RESOURCE_EXHAUSTED: actual canonical series source".into());}
            budget.charge(size.div_ceil(32)+1,size)?;}
        let mut bytes=Vec::new();input.by_ref().take(size+1).read_to_end(&mut bytes)?;
        if bytes.len()as u64!=size||format!("{:x}",Sha256::digest(&bytes))!=expected{return Err("E_INTEGRITY: pinned canonical series source changed".into());}
        let rows:Vec<Value>=serde_json::from_slice(&bytes)?;
        if rows.len()as u64!=declared{return Err("E_INTEGRITY: canonical series source count".into());}
        let mut codes=BTreeMap::new();
        for row in &rows{let(code,franchise,_,_)=validate(row)?;
            if codes.insert(code,franchise).is_some(){return Err("E_IDENTITY: source repeats a canonical series code".into());}}
        for franchise in codes.values(){
            if codes.get(franchise)!=Some(franchise){
                return Err("E_RELATION: missing or non-root franchise in authoritative source".into());
            }
        }
        let source_hash=store.put(ChunkKind::NATIVE,&bytes)?;evidence.insert(source_hash);
        let source=json!({"admission":"owner-authorized-namespace-snapshot","sourceRevision":source_revision,"sha256":expected,
            "count":declared,"bytes":{"chunk":source_hash.to_string(),"kind":ChunkKind::NATIVE.0,"bytes":size}});
        let mut index=Index{source,..Index::default()};
        for (ordinal,row) in rows.into_iter().enumerate(){
            store.budget.borrow().check()?;
            let mut payload=row.clone();payload["sourceRecord"]=row;
            payload["provenance"]=json!({"sourceRevision":source_revision,"sha256":expected,"ordinal":ordinal,"authority":"admitted-canonical-source"});
            let entry=record(namespace,payload,None)?;index.add(&mut store,&entry)?;insert_record(&mut records,entry)?;
        }
        (index,json!({"state":"source-imported","count":declared,"sourceRevision":source_revision}))
    }else{
        let mut index=Index::load(&store,&taxonomy["seriesIndex"])?;
        let provenance=owner_provenance(action)?;
        if operation=="add"{
            let name=operative::field(action,"canonical_name")?;
            let aliases=string_list(&action["aliases"])?;
            let requested=json!({"canonical_name":name,"aliases":aliases});
            let mut matches=BTreeSet::new();
            for name in names(&requested)?{matches.extend(index.owners(&store,&name)?);}
            let franchise=action["franchise"].as_str();
            if !matches.is_empty()&&action["allowAmbiguousAliases"]!=true{
                let mut candidates=Vec::new();
                for code in matches{let(hash,entry)=index.lookup(&store,&code)?.ok_or("E_INTEGRITY: canonical alias points outside index")?;
                    candidates.push(public_entry(hash,&entry));}
                let existing=candidates.len()==1&&franchise.is_none_or(|f|candidates[0]["franchise"]==f);
                let state=if existing{if candidates[0]["lifecycle"]=="retired"{"retired-existing"}else{"existing"}}else{"clarification-required"};
                return Ok(Maintenance::Unchanged(json!({"state":state,"candidates":candidates,"published":false})));
            }
            let(code,franchise)=if let Some(franchise)=franchise{
                let(base,child)=parse(franchise)?;
                if child.is_some()||index.lookup(&store,franchise)?.is_none_or(|(_,entry)|entry["payload"]["franchise"]!=franchise||entry["payload"]["lifecycle"]=="retired"){
                    return Err("E_RELATION: existing canonical franchise root required".into());
                }
                let high=index.branch_high(&store,franchise)?;
                if action.get("expectedHighWater").is_some_and(|v|v.as_u64()!=Some(high)){return Err("E_CONFLICT: franchise allocator advanced since resolution".into());}
                let next=high.checked_add(1).ok_or("E_LIMIT: franchise ordinal")?;
                (format!("{}-{next}",base_code(base)),franchise.to_owned())
            }else{
                if action.get("expectedHighWater").is_some_and(|v|v.as_u64()!=Some(index.base)){return Err("E_CONFLICT: series allocator advanced since resolution".into());}
                let next=index.base.checked_add(1).ok_or("E_LIMIT: canonical series ordinal")?;let code=base_code(next);(code.clone(),code)
            };
            if action.get("allocatedId").is_some_and(|v|v.as_str()!=Some(code.as_str())){return Err("E_CONFLICT: resolved canonical series ID changed".into());}
            let entry=record(namespace,json!({"series_code":code,"canonical_name":name,"aliases":aliases,"franchise":franchise,
                "verified":false,"provenance":provenance}),action["object"].as_str())?;
            index.add(&mut store,&entry)?;
            let code=operative::field(&entry["payload"],"series_code")?;
            let(hash,_)=index.lookup(&store,code)?.ok_or("E_INTEGRITY: canonical series insertion missing")?;
            let receipt=json!({"state":"added","canonicalId":code,"object":entry["id"],"entryDigest":hash.to_string()});
            insert_record(&mut records,entry)?;(index,receipt)
        }else if matches!(operation,"update"|"retire"|"restore"){
            let code=operative::field(action,"series_code")?;
            let(hash,old)=index.lookup(&store,code)?.ok_or("E_UNAVAILABLE: canonical series ID")?;
            if action["expectedEntryDigest"]!=hash.to_string(){return Err("E_CONFLICT: canonical series entry revision changed".into());}
            let mut next=old.clone();
            if operation=="update"{
                let changes=action["changes"].as_object().filter(|o|!o.is_empty()&&o.keys().all(|k|matches!(k.as_str(),"canonical_name"|"aliases"|"verified")))
                    .ok_or("E_PERMISSION: explicit series metadata changes only; IDs/franchise remain immutable")?;
                for (key,value) in changes{next["payload"][key]=value.clone();}
                if let Some(source)=action.get("livingRosterSource"){
                    let (work,revision)=crate::native_session::k07_evolution::living_work_source(source)?;
                    if let Some(prior)=old["payload"].get("livingRosterSource"){
                        let (old_work,old_revision)=crate::native_session::k07_evolution::living_work_source(prior)?;
                        if work!=old_work||revision<old_revision{return Err("E_CONFLICT: living series source identity or revision changed".into());}
                    }
                    next["payload"]["livingRosterSource"]=source.clone();
                }
                if next["payload"]["canonical_name"]!=old["payload"]["canonical_name"]{
                    let old_name=old["payload"]["canonical_name"].clone();
                    let aliases=next["payload"]["aliases"].as_array_mut().ok_or("E_TYPE: series rename aliases")?;
                    if !aliases.contains(&old_name){aliases.push(old_name);}
                }
            }else if operation=="retire"{
                crate::canonical_catalog::ensure_unreferenced(&store,taxonomy,"SE",code,&store.budget)?;
                if index.has_active_members(&store,code,&store.budget)?{return Err("E_RELATION: canonical franchise still has active series members".into());}
                // Retraction never deletes the ID, aliases or allocation
                // high-water. Related records continue to resolve history.
                next["payload"]["lifecycle"]=json!("retired");
            }else{
                let restore=Digest::from_str(operative::field(action,"restoreEntryDigest")?)?;
                let mut ancestor=old.clone();let mut selected=None;let mut seen=BTreeSet::new();
                for _ in 0..4096{
                    let reference=&ancestor["payload"]["maintenance"]["previousEntry"];
                    if reference.is_null(){break;}
                    let reference=ChunkRef::from_value(&native_value(reference)?)?;
                    if reference.kind!=ChunkKind::OBJECT||!seen.insert(reference.digest){return Err("E_INTEGRITY: canonical entry history".into());}
                    let chunk=store.get(reference.digest)?;reference.verify(&chunk)?;
                    ancestor=projection(&cbor::decode(&chunk.bytes,Default::default())?)?;
                    if ancestor["id"]!=old["id"]||ancestor["type"]!="taxonomy:series"||
                        ancestor["payload"]["series_code"]!=old["payload"]["series_code"]||ancestor["payload"]["franchise"]!=old["payload"]["franchise"]{
                        return Err("E_INTEGRITY: canonical entry history changes identity".into());
                    }
                    if reference.digest==restore{selected=Some(ancestor.clone());break;}
                }
                next=selected.ok_or("E_UNAVAILABLE: requested prior entry is not in retained canonical history")?;
            }
            let(_,franchise,_,_)=validate(&next["payload"])?;
            if next["payload"]["lifecycle"]!="retired"&&franchise!=code&&
                index.lookup(&store,&franchise)?.is_none_or(|(_,entry)|entry["payload"]["lifecycle"]=="retired"||entry["payload"]["franchise"]!=franchise){
                return Err("E_RELATION: active canonical series requires its retained active franchise".into());
            }
            let old_names=names(&old["payload"])?;let new_names=names(&next["payload"])?;
            for name in new_names.difference(&old_names){let mut owners=index.owners(&store,name)?;owners.remove(code);
                if !owners.is_empty()&&action["allowAmbiguousAliases"]!=true{return Err("E_CONFLICT: canonical alias already identifies another series".into());}}
            let previous=ChunkRef::from_chunk(&store.get(hash)?);
            next["payload"]["maintenance"]=json!({"previousEntryDigest":hash.to_string(),
                "previousEntry":{"chunk":hash.to_string(),"kind":previous.kind.0,"bytes":previous.raw_bytes},
                "operation":operation,"restoredEntryDigest":action["restoreEntryDigest"],"provenance":provenance});
            index.replace(&mut store,&old,&next)?;
            let(new_hash,_)=index.lookup(&store,code)?.ok_or("E_INTEGRITY: canonical series update missing")?;
            let receipt=json!({"state":if operation=="retire"{"retired"}else if operation=="restore"{"restored"}else{"updated"},
                "canonicalId":code,"object":next["id"],"previousEntryDigest":hash.to_string(),"entryDigest":new_hash.to_string()});
            insert_record(&mut records,next)?;(index,receipt)
        }else{return Err("E_UNSUPPORTED: canonical series maintenance operation".into());}
    };
    next_root["payload"]["data"]["taxonomy"]["seriesIndex"]=index.value(&store)?;
    Ok(Maintenance::Changed{root:next_root,records,evidence,receipt,publication:None})
}

#[cfg(test)]
mod tests{
    use super::*;
    fn row(code:&str,franchise:&str)->Value{
        json!({"series_code":code,"franchise":franchise,"canonical_name":"Fixture","aliases":[],"verified":true})
    }
    #[test]
    fn preserves_legacy_unsuffixed_franchise_links(){
        let(code,franchise,base,child)=validate(&row("SE0889","SE0888")).unwrap();
        assert_eq!((code.as_str(),franchise.as_str(),base,child),("SE0889","SE0888",889,None));
        assert!(validate(&row("SE0888-2","SE0888")).is_ok());
        assert!(validate(&row("SE0888-2","SE0889")).is_err());
        assert!(validate(&row("SE0889","SE0888-1")).is_err());
    }
}
