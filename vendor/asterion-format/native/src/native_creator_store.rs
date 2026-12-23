//! Actual private neutral files and exact-byte publication for native E09.
//! The file-owned producer supplies semantic state and bytes. Destinations,
//! keys, CAS and storage grants come only from the opening host capability.
use super::*;
use neutral::identity::{DependencyPin,DependencyClass,Export,RevisionManifest};
use neutral::closure::{Closure,Edge};
use sha2::{Digest as HashDigest,Sha256};
use std::io::{Read,Seek,SeekFrom,Write};
use fs2::FileExt;

struct PrivateStagingPath(PathBuf);
impl Drop for PrivateStagingPath{fn drop(&mut self){let _=std::fs::remove_file(&self.0);}}

fn discard_interrupted_staging(work:&Work,pin:&str,b:&mut Budget<'_>)->Result<()>{
    let prefix=format!("staging-{pin}-");let mut entries=0u64;
    for entry in std::fs::read_dir(&work.root)?{
        b.charge(1,0)?;entries+=1;if entries>100_000{return Err("E_RESOURCE_EXHAUSTED: actual private construction directory frontier".into());}
        let entry=entry?;let name=entry.file_name();let Some(name)=name.to_str()else{continue;};
        if let Some(suffix)=name.strip_prefix(&prefix){
            NamespaceId::from_str(suffix)?;
            if !entry.file_type()?.is_file(){return Err("E_PERMISSION: unexpected private construction staging object".into());}
            // Only unpublished, job-bound interrupted scratch paths can be
            // removed. Completed signed candidate and journal files remain.
            std::fs::remove_file(entry.path())?;
        }
    }Ok(())
}

fn kind(table:&str)->Result<ChunkKind>{match table{
    "objects"=>Ok(ChunkKind::OBJECT),"assertions"=>Ok(ChunkKind::ASSERTION),
    "relations"=>Ok(ChunkKind::RELATION),"mechanisms"=>Ok(ChunkKind::MECHANISM),_=>Err("E_TYPE: actual native foundation table".into())}}
pub(super) fn references(value:&Value,pending:&mut BTreeSet<String>,remaining:&mut usize)->Result<()>{
    *remaining=remaining.checked_sub(1).ok_or("E_RESOURCE_EXHAUSTED: actual construction reference scan")?;
    match value{
        Value::String(value)=>{if SemanticId::from_str(value).is_ok(){pending.insert(value.clone());}},
        Value::Array(values)=>for value in values{references(value,pending,remaining)?;},
        Value::Object(values)=>for value in values.values(){references(value,pending,remaining)?;},_=>{}
    }Ok(())
}

#[cfg(test)]mod future_publication_bytes{
    use super::*;
    #[test]fn only_the_reached_consumer_gets_its_specialist_resource_roots(){
        let bindings=json!({"shape":{"mesh":{"bytes":800}},"speech":{"audio":{"bytes":100}}});
        let mechanism=json!({"kind":"Mechanism"});
        assert!(specialist_roots_for(&bindings,"shape",&mechanism).unwrap().unwrap().contains_key("mesh"));
        assert!(!specialist_roots_for(&bindings,"shape",&mechanism).unwrap().unwrap().contains_key("audio"));
        assert!(specialist_roots_for(&bindings,"shared-metadata",&json!({"kind":"Object"})).unwrap().is_none());
        assert!(specialist_roots_for(&bindings,"shape",&json!({"kind":"Object"})).is_err());
    }
    #[test]fn no_placeholder_exception_is_private_and_exactly_one_missing_clinical_singleton(){
        use crate::native_construct::missing_only_clinical;
        let mut admission=json!({"profile":"K01","state":"incomplete",
            "failures":[{"role":"character.clinical","code":"E_CARDINALITY","count":0}]});
        assert!(missing_only_clinical(&admission));
        admission["failures"][0]["count"]=json!(2);assert!(!missing_only_clinical(&admission));
        admission["failures"][0]["count"]=json!(0);admission["profile"]=json!("E01");
        assert!(!missing_only_clinical(&admission));
        admission["profile"]=json!("K01");
        admission["failures"].as_array_mut().unwrap().push(json!({"code":"E_MISSING_OBJECT"}));
        assert!(!missing_only_clinical(&admission));
    }
    #[test]fn matching_profile_object_does_not_authorize_replacing_character_identity(){
        let profile=json!({"data":{"character":{"identity":{"canonicalForm":"CH000042"}}}});
        assert!(require_character_identity(&profile,"CH000042").is_ok());
        assert!(require_character_identity(&profile,"CH000043").is_err());
        assert!(require_character_identity(&json!({"data":{"character":{}}}),"CH000042").is_err());
        let local=json!({"data":{"character":{"identity":{"canonicalForm":"local new character"}}}});
        assert!(require_character_identity(&local,"local new character").is_ok());
    }
    #[test]fn missing_new_evidence_cannot_erase_actual_retained_character_voice(){
        let prior=json!({"content":{"character.voice.samples":["actual-recording"],"character.voice.mechanisms":["actual-law"]},"operations":{"character.voice":"actual-law"}});
        let missing=json!({"content":{"character.voice.samples":[],"character.voice.mechanisms":[]},"operations":{}});
        assert!(preserve_observed_voice(&prior,&missing).is_err());
        assert!(preserve_observed_voice(&prior,&prior).is_ok());
    }
    #[test]fn exact_publication_recovery_hashes_the_existing_exclusively_locked_descriptor(){
        let temporary=tempfile::tempdir().unwrap();let path=temporary.path().join("actual-candidate");
        std::fs::write(&path,b"actual signed candidate bytes would be read here").unwrap();
        let mut file=std::fs::OpenOptions::new().read(true).write(true).open(&path).unwrap();FileExt::try_lock_exclusive(&file).unwrap();
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(Limits::default(),&cancel);
        let(hash,size)=digest_locked_file(&mut file,4096,&mut budget).unwrap();
        assert_eq!(hash,format!("{:x}",Sha256::digest(b"actual signed candidate bytes would be read here")));
        assert_eq!(size,file.metadata().unwrap().len());assert_eq!(budget.read_bytes,size+1);
        assert!(digest_locked_file(&mut file,size-1,&mut budget).is_err());
    }
}
pub(super) fn record(store:&impl ChunkRead,manifest:&RevisionManifest,id:&str,memory:u64)->Result<(String,Value,Digest)>{
    let semantic=SemanticId::from_str(id)?;
    if semantic.namespace!=manifest.namespace{return Err("E_SCOPE: actual candidate record owner".into());}
    let mut found=None;
    for(table,root)in &manifest.semantic_roots{
        if let Some(hash)=(MerkleMap{root:Some(*root)}).get(store,&semantic.key())?{
            if found.is_some(){return Err("E_IDENTITY: semantic identity occurs in multiple candidate tables".into());}
            let chunk=store.get(hash)?;
            if chunk.kind!=kind(table)?{return Err("E_INTEGRITY: actual candidate foundation kind".into());}
            let value=decode_projection(&chunk.bytes,memory)?;
            if value["id"]!=id{return Err("E_INTEGRITY: actual candidate semantic identity".into());}
            found=Some((table.clone(),value,hash));
        }
    }found.ok_or_else(||"E_INCOMPLETE: actual candidate semantic dependency absent".into())
}
fn roots(value:&Value)->Result<BTreeSet<Digest>>{
    if value.is_null(){return Ok(BTreeSet::new());}
    value.as_array().ok_or("E_TYPE: actual candidate chunk roots")?.iter()
        .map(|value|value.as_str().ok_or_else(||"E_TYPE: actual candidate root digest".into()).and_then(Digest::from_str)).collect()
}
pub(crate) fn preserve_observed_voice(previous:&Value,next:&Value)->Result<()>{
    for role in ["character.voice.samples","character.voice.mechanisms"]{
        if previous["content"][role].as_array().is_some_and(|rows|!rows.is_empty())&&next["content"][role].as_array().is_none_or(Vec::is_empty){
            return Err("E_PENDING: new vocal evidence is incomplete; actual prior playable and operative voice must be retained through its signed closure before enrichment".into());
        }
    }
    if previous["operations"]["character.voice"].is_string()&&!next["operations"]["character.voice"].is_string(){
        return Err("E_PENDING: missing new vocal evidence cannot remove an actual prior Character-owned voice operation".into());
    }
    Ok(())
}
fn encode(value:&Value,memory:u64)->Result<Vec<u8>>{
    if crate::native_program::value_bytes(value,memory,0)?>memory/4{return Err("E_RESOURCE_EXHAUSTED: candidate record encoding workspace".into());}
    let native=native_value(value)?;
    let limits=cbor::Limits{bytes:usize::try_from(memory/8)?.min(64<<20),items:usize::try_from(memory/256)?.min(1_000_000),depth:128};
    cbor::encode(&native,limits)
}

pub(in crate::native_session) fn digest_file(path:&Path,maximum:u64,b:&mut Budget<'_>)->Result<(String,u64)>{
    b.check()?;let mut file=std::fs::File::open(path)?;FileExt::try_lock_shared(&file)?;
    digest_locked_file(&mut file,maximum,b)
}
fn digest_locked_file(file:&mut std::fs::File,maximum:u64,b:&mut Budget<'_>)->Result<(String,u64)>{
    b.check()?;file.seek(SeekFrom::Start(0))?;
    let size=file.metadata()?.len();if size>maximum{return Err("E_RESOURCE_EXHAUSTED: actual Creator file extent".into());}
    let mut hash=Sha256::new();let mut offset=0u64;let mut block=[0u8;65536];
    while offset<size{
        let count=usize::try_from((size-offset).min(block.len()as u64))?;b.charge(count as u64,count as u64)?;
        file.read_exact(&mut block[..count])?;hash.update(&block[..count]);offset+=count as u64;
    }
    b.charge(1,1)?;let mut extra=[0u8;1];if file.read(&mut extra)?!=0{return Err("E_CONFLICT: actual Creator file grew while inspected".into());}
    Ok((format!("{:x}",hash.finalize()),size))
}

fn copy_prefix(source:&Path,target:&Path,size:u64,work:&Work,b:&mut Budget<'_>)->Result<()>{
    work.admit_growth(size,b)?;let mut input=std::fs::File::open(source)?;FileExt::try_lock_shared(&input)?;
    if input.metadata()?.len()<size{return Err("E_STALE: retained target history is truncated".into());}
    let mut output=std::fs::OpenOptions::new().write(true).create_new(true).open(target)?;
    let mut offset=0u64;let mut block=[0u8;65536];
    while offset<size{
        let count=usize::try_from((size-offset).min(block.len()as u64))?;b.charge(count as u64,count as u64)?;
        input.read_exact(&mut block[..count])?;input_store::retain_output(b,count as u64)?;
        output.write_all(&block[..count])?;offset+=count as u64;
    }output.sync_all()?;Ok(())
}

pub(in crate::native_session) fn owner_key(target:&Value,trust:&TrustedKeys,b:&mut Budget<'_>)->Result<ed25519_dalek::SigningKey>{
    let namespace=NamespaceId::from_str(operative::field(target,"namespace")?)?;
    b.charge(100_000,33)?;let mut raw=Vec::new();std::fs::File::open(operative::field(target,"signingKeyFile")?)?.take(33).read_to_end(&mut raw)?;
    if raw.len()!=32{raw.fill(0);return Err("E_AUTHORITY: exact native target signing capability".into());}
    let key=ed25519_dalek::SigningKey::from_bytes(raw.as_slice().try_into()?);raw.fill(0);
    if trust.revoked.contains(&key.verifying_key().to_bytes())||!trust.keys.get(&namespace).is_some_and(|keys|keys.contains(&key.verifying_key().to_bytes())){
        return Err("E_AUTHORITY: explicitly granted target owner key is not currently trusted".into());
    }Ok(key)
}

fn chunk_bytes(descriptor:&Value,work:&Work,maximum:u64,b:&mut Budget<'_>)->Result<Vec<u8>>{
    if descriptor.get("path").is_some()||descriptor.get("hostMaterialized").is_some(){return Err("E_PERMISSION: producer cannot supply an ambient materialization path".into());}
    let bytes=if let Some(span)=descriptor.get("acquisitionCandidateSpan"){
        let digest=operative::field(span,"nativeDigest")?;Digest::from_str(digest)?;
        let length=span["bytes"].as_u64().filter(|length|*length<=maximum).ok_or("E_RESOURCE_EXHAUSTED: exact private candidate span")?;
        let path=work.root.join(format!("candidate-span-{digest}"));let mut file=std::fs::File::open(path)?;
        if file.metadata()?.len()!=length{return Err("E_STALE: retained actual candidate span extent".into());}
        b.charge(length+1,length+1)?;let mut bytes=Vec::new();bytes.try_reserve_exact(usize::try_from(length)?)?;(&mut file).take(length+1).read_to_end(&mut bytes)?;
        if bytes.len()as u64!=length||format!("{:x}",Sha256::digest(&bytes))!=operative::field(span,"sha256")?||
            Digest::chunk(ChunkKind::NATIVE,&bytes).to_string()!=digest{return Err("E_INTEGRITY: actual retained construction span changed".into());}bytes
    }else{
        let values=descriptor["bytes"].get("nativeBytes").unwrap_or(&descriptor["bytes"]).as_array().ok_or("E_TYPE: emitted native closure bytes")?;
        if values.len()as u64>maximum{return Err("E_RESOURCE_EXHAUSTED: emitted native closure chunk".into());}
        b.charge(values.len()as u64,0)?;let mut bytes=Vec::new();bytes.try_reserve_exact(values.len())?;
        for value in values{bytes.push(u8::try_from(value.as_u64().ok_or("E_TYPE: actual native octet")?)?);}bytes
    };
    if descriptor.get("expectedSha256").is_some_and(|expected|expected!=&format!("{:x}",Sha256::digest(&bytes))){
        return Err("E_INTEGRITY: actual emitted closure SHA-256".into());
    }Ok(bytes)
}

/// Identity in the signed K01 operative profile is independent of the file
/// namespace and its immutable profile object. Keeping the same object ID
/// is insufficient to preserve an existing CH association.
pub(in crate::native_session) fn require_character_identity(payload:&Value,expected:&str)->Result<()>{
    if expected.is_empty()||payload["data"]["character"]["identity"]["canonicalForm"].as_str()!=Some(expected){
        return Err("E_IDENTITY: actual K01 profile differs from its fixed Creator target identity".into());
    }
    Ok(())
}
fn require_signed_character_identity(reader:&Reader,request:&Value,memory:u64,b:&mut Budget<'_>)->Result<()>{
    if request["derivative"]!="K01"{return Ok(());}
    if reader.manifest().manifest.profile!=Some(Profile::Knowledge(1)){
        return Err("E_IDENTITY: actual signed Character target is not K01".into());
    }
    let manifest=&reader.manifest().manifest;
    let profile=manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: signed K01 profile export")?.object.to_string();
    let cancel=b.cancellation();
    let store=reader.checked(|reference|{b.charge(reference.raw_bytes.div_ceil(32)+1,reference.raw_bytes)?;Ok(memory)},cancel);
    let(_,row,_)=record(&store,manifest,&profile,memory)?;
    if row["type"]!="asterion:profile"{return Err("E_INTEGRITY: signed K01 export does not identify an operative profile".into());}
    require_character_identity(&row["payload"],operative::field(request,"identity")?)
}

fn specialist_roots_for<'a>(bindings:&'a Value,id:&str,record:&Value)->Result<Option<&'a serde_json::Map<String,Value>>>{
    let Some(roots)=bindings.get(id)else{return Ok(None);};
    if record["kind"]!="Mechanism"{
        return Err("E_INTEGRITY: specialist resource roots require their actual consuming mechanism".into());
    }
    Ok(Some(roots.as_object().ok_or("E_TYPE: actual specialist closure bindings")?))
}

/// The first drawing needs a real signed source before its private E01
/// clip can be issued. Never invent a placeholder or accept a producer's
/// own claim that a missing clinical role is complete.
pub(super) fn initial_clinical_source(configuration:&Value,state:&Value,target:&Value,b:&mut Budget<'_>)->Result<bool>{
    let native=&state["native"];
    if native["discovery"].get("privateClinicalDraft").is_some(){
        return Err("E_PERMISSION: reserved private clinical discovery entry".into());
    }
    let role=&native["content"]["character.clinical"];
    if native["derivative"]!="K01"||!(role.is_null()||role.as_array().is_some_and(Vec::is_empty))||
        configuration["privateClinicalStudyGrant"]!=true||configuration["privateClinicalPanelStageGrant"]!=true||
        !target["expectedRevision"].is_null()||state["request"]["mode"]!="reconstruction"{return Ok(false);}
    let fit=&state["fitting"]["fittedKnowledge"]["character.measuredMetricSurface"]["value"];
    let actual=&fit["editableSemanticObservation"];
    let registration=&native["data"]["creatorClinicalObservation"];
    let preview=&native["data"]["creatorEditableBodyPreview"];
    let body=&fit["hiddenEditableBodyAttachment"]["completion"]["diagnostics"]["independentBodyCompletionCandidate"]["editableBody"];
    let report=&native["records"]["objects"][operative::field(registration,"object")?];
    let mesh=&native["records"]["objects"][operative::field(preview,"object")?];
    let cameras=&report["payload"]["creatorClinicalCameras"];
    let read="character.surface.read-unaccepted-clinical-morphology";
    let observe="character.surface.observe-private-clinical-landmark";
    let extent=crate::native_program::value_bytes(&report["payload"],b.limits.memory_bytes,0)?;
    let memory=extent.checked_add(crate::native_program::value_bytes(&mesh["payload"],b.limits.memory_bytes,0)?)
        .ok_or("E_LIMIT: fitted Character clinical binding")?;
    b.charge(memory.max(1),0)?;
    if registration["schema"]!="asterion.creator-unaccepted-clinical-morphology/1"||registration["operation"]!=read||
        registration["state"]!="original-bound-editable-semantics-unaccepted"||registration["state"]!=actual["state"]||
        registration["officialCharacterRepresentation"]!=false||registration["empiricalAcceptance"]!=false||
        actual["retainedCanonicalSemantics"]!=false||actual["empiricalAcceptance"]!=false||
        preview["state"]!="unaccepted-editable-native-body-preview"||preview["canonicalMutation"]!=false||
        preview["officialCharacterRepresentation"]!=false||preview["empiricalAcceptance"]!=false||
        fit["hiddenEditableBodyAttachment"]["state"]!="editable-hidden-body-attachment-unaccepted"||
        body["state"]!="editable-original-bound-inferred-native-body"||body["claimsWholeBodyCoverage"]!=false||
        actual["editableBodyDigest"]!=preview["editableBodyDigest"]||body["editableDigest"]!=preview["editableBodyDigest"]||
        mesh["type"]!="native:representation"||mesh["payload"]!=body["asset"]||
        report["type"]!="character:unaccepted-original-semantic-observation"||report["payload"]!=actual["report"]||
        cameras["schema"]!="asterion.native-clinical-camera-pair/1"||cameras["sourcePixelsIncluded"]!=false||
        cameras["anatomicalViewLabelsAsserted"]!=false||cameras["fit"]["capture"]==cameras["heldout"]["capture"]||
        ["fit","heldout"].iter().any(|key|cameras[*key]["capture"].as_str().is_none_or(str::is_empty)||
            cameras[*key]["projection"].as_array().is_none_or(|rows|rows.len()!=3))||
        [read,observe].iter().any(|op|!native["operations"][*op].is_string()||
            native["exports"][*op]["object"]!=native["operations"][*op]){
        return Err("E_EVIDENCE: first private clinical clip requires the actual retained fit, mesh and distinct camera observations".into());
    }
    for (field,domain,payload) in [(&registration["digest"],"K01-creator-unaccepted-clinical-observation/v1",&report["payload"]),
            (&preview["meshDigest"],"K01-creator-private-editable-preview/v1",&mesh["payload"])]{
        let hash=operative::digest_metered(domain,payload,&mut |work|{b.charge(work.max(1),0)?;b.check()})?;
        if field.as_str()!=Some(hash.as_str()){return Err("E_INTEGRITY: independently fitted clinical source digest".into());}
    }
    Ok(true)
}

/// Build the same four typed semantic maps used by ordinary construction.
/// InputWriter meters every Merkle, closure, signature and physical write.
fn build(writer:&mut input_store::InputWriter<'_,'_>,mut manifest:RevisionManifest,native:&Value,target:&Value,
    binding:&Value,identity:&str,specialist_roots:&Value,key:&ed25519_dalek::SigningKey,old:Option<&RevisionManifest>,memory:u64,cancel:&AtomicBool)->Result<SignedManifest>{
    let namespace=manifest.namespace;let profile=manifest.profile.ok_or("E_TYPE: actual derivative profile")?;
    manifest.parents=target["expectedRevision"].as_str().map(Digest::from_str).transpose()?.into_iter().collect();
    manifest.validation_receipts.clear();
    let tables=native["records"].as_object().ok_or("E_TYPE: actual four semantic tables")?;
    if tables.len()!=4||["objects","assertions","relations","mechanisms"].iter().any(|name|tables.get(*name).is_none_or(|value|!value.is_object())){
        return Err("E_TYPE: complete native candidate tables required".into());
    }
    let profile_id=operative::field(native,"profile_id")?;
    if native["records"]["objects"][profile_id]["type"]!="asterion:profile"||native["exports"]["asterion.profile"]["object"]!=profile_id||
        native["records"]["objects"][profile_id]["payload"]!=json!({"content":native["content"],"data":native["data"],"operations":native["operations"]}){
        return Err("E_INTEGRITY: candidate profile is not its actual full operative projection".into());
    }
    if profile==Profile::Knowledge(1){
        require_character_identity(&native["records"]["objects"][profile_id]["payload"],identity)?;
    }
    if let Some(previous)=old{
        crate::native_construct::deny_clinical_publication(previous)?;
        if previous.exports.get("asterion.profile").is_none_or(|export|export.object.to_string()!=profile_id){
            return Err("E_IDENTITY: enrichment cannot replace the existing independent profile identity".into());
        }
        if profile==Profile::Knowledge(1){
            let(_,prior,_)=record(writer,previous,profile_id,memory/4)?;
            require_character_identity(&prior["payload"],identity)?;
            preserve_observed_voice(&prior["payload"],native)?;
        }
    }
    let mut writes=BTreeSet::new();
    for table in ["objects","assertions","relations","mechanisms"]{
        let mut map=MerkleMap{root:manifest.semantic_roots.get(table).copied()};
        for(id,value)in tables[table].as_object().ok_or("E_TYPE: actual candidate table")?{
            writer.budget().charge(1,0)?;let semantic=SemanticId::from_str(id)?;
            if semantic.namespace!=namespace||value["id"]!=*id||value["kind"]!=match table{"objects"=>"Object","assertions"=>"Assertion","relations"=>"Relation",_=>"Mechanism"}||
                value["type"].as_str().is_none_or(str::is_empty)||value.get("payload").is_none()||value.get("authority").is_some_and(|authority|authority!=&namespace.to_string()){
                return Err("E_AUTHORITY: actual candidate identity, owner or foundation kind".into());
            }
            for(other,root)in &manifest.semantic_roots{if other!=table&&(MerkleMap{root:Some(*root)}).get(writer,&semantic.key())?.is_some(){
                return Err("E_IDENTITY: construction cannot change an existing foundation kind".into());
            }}
            let prior=map.get(writer,&semantic.key())?.map(|hash|->Result<Value>{let chunk=writer.get(hash)?;decode_projection(&chunk.bytes,memory/4)}).transpose()?;
            crate::canonical_catalog::preserve_semantic_identity(prior.as_ref(),value)?;
            if table=="objects"{
                if profile==Profile::Knowledge(7){crate::canonical_series::protect_generic_change(prior.as_ref(),value)?;}
                protect_operational_memory(prior.as_ref(),value)?;
            }
            let bytes=encode(value,memory)?;writer.budget().charge(bytes.len()as u64,0)?;
            let hash=writer.put(kind(table)?,&bytes)?;map=map.insert(writer,&semantic.key(),hash)?;
            if prior.as_ref()!=Some(value){writes.insert(id.clone());}
        }
        if let Some(root)=map.root{manifest.semantic_roots.insert(table.into(),root);}
    }
    if let Some(previous)=old{crate::canonical_catalog::synchronize_candidate_indexes(writer,previous,&mut manifest,&mut writes,memory)?;}
    for protected in target["preserve"].as_array().ok_or("E_PERMISSION: explicit retained source selector policy")?{
        let previous=old.ok_or("E_PERMISSION: retained selector needs an actual prior revision")?;
        let id=operative::field(protected,"id")?;let pointer=operative::field(protected,"pointer")?;
        let(_,before,_)=record(writer,previous,id,memory/4)?;let(_,after,_)=record(writer,&manifest,id,memory/4)?;
        if before.pointer(pointer).is_none()||before.pointer(pointer)!=after.pointer(pointer){return Err("E_PERMISSION: construction changed protected approved native content".into());}
    }
    let mut exports=native["exports"].as_object().ok_or("E_TYPE: actual candidate exports")?.clone();
    // The full-file constructor may submit only changed exports. Rebuild
    // retained semantic closures while retaining their nonsemantic roots and
    // exact policies, rather than silently dropping a usable prior operation.
    for(name,export)in &manifest.exports{if !exports.contains_key(name){
        let chunk=writer.get(export.closure)?;let previous=Closure::from_bytes_bounded(&chunk.bytes,memory/4)?;
        let roots=previous.roots.iter().filter(|edge|!matches!(edge.target.kind,ChunkKind::OBJECT|ChunkKind::ASSERTION|ChunkKind::RELATION|ChunkKind::MECHANISM))
            .map(|edge|projection(&edge.target.value())).collect::<Result<Vec<_>>>()?;
        exports.insert(name.clone(),json!({"object":export.object.to_string(),"contract":export.contract.to_string(),"closureRoots":roots,"policy":projection(&export.policy)?}));
    }}
    if crate::native_program::value_bytes(&Value::Object(exports.clone()),memory,0)?>memory/8{return Err("E_RESOURCE_EXHAUSTED: actual resulting export catalog".into());}
    for(name,descriptor)in &exports{
        writer.budget().branch()?;let object=SemanticId::from_str(operative::field(descriptor,"object")?)?;
        if object.namespace!=namespace{return Err("E_AUTHORITY: actual constructed export owner".into());}
        let mut pending=BTreeSet::from([object.to_string()]);let mut seen=BTreeSet::new();let mut edges=BTreeMap::new();
        if let Some(roots)=descriptor["closureRoots"].as_array(){for root in roots{
            if let Some(id)=root["id"].as_str(){pending.insert(id.to_owned());}
            else{let reference=ChunkRef::from_value(&native_value(root)?)?;reference.verify(&writer.get(reference.digest)?)?;edges.insert(reference.digest,reference);}
        }}
        while let Some(id)=pending.pop_first(){
            writer.budget().charge(1,0)?;if !seen.insert(id.clone()){continue;}
            if (seen.len()as u64+pending.len()as u64).checked_mul(512).is_none_or(|bytes|bytes>memory/8){return Err("E_RESOURCE_EXHAUSTED: candidate export dependency frontier".into());}
            if SemanticId::from_str(&id)?.namespace!=namespace{continue;}
            let(_,value,hash)=record(writer,&manifest,&id,memory/4)?;let chunk=writer.get(hash)?;
            edges.insert(hash,ChunkRef::from_chunk(&chunk));
            if let Some(roots)=specialist_roots_for(specialist_roots,&id,&value)?{
                for(pin,root)in roots{
                    writer.budget().branch()?;
                    let reference=ChunkRef::from_value(&native_value(root)?)?;
                    if reference.kind!=ChunkKind::NATIVE||reference.digest.to_string()!=*pin{
                        return Err("E_INTEGRITY: exact specialist resource binding digest or kind".into());
                    }
                    if !edges.contains_key(&reference.digest){
                        reference.verify(&writer.get(reference.digest)?)?;
                        edges.insert(reference.digest,reference);
                    }
                }
            }
            writer.budget().charge(crate::native_program::value_bytes(&value,memory/4,0)?.div_ceil(16)+1,0)?;
            references(&value,&mut pending,&mut usize::try_from(memory/128)?)?;
        }
        let contract=if let Some(hash)=descriptor["contract"].as_str(){Digest::from_str(hash)?}else{
            let contract:operative::contracts::Contract=serde_json::from_value(descriptor["contract"].clone())?;
            writer.put(ChunkKind::NATIVE,&encode(&serde_json::to_value(contract)?,memory)?)?
        };writer.get(contract)?;
        // Always derive the actual export closure from the resulting semantic
        // maps. A producer's claimed closure hash cannot omit changed bodies.
        let closure=Closure{operation:name.clone(),roots:edges.into_values().map(|target|Edge{target,class:DependencyClass::Operative,scope:name.clone()}).collect()};
        let closure=writer.put(ChunkKind::CLOSURE,&closure.bytes()?)?;
        manifest.exports.insert(name.clone(),Export{object,contract,closure,policy:native_value(&descriptor["policy"])?});
    }
    manifest.owned_roots.extend(roots(&native["ownedRoots"])?);manifest.evidence_roots.extend(roots(&native["evidenceRoots"])?);
    if !roots(&native["validationReceipts"])?.is_empty(){return Err("E_EVALUATION: producer cannot insert unadmitted current acceptance roots".into());}
    if let Some(dependencies)=native["dependencies"].as_array(){
        for dependency in dependencies{
            let pin=DependencyPin{namespace:operative::field(dependency,"namespace")?.parse()?,revision:operative::field(dependency,"revision")?.parse()?,
                manifest_chunk:operative::field(dependency,"manifestChunk")?.parse()?,class:DependencyClass::from_code(dependency["class"].as_u64().ok_or("E_TYPE: actual dependency class")?)?,policy:native_value(&dependency["policy"])?};
            if let Some(prior)=manifest.dependencies.iter().find(|prior|prior.namespace==pin.namespace&&prior.revision==pin.revision&&prior.class==pin.class){
                if prior.manifest_chunk!=pin.manifest_chunk||prior.policy!=pin.policy{return Err("E_PERMISSION: construction cannot replace an existing exact dependency policy or content pin".into());}
            }else{manifest.dependencies.push(pin);}
        }
    }
    if let Some(previous)=old{voice::verify_retention(writer,previous,&manifest,native,target,memory,cancel)?;}
    let mut discovery=if native["discovery"].is_object(){native["discovery"].clone()}else{json!({})};
    discovery["nativeCreatorBinding"]=binding.clone();
    if binding["privateClinicalDraft"]==true{
        discovery["privateClinicalDraft"]=json!({"schema":"asterion.private-clinical-draft/1",
            "slot":"character.clinical","phase":"awaiting-views","canonical":false});
    }
    manifest.discovery=native_value(&discovery)?;
    let(_,root,_)=record(writer,&manifest,profile_id,memory/4)?;let body=&root["payload"];
    let mut snapshot=json!({"profile":profile.to_string(),"namespace":namespace.to_string(),"revision":target["expectedRevision"],
        "content":body["content"],"data":body["data"],"operations":body["operations"],"objects":{},"assertions":{},"relations":[],"mechanisms":{},"resources":{}});
    if let Some(data)=body["data"].as_object(){for(key,value)in data{if snapshot.get(key).is_none(){snapshot[key]=value.clone();}}}
    let mut pending=BTreeSet::from([profile_id.to_owned()]);let mut seen=BTreeSet::new();let mut retained=0u64;
    while let Some(id)=pending.pop_first(){
        writer.budget().charge(1,0)?;if !seen.insert(id.clone())||SemanticId::from_str(&id)?.namespace!=namespace{continue;}
        let(table,value,_)=record(writer,&manifest,&id,memory/4)?;
        retained=retained.checked_add(crate::native_program::value_bytes(&value,memory/4,0)?).ok_or("E_LIMIT: actual profile admission retention")?;
        if retained>memory/8{return Err("E_RESOURCE_EXHAUSTED: actual profile admission workspace".into());}
        references(&value,&mut pending,&mut usize::try_from(memory/128)?)?;
        if value["payload"]["chunks"].is_array()&&value["payload"]["size"].is_u64(){snapshot["resources"][&id]=value["payload"].clone();}
        if table=="relations"{snapshot[&table].as_array_mut().ok_or("E_TYPE: actual relation admission")?.push(value);}else{snapshot[&table][&id]=value;}
    }
    writer.budget().charge(retained,0)?;
    let admission=crate::derivatives::validate_bounded(&snapshot,&json!({"method":"derivativeValidate"}),writer.budget())?;
    if binding["privateClinicalDraft"]==true{
        if old.is_some()||profile!=Profile::Knowledge(1)||!crate::native_construct::missing_only_clinical(&admission){
            return Err(format!("E_INCOMPLETE: private clinical source may lack only its first anatomical role: {admission}").into());
        }
    }else if admission["state"]!="structurally-admissible"{return Err(format!("E_INCOMPLETE: actual constructed profile {admission}").into());}
    crate::native_storage::sign(manifest,AuthorityScope::publication(namespace,target["authorityEpoch"].as_u64().unwrap_or(0)),key,writer.budget())
}

impl NativeSession{
    /// Reconcile the narrow crash window after canonical CAS and before the
    /// signed work checkpoint. Inspect/cancel never perform that CAS; they
    /// only recognize an exact already published candidate from real bytes.
    pub(super) fn creator_recover_publication(&self,configuration:&Value,state:&mut Value,b:&mut Budget<'_>)->Result<()>{
        if state["phase"]!="publication"||state["publication"]["published"]==true{return Ok(());}
        admitted(state,&configuration["evaluator"])?;
        let target=target(configuration,&state["request"])?;let destination=Path::new(operative::field(target,"path")?);
        let metadata=match std::fs::symlink_metadata(destination){Ok(value)=>value,Err(error)if error.kind()==std::io::ErrorKind::NotFound=>return Ok(()),Err(error)=>return Err(error.into())};
        if !metadata.file_type().is_file(){return Err("E_PATH: actual canonical construction target is not an ordinary file".into());}
        let parent=destination.parent().filter(|path|!path.as_os_str().is_empty()).unwrap_or(Path::new("."));
        let mut name=destination.file_name().ok_or("E_PATH: actual canonical target file name")?.to_os_string();name.push(".publication.lock");
        let lock=match std::fs::File::open(parent.join(name)){Ok(lock)=>{FileExt::try_lock_shared(&lock)?;Some(lock)},Err(error)if error.kind()==std::io::ErrorKind::NotFound=>None,Err(error)=>return Err(error.into())};
        let mut file=std::fs::File::open(destination)?;FileExt::try_lock_shared(&file)?;
        let memory=b.limits.memory_bytes.min(self.available_memory()?)/2;let _memory=self.reserve_external(memory)?;
        let saved=b.limits.memory_bytes;b.limits.memory_bytes=saved.min(memory);
        let opened=memory::open_reader(destination,None,false,&self.trust,0,b);b.limits.memory_bytes=saved;let reader=opened?;
        let candidate=&state["candidate"];
        if reader.revision().to_string()!=operative::field(candidate,"revision")?{
            if target["expectedRevision"]==reader.revision().to_string(){return Ok(());}
            return Err("E_CONFLICT: target changed during pending publication; actual candidate history must be reconciled before cancellation".into());
        }
        if reader.manifest().manifest.namespace.to_string()!=candidate["namespace"]||reader.manifest().chunk_digest()?.to_string()!=candidate["manifestChunk"]{
            return Err("E_INTEGRITY: recovered canonical candidate has a different owner or signed manifest".into());
        }
        require_signed_character_identity(&reader,&state["request"],memory/4,b)?;
        let(hash,size)=digest_locked_file(&mut file,configuration["maximumCandidateBytes"].as_u64().ok_or("E_RESOURCE: recovered candidate extent")?,b)?;
        if candidate["candidateSha256"]!=hash||candidate["candidateBytes"]!=size{return Err("E_INTEGRITY: actual recovered publication differs from independent reviewed bytes".into());}
        state["publication"]=json!({"path":destination,"namespace":candidate["namespace"],"revision":candidate["revision"],"object":candidate["object"],
            "manifestChunk":candidate["manifestChunk"],"sha256":hash,"bytes":size,"published":true,"recovered":true,"byteIdenticalToReviewedCandidate":true});
        state["phase"]=json!("registration");drop(lock);Ok(())
    }

    pub(super) fn creator_materialize(&self,work:&Work,configuration:&Value,state:&mut Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        self.creator_check_evidence_grants(configuration,state,b)?;
        self.creator_revalidate_acquired_handoff(state,b,cancel)?;
        let target=target(configuration,&state["request"])?;let native=&state["native"];
        let namespace=NamespaceId::from_str(operative::field(target,"namespace")?)?;let profile=Profile::parse(operative::field(&state["request"],"derivative")?)?;
        if native["namespace"]!=namespace.to_string()||native["derivative"]!=profile.to_string()||native["portableClosure"]!=true{
            return Err("E_INTEGRITY: actual E09 result changed target identity or derivative".into());
        }
        let specialist_roots=&state["originalSpecialistExportRoots"];
        let mut binding=json!({"producer":state["owner"],"producerRevision":state["baseline"],"job":state["id"],"requestDigest":state["requestDigest"],
            "nativeDigest":operative::digest("native-creator-operative-candidate",native)?,"expectedRevision":target["expectedRevision"]});
        if !specialist_roots.is_null(){
            binding["specialistExportRootsDigest"]=json!(operative::digest("native-specialist-export-roots",specialist_roots)?);
        }
        let draft=initial_clinical_source(configuration,state,target,b)?;
        if draft{binding["privateClinicalDraft"]=json!(true);}
        if let Some(prepared)=state.get("clinicalPreparation"){
            binding["clinicalPreparation"]=prepared["assessmentDigest"].clone();
        }
        let pin=operative::digest("native-creator-materialization",&binding)?;
        let stage=work.root.join(format!("candidate-{pin}.asterion"));let maximum=configuration["maximumCandidateBytes"].as_u64().filter(|value|*value>=neutral::container::HEADER_BYTES).ok_or("E_RESOURCE: actual candidate byte extent")?;
        discard_interrupted_staging(work,&pin,b)?;
        let key=owner_key(target,&self.trust,b)?;let memory=b.limits.memory_bytes.min(self.available_memory()?).min(configuration["materializationMemoryBytes"].as_u64().ok_or("E_RESOURCE: candidate writer memory grant")?);
        let _memory=self.reserve_external(memory)?;
        let reader=if stage.exists(){
            // The immutable, signed work checkpoint already fixes every input.
            // Recovery reopens its actual file; a stale partial file cannot be
            // replaced with a different candidate under the same work identity.
            let opened=memory::open_reader(&stage,None,false,&self.trust,0,b)?;
            if projection(&opened.manifest().manifest.discovery)?["nativeCreatorBinding"]!=binding{return Err("E_INTEGRITY: private candidate differs from the signed construction intent".into());}
            Arc::new(opened)
        }else{
            // The work lock excludes other writers to this journal. Admit
            // the complete possible candidate and its brief hard-link
            // publication overlap before any candidate bytes are retained.
            work.admit_growth(maximum.checked_mul(2).ok_or("E_LIMIT: actual candidate staging reservation")?,b)?;
            let temporary=work.root.join(format!("staging-{pin}-{}",NamespaceId::mint()?));
            let _cleanup=PrivateStagingPath(temporary.clone());
            let existing=if let Some(expected)=target["expectedRevision"].as_str(){
                let reader=memory::open_reader(Path::new(operative::field(target,"path")?),None,false,&self.trust,0,b)?;
                if reader.revision().to_string()!=expected||reader.manifest().manifest.namespace!=namespace||reader.manifest().manifest.profile!=Some(profile){
                    return Err("E_CONFLICT: target changed before native Creator staging".into());
                }
                require_signed_character_identity(&reader,&state["request"],memory/4,b)?;
                if reader.commit().committed_end>maximum{return Err("E_RESOURCE_EXHAUSTED: retained target history exceeds the candidate file grant".into());}
                copy_prefix(Path::new(operative::field(target,"path")?),&temporary,reader.commit().committed_end,work,b)?;Some(reader.manifest().manifest.clone())
            }else{None};
            let result=(||->Result<Arc<Reader>>{
                let mut writer=(if let Some(expected)=target["expectedRevision"].as_str(){input_store::InputWriter::append(&temporary,b,memory,expected.parse()?,&self.trust)?}
                    else{input_store::InputWriter::create(&temporary,b,memory)?}).limit_physical_bytes(maximum)?;
                let manifest=if let Some(existing)=&existing{existing.clone()}else{
                    let genesis=crate::native_storage::genesis(namespace,target["ownerLabel"].as_str().unwrap_or("independent constructed file"),&key,writer.budget())?;
                    let genesis=writer.put(ChunkKind::AUTHORITY,&genesis)?;RevisionManifest::new(namespace,genesis,Some(profile))?
                };
                for descriptor in native["chunks"].as_array().ok_or("E_TYPE: actual owned closure bytes")?{
                    let kind=ChunkKind(u16::try_from(descriptor["kind"].as_u64().ok_or("E_TYPE: actual constructed chunk kind")?)?);
                    if !matches!(kind,ChunkKind::NATIVE|ChunkKind::OBJECT|ChunkKind::ASSERTION|ChunkKind::RELATION|ChunkKind::MECHANISM|ChunkKind::AUTHORITY|ChunkKind::CLOSURE){
                        return Err("E_PERMISSION: constructor cannot supply private container indexes or manifests".into());
                    }
                    let bytes=chunk_bytes(descriptor,work,memory/16,writer.budget())?;
                    work.admit_growth(bytes.len()as u64+neutral::container::RECORD_BYTES,writer.budget())?;
                    let digest=writer.put(kind,&bytes)?;
                    if descriptor.get("expectedDigest").is_some_and(|expected|expected!=&digest.to_string())||descriptor.get("chunk").is_some_and(|expected|expected!=&digest.to_string()){
                        return Err("E_INTEGRITY: emitted operative chunk content identity".into());
                    }
                }
                let signed=build(&mut writer,manifest,native,target,&binding,operative::field(&state["request"],"identity")?,specialist_roots,&key,existing.as_ref(),memory,cancel)?;
                let reader=writer.finish(signed,&self.trust,cancel)?;
                if reader.commit().committed_end>maximum{return Err("E_RESOURCE_EXHAUSTED: actual materialized candidate exceeds target extent".into());}
                Ok(reader)
            })();
            match result{
                Ok(reader)=>{std::fs::hard_link(&temporary,&stage)?;std::fs::remove_file(&temporary)?;operative::durable::sync_directory(&work.root)?;reader},
                Err(error)=>{let _=std::fs::remove_file(&temporary);return Err(error);}
            }
        };
        if draft!=crate::native_construct::clinical_draft(&reader.manifest().manifest).is_some(){
            return Err("E_INTEGRITY: private clinical source and materialization intent disagree".into());
        }
        if reader.manifest().manifest.namespace!=namespace||reader.manifest().manifest.profile!=Some(profile)||
            reader.manifest().manifest.parents!=target["expectedRevision"].as_str().map(Digest::from_str).transpose()?.into_iter().collect::<Vec<_>>(){
            return Err("E_INTEGRITY: actual private candidate owner, derivative or parent".into());
        }
        require_signed_character_identity(&reader,&state["request"],memory/4,b)?;
        let(hash,size)=digest_file(&stage,maximum,b)?;
        let object=reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual constructed profile export")?.object.to_string();
        state["candidate"]=json!({"candidateFile":stage,"candidateSha256":hash,"candidateBytes":size,"namespace":namespace.to_string(),
            "revision":reader.revision().to_string(),"manifestChunk":reader.manifest().chunk_digest()?.to_string(),"object":object,"profile":profile.to_string(),
            "nativeProfileValid":!draft,"closureVerified":true,"state":"private_unpublished_candidate","published":false,"empiricalReleaseVerified":false});
        if draft{state["candidate"]["privateClinicalDraft"]=json!(true);}
        state["candidateDigest"]=json!(operative::digest("native-creator-materialized-candidate",&json!({"binding":binding,"namespace":namespace.to_string(),
            "revision":state["candidate"]["revision"],"manifestChunk":state["candidate"]["manifestChunk"],"sha256":hash,"bytes":size}))?);Ok(())
    }

    pub(super) fn creator_reopen_operative_publication(&self,configuration:&Value,state:&Value,profile:Profile,b:&mut Budget<'_>)->Result<Value>{
        let target=target(configuration,&state["request"])?;
        let destination=Path::new(operative::field(target,"path")?);
        if !std::fs::symlink_metadata(destination)?.file_type().is_file(){
            return Err("E_PATH: operative publication target must remain an ordinary file".into());
        }
        let parent=destination.parent().filter(|path|!path.as_os_str().is_empty()).unwrap_or(Path::new("."));
        let mut name=destination.file_name().ok_or("E_PATH: operative publication target name")?.to_os_string();name.push(".publication.lock");
        // Observe through the existing writer fence without creating it.
        let lock=std::fs::File::open(parent.join(name))?;FileExt::try_lock_shared(&lock)?;
        let mut file=std::fs::File::open(destination)?;FileExt::try_lock_shared(&file)?;
        let actual=&state["publication"];
        let maximum=configuration["maximumCandidateBytes"].as_u64().ok_or("E_RESOURCE: operative publication extent")?;
        let (hash,size)=digest_locked_file(&mut file,maximum,b)?;
        if actual["sha256"]!=hash||actual["bytes"]!=size{return Err("E_STALE: operative publication differs from its reviewed bytes".into());}
        let memory=b.limits.memory_bytes.min(self.available_memory()?)/2;let _memory=self.reserve_external(memory)?;
        let reader=b.with_memory_cap(memory,|b|memory::open_reader(destination,None,false,&self.trust,0,b))?;
        let manifest=reader.manifest();
        if reader.revision().to_string()!=actual["revision"]||reader.commit().committed_end!=size||
            manifest.manifest.namespace.to_string()!=actual["namespace"]||manifest.manifest.profile!=Some(profile)||
            manifest.chunk_digest()?.to_string()!=actual["manifestChunk"]||
            manifest.manifest.exports.get("asterion.profile").map(|v|v.object.to_string())!=actual["object"].as_str().map(str::to_owned){
            return Err("E_STALE: native publication head, profile or signed operative root changed".into());
        }
        require_signed_character_identity(&reader,&state["request"],memory/4,b)?;
        b.check()?;
        Ok(json!({"protocol":"asterion.native-creator-operative-publication/1","job":state["id"],
            "producerRevision":state["baseline"],"requestDigest":state["requestDigest"],"planDigest":state["planDigest"],
            "derivative":profile.to_string(),"namespace":actual["namespace"],"revision":actual["revision"],
            "object":actual["object"],"manifestChunk":actual["manifestChunk"],"sha256":hash,"bytes":size,
            "verifierRevision":state["review"]["verifier"],"reviewDigest":operative::digest("native-creator-operative-publication-review",&state["review"])?,
            "publicationReopened":true,"byteIdenticalToReviewedCandidate":true,"canonicalMutationPerformed":false}))
    }

    pub(super) fn creator_publish(&self,configuration:&Value,state:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let target=target(configuration,&state["request"])?;
        if target["publicationGrant"]!=true{return Err("E_PERMISSION: exact target publication grant is absent".into());}
        admitted(state,&configuration["evaluator"])?;
        if let Some(prepared)=state.get("clinicalPreparation"){
            self.creator_check_clinical_signatures(configuration,prepared,b)?;
        }
        let candidate=&state["candidate"];let source=Path::new(operative::field(candidate,"candidateFile")?);let destination=Path::new(operative::field(target,"path")?);
        if source==destination{return Err("E_PERMISSION: independent candidate review and canonical target must remain separate".into());}
        let maximum=configuration["maximumCandidateBytes"].as_u64().ok_or("E_RESOURCE: actual native candidate bound")?;
        let memory=b.limits.memory_bytes.min(self.available_memory()?)/2;let _memory=self.reserve_external(memory)?;
        let mut input=std::fs::File::open(source)?;FileExt::try_lock_shared(&input)?;
        let reader=memory::open_reader(source,Some(operative::field(candidate,"revision")?),false,&self.trust,0,b)?;
        crate::native_construct::deny_clinical_publication(&reader.manifest().manifest)?;
        if reader.manifest().manifest.namespace.to_string()!=candidate["namespace"]||reader.manifest().chunk_digest()?.to_string()!=candidate["manifestChunk"]||
            reader.commit().committed_end!=candidate["candidateBytes"].as_u64().ok_or("E_TYPE: actual candidate byte binding")?{
            return Err("E_STALE: reviewed actual candidate has changed".into());
        }
        require_signed_character_identity(&reader,&state["request"],memory/4,b)?;
        let parent=destination.parent().filter(|path|!path.as_os_str().is_empty()).unwrap_or(Path::new("."));
        let filename=destination.file_name().ok_or("E_PATH: actual target file name")?;
        let mut name=filename.to_os_string();name.push(".publication.lock");
        let lock=std::fs::OpenOptions::new().read(true).write(true).create(true).truncate(false).open(parent.join(name))?;FileExt::try_lock_exclusive(&lock)?;
        let mut target_lock=match std::fs::symlink_metadata(destination){
            Ok(metadata)=>{if !metadata.file_type().is_file(){return Err("E_PATH: native Creator target must be an ordinary file".into());}
                let file=std::fs::OpenOptions::new().read(true).write(true).open(destination)?;FileExt::try_lock_exclusive(&file)?;Some(file)},
            Err(error)if error.kind()==std::io::ErrorKind::NotFound=>None,Err(error)=>return Err(error.into()),
        };
        let existing=if target_lock.is_some(){Some(memory::open_reader(destination,None,false,&self.trust,0,b)?)}else{None};
        if let Some(existing)=&existing{if existing.revision()==reader.revision()&&existing.manifest().chunk_digest()?==reader.manifest().chunk_digest()?{
            let(hash,size)=digest_locked_file(target_lock.as_mut().ok_or("E_INVARIANT: actual target publication lock")?,maximum,b)?;
            if candidate["candidateSha256"]!=hash||candidate["candidateBytes"]!=size{return Err("E_INTEGRITY: recovered publication differs from the independently reviewed bytes".into());}
            return Ok(json!({"path":destination,"namespace":candidate["namespace"],"revision":candidate["revision"],"object":candidate["object"],
                "manifestChunk":candidate["manifestChunk"],"sha256":hash,"bytes":size,"published":true,"recovered":true,"byteIdenticalToReviewedCandidate":true}));
        }}
        match(target["expectedRevision"].as_str(),&existing){
            (None,None)=>{},(Some(expected),Some(existing))if existing.revision().to_string()==expected&&existing.manifest().manifest.namespace==reader.manifest().manifest.namespace=>{
                if !reader.manifest().manifest.parents.contains(&existing.revision())||reader.manifest().manifest.genesis!=existing.manifest().manifest.genesis||reader.manifest().manifest.profile!=existing.manifest().manifest.profile{
                    return Err("E_IDENTITY: actual constructed revision changed its retained independent identity".into());
                }
                require_signed_character_identity(existing,&state["request"],memory/4,b)?;
            },_=>return Err("E_CONFLICT: canonical target changed since independent construction admission".into()),
        }
        // An existing exact publication was handled above. A new copy
        // still needs current construction authority over its frozen inputs.
        self.creator_check_evidence_grants(configuration,state,b)?;
        let expected=candidate["candidateBytes"].as_u64().filter(|size|*size<=maximum).ok_or("E_RESOURCE: exact independently reviewed publication extent")?;
        if input.metadata()?.len()!=expected{return Err("E_STALE: actual reviewed physical file extent changed".into());}
        let mut staged=tempfile::NamedTempFile::new_in(parent)?;let mut hash=Sha256::new();let mut size=0u64;let mut block=[0u8;65536];
        while size<expected{
            let count=usize::try_from((expected-size).min(block.len()as u64))?;b.charge(count as u64,count as u64)?;input.read_exact(&mut block[..count])?;
            size=size.checked_add(count as u64).filter(|size|*size<=maximum).ok_or("E_RESOURCE_EXHAUSTED: actual candidate publication extent")?;
            input_store::retain_output(b,count as u64)?;staged.write_all(&block[..count])?;hash.update(&block[..count]);
        }
        b.charge(1,1)?;let mut extra=[0u8;1];if input.read(&mut extra)?!=0{return Err("E_STALE: actual reviewed file grew while published".into());}
        let hash=format!("{:x}",hash.finalize());
        if candidate["candidateSha256"]!=hash||candidate["candidateBytes"]!=size{return Err("E_INTEGRITY: actual candidate changed after independent verification".into());}
        staged.as_file().sync_all()?;b.check()?;
        if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: native Creator promotion cancelled".into());}
        b.charge(6_400_000u64.checked_mul(reader.manifest().signatures.len()as u64).ok_or("E_LIMIT: publication signature work")?,0)?;
        self.trust.authorize(reader.manifest())?;
        self.creator_revalidate_acquired_handoff(state,b,cancel)?;
        // A large staged copy and signature verification may span expiry.
        // Leave the canonical target untouched if the grant lapsed.
        self.creator_check_evidence_grants(configuration,state,b)?;
        if existing.is_some(){let(file,temporary)=staged.keep()?;drop(file);let outcome=operative::durable::replace(&temporary,destination);if outcome.is_err(){let _=std::fs::remove_file(temporary);}outcome?;}
        else{staged.persist_noclobber(destination)?;operative::durable::sync_directory(parent)?;}
        drop(target_lock);
        Ok(json!({"path":destination,"namespace":candidate["namespace"],"revision":candidate["revision"],"object":candidate["object"],
            "manifestChunk":candidate["manifestChunk"],"sha256":hash,"bytes":size,"published":true,"byteIdenticalToReviewedCandidate":true}))
    }
}
