//! Exact private enrollment-only successor for an already signed independent
//! image source. It changes no learned model, data, topology, permissions,
//! parameter identity, source program, optimizer or release authority other
//! than widening the structural offer to the native wire's exact integer
//! representation. Numerical journal transfer requires a separate verified
//! predecessor contract after this source-only revision is adopted.
use crate::{Result,operative::{self,Budget},native_session::{native_value,projection,decode_projection},
    neutral::{self,cbor,ChunkKind,container::{Reader,AuthorityState},identity::{Digest,SemanticId,Profile},
        merkle::MerkleMap,closure::{ChunkRef,Closure}}};
use serde_json::{json,Value,Map};
use std::collections::{BTreeMap,BTreeSet};

const SCHEMA:&str="asterion.image-source-enrollment-successor/1";
const OFFER:u64=(1u64<<53)-1;
const OP:&str="asterion.acquire.architecture";
const FIELDS:[&str;4]=["maximum_nodes","maximum_parameters","maximum_tensor_elements","maximum_total_elements"];

fn widened(old:&Value)->Result<Value>{
    let rows=old.as_object().filter(|v|v.len()==FIELDS.len()).ok_or("E_MODEL: actual signed image enrollment limits")?;
    let mut changed=false;let mut result=Map::new();
    for field in FIELDS{
        let value=rows.get(field).and_then(Value::as_u64).filter(|v|*v>0&&*v<=OFFER).ok_or("E_MODEL: exact legacy image enrollment extent")?;
        changed|=value<OFFER;result.insert(field.into(),json!(OFFER));
    }
    if !changed{return Err("E_STALE: image source already has scalable enrollment".into());}
    Ok(Value::Object(result))
}
/// The actual standalone source profile refers to a mechanism, and that
/// mechanism refers to a separate owned tensor-program Object. Preserve both
/// reference records byte-for-byte; only the program object's offer changes.
pub(crate) fn patch_records(profile:&str,profile_record:&Value,mechanism_id:&str,mechanism:&Value,program_id:&str,program_record:&Value)->Result<Value>{
    if !matches!(profile,"E01"|"E02")||profile_record["type"]!="asterion:profile"||mechanism["id"]!=mechanism_id||
        mechanism["kind"]!="Mechanism"||mechanism["type"]!="owned:program-closure"||profile_record["kind"]!="Object"||
        program_record["kind"]!="Object"||program_record["type"]!="owned:tensor-program"||program_record["id"]!=program_id{
        return Err("E_MODEL: actual independent image source records".into());}
    let data=&profile_record["payload"]["data"];
    let seed=&data["standaloneImageSeed"];let entry=&data["nativeAcquisitionOperations"][OP];
    let program=&program_record["payload"];
    if data["domain"]!=profile||data["ownedModelState"]!="untrained-source"||
        seed["schema"]!="asterion.standalone-image-training-source/1"||seed["profile"]!=profile||
        profile_record["payload"]["operations"][OP]!=mechanism_id||entry["mechanism"]!=mechanism_id||
        entry["program"]!=program_id||entry["source"]!="owned-architecture-corpus"||entry["derivatives"]!=json!([profile])||
        entry["canonicalWrite"]!=false||entry["independentReleaseRequired"]!=true||
        mechanism["payload"]["program"]!=program_id||mechanism["payload"]["acquisitionGrantRequired"]!=true||
        mechanism["payload"]["effects"]!=json!(["candidate:parameters"])||
        program["schema"]!="asterion.native-acquisition/1"||program["source"]!="owned-architecture-corpus"||
        program["derivatives"]!=json!([profile])||program["canonicalWrite"]!=false||program["releaseAuthority"]!="independent-product-admission"||
        program["architectureProviders"][profile]!=data["architectureProviderOperations"][profile]||
        program["architectureProviders"].as_object().is_none_or(|m|m.len()!=1){
        return Err("E_INTEGRITY: exact actual standalone image enrollment program and authority".into());
    }
    let previous=&program["architectureLimits"];let next=widened(previous)?;
    let sources=data["artworkCorpusTrainingProfiles"].as_object().filter(|m|!m.is_empty()).ok_or("E_MODEL: actual source image topology catalog")?;
    for row in sources.values(){for field in FIELDS{
        let base=row["imageProfile"]["architectureLimits"][field].as_u64().filter(|v|*v>0).ok_or("E_MODEL: actual signed base topology")?;
        if base>previous[field].as_u64().unwrap_or(0){return Err("E_MODEL: image source exceeded previous enrollment".into());}
    }}
    let mut next_record=program_record.clone();next_record["payload"]["architectureLimits"]=next;
    Ok(next_record)
}

pub(crate) fn refs(reader:&Reader,table:&str,b:&mut Budget<'_>)->Result<BTreeMap<Vec<u8>,Digest>>{
    let map=MerkleMap{root:reader.manifest().manifest.semantic_roots.get(table).copied()};
    let memory=b.limits.memory_bytes;let maximum=usize::try_from(b.limits.work.saturating_sub(b.work))?;
    let cancel=b.cancellation();let store=reader.checked(|reference|{b.charge(reference.raw_bytes.div_ceil(64)+1,reference.raw_bytes)?;Ok(memory)},cancel);
    reader.verify_semantic_index(table,&store,maximum,usize::try_from(memory)?,cancel)?;
    let mut result=BTreeMap::new();let mut cursor=None;
    loop{
        let page=map.range(&store,&[],None,cursor.as_ref(),128,maximum,cancel)?;
        for(key,value)in page.entries{
            if (result.len()as u64).checked_mul(192).is_none_or(|v|v>memory/8)||result.insert(key,value).is_some(){
                return Err("E_RESOURCE_EXHAUSTED: exact source semantic roster".into());
            }
        }
        let Some(next)=page.next else{break};cursor=Some(next);
    }
    Ok(result)
}
pub(crate) fn record(reader:&Reader,hash:Digest,kind:ChunkKind,b:&mut Budget<'_>)->Result<Value>{
    let reference=reader.reference(hash)?;b.charge(reference.raw_bytes.div_ceil(64)+1,reference.raw_bytes)?;
    let chunk=reader.get_bounded(hash,b.limits.memory_bytes,b.cancellation())?;reference.verify(&chunk)?;
    if chunk.kind!=kind{return Err("E_INTEGRITY: actual source semantic record kind".into());}
    decode_projection(&chunk.bytes,b.limits.memory_bytes)
}
pub(crate) fn native_hash(value:&Value,kind:ChunkKind,b:&mut Budget<'_>)->Result<Digest>{
    let bytes=crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?;
    b.charge(bytes.div_ceil(16)+1,0)?;
    Ok(Digest::chunk(kind,&cbor::encode(&native_value(value)?,Default::default())?))
}
pub(crate) fn closure(reader:&Reader,digest:Digest,b:&mut Budget<'_>)->Result<Closure>{
    let reference=reader.reference(digest)?;b.charge(reference.raw_bytes.div_ceil(64)+1,reference.raw_bytes)?;
    let chunk=reader.get_bounded(digest,b.limits.memory_bytes,b.cancellation())?;reference.verify(&chunk)?;
    if chunk.kind!=ChunkKind::CLOSURE{return Err("E_INTEGRITY: actual source closure descriptor".into());}
    Closure::from_bytes_bounded(&chunk.bytes,b.limits.memory_bytes)
}
struct Patch{
    profile:String,program_id:SemanticId,old_program:Digest,new_program:Value,new_program_hash:Digest,marker:Value
}
fn patch(old:&Reader,b:&mut Budget<'_>)->Result<Patch>{
    let manifest=&old.manifest().manifest;
    let profile=match manifest.profile{Some(Profile::Executable(n @ (1|2)))=>format!("E{n:02}"),_=>return Err("E_SCOPE: standalone image source enrollment only".into())};
    if old.authority()!=AuthorityState::Authorized||old.manifest().signatures.len()!=1||!manifest.validation_receipts.is_empty(){
        return Err("E_AUTHORITY: exact authorized untrained image source required".into());
    }
    let discovery=projection(&manifest.discovery)?;
    if discovery["standaloneImageSeed"]["schema"]!="asterion.standalone-image-training-source/1"||
        discovery["standaloneImageSeed"]["profile"]!=profile||discovery.get("imageEnrollmentSuccessor").is_some(){
        return Err("E_MODEL: exact independent old image source discovery".into());
    }
    let profile_id=manifest.exports.get("asterion.profile").ok_or("E_MODEL: actual source profile export")?.object;
    let mechanism_id=manifest.exports.get(OP).ok_or("E_MODEL: actual image acquisition export")?.object;
    let objects=refs(old,"objects",b)?;
    let old_profile=*objects.get(&profile_id.key().to_vec()).ok_or("E_MODEL: actual source profile record")?;
    let old_mechanism=*refs(old,"mechanisms",b)?.get(&mechanism_id.key().to_vec()).ok_or("E_MODEL: actual source enrollment mechanism record")?;
    let before=record(old,old_profile,ChunkKind::OBJECT,b)?;let mechanism=record(old,old_mechanism,ChunkKind::MECHANISM,b)?;
    if before["id"]!=profile_id.to_string(){return Err("E_INTEGRITY: actual image source profile identity".into());}
    let program_id:SemanticId=operative::field(&mechanism["payload"],"program")?.parse()?;
    if program_id.namespace!=manifest.namespace{return Err("E_SCOPE: actual independent image source program".into());}
    let old_program=*objects.get(&program_id.key().to_vec()).ok_or("E_MODEL: actual image acquisition program record")?;
    let program=record(old,old_program,ChunkKind::OBJECT,b)?;
    let new_program=patch_records(&profile,&before,&mechanism_id.to_string(),&mechanism,&program_id.to_string(),&program)?;
    let new_program_hash=native_hash(&new_program,ChunkKind::OBJECT,b)?;
    let marker=json!({"schema":SCHEMA,"profile":profile,"parentRevision":old.revision().to_string(),
        "parentManifestChunk":old.commit().manifest_digest.to_string(),
        "profileRecord":old_profile.to_string(),"mechanismRecord":old_mechanism.to_string(),
        "oldEnrollmentRecord":old_program.to_string(),"newEnrollmentRecord":new_program_hash.to_string(),
        "oldLimits":program["payload"]["architectureLimits"],"newLimits":new_program["payload"]["architectureLimits"],
        "sourceTopologyUnchanged":true,"numericalAllocation":false,"checkpointTransferred":false});
    Ok(Patch{profile,program_id,old_program,new_program,new_program_hash,marker})
}

pub(crate) fn protected_manifest(before:&neutral::identity::RevisionManifest,after:&neutral::identity::RevisionManifest)->bool{
    before.namespace==after.namespace&&before.genesis==after.genesis&&before.profile==after.profile&&
        before.type_root==after.type_root&&before.contract_root==after.contract_root&&before.owned_roots==after.owned_roots&&
        before.evidence_roots==after.evidence_roots&&before.dependencies==after.dependencies&&before.validation_receipts.is_empty()&&
        after.validation_receipts.is_empty()&&before.semantic_roots.keys().eq(after.semantic_roots.keys())&&
        before.exports.keys().eq(after.exports.keys())
}
/// Verify actual trusted previous and current Reader snapshots. This is the
/// only source equivalence proof consumers may use; a caller-provided digest
/// or signed discovery marker alone never authorizes numerical inheritance.
pub(crate) fn validate(old:&Reader,new:&Reader,b:&mut Budget<'_>)->Result<Value>{
    let resident=old.resident_bytes()?.checked_add(new.resident_bytes()?).ok_or("E_LIMIT: retained image source lineage")?;
    let available=b.limits.memory_bytes.checked_sub(resident).filter(|v|*v>=1<<20).ok_or("E_RESOURCE_EXHAUSTED: actual old and new image source readers")?;
    b.with_memory_cap(available,|b|{
        let p=patch(old,b)?;let a=&old.manifest().manifest;let z=&new.manifest().manifest;
        let old_sig=&old.manifest().signatures[0];let signatures=&new.manifest().signatures;
        if new.authority()!=AuthorityState::Authorized||signatures.len()!=1||signatures[0].key!=old_sig.key||
            signatures[0].scope!=old_sig.scope||z.parents!=vec![old.revision()]||!protected_manifest(a,z){
            return Err("E_PERMISSION: direct independently authorized unchanged source identity and scope".into());
        }
        let mut discovery=projection(&a.discovery)?;
        discovery["imageEnrollmentSuccessor"]=p.marker.clone();
        if cbor::encode(&native_value(&discovery)?,Default::default())?!=cbor::encode(&z.discovery,Default::default())?{return Err("E_INTEGRITY: exact image source enrollment discovery delta".into());}
        for table in a.semantic_roots.keys(){
            if table!="objects"{
                if a.semantic_roots[table]!=z.semantic_roots[table]{return Err("E_INTEGRITY: image enrollment changed unrelated semantic table".into());}
                continue
            }
            let mut expected=refs(old,table,b)?;
            if expected.insert(p.program_id.key().to_vec(),p.new_program_hash).is_none()||expected!=refs(new,table,b)?{
                return Err("E_INTEGRITY: image enrollment changed more than the exact one source program record".into());
            }
        }
        let new_program=record(new,p.new_program_hash,ChunkKind::OBJECT,b)?;
        if new_program!=p.new_program{return Err("E_INTEGRITY: actual enrollment-only source program differs".into());}
        let replacements=BTreeMap::from([(p.old_program,new.reference(p.new_program_hash)?)]);
        for(name,export)in &a.exports{
            b.branch()?;let next=&z.exports[name];
            if export.object!=next.object||export.contract!=next.contract||export.policy!=next.policy{
                return Err("E_INTEGRITY: image enrollment changed source export authority".into());
            }
            let mut expected=closure(old,export.closure,b)?;
            if expected.operation!=*name{return Err("E_INTEGRITY: original image source closure operation".into());}
            for edge in &mut expected.roots{if let Some(replacement)=replacements.get(&edge.target.digest){edge.target=*replacement;}}
            let actual=closure(new,next.closure,b)?;
            if Digest::chunk(ChunkKind::CLOSURE,&expected.bytes()?)!=next.closure||actual.bytes()?!=expected.bytes()?{
                return Err("E_INTEGRITY: image enrollment source closure gained, lost or redirected unrelated evidence".into());
            }
        }
        // Signed equal hashes alone cannot authorize an unavailable
        // operational source. Reopen all actual required source bytes under
        // the same metered read/work grant; neither file contains a learned
        // bank, and no numerical journal is touched here.
        for reader in [old,new]{
            let memory=b.limits.memory_bytes/2;
            let policy=neutral::closure::Limits{chunks:usize::try_from((memory/256).max(1))?,
                bytes:b.limits.read_bytes.saturating_sub(b.read_bytes),include_replay:true,memory_bytes:memory,..Default::default()};
            crate::native_storage::plan(reader,&reader.manifest().manifest.required_roots(true),policy,b)?;
        }
        Ok(json!({"schema":"asterion.verified-image-source-enrollment/1","profile":p.profile,
            "namespace":a.namespace.to_string(),"parentRevision":old.revision().to_string(),"successorRevision":new.revision().to_string(),
            "parentManifestChunk":old.commit().manifest_digest.to_string(),"successorManifestChunk":new.commit().manifest_digest.to_string(),
            "enrollment":p.marker,"actualSourceTopologyUnchanged":true,"checkpointTransferred":false}))
    })
}
/// Host-only candidate construction plan. Existing file remains untouched:
/// generic staging materializes the exact old revision into a private
/// scratch file, appends the sole source program change, then independently verifies it.
pub(crate) fn stage_plan(q:&Value,b:&mut Budget<'_>)->Result<Value>{
    if q["construct"]!=true||q["edit"]!=true||q["standaloneImageEnrollmentSuccessor"]!=true||
        q.as_object().is_none_or(|m|m.keys().any(|k|!matches!(k.as_str(),
            "construct"|"edit"|"standaloneImageEnrollmentSuccessor"|"namespace"|"profile"|"baseFile"|"expectedRevision"|
            "path"|"stagingPath"|"maximumCandidateBytes"|"budget"|"trustedKeys"|"revokedKeys"|"minimumEpochs"|"signingKeyFile"|"authorityEpoch"))){
        return Err("E_PERMISSION: exact host image source enrollment succession request".into());
    }
    let trust=crate::native_construct::trust(q)?;
    let old=crate::native_open::reader(std::path::Path::new(operative::field(q,"baseFile")?),crate::native_storage::limits(b.limits.memory_bytes)?,
        Some(operative::field(q,"expectedRevision")?.parse()?),Some(&trust),b)?;
    if old.manifest().manifest.namespace.to_string()!=operative::field(q,"namespace")?||old.manifest().manifest.profile.map(|v|v.to_string()).as_deref()!=q["profile"].as_str(){
        return Err("E_PERMISSION: exact source enrollment parent namespace and profile".into());
    }
    let available=b.limits.memory_bytes.checked_sub(old.resident_bytes()?).filter(|v|*v>=1<<20).ok_or("E_RESOURCE_EXHAUSTED: actual source enrollment parent reader")?;
    b.with_memory_cap(available,|b|{
        let p=patch(&old,b)?;let before=&old.manifest().manifest;
        let mut exports=Map::new();
        // Preserve exact exports that have no changed byte; rebuild only
        // closures that point to the replaced source program.
        for(name,export)in &before.exports{
            b.branch()?;let original=closure(&old,export.closure,b)?;
            if !original.roots.iter().any(|e|e.target.digest==p.old_program){continue}
            if original.operation!=*name||original.roots.iter().any(|e|e.scope!=*name||e.class!=neutral::identity::DependencyClass::Operative){
                return Err("E_MODEL: source enrollment export closure is not the ordinary exact operative source".into());
            }
            let roots=original.roots.iter().map(|edge|->Result<Value>{
                if edge.target.digest==p.old_program{Ok(json!({"table":"objects","id":p.program_id.to_string()}))}
                else{projection(&edge.target.value())}
            }).collect::<Result<Vec<_>>>()?;
            exports.insert(name.clone(),json!({"object":export.object.to_string(),"contract":export.contract.to_string(),
                "policy":projection(&export.policy)?,"closureRoots":roots}));
        }
        if !exports.contains_key("asterion.profile")||!exports.contains_key(OP){return Err("E_MODEL: actual source enrollment closures must retain changed enrollment program".into());}
        let mut discovery=projection(&before.discovery)?;discovery["imageEnrollmentSuccessor"]=p.marker;
        let mut prepared=q.clone();
        prepared.as_object_mut().unwrap().remove("standaloneImageEnrollmentSuccessor");
        prepared["imageEnrollmentCandidate"]=json!(true);
        prepared["authorityEpoch"]=json!(old.manifest().signatures[0].scope.epoch);
        prepared["records"]=json!({"objects":{(p.program_id.to_string()):p.new_program},"mechanisms":{},"assertions":{},"relations":{}});
        prepared["chunks"]=json!([]);prepared["exports"]=Value::Object(exports);prepared["discovery"]=discovery;
        Ok(prepared)
    })
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn exact_legacy_enrollment_patch_changes_only_the_program_offer()->Result<()>{
        let seeds:Value=serde_json::from_reader(flate2::read::GzDecoder::new(include_bytes!("image_training_seeds.json.gz").as_slice()))?;
        for profile in ["E01","E02"]{
            let seed=&seeds[profile];let architecture=seed["architecture"].as_str().unwrap();
            let mut payload=seed["programs"].as_array().unwrap().iter().find(|r|r["kernel"]=="tensor.acquire").unwrap()["program"].clone();
            payload["architectureLimits"]=seed["imageProfile"]["architectureLimits"].clone();
            let namespace="12345678-1234-4234-8234-123456789abc";
            let mechanism_id=format!("{namespace}:12345678-1234-4234-8234-123456789abd");
            let program_id=format!("{namespace}:12345678-1234-4234-8234-123456789abe");
            let profile_record=json!({"kind":"Object","type":"asterion:profile","payload":{"operations":{(OP):mechanism_id},
                "data":{"domain":profile,"ownedModelState":"untrained-source",
                    "standaloneImageSeed":{"schema":"asterion.standalone-image-training-source/1","profile":profile},
                    "nativeAcquisitionOperations":{(OP):{"mechanism":mechanism_id,"program":program_id,"source":"owned-architecture-corpus",
                        "derivatives":[profile],"canonicalWrite":false,"independentReleaseRequired":true}},
                    "architectureProviderOperations":{(profile):[architecture]},
                    "artworkCorpusTrainingProfiles":{(architecture):{"imageProfile":seed["imageProfile"]}}}}});
            let mechanism=json!({"id":mechanism_id,"kind":"Mechanism","type":"owned:program-closure","payload":{"program":program_id,
                "acquisitionGrantRequired":true,"effects":["candidate:parameters"]}});
            let old=json!({"id":program_id,"kind":"Object","type":"owned:tensor-program","payload":payload});
            let next=patch_records(profile,&profile_record,&mechanism_id,&mechanism,&program_id,&old)?;
            let mut expected=old.clone();expected["payload"]["architectureLimits"]=json!({"maximum_nodes":OFFER,"maximum_parameters":OFFER,
                "maximum_tensor_elements":OFFER,"maximum_total_elements":OFFER});
            assert_eq!(next,expected);
            assert!(patch_records(profile,&profile_record,&mechanism_id,&mechanism,&program_id,&next).is_err());
            let mut tampered=old.clone();tampered["payload"]["canonicalWrite"]=json!(true);
            assert!(patch_records(profile,&profile_record,&mechanism_id,&mechanism,&program_id,&tampered).is_err());
        }
        Ok(())
    }
}
