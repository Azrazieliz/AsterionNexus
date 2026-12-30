//! Authority-defined external canonical namespaces inside the owning K07.
//! These persistent indexes are signed native state, not another database.
//! External CH/SE/family IDs are never replaced by internal UUIDs or hashes.
//! Source enrollment is bounded and resumable; allocation is disabled until
//! the complete namespace and its references have been admitted. Every edit,
//! counter, inverse relationship and alias change shares the package head CAS.
use crate::{canonical_series::{self,Store,Maintenance,map_ref,read_map,raw_json,raw_put,normalize},
    native_session::{native_value,projection},neutral::{cbor,ChunkKind,ChunkRead,ChunkWrite,
        container::{Writer,Reader,AuthorityState},identity::{NamespaceId,SemanticId,Digest,Profile},
        closure::ChunkRef,merkle::{MerkleMap,RangeCursor}},operative::{self,Budget},Result};
use serde::{Deserialize,Serialize};
use serde_json::{json,Value};
use sha2::{Digest as HashDigest,Sha256};
use std::{cell::{Cell,RefCell},collections::{BTreeMap,BTreeSet},io::Read,str::FromStr,sync::atomic::AtomicBool};

const MAX_PAGE:usize=512;
const MAX_SOURCE_PAGE:u64=8<<20;
const MAX_NAMESPACE:usize=4096;
const MAX_LINKS:usize=4096;
#[path="canonical_external.rs"]mod external;
#[path="canonical_recognition_hierarchy.rs"]mod recognition_hierarchy;
#[path="canonical_character_attributes.rs"]pub(crate) mod character_attributes;
pub(crate) use external::refresh_snapshot_closures;

#[derive(Clone,Debug,Serialize,Deserialize)]
#[serde(deny_unknown_fields,rename_all="camelCase")]
struct RelationRule{
    target_kinds:BTreeSet<String>,minimum:u32,maximum:u32,acyclic:bool,
    #[serde(default)] allow_retired:bool,
}
#[derive(Clone,Debug,Serialize,Deserialize)]
#[serde(deny_unknown_fields,rename_all="camelCase")]
struct Definition{
    code:String,kind:String,minimum_digits:usize,allocation_digits:usize,max_depth:usize,
    names:Vec<String>,relationships:BTreeMap<String,RelationRule>,
    /// Opaque authority-side naming contract, retained verbatim and bound to
    /// the enrollment's immutable source revision. It is not a guessed slug.
    authority_contract:Value,
}
fn token(s:&str)->bool{!s.is_empty()&&s.len()<=128&&s.bytes().all(|b|b.is_ascii_alphanumeric()||matches!(b,b'_'|b'-'|b'.'))}
// A suffix is an opaque part of one historical identity, never an
// instruction to allocate a child or merge with the numeric stem.
fn historical_character_stem(id:&str)->Option<u64>{
    let (stem,suffix)=id.strip_prefix("CH")?.split_once('-')?;
    if stem.len()!=6||!stem.bytes().all(|b|b.is_ascii_digit())||!token(suffix){return None}
    stem.parse::<u64>().ok().filter(|n|*n>0)
}
pub(crate) const CHARACTER_ID_BYTES:usize=2+6+1+128;

/// Only for rows returned by the signed canonical catalog, whose parser
/// independently checks the exact historical exception in its definition.
pub(crate) fn existing_character_spelling(row:&Value)->bool{
    let Some(id)=row["canonicalId"].as_str()else{return false;};
    if let Some(ordinal)=historical_character_stem(id){
        return row["historicalIdentityOrdinal"].as_u64()==Some(ordinal)&&row["identity"]==id;
    }
    id.strip_prefix("CH").is_some_and(|tail|tail.len()>=6&&tail.bytes().all(|v|v.is_ascii_digit())&&tail.parse::<u64>().is_ok())
}
impl Definition{
    fn validate_shape(&self)->Result<()>{
        if !(2..=16).contains(&self.code.len())||!self.code.bytes().all(|b|b.is_ascii_uppercase())||
            !token(&self.kind)||!(1..=20).contains(&self.minimum_digits)||self.allocation_digits<self.minimum_digits||
            self.allocation_digits>20||self.max_depth>32||self.names.is_empty()||self.names.len()>64||
            self.relationships.len()>128||!self.authority_contract.is_object(){
            return Err("E_TYPE: admitted canonical namespace definition".into());
        }
        for name in &self.names{normalize(name)?;}
        for(role,rule)in &self.relationships{
            if !token(role)||rule.target_kinds.is_empty()||rule.target_kinds.iter().any(|kind|!token(kind))||
                rule.minimum>rule.maximum||rule.maximum as usize>MAX_LINKS{
                return Err("E_TYPE: canonical relationship definition".into());
            }
        }Ok(())
    }
    fn validate(&self)->Result<()>{
        self.validate_shape()?;
        if self.code=="SE"{return Err("E_IDENTITY: SE keeps its established series index and parser".into());}
        if self.code=="CH"&&(self.kind!="character"||self.minimum_digits!=6||self.allocation_digits!=6||self.max_depth!=0){
            return Err("E_IDENTITY: preserve the established CH identity convention".into());
        }
        if (self.kind=="character"&&self.code!="CH")||matches!(self.kind.as_str(),"series"|"franchise"|"voice-pack"|"voice_pack"|"character-voice"){
            return Err("E_IDENTITY: characters use CH, series/franchises use SE, and character voice knowledge remains attached to its CH identity".into());
        }
        if let Some(exceptions)=self.authority_contract.get("legacyIdentifierOrdinals"){
            let records=exceptions.as_object().filter(|rows|!rows.is_empty()&&rows.len()<=4096)
                .ok_or("E_SCHEMA: explicit bounded legacy identifier exceptions")?;
            if self.code!="CH"{return Err("E_IDENTITY: legacy opaque identifier exceptions do not change another namespace rule".into());}
            for (id,ordinal) in records {
                if ordinal.as_u64().is_none()||historical_character_stem(id)!=ordinal.as_u64(){
                    return Err("E_ID: a historical spelling must bind its exact numeric CH stem without inventing a branch".into());
                }
            }
        }
        if self.kind=="tag"&&(self.code.len()!=2||self.minimum_digits<2||self.allocation_digits<3){
            return Err("E_IDENTITY: preserve the established canonical tag family convention".into());
        }
        Ok(())
    }
    fn validate_series(&self)->Result<()>{
        self.validate_shape()?;
        if self.code!="SE"||self.kind!="series"||self.minimum_digits!=4||self.allocation_digits!=4||self.max_depth!=1{
            return Err("E_IDENTITY: preserve the established SE base and franchise suffix conventions".into());
        }Ok(())
    }
    /// Source IDs retain their exact historical spelling. Width controls new
    /// allocations; it never renumbers a source's valid shorter legacy IDs.
    fn legacy_ordinal(&self,id:&str)->Option<u64>{
        if self.code!="CH"{return None;}
        self.authority_contract["legacyIdentifierOrdinals"].get(id).and_then(Value::as_u64)
    }
    fn parse(&self,id:&str)->Result<Vec<u64>>{
        if let Some(ordinal)=self.legacy_ordinal(id){return Ok(vec![ordinal]);}
        if id.len()>1024{return Err("E_ID: canonical identifier extent".into());}
        let tail=id.strip_prefix(&self.code).ok_or("E_ID: canonical namespace mismatch")?;
        let parts=tail.split('-').collect::<Vec<_>>();
        if parts.is_empty()||parts.len()>self.max_depth+1||parts[0].len()<self.minimum_digits||
            parts.iter().any(|part|part.is_empty()||!part.bytes().all(|b|b.is_ascii_digit())){
            return Err("E_ID: canonical namespace ordinal or hierarchy".into());
        }
        parts.iter().map(|part|Ok(part.parse::<u64>()?)).collect()
    }
    fn parent<'a>(&self,id:&'a str)->Result<Option<&'a str>>{
        self.parse(id)?;
        Ok(if self.legacy_ordinal(id).is_some(){None}else{id.rsplit_once('-').map(|(parent,_)|parent)})
    }
    fn counter_entries<'a>(&self,id:&'a str)->Result<Vec<(&'a str,u64)>>{
        let ordinals=self.parse(id)?;
        if self.legacy_ordinal(id).is_some(){return Ok(vec![("",ordinals[0])]);}
        let mut path=self.code.len();
        Ok(id[self.code.len()..].split('-').zip(ordinals).enumerate().map(|(index,(spelling,ordinal))|{
            let parent=if index==0{""}else{&id[..path-1]};
            path+=spelling.len()+1;(parent,ordinal)
        }).collect())
    }
    fn next(&self,parent:Option<&str>,ordinal:u64)->Result<String>{
        if ordinal==0{return Err("E_LIMIT: canonical ordinal overflow".into());}
        if let Some(parent)=parent{
            if self.parse(parent)?.len()>self.max_depth{return Err("E_ID: canonical hierarchy depth exhausted".into());}
            Ok(format!("{parent}-{ordinal}"))
        }else{Ok(format!("{}{:0width$}",self.code,ordinal,width=self.allocation_digits))}
    }
}
pub(crate) fn validate_series_definition(value:&Value)->Result<()>{
    serde_json::from_value::<Definition>(value.clone())?.validate_series()
}
pub(crate) fn preserve_source_revision(previous:&Value,entry:&Value)->Result<()>{
    let old=&previous["payload"]["sourceRecord"];
    if old["canonicalNamespace"]==entry["canonicalNamespace"]&&old["canonicalId"]==entry["canonicalId"]&&
        old["revision"].as_str().is_some_and(|revision|!revision.is_empty())&&old["revision"]==entry["revision"]&&old!=entry{
        return Err("E_INTEGRITY: canonical source changed immutable entry content without a new revision".into());
    }Ok(())
}
#[derive(Clone,Debug,Serialize,Deserialize,PartialEq,Eq,PartialOrd,Ord)]
#[serde(deny_unknown_fields,rename_all="camelCase")]
struct Reference{canonical_namespace:String,canonical_id:String}
#[derive(Clone,Debug,Serialize,Deserialize,PartialEq,Eq,PartialOrd,Ord)]
#[serde(deny_unknown_fields,rename_all="camelCase")]
struct Alias{text:String,locale:String,scope:String}
#[derive(Clone,Debug,Serialize,Deserialize)]
#[serde(deny_unknown_fields,rename_all="camelCase")]
struct Link{role:String,target:Reference}
#[derive(Clone)]
struct Namespace{definition:Definition,count:u64,state:String,source:Value}
#[derive(Default)]
struct Catalog{ids:MerkleMap,names:MerkleMap,counters:MerkleMap,incoming:MerkleMap,history:MerkleMap,namespaces:BTreeMap<String,Namespace>}
fn key(namespace:&str,id:&str)->Vec<u8>{format!("{namespace}\0{id}").into_bytes()}
fn roster_posting_range(work:&str)->(Vec<u8>,Vec<u8>){
    let start=key("RosterSource",&format!("wikidata-roster:{work}:"));
    let mut end=start.clone();*end.last_mut().expect("nonempty exact roster prefix")=b';';
    (start,end)
}
fn name_prefix(namespace:&str,name:&str)->Result<Vec<u8>>{
    // This is a disposable internal lookup key. The externally meaningful
    // canonical ID and every exact name remain unmodified in signed records.
    let mut prefix=key(namespace,&format!("{:x}",Sha256::digest(normalize(name)?.as_bytes())));prefix.push(0);Ok(prefix)
}
fn namespace_key(bytes:&[u8])->Result<(&str,&str)>{
    std::str::from_utf8(bytes)?.split_once('\0').ok_or_else(||"E_INTEGRITY: canonical index key".into())
}
fn locale(s:&str)->bool{!s.is_empty()&&s.len()<=64&&s.bytes().all(|b|b.is_ascii_alphanumeric()||b==b'-')}
fn aliases(payload:&Value)->Result<BTreeSet<Alias>>{
    let name=operative::field(payload,"canonicalName")?;normalize(name)?;
    let loc=payload["locale"].as_str().unwrap_or("und");let scope=payload["scope"].as_str().unwrap_or("");
    if !locale(loc)||scope.len()>256||scope.contains('\0'){return Err("E_TYPE: canonical name scope/locale".into());}
    let mut result=BTreeSet::from([Alias{text:name.into(),locale:loc.into(),scope:scope.into()}]);
    let values=payload["aliases"].as_array().ok_or("E_TYPE: canonical aliases")?;
    for value in values{
        let alias=if let Some(text)=value.as_str(){Alias{text:text.into(),locale:loc.into(),scope:scope.into()}}
            else{serde_json::from_value::<Alias>(value.clone())?};
        normalize(&alias.text)?;
        if !locale(&alias.locale)||alias.scope.len()>256||alias.scope.contains('\0'){return Err("E_TYPE: canonical alias scope/locale".into());}
        result.insert(alias);
    }Ok(result)
}
fn links(payload:&Value)->Result<Vec<Link>>{
    let values=payload["relationships"].as_array().filter(|a|a.len()<=MAX_LINKS).ok_or("E_TYPE: canonical relationships")?;
    let mut seen=BTreeSet::new();let mut result=Vec::new();
    for value in values{let link:Link=serde_json::from_value(value.clone())?;
        if !token(&link.role)||!seen.insert((link.role.clone(),link.target.clone())){return Err("E_RELATION: duplicate or invalid canonical relationship".into());}
        result.push(link);
    }Ok(result)
}
fn active(record:&Value)->bool{record["payload"]["lifecycle"].as_str().unwrap_or("active")=="active"}
fn ref_of(record:&Value)->Result<Reference>{Ok(Reference{canonical_namespace:operative::field(&record["payload"],"canonicalNamespace")?.into(),canonical_id:operative::field(&record["payload"],"canonicalId")?.into()})}
fn named<'a>(values:&'a Value,id:&str)->Option<&'a Value>{
    values.as_object().and_then(|values|values.get(id)).or_else(||values.as_array().and_then(|values|values.iter().find(|row|row["id"]==id||row["canonicalID"]==id)))
}
fn validate_candidate(taxonomy:&Value,record:&Value,catalog:&Catalog)->Result<()>{
    let payload=&record["payload"];
    for(family,attribute)in payload["attributes"].as_object().ok_or("E_TYPE: Character candidate attributes")?{
        if catalog.namespaces.get(family).is_some_and(|namespace|namespace.state!="active"){
            return Err("E_INCOMPLETE: canonical attribute namespace is not admitted".into());
        }
        if named(&taxonomy["families"],family).is_none_or(|value|value["scope"]!="subject")||
            !matches!(attribute["status"].as_str(),Some("known"|"unknown"|"conflicted"|"inapplicable")){
            return Err("E_SCOPE: Character canonical attribute family or evidence state".into());
        }
        let empty=Vec::new();let values=if attribute["values"].is_null(){&empty}else{
            attribute["values"].as_array().filter(|values|values.len()<=MAX_LINKS).ok_or("E_TYPE: canonical Character values")?};
        let range=crate::knowledge_native::taxonomy_range(&attribute["range"])?;
        if attribute["status"]=="known"&&((values.is_empty()&&range.is_none())||attribute["evidence"].as_array().is_none_or(Vec::is_empty)){
            return Err("E_EVIDENCE: known canonical Character attribute needs values or range and actual evidence".into());
        }
        for id in values{
            let id=id.as_str().ok_or("E_ID: canonical Character attribute ID")?;
            if named(&taxonomy["terms"],id).is_none_or(|term|term["family"]!=*family||(active(record)&&term["lifecycle"]=="retired")){
                return Err("E_RELATION: Character attribute lacks its actual active canonical family term".into());
            }
        }
    }
    if let Some(character)=payload.get("character").filter(|value|!value.is_null()){
        let object:SemanticId=operative::field(character,"object")?.parse()?;let owner:NamespaceId=operative::field(character,"namespace")?.parse()?;
        let _:Digest=operative::field(character,"revision")?.parse()?;
        if object.namespace!=owner||record["authority"]==owner.to_string(){return Err("E_AUTHORITY: Character comparison source must retain its independent exact authority".into());}
    }else if payload["associationStatus"]=="associated"{return Err("E_EVIDENCE: missing native Character cannot be marked associated".into());}
    Ok(())
}
fn validate_record(def:&Definition,record:&Value,namespace:NamespaceId)->Result<()>{
    let id=SemanticId::from_str(operative::field(record,"id")?)?;let p=&record["payload"];
    let expected_type=match def.kind.as_str(){"character"=>"taxonomy:candidate","tag"=>"taxonomy:term",_=>"taxonomy:canonical-entity"};
    if id.namespace!=namespace||record["authority"]!=namespace.to_string()||record["kind"]!="Object"||record["type"]!=expected_type||
        p["canonicalNamespace"]!=def.code||p["kind"]!=def.kind||!matches!(p["lifecycle"].as_str(),Some("active"|"retired"))||
        !p["attributes"].is_object()||!p["evidence"].is_array(){return Err("E_TYPE: canonical entity record".into());}
    def.parse(operative::field(p,"canonicalId")?)?;aliases(p)?;links(p)?;
    if def.kind=="character"&&(p["identity"]!=p["canonicalId"]||!matches!(p["associationStatus"].as_str(),Some("unassociated"|"associated"|"conflicted"|"unknown"))){
        return Err("E_IDENTITY: canonical CH and native Character candidate identity".into());
    }
    if def.kind=="tag"&&(p["family"]!=def.code||p["canonicalID"]!=p["canonicalId"]){return Err("E_IDENTITY: canonical term and family identity".into());}
    if def.kind=="tag"{let _=crate::knowledge_native::taxonomy_range(&p["range"])?;}
    if let Some(schema)=def.authority_contract.get("attributesSchema"){
        if !crate::owned_decode::valid(&p["attributes"],schema){return Err("E_TYPE: canonical attributes violate their authority-defined native schema".into());}
    }
    Ok(())
}
fn public_entry(hash:Digest,entry:&Value,definition:&Definition)->Value{
    let mut value=entry["payload"].clone();
    value["object"]=entry["id"].clone();
    value["entryDigest"]=json!(hash.to_string());
    // Derive the marker solely from this signed definition, never a
    // user-provided field in the entry. This is query data, not a mutation.
    let ordinal=value["canonicalId"].as_str().and_then(|id|definition.legacy_ordinal(id));
    if let Some(fields)=value.as_object_mut(){
        fields.remove("historicalIdentityOrdinal");
        if let Some(n)=ordinal{fields.insert("historicalIdentityOrdinal".into(),json!(n));}
    }
    value
}
impl Catalog{
    fn load(store:&impl ChunkRead,value:&Value)->Result<Self>{
        if value.is_null(){return Ok(Self::default());}
        if value["schema"]!="asterion.k07.canonical-index/1"{return Err("E_TYPE: canonical catalog schema".into());}
        let values=value["namespaces"].as_object().filter(|m|m.len()<=MAX_NAMESPACE).ok_or("E_LIMIT: canonical namespace population")?;
        let mut namespaces=BTreeMap::new();
        for(code,value)in values{
            let definition:Definition=serde_json::from_value(value["definition"].clone())?;definition.validate()?;
            if code!=&definition.code||!matches!(value["state"].as_str(),Some("importing"|"active"))||
                value["source"]["admission"]!="owner-authorized-canonical-source"{return Err("E_AUTHORITY: canonical namespace admission".into());}
            namespaces.insert(code.clone(),Namespace{definition,count:value["count"].as_u64().ok_or("E_TYPE: canonical count")?,
                state:operative::field(value,"state")?.into(),source:value["source"].clone()});
        }
        Ok(Self{ids:read_map(store,&value["ids"])?,names:read_map(store,&value["names"])?,counters:read_map(store,&value["counters"])?,
            incoming:read_map(store,&value["incoming"])?,history:read_map(store,&value["history"])?,namespaces})
    }
    fn value(&self,store:&impl ChunkRead)->Result<Value>{
        let namespaces=self.namespaces.iter().map(|(code,n)|(code.clone(),json!({"definition":n.definition,"count":n.count,"state":n.state,"source":n.source}))).collect::<serde_json::Map<_,_>>();
        Ok(json!({"schema":"asterion.k07.canonical-index/1","ids":map_ref(store,self.ids)?,"names":map_ref(store,self.names)?,
            "counters":map_ref(store,self.counters)?,"incoming":map_ref(store,self.incoming)?,"history":map_ref(store,self.history)?,"namespaces":namespaces}))
    }
    fn namespace(&self,code:&str,require_active:bool)->Result<&Namespace>{
        let n=self.namespaces.get(code).ok_or("E_UNAVAILABLE: no admitted canonical namespace definition")?;
        if require_active&&n.state!="active"{return Err("E_INCOMPLETE: canonical namespace enrollment is not sealed".into());}Ok(n)
    }
    fn entry(&self,store:&impl ChunkRead,reference:&Reference)->Result<Option<(Digest,Value)>>{
        let def=&self.namespace(&reference.canonical_namespace,false)?.definition;def.parse(&reference.canonical_id)?;
        let Some(hash)=self.ids.get(store,&key(&reference.canonical_namespace,&reference.canonical_id))?else{return Ok(None);};
        let chunk=store.get(hash)?;if chunk.kind!=ChunkKind::OBJECT{return Err("E_INTEGRITY: canonical entity chunk kind".into());}
        let record=projection(&cbor::decode(&chunk.bytes,Default::default())?)?;
        if ref_of(&record)?!=*reference{return Err("E_INTEGRITY: canonical ID index mismatch".into());}Ok(Some((hash,record)))
    }
    fn high(&self,store:&impl ChunkRead,code:&str,parent:&str)->Result<u64>{
        self.counters.get(store,&key(code,parent))?.map(|h|raw_json(store,h)?.as_u64().ok_or_else(||"E_INTEGRITY: canonical high-water".into()))
            .transpose().map(|v|v.unwrap_or(0))
    }
    fn advance(&mut self,store:&mut impl ChunkWrite,def:&Definition,id:&str)->Result<()>{
        for(parent,ordinal)in def.counter_entries(id)?{
            let next=self.high(store,&def.code,parent)?.max(ordinal);let hash=raw_put(store,&json!(next))?;
            self.counters=self.counters.insert(store,&key(&def.code,parent),hash)?;
        }Ok(())
    }
    fn resolve(&self,store:&impl ChunkRead,code:&str,name:&str,loc:&str,scope:&str,cancel:&AtomicBool)->Result<BTreeSet<String>>{
        self.namespace(code,true)?;let normalized=normalize(name)?;let start=name_prefix(code,name)?;
        let mut end=start.clone();*end.last_mut().ok_or("E_INTERNAL")?=1;let mut cursor=None;let mut ids=BTreeSet::new();
        loop{
            let page=self.names.range(store,&start,Some(&end),cursor.as_ref(),MAX_PAGE,MAX_PAGE*256,cancel)?;
            for(_,hash)in page.entries{
                let row=raw_json(store,hash)?;
                if row["normalizedName"]!=normalized{return Err("E_INTEGRITY: canonical name index binding".into());}
                let row_locale=operative::field(&row,"locale")?;let row_scope=operative::field(&row,"scope")?;
                if (loc=="*"||row_locale==loc||row_locale=="und")&&(scope=="*"||row_scope==scope){
                    ids.insert(operative::field(&row,"canonicalId")?.to_owned());
                    if ids.len()>MAX_LINKS{return Err("E_INCOMPLETE: canonical name needs a narrower locale, scope or exact ID".into());}
                }
            }
            cursor=page.next;if cursor.is_none(){break;}
        }Ok(ids)
    }
    fn index_names(&mut self,store:&mut impl ChunkWrite,record:&Value,add:bool)->Result<()>{
        let reference=ref_of(record)?;
        for alias in aliases(&record["payload"])?{
            let mut key=name_prefix(&reference.canonical_namespace,&alias.text)?;
            key.extend_from_slice(&crate::operative::canonical(&json!([reference.canonical_id,alias.locale,alias.scope]))?);
            let binding=json!({"canonicalId":reference.canonical_id,"locale":alias.locale,"scope":alias.scope,"normalizedName":normalize(&alias.text)?});
            self.names=if !add{self.names.remove(store,&key)?}else{let hash=raw_put(store,&binding)?;self.names.insert(store,&key,hash)?};
        }Ok(())
    }
    fn referenced(&self,store:&impl ChunkRead,taxonomy:&Value,target:&Reference,budget:&RefCell<&mut Budget<'_>>)->Result<bool>{
        let mut start=key(&target.canonical_namespace,&target.canonical_id);start.push(0);
        let mut end=start.clone();*end.last_mut().ok_or("E_INTERNAL")?=1;let mut cursor=None;
        loop{
            let maximum=usize::try_from(budget.borrow().limits.work.saturating_sub(budget.borrow().work))?;
            let cancel=budget.borrow().cancellation();let page=self.incoming.range(store,&start,Some(&end),cursor.as_ref(),MAX_PAGE,maximum,cancel)?;
            for(_,hash)in page.entries{
                let incoming=raw_json(store,hash)?;let source:Reference=serde_json::from_value(incoming["source"].clone())?;
                let(_,row)=self.relation_target(store,taxonomy,&source,false)?;
                if active(&row){return Ok(true);}
            }cursor=page.next;if cursor.is_none(){return Ok(false);}
        }
    }
    fn index_links(&mut self,store:&mut impl ChunkWrite,record:&Value,add:bool)->Result<()>{
        let reference=ref_of(record)?;
        let mut items=links(&record["payload"])?;
        // Hierarchical IDs own an implicit parent relationship. It participates
        // in retirement/reference safety without inventing a taxonomy tag.
        let def=&self.namespace(&reference.canonical_namespace,false)?.definition;
        if let Some(parent)=def.parent(&reference.canonical_id)?{items.push(Link{role:"$parent".into(),target:Reference{canonical_namespace:reference.canonical_namespace.clone(),canonical_id:parent.into()}});}
        if def.kind=="character"{
            let target=&record["payload"]["character"];
            if target["localIdentity"].is_string()&&target["namespace"].is_string(){
                // Reverse lookup is an index over the actual signed association,
                // not an independently editable name or duplicate Character.
                let owner=operative::field(target,"namespace")?;NamespaceId::from_str(owner)?;
                items.push(Link{role:"$independent-k01".into(),target:Reference{canonical_namespace:"K01".into(),canonical_id:owner.into()}});
            }
            for source_key in crate::native_session::k07_evolution::roster_bindings(&record["payload"]){
                items.push(Link{role:"$roster-source".into(),target:Reference{canonical_namespace:"RosterSource".into(),canonical_id:source_key}});
            }
            for(family,attribute)in record["payload"]["attributes"].as_object().ok_or("E_TYPE: canonical Character attributes")?{
                for id in attribute["values"].as_array().into_iter().flatten(){
                    items.push(Link{role:format!("$attribute:{family}"),target:Reference{canonical_namespace:family.clone(),canonical_id:id.as_str().ok_or("E_TYPE: canonical attribute ID")?.into()}});
                }
            }
        }
        self.index_explicit_links(store,&reference,items,add)
    }
    fn index_explicit_links(&mut self,store:&mut impl ChunkWrite,reference:&Reference,items:Vec<Link>,add:bool)->Result<()>{
        for link in items{
            let mut key=key(&link.target.canonical_namespace,&link.target.canonical_id);key.push(0);
            key.extend_from_slice(&crate::operative::canonical(&json!([reference,link.role]))?);
            let binding=json!({"source":reference,"role":link.role});
            self.incoming=if !add{self.incoming.remove(store,&key)?}else{let hash=raw_put(store,&binding)?;self.incoming.insert(store,&key,hash)?};
        }Ok(())
    }
    fn index_series_links(&mut self,store:&mut impl ChunkWrite,record:&Value,add:bool)->Result<()>{
        let payload=&record["payload"];let code=operative::field(payload,"series_code")?;
        let reference=Reference{canonical_namespace:"SE".into(),canonical_id:code.into()};
        let mut items=links(payload)?;let franchise=operative::field(payload,"franchise")?;
        if franchise!=code{items.push(Link{role:"$franchise".into(),target:Reference{canonical_namespace:"SE".into(),canonical_id:franchise.into()}});}
        self.index_explicit_links(store,&reference,items,add)
    }
    fn put(&mut self,store:&mut impl ChunkWrite,record:&Value,old:Option<&Value>)->Result<Digest>{
        let reference=ref_of(record)?;let def=self.namespace(&reference.canonical_namespace,false)?.definition.clone();
        if let Some(old)=old{
            if let Some(hash)=self.ids.get(store,&key(&reference.canonical_namespace,&reference.canonical_id))?{self.archive(store,&reference,hash)?;}
            self.index_names(store,old,false)?;self.index_links(store,old,false)?;
        }
        let hash=store.put(ChunkKind::OBJECT,&cbor::encode(&native_value(record)?,Default::default())?)?;
        self.ids=self.ids.insert(store,&key(&reference.canonical_namespace,&reference.canonical_id),hash)?;
        self.index_names(store,record,true)?;self.index_links(store,record,true)?;self.advance(store,&def,&reference.canonical_id)?;
        if old.is_none(){let n=self.namespaces.get_mut(&reference.canonical_namespace).ok_or("E_INTEGRITY: canonical namespace")?;n.count=n.count.checked_add(1).ok_or("E_LIMIT: canonical count")?;}
        Ok(hash)
    }
    fn archive(&mut self,store:&mut impl ChunkWrite,reference:&Reference,previous:Digest)->Result<()>{
        use crate::neutral::{closure::{Closure,Edge},identity::DependencyClass};
        let key=key(&reference.canonical_namespace,&reference.canonical_id);let mut roots=vec![Edge{target:ChunkRef::from_chunk(&store.get(previous)?),class:DependencyClass::Replay,scope:"previous-entry".into()}];
        if let Some(history)=self.history.get(store,&key)?{roots.push(Edge{target:ChunkRef::from_chunk(&store.get(history)?),class:DependencyClass::Replay,scope:"previous-history".into()});}
        let hash=store.put(ChunkKind::CLOSURE,&Closure{operation:"canonical.history".into(),roots}.bytes()?)?;
        self.history=self.history.insert(store,&key,hash)?;Ok(())
    }
    fn historical(&self,store:&impl ChunkRead,reference:&Reference,wanted:Digest,budget:&RefCell<&mut Budget<'_>>)->Result<Option<Value>>{
        use crate::neutral::closure::Closure;
        let mut next=self.history.get(store,&key(&reference.canonical_namespace,&reference.canonical_id))?;let mut seen=BTreeSet::new();
        while let Some(hash)=next{
            budget.borrow_mut().charge(1,0)?;
            if !seen.insert(hash)||seen.len()as u64*64>budget.borrow().limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: canonical correction history".into());}
            let chunk=store.get(hash)?;if chunk.kind!=ChunkKind::CLOSURE{return Err("E_INTEGRITY: canonical history kind".into());}
            let closure=Closure::from_bytes(&chunk.bytes)?;if closure.operation!="canonical.history"{return Err("E_INTEGRITY: canonical history operation".into());}
            next=None;
            for edge in closure.roots{
                if edge.scope=="previous-history"{if next.replace(edge.target.digest).is_some(){return Err("E_INTEGRITY: canonical history fork".into());}}
                else if edge.scope=="previous-entry"&&edge.target.digest==wanted{
                    let chunk=store.get(wanted)?;edge.target.verify(&chunk)?;
                    return Ok(Some(crate::native_session::decode_projection(&chunk.bytes,budget.borrow().limits.memory_bytes/2)?));
                }
            }
        }Ok(None)
    }
    fn relation_target(&self,store:&impl ChunkRead,taxonomy:&Value,reference:&Reference,allow_importing:bool)->Result<(String,Value)>{
        if reference.canonical_namespace=="SE"{
            let(_,row)=canonical_series::legacy_entry(store,taxonomy,&reference.canonical_id)?.ok_or("E_RELATION: unknown canonical series reference")?;
            return Ok(("series".into(),row));
        }
        let n=self.namespace(&reference.canonical_namespace,!allow_importing)?;
        let(_,row)=self.entry(store,reference)?.ok_or("E_RELATION: unknown canonical entity reference")?;Ok((n.definition.kind.clone(),row))
    }
    fn validate_links(&self,store:&impl ChunkRead,taxonomy:&Value,record:&Value,allow_importing:bool,budget:&RefCell<&mut Budget<'_>>)->Result<()>{
        let reference=ref_of(record)?;let def=&self.namespace(&reference.canonical_namespace,!allow_importing)?.definition;
        if def.kind=="character"{validate_candidate(taxonomy,record,self)?;}
        if let Some(parent)=def.parent(&reference.canonical_id)?{
            let(_,p)=self.relation_target(store,taxonomy,&Reference{canonical_namespace:def.code.clone(),canonical_id:parent.into()},allow_importing)?;
            if active(record)&&!active(&p){return Err("E_RELATION: active hierarchical entity has a retired parent".into());}
        }
        self.validate_explicit_links(store,taxonomy,record,&reference,&def.relationships,allow_importing,budget)
    }
    fn validate_series_links(&self,store:&impl ChunkRead,taxonomy:&Value,record:&Value,budget:&RefCell<&mut Budget<'_>>)->Result<()>{
        let definition:Definition=serde_json::from_value(taxonomy["seriesIndex"]["source"]["definition"].clone())?;
        definition.validate_series()?;
        if let Some(schema)=definition.authority_contract.get("attributesSchema"){
            if !crate::owned_decode::valid(&record["payload"]["attributes"],schema){return Err("E_TYPE: SE attributes violate their authority-defined native schema".into());}
        }
        let reference=Reference{canonical_namespace:"SE".into(),canonical_id:operative::field(&record["payload"],"series_code")?.into()};
        self.validate_explicit_links(store,taxonomy,record,&reference,&definition.relationships,false,budget)
    }
    fn validate_explicit_links(&self,store:&impl ChunkRead,taxonomy:&Value,record:&Value,reference:&Reference,
        rules:&BTreeMap<String,RelationRule>,allow_importing:bool,budget:&RefCell<&mut Budget<'_>>)->Result<()>{
        let mut counts=BTreeMap::<String,u32>::new();
        for link in links(&record["payload"])?{
            budget.borrow_mut().charge(1,0)?;
            let rule=rules.get(&link.role).ok_or("E_RELATION: relationship is not defined by the canonical namespace authority")?;
            let(kind,target)=self.relation_target(store,taxonomy,&link.target,allow_importing&&link.target.canonical_namespace==reference.canonical_namespace)?;
            if !rule.target_kinds.contains(&kind)||(active(record)&&!rule.allow_retired&&!active(&target)){
                return Err("E_RELATION: canonical relationship target kind or lifecycle".into());
            }
            let count=counts.entry(link.role.clone()).or_default();*count=count.checked_add(1).ok_or("E_LIMIT: canonical relation cardinality")?;
            if *count>rule.maximum{return Err("E_RELATION: canonical relation maximum cardinality".into());}
            if rule.acyclic{
                let mut pending=BTreeSet::from([link.target.clone()]);let mut seen=BTreeSet::new();
                while let Some(node)=pending.pop_first(){
                    budget.borrow_mut().charge(1,0)?;
                    if &node==reference{return Err("E_RELATION: canonical relationship cycle".into());}
                    if !seen.insert(node.clone()){continue;}
                    if (seen.len()+pending.len())as u64*1024>budget.borrow().limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: canonical relation traversal".into());}
                    let(_,target)=self.relation_target(store,taxonomy,&node,allow_importing)?;
                    // Legacy SE records without explicit relationships have
                    // only their established franchise link. An admitted SE
                    // snapshot has actual declared links and must participate
                    // in the same cross-namespace cycle proof as every entity.
                    if node.canonical_namespace=="SE"&&target["payload"].get("relationships").is_none(){continue;}
                    for child in links(&target["payload"])?{if child.role==link.role{pending.insert(child.target);}}
                }
            }
        }
        for(role,rule)in rules{if active(record)&&counts.get(role).copied().unwrap_or(0)<rule.minimum{return Err("E_RELATION: mandatory canonical relationship missing".into());}}
        Ok(())
    }
}

pub(crate) fn protect_generic_change(old:Option<&Value>,new:&Value)->Result<()>{
    let prior=old.unwrap_or(&Value::Null);
    if ((matches!(prior["type"].as_str(),Some("taxonomy:canonical-entity"|"taxonomy:term"))&&!prior["payload"]["canonicalNamespace"].is_null())||
        (matches!(new["type"].as_str(),Some("taxonomy:canonical-entity"|"taxonomy:term"))&&!new["payload"]["canonicalNamespace"].is_null()))&&prior!=new{
        return Err("E_PERMISSION: canonical entities require indexed owner maintenance".into());
    }
    if prior["payload"]["canonicalNamespace"]=="CH"||new["payload"]["canonicalNamespace"]=="CH"{
        if prior["type"]!="taxonomy:candidate"||new["type"]!="taxonomy:candidate"{return Err("E_PERMISSION: canonical CH enrollment requires indexed maintenance".into());}
        let mut allowed=prior.clone();
        for field in ["character","attributes","associationStatus","uncertainty","status","evidence","maintenance","revision"]{
            if let Some(value)=new["payload"].get(field){allowed["payload"][field]=value.clone();}
            else if let Some(fields)=allowed["payload"].as_object_mut(){fields.remove(field);}
        }
        if allowed!=*new{return Err("E_PERMISSION: operational Character correction cannot replace canonical identity, aliases or relationships".into());}
    }
    if prior["payload"]["data"]["taxonomy"]["canonicalIndex"]!=new["payload"]["data"]["taxonomy"]["canonicalIndex"]{
        return Err("E_PERMISSION: canonical namespace indexes require indexed owner maintenance".into());
    }
    if prior["payload"]["data"]["taxonomy"]["externalPending"]!=new["payload"]["data"]["taxonomy"]["externalPending"]{
        return Err("E_PERMISSION: canonical snapshot progress requires authenticated snapshot maintenance".into());
    }
    if old.is_some()&&prior["payload"]["data"]["taxonomy"]["externalAuthority"]!=new["payload"]["data"]["taxonomy"]["externalAuthority"]{
        return Err("E_PERMISSION: canonical authority mode cannot be changed by an ordinary content edit".into());
    }
    if prior["payload"]["data"]["taxonomy"]["nativeMigration"]!=new["payload"]["data"]["taxonomy"]["nativeMigration"]{
        return Err("E_PERMISSION: native canonical authority provenance requires owner migration".into());
    }Ok(())
}

/// Internal UUID reuse cannot replace an unrelated object even when the owner
/// supplies an exact external allocation. External IDs and semantic IDs have
/// independent collision checks and never stand in for one another.
pub(crate) fn preserve_semantic_identity(old:Option<&Value>,new:&Value)->Result<()>{
    let Some(old)=old else{return Ok(());};
    if matches!(new["type"].as_str(),Some("taxonomy:canonical-entity"|"taxonomy:series"|"taxonomy:candidate"|"taxonomy:term")){
        let enrolling=old["payload"]["canonicalNamespace"].is_null()&&match new["type"].as_str(){
            Some("taxonomy:candidate")=>old["payload"]["identity"]==new["payload"]["canonicalId"],
            Some("taxonomy:term")=>old["payload"]["canonicalID"]==new["payload"]["canonicalId"]||old["payload"]["id"]==new["payload"]["canonicalId"],_=>false};
        if old["id"]!=new["id"]||old["type"]!=new["type"]||old["authority"]!=new["authority"]||
            (!enrolling&&(old["payload"]["canonicalNamespace"]!=new["payload"]["canonicalNamespace"]||
            old["payload"]["canonicalId"]!=new["payload"]["canonicalId"]))||old["payload"]["series_code"]!=new["payload"]["series_code"]{
            return Err("E_IDENTITY: canonical allocation collides with another semantic object".into());
        }
    }Ok(())
}

/// Retarget all changed operative record edges, including any directly
/// exported canonical entity. Replay, optional, and evidence edges retain the
/// exact prior bytes and scopes; they are not rewritten as current evidence.
pub(crate) fn refresh_changed_closures(store:&mut impl ChunkWrite,manifest:&mut crate::neutral::identity::RevisionManifest,
    replacements:&BTreeMap<Digest,ChunkRef>,profile_previous:Digest)->Result<()>{
    use crate::neutral::{closure::Closure,identity::DependencyClass};
    for(name,export)in &mut manifest.exports{
        let chunk=store.get(export.closure)?;if chunk.kind!=ChunkKind::CLOSURE{return Err("E_INTEGRITY: canonical export closure kind".into());}
        let mut closure=Closure::from_bytes(&chunk.bytes)?;let mut changed=false;let mut profile=false;
        for edge in &mut closure.roots{
            if edge.class==DependencyClass::Operative{
                if edge.target.digest==profile_previous{profile=true;}
                if let Some(target)=replacements.get(&edge.target.digest){edge.target=*target;changed=true;}
            }
        }
        if name=="asterion.profile"&&!profile{return Err("E_INTEGRITY: canonical profile closure lacks its actual prior root".into());}
        if changed{export.closure=store.put(ChunkKind::CLOSURE,&closure.bytes()?)?;}
    }Ok(())
}

fn action_reference(action:&Value)->Result<Reference>{Ok(Reference{canonical_namespace:operative::field(action,"canonicalNamespace")?.into(),canonical_id:operative::field(action,"canonicalId")?.into()})}
fn record(namespace:NamespaceId,def:&Definition,mut p:Value,object:Option<&str>)->Result<Value>{
    if !p.is_object(){return Err("E_TYPE: canonical source record".into());}
    p["canonicalNamespace"]=json!(def.code);p["kind"]=json!(def.kind);
    if p.get("lifecycle").is_none(){p["lifecycle"]=json!("active");}
    if p.get("locale").is_none(){p["locale"]=json!("und");}if p.get("scope").is_none(){p["scope"]=json!("");}
    for key in ["aliases","relationships","evidence"]{if p.get(key).is_none(){p[key]=json!([]);}}
    if p.get("attributes").is_none(){p["attributes"]=json!({});}
    let native_type=if def.kind=="character"{
        if p.get("identity").is_some_and(|identity|*identity!=p["canonicalId"]){return Err("E_IDENTITY: Character canonical identity disagreement".into());}
        p["identity"]=p["canonicalId"].clone();
        if p.get("associationStatus").is_none(){p["associationStatus"]=json!(if p["character"].is_null(){"unassociated"}else{"associated"});}
        p.as_object_mut().ok_or("E_TYPE")?.remove("revision");p["revision"]=json!(operative::digest("taxonomy-entry/v1",&p)?);
        "taxonomy:candidate"
    }else if def.kind=="tag"{
        p["family"]=json!(def.code);p["canonicalID"]=p["canonicalId"].clone();p["name"]=p["canonicalName"].clone();"taxonomy:term"
    }else{"taxonomy:canonical-entity"};
    let id=match object{Some(id)=>SemanticId::from_str(id)?,None=>SemanticId::mint(namespace)?};
    if id.namespace!=namespace{return Err("E_AUTHORITY: foreign canonical semantic object".into());}
    let row=json!({"id":id.to_string(),"kind":"Object","type":native_type,"authority":namespace.to_string(),"payload":p});
    validate_record(def,&row,namespace)?;Ok(row)
}

fn refresh_record(record:&mut Value)->Result<()>{
    let candidate=record["type"]=="taxonomy:candidate";let term=record["type"]=="taxonomy:term";
    let payload=&mut record["payload"];
    if term{payload["name"]=payload["canonicalName"].clone();}
    if candidate{
        payload.as_object_mut().ok_or("E_TYPE: canonical candidate payload")?.remove("revision");
        payload["revision"]=json!(operative::digest("taxonomy-entry/v1",payload)?);
    }Ok(())
}
fn prior_native(store:&Store<'_,'_,'_>,baseline:&BTreeMap<String,Digest>,root:&Value,def:&Definition,id:&str)->Result<Option<(Digest,Value)>>{
    let label=match def.kind.as_str(){"character"=>format!("taxonomy/candidate/{id}"),"tag"=>format!("taxonomy/term/{id}"),_=>return Ok(None)};
    let Some(object)=root["payload"]["data"]["constructionIdentityMap"][&label].as_str()else{return Ok(None);};
    let semantic:SemanticId=object.parse()?;
    let object_root=baseline.get("objects").copied();
    let hash=(MerkleMap{root:object_root}).get(store,&semantic.key())?.ok_or("E_INTEGRITY: retained taxonomy identity map points outside semantic state")?;
    let chunk=store.get(hash)?;let row=crate::native_session::decode_projection(&chunk.bytes,store.budget.borrow().limits.memory_bytes/2)?;
    let expected_type=if def.kind=="character"{"taxonomy:candidate"}else{"taxonomy:term"};
    if row["id"]!=object||row["type"]!=expected_type{return Err("E_IDENTITY: retained taxonomy record kind".into());}
    if def.kind=="character"&&row["payload"]["identity"]!=id{return Err("E_IDENTITY: retained candidate CH association".into());}
    if def.kind=="tag"&&row["payload"]["canonicalID"].as_str().or_else(||row["payload"]["id"].as_str()).is_some_and(|prior|prior!=id){return Err("E_IDENTITY: retained term canonical association".into());}
    Ok(Some((hash,row)))
}
fn legacy_candidate_reference(store:&Store<'_,'_,'_>,baseline:&BTreeMap<String,Digest>,family:&str,id:&str)->Result<bool>{
    let objects=MerkleMap{root:baseline.get("objects").copied()};let mut cursor=None;
    loop{
        let maximum=usize::try_from(store.budget.borrow().limits.work.saturating_sub(store.budget.borrow().work))?;
        let cancel=store.budget.borrow().cancellation();let page=objects.range(store,&[],None,cursor.as_ref(),128,maximum,cancel)?;
        for(_,hash)in page.entries{
            let chunk=store.get(hash)?;let row=crate::native_session::decode_projection(&chunk.bytes,store.budget.borrow().limits.memory_bytes/2)?;
            if row["type"]=="taxonomy:candidate"&&active(&row)&&row["payload"]["attributes"][family]["values"].as_array().is_some_and(|values|values.iter().any(|value|value==id)){
                return Ok(true);
            }
        }
        cursor=page.next;if cursor.is_none(){return Ok(false);}
    }
}

fn install_taxonomy_projection(taxonomy:&mut Value,catalog:&Catalog,record:&Value,budget:&RefCell<&mut Budget<'_>>)->Result<()>{
    let reference=ref_of(record)?;let definition=&catalog.namespace(&reference.canonical_namespace,false)?.definition;
    if definition.kind=="tag"{
        if named(&taxonomy["families"],&definition.code).is_none(){
            let family=&definition.authority_contract["recognitionFamily"];
            if family["canonicalID"]!=definition.code||!matches!(family["scope"].as_str(),Some("subject"|"image")){
                return Err("E_INCOMPLETE: canonical tag namespace requires its actual recognition family authority".into());
            }
            taxonomy["families"].as_object_mut().ok_or("E_TYPE: native canonical family map")?.insert(definition.code.clone(),family.clone());
        }
        let id=&reference.canonical_id;let mut term=named(&taxonomy["terms"],id).cloned().unwrap_or_else(||json!({}));
        for(key,value)in record["payload"].as_object().ok_or("E_TYPE: canonical term state")?{
            if !matches!(key.as_str(),"attributes"|"sourceRecord"|"provenance"|"sourceProvenance"|"maintenance"|"canonicalNamespace"|"canonicalId"|"kind"|"relationships"){
                term[key]=value.clone();
            }
        }
        if let Some(fields)=record["payload"]["attributes"].as_object(){for(key,value)in fields{term[key]=value.clone();}}
        // Explicit current signed canonical relationship edits supersede an older imported attribute projection.
        if record["payload"]["recognitionBroaderAuthority"]=="owner-refinement"{
            if let Some(edges)=record["payload"].get("recognitionBroader"){term["recognitionBroader"]=edges.clone();}
        }
        for field in ["canonicalName","aliases","lifecycle","evidence"]{term[field]=record["payload"][field].clone();}
        term["canonicalID"]=json!(id);term["id"]=json!(id);term["family"]=json!(definition.code);term["name"]=record["payload"]["canonicalName"].clone();
        term["nativeObject"]=record["id"].clone();term["canonicalNamespace"]=json!(definition.code);
        taxonomy["terms"].as_object_mut().ok_or("E_TYPE: native canonical term map")?.insert(id.clone(),term);
        recognition_hierarchy::update_index(taxonomy,id,&definition.code,|work|budget.borrow_mut().charge(work,0))?;
    }
    Ok(())
}

/// The native authority state is signed. Generic editors cannot mutate
/// any K07 semantic record while a cutover or recovery hold is retained.
pub(crate) fn require_mutable_native_view(taxonomy:&Value)->Result<()>{
    if !taxonomy["externalPending"].is_null(){return Err("E_CONFLICT: canonical cutover is in progress".into());}
    if !taxonomy["externalAuthority"].is_null(){
        return Err("E_PERMISSION: signed legacy mirror is read-only; ordinary canonical writes require native K07".into());
    }
    if !taxonomy["nativeMigration"].is_null()&&taxonomy["nativeMigration"]["mode"]!="local-k07"{
        return Err("E_PERMISSION: native canonical authority is retained read-only".into());
    }
    Ok(())
}
pub(crate) fn changed_character_reference(old:Option<&Value>,new:&Value)->bool{
    new["type"]=="taxonomy:candidate"&&(!new["payload"]["character"].is_null()||new["payload"]["associationStatus"]=="associated"||
        old.is_some_and(|prior|!prior["payload"]["character"].is_null()||prior["payload"]["associationStatus"]=="associated"))&&
        old.is_none_or(|prior|prior["payload"]["character"]!=new["payload"]["character"]||prior["payload"]["associationStatus"]!=new["payload"]["associationStatus"])
}

/// Association is a native canonical write. An external replica, an
/// unfinished migration, or a read-only rollback cannot commit it.
pub(crate) fn require_local_association_authority(taxonomy:&Value)->Result<()>{
    require_mutable_native_view(taxonomy)
}

/// Existing taxonomy.update/Creator association patches use the same CH
/// records as the canonical catalog. Synchronize their index and replay root
/// in the same writer transaction after the ordinary reconciliation guards.
pub(crate) fn synchronize_candidate_indexes(store:&mut impl ChunkWrite,baseline:&crate::neutral::identity::RevisionManifest,manifest:&mut crate::neutral::identity::RevisionManifest,
    writes:&mut BTreeSet<String>,memory:u64)->Result<()>{
    if manifest.profile!=Some(Profile::Knowledge(7)){return Ok(());}
    let object=manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: canonical profile export")?.object;
    let mut objects=MerkleMap{root:manifest.semantic_roots.get("objects").copied()};
    let prior=(MerkleMap{root:baseline.semantic_roots.get("objects").copied()}).get(store,&object.key())?.ok_or("E_INTEGRITY: baseline canonical profile")?;
    let profile_hash=objects.get(store,&object.key())?.ok_or("E_INTEGRITY: canonical profile root")?;
    // Check the signed prior profile even when an E09 candidate rewrites the
    // profile and removes evidence of the original authority boundary.
    if prior!=profile_hash{
        let previous=store.get(prior)?;
        let previous=crate::native_session::decode_projection(&previous.bytes,memory/2)?;
        require_mutable_native_view(&previous["payload"]["data"]["taxonomy"])?;
    }
    let chunk=store.get(profile_hash)?;let mut profile=crate::native_session::decode_projection(&chunk.bytes,memory/2)?;
    let taxonomy=&profile["payload"]["data"]["taxonomy"];
    require_mutable_native_view(taxonomy)?;
    if taxonomy["canonicalIndex"].is_null(){return Ok(());}
    let mut catalog=Catalog::load(store,&taxonomy["canonicalIndex"])?;let mut changed=false;let mut replacements=BTreeMap::new();
    for id in writes.iter(){
        let semantic:SemanticId=id.parse()?;let Some(hash)=objects.get(store,&semantic.key())?else{continue;};
        let chunk=store.get(hash)?;let row=crate::native_session::decode_projection(&chunk.bytes,memory/2)?;
        if row["type"]!="taxonomy:candidate"||row["payload"]["canonicalNamespace"]!="CH"{continue;}
        let reference=ref_of(&row)?;let def=&catalog.namespace("CH",true)?.definition;
        validate_record(def,&row,manifest.namespace)?;validate_candidate(taxonomy,&row,&catalog)?;
        let(old_hash,old)=catalog.entry(store,&reference)?.ok_or("E_INTEGRITY: canonical candidate missing from its authoritative index")?;
        if old_hash==hash{continue;}
        preserve_semantic_identity(Some(&old),&row)?;protect_generic_change(Some(&old),&row)?;
        if catalog.put(store,&row,Some(&old))?!=hash{return Err("E_INTEGRITY: canonical candidate index differs from actual native record".into());}
        replacements.insert(old_hash,ChunkRef::from_chunk(&store.get(hash)?));
        changed=true;
    }
    if changed{
        profile["payload"]["data"]["taxonomy"]["canonicalIndex"]=catalog.value(store)?;
        let hash=store.put(ChunkKind::OBJECT,&cbor::encode(&native_value(&profile)?,Default::default())?)?;
        objects=objects.insert(store,&object.key(),hash)?;manifest.semantic_roots.insert("objects".into(),objects.root.ok_or("E_INTEGRITY: canonical profile map")?);writes.insert(object.to_string());
        replacements.insert(prior,ChunkRef::from_chunk(&store.get(hash)?));
        refresh_changed_closures(store,manifest,&replacements,prior)?;
    }Ok(())
}
fn retain(records:&mut BTreeMap<String,Value>,row:Value,retained:&mut u64,budget:&RefCell<&mut Budget<'_>>)->Result<()>{
    let size=crate::native_program::value_bytes(&row,budget.borrow().limits.memory_bytes,0)?;
    *retained=retained.checked_add(size+512).filter(|v|*v<=budget.borrow().limits.memory_bytes/3).ok_or("E_RESOURCE_EXHAUSTED: canonical staged records")?;
    budget.borrow_mut().charge(size.div_ceil(32)+1,0)?;
    records.insert(operative::field(&row,"id")?.into(),row);Ok(())
}
fn receipt(hash:Digest,row:&Value,state:&str)->Value{json!({"state":state,"canonicalNamespace":row["payload"]["canonicalNamespace"],
    "canonicalId":row["payload"]["canonicalId"],"object":row["id"],"entryDigest":hash.to_string()})}

/// A source checkpoint names a complete canonical namespace, while each
/// importPage writes only a bounded verified page. A crash leaves the exact
/// prior page/ordinal; retry is idempotent and allocation cannot start early.
pub(crate) fn snapshot_operation(action:&Value)->bool{
    matches!(action["operation"].as_str(),Some("externalBegin"|"externalPage"|"externalVerify"|"externalAbort"|
        "legacyBegin"|"legacyMember"|"legacyPage"|"legacyVerify"|"legacyActivate"|"legacyAbort"|"legacyRollback"|"legacyReactivate"|"legacyPauseNative"|"legacyResumeNative"))
}

pub(crate) fn maintain(writer:&mut Writer,baseline:&BTreeMap<String,Digest>,root:&Value,action:&Value,namespace:NamespaceId,budget:&mut Budget<'_>)->Result<Maintenance>{
    if snapshot_operation(action){
        return external::maintain(writer,baseline,root,action,namespace,budget);
    }
    require_mutable_native_view(&root["payload"]["data"]["taxonomy"])?;
    if action["canonicalNamespace"]=="SE"{return canonical_series::maintain(writer,root,&legacy_action(action)?,namespace,budget);}
    let cancel=budget.cancellation();
    let mut store=Store{writer,budget:RefCell::new(budget)};
    let taxonomy=&root["payload"]["data"]["taxonomy"];if !taxonomy.is_object(){return Err("E_TYPE: actual K07 taxonomy profile".into());}
    let mut catalog=Catalog::load(&store,&taxonomy["canonicalIndex"])?;let mut records=BTreeMap::new();let mut evidence=BTreeSet::new();let mut retained=0;
    let operation=operative::field(action,"operation")?;let provenance=canonical_series::owner_provenance(action)?;
    let result=match operation{
        "enroll"=>{
            let def:Definition=serde_json::from_value(action["definition"].clone())?;def.validate()?;
            if action["canonicalNamespace"]!=def.code||catalog.namespaces.contains_key(&def.code)||catalog.namespaces.len()>=MAX_NAMESPACE{
                return Err("E_CONFLICT: canonical namespace already exists or definition mismatch".into());
            }
            if def.kind=="character"&&taxonomy["candidateObjects"]["count"].as_u64().unwrap_or(0)>0&&root["payload"]["data"]["constructionIdentityMap"].as_object().is_none(){
                return Err("E_INCOMPLETE: existing Character candidates require their retained native identity map before canonical enrollment".into());
            }
            let source_revision=operative::field(action,"sourceRevision")?;
            if source_revision.is_empty()||action["expectedCount"].as_u64().is_none()||action["highWater"].as_u64().is_none()||
                action["ownerAdmitsCompleteNamespace"]!=true{return Err("E_AUTHORITY: authoritative complete namespace/count/high-water admission".into());}
            let baseline=if def.kind=="character"{map_ref(&store,MerkleMap{root:baseline.get("objects").copied()})?}else{Value::Null};
            let source=json!({"admission":"owner-authorized-canonical-source","sourceRevision":source_revision,"expectedCount":action["expectedCount"],
                "baselineObjects":baseline,
                "declaredHighWater":action["highWater"],"nextOrdinal":0,"pages":[],"provenance":provenance});
            catalog.namespaces.insert(def.code.clone(),Namespace{definition:def.clone(),state:"importing".into(),count:0,source});
            let hash=raw_put(&mut store,&action["highWater"])?;catalog.counters=catalog.counters.insert(&mut store,&key(&def.code,""),hash)?;
            if let Some(branches)=action["branchHighWater"].as_object(){
                for(parent,high)in branches{def.parse(parent)?;if high.as_u64().is_none(){return Err("E_TYPE: canonical branch high-water".into());}
                    let hash=raw_put(&mut store,high)?;catalog.counters=catalog.counters.insert(&mut store,&key(&def.code,parent),hash)?;
                }
            }
            json!({"state":"enrollment-started","canonicalNamespace":def.code,"allocationEnabled":false,"nextOrdinal":0})
        },
        "importPage"=>{
            let code=operative::field(action,"canonicalNamespace")?;let n=catalog.namespace(code,false)?.clone();
            if n.state!="importing"||action["sourceRevision"]!=n.source["sourceRevision"]{return Err("E_STALE: canonical enrollment source changed".into());}
            let ordinal=action["ordinal"].as_u64().ok_or("E_TYPE: canonical source page ordinal")?;
            let expected=operative::field(action,"sha256")?;if Digest::from_str(expected).is_err(){return Err("E_TYPE: source page checksum".into());}
            let next=n.source["nextOrdinal"].as_u64().ok_or("E_INTEGRITY: canonical source ordinal")?;
            let pages=n.source["pages"].as_array().ok_or("E_INTEGRITY: canonical source pages")?;
            if ordinal<next{
                if pages.iter().any(|p|p["ordinal"]==ordinal&&p["sha256"]==expected){return Ok(Maintenance::Unchanged(json!({"state":"page-already-imported","nextOrdinal":next,"published":false})));}
                return Err("E_CONFLICT: canonical source page replay differs".into());
            }
            if ordinal!=next{return Err("E_CONFLICT: canonical source page is not the next committed ordinal".into());}
            let mut input=std::fs::File::open(operative::field(action,"sourcePath")?)?;let size=input.metadata()?.len();
            if size==0||size>MAX_SOURCE_PAGE||size.checked_mul(12).is_none_or(|s|s>store.budget.borrow().limits.memory_bytes/3){return Err("E_RESOURCE_EXHAUSTED: bounded canonical source page".into());}
            store.budget.borrow_mut().charge(size.div_ceil(32)+1,size)?;
            let mut bytes=Vec::new();input.by_ref().take(size+1).read_to_end(&mut bytes)?;
            if bytes.len()as u64!=size||format!("{:x}",Sha256::digest(&bytes))!=expected{return Err("E_INTEGRITY: canonical source page changed".into());}
            let rows:Vec<Value>=serde_json::from_slice(&bytes)?;
            if rows.is_empty()||rows.len()>MAX_PAGE{return Err("E_LIMIT: canonical import page count".into());}
            let next_ordinal=ordinal.checked_add(rows.len()as u64).filter(|v|Some(*v)<=n.source["expectedCount"].as_u64()).ok_or("E_CONFLICT: canonical source exceeds admitted population")?;
            let source_hash=store.put(ChunkKind::NATIVE,&bytes)?;evidence.insert(source_hash);
            for(row_index,row)in rows.into_iter().enumerate(){
                if !row.is_object(){return Err("E_TYPE: canonical source page entity".into());}
                let mut payload=row.clone();payload["sourceRecord"]=row;payload["provenance"]=json!({"sourceRevision":action["sourceRevision"],"sha256":expected,"ordinal":ordinal+row_index as u64});
                let id=operative::field(&payload,"canonicalId")?.to_owned();let prior=prior_native(&store,baseline,root,&n.definition,&id)?;
                if let Some((_,old))=&prior{
                    // Existing approved native state wins over conflicting
                    // source projections. The exact newly supplied source is
                    // retained for a later explicit evidence reconciliation.
                    let mut merged=old["payload"].clone();
                    for(key,value)in payload.as_object().ok_or("E_TYPE")?{if merged.get(key).is_none(){merged[key]=value.clone();}}
                    merged["sourceRecord"]=payload["sourceRecord"].clone();merged["sourceProvenance"]=payload["provenance"].clone();
                    merged["canonicalId"]=json!(id);payload=merged;
                }
                let row=record(namespace,&n.definition,payload,prior.as_ref().and_then(|(_,row)|row["id"].as_str()))?;let reference=ref_of(&row)?;
                if n.definition.parse(&reference.canonical_id)?[0]>n.source["declaredHighWater"].as_u64().ok_or("E_INTEGRITY: source high-water")?{
                    return Err("E_CONFLICT: imported canonical ID exceeds the admitted source high-water".into());
                }
                if catalog.entry(&store,&reference)?.is_some(){return Err("E_IDENTITY: duplicate canonical source ID".into());}
                if let Some((hash,_))=prior{catalog.archive(&mut store,&reference,hash)?;}
                catalog.put(&mut store,&row,None)?;retain(&mut records,row,&mut retained,&store.budget)?;
            }
            let current=catalog.namespaces.get_mut(code).ok_or("E_INTEGRITY: canonical namespace disappeared")?;
            current.source["nextOrdinal"]=json!(next_ordinal);
            current.source["pages"].as_array_mut().ok_or("E_INTEGRITY: canonical source pages")?.push(json!({"ordinal":ordinal,"end":next_ordinal,"sha256":expected,
                "bytes":{"chunk":source_hash.to_string(),"kind":ChunkKind::NATIVE.0,"bytes":size}}));
            json!({"state":"source-page-imported","canonicalNamespace":code,"nextOrdinal":next_ordinal,"allocationEnabled":false})
        },
        "seal"=>{
            let code=operative::field(action,"canonicalNamespace")?;
            let revisions=if let Some(values)=action["sourceRevisions"].as_object(){values.clone()}
                else{serde_json::Map::from_iter([(code.to_owned(),action["sourceRevision"].clone())])};
            if revisions.is_empty()||revisions.len()>MAX_NAMESPACE||!revisions.contains_key(code)||action["ownerAdmitsCompleteNamespace"]!=true{
                return Err("E_AUTHORITY: complete canonical source admission group".into());
            }
            let group=operative::digest("canonical-namespace-admission",&json!(revisions))?;
            let ids_root=json!(catalog.ids.root.map(|hash|hash.to_string()));
            let mut remaining=action["pageSize"].as_u64().unwrap_or(128);
            if remaining==0||remaining>MAX_PAGE as u64{return Err("E_LIMIT: bounded canonical admission page".into());}
            // Mutually referring namespaces may be admitted in one atomic
            // group. Their provisional active state exists only in this local
            // candidate and is never published before every page is checked.
            for(code,revision)in &revisions{
                let n=catalog.namespace(code,false)?;
                if n.state!="importing"||n.source["nextOrdinal"]!=n.source["expectedCount"]||n.source["expectedCount"]!=n.count||
                    *revision!=n.source["sourceRevision"]{
                    return Err("E_INCOMPLETE: canonical namespace has not received its complete authorized source".into());
                }
            }
            for code in revisions.keys(){catalog.namespaces.get_mut(code).ok_or("E_INTERNAL")?.state="active".into();}
            let mut complete=true;let mut progress=Vec::new();
            for code in revisions.keys(){
                let n=catalog.namespace(code,true)?.clone();
                let previous=&n.source["verification"];
                let retained=previous["idsRoot"]==ids_root&&previous["group"]==group;
                let mut verified=if retained{previous["verified"].as_u64().ok_or("E_INTEGRITY: canonical verification ordinal")?}else{0};
                let mut done=retained&&previous["complete"]==true;
                let mut after=if retained{previous["after"].clone()}else{Value::Null};
                let mut baseline_done=n.source["baselineObjects"].is_null()||(retained&&previous["baselineComplete"]==true);
                let mut baseline_after=if retained{previous["baselineAfter"].clone()}else{Value::Null};
                if !done&&remaining>0{
                    let start=key(code,"");let mut end=start.clone();*end.last_mut().ok_or("E_INTERNAL")?=1;
                    let cursor=after.as_str().map(|id|RangeCursor{root:catalog.ids.root,after:key(code,id),end_exclusive:Some(end.clone())});
                    let maximum=usize::try_from(store.budget.borrow().limits.work.saturating_sub(store.budget.borrow().work))?;
                    let cancel=store.budget.borrow().cancellation();let page=catalog.ids.range(&store,&start,Some(&end),cursor.as_ref(),usize::try_from(remaining)?,maximum,cancel)?;
                    for(bytes,hash)in &page.entries{
                        let(actual_code,id)=namespace_key(bytes)?;if actual_code!=code{return Err("E_INTEGRITY: canonical admission range".into());}
                        let chunk=store.get(*hash)?;let row=crate::native_session::decode_projection(&chunk.bytes,store.budget.borrow().limits.memory_bytes/2)?;
                        validate_record(&n.definition,&row,namespace)?;if row["payload"]["canonicalId"]!=id{return Err("E_INTEGRITY: canonical admission identity".into());}
                        catalog.validate_links(&store,taxonomy,&row,false,&store.budget)?;verified=verified.checked_add(1).ok_or("E_LIMIT: canonical verification count")?;
                    }
                    remaining=remaining.checked_sub(page.entries.len()as u64).ok_or("E_LIMIT: canonical verification page")?;
                    done=page.next.is_none();after=page.next.map(|cursor|namespace_key(&cursor.after).map(|(_,id)|json!(id))).transpose()?.unwrap_or(Value::Null);
                }
                if done&&!baseline_done&&remaining>0{
                    // A purported complete new source cannot drop a retained
                    // CH identity or replace its established native object.
                    // This independent baseline walk checkpoints separately
                    // and never loads the entire population into memory.
                    let baseline=read_map(&store,&n.source["baselineObjects"])?;
                    let cursor=if baseline_after.is_null(){None}else{
                        let after:Vec<u8>=serde_json::from_value(baseline_after.clone())?;
                        if after.len()!=32{return Err("E_INTEGRITY: canonical baseline cursor".into());}
                        Some(RangeCursor{root:baseline.root,after,end_exclusive:None})
                    };
                    let maximum=usize::try_from(store.budget.borrow().limits.work.saturating_sub(store.budget.borrow().work))?;
                    let page=baseline.range(&store,&[],None,cursor.as_ref(),usize::try_from(remaining)?,maximum,cancel)?;
                    for(_,hash)in &page.entries{
                        let chunk=store.get(*hash)?;let old=crate::native_session::decode_projection(&chunk.bytes,store.budget.borrow().limits.memory_bytes/2)?;
                        if old["type"]=="taxonomy:candidate"{
                            let id=operative::field(&old["payload"],"identity")?;n.definition.parse(id)?;
                            let(_,current)=catalog.entry(&store,&Reference{canonical_namespace:code.clone(),canonical_id:id.into()})?.ok_or("E_INCOMPLETE: complete canonical source omitted a retained Character identity")?;
                            if current["id"]!=old["id"]{return Err("E_IDENTITY: canonical source changes an existing Character object".into());}
                        }
                    }
                    remaining=remaining.checked_sub(page.entries.len()as u64).ok_or("E_LIMIT: canonical baseline page")?;
                    baseline_done=page.next.is_none();baseline_after=page.next.map(|cursor|json!(cursor.after)).unwrap_or(Value::Null);
                }
                if verified>n.count||(done&&verified!=n.count)||catalog.high(&store,code,"")?<n.source["declaredHighWater"].as_u64().ok_or("E_INTEGRITY: canonical allocation history")?{
                    return Err("E_INTEGRITY: canonical namespace source/index reconciliation".into());
                }
                catalog.namespaces.get_mut(code).ok_or("E_INTERNAL")?.source["verification"]=json!({"idsRoot":ids_root,"group":group,"verified":verified,"complete":done,"after":after,
                    "baselineComplete":baseline_done,"baselineAfter":baseline_after});
                progress.push(json!({"canonicalNamespace":code,"verified":verified,"count":n.count,"complete":done&&baseline_done}));complete&=done&&baseline_done;
            }
            if !complete{for code in revisions.keys(){catalog.namespaces.get_mut(code).ok_or("E_INTERNAL")?.state="importing".into();}}
            json!({"state":if complete{"namespace-admitted"}else{"namespace-verification-pending"},"canonicalNamespace":code,
                "progress":progress,"admissionGroup":group,"allocationEnabled":complete,"complete":complete})
        },
        "add"=>{
            let code=operative::field(action,"canonicalNamespace")?;let n=catalog.namespace(code,true)?.clone();
            let mut payload=action["entry"].clone();if !payload.is_object(){return Err("E_TYPE: canonical new entry".into());}
            payload["canonicalId"]=json!(n.definition.next(None,1)?);let proposed=record(namespace,&n.definition,payload.clone(),action["object"].as_str())?;
            let mut existing=BTreeSet::new();
            for alias in aliases(&proposed["payload"])?{existing.extend(catalog.resolve(&store,code,&alias.text,&alias.locale,&alias.scope,cancel)?);}
            if !existing.is_empty()&&action["allowAmbiguousAliases"]!=true{
                let candidates=existing.into_iter().map(|id|{let(hash,row)=catalog.entry(&store,&Reference{canonical_namespace:code.into(),canonical_id:id})?.ok_or("E_INTEGRITY: canonical alias target")?;Ok(public_entry(hash,&row,&n.definition))}).collect::<Result<Vec<_>>>()?;
                return Ok(Maintenance::Unchanged(json!({"state":if candidates.len()==1{"existing"}else{"clarification-required"},"candidates":candidates,"published":false})));
            }
            let parent=action["parentId"].as_str();
            if let Some(parent)=parent{let(_,p)=catalog.entry(&store,&Reference{canonical_namespace:code.into(),canonical_id:parent.into()})?.ok_or("E_RELATION: canonical parent absent")?;
                if !active(&p){return Err("E_RELATION: canonical parent retired".into());}}
            let current_high=catalog.high(&store,code,parent.unwrap_or(""))?;
            if action.get("expectedHighWater").is_some_and(|v|v.as_u64()!=Some(current_high)){return Err("E_CONFLICT: canonical allocator advanced since resolution".into());}
            let high=current_high.checked_add(1).ok_or("E_LIMIT: canonical ordinal")?;
            payload["canonicalId"]=json!(n.definition.next(parent,high)?);payload["provenance"]=provenance;payload["evidence"]=action["evidence"].clone();
            if action.get("allocatedId").is_some_and(|v|*v!=payload["canonicalId"]){return Err("E_CONFLICT: resolved canonical allocation changed".into());}
            let row=record(namespace,&n.definition,payload,action["object"].as_str())?;
            if catalog.entry(&store,&ref_of(&row)?)?.is_some(){return Err("E_IDENTITY: monotonic canonical allocation collision".into());}
            catalog.validate_links(&store,taxonomy,&row,false,&store.budget)?;let hash=catalog.put(&mut store,&row,None)?;
            let result=receipt(hash,&row,"added");retain(&mut records,row,&mut retained,&store.budget)?;result
        },
        "update"|"associateIndependent"|"retire"|"restore"=>{
            let reference=action_reference(action)?;let def=catalog.namespace(&reference.canonical_namespace,true)?.definition.clone();
            let(hash,old)=catalog.entry(&store,&reference)?.ok_or("E_UNAVAILABLE: canonical entity")?;
            if action["expectedEntryDigest"]!=hash.to_string(){return Err("E_CONFLICT: canonical entry changed".into());}
            let mut next=old.clone();
            if operation=="associateIndependent"{
                if def.kind!="character"||action["changes"]["associationStatus"]!="associated"||action["changes"]["character"]["localIdentity"].as_str().is_none(){return Err("E_SCOPE: independent Character association only".into());}
                for key in ["character","associationStatus"]{next["payload"][key]=action["changes"][key].clone();}
                if old["payload"]["status"]=="owner-source-correction-unresolved"{
                    next["payload"]["status"]=json!("source-reassociated");
                }
                let (independent,_)=character_attributes::prior(&old["payload"])?;
                let (projection,sources)=character_attributes::projection(independent,action["changes"]["attributes"].clone())?;
                next["payload"]["attributes"]=projection;next["payload"]["attributeSources"]=sources;
            }else if operation=="update"{
                let changes=action["changes"].as_object().filter(|c|!c.is_empty()).ok_or("E_TYPE: canonical changes")?;
                for(k,v)in changes{
                    if !matches!(k.as_str(),"canonicalName"|"locale"|"scope"|"aliases"|"attributes"|"relationships"|"evidence"){
                        return Err("E_PERMISSION: canonical identity, source and allocation fields are immutable".into());
                    }next["payload"][k]=v.clone();
                }
                if let Some(edges)=action.get("recognitionBroaderChange"){
                    if def.kind!="tag"||changes.keys().any(|key|key!="evidence"){
                        return Err("E_SCOPE: exact owner broader-term refinement".into());
                    }
                    let evidence=action["evidence"].as_array().ok_or("E_EVIDENCE: broader-term owner evidence")?;
                    if !edges.as_array().is_some_and(|rows|rows.iter().all(|edge|edge["evidence"].as_array().is_some_and(|w|!w.is_empty()&&w.iter().all(|v|evidence.contains(v))))){
                        return Err("E_EVIDENCE: each current broader link needs its exact owner correction evidence".into());
                    }
                    let memory=store.budget.borrow().limits.memory_bytes/8;
                    recognition_hierarchy::validate_replacement(taxonomy,&reference.canonical_id,edges,memory,|work|store.budget.borrow_mut().charge(work,0))?;
                    // Rebinding the definition changes only the current
                    // term's explicit links. The previous signed entry
                    // remains available through ordinary history.
                    next["payload"]["recognitionBroader"]=edges.clone();next["payload"]["recognitionBroaderAuthority"]=json!("owner-refinement");
                }
                if action.get("independentCharacterConflict").is_some(){
                    if def.kind!="character"||changes.keys().any(|key|key!="evidence")||
                        old["payload"]["associationStatus"]!="associated"||!old["payload"]["character"].is_object(){
                        return Err("E_SCOPE: exact retained Character conflict only".into());
                    }
                    let (projection,sources)=character_attributes::conflict_projection(&old["payload"])?;
                    next["payload"]["attributes"]=projection;next["payload"]["attributeSources"]=sources;
                    next["payload"]["character"]=Value::Null;
                    next["payload"]["associationStatus"]=json!("conflicted");
                    next["payload"]["status"]=json!("owner-source-correction-unresolved");
                }
                if let Some(change)=action.get("independentAttributeChange"){
                    if def.kind!="character"||changes.keys().any(|key|key!="evidence"){
                        return Err("E_SCOPE: independent attribute correction requires exact Character and family".into());
                    }
                    let family=operative::field(change,"family")?;
                    let(mut independent,derived)=character_attributes::prior(&old["payload"])?;
                    let fields=independent.as_object_mut().ok_or("E_TYPE: independent Character facts")?;
                    if change["value"].is_null(){fields.remove(family);}else{fields.insert(family.into(),change["value"].clone());}
                    let(projection,sources)=character_attributes::projection(independent,derived)?;
                    next["payload"]["attributes"]=projection;next["payload"]["attributeSources"]=sources;
                }
                // Rename retains the old exact name as a true alias unless it
                // is already represented. No historical lookup is discarded.
                if next["payload"]["canonicalName"]!=old["payload"]["canonicalName"]{
                    let alias=json!({"text":old["payload"]["canonicalName"],"locale":old["payload"]["locale"],"scope":old["payload"]["scope"]});
                    let aliases=next["payload"]["aliases"].as_array_mut().ok_or("E_TYPE: canonical rename aliases")?;if !aliases.contains(&alias){aliases.push(alias);}
                }
            }else if operation=="retire"{
                if catalog.referenced(&store,taxonomy,&reference,&store.budget)?{return Err("E_RELATION: canonical entity still has active references".into());}
                if def.kind=="tag"&&!catalog.namespaces.get("CH").is_some_and(|namespace|namespace.state=="active")&&legacy_candidate_reference(&store,baseline,&def.code,&reference.canonical_id)?{
                    return Err("E_RELATION: legacy Character candidate still references the canonical tag".into());
                }
                next["payload"]["lifecycle"]=json!("retired");
            }else{
                let restore=Digest::from_str(operative::field(action,"restoreEntryDigest")?)?;let mut ancestor=old.clone();let mut seen=BTreeSet::new();let mut found=false;
                if let Some(mut historical)=catalog.historical(&store,&reference,restore,&store.budget)?{
                    if historical["payload"]["canonicalNamespace"].is_null()&&historical["id"]==old["id"]&&historical["type"]==old["type"]{
                        for field in ["canonicalNamespace","canonicalId","kind","canonicalName","aliases","locale","scope","relationships","lifecycle"]{
                            historical["payload"][field]=old["payload"][field].clone();
                        }
                        for field in ["attributes","evidence"]{if historical["payload"][field].is_null(){historical["payload"][field]=if field=="attributes"{json!({})}else{json!([])};}}
                        if def.kind=="character"&&historical["payload"]["associationStatus"].is_null(){historical["payload"]["associationStatus"]=json!(if historical["payload"]["character"].is_null(){"unassociated"}else{"associated"});}
                    }
                    if ref_of(&historical)?!=reference||historical["id"]!=old["id"]{return Err("E_IDENTITY: retained canonical correction changed identity".into());}
                    next=historical;found=true;
                }
                loop{
                    if found{break;}
                    store.budget.borrow_mut().charge(1,0)?;
                    let pointer=&ancestor["payload"]["maintenance"]["previousEntry"];if pointer.is_null(){break;}
                    let pointer=ChunkRef::from_value(&native_value(pointer)?)?;
                    if pointer.kind!=ChunkKind::OBJECT||!seen.insert(pointer.digest)||seen.len()as u64*64>store.budget.borrow().limits.memory_bytes/8{return Err("E_INTEGRITY: canonical history traversal".into());}
                    let chunk=store.get(pointer.digest)?;pointer.verify(&chunk)?;ancestor=projection(&cbor::decode(&chunk.bytes,Default::default())?)?;
                    if ref_of(&ancestor)?!=reference||ancestor["id"]!=old["id"]{return Err("E_IDENTITY: canonical history changes identity".into());}
                    if pointer.digest==restore{next=ancestor;found=true;break;}
                }
                if !found{return Err("E_UNAVAILABLE: retained canonical revision not found".into());}
            }
            validate_record(&def,&next,namespace)?;
            let retained_aliases=aliases(&old["payload"])?;
            for alias in aliases(&next["payload"])?{
                let mut owners=catalog.resolve(&store,&def.code,&alias.text,&alias.locale,&alias.scope,cancel)?;owners.remove(&reference.canonical_id);
                if !owners.is_empty()&&action["allowAmbiguousAliases"]!=true&&!retained_aliases.contains(&alias){return Err("E_CONFLICT: canonical alias belongs to another identity".into());}
            }
            catalog.validate_links(&store,taxonomy,&next,false,&store.budget)?;
            let previous=ChunkRef::from_chunk(&store.get(hash)?);
            next["payload"]["maintenance"]=json!({"previousEntry":{"chunk":hash.to_string(),"kind":previous.kind.0,"bytes":previous.raw_bytes},
                "operation":operation,"provenance":provenance,"restoredEntryDigest":action["restoreEntryDigest"]});
            refresh_record(&mut next)?;
            let next_hash=catalog.put(&mut store,&next,Some(&old))?;let mut result=receipt(next_hash,&next,operation);result["previousEntryDigest"]=json!(hash.to_string());
            retain(&mut records,next,&mut retained,&store.budget)?;result
        },
        _=>return Err("E_UNSUPPORTED: canonical namespace maintenance operation".into()),
    };
    let mut next_root=root.clone();
    for namespace in catalog.namespaces.values().filter(|namespace|namespace.definition.kind=="tag"){
        let definition=&namespace.definition;let taxonomy=&mut next_root["payload"]["data"]["taxonomy"];
        if named(&taxonomy["families"],&definition.code).is_none(){
            let family=&definition.authority_contract["recognitionFamily"];
            if family["canonicalID"]!=definition.code||!matches!(family["scope"].as_str(),Some("subject"|"image")){
                return Err("E_INCOMPLETE: authoritative tag namespace lacks its actual recognition family".into());
            }
            taxonomy["families"].as_object_mut().ok_or("E_TYPE: native canonical family map")?.insert(definition.code.clone(),family.clone());
        }
    }
    for row in records.values(){
        install_taxonomy_projection(&mut next_root["payload"]["data"]["taxonomy"],&catalog,row,&store.budget)?;
        let label=match row["type"].as_str(){Some("taxonomy:candidate")=>Some(format!("taxonomy/candidate/{}",operative::field(&row["payload"],"canonicalId")?)),
            Some("taxonomy:term")=>Some(format!("taxonomy/term/{}",operative::field(&row["payload"],"canonicalId")?)),_=>None};
        if let Some(label)=label{
            if next_root["payload"]["data"]["constructionIdentityMap"].is_null(){next_root["payload"]["data"]["constructionIdentityMap"]=json!({});}
            let map=next_root["payload"]["data"]["constructionIdentityMap"].as_object_mut().ok_or("E_TYPE: retained construction identity map")?;
            if map.get(&label).is_some_and(|id|*id!=row["id"]){return Err("E_IDENTITY: canonical bridge changes an established native identity".into());}
            map.insert(label,row["id"].clone());
        }
    }
    let native_taxonomy=&mut next_root["payload"]["data"]["taxonomy"];
    if let Some(characters)=catalog.namespaces.get("CH"){
        native_taxonomy["candidateObjects"]["count"]=json!(characters.count);
        native_taxonomy["candidateObjects"]["canonicalNamespace"]=json!("CH");
    }
    native_taxonomy["subjectOrder"]=json!(crate::knowledge_native::taxonomy_order(native_taxonomy,false)?);
    native_taxonomy["sceneryOrder"]=json!(crate::knowledge_native::taxonomy_order(native_taxonomy,true)?);
    native_taxonomy["canonicalIndex"]=catalog.value(&store)?;
    Ok(Maintenance::Changed{root:next_root,records,evidence,receipt:result,publication:None})
}

fn legacy_action(action:&Value)->Result<Value>{
    let mut legacy=action.clone();
    if let Some(id)=action["canonicalId"].as_str(){legacy["series_code"]=json!(id);}
    if action["operation"]=="add"{
        legacy["canonical_name"]=action["entry"]["canonicalName"].clone();legacy["aliases"]=action["entry"]["aliases"].clone();
        if let Some(franchise)=action["parentId"].as_str(){legacy["franchise"]=json!(franchise);}
    }else if action["operation"]=="update"{
        let changes=action["changes"].as_object().ok_or("E_TYPE: canonical series changes")?;let mut translated=serde_json::Map::new();
        for(k,v)in changes{translated.insert(if k=="canonicalName"{"canonical_name".into()}else{k.clone()},v.clone());}legacy["changes"]=Value::Object(translated);
    }Ok(legacy)
}

pub(crate) fn ensure_unreferenced(store:&impl ChunkRead,taxonomy:&Value,code:&str,id:&str,budget:&RefCell<&mut Budget<'_>>)->Result<()>{
    let catalog=Catalog::load(store,&taxonomy["canonicalIndex"])?;
    if catalog.referenced(store,taxonomy,&Reference{canonical_namespace:code.into(),canonical_id:id.into()},budget)?{
        return Err("E_RELATION: canonical identity has active entity references".into());
    }Ok(())
}
fn object_schema(properties:Value,required:&[&str])->Value{json!({"type":"object","properties":properties,"required":required,"additionalProperties":false})}
fn text_schema(maximum:usize)->Value{json!({"type":"string","minLength":1,"maxLength":maximum})}
fn selector_schema()->Value{json!({"oneOf":[
    object_schema(json!({"canonicalId":text_schema(1024)}),&["canonicalId"]),
    object_schema(json!({"name":text_schema(2048),"locale":text_schema(64),"scope":{"type":"string","maxLength":256}}),&["name"])]})}

/// The owned decoder receives the real namespace catalog and authority-side
/// attribute schemas. It does not receive a hard-coded list of series/CH/tag
/// IDs, and cannot use a schema field to bypass actual index resolution.
fn conversation_schema(reader:&Reader,q:&Value,lease:&operative::leases::Lease,now:u64,budget:&mut Budget<'_>)->Result<Value>{
    let namespaces=query(reader,&json!({"revision":q["revision"],"mode":"namespaces"}),lease,now,budget)?;
    let rows=namespaces["entries"].as_array().ok_or("E_TYPE: canonical namespace query")?;let mut alternatives=Vec::new();
    for row in rows{
        if row["state"]!="active"{continue;}
        let code=operative::field(row,"canonicalNamespace")?;
        let mut fields=json!({"canonicalName":text_schema(2048),"aliases":{"type":"array","items":text_schema(2048)}});
        if code!="SE"||row["definition"].get("relationships").is_some(){
            let def:Definition=serde_json::from_value(row["definition"].clone())?;
            if code=="SE"{def.validate_series()?;}else{def.validate()?;fields["locale"]=text_schema(64);fields["scope"]=json!({"type":"string","maxLength":256});}
            if let Some(schema)=def.authority_contract.get("attributesSchema").filter(|schema|schema.is_object()){fields["attributes"]=schema.clone();}
            let mut relation_schemas=Vec::new();
            for(role,rule)in &def.relationships{
                let targets=rows.iter().filter(|target|target["state"]=="active"&&rule.target_kinds.contains(target["definition"]["kind"].as_str().unwrap_or("")))
                    .map(|target|target["canonicalNamespace"].clone()).collect::<Vec<_>>();
                if targets.is_empty(){continue;}
                relation_schemas.push(object_schema(json!({"role":{"const":role},"target":object_schema(json!({
                    "canonicalNamespace":{"enum":targets},"selector":selector_schema()}),&["canonicalNamespace","selector"])}),&["role","target"]));
            }
            if !relation_schemas.is_empty(){fields["relationships"]=json!({"type":"array","maxItems":MAX_LINKS,"items":{"oneOf":relation_schemas}});}
        }
        let entry=object_schema(fields.clone(),&["canonicalName"]);let changes=object_schema(fields,&[]);
        let add=object_schema(json!({"operation":{"const":"add"},"canonicalNamespace":{"const":code},"entry":entry,"parent":selector_schema()}),&["operation","canonicalNamespace","entry"]);
        let update=object_schema(json!({"operation":{"const":"update"},"canonicalNamespace":{"const":code},"selector":selector_schema(),"changes":changes}),&["operation","canonicalNamespace","selector","changes"]);
        let retire=object_schema(json!({"operation":{"const":"retire"},"canonicalNamespace":{"const":code},"selector":selector_schema()}),&["operation","canonicalNamespace","selector"]);
        let resolve=object_schema(json!({"operation":{"const":"resolve"},"canonicalNamespace":{"const":code},"selector":selector_schema()}),&["operation","canonicalNamespace","selector"]);
        for action in [add,update,retire,resolve]{alternatives.push(object_schema(json!({"kind":{"const":"canonical"},"action":action}),&["kind","action"]));}
    }
    let result=json!({"schemas":alternatives,"namespaces":rows,"revision":q["revision"],"complete":true});budget.output(&result)?;Ok(result)
}

fn selected(reader:&Reader,revision:&Value,code:&str,selector:&Value,lease:&operative::leases::Lease,now:u64,budget:&mut Budget<'_>)->Result<Vec<Value>>{
    let request=if let Some(id)=selector["canonicalId"].as_str(){json!({"revision":revision,"canonicalNamespace":code,"mode":"get","canonicalId":id})}
        else{json!({"revision":revision,"canonicalNamespace":code,"mode":"resolve","name":operative::field(selector,"name")?,
            "locale":selector["locale"].as_str().unwrap_or("und"),"scope":selector["scope"].as_str().unwrap_or("")})};
    let result=query(reader,&request,lease,now,budget)?;let entries=result["entries"].as_array().ok_or("E_TYPE: canonical selector query")?;
    if entries.is_empty(){return Err("E_UNRESOLVED: no canonical entity matches the requested name or ID".into());}
    Ok(entries.clone())
}
fn extend_variants(variants:Vec<Value>,options:&[Value],pointer:&str,budget:&mut Budget<'_>)->Result<Vec<Value>>{
    if variants.len().checked_mul(options.len()).is_none_or(|n|n>1024){return Err("E_INCOMPLETE: canonical ambiguity exceeds the resolved-alternative budget".into());}
    let mut result=Vec::new();let mut memory=0u64;
    for variant in variants{for option in options{
        budget.branch()?;let mut next=variant.clone();
        *next.pointer_mut(pointer).ok_or("E_TYPE: canonical selector destination")?=option.clone();
        memory=memory.checked_add(crate::native_program::value_bytes(&next,budget.limits.memory_bytes,0)?).filter(|n|*n<budget.limits.memory_bytes/3).ok_or("E_RESOURCE_EXHAUSTED: canonical ambiguity state")?;
        result.push(next);
    }}Ok(result)
}

fn query_interpretation(namespace:&str,revision:&Value,code:&str,entry:&Value)->Result<Value>{
    Ok(json!({"kind":"query","namespace":namespace,
        "query":{"operation":"canonicalCatalog","mode":"get","revision":revision,"canonicalNamespace":code,"canonicalId":entry["canonicalId"]},
        "referents":[operative::field(entry,"object")?]}))
}
fn requested_matches(entry:&Value,requested:&Value,parent:Option<&str>,code:&str)->Result<bool>{
    if entry["lifecycle"]=="retired"{return Ok(false);}
    if let Some(parent)=parent{
        let matches=if code=="SE"{entry["franchise"].as_str()==Some(parent)}else{
            operative::field(entry,"canonicalId")?.rsplit_once('-').is_some_and(|(p,_)|p==parent)};
        if !matches{return Ok(false);}
    }
    for(field,value)in requested.as_object().ok_or("E_TYPE: requested canonical entity")?{
        let matches=match field.as_str(){
            "canonicalName"=>normalize(value.as_str().ok_or("E_TYPE: canonical name")?)?==normalize(operative::field(entry,"canonicalName")?)?,
            "aliases"=>value.as_array().ok_or("E_TYPE: canonical aliases")?.iter().all(|alias|entry["aliases"].as_array().is_some_and(|a|a.contains(alias))),
            "attributes"=>value.as_object().ok_or("E_TYPE: canonical attributes")?.iter().all(|(k,v)|entry["attributes"][k]==*v),
            "relationships"=>value.as_array().ok_or("E_TYPE: canonical relationships")?.iter().all(|link|entry["relationships"].as_array().is_some_and(|links|links.contains(link))),
            _=>entry[field]==*value,
        };
        if !matches{return Ok(false);}
    }Ok(true)
}
fn enrichment_changes(entry:&Value,requested:&Value)->Result<Value>{
    let mut changes=requested.clone();
    for field in ["aliases","relationships"]{
        if let Some(values)=requested[field].as_array(){
            let mut merged=entry[field].as_array().cloned().unwrap_or_default();
            for value in values{if !merged.contains(value){merged.push(value.clone());}}
            changes[field]=json!(merged);
        }
    }
    if let Some(values)=requested["attributes"].as_object(){
        let mut merged=entry["attributes"].as_object().cloned().unwrap_or_default();
        for(k,v)in values{merged.insert(k.clone(),v.clone());}changes["attributes"]=Value::Object(merged);
    }
    Ok(changes)
}

/// Resolve every name, duplicate and relationship against this exact signed
/// source. Multiple candidates remain multiple interpretations for the normal
/// clarification mechanism. No allocator or canonical record changes here.
fn prepare(reader:&Reader,q:&Value,lease:&operative::leases::Lease,now:u64,budget:&mut Budget<'_>)->Result<Value>{
    let context:&Value=&q["context"];let captured:operative::conversation::Context=serde_json::from_value(context.clone())?;
    let context_id=captured.fingerprint()?;
    if captured.revisions.get(&reader.manifest().manifest.namespace.to_string())!=Some(&reader.revision().to_string())||q["revision"]!=reader.revision().to_string(){
        return Err("E_CONTEXT: canonical request revision vector".into());
    }
    let mut action=q["action"].clone();let code=operative::field(&action,"canonicalNamespace")?.to_owned();let operation=operative::field(&action,"operation")?.to_owned();
    if !matches!(operation.as_str(),"add"|"update"|"retire"|"resolve"){return Err("E_PERMISSION: conversational canonical action".into());}
    if action.as_object().is_none_or(|a|a.keys().any(|k|!matches!(k.as_str(),"operation"|"canonicalNamespace"|"entry"|"changes"|"selector"|"parent"))){
        return Err("E_PERMISSION: conversational input cannot provide publication grants or allocator guards".into());
    }
    action["intent"]=json!(captured.utterance);action["evidence"]=json!([format!("owner-context:{context_id}")]);action["contextId"]=json!(context_id);
    if matches!(operation.as_str(),"add"|"update"){
        let values=&action[if operation=="add"{"entry"}else{"changes"}];
        if values.as_object().is_none_or(|fields|fields.is_empty()||fields.keys().any(|key|!matches!(key.as_str(),"canonicalName"|"aliases"|"locale"|"scope"|"attributes"|"relationships"))){
            return Err("E_PERMISSION: conversational canonical fields are not an allocator or source admission".into());
        }
        if code=="SE"&&values.as_object().is_some_and(|fields|fields.keys().any(|key|!matches!(key.as_str(),"canonicalName"|"aliases"|"relationships"|"attributes"))){
            return Err("E_PERMISSION: existing canonical series field contract".into());
        }
        if code=="SE"&&(values.get("relationships").is_some()||values.get("attributes").is_some()){
            let namespaces=query(reader,&json!({"revision":q["revision"],"mode":"namespaces","name":"SE"}),lease,now,budget)?;
            let series=namespaces["entries"].as_array().and_then(|entries|entries.iter().find(|entry|entry["canonicalNamespace"]=="SE"))
                .ok_or("E_INCOMPLETE: actual canonical SE relationship authority")?;
            validate_series_definition(&series["definition"])?;
            if let Some(attributes)=values.get("attributes"){
                let schema=series["definition"]["authorityContract"].get("attributesSchema").ok_or("E_INCOMPLETE: source SE attribute schema")?;
                if !crate::owned_decode::valid(attributes,schema){return Err("E_TYPE: canonical SE requested attributes".into());}
            }
            if let Some(relationships)=values.get("relationships"){
                for link in relationships.as_array().ok_or("E_TYPE: canonical SE requested relationships")?{
                    let role=operative::field(link,"role")?;
                    if series["definition"]["relationships"].get(role).is_none(){return Err("E_RELATION: undeclared SE relationship role".into());}
                }
            }
        }
    }
    let mut variants=vec![action.clone()];let root=reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: canonical profile")?.object.to_string();
    if operation!="add"{
        let options=selected(reader,&q["revision"],&code,&action["selector"],lease,now,budget)?;
        for variant in &mut variants{variant["resolvedTarget"]=Value::Null;}
        variants=extend_variants(variants,&options,"/resolvedTarget",budget)?;
    }
    if operation=="add"&&!action["parent"].is_null(){
        let options=selected(reader,&q["revision"],&code,&action["parent"],lease,now,budget)?;
        for variant in &mut variants{variant["resolvedParent"]=Value::Null;}
        variants=extend_variants(variants,&options,"/resolvedParent",budget)?;
    }
    let container=if operation=="add"{"entry"}else{"changes"};
    if let Some(relationships)=action[container]["relationships"].as_array(){
        for(index,link)in relationships.iter().enumerate(){
            let target_code=operative::field(&link["target"],"canonicalNamespace")?;
            let options=selected(reader,&q["revision"],target_code,&link["target"]["selector"],lease,now,budget)?;
            let bindings=options.into_iter().map(|row|json!({"canonicalNamespace":target_code,"canonicalId":row["canonicalId"],"object":row["object"]})).collect::<Vec<_>>();
            variants=extend_variants(variants,&bindings,&format!("/{container}/relationships/{index}/target"),budget)?;
        }
    }
    let mut interpretations=Vec::new();
    for mut action in variants{
        let mut referents=BTreeSet::from([root.clone()]);
        if operation=="resolve"{
            interpretations.push(query_interpretation(&reader.manifest().manifest.namespace.to_string(),&q["revision"],&code,&action["resolvedTarget"])?);continue;
        }
        if let Some(relationships)=action[container]["relationships"].as_array_mut(){for link in relationships{
            if let Some(id)=link["target"]["object"].as_str(){referents.insert(id.to_owned());}
            link["target"].as_object_mut().ok_or("E_TYPE: canonical target")?.remove("object");
        }}
        if operation=="add"{
            if !action["resolvedParent"].is_null(){action["parentId"]=action["resolvedParent"]["canonicalId"].clone();referents.insert(operative::field(&action["resolvedParent"],"object")?.into());}
            if action["entry"]["aliases"].is_null(){action["entry"]["aliases"]=json!([]);}
            // Resolve every requested name and alias. An exact existing entity
            // is idempotent. Conflicting evidence produces real choices to
            // retain, enrich, or create a distinct homonym; it never silently
            // discards requested attributes or consumes another canonical ID.
            let mut existing=BTreeMap::<String,Value>::new();
            for alias in aliases(&action["entry"])?{
                let result=query(reader,&json!({"revision":q["revision"],"canonicalNamespace":code,"mode":"resolve","name":alias.text,
                    "locale":alias.locale,"scope":alias.scope}),lease,now,budget)?;
                for entry in result["entries"].as_array().ok_or("E_TYPE: duplicate query")?{existing.insert(operative::field(entry,"canonicalId")?.into(),entry.clone());}
            }
            let matched=existing.values().filter_map(|entry|match requested_matches(entry,&action["entry"],action["parentId"].as_str(),&code){Ok(true)=>Some(Ok(entry)),Ok(false)=>None,Err(e)=>Some(Err(e))}).collect::<Result<Vec<_>>>()?;
            if !matched.is_empty(){for entry in matched{interpretations.push(query_interpretation(&reader.manifest().manifest.namespace.to_string(),&q["revision"],&code,entry)?);}continue;}
            if !existing.is_empty(){
                for entry in existing.values(){
                    interpretations.push(query_interpretation(&reader.manifest().manifest.namespace.to_string(),&q["revision"],&code,entry)?);
                    if entry["lifecycle"]!="retired"&&action["parentId"].as_str().is_none_or(|parent|if code=="SE"{entry["franchise"]==parent}else{entry["canonicalId"].as_str().is_some_and(|id|id.rsplit_once('-').is_some_and(|(p,_)|p==parent))}){
                        let mut refs=referents.clone();refs.insert(operative::field(entry,"object")?.into());
                        interpretations.push(json!({"kind":"canonical","namespace":reader.manifest().manifest.namespace.to_string(),"expected_revision":q["revision"],
                            "action":{"operation":"update","canonicalNamespace":code,"canonicalId":entry["canonicalId"],"expectedEntryDigest":entry["entryDigest"],
                                "changes":enrichment_changes(entry,&action["entry"])?,"intent":captured.utterance,"contextId":context_id,"evidence":action["evidence"],"allowAmbiguousAliases":true},"referents":refs}));
                    }
                }
                // This flag is native-prepared only and can reach publication
                // only through selection of this recorded ambiguous option.
                action["allowAmbiguousAliases"]=json!(true);
            }
            let allocation=query(reader,&json!({"revision":q["revision"],"canonicalNamespace":code,"mode":"allocation","parentId":action["parentId"]}),lease,now,budget)?;
            action["expectedHighWater"]=allocation["highWater"].clone();action["allocatedId"]=allocation["canonicalId"].clone();
            let seed=operative::canonical(&json!({"context":context_id,"action":action}))?;
            let mut hash=Sha256::new();hash.update(b"ASTERION/canonical-semantic-allocation/1\0");hash.update(seed);
            let hash=hash.finalize();let mut local:[u8;16]=hash[..16].try_into()?;local[6]=(local[6]&15)|0x40;local[8]=(local[8]&63)|0x80;
            action["object"]=json!(SemanticId{namespace:reader.manifest().manifest.namespace,local}.to_string());
        }else{
            action["canonicalId"]=action["resolvedTarget"]["canonicalId"].clone();action["expectedEntryDigest"]=action["resolvedTarget"]["entryDigest"].clone();
            referents.insert(operative::field(&action["resolvedTarget"],"object")?.into());
        }
        let fields=action.as_object_mut().ok_or("E_TYPE: canonical action")?;
        for key in ["selector","parent","resolvedTarget","resolvedParent"]{fields.remove(key);}
        interpretations.push(json!({"kind":"canonical","namespace":reader.manifest().manifest.namespace.to_string(),"expected_revision":q["revision"],
            "action":action,"referents":referents}));
    }
    let result=json!({"interpretations":interpretations,"complete":true,"contextId":context_id,"revision":q["revision"]});budget.output(&result)?;Ok(result)
}

// Native research rechecks one selected Series, not the entire CH catalog.
// The caller supplies the taxonomy from this reader's signed profile. Open
// its canonical index once and cross-check each selected leaf against the
// independent signed semantic tree. No alias, latest-version or scan fallback.
pub(crate) fn checked_research_characters(reader:&Reader,taxonomy:&Value,ids:&BTreeSet<String>,
    lease:&operative::leases::Lease,now:u64,b:&mut Budget<'_>)->Result<BTreeMap<String,(String,String)>>{
    let manifest=&reader.manifest().manifest;
    let namespace=manifest.namespace;
    lease.check(&namespace.to_string(),&reader.revision().to_string(),"query",now)?;
    if manifest.profile!=Some(Profile::Knowledge(7))||reader.authority()!=AuthorityState::Authorized||
        ids.is_empty()||ids.len()>4096||ids.iter().any(|id|id.is_empty()||id.len()>128){
        return Err("E_AUTHORITY: exact bounded K07 research selection required".into());
    }
    require_mutable_native_view(taxonomy)?;
    let memory=b.limits.memory_bytes;
    let extent=u64::try_from(ids.len())?.checked_mul(1024).ok_or("E_LIMIT: reviewed Character bindings")?;
    let available=memory.checked_sub(extent).filter(|n|*n>=262144)
        .ok_or("E_RESOURCE_EXHAUSTED: reviewed Character bindings")?;
    for _ in ids{b.branch()?;}
    b.charge(extent.div_ceil(16)+1,0)?;
    let maximum=usize::try_from(b.limits.work.saturating_sub(b.work))?;
    let cancel=b.cancellation();
    let store=reader.checked(|reference|{
        b.charge(reference.raw_bytes.div_ceil(64)+1,reference.raw_bytes)?;
        Ok(available/4)
    },cancel);
    reader.verify_semantic_index("objects",&store,maximum,usize::try_from(available/4)?,cancel)?;
    let objects=MerkleMap{root:manifest.semantic_roots.get("objects").copied()};
    let catalog=Catalog::load(&store,&taxonomy["canonicalIndex"])?;
    let definition=&catalog.namespace("CH",true)?.definition;
    let mut bindings=BTreeMap::new();
    for identity in ids{
        let reference=Reference{canonical_namespace:"CH".into(),canonical_id:identity.clone()};
        let(hash,row)=catalog.entry(&store,&reference)?.ok_or("E_REBASE_REQUIRED: reviewed CH absent at current K07")?;
        validate_record(definition,&row,namespace)?;
        let object=SemanticId::from_str(operative::field(&row,"id")?)?;
        lease.select(&object.to_string(),"")?;
        if !active(&row)||row["type"]!="taxonomy:candidate"||objects.get(&store,&object.key())?!=Some(hash){
            return Err("E_REBASE_REQUIRED: reviewed CH retired or not its signed K07 object".into());
        }
        bindings.insert(identity.clone(),(object.to_string(),hash.to_string()));
    }
    Ok(bindings)
}

fn recognition_term<'a>(taxonomy:&'a Value,id:&str)->Result<&'a str>{
    let term=named(&taxonomy["terms"],id).ok_or("E_RELATION: recognition term is not in this K07 revision")?;
    let family=operative::field(term,"family")?;
    if named(&taxonomy["families"],family).is_none_or(|record|record["scope"]!="subject")||term["lifecycle"]=="retired"{
        return Err("E_SCOPE: Character recognition postings require an active subject taxonomy term".into());
    }
    Ok(family)
}

pub(crate) fn query(reader:&Reader,q:&Value,lease:&operative::leases::Lease,now:u64,budget:&mut Budget<'_>)->Result<Value>{
    if q["mode"]=="conversationSchema"{return conversation_schema(reader,q,lease,now,budget);}
    if q["mode"]=="prepare"{return prepare(reader,q,lease,now,budget);}
    if q["canonicalNamespace"]=="SE"{
        let mut result=canonical_series::query(reader,q,lease,now,budget)?;
        if let Some(entries)=result["entries"].as_array_mut(){for entry in entries{entry["canonicalNamespace"]=json!("SE");entry["kind"]=json!("series");entry["canonicalName"]=entry["canonical_name"].clone();}}
        return Ok(result);
    }
    let manifest=&reader.manifest().manifest;let revision=reader.revision().to_string();let namespace=manifest.namespace;
    lease.check(&namespace.to_string(),&revision,"query",now)?;if q["mode"]!="get"{lease.select("*","")?;}
    if manifest.profile!=Some(Profile::Knowledge(7))||reader.authority()!=AuthorityState::Authorized||q["revision"]!=revision{return Err("E_AUTHORITY: exact authorized K07 canonical revision".into());}
    let root=manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: K07 profile export")?.object;
    let memory=budget.limits.memory_bytes;let maximum=usize::try_from(budget.limits.work.saturating_sub(budget.work))?;let cancel=budget.cancellation();let held=Cell::new(0u64);
    let debit=RefCell::new(budget);
    let store=reader.checked(|reference|{debit.borrow_mut().charge(reference.raw_bytes.div_ceil(64)+1,reference.raw_bytes)?;
        memory.checked_sub(held.get()).map(|n|n/4).filter(|n|*n>=65536).ok_or_else(||"E_RESOURCE_EXHAUSTED: canonical query memory".into())},cancel);
    // For this point/range query, verify each candidate against the signed
    // object tree below. A full population sweep would defeat the index.
    if !matches!(q["mode"].as_str(),Some("questionLookupPage"|"recognition-postings"|"recognition-shortlist"|"character-source"|"roster-source"|"roster-bindings-page"|"roster-postings-page"|"roster-legacy-checks"|"creator-study-page"|"creator-study-families"|"creator-study-term"|"creator-study-resolve"))&&
        !(q["mode"]=="questionLookup"&&q["subjectTermsOnly"]==true){
        reader.verify_semantic_index("objects",&store,maximum,usize::try_from(memory/4)?,cancel)?;
    }
    let objects=MerkleMap{root:manifest.semantic_roots.get("objects").copied()};let hash=objects.get(&store,&root.key())?.ok_or("E_INTEGRITY: canonical K07 profile")?;
    let chunk=store.get(hash)?;if chunk.kind!=ChunkKind::OBJECT{return Err("E_INTEGRITY: canonical K07 root kind".into());}
    let profile=projection(&cbor::decode_bounded(&chunk.bytes,Default::default(),usize::try_from(memory/8)?)?)?;
    if profile["id"]!=root.to_string(){return Err("E_INTEGRITY: canonical profile identity".into());}
    held.set(crate::native_program::value_bytes(&profile,memory,0)?.checked_mul(2).filter(|v|*v<memory/3).ok_or("E_RESOURCE_EXHAUSTED: canonical profile/index retention")?);
    let taxonomy=&profile["payload"]["data"]["taxonomy"];
    if q["mode"]=="transfer-binding"{
        let active=&taxonomy["nativeMigration"];
        let review=&active["installedReview"];
        require_mutable_native_view(taxonomy)?;
        if active["mode"]!="local-k07"||active["legacyWritesEnabled"]!=false||
            review["schema"]!="asterion.k07-verified-transfer/1"||review["readyRevision"]!=active["activationParent"]||
            review["freezeReceipt"]!=active["freezeReceipt"]||reader.recovery().ignored_tail_bytes!=0||
            reader.recovery().retained_logical_revision{
            return Err("E_AUTHORITY: complete active migrated K07 required".into());
        }
        let mut result=json!({"schema":"asterion.k07-transfer-binding/1","namespace":namespace.to_string(),
            "revision":revision,"baseline":active["preMigrationRevision"],"readyRevision":active["activationParent"],
            "issuer":review["issuer"],"reviewDigest":review["reviewDigest"],"freezeReceipt":review["freezeReceipt"],
            "reconciliation":active["lastRecovery"]["reconciliationReceipt"],
            "bytes":reader.commit().committed_end,"ownerWrite":false});
        drop(store);drop(profile);drop(chunk);
        let budget=debit.into_inner();
        result["sha256"]=json!(reader.locked_commit_digest(budget)?.to_string());
        budget.output(&result)?;return Ok(result);
    }
    let catalog=Catalog::load(&store,&taxonomy["canonicalIndex"])?;
    let mode=operative::field(q,"mode")?;let mut entries=Vec::new();let mut next=Value::Null;let mut count:u64;let mut state="available";let mut shortlist_evidence=None;
    if mode=="questionLookupPage"{
        // A human query may have arbitrarily many exact alias postings.
        // Walk the signed name range instead of materializing MAX_LINKS
        // owners. A continuation is only a position, never a read grant;
        // each returned record is independently verified and selected
        // under the caller's current authorized revision and lease.
        let code=operative::field(q,"canonicalNamespace")?;let n=catalog.namespace(code,true)?;
        let name=operative::field(q,"name")?;let normalized=normalize(name)?;
        let limit=q["limit"].as_u64().filter(|n|(1..=MAX_PAGE as u64).contains(n)).ok_or("E_LIMIT: question posting page")?as usize;
        let start=name_prefix(code,name)?;let mut end=start.clone();*end.last_mut().ok_or("E_INTERNAL")?=1;
        let plan=operative::digest("canonical-question-postings/1",&json!({"revision":revision,"family":code,
            "name":name,"normalized":normalized,"root":catalog.names.root.map(|h|h.to_string())}))?;
        let cursor=q.get("cursor").filter(|v|!v.is_null());
        if cursor.is_some_and(|v|v["revision"]!=revision||v["query"]!=plan){return Err("E_STALE: question posting cursor".into());}
        let after=cursor.and_then(|v|v["after"].as_str()).map(|raw|->Result<RangeCursor>{
            let bytes=raw.as_bytes().to_vec();
            if !bytes.starts_with(&start)||bytes.as_slice()>=end.as_slice(){return Err("E_STALE: question posting range".into());}
            Ok(RangeCursor{root:catalog.names.root,after:bytes,end_exclusive:Some(end.clone())})
        }).transpose()?;
        let mut push=|id:&str,alias_only:bool|->Result<()>{
            let Some((hash,row))=catalog.entry(&store,&Reference{canonical_namespace:code.into(),canonical_id:id.into()})? else{
                if alias_only{return Err("E_INTEGRITY: dangling question alias posting".into());}
                return Ok(())
            };
            if alias_only&&!aliases(&row["payload"])?.iter().any(|alias|normalize(&alias.text).is_ok_and(|s|s==normalized)){
                return Err("E_INTEGRITY: question alias posting differs from signed record".into());
            }
            validate_record(&n.definition,&row,namespace)?;
            let object=SemanticId::from_str(operative::field(&row,"id")?)?;
            if objects.get(&store,&object.key())?!=Some(hash){return Err("E_INTEGRITY: question catalog object".into());}
            lease.select(&object.to_string(),"")?;
            let entry=public_entry(hash,&row,&n.definition);
            let size=crate::native_program::value_bytes(&entry,memory,0)?;
            held.set(held.get().checked_add(size+1024).filter(|v|*v<=memory/2).ok_or("E_RESOURCE_EXHAUSTED: question lookup page")?);
            entries.push(entry);Ok(())
        };
        if cursor.is_none()&&n.definition.parse(name).is_ok(){push(name,false)?;}
        // Bound the posting window, not the total owner population. The
        // optional explicit ID occupies at most one additional returned slot.
        let page=catalog.names.range(&store,&start,Some(&end),after.as_ref(),limit,maximum,cancel)?;
        let mut seen=BTreeSet::new();
        for(_,hash)in page.entries{
            let row=raw_json(&store,hash)?;
            if row["normalizedName"]!=normalized{return Err("E_INTEGRITY: canonical name index binding".into());}
            let id=operative::field(&row,"canonicalId")?;
            // Multiple locale/scope postings for a single canonical record
            // may cross a page. Host presentation deduplicates exact IDs.
            if seen.insert(id.to_owned()){push(id,true)?;}
        }
        drop(push);
        if let Some(page_cursor)=page.next{next=json!({"revision":revision,"query":plan,"after":std::str::from_utf8(&page_cursor.after)?});}
        count=entries.len()as u64;
        if entries.is_empty(){state="not-found";}
    }else if mode=="questionLookup"{
        // Batch point lookups against the existing signed alias indexes. A
        // human question must not scan the entire living Character roster.
        let names=q["names"].as_array().ok_or("E_TYPE: question lookup names")?;
        if names.is_empty()||names.len()>64{return Err("E_LIMIT: question lookup names".into());}
        let families=q["families"].as_array().map(|rows|rows.iter().map(|row|
            row.as_str().ok_or("E_TYPE: question family")).collect::<std::result::Result<BTreeSet<_>,_>>()).transpose()?;
        let mut seen=BTreeSet::new();
        let subject_only=q["subjectTermsOnly"]==true;
        for(code,n)in &catalog.namespaces{
            if n.state!="active"||families.as_ref().is_some_and(|set|!set.contains(code.as_str())){continue;}
            if subject_only&&(n.definition.kind!="tag"||named(&taxonomy["families"],code).is_none_or(|family|family["scope"]!="subject")){continue;}
            for value in names{
                let name=value.as_str().ok_or("E_TYPE: question name")?;
                let normalized=normalize(name)?;
                let mut ids=catalog.resolve(&store,code,name,"*","*",cancel)?;
                if n.definition.parse(name).is_ok() && !ids.iter().any(|id|id==name){ids.insert(name.to_owned());}
                for id in ids{
                    let reference=Reference{canonical_namespace:code.clone(),canonical_id:id.clone()};
                    let Some((hash,row))=catalog.entry(&store,&reference)? else{continue};
                    if id!=name&&!aliases(&row["payload"])?.iter().any(|alias|normalize(&alias.text).is_ok_and(|s|s==normalized)){
                        return Err("E_INTEGRITY: question alias posting differs from signed semantic record".into());
                    }
                    if subject_only&&(!active(&row)||recognition_term(taxonomy,&id).ok()!=Some(code.as_str())){continue;}
                    if !seen.insert((code.clone(),id)){continue;}
                    validate_record(&n.definition,&row,namespace)?;
                    let object=SemanticId::from_str(operative::field(&row,"id")?)?;
                    if objects.get(&store,&object.key())?!=Some(hash){return Err("E_INTEGRITY: question catalog object".into());}
                    lease.select(&object.to_string(),"")?;
                    let entry=public_entry(hash,&row,&n.definition);
                    let size=crate::native_program::value_bytes(&entry,memory,0)?;
                    held.set(held.get().checked_add(size+1024).filter(|v|*v<=memory/2).ok_or("E_RESOURCE_EXHAUSTED: question lookup page")?);
                    entries.push(entry);
                }
            }
        }
        count=entries.len()as u64;
        if entries.is_empty(){state="not-found";}
    }else if matches!(mode,"namespaces"|"creator-study-families"){
        let wanted=q["name"].as_str().map(normalize).transpose()?;
        for(code,n)in &catalog.namespaces{
            if mode=="creator-study-families"&&n.definition.kind!="tag"{continue;}
            let matches=wanted.as_ref().is_none_or(|name|normalize(code).is_ok_and(|v|&v==name)||n.definition.names.iter().any(|s|normalize(s).is_ok_and(|v|&v==name)));
            if matches{entries.push(json!({"canonicalNamespace":code,"definition":n.definition,"count":n.count,"state":n.state}));}
        }
        if mode!="creator-study-families"&&!taxonomy["seriesIndex"].is_null(){
            let definition=if taxonomy["seriesIndex"]["source"]["definition"].is_null(){
                json!({"code":"SE","kind":"series","names":["series","franchise"],"source":"retained-series-index"})
            }else{validate_series_definition(&taxonomy["seriesIndex"]["source"]["definition"])?;taxonomy["seriesIndex"]["source"]["definition"].clone()};
            if wanted.as_ref().is_none_or(|name|name=="se"||definition["names"].as_array().is_some_and(|names|names.iter().any(|value|value.as_str().is_some_and(|text|normalize(text).is_ok_and(|value|&value==name))))){
                entries.push(json!({"canonicalNamespace":"SE","kind":"series","state":"active","count":taxonomy["seriesIndex"]["count"],"definition":definition}));
            }
        }
        count=entries.len()as u64;
    }else{
        let code=operative::field(q,"canonicalNamespace")?;let n=catalog.namespace(code,true)?;count=n.count;
        if matches!(mode,"creator-study-page"|"creator-study-term"|"creator-study-resolve")&&n.definition.kind!="tag"{return Err("E_SCOPE: Creator taxonomy study is typed term structure only".into());}
        if mode=="allocation"{
            let parent=q["parentId"].as_str();
            if let Some(parent)=parent{let(_,row)=catalog.entry(&store,&Reference{canonical_namespace:code.into(),canonical_id:parent.into()})?.ok_or("E_RELATION: allocation parent missing")?;
                if !active(&row){return Err("E_RELATION: allocation parent retired".into());}}
            let high=catalog.high(&store,code,parent.unwrap_or(""))?;
            let result=json!({"canonicalNamespace":code,"highWater":high,"canonicalId":n.definition.next(parent,high.checked_add(1).ok_or("E_LIMIT: next canonical ID")?)?,
                "revision":revision,"allocated":false,"complete":true});drop(store);debit.into_inner().output(&result)?;return Ok(result);
        }
        let mut push=|hash:Digest,row:Value|->Result<()>{
            validate_record(&n.definition,&row,namespace)?;let id=SemanticId::from_str(operative::field(&row,"id")?)?;
            if objects.get(&store,&id.key())?!=Some(hash){return Err("E_INTEGRITY: canonical index differs from signed semantic record".into());}
            lease.select(&id.to_string(),"")?;
            let mut entry=if matches!(mode,"roster-postings-page"|"roster-legacy-checks"){
                let prefix=format!("wikidata-roster:{}:",operative::field(q,"work")?);
                let bindings=crate::native_session::k07_evolution::roster_bindings(&row["payload"]).into_iter().filter(|source|source.starts_with(&prefix)).collect::<Vec<_>>();
                let admissible=bindings.len()==1&&active(&row)&&crate::native_session::k07_evolution::belongs(&row["payload"],operative::field(q,"series")?);
                json!({"canonicalId":row["payload"]["canonicalId"],"entryDigest":hash.to_string(),"sourceBindings":bindings,"admissible":admissible})
            }else{public_entry(hash,&row,&n.definition)};
            if matches!(mode,"get"|"creator-study-term"|"creator-study-page"|"creator-study-resolve")&&n.definition.kind=="tag"{
                let family=named(&taxonomy["families"],code);
                let term=named(&taxonomy["terms"],operative::field(&row["payload"],"canonicalId")?);
                if term.is_some_and(|term|term["family"]==code&&term["lifecycle"]!="retired"){
                    if let Some(scope)=family.and_then(|f|f["scope"].as_str()).filter(|s|matches!(*s,"subject"|"image")){
                        entry["taxonomyScope"]=json!(scope);
                    }
                    if matches!(mode,"creator-study-term"|"creator-study-page"|"creator-study-resolve"){
                        // The signed live term projection contains owner
                        // refines and imported relations that may not be
                        // duplicated on the canonical entry's raw payload.
                        if let Some(current)=term{
                            if let Some(edges)=current.get("recognitionBroader"){entry["recognitionBroader"]=edges.clone();}
                            if let Some(definition)=current.get("definition"){entry["definition"]=definition.clone();}
                        }
                    }
                }
            }
            if matches!(mode,"creator-study-term"|"creator-study-page"|"creator-study-resolve"){
                // Exact read-only semantic projection excludes evidence
                // payloads, maintenance authority, and Character associations.
                if entry["definition"].is_null(){
                    if let Some(definition)=entry["attributes"].get("definition"){entry["definition"]=definition.clone();}
                }
                if entry["recognitionBroader"].is_null(){
                    if let Some(broader)=entry["attributes"].get("recognitionBroader"){entry["recognitionBroader"]=broader.clone();}
                }
                entry.as_object_mut().ok_or("E_INTEGRITY: Creator term projection")?.retain(|key,_|
                    matches!(key.as_str(),"canonicalNamespace"|"canonicalId"|"entryDigest"|"canonicalName"|"aliases"|"lifecycle"|"taxonomyScope"|"definition"|"recognitionBroader"));
            }
            let size=crate::native_program::value_bytes(&entry,memory,0)?;
            held.set(held.get().checked_add(size+1024).filter(|v|*v<=memory/2).ok_or("E_RESOURCE_EXHAUSTED: canonical result page")?);entries.push(entry);Ok(())
        };
        match mode{
            "get"|"creator-study-term"=>{let reference=action_reference(q)?;if let Some((hash,row))=catalog.entry(&store,&reference)?{push(hash,row)?;}},
            "resolve"|"creator-study-resolve"=>{
                let name=operative::field(q,"name")?;let loc=q["locale"].as_str().unwrap_or("und");let scope=q["scope"].as_str().unwrap_or("");
                let ids=catalog.resolve(&store,code,name,loc,scope,cancel)?;
                for id in ids{
                    let(hash,row)=catalog.entry(&store,&Reference{canonical_namespace:code.into(),canonical_id:id})?.ok_or("E_INTEGRITY: canonical alias target")?;
                    let requested=normalize(name)?;
                    if !aliases(&row["payload"])?.iter().any(|alias|normalize(&alias.text).is_ok_and(|s|s==requested)&&
                        (loc=="*"||alias.locale==loc||alias.locale=="und")&&(scope=="*"||alias.scope==scope)){
                        return Err("E_INTEGRITY: canonical alias posting disagrees with its semantic record".into());
                    }
                    push(hash,row)?;
                }
            },
            "roster-legacy-checks"=>{
                if code!="CH"{return Err("E_SCOPE: legacy roster binding verification".into());}
                let ids=q["canonicalIds"].as_array().ok_or("E_TYPE: exact legacy roster candidates")?;
                let mut seen=BTreeSet::new();
                for id in ids{
                    let id=id.as_str().ok_or("E_TYPE: exact legacy Character")?;n.definition.parse(id)?;
                    if !seen.insert(id){continue;}
                    if let Some((hash,row))=catalog.entry(&store,&Reference{canonical_namespace:code.into(),canonical_id:id.into()})?{push(hash,row)?;}
                }
            },
            "roster-postings-page"=>{
                if code!="CH"{return Err("E_SCOPE: actual Character roster source range".into());}
                let work=operative::field(q,"work")?;let series=operative::field(q,"series")?;
                let prefix=format!("wikidata-roster:{work}:");
                let (start,end)=roster_posting_range(work);
                let limit=q["limit"].as_u64().filter(|n|(1..=MAX_PAGE as u64).contains(n)).ok_or("E_LIMIT: roster posting page")?as usize;
                let plan=operative::digest("signed-roster-postings-page/1",&json!({"revision":revision,"work":work,"series":series,
                    "root":catalog.incoming.root.map(|h|h.to_string()),"lease":lease.fingerprint()?}))?;
                let cursor=q.get("cursor").filter(|c|!c.is_null()).map(|c|->Result<RangeCursor>{
                    if c["revision"]!=revision||c["query"]!=plan{return Err("E_STALE: roster posting continuation".into());}
                    let after=operative::field(c,"after")?.as_bytes();
                    if after<=start.as_slice()||after>=end.as_slice()||!after.starts_with(&start){return Err("E_SCOPE: roster continuation left exact work".into());}
                    Ok(RangeCursor{root:catalog.incoming.root,after:after.to_vec(),end_exclusive:Some(end.clone())})
                }).transpose()?;
                let page=catalog.incoming.range(&store,&start,Some(&end),cursor.as_ref(),limit,maximum,cancel)?;
                for(bytes,posting)in page.entries{
                    let binding=raw_json(&store,posting)?;
                    if binding["role"]!="$roster-source"{return Err("E_INTEGRITY: actual roster source posting".into());}
                    let reference:Reference=serde_json::from_value(binding["source"].clone())?;
                    if reference.canonical_namespace!="CH"{return Err("E_INTEGRITY: roster posting Character owner".into());}
                    let(hash,row)=catalog.entry(&store,&reference)?.ok_or("E_INTEGRITY: roster posting target")?;
                    let key=std::str::from_utf8(&bytes)?.split_once('\0').and_then(|(_,tail)|tail.split_once('\0')).map(|(source,_)|source).ok_or("E_INTEGRITY: roster posting key")?;
                    if !key.starts_with(&prefix)||!crate::native_session::k07_evolution::roster_bindings(&row["payload"]).contains(key){
                        return Err("E_INTEGRITY: roster posting differs from signed Character".into());
                    }
                    push(hash,row)?;
                }
                if let Some(cursor)=page.next{next=json!({"revision":revision,"query":plan,"after":std::str::from_utf8(&cursor.after)?});}
            },
            "roster-source"=>{
                if code!="CH"{return Err("E_SCOPE: Character roster source lookup".into());}
                let source=operative::field(q,"sourceKey")?;
                let mut start=key("RosterSource",source);start.push(0);let mut end=start.clone();*end.last_mut().ok_or("E_INTERNAL")?=1;
                let mut cursor=None;
                loop{
                    let page=catalog.incoming.range(&store,&start,Some(&end),cursor.as_ref(),MAX_PAGE,maximum,cancel)?;
                    for(_,hash)in page.entries{
                        let binding=raw_json(&store,hash)?;
                        if binding["role"]!="$roster-source"{return Err("E_INTEGRITY: Character roster source index".into());}
                        let reference:Reference=serde_json::from_value(binding["source"].clone())?;
                        let(hash,row)=catalog.entry(&store,&reference)?.ok_or("E_INTEGRITY: Character roster source target")?;
                        if !crate::native_session::k07_evolution::roster_bindings(&row["payload"]).contains(source){
                            return Err("E_INTEGRITY: Character roster source mismatch".into());
                        }
                        push(hash,row)?;
                    }
                    cursor=page.next;if cursor.is_none(){break;}
                }
            },
            "character-source"=>{
                if code!="CH"{return Err("E_SCOPE: Character association source lookup".into());}
                let owner=operative::field(q,"characterNamespace")?;NamespaceId::from_str(owner)?;
                let mut start=key("K01",owner);start.push(0);let mut end=start.clone();*end.last_mut().ok_or("E_INTERNAL")?=1;
                let mut cursor=None;
                loop{
                    let page=catalog.incoming.range(&store,&start,Some(&end),cursor.as_ref(),MAX_PAGE,maximum,cancel)?;
                    for(_,hash)in page.entries{
                        let binding=raw_json(&store,hash)?;
                        if binding["role"]!="$independent-k01"{return Err("E_INTEGRITY: independent Character source index".into());}
                        let reference:Reference=serde_json::from_value(binding["source"].clone())?;
                        let(hash,row)=catalog.entry(&store,&reference)?.ok_or("E_INTEGRITY: independent Character association target")?;
                        if row["payload"]["character"]["namespace"]!=owner{return Err("E_INTEGRITY: independent Character source mismatch".into());}
                        if active(&row){push(hash,row)?;}
                    }
                    cursor=page.next;if cursor.is_none(){break;}
                }
            },
            "recognition-shortlist"=>{
                if code!="CH"{return Err("E_SCOPE: recognition shortlist addresses Character identities".into());}
                let terms=q["terms"].as_array().ok_or("E_TYPE: actual active observed terms")?;
                let empty=Vec::new();let reviewed=q["reviewedCandidates"].as_array().unwrap_or(&empty);
                if terms.is_empty()&&reviewed.is_empty(){return Err("E_TYPE: actual observed or reviewed retrieval evidence required".into());}
                let limit=q["limit"].as_u64().filter(|n|(1..=MAX_PAGE as u64).contains(n)).ok_or("E_LIMIT: shortlist page")? as usize;
                // Each *family*, not each synonym or repeated term, contributes
                // only once. This score is a retrieval priority, not a posterior.
                let mut families=BTreeMap::<String,BTreeSet<String>>::new();
                for term in terms{
                    let term=term.as_str().ok_or("E_TYPE: canonical observation term")?;
                    let family=recognition_term(taxonomy,term)?;
                    if !families.entry(family.to_owned()).or_default().insert(term.to_owned()){
                        return Err("E_TYPE: duplicate observation term".into());
                    }
                }
                let mut tier_groups:Option<[BTreeMap<String,BTreeSet<String>>;3]>=None;
                if let Some(groups)=q.get("priorityTermGroups").filter(|v|!v.is_null()){
                    let object=groups.as_object().filter(|v|v.len()==3).ok_or("E_TYPE: separate shortlist evidence tiers")?;
                    let mut parsed:[BTreeMap<String,BTreeSet<String>>;3]=Default::default();
                    for (tier,name) in ["observed","qualifiedLearned","retrievalOnly"].iter().enumerate(){
                        let values=object.get(*name).and_then(Value::as_array).ok_or("E_TYPE: exact subject evidence tier")?;
                        for value in values{
                            let term=value.as_str().ok_or("E_TYPE: canonical shortlist evidence term")?;
                            let family=recognition_term(taxonomy,term)?;
                            if !families.get(family).is_some_and(|terms|terms.contains(term))||
                                !parsed[tier].entry(family.to_owned()).or_default().insert(term.to_owned()){
                                return Err("E_EVIDENCE: inconsistent shortlist evidence group".into());
                            }
                        }
                    }
                    if families.iter().any(|(family,terms)|terms.iter().any(|term|
                        !parsed.iter().any(|group|group.get(family).is_some_and(|values|values.contains(term))))){
                        return Err("E_EVIDENCE: shortlist term lacks evidence tier".into());
                    }
                    tier_groups=Some(parsed);
                }
                // Expand each evidence tier against signed hierarchy independently,
                // then visit each actual family/term posting just once.
                let mut merged=BTreeMap::<String,BTreeMap<String,[u8;3]>>::new();
                let expanded=if tier_groups.is_none(){recognition_hierarchy::expand(taxonomy,&families,memory.saturating_sub(held.get())/8,
                    |work|debit.borrow_mut().charge(work,0))?}else{BTreeMap::new()};
                let related=expanded.values().flat_map(|terms|terms.values()).any(|exact|!*exact);
                if let Some(groups)=&tier_groups{
                    for (tier,group) in groups.iter().enumerate(){
                        let values=recognition_hierarchy::expand(taxonomy,group,memory.saturating_sub(held.get())/8,
                            |work|debit.borrow_mut().charge(work,0))?;
                        for(family,terms)in values{
                            for(term,exact)in terms{
                                let group=merged.entry(family.clone()).or_default();
                                if !group.contains_key(&term){
                                    held.set(held.get().checked_add((family.len()+term.len()+256)as u64)
                                        .filter(|v|*v<memory/3).ok_or("E_RESOURCE_EXHAUSTED: exact shortlist compatibility expansion")?);
                                }
                                group.entry(term).or_default()[tier]=if exact{2}else{1};
                            }
                        }
                    }
                }else{
                    for(family,terms)in &expanded{for(term,exact)in terms{
                        held.set(held.get().checked_add((family.len()+term.len()+256)as u64)
                            .filter(|v|*v<memory/3).ok_or("E_RESOURCE_EXHAUSTED: exact shortlist compatibility expansion")?);
                        merged.entry(family.clone()).or_default().insert(term.clone(),[if *exact{2}else{1},0,0]);
                    }}
                }
                let mut counts=BTreeMap::<String,(BTreeSet<String>,BTreeSet<String>)>::new();
                let mut tier_counts=BTreeMap::<String,recognition_hierarchy::TierSupport>::new();
                for(family,terms)in &merged{
                    for (term,tiers) in terms{
                        let mut start=key(family,term);start.push(0);
                        let mut end=start.clone();*end.last_mut().ok_or("E_INTERNAL: recognition posting range")?=1;
                        let mut cursor=None;
                        loop{
                            if cancel.load(std::sync::atomic::Ordering::Relaxed){return Err("E_CANCELLED".into());}
                            let page=catalog.incoming.range(&store,&start,Some(&end),cursor.as_ref(),MAX_PAGE,maximum,cancel)?;
                            for(_,posting)in page.entries{
                                let posting=raw_json(&store,posting)?;
                                if posting["role"]!=format!("$attribute:{family}"){continue;}
                                let reference:Reference=serde_json::from_value(posting["source"].clone())?;
                                if reference.canonical_namespace!="CH"{return Err("E_INTEGRITY: non-Character shortlist posting".into());}
                                let(_,row)=catalog.entry(&store,&reference)?.ok_or("E_INTEGRITY: unbound Character shortlist posting")?;
                                let p=&row["payload"];let attr=&p["attributes"][family];
                                if !active(&row)||p["associationStatus"]=="conflicted"||attr["status"]!="known"||
                                    attr["evidence"].as_array().is_none_or(Vec::is_empty){continue;}
                                if !attr["values"].as_array().is_some_and(|values|values.iter().any(|value|value==term)){
                                    return Err("E_INTEGRITY: shortlist posting disagrees with signed attributes".into());
                                }
                                let id=reference.canonical_id;
                                if !counts.contains_key(&id)&&!tier_counts.contains_key(&id){
                                    held.set(held.get().checked_add((id.len()+if tier_groups.is_some(){512}else{256}) as u64).filter(|n|*n<memory/3).ok_or("E_RESOURCE_EXHAUSTED: shortlist identities")?);
                                }
                                let mut added=0u64;
                                if tier_groups.is_some(){
                                    let entry=tier_counts.entry(id).or_default();
                                    for (tier,kind) in tiers.iter().enumerate(){
                                        if *kind>0&&entry.record(family,tier,*kind==2){added+=1;}
                                    }
                                }else{
                                    let entry=counts.entry(id).or_default();
                                    if if tiers[0]==2{entry.0.insert(family.clone())}else{entry.1.insert(family.clone())}{added=1;}
                                }
                                if added>0{
                                    held.set(held.get().checked_add((family.len()+128)as u64*added).filter(|n|*n<memory/3).ok_or("E_RESOURCE_EXHAUSTED: shortlist observation families")?);
                                }
                            }
                            cursor=page.next;if cursor.is_none(){break;}
                        }
                    }
                }
                // A learned same-subject identity hypothesis can reopen
                // an unusual depiction even when the ordinary attribute
                // posting slate is different. Validate the actual active CH
                // record; this is scheduling priority only, never identity.
                let mut reviewed_ids=BTreeSet::<String>::new();
                for id in reviewed{
                    let Some(id)=id.as_str()else{continue;};
                    if n.definition.parse(id).is_err(){continue;}
                    if let Some((_,row))=catalog.entry(&store,&Reference{canonical_namespace:code.into(),canonical_id:id.into()})?{
                        if active(&row){
                            if reviewed_ids.insert(id.to_owned()){
                                held.set(held.get().checked_add((id.len()+512)as u64).filter(|n|*n<memory/3).ok_or("E_RESOURCE_EXHAUSTED: reviewed shortlist identities")?);
                            }
                            if tier_groups.is_some(){tier_counts.entry(id.to_owned()).or_default();}
                            else{counts.entry(id.to_owned()).or_default();}
                        }
                    }
                }
                let ranked=if tier_groups.is_some(){recognition_hierarchy::rank_tiered(&tier_counts,&reviewed_ids)}
                    else{recognition_hierarchy::rank(counts,&reviewed_ids).into_iter().map(|(_,_,_,id)|id).collect()};
                let plan=if let Some(groups)=&tier_groups{
                    operative::digest("k07-recognition-shortlist/v4",&json!({"revision":revision,"families":families,"tiers":groups,
                        "compatible":merged,"reviewedCandidates":reviewed_ids,"lease":lease.fingerprint()?}))?
                }else if related{operative::digest("k07-recognition-shortlist/v3",&json!({"revision":revision,"families":families,
                    "compatible":expanded,"reviewedCandidates":reviewed_ids,"lease":lease.fingerprint()?}))?}
                    else{operative::digest("k07-recognition-shortlist/v2",&json!({"revision":revision,"families":families,
                    "reviewedCandidates":reviewed_ids,"lease":lease.fingerprint()?}))?};
                let offset=q.get("cursor").filter(|c|!c.is_null()).map(|c|->Result<usize>{
                    if c["revision"]!=revision||c["query"]!=plan{return Err("E_STALE: shortlist continuation".into());}
                    let after=operative::field(c,"after")?;
                    ranked.iter().position(|id|id==after).map(|p|p+1).ok_or_else(||"E_SCOPE: shortlist continuation left ranked candidates".into())
                }).transpose()?.unwrap_or(0);
                let mut last=None;let mut evidence=serde_json::Map::new();
                for id in ranked.iter().skip(offset).take(limit){
                    let(hash,row)=catalog.entry(&store,&Reference{canonical_namespace:code.into(),canonical_id:id.clone()})?.ok_or("E_INTEGRITY: shortlist winner lost canonical identity")?;
                    if tier_groups.is_some(){
                        let proof=tier_counts.get(id).ok_or("E_INTEGRITY: tiered shortlist support")?.evidence(reviewed_ids.contains(id));
                        let bytes=crate::native_program::value_bytes(&proof,memory,0)?;
                        held.set(held.get().checked_add(bytes+256).filter(|v|*v<memory/2).ok_or("E_RESOURCE_EXHAUSTED: shortlist evidence page")?);
                        evidence.insert(id.clone(),proof);
                    }
                    push(hash,row)?;last=Some(id.clone());
                }
                if tier_groups.is_some(){shortlist_evidence=Some(Value::Object(evidence));}
                count=ranked.len() as u64;
                if offset.saturating_add(limit)<ranked.len(){next=json!({"revision":revision,"query":plan,"after":last.ok_or("E_INTEGRITY: shortlist cursor")?});}
            },
            "recognition-postings"=>{
                if code!="CH"{return Err("E_SCOPE: recognition postings address canonical Character identities".into());}
                let term=operative::field(q,"term")?;let family=recognition_term(taxonomy,term)?;
                let limit=q["limit"].as_u64().filter(|n|(1..=MAX_PAGE as u64).contains(n)).ok_or("E_LIMIT: recognition posting page")? as usize;
                let mut start=key(family,term);start.push(0);
                let mut end=start.clone();*end.last_mut().ok_or("E_INTERNAL: recognition posting range")?=1;
                let plan=operative::digest("k01-recognition-postings-page/v1",&json!({"revision":revision,"term":term,
                    "root":catalog.incoming.root.map(|h|h.to_string()),"lease":lease.fingerprint()?}))?;
                let cursor=q.get("cursor").filter(|c|!c.is_null()).map(|c|->Result<RangeCursor>{
                    if c["revision"]!=revision||c["query"]!=plan{return Err("E_STALE: recognition posting continuation".into());}
                    let after=operative::field(c,"after")?.as_bytes();
                    if after.len()>8192||after<=start.as_slice()||after>=end.as_slice(){
                        return Err("E_SCOPE: recognition posting continuation left its term".into());
                    }
                    Ok(RangeCursor{root:catalog.incoming.root,after:after.to_vec(),end_exclusive:Some(end.clone())})
                }).transpose()?;
                let role=format!("$attribute:{family}");
                let page=catalog.incoming.range(&store,&start,Some(&end),cursor.as_ref(),limit,maximum,cancel)?;
                for(_,posting)in page.entries{
                    let posting=raw_json(&store,posting)?;
                    if posting["role"]!=role{continue;}
                    let identity:Reference=serde_json::from_value(posting["source"].clone())?;
                    if identity.canonical_namespace!="CH"{return Err("E_INTEGRITY: recognition posting has a non-Character owner".into());}
                    let(hash,row)=catalog.entry(&store,&identity)?.ok_or("E_INTEGRITY: unbound Character posting")?;
                    let p=&row["payload"];let attribute=&p["attributes"][family];
                    // K07 owns these evidence-backed attributes independently of a K01
                    // association. A disputed link still cannot supply recognition evidence.
                    if !active(&row)||p["associationStatus"]=="conflicted"||attribute["status"]!="known"||
                        attribute["evidence"].as_array().is_none_or(Vec::is_empty){continue;}
                    if !attribute["values"].as_array().is_some_and(|values|values.iter().any(|value|value==term)){
                        return Err("E_INTEGRITY: Character posting disagrees with the signed candidate".into());
                    }
                    push(hash,row)?;
                }
                if let Some(cursor)=page.next{
                    next=json!({"revision":revision,"query":plan,"after":std::str::from_utf8(&cursor.after)?});
                }
            },
            "page"|"roster-bindings-page"|"creator-study-page"=>{
                let limit=q["limit"].as_u64().filter(|n|(1..=MAX_PAGE as u64).contains(n)).ok_or("E_LIMIT: canonical page length")? as usize;
                let start=key(code,"");let mut end=start.clone();*end.last_mut().ok_or("E_INTERNAL")?=1;
                let roster_prefix=if mode=="roster-bindings-page"{
                    if code!="CH"{return Err("E_SCOPE: Character roster page".into());}
                    Some(format!("wikidata-roster:{}:",operative::field(q,"work")?))
                }else{None};
                let mut plan_data=json!({"revision":revision,"canonicalNamespace":code,"root":catalog.ids.root.map(|h|h.to_string()),"lease":lease.fingerprint()?});
                if mode=="creator-study-page"{plan_data["purpose"]=json!("read-only-creator-semantic-teaching");}
                if let Some(prefix)=&roster_prefix{plan_data["rosterPrefix"]=json!(prefix);}
                let plan=operative::digest("canonical-page/1",&plan_data)?;
                let cursor=q.get("cursor").filter(|c|!c.is_null()).map(|c|->Result<RangeCursor>{
                    if c["revision"]!=revision||c["query"]!=plan{return Err("E_STALE: canonical page cursor".into());}
                    let id=operative::field(c,"after")?;n.definition.parse(id)?;Ok(RangeCursor{root:catalog.ids.root,after:key(code,id),end_exclusive:Some(end.clone())})
                }).transpose()?;
                let page=catalog.ids.range(&store,&start,Some(&end),cursor.as_ref(),limit,maximum,cancel)?;
                for(bytes,hash)in page.entries{let(ns,id)=namespace_key(&bytes)?;
                    if ns!=code{return Err("E_INTEGRITY: canonical page namespace".into());}
                    let(actual,row)=catalog.entry(&store,&Reference{canonical_namespace:code.into(),canonical_id:id.into()})?.ok_or("E_INTEGRITY: canonical page target")?;
                    if hash!=actual{return Err("E_INTEGRITY: canonical page hash".into());}
                    if roster_prefix.as_ref().is_none_or(|prefix|crate::native_session::k07_evolution::roster_bindings(&row["payload"]).iter().any(|key|key.starts_with(prefix))){
                        push(hash,row)?;
                    }
                }
                if let Some(cursor)=page.next{let(_,id)=namespace_key(&cursor.after)?;next=json!({"revision":revision,"query":plan,"after":id});}
            },
            _=>return Err("E_UNSUPPORTED: canonical query mode".into()),
        }
        drop(push);
        if matches!(mode,"get"|"creator-study-term"|"character-source"|"roster-source"){count=entries.len()as u64;}
        if matches!(mode,"resolve"|"creator-study-resolve"){state=match entries.len(){0=>"not-found",1=>if entries[0]["lifecycle"]=="retired"{"retired"}else{"resolved"},_=>"ambiguous"};}
        else if entries.is_empty(){state="not-found";}
    }
    drop(store);
    let mut result=json!({"namespace":namespace.to_string(),"revision":revision,"state":state,"entries":entries,"next":next,"complete":next.is_null(),
        "count":count,"canonicalAuthority":"pinned-signed-K07","ownerWrite":false});
    if matches!(mode,"creator-study-page"|"creator-study-families"|"creator-study-term"|"creator-study-resolve"){
        result["scope"]=json!("read-only-creator-semantic-teaching");result["canonicalWrite"]=json!(false);
    }
    if mode=="questionLookup"&&q["subjectTermsOnly"]==true{
        result["scope"]=json!("active-signed-subject-teaching-terms-only");
        result["canonicalWrite"]=json!(false);
    }
    if mode=="recognition-postings"||mode=="recognition-shortlist"{
        result["scope"]=json!("positive-character-support-only");
        if mode=="recognition-postings"{result["count"]=json!(result["entries"].as_array().map_or(0,Vec::len));}
        else {result["ranking"]=json!("reviewed-identity-priority-then-exact-families-then-evidenced-ancestor-descendant-compatible-families-descending");result["posterior"]=json!(false);result["exclusionAuthority"]=json!(false);}
        if let Some(evidence)=shortlist_evidence{
            result["ranking"]=json!("reviewed-identity-then-distinct-observed-qualified-learned-exact-families-then-compatible-retrieval-only");
            result["priorityEvidence"]=evidence;
        }
        result["missingKnowledgeDoesNotEliminate"]=json!(true);result["requiresCharacterGraphComparison"]=json!(true);
    }
    debit.into_inner().output(&result)?;Ok(result)
}

#[cfg(test)]
mod tests{
    use super::*;
    use crate::neutral::{MemoryStore,container::ReadLimits};

    fn definition(code:&str,kind:&str)->Definition{
        Definition{code:code.into(),kind:kind.into(),minimum_digits:if code=="CH"{6}else{2},allocation_digits:if code=="CH"{6}else{3},
            max_depth:if code=="CH"{0}else{8},names:vec![kind.into()],relationships:BTreeMap::new(),authority_contract:json!({"source":"authorized-test-contract"})}
    }
    fn admitted(catalog:&mut Catalog,definition:Definition){catalog.namespaces.insert(definition.code.clone(),Namespace{definition,count:0,state:"active".into(),source:json!({"admission":"owner-authorized-canonical-source"})});}
    fn entry(namespace:NamespaceId,definition:&Definition,id:&str,name:&str)->Value{
        record(namespace,definition,json!({"canonicalId":id,"canonicalName":name,"aliases":[]}),None).unwrap()
    }

    #[test]
    fn source_defined_ids_preserve_hierarchies_and_reject_parallel_character_authorities(){
        let outfit=definition("OF","tag");outfit.validate().unwrap();
        assert_eq!(outfit.parse("OF016-1-12").unwrap(),vec![16,1,12]);
        assert_eq!(outfit.next(Some("OF016-1"),13).unwrap(),"OF016-1-13");
        assert_eq!(definition("CH","character").next(None,50_001).unwrap(),"CH050001");
        assert!(definition("XX","character").validate().is_err());
        assert!(definition("SE","series").validate().is_err());
    }

    #[test]
    fn persistent_aliases_history_and_high_water_share_the_existing_native_store(){
        let namespace=NamespaceId::mint().unwrap();let def=definition("CH","character");let cancel=AtomicBool::new(false);
        let mut store=MemoryStore::new(32<<20);let mut catalog=Catalog::default();admitted(&mut catalog,def.clone());
        let first=entry(namespace,&def,"CH000071","First Name");let first_hash=catalog.put(&mut store,&first,None).unwrap();
        let historical_ids=catalog.ids;
        let mut changed=first.clone();changed["payload"]["canonicalName"]=json!("Approved Name");changed["payload"]["aliases"]=json!(["First Name"]);
        refresh_record(&mut changed).unwrap();catalog.put(&mut store,&changed,Some(&first)).unwrap();
        assert_eq!(catalog.resolve(&store,"CH"," First  Name ","und","",&cancel).unwrap(),BTreeSet::from(["CH000071".into()]));
        assert_eq!(historical_ids.get(&store,&key("CH","CH000071")).unwrap(),Some(first_hash));
        let mut budget=Budget::new(Default::default(),&cancel);let reference=ref_of(&changed).unwrap();
        assert_eq!(catalog.historical(&store,&reference,first_hash,&RefCell::new(&mut budget)).unwrap(),Some(first.clone()));
        let mut retired=changed.clone();retired["payload"]["lifecycle"]=json!("retired");
        catalog.put(&mut store,&retired,Some(&changed)).unwrap();
        assert_eq!(catalog.high(&store,"CH","").unwrap(),71);
        assert_eq!(def.next(None,catalog.high(&store,"CH","").unwrap()+1).unwrap(),"CH000072");
    }

    #[test]
    fn roster_posting_range_reaches_only_the_exact_work_prefix(){
        let (start,end)=roster_posting_range("Q100");
        let posting=|source:&str|{let mut p=key("RosterSource",source);p.push(0);p.extend_from_slice(b"member");p};
        for source in ["wikidata-roster:Q100:Q1","wikidata-roster:Q100:Q9999"]{
            let p=posting(source);assert!(p>=start&&p<end);
        }
        for source in ["wikidata-roster:Q10:Q1","wikidata-roster:Q1000:Q1","wikidata-roster:Q101:Q1","wikidata-roster:Q10:Q100"]{
            let p=posting(source);assert!(p<start||p>=end);
        }
    }
    #[test]
    fn exact_roster_source_posting_preserves_same_character_across_rename_and_retires_on_evidence_removal(){
        let namespace=NamespaceId::mint().unwrap();let mut store=MemoryStore::new(32<<20);
        let def=definition("CH","character");let mut catalog=Catalog::default();admitted(&mut catalog,def.clone());
        let mut first=entry(namespace,&def,"CH000071","Original label");
        let source_key="wikidata-roster:Q100:Q200";
        first["payload"]["evidence"]=json!([source_key]);refresh_record(&mut first).unwrap();
        catalog.put(&mut store,&first,None).unwrap();
        let reference=ref_of(&first).unwrap();let mut index_key=key("RosterSource",source_key);index_key.push(0);
        index_key.extend_from_slice(&crate::operative::canonical(&json!([reference,"$roster-source"])).unwrap());
        let posting=catalog.incoming.get(&store,&index_key).unwrap().unwrap();
        assert_eq!(raw_json(&store,posting).unwrap()["source"]["canonicalId"],"CH000071");
        let mut revised=first.clone();revised["payload"]["aliases"]=json!(["Updated source label"]);
        refresh_record(&mut revised).unwrap();catalog.put(&mut store,&revised,Some(&first)).unwrap();
        assert_eq!(catalog.high(&store,"CH","").unwrap(),71);
        assert!(catalog.incoming.get(&store,&index_key).unwrap().is_some());
        let mut removed=revised.clone();removed["payload"]["evidence"]=json!([]);
        refresh_record(&mut removed).unwrap();catalog.put(&mut store,&removed,Some(&revised)).unwrap();
        assert!(catalog.incoming.get(&store,&index_key).unwrap().is_none());
    }

    #[test]
    fn independent_character_source_index_survives_revision_changes_without_new_ch(){
        let namespace=NamespaceId::mint().unwrap();let owner=NamespaceId::mint().unwrap();let mut store=MemoryStore::new(32<<20);
        let def=definition("CH","character");let mut catalog=Catalog::default();admitted(&mut catalog,def.clone());
        let mut first=entry(namespace,&def,"CH000071","Independent Character");
        first["payload"]["character"]=json!({"namespace":owner.to_string(),"revision":"01".repeat(32),"object":SemanticId::mint(owner).unwrap().to_string(),"localIdentity":"independent-local-name"});
        first["payload"]["associationStatus"]=json!("associated");refresh_record(&mut first).unwrap();catalog.put(&mut store,&first,None).unwrap();
        let reference=ref_of(&first).unwrap();let mut index_key=key("K01",&owner.to_string());index_key.push(0);
        index_key.extend_from_slice(&crate::operative::canonical(&json!([reference,"$independent-k01"])).unwrap());
        let posting=catalog.incoming.get(&store,&index_key).unwrap().unwrap();assert_eq!(raw_json(&store,posting).unwrap()["source"]["canonicalId"],"CH000071");
        let mut second=first.clone();second["payload"]["character"]["revision"]=json!("02".repeat(32));refresh_record(&mut second).unwrap();catalog.put(&mut store,&second,Some(&first)).unwrap();
        assert_eq!(catalog.high(&store,"CH","").unwrap(),71);assert_eq!(catalog.namespace("CH",true).unwrap().count,1);
        assert!(catalog.incoming.get(&store,&index_key).unwrap().is_some());
        let mut removed=second.clone();removed["payload"]["character"]=Value::Null;removed["payload"]["associationStatus"]=json!("unassociated");refresh_record(&mut removed).unwrap();catalog.put(&mut store,&removed,Some(&second)).unwrap();
        assert!(catalog.incoming.get(&store,&index_key).unwrap().is_none());assert_eq!(catalog.high(&store,"CH","").unwrap(),71);
    }

    #[test]
    fn inverse_relationships_preserve_reference_safety_and_source_unknowns(){
        let namespace=NamespaceId::mint().unwrap();let cancel=AtomicBool::new(false);let mut store=MemoryStore::new(32<<20);
        let mut catalog=Catalog::default();let tag=definition("HC","tag");let character=definition("CH","character");
        admitted(&mut catalog,tag.clone());admitted(&mut catalog,character.clone());
        let red=entry(namespace,&tag,"HC001","Red");catalog.put(&mut store,&red,None).unwrap();
        let mut person=entry(namespace,&character,"CH000001","Candidate");
        person["payload"]["attributes"]=json!({"HC":{"status":"known","values":["HC001"],"evidence":["owner-correction"]}});
        refresh_record(&mut person).unwrap();
        let taxonomy=json!({"families":{"HC":{"scope":"subject"}},"terms":{"HC001":{"family":"HC"}}});
        let mut budget=Budget::new(Default::default(),&cancel);let budget=RefCell::new(&mut budget);
        catalog.validate_links(&store,&taxonomy,&person,false,&budget).unwrap();catalog.put(&mut store,&person,None).unwrap();
        assert!(catalog.referenced(&store,&taxonomy,&ref_of(&red).unwrap(),&budget).unwrap());
        let mut missing=person.clone();missing["payload"]["attributes"]["HC"]=json!({"status":"unknown"});
        catalog.validate_links(&store,&taxonomy,&missing,false,&budget).unwrap();
        catalog.put(&mut store,&missing,Some(&person)).unwrap();
        assert!(!catalog.referenced(&store,&taxonomy,&ref_of(&red).unwrap(),&budget).unwrap());
        let mut unsupported=person.clone();unsupported["payload"]["attributes"]["HC"]["evidence"]=json!([]);
        assert!(catalog.validate_links(&store,&taxonomy,&unsupported,false,&budget).is_err());
    }

    #[test]
    fn enrollment_resumes_by_source_page_and_verification_page_before_allocation(){
        let directory=tempfile::tempdir().unwrap();let source=directory.path().join("canonical-page.json");
        let bytes=serde_json::to_vec(&json!([
            {"canonicalId":"CH000001","canonicalName":"First identity","aliases":[]},
            {"canonicalId":"CH000002","canonicalName":"Second identity","aliases":[]}
        ])).unwrap();std::fs::write(&source,&bytes).unwrap();
        let mut writer=Writer::create(directory.path().join("catalog.ast"),ReadLimits::default()).unwrap();
        let namespace=NamespaceId::mint().unwrap();let cancel=AtomicBool::new(false);
        let mut root=json!({"id":SemanticId::mint(namespace).unwrap().to_string(),"kind":"Object","type":"asterion:profile","authority":namespace.to_string(),
            "payload":{"data":{"taxonomy":{"families":{},"terms":{},"candidateObjects":{"count":0}}}}});
        let base=json!({"canonicalNamespace":"CH","intent":"Authorized fixture source","evidence":["fixture-source"],"sourceRevision":"fixture-revision",
            "ownerAdmitsCompleteNamespace":true});
        let mut apply=|action:Value,root:&mut Value|->Value{
            let mut action=action;for(key,value)in base.as_object().unwrap(){action[key]=value.clone();}
            let mut budget=Budget::new(operative::Limits{work:10_000_000,read_bytes:128<<20,..Default::default()},&cancel);
            match maintain(&mut writer,&BTreeMap::new(),root,&action,namespace,&mut budget).unwrap(){Maintenance::Changed{root:next,receipt,..}=>{*root=next;receipt},Maintenance::Unchanged(receipt)=>receipt}
        };
        apply(json!({"operation":"enroll","definition":definition("CH","character"),"expectedCount":2,"highWater":7}),&mut root);
        let page=json!({"operation":"importPage","ordinal":0,"sourcePath":source,"sha256":format!("{:x}",Sha256::digest(&bytes))});
        assert_eq!(apply(page.clone(),&mut root)["nextOrdinal"],2);
        assert_eq!(apply(page,&mut root)["state"],"page-already-imported");
        assert_eq!(apply(json!({"operation":"seal","pageSize":1}),&mut root)["allocationEnabled"],false);
        assert_eq!(apply(json!({"operation":"seal","pageSize":1}),&mut root)["allocationEnabled"],true);
        let added=apply(json!({"operation":"add","entry":{"canonicalName":"New approved identity","aliases":[]},"expectedHighWater":7,"allocatedId":"CH000008"}),&mut root);
        assert_eq!(added["canonicalId"],"CH000008");
        assert_eq!(root["payload"]["data"]["taxonomy"]["candidateObjects"]["count"],3);
    }
    #[test]fn recognition_terms_exclude_image_and_retired_attributes(){
        let taxonomy=json!({"families":{"HC":{"scope":"subject"},"EX":{"scope":"image"}},
            "terms":{"HC001":{"family":"HC"},"HC002":{"family":"HC","lifecycle":"retired"},"EX001":{"family":"EX"}}});
        assert_eq!(recognition_term(&taxonomy,"HC001").unwrap(),"HC");
        assert!(recognition_term(&taxonomy,"HC002").is_err());
        assert!(recognition_term(&taxonomy,"EX001").is_err());
        assert!(recognition_term(&taxonomy,"HC999").is_err());
    }

}
