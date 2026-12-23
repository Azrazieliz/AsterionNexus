//! Bounded SE snapshot reconstruction for the one external canonical owner.
//! This shares the established SE parser, alias index and internal identities.
use super::*;

pub(crate) fn begin(store:&mut impl ChunkWrite,prior:&Value,source:&Value,definition:&Value)->Result<Value>{
    crate::canonical_catalog::validate_series_definition(&definition["definition"])?;
    let old=if prior.is_null(){Index::default()}else{Index::load(store,prior)?};
    let high=definition["highWater"].as_u64().ok_or("E_SCHEMA: authoritative SE high-water")?;
    if high<old.base{return Err("E_IDENTITY: external SE snapshot lowers allocation history".into());}
    let mut index=Index{base:high,branches:old.branches,source:json!({"admission":"owner-authorized-namespace-snapshot",
        "sourceRevision":source["taxonomyRevision"],"externalSnapshot":source,"count":definition["count"],"definition":definition["definition"]}),..Index::default()};
    for(parent,value)in definition["branchHighWater"].as_object().ok_or("E_SCHEMA: authoritative SE branch counters")?{
        let(_,child)=parse(parent)?;let high=value.as_u64().ok_or("E_SCHEMA: SE branch high-water")?;
        if child.is_some()||high<index.branch_high(store,parent)?{return Err("E_IDENTITY: external franchise counter regressed".into());}
        let hash=raw_put(store,value)?;index.branches=index.branches.insert(store,parent.as_bytes(),hash)?;
    }index.value(store)
}
pub(crate) fn append(store:&mut impl ChunkWrite,current:&Value,prior:&Value,namespace:NamespaceId,payload:Value)->Result<(Value,Value,Option<Digest>)>{
    let(code,_,base,child)=validate(&payload)?;
    let old=if prior.is_null(){None}else{Index::load(store,prior)?.lookup(store,&code)?};
    if let Some((_,previous))=&old{crate::canonical_catalog::preserve_source_revision(previous,&payload["sourceRecord"])?;}
    let mut index=Index::load(store,current)?;
    if base>index.base||child.is_some_and(|ordinal|index.branch_high(store,&base_code(base)).map_or(true,|high|ordinal>high)){
        return Err("E_IDENTITY: external SE identity exceeds admitted allocation history".into());
    }
    let mut row=record(namespace,payload,old.as_ref().and_then(|(_,row)|row["id"].as_str()))?;
    if let Some((hash,previous))=&old{
        crate::canonical_catalog::preserve_semantic_identity(Some(previous),&row)?;
        let previous=ChunkRef::from_chunk(&store.get(*hash)?);
        row["payload"]["maintenance"]=json!({"operation":"external-snapshot","previousEntry":{"chunk":previous.digest.to_string(),"kind":previous.kind.0,"bytes":previous.raw_bytes}});
    }
    index.add(store,&row)?;Ok((index.value(store)?,row,old.map(|(hash,_)|hash)))
}
pub(crate) fn verify(store:&impl ChunkRead,index:&Value,row:&Value,hash:Digest)->Result<()>{
    let index=Index::load(store,index)?;let(code,franchise,_,_)=validate(&row["payload"])?;
    let(current,actual)=index.lookup(store,&code)?.ok_or("E_INCOMPLETE: complete external snapshot omitted retained SE identity; an explicit retired entry is required")?;
    if current!=hash||actual!=*row{return Err("E_INTEGRITY: external SE semantic/index mismatch".into());}
    let(_,root)=index.lookup(store,&franchise)?.ok_or("E_RELATION: external SE franchise absent")?;
    if root["payload"]["franchise"]!=franchise||(row["payload"]["lifecycle"]!="retired"&&root["payload"]["lifecycle"]=="retired"){
        return Err("E_RELATION: external SE franchise root or lifecycle".into());
    }Ok(())
}
