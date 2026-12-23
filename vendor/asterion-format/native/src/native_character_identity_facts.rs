//! Read-only typed K01 identity facts from the exact authored profile.
//! Other native consumers can ask for attributed biography, abilities or
//! relationships without parsing a presentation or invoking generation.
use super::*;

pub(super) fn query(snapshot:&PackageSnapshot,q:&Value,lease:&operative::leases::Lease,now:u64,b:&mut Budget<'_>)->Result<Value>{
    let namespace=snapshot.namespace();let revision=snapshot.revision();
    lease.check(namespace,revision,"query",now)?;
    if q["revision"]!=revision||snapshot.reader.manifest().manifest.profile!=Some(Profile::Knowledge(1)){
        return Err("E_STALE: exact K01 revision required".into());
    }
    let manifest=&snapshot.reader.manifest().manifest;
    let id=manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual K01 profile export")?.object.to_string();
    if q["id"]!=id{return Err("E_SCOPE: actual K01 profile object required".into());}
    // It is the same exact whole-record access already required to read
    // this profile with the generic native query; no lease is minted here.
    lease.select(&id,"")?;
    let record=snapshot.record("objects",&id,b)?.ok_or("E_UNAVAILABLE: actual K01 profile")?;
    let payload=&record["payload"];let source=&payload["data"]["collectionSource"];
    let identity=&payload["data"]["character"]["identity"]["canonicalForm"];
    let facts=&source["canonicalFacts"];
    let base=json!({"schema":"asterion.native-character-identity-facts/1","namespace":namespace,
        "revision":revision,"object":id,"identity":identity,"canonicalMutation":false});
    let mut out=base;
    if source["schema"]!="asterion.native-collection-source/1"||!identity.is_string()||
        source["identity"]!=*identity||facts["identity"]!=*identity{
        out["state"]=json!("unavailable");out["records"]=json!([]);out["complete"]=json!(false);return Ok(out);
    }
    let field=match q.get("evidenceState").and_then(Value::as_str).unwrap_or("attributed"){
        "attributed"=>"identityFacts","conflicted"=>"unresolved","unbound"=>"unboundIdentityEvidence",
        _=>return Err("E_TYPE: Character identity evidence state".into())
    };
    let Some(facts)=facts["researchProvenance"][field].as_array()else{
        out["state"]=json!("unavailable");out["records"]=json!([]);out["complete"]=json!(false);return Ok(out);
    };
    let role=q.get("role").map(|v|v.as_str().ok_or("E_TYPE: identity fact role")).transpose()?;
    let source_hash=q.get("sourceSha256").map(|v|v.as_str().ok_or("E_TYPE: original digest")).transpose()?;
    let start=q.get("offset").map(|v|v.as_u64().ok_or("E_TYPE: identity fact offset")).transpose()?.unwrap_or(0);
    let limit=q.get("limit").map(|v|v.as_u64().ok_or("E_TYPE: identity fact page size")).transpose()?.unwrap_or(32);
    if limit==0||limit>256||start>facts.len()as u64{return Err("E_RANGE: identity fact page".into());}
    let mut records=Vec::new();let mut next=None;let mut held=0u64;
    for (index,fact) in facts.iter().enumerate().skip(usize::try_from(start)?){
        b.branch()?;
        if role.is_some_and(|role|fact["role"]!=role)||source_hash.is_some_and(|hash|fact["sourceSha256"]!=hash){continue;}
        if records.len()as u64==limit{next=Some(index as u64);break;}
        let extent=crate::native_program::value_bytes(fact,b.limits.memory_bytes,0)?;
        let cap=b.limits.memory_bytes/4;
        if held.checked_add(extent).is_none_or(|bytes|bytes>cap){
            if records.is_empty(){return Err("E_RESOURCE_EXHAUSTED: exact identity assertion extent".into());}
            next=Some(index as u64);break;
        }
        held+=extent;b.charge(extent.div_ceil(16)+1,0)?;records.push(fact.clone());
    }
    out["state"]=json!("retained-source-assertions");out["evidenceState"]=json!(field);
    out["entryDigest"]=source["entryDigest"].clone();out["records"]=json!(records);
    out["nextOffset"]=json!(next);out["complete"]=json!(next.is_none());
    // Completion describes the selected retained page stream, not whether
    // all fictional or real-world knowledge has been acquired.
    out["exhaustiveKnowledge"]=json!(false);b.check()?;Ok(out)
}

/// Exact identity of an existing independently modeled component and its
/// two authored representation objects. The ordinary consumer can reopen
/// those native records with its existing query lease, without rediscovering
/// them from a display frame or requesting another construction.
pub(super) fn asset_pair(snapshot:&PackageSnapshot,q:&Value,lease:&operative::leases::Lease,now:u64,b:&mut Budget<'_>)->Result<Value>{
    let namespace=snapshot.namespace();let revision=snapshot.revision();
    lease.check(namespace,revision,"query",now)?;
    if q["revision"]!=revision||snapshot.reader.manifest().manifest.profile!=Some(Profile::Knowledge(1)){
        return Err("E_STALE: exact K01 revision required".into());
    }
    let manifest=&snapshot.reader.manifest().manifest;
    let profile_id=manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual K01 profile export")?.object.to_string();
    let id=operative::field(q,"id")?;let role=operative::field(q,"role")?;
    // These are the existing fixed independent-asset atlas slots, not a
    // classification of image content. Other K01 records use ordinary query.
    let definition=crate::derivatives::profile("K01")?;
    let independent=definition["sections"].as_array().into_iter().flatten().any(|section|
        section["slots"].as_array().into_iter().flatten().any(|slot|slot["role"]==role&&slot["media"]=="independent-asset"));
    if !independent{return Err("E_TYPE: actual independent Character asset role required".into());}
    lease.select(&profile_id,"")?;lease.select(id,"")?;
    let profile=snapshot.record("objects",&profile_id,b)?.ok_or("E_UNAVAILABLE: actual K01 profile")?;
    let references=&profile["payload"]["content"][role];
    let bound=if let Some(value)=references.as_str(){value==id}else if let Some(values)=references.as_array(){
        let mut found=false;
        for value in values{b.branch()?;found|=value.as_str().or_else(||value["id"].as_str())==Some(id);}
        found
    }else{false};
    if !bound{return Err("E_SCOPE: selected object does not belong to the requested retained K01 role".into());}
    drop(profile);
    let root=snapshot.record("objects",id,b)?.ok_or("E_UNAVAILABLE: actual retained independent asset")?;
    let native=&root["payload"];
    let image=operative::field(&native["representations"],"2d")?.to_owned();
    let mesh=operative::field(&native["representations"],"3d")?.to_owned();
    let title=native["title"].clone();drop(root);
    if image==mesh||image==id||mesh==id{return Err("E_INTEGRITY: independent asset representations are not distinct".into());}
    let mut representations=serde_json::Map::new();
    for (dimension,child) in [("2d",image),("3d",mesh)]{
        b.branch()?;lease.select(&child,"")?;
        let record=snapshot.record("objects",&child,b)?.ok_or("E_UNAVAILABLE: exact retained asset representation")?;
        let payload=&record["payload"];
        // The native child handle is sufficient to open its own resource,
        // material or palette through the existing metered query operations.
        // Do not copy model bytes or any host path into this receipt.
        representations.insert(dimension.into(),json!({"namespace":namespace,"revision":revision,"object":child,
            "type":record["type"],"title":payload["title"],"format":payload["format"],"mime":payload["mime"]}));
    }
    let output=json!({"schema":"asterion.native-character-asset-pair/1","namespace":namespace,"revision":revision,
        "profileObject":profile_id,"object":id,"role":role,"title":title,"representations":representations,
        "state":"retained-exact-pair","generationPerformed":false,"canonicalMutation":false,"complete":true});
    b.check()?;Ok(output)
}
