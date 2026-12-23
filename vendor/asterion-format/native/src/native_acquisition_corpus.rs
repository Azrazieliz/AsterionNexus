//! Selective, revision-pinned acquisition indexes over existing native sources.
//! Pages contain references, rights and preparation recipes, never copied media
//! or independently allocated canonical identities. Original bytes are read
//! through the original source's live capability when a sample is prepared.
use super::*;

pub(super) fn query(reader:&Arc<Reader>,q:&Value,lease:&operative::leases::Lease,now:u64,b:&mut Budget<'_>)->Result<Value>{
    let owner=reader.manifest().manifest.namespace.to_string();let revision=reader.revision().to_string();
    lease.check(&owner,&revision,"query",now)?;
    if q["revision"]!=revision{return Err("E_STALE: exact immutable acquisition corpus pin required".into());}
    let id=operative::field(q,"id")?;lease.select(id,q["selector"].as_str().unwrap_or(""))?;
    let source=PackageSnapshot::new(reader.clone());
    let header=source.record("objects",id,b)?.ok_or("E_UNAVAILABLE: actual native acquisition corpus index")?;
    let payload=&header["payload"];
    if header["type"]!="acquisition:corpus"||payload["schema"]!="asterion.native-corpus/1"||payload["claimsCanonicalTruth"]!=false{
        return Err("E_TYPE: actual acquisition corpus index, not a competing canonical authority, required".into());
    }
    let count=payload["count"].as_u64().filter(|n|*n>0).ok_or("E_EVIDENCE: nonempty actual corpus extent")?;
    let size=payload["pageSize"].as_u64().filter(|n|*n>0&&*n<=512).ok_or("E_RESOURCE: bounded native corpus page")?;
    let pages=payload["pages"].as_array().ok_or("E_TYPE: native corpus page references")?;
    if pages.len()as u64!=count.div_ceil(size){return Err("E_INTEGRITY: native corpus pages do not cover the declared ordinal extent".into());}
    let extent=crate::native_program::value_bytes(payload,b.limits.memory_bytes,0)?;
    b.charge(extent.checked_mul(2).ok_or("E_LIMIT: actual corpus index digest work")?,0)?;
    let index=operative::digest("native-corpus-index",payload)?;
    let result=if q["mode"]=="info"{
        json!({"namespace":owner,"revision":revision,"object":id,"indexDigest":index,"count":count,"pageSize":size,
            "source":payload["source"],"partitionPolicy":payload["partitionPolicy"],"claimsCanonicalTruth":false})
    }else if q["mode"]=="sample"{
        let ordinal=q["ordinal"].as_u64().filter(|i|*i<count).ok_or("E_RANGE: actual acquisition sample ordinal")?;
        lease.select(id,&format!("/samples/{ordinal}"))?;
        let page_id=pages[usize::try_from(ordinal/size)?].as_str().ok_or("E_TYPE: actual native corpus page identity")?;
        if SemanticId::from_str(page_id)?.namespace.to_string()!=owner{return Err("E_AUTHORITY: corpus index page belongs to another namespace".into());}
        let page=source.record("objects",page_id,b)?.ok_or("E_INCOMPLETE: actual corpus page missing")?;
        let first=ordinal/size*size;let rows=page["payload"]["rows"].as_array().ok_or("E_TYPE: actual corpus page rows")?;
        if page["type"]!="acquisition:corpus-page"||page["payload"]["schema"]!="asterion.native-corpus-page/1"||page["payload"]["corpus"]!=id||
            page["payload"]["first"]!=first||rows.len()as u64!=(count-first).min(size){return Err("E_INTEGRITY: actual corpus page coverage differs from its immutable index".into());}
        let sample=&rows[usize::try_from(ordinal-first)?];
        if sample["ordinal"]!=ordinal{return Err("E_INTEGRITY: corpus sample ordinal changed".into());}
        let extent=crate::native_program::value_bytes(sample,b.limits.memory_bytes,0)?;
        b.charge(extent.checked_mul(2).ok_or("E_LIMIT: actual corpus sample digest work")?,0)?;
        json!({"namespace":owner,"revision":revision,"object":id,"indexDigest":index,"ordinal":ordinal,"sample":sample,
            "partitionPolicy":payload["partitionPolicy"],"sampleDigest":operative::digest("native-corpus-sample",sample)?,"claimsCanonicalTruth":false})
    }else{return Err("E_UNSUPPORTED: native corpus index operation".into());};
    b.output(&result)?;Ok(result)
}
