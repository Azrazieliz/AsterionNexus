//! Host-authorized materialization into the neutral file. The callable host
//! boundary accepts real bytes and independently witnessed native content;
//! an untrusted file has no import exposing paths, signing or construction.
use crate::{native_session::{native_value,projection,decode_hex},neutral::{self,cbor,ChunkKind,ChunkRead,ChunkWrite,
    container::{Writer,Reader,ReadLimits,Codec},identity::{NamespaceId,SemanticId,Digest,Genesis,RevisionManifest,
    Profile,Export,DependencyPin,DependencyClass,AuthorityScope,SignedManifest,TrustedKeys},merkle::MerkleMap,
    closure::{ChunkRef,Closure,Edge}},operative,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},io::{Read,Seek,SeekFrom},path::{Path,PathBuf},str::FromStr,
    sync::atomic::{AtomicBool,Ordering}};
use sha2::{Digest as HashDigest,Sha256};
use ed25519_dalek::SigningKey;
use std::cell::RefCell;
#[path="native_construct_budget.rs"]mod accounting;
#[path="native_construct_pack.rs"]mod private_pack;
#[path="native_construct_study.rs"]mod preserved_study;

// A signed K01 observation can predate its first clinical pair. This
// is a private review boundary, never admission of the missing role.
pub(crate) fn clinical_draft(manifest:&RevisionManifest)->Option<&cbor::Value>{
    if manifest.profile!=Some(Profile::Knowledge(1)){return None;}
    if let cbor::Value::Map(fields)=&manifest.discovery{
        return fields.iter().find_map(|(k,v)|
            matches!(k,cbor::Value::Text(field) if field=="privateClinicalDraft").then_some(v));
    }
    None
}
pub(crate) fn deny_clinical_publication(manifest:&RevisionManifest)->Result<()>{
    if clinical_draft(manifest).is_some(){
        return Err("E_PERMISSION: a private clinical draft is not an admitted Character publication".into());
    }
    Ok(())
}
pub(crate) fn missing_only_clinical(admission:&Value)->bool{
    admission["profile"]=="K01"&&admission["state"]=="incomplete"&&
        admission["failures"]==json!([{"role":"character.clinical","code":"E_CARDINALITY","count":0}])
}

fn table_kind(table:&str)->Result<ChunkKind>{match table{
    "objects"=>Ok(ChunkKind::OBJECT),"assertions"=>Ok(ChunkKind::ASSERTION),
    "relations"=>Ok(ChunkKind::RELATION),"mechanisms"=>Ok(ChunkKind::MECHANISM),_=>Err("E_TYPE: semantic table".into())}}
fn roots(value:&Value)->Result<BTreeSet<Digest>>{
    if value.is_null(){return Ok(BTreeSet::new());}
    value.as_array().ok_or("E_TYPE: native root list")?.iter()
        .map(|x|Digest::from_str(x.as_str().ok_or("E_TYPE: root digest")?)).collect()
}
pub(crate) fn trust(q:&Value)->Result<TrustedKeys>{
    let mut trust=TrustedKeys::default();
    for (namespace,keys) in q["trustedKeys"].as_object().ok_or("E_AUTHORITY: publication trust roots")?{
        trust.keys.insert(NamespaceId::from_str(namespace)?,keys.as_array().ok_or("E_TYPE: owner keys")?.iter()
            .map(|key|decode_hex::<32>(key.as_str().ok_or("E_TYPE: public key")?)).collect::<Result<_>>()?);
    }
    if let Some(keys)=q["revokedKeys"].as_array(){for key in keys{trust.revoked.insert(decode_hex::<32>(key.as_str().ok_or("E_TYPE: revoked key")?)?);}}
    if let Some(epochs)=q["minimumEpochs"].as_object(){for(namespace,epoch)in epochs{trust.minimum_epoch.insert(namespace.parse()?,epoch.as_u64().ok_or("E_TYPE: authority epoch")?);}}
    Ok(trust)
}
fn semantic_references(v:&Value,out:&mut BTreeSet<String>){match v{
    Value::String(s)=>{if SemanticId::from_str(s).is_ok(){out.insert(s.clone());}},
    Value::Array(a)=>for x in a{semantic_references(x,out);},
    Value::Object(o)=>for x in o.values(){semantic_references(x,out);},_=>{}}}
// An explicit rebind can move only to a different revision of the same
// upstream Knowledge. All unchanged operators must remain byte-equivalent
// in the semantic projection, including any transitive parent.
fn check_rebind(prev:&Value,next:&Value,deps:&Value)->Result<()>{
    let before=prev["parents"].as_array().ok_or("E_TYPE: previous Knowledge dependencies")?;
    let after=next["parents"].as_array().ok_or("E_TYPE: next Knowledge dependencies")?;
    let pins=deps.as_array().ok_or("E_TYPE: manifest dependencies")?;
    if before.len()!=after.len()||after.len()!=pins.len()||after.len()>2{
        return Err("E_CONFLICT: Knowledge dependency arity changed".into())
    }
    let mut changes=Vec::new();
    for (prior,row) in before.iter().zip(after){
        let pin=pins.iter().find(|p|p["namespace"]==row["namespace"]).ok_or("E_INTEGRITY: missing dependency pin")?;
        if prior["namespace"]!=row["namespace"]||prior["profile"]!=row["profile"]||
            pin["class"]!=3||pin["policy"]["embeddedVisualRule"]!=true||pin["policy"]["profile"]!=row["profile"]||
            pin["revision"]!=row["revision"]||pin["manifestChunk"]!=row["manifestChunk"]||pin["policy"]["sha256"]!=row["sha256"]{
            return Err("E_INTEGRITY: exact dependency identity, role and representation required".into())
        }
        if prior["revision"]==row["revision"]{
            if prior!=row{return Err("E_CONFLICT: unchanged revision has different mechanisms".into())}
        }else{
            if prior["sha256"]==row["sha256"]||prior["manifestChunk"]==row["manifestChunk"]{
                return Err("E_INTEGRITY: replacement must have independent signed bytes".into())
            }
            changes.push(json!({"profile":row["profile"],"namespace":row["namespace"],
                "from":prior["revision"],"to":row["revision"],"previousSha":prior["sha256"],
                "previousManifest":prior["manifestChunk"],"sha256":row["sha256"],"manifestChunk":row["manifestChunk"]}));
        }
    }
    let report=&next["evaluation"];
    if !changes.is_empty()&&(report["dependencyChanges"]!=Value::Array(changes)||
        !(report["previousComposedChannelMAE"].is_array()&&report["composedChannelMAE"].is_array()||
          report["previousJointToneDeviation"].is_array()&&report["jointToneDeviation"].is_array())){
        return Err("E_INCOMPLETE: rebind needs paired chain comparison and previous pins".into())
    }
    Ok(())
}
fn stored_record(store:&impl ChunkRead,manifest:&RevisionManifest,id:&str,memory:u64)->Result<(String,Value,Digest)>{
    let semantic=SemanticId::from_str(id)?;
    if semantic.namespace!=manifest.namespace{return Err("E_SCOPE: foreign canonical record lookup".into());}
    let mut found=None;
    for(table,root)in &manifest.semantic_roots{
        if let Some(hash)=(MerkleMap{root:Some(*root)}).get(store,&semantic.key())?{
            if found.is_some(){return Err("E_IDENTITY: semantic ID occurs in multiple foundation tables".into());}
            let chunk=store.get(hash)?;if chunk.kind!=table_kind(table)?{return Err("E_INTEGRITY: stored semantic record kind".into());}
            let value=projection(&cbor::decode_bounded(&chunk.bytes,Default::default(),usize::try_from(memory/4)?)?)?;
            if value["id"]!=id{return Err("E_INTEGRITY: stored semantic identity".into());}
            found=Some((table.clone(),value,hash));
        }
    }
    found.ok_or_else(||"E_INCOMPLETE: semantic dependency absent".into())
}
pub(crate) fn refresh_closures(store:&mut impl ChunkWrite,manifest:&mut RevisionManifest,cancel:&AtomicBool)->Result<()>{
    for(name,export)in &mut manifest.exports{
        let mut pending=BTreeSet::from([export.object.to_string()]);let mut seen=BTreeSet::new();let mut edges=Vec::new();
        while let Some(text)=pending.pop_first(){
            if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: export closure update".into());}
            if !seen.insert(text.clone()){continue;}
            if seen.len()>1_000_000{return Err("E_LIMIT: export semantic closure".into());}
            let id=SemanticId::from_str(&text)?;if id.namespace!=manifest.namespace{continue;}
            let mut found=false;
            for root in manifest.semantic_roots.values(){
                if let Some(hash)=(MerkleMap{root:Some(*root)}).get(store,&id.key())?{
                    let chunk=store.get(hash)?;let record=projection(&cbor::decode(&chunk.bytes,Default::default())?)?;
                    if text==export.object.to_string()&&chunk.kind==ChunkKind::MECHANISM{
                        let contract=record["payload"]["contract"].clone();
                        let _:operative::contracts::Contract=serde_json::from_value(contract.clone())?;
                        export.contract=store.put(ChunkKind::NATIVE,&cbor::encode(&native_value(&contract)?,Default::default())?)?;
                    }
                    edges.push(Edge{target:ChunkRef::from_chunk(&chunk),class:DependencyClass::Operative,scope:name.clone()});
                    semantic_references(&record,&mut pending);found=true;break;
                }
            }
            if !found{return Err(format!("E_INCOMPLETE: export semantic dependency {text}").into());}
        }
        export.closure=store.put(ChunkKind::CLOSURE,&Closure{operation:name.clone(),roots:edges}.bytes()?)?;
    }Ok(())
}
fn source_chunk(q:&Value,limits:ReadLimits,budget:&mut operative::Budget<'_>)->Result<Vec<u8>>{
    let data=if let Some(path)=q["path"].as_str(){
        let mut f=std::fs::File::open(path)?;let offset=q["offset"].as_u64().unwrap_or(0);
        let length=q["length"].as_u64().unwrap_or(f.metadata()?.len().checked_sub(offset).ok_or("E_RANGE: chunk source")?);
        if length>limits.raw_record_bytes{return Err("E_LIMIT: source chunk admission".into());}
        budget.charge(length.checked_mul(2).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: source chunk work")?,length)?;
        f.seek(SeekFrom::Start(offset))?;let mut data=Vec::with_capacity(usize::try_from(length)?);
        f.take(length).read_to_end(&mut data)?;
        if data.len() as u64!=length{return Err("E_IO: truncated native source chunk".into());}data
    }else{
        let length=q["bytes"].as_array().ok_or("E_TYPE: inline source bytes")?.len()as u64;
        if length>limits.raw_record_bytes{return Err("E_LIMIT: inline native chunk".into());}
        budget.charge(length.checked_mul(4).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: inline source work")?,0)?;
        let data=serde_json::from_value::<Vec<u8>>(q["bytes"].clone())?;
        if data.len() as u64>limits.raw_record_bytes{return Err("E_LIMIT: inline native chunk".into());}data
    };
    if format!("{:x}",Sha256::digest(&data))!=operative::field(q,"expectedSha256")?{return Err("E_INTEGRITY: acquired chunk changed".into());}Ok(data)
}
/// Import one actually granted original through a bounded streaming reader.
/// The grant and transport are host-side. This routine writes only immutable
/// evidence bytes and a byte-verified provenance object, not canonical tags,
/// acquired competence, or an automatically admitted training example.
fn nexus_evidence(writer:&mut Writer,descriptor:&Value,namespace:NamespaceId,budget:&mut operative::Budget<'_>,limits:ReadLimits)->Result<(String,Value,BTreeSet<Digest>)>{
    fn fresh(d:&Value)->Result<()>{
        let expiry=d["expiresAtEpochMs"].as_u64().ok_or("E_AUTHORITY: Nexus grant expiry")?;
        let now=std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_millis();
        if now>=u128::from(expiry){return Err("E_AUTHORITY: Nexus original read grant expired".into());}Ok(())
    }
    fn hash(s:&str)->bool{s.len()==64&&s.bytes().all(|b|b.is_ascii_digit()||matches!(b,b'a'..=b'f'))}
    let id=operative::field(descriptor,"object")?.to_owned();
    if SemanticId::from_str(&id)?.namespace!=namespace{return Err("E_AUTHORITY: Nexus evidence object is foreign".into());}
    let expected=operative::field(descriptor,"sha256")?;
    let nexus=operative::field(descriptor,"nexusId")?;
    let signer=operative::field(descriptor,"callerSigner")?;
    let caller=operative::field(descriptor,"callerPackage")?;
    let request=operative::field(descriptor,"requestId")?;
    let uri=operative::field(descriptor,"locationRef")?;
    let mime=operative::field(descriptor,"mime")?;
    if !hash(expected)||nexus!=expected||!hash(signer)||caller.is_empty()||request.len()!=36||
        descriptor["ownerApprovalScope"]!=request||uri!=format!("content://{caller}.library/grant/{request}")||
        descriptor["contractVersion"]!="asterion.asset-action.v1"||descriptor["sourceKind"]!="NEXUS"{
        return Err("E_AUTHORITY: Nexus v1 original reference or grant binding".into());
    }
    let size=descriptor["bytes"].as_u64().filter(|n|*n>0).ok_or("E_EVIDENCE: Nexus original byte extent")?;
    let block_size=(1u64<<20).min(limits.raw_record_bytes).min(budget.limits.memory_bytes/32);
    if block_size<4096||size.div_ceil(block_size).checked_mul(512).is_none_or(|n|n>budget.limits.memory_bytes/8){
        return Err("E_RESOURCE_EXHAUSTED: Nexus evidence chunk index or buffer".into());
    }
    if size.checked_add(1).is_none_or(|n|n>budget.limits.read_bytes.saturating_sub(budget.read_bytes)){
        return Err("E_RESOURCE_EXHAUSTED: Nexus original read grant".into());
    }
    let source=operative::field(descriptor,"sourcePath")?;
    #[cfg(target_os="android")]
    if source.strip_prefix("/proc/self/fd/").is_none_or(|fd|fd.is_empty()||!fd.bytes().all(|b|b.is_ascii_digit())){
        return Err("E_AUTHORITY: Android Nexus original requires a live host-granted descriptor".into());
    }
    fresh(descriptor)?;budget.check()?;
    let mut input=std::fs::File::open(source)?;
    let mut block=Vec::new();block.try_reserve_exact(usize::try_from(block_size)?)?;block.resize(usize::try_from(block_size)?,0);
    let mut digest=Sha256::new();let mut offset=0u64;let mut chunks=Vec::new();let mut roots=BTreeSet::new();
    while offset<size{
        fresh(descriptor)?;budget.check()?;
        let count=(size-offset).min(block_size);budget.charge(count.div_ceil(64)+1,count)?;
        let bytes=&mut block[..usize::try_from(count)?];input.read_exact(bytes)?;
        fresh(descriptor)?;budget.check()?;digest.update(&*bytes);
        let digest=crate::native_storage::put(writer,ChunkKind::NATIVE,bytes,budget)?;
        roots.insert(digest);
        chunks.push(json!({"chunk":digest.to_string(),"kind":ChunkKind::NATIVE.0,"bytes":count}));
        offset+=count;
    }
    budget.charge(1,1)?;let mut extra=[0u8;1];
    if input.read(&mut extra)?!=0||format!("{:x}",digest.finalize())!=expected{
        return Err("E_INTEGRITY: Nexus original extent or SHA-256 mismatch".into());
    }
    fresh(descriptor)?;budget.check()?;
    let record=json!({"id":id,"kind":"Object","type":"evidence:nexus-original","authority":namespace.to_string(),
        "payload":{"mime":mime,"size":size,"sha256":expected,"chunks":chunks,"origin":"empirically_observed",
        "source":{"authority":"Nexus","asset":nexus,"request":request,"callerPackage":caller,"callerSigner":signer,
            "contractVersion":"asterion.asset-action.v1","sourceKind":"NEXUS"},
        "verificationState":"byte-verified","canonicalEvidenceState":"unadmitted","trainingAdmission":"requires-independent-evidence-review"}});
    Ok((id,record,roots))
}

pub fn construct(q:&Value,cancel:&AtomicBool)->Result<Value>{
    let mut limits=accounting::limits(q)?;
    let _admission=crate::host::admit_typed_operation(q,&mut limits)?;
    let mut budget=operative::Budget::new(limits,cancel);construct_standalone_metered(q,cancel,&mut budget)
}
pub(crate) fn construct_metered(q:&Value,cancel:&AtomicBool,budget:&mut operative::Budget<'_>)->Result<Value>{
    if q["construct"]!=true||q["edit"]!=true{return Err("E_PERMISSION: explicit host construction grant".into());}
    accounting::run(q,budget,|budget|{let key=accounting::key(q,budget)?;construct_inner(q,cancel,&key,budget)})
}
pub(crate) fn construct_standalone_metered(q:&Value,cancel:&AtomicBool,budget:&mut operative::Budget<'_>)->Result<Value>{
    if q["construct"]!=true||q["edit"]!=true{return Err("E_PERMISSION: explicit host construction grant".into());}
    accounting::run_report(q,budget,Some(crate::host::WireEffect::Construct),|budget|{
        let key=accounting::key(q,budget)?;construct_inner(q,cancel,&key,budget)
    })
}
/// Existing native sessions already hold their owner's signing capability.
/// Conversational canonical maintenance must not serialize that secret or
/// create a temporary private-key file merely to use the same publication CAS.
pub(crate) fn construct_owned_metered(q:&Value,cancel:&AtomicBool,key:&SigningKey,budget:&mut operative::Budget<'_>)->Result<Value>{
    accounting::run(q,budget,|budget|construct_inner(q,cancel,key,budget))
}
fn construct_inner(q:&Value,cancel:&AtomicBool,key:&SigningKey,budget:&mut operative::Budget<'_>)->Result<Value>{
    if q["construct"]!=true||q["edit"]!=true{return Err("E_PERMISSION: explicit host construction grant".into());}
    if q.get("standaloneImageEnrollmentSuccessor").is_some()||q.get("imageEnrollmentCandidate").is_some()||q.get("standaloneSpatialEnrollmentSuccessor").is_some()||q.get("spatialEnrollmentCandidate").is_some(){
        return Err("E_PERMISSION: image source enrollment succession is a private staged candidate only".into());
    }
    construct_variant(q,Path::new(operative::field(q,"path")?),cancel,key,budget,None)
}
fn named_original_profile(discovery:&Value,name:&Value,mut previous:Value)->Result<Value>{
    let proof=&discovery["autonomousOriginalCharacter"];
    let key=operative::field(proof,"identityKey")?;
    if proof["schema"]!="nexus.original-character-design/1"||proof["unnamedOriginal"]!=true||
        proof["ownerAccepted"]!=false||proof["independentIdentityAccepted"]!=false||
        key.len()!=64||!key.bytes().all(|c|c.is_ascii_hexdigit())||name["identityKey"]!=key{
        return Err("E_AUTHORITY: current signed unnamed original proof required".into());
    }
    let selected=operative::field(name,"name")?;
    if selected.trim()!=selected||selected.chars().any(|c|c.is_control())||selected==proof["identity"].as_str().unwrap_or_default(){
        return Err("E_TYPE: actual original Character name".into());
    }
    let identity=&mut previous["payload"]["data"]["character"]["identity"];
    if identity["canonicalForm"]!=format!("original-project:{key}")||identity["name"]!=proof["identity"]{
        return Err("E_IDENTITY: original already named or stable identity differs".into());
    }
    identity["name"]=json!(selected);
    Ok(previous)
}

fn construct_variant(q:&Value,path:&Path,cancel:&AtomicBool,key:&SigningKey,budget:&mut operative::Budget<'_>,
        clinical:Option<&Value>)->Result<Value>{
    if q["construct"]!=true||q["edit"]!=true{return Err("E_PERMISSION: explicit host construction grant".into());}
    let namespace=NamespaceId::from_str(operative::field(q,"namespace")?)?;
    let profile=Profile::parse(operative::field(q,"profile")?)?;let trust=trust(q)?;let limits=crate::native_storage::limits(budget.limits.memory_bytes)?;
    if trust.revoked.contains(&key.verifying_key().to_bytes())||!trust.keys.get(&namespace).is_some_and(|keys|keys.contains(&key.verifying_key().to_bytes())){
        return Err("E_AUTHORITY: construction signing key is not trusted".into());
    }
    let expected=q["expectedRevision"].as_str().map(Digest::from_str).transpose()?;
    let existing=expected.map(|revision|crate::native_open::reader(path,limits,Some(revision),Some(&trust),budget)).transpose()?.map(std::sync::Arc::new);
    if existing.as_ref().is_some_and(|r|r.manifest().manifest.namespace!=namespace||r.manifest().manifest.profile!=Some(profile)){
        return Err("E_AUTHORITY: update changes independent file identity/profile".into());
    }
    if q["discovery"].get("privateClinicalDraft").is_some(){
        return Err("E_PERMISSION: only the internal clinical writer may index private studies".into());
    }
    let mut incomplete_parent=false;
    if let Some(marker)=clinical{
        let parent=existing.as_ref().ok_or("E_INCOMPLETE: signed private clinical parent")?;
        let root=&parent.manifest().manifest;
        if profile!=Profile::Knowledge(1)||marker["parent"]!=q["expectedRevision"]||
            marker["phase"]!="retained-pair"||marker["canonical"]!=false||
            marker["slot"]!="character.clinical"||marker["schema"]!="asterion.private-clinical-draft/1"||
            q["records"]["objects"][operative::field(marker,"panel")?]["type"]!="character:unaccepted-native-clinical-panel"||
            q.get("discovery").is_some()||q["exports"].as_object().is_none_or(|rows|!rows.is_empty()){
            return Err("E_PERMISSION: isolated signed K01 panel retention requires the exact private writer".into());
        }
        if let Some(prior)=clinical_draft(root){
            let prior=crate::native_session::projection_bounded(prior,16384)?;
            if prior["schema"]!="asterion.private-clinical-draft/1"||prior["phase"]!="awaiting-views"||
                prior["slot"]!="character.clinical"||prior["canonical"]!=false{
                return Err("E_INTEGRITY: only an original-bound private parent may precede the clinical pair".into());
            }
            incomplete_parent=true;
        }
    }else if let Some(parent)=&existing{deny_clinical_publication(&parent.manifest().manifest)?;}
    let resident=existing.as_deref().map(Reader::resident_bytes).transpose()?.unwrap_or(0);
    budget.limits.memory_bytes=budget.limits.memory_bytes.checked_sub(resident).filter(|n|*n>=1<<20)
        .ok_or("E_RESOURCE_EXHAUSTED: construction retained parent")?;
    let memory=budget.limits.memory_bytes;let limits=crate::native_storage::limits(memory)?;
    let mut pack=private_pack::Pack::open(q.get("sourcePack"),budget)?;
    // A create is staged in the destination directory and is exposed by a
    // create-only hard link only after its complete commit is durable.
    let staging=if expected.is_none(){
        if path.exists(){return Err("E_CONFLICT: target already exists".into());}
        let parent=path.parent().filter(|p|!p.as_os_str().is_empty()).unwrap_or(Path::new("."));
        Some(parent.join(format!(".asterion-create-{}",NamespaceId::mint()?)))
    }else{None};
    let write_path=staging.as_deref().unwrap_or(path);
    let mut raw_writer=if let Some(expected)=expected{crate::native_open::append(path,limits,expected,None,&trust,budget)?}else{
        crate::native_storage::retain(budget,neutral::container::HEADER_BYTES)?;Writer::create(write_path,limits)?};
    let mut writer=crate::native_storage::Store{writer:&mut raw_writer,budget:RefCell::new(budget)};
    let outcome=(||{
        let genesis=if let Some(existing)=&existing{existing.manifest().manifest.genesis}else{
            let genesis=crate::native_storage::genesis(namespace,q["ownerLabel"].as_str().unwrap_or("independent file owner"),key,writer.budget.get_mut())?;
            writer.put(ChunkKind::AUTHORITY,&genesis)?
        };
        let mut manifest=existing.as_ref().map(|r|r.manifest().manifest.clone()).unwrap_or(RevisionManifest::new(namespace,genesis,Some(profile))?);
        manifest.parents=expected.into_iter().collect();
        // A new signed revision does not inherit acceptance of its parent.
        // The parent manifest and its evidence remain retained in history;
        // current receipts must be supplied and independently bound afresh.
        manifest.validation_receipts.clear();
        for descriptor in q["chunks"].as_array().ok_or("E_TYPE: actual native chunk inputs")?{
            if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: native materialization".into());}
            let chunk_kind=ChunkKind(u16::try_from(descriptor["kind"].as_u64().ok_or("E_TYPE: chunk kind")?)?);
            if !matches!(chunk_kind,ChunkKind::NATIVE|ChunkKind::OBJECT|ChunkKind::ASSERTION|ChunkKind::RELATION|ChunkKind::MECHANISM|ChunkKind::AUTHORITY|ChunkKind::CLOSURE){
                return Err("E_PERMISSION: caller cannot forge container indexes or manifests".into());
            }
            writer.budget.get_mut().branch()?;
            let data=if descriptor.get("motionHex").is_some(){
                if profile!=Profile::Knowledge(6)||chunk_kind!=ChunkKind::NATIVE||pack.is_some(){
                    return Err("E_PERMISSION: compact Motion payloads require direct K06 construction".into())
                }
                preserved_study::motion_bytes(descriptor,limits,writer.budget.get_mut())?
            }else if let Some(source)=&mut pack{source.read(descriptor,limits,writer.budget.get_mut())?}
                else{source_chunk(descriptor,limits,writer.budget.get_mut())?};
            // Private executable bootstrap packs contain actual admitted
            // acquired numerical payloads too. Keep their signed descriptor
            // wire unchanged; compression is exclusively physical storage.
            let numerical_pack=pack.is_some()&&matches!(profile,Profile::Executable(_));
            let digest=if chunk_kind==ChunkKind::NATIVE&&(numerical_pack||descriptor.get("acquiredNumericSpan")==Some(&Value::Bool(true))){
                crate::native_storage::put_acquired(writer.writer,chunk_kind,&data,writer.budget.get_mut())?
            }else{writer.put(chunk_kind,&data)?};
            if descriptor.get("expectedDigest").is_some_and(|v|v.as_str()!=Some(digest.to_string().as_str())){return Err("E_INTEGRITY: native digest mismatch".into());}
        }
        if let Some(source)=pack.take(){source.finish(writer.budget.get_mut())?;}
        if profile==Profile::Knowledge(7)&&existing.is_some(){
            let object=manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual K07 profile")?.object.to_string();
            let(_,root,_)=stored_record(&writer,&manifest,&object,memory)?;
            crate::canonical_catalog::require_mutable_native_view(&root["payload"]["data"]["taxonomy"])?;
        }
        // A complete K01 may have other closures that actually refer to its
        // existing appearance programs. Rebind only those exact changed
        // semantic digests; preserve every unrelated record and export.
        let mut character_previous=BTreeMap::<String,Digest>::new();
        let mut character_profile_previous=None;
        // A region study is a sparse extension. It may add its own three
        // programs, but cannot replace a profile, existing asset or voice.
        if q["characterObservation"]==true{
            let reader=existing.as_ref().ok_or("E_INCOMPLETE: signed Character required")?;
            let prior=&reader.manifest().manifest;
            let names=["character.appearance","character.compare","character.observations"];
            if profile!=Profile::Knowledge(1)||!prior.dependencies.is_empty()||
                q["exports"].as_object().is_none_or(|v|v.len()!=names.len())||
                q["records"]["objects"].as_object().is_none_or(|v|v.len()!=names.len())||
                q["records"]["mechanisms"].as_object().is_none_or(|v|v.len()!=names.len())||
                ["assertions","relations"].iter().any(|k|q["records"][*k].as_object().is_none_or(|v|!v.is_empty()))||
                q["dependencies"].as_array().is_none_or(|v|!v.is_empty())||
                q.get("nexusOriginals").is_some()||q.get("discovery").is_some(){
                return Err("E_PERMISSION: isolated Character appearance extension".into())
            }
            let profile_id=prior.exports.get("asterion.profile").ok_or("E_INCOMPLETE: signed Character profile")?.object.to_string();
            let (_,root,profile_hash)=stored_record(&writer,prior,&profile_id,memory)?;
            character_profile_previous=Some(profile_hash);
            let content=&root["payload"]["content"];
            let canonical=content["character.canonical"][0].as_str().ok_or("E_INCOMPLETE: canonical view")?;
            let (_,illustration,_)=stored_record(&writer,prior,canonical,memory)?;
            let resource=operative::field(&illustration["payload"],"resource")?;
            let (table,mut descriptor,_)=stored_record(&writer,prior,resource,memory)?;
            if table!="objects"{return Err("E_TYPE: signed Character resource object".into())}
            let digest=operative::field(&descriptor["payload"],"sha256")?.to_owned();
            let identity=operative::field(&root["payload"]["data"]["character"]["identity"],"canonicalForm")?;
            let mut keys=BTreeSet::new();
            let mut appearance=None;let mut regional=None;
            for name in names{
                let id=operative::field(&q["exports"][name],"object")?;
                let record=&q["records"]["mechanisms"][id];
                let program=operative::field(&record["payload"],"program")?;
                if !keys.insert(id)||!keys.insert(program)||record["type"]!="owned:program-closure"||
                    q["records"]["objects"][program]["type"]!="owned:native-program"{
                    return Err("E_TYPE: separate Character observation programs required".into())
                }
                let body=&q["records"]["objects"][program]["payload"]["body"]["fields"];
                if name=="character.observations"{
                    let data=&body["observations"]["value"];
                    let input=data["originals"].as_array().filter(|v|v.len()>=3)
                        .ok_or("E_INCOMPLETE: Character evidence")?;
                    if body["observations"]["op"]!="const"||data["schema"]!="asterion.character-regions/1"||
                        data["previousRevision"]!=q["expectedRevision"]||input[0]["resource"]!=resource||
                        input[0]["canonicalResourceSha256"]!=digest||input[0]["sha256"]!=digest||data["accepted"]!=false||
                        data["evaluation"].get("canonicalSource")!=input[0].get("canonicalSource"){
                        return Err("E_IDENTITY: Character evidence must retain the signed canonical source".into())
                    }
                    // A matching label is not evidence that the claimed
                    // pixels came from that resource. Replay the exact
                    // parent under the construction meter before signing.
                    let held=crate::native_program::value_bytes(&root,memory,0)?
                        .checked_add(crate::native_program::value_bytes(&illustration,memory,0)?)
                        .and_then(|v|v.checked_add(65536)).ok_or("E_LIMIT: retained Character records")?;
                    let free=memory.checked_sub(held).ok_or("E_RESOURCE_EXHAUSTED: canonical replay workspace")?;
                    writer.budget.get_mut().with_memory_cap(free,|b|
                        crate::native_session::verify_character_anchor(reader,descriptor.take(),&input[0],b))?;
                    if prior.exports.contains_key(name){
                        let (_,old,_)=stored_record(&writer,prior,program,memory)?;
                        let previous=&old["payload"]["body"]["fields"]["observations"]["value"];
                        let views=previous["originals"].as_array().ok_or("E_INTEGRITY: predecessor observations")?;
                        let before=previous["written"].as_array().map(Vec::as_slice).unwrap_or_default();
                        let after=data["written"].as_array().map(Vec::as_slice).unwrap_or_default();
                        let old_bank=previous["surveys"].as_array().map(Vec::as_slice).unwrap_or_default();
                        let new_bank=data["surveys"].as_array().map(Vec::as_slice).unwrap_or_default();
                        if !input.starts_with(views)||!after.starts_with(before)||!new_bank.starts_with(old_bank)||
                            (input.len()==views.len()&&before.len()==after.len()&&new_bank.len()==old_bank.len()){
                            return Err("E_CONFLICT: retain prior Character evidence and add new views or observations".into())
                        }
                    }
                }else if name=="character.appearance"{
                    let model=&body["condition"]["fields"]["model"];
                    if model["op"]!="const"||model["value"]["identity"]!=identity||model["value"]["kind"]!="CharacterRegions"{
                        return Err("E_IDENTITY: appearance must belong to this Character".into())
                    }
                    appearance=Some(model);
                    regional=body["condition"]["fields"].get("regional");
                }else{
                    let op=&body["media"];
                    let fields=&op["models"]["items"][0]["fields"];
                    if op["op"]!="appearance.compare"||fields["namespace"]["value"]!=namespace.to_string()||
                        op["models"]["items"].as_array().is_none_or(|v|v.len()!=1)||appearance!=Some(&fields["model"])||
                        regional!=fields.get("regional"){
                        return Err("E_CONFLICT: comparison must use the exact Character mechanism".into())
                    }
                }
                if let Some(old)=prior.exports.get(name){
                    let (_,row,mechanism_hash)=stored_record(&writer,prior,id,memory)?;
                    let (_,_,program_hash)=stored_record(&writer,prior,program,memory)?;
                    character_previous.insert(id.to_owned(),mechanism_hash);
                    character_previous.insert(program.to_owned(),program_hash);
                    if old.object.to_string()!=id||row["payload"]["program"]!=program||
                        row["payload"]["contract"]!=record["payload"]["contract"]||projection(&old.policy)?!=q["exports"][name]["policy"]{
                        return Err("E_CONFLICT: Character extension binding changed".into())
                    }
                }else{
                    for key in [id,program]{
                        let key=SemanticId::from_str(key)?.key();
                        for root in prior.semantic_roots.values(){
                            if (MerkleMap{root:Some(*root)}).get(&writer,&key)?.is_some(){
                                return Err("E_IDENTITY: Character study would replace prior knowledge".into())
                            }
                        }
                    }
                }
            }
        }
        let mut canonical_records=BTreeMap::<String,Value>::new();let mut canonical_receipt=Value::Null;let mut canonical_accounting=Value::Null;
        let mut canonical_replacements=BTreeMap::<Digest,ChunkRef>::new();
        let mut canonical_profile_replacement:Option<(String,Digest)>=None;
        let mut learned_profile_replacement:Option<(String,Digest)>=None;
        let mut original_name_records=BTreeMap::<String,Value>::new();
        let mut learned_replacements=BTreeMap::<Digest,ChunkRef>::new();
        if q.get("canonicalSeriesMaintenance").is_some()&&q.get("canonicalMaintenance").is_some(){
            return Err("E_CONFLICT: one canonical maintenance transaction per guarded publication".into());
        }
        if let Some(action)=q.get("canonicalMaintenance").or_else(||q.get("canonicalSeriesMaintenance")){
            if crate::canonical_catalog::snapshot_operation(action){
                return Err("E_PERMISSION: canonical snapshots use the authenticated opening host's synchronization or migration capability".into());
            }
            if profile!=Profile::Knowledge(7)||expected.is_none()||q.get("nexusOriginals").is_some()||
                q["chunks"].as_array().is_none_or(|v|!v.is_empty())||
                q["exports"].as_object().is_none_or(|v|!v.is_empty())||
                ["objects","assertions","relations","mechanisms"].iter().any(|table|q["records"][*table].as_object().is_none_or(|v|!v.is_empty()))||
                ["ownedRoots","evidenceRoots","validationReceipts"].iter().any(|key|q.get(*key).is_some_and(|v|!v.is_null()&&v.as_array().is_none_or(|a|!a.is_empty())))||
                q.get("dependencies").is_some()||q.get("discovery").is_some(){
                return Err("E_PERMISSION: isolated owner-authorized canonical K07 maintenance on existing revision".into());
            }
            let object=manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual K07 profile")?.object.to_string();
            let(_,root,old_profile_hash)=stored_record(&writer,&manifest,&object,memory)?;
            let maintenance=if q.get("canonicalMaintenance").is_some(){crate::canonical_catalog::maintain(writer.writer,&manifest.semantic_roots,&root,action,namespace,writer.budget.get_mut())?}
                else{crate::canonical_series::maintain(writer.writer,&root,action,namespace,writer.budget.get_mut())?};
            canonical_accounting=writer.budget.get_mut().receipt();
            match maintenance{
                crate::canonical_series::Maintenance::Unchanged(mut result)=>{
                    result["revision"]=json!(expected.ok_or("E_STALE")?.to_string());result["canonicalIndexAccounting"]=canonical_accounting;return Ok(result);
                }
                crate::canonical_series::Maintenance::Changed{root,records,evidence,receipt,publication}=>{
                    if publication.is_some(){return Err("E_PERMISSION: external snapshot publication requires its authenticated opening host".into());}
                    if records.contains_key(&object)||root["id"]!=object{return Err("E_IDENTITY: canonical entity cannot replace the owning profile".into());}
                    for (id,record) in &records{
                        if record["type"]=="taxonomy:candidate"{
                            let semantic=SemanticId::from_str(id)?;
                            let prior=(MerkleMap{root:manifest.semantic_roots.get("objects").copied()}).get(&writer,&semantic.key())?
                                .map(|hash|->Result<Value>{let chunk=writer.get(hash)?;projection(&cbor::decode_bounded(&chunk.bytes,Default::default(),usize::try_from(memory/8)?)?)}).transpose()?;
                            if crate::canonical_catalog::changed_character_reference(prior.as_ref(),record){
                                return Err("E_PERMISSION: changed native Character associations require a host-selected signed K01 session".into());
                            }
                        }
                    }
                    canonical_records=records;canonical_records.insert(object.clone(),root);
                    canonical_profile_replacement=Some((object,old_profile_hash));
                    manifest.evidence_roots.extend(evidence);manifest.validation_receipts.clear();canonical_receipt=receipt;
                }
            }
        }
        let mut nexus_records=BTreeMap::<String,Value>::new();let mut nexus_receipts=Vec::new();let mut nexus_retained=0u64;
        if let Some(originals)=q.get("nexusOriginals"){
            let originals=originals.as_array().ok_or("E_TYPE: Nexus original acquisition list")?;
            for descriptor in originals{
                writer.budget.get_mut().branch()?;
                let id=operative::field(descriptor,"object")?;
                let semantic=SemanticId::from_str(id)?;
                if semantic.namespace!=namespace||nexus_records.contains_key(id)||q["records"]["objects"].get(id).is_some(){
                    return Err("E_IDENTITY: Nexus evidence target collides with existing construction object".into());
                }
                for root in manifest.semantic_roots.values(){
                    if (MerkleMap{root:Some(*root)}).get(&writer,&semantic.key())?.is_some(){
                        return Err("E_IDENTITY: Nexus evidence acquisition may not replace an existing semantic identity".into());
                    }
                }
                let(id,record,roots)=nexus_evidence(writer.writer,descriptor,namespace,writer.budget.get_mut(),limits)?;
                nexus_retained=nexus_retained.checked_add(crate::native_program::value_bytes(&record,memory/8,0)?+4096)
                    .filter(|n|*n<=memory/8).ok_or("E_RESOURCE_EXHAUSTED: Nexus evidence record retention")?;
                manifest.evidence_roots.extend(roots);
                nexus_receipts.push(json!({"object":id,"nexusId":record["payload"]["source"]["asset"],"sha256":record["payload"]["sha256"],
                    "bytes":record["payload"]["size"],"state":"byte-verified","trainingAdmission":"pending"}));
                nexus_records.insert(id,record);
            }
        }
        // A private owner-reviewed profile learning delta may update the
        // live semantic root without rebuilding unrelated executable
        // bodies. Preserve the exact existing closure topology and replace
        // only its actual old root. This is native materialization, never
        // an admission or an alternate authority for canonical content.
        if let Some(delta)=q.get("refreshLearningProfile").filter(|v|!v.is_null()){
            if existing.is_none()||profile==Profile::Knowledge(7)||!canonical_records.is_empty()||!nexus_records.is_empty()||
                q["chunks"].as_array().is_none_or(|v|!v.is_empty())||q["exports"].as_object().is_none_or(|v|!v.is_empty())||
                ["ownedRoots","evidenceRoots","validationReceipts"].iter().any(|k|q[*k].as_array().is_none_or(|v|!v.is_empty()))||
                q.get("dependencies").is_some()||q.get("discovery").is_some(){
                return Err("E_PERMISSION: isolated existing noncanonical owner profile learning delta".into());
            }
            let object=manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual owner profile")?.object.to_string();
            let(_,previous,old_hash)=stored_record(&writer,&manifest,&object,memory)?;
            let changed=q["records"]["objects"].as_object().filter(|v|v.len()==1).and_then(|v|v.get(&object))
                .ok_or("E_PERMISSION: exact single profile learning record")?;
            if delta["object"]!=object||delta["previous"]!=old_hash.to_string()||
                ["assertions","relations","mechanisms"].iter().any(|table|q["records"][*table].as_object().is_none_or(|v|!v.is_empty()))||
                changed["type"]!="asterion:profile"||changed["id"]!=previous["id"]||changed["authority"]!=previous["authority"]||
                changed["payload"]["operations"]!=previous["payload"]["operations"]||changed["payload"]["content"]!=previous["payload"]["content"]{
                return Err("E_INTEGRITY: learning delta changes actual owner, profile identity, layout or executable interface".into());
            }
            learned_profile_replacement=Some((object,old_hash));
        }

        // A later actual owner naming is a narrow signed original-identity
        // operation, not a learned identity replacement. Derive the only
        // changed value from the exact previous native root and retain every
        // representation, operation, provenance and unrelated record.
        if let Some(name)=q.get("nameOriginalCharacter"){
            if profile!=Profile::Knowledge(1)||existing.is_none()||learned_profile_replacement.is_some()||
                !canonical_records.is_empty()||!nexus_records.is_empty()||
                ["objects","assertions","relations","mechanisms"].iter().any(|k|q["records"][*k].as_object().is_none_or(|v|!v.is_empty()))||
                q["chunks"].as_array().is_none_or(|v|!v.is_empty())||q["exports"].as_object().is_none_or(|v|!v.is_empty())||
                ["ownedRoots","evidenceRoots","validationReceipts"].iter().any(|k|q[*k].as_array().is_none_or(|v|!v.is_empty()))||
                q.get("dependencies").is_some()||q.get("discovery").is_some()||
                q.get("sourcePack").is_some()||q.get("nexusOriginals").is_some(){
                return Err("E_PERMISSION: isolated signed original Character naming".into());
            }
            let discovery=crate::native_session::projection_bounded(&manifest.discovery,memory/8)?;
            let object=manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual owner profile")?.object.to_string();
            let(_,previous,old_hash)=stored_record(&writer,&manifest,&object,memory)?;
            let previous=named_original_profile(&discovery,name,previous)?;
            learned_profile_replacement=Some((object.clone(),old_hash));
            original_name_records.insert(object,previous);
        }
        // A compact signed profile must not be undermined by a later
        // resource-only edit that omits the profile from this construction.
        if profile==Profile::Knowledge(3)&&existing.is_some(){
            let prior_manifest=&existing.as_ref().ok_or("E_INTEGRITY: retained Theme")?.manifest().manifest;
            if let Some(export)=prior_manifest.exports.get("asterion.profile"){
                let(_,old,_)=stored_record(&writer,prior_manifest,&export.object.to_string(),memory)?;
                let study=&old["payload"]["data"]["visualStudy"];
                if preserved_study::compact_theme(study){
                    for role in ["originals","surveys"]{
                        for row in study[role].as_array().ok_or("E_INTEGRITY: signed Theme evidence roster")?{
                            let id=operative::field(row,"resource")?;
                            if let Some(updated)=q["records"]["objects"].get(id){
                                let(_,previous,_)=stored_record(&writer,prior_manifest,id,memory)?;
                                if updated!=&previous{return Err("E_CONFLICT: a prior signed Theme row resource cannot be replaced".into())}
                            }
                        }
                    }
                }
            }
        }
        let mut records=BTreeMap::<String,(String,Value,Digest)>::new();let mut retained_records=0u64;
        for table in ["objects","assertions","relations","mechanisms"]{
            let values=q["records"][table].as_object().ok_or("E_TYPE: required four native record tables")?;
            let mut index=MerkleMap{root:manifest.semantic_roots.get(table).copied()};
            for (id,record) in values.iter().chain(nexus_records.iter().filter(|_|table=="objects"))
                .chain(canonical_records.iter().filter(|_|table=="objects"))
                .chain(original_name_records.iter().filter(|_|table=="objects")){
                writer.budget.get_mut().branch()?;
                let size=crate::native_program::value_bytes(record,memory/8,0)?;
                retained_records=retained_records.checked_add(size+512).filter(|n|*n<=memory/8).ok_or("E_RESOURCE_EXHAUSTED: construction record table retention")?;
                writer.budget.get_mut().charge(size.div_ceil(16)+1,0)?;
                let semantic=SemanticId::from_str(id)?;
                if semantic.namespace!=namespace||record["id"]!=*id||record["type"].as_str().is_none_or(str::is_empty)||record.get("payload").is_none(){
                    return Err("E_TYPE: native record identity/type/payload".into());
                }
                let expected_kind=match table{"objects"=>"Object","assertions"=>"Assertion","relations"=>"Relation",_=>"Mechanism"};
                if record["kind"]!=expected_kind{return Err("E_TYPE: semantic foundation kind".into());}
                for(other,root)in &manifest.semantic_roots{
                    if other!=table&&(MerkleMap{root:Some(*root)}).get(&writer,&semantic.key())?.is_some(){
                        return Err("E_IDENTITY: update changes an existing semantic foundation kind".into());
                    }
                }
                let old_hash=if canonical_records.contains_key(id){index.get(&writer,&semantic.key())?}else{None};
                if let Some(hash)=old_hash{
                    let chunk=writer.get(hash)?;let old=projection(&cbor::decode_bounded(&chunk.bytes,Default::default(),usize::try_from(memory/8)?)?)?;
                    crate::canonical_catalog::preserve_semantic_identity(Some(&old),record)?;
                }
                if table=="objects"&&!canonical_records.contains_key(id){
                    let old=index.get(&writer,&semantic.key())?.map(|hash|->Result<Value>{
                        let chunk=writer.get(hash)?;projection(&cbor::decode_bounded(&chunk.bytes,Default::default(),usize::try_from(memory/8)?)?)
                    }).transpose()?;
                    if profile==Profile::Knowledge(7){
                        crate::canonical_series::protect_generic_change(old.as_ref(),record)?;
                        if crate::canonical_catalog::changed_character_reference(old.as_ref(),record){
                            return Err("E_PERMISSION: changed native Character associations require a host-selected signed K01 session".into());
                        }
                    }
                    crate::canonical_catalog::preserve_semantic_identity(old.as_ref(),record)?;
                    if profile==Profile::Knowledge(1)&&record["type"]=="asterion:profile"{
                        if let Some(prior)=old.as_ref(){
                            let identity=&prior["payload"]["data"]["character"]["identity"]["canonicalForm"];
                            if !identity.is_null()&&identity!=&record["payload"]["data"]["character"]["identity"]["canonicalForm"]{
                                return Err("E_IDENTITY: Character revision cannot replace its canonical identity".into())
                            }
                            crate::native_session::preserve_character_voice(&prior["payload"],&record["payload"])?;
                        }
                    }
                    if profile==Profile::Knowledge(3)&&record["type"]=="asterion:profile"{
                        let next=&record["payload"]["data"]["visualStudy"];
                        preserved_study::verify_theme_resources(&writer,&manifest,&q["records"]["objects"],next,
                            memory,cancel,&|work|writer.budget.borrow_mut().charge(work,0))?;
                    }
                    if let Some(prior)=old.as_ref().filter(|v|v["type"]=="asterion:profile"&&v["payload"]["data"]["visualStudy"].is_object()){
                        let prev=&prior["payload"]["data"]["visualStudy"];
                        let next=&record["payload"]["data"]["visualStudy"];
                        let before=prev["originals"].as_array().ok_or("E_INTEGRITY: previous study evidence")?;
                        let after=next["originals"].as_array().ok_or("E_INCOMPLETE: successor evidence")?;
                        check_rebind(prev,next,&q["dependencies"])?;
                        if profile==Profile::Knowledge(2){
                            crate::knowledge_proportions::preserve_comparison(prev,next)?;
                        }
                        let retained=preserved_study::originals(profile,prev,next,before,after,writer.budget.get_mut())?;
                        if !preserved_study::surveys(profile,prev,next,writer.budget.get_mut())?||
                            prev["meshes"].as_array().is_some_and(|old|next["meshes"].as_array().is_none_or(|new|!new.starts_with(old)))||
                            prev["written"].as_array().is_some_and(|old|next["written"].as_array().is_none_or(|new|!new.starts_with(old)))||
                            next["previousRevision"]!=q["expectedRevision"]||!retained{
                            return Err("E_CONFLICT: study revision must retain exact originals, operator dependencies and parent".into())
                        }
                    }
                    crate::native_session::protect_operational_memory(old.as_ref(),record)?;
                }
                // Content-addressed enrichment keeps unchanged records and
                // Merkle paths exactly as signed in the predecessor.
                if existing.is_some() && canonical_records.is_empty() && learned_profile_replacement.is_none() &&
                    nexus_records.is_empty() && matches!(profile,Profile::Knowledge(1..=6)){
                    if let Some(hash)=index.get(&writer,&semantic.key())?{
                        let encoded=cbor::encode(&native_value(record)?,Default::default())?;
                        if Digest::chunk(table_kind(table)?,&encoded)==hash{
                            if records.insert(id.clone(),(table.into(),record.clone(),hash)).is_some(){
                                return Err("E_ID: repeated retained record".into())
                            }
                            continue
                        }
                    }
                }
                let bytes=cbor::encode(&native_value(record)?,Default::default())?;let hash=writer.put(table_kind(table)?,&bytes)?;
                if let Some(old)=old_hash{canonical_replacements.insert(old,ChunkRef{digest:hash,kind:table_kind(table)?,raw_bytes:bytes.len()as u64});}
                if let Some((object,old))=&learned_profile_replacement{
                    if table=="objects"&&id==object{learned_replacements.insert(*old,ChunkRef{digest:hash,kind:ChunkKind::OBJECT,raw_bytes:bytes.len()as u64});}
                }
                if table=="objects"&&nexus_records.contains_key(id){manifest.evidence_roots.insert(hash);}
                index=index.insert(&mut writer,&semantic.key(),hash)?;
                if records.insert(id.clone(),(table.into(),record.clone(),hash)).is_some(){return Err("E_ID: ID occurs in multiple semantic tables".into());}
            }
            if let Some(root)=index.root{manifest.semantic_roots.insert(table.into(),root);}
        }
        if canonical_records.is_empty(){
            if let Some(existing)=&existing{
                let mut writes=records.keys().cloned().collect::<BTreeSet<_>>();
                crate::canonical_catalog::synchronize_candidate_indexes(&mut writer,&existing.manifest().manifest,&mut manifest,&mut writes,memory)?;
                if let Some(profile)=manifest.exports.get("asterion.profile"){
                    let id=profile.object.to_string();if writes.contains(&id){records.insert(id.clone(),stored_record(&writer,&manifest,&id,memory)?);}
                }
            }
        }
        // Retained records can be referenced by an update without copying or
        // degrading their original canonical representation.
        let mut lookup=|id:&str|->Result<(String,Value,Digest)>{
            if let Some(r)=records.get(id){return Ok(r.clone());}
            stored_record(&writer,&manifest,id,memory)
        };
        let export_specs=q["exports"].as_object().ok_or("E_INCOMPLETE: native exports")?;
        if matches!(profile,Profile::Knowledge(_)){
            if let Some(previous)=&existing{
                if let Some(next)=export_specs.get("asterion.profile"){
                    if previous.manifest().manifest.exports.get("asterion.profile").is_none_or(|old|
                        next["object"].as_str()!=Some(old.object.to_string().as_str())){
                        return Err("E_IDENTITY: Knowledge enrichment must retain its independent profile object".into());
                    }
                }
            }
        }
        let mut pending_exports=Vec::new();let mut pending_export_bytes=0u64;
        for(name,descriptor)in export_specs{
            writer.budget.borrow_mut().branch()?;
            let object=SemanticId::from_str(operative::field(descriptor,"object")?)?;
            if object.namespace!=namespace{return Err("E_AUTHORITY: foreign export".into());}
            let object_id=object.to_string();
            let mut pending=BTreeSet::from([object_id.clone()]);let mut seen=BTreeSet::new();let mut edges=BTreeMap::new();
            let mut owned_contract=None;
            if let Some(roots)=descriptor["closureRoots"].as_array(){for root in roots{
                if let Some(id)=root["id"].as_str(){pending.insert(id.to_owned());}
                else{let reference=ChunkRef::from_value(&native_value(root)?)?;reference.verify(&writer.get(reference.digest)?)?;edges.insert(reference.digest,reference);}
            }}
            while let Some(id)=pending.pop_first(){
                writer.budget.borrow_mut().branch()?;
                if !seen.insert(id.clone()){continue;}
                if (seen.len()as u64+pending.len()as u64+edges.len()as u64).checked_mul(512).is_none_or(|n|n>memory/8){return Err("E_RESOURCE_EXHAUSTED: semantic closure extent".into());}
                let semantic=SemanticId::from_str(&id)?;if semantic.namespace!=namespace{continue;}
                let(table,value,hash)=lookup(&id)?;let chunk=writer.get(hash)?;if chunk.kind!=table_kind(&table)?{return Err("E_INTEGRITY: semantic closure kind".into());}
                if id==object_id&&table=="mechanisms"{
                    let contract=value.get("payload").or_else(||value.get("value"))
                        .and_then(|mechanism|mechanism.get("contract")).ok_or("E_INCOMPLETE: owned export contract")?;
                    let extent=crate::native_program::value_bytes(contract,memory/8,0)?;
                    writer.budget.borrow_mut().charge(extent.div_ceil(16)+1,0)?;
                    let typed:operative::contracts::Contract=serde_json::from_value(contract.clone())?;
                    let encoded=cbor::encode(&native_value(contract)?,Default::default())?;
                    let raw_digest=Digest::chunk(ChunkKind::NATIVE,&encoded);
                    // Match invocation's precisely defined compatibility rule:
                    // an old constructor can retain the exact typed projection,
                    // but no other change to the original authority is admitted.
                    let normalized=serde_json::to_value(&typed)?;
                    let normalized_extent=crate::native_program::value_bytes(&normalized,memory/8,0)?;
                    writer.budget.borrow_mut().charge(normalized_extent.div_ceil(16)+1,0)?;
                    let normalized_bytes=cbor::encode(&native_value(&normalized)?,Default::default())?;
                    owned_contract=Some((raw_digest,Digest::chunk(ChunkKind::NATIVE,&normalized_bytes)));
                }
                edges.insert(hash,ChunkRef::from_chunk(&chunk));semantic_references(&value,&mut pending);
            }
            pending_export_bytes=pending_export_bytes.checked_add(crate::native_program::value_bytes(descriptor,memory/8,0)?)
                .and_then(|n|n.checked_add((edges.len()as u64).checked_mul(256)?)).and_then(|n|n.checked_add(1024))
                .filter(|n|*n<=memory/8).ok_or("E_RESOURCE_EXHAUSTED: pending executable closure retention")?;
            pending_exports.push((name.clone(),object,descriptor.clone(),edges.into_values().collect::<Vec<_>>(),owned_contract));
        }
        drop(lookup);
        for(name,object,descriptor,edges,owned_contract)in pending_exports{
            let contract=if let Some(hash)=descriptor["contract"].as_str(){Digest::from_str(hash)?}else{
                // Validate the typed semantics without replacing the exact
                // authored contract with a Rust serde projection. Set order,
                // explicit defaults and original signed field presence are
                // part of the retained native record's byte authority.
                let authored=&descriptor["contract"];
                let _:operative::contracts::Contract=serde_json::from_value(authored.clone())?;
                writer.put(ChunkKind::NATIVE,&cbor::encode(&native_value(authored)?,Default::default())?)?
            };
            if owned_contract.is_some_and(|(raw,normalized)|raw!=contract&&normalized!=contract){
                return Err("E_INTEGRITY: export contract differs from its owned mechanism before signing".into());
            }
            if writer.get(contract)?.kind!=ChunkKind::NATIVE{
                return Err("E_INTEGRITY: export contract must name native contract bytes".into());
            }
            let closure=if let Some(hash)=descriptor["closure"].as_str(){Digest::from_str(hash)?}else{
                let closure=Closure{operation:name.clone(),roots:edges.into_iter().map(|target|Edge{target,class:DependencyClass::Operative,scope:name.clone()}).collect()};
                writer.put(ChunkKind::CLOSURE,&closure.bytes()?)?
            };
            manifest.exports.insert(name,Export{object,contract,closure,policy:native_value(&descriptor["policy"])?});
        }
        if let Some((_,old_hash))=canonical_profile_replacement{
            crate::canonical_catalog::refresh_changed_closures(&mut writer,&mut manifest,&canonical_replacements,old_hash)?;
        }
        if let Some(old)=character_profile_previous{
            if !character_previous.is_empty(){
                let mut replacements=BTreeMap::new();
                for (id,previous) in character_previous{
                    let (_,_,next)=records.get(&id).ok_or("E_INTEGRITY: sparse Character record replacement")?;
                    if previous!=*next{
                        let chunk=writer.get(*next)?;
                        replacements.insert(previous,ChunkRef::from_chunk(&chunk));
                    }
                }
                if !replacements.is_empty(){
                    // The existing exact closure relinker changes only
                    // operative edges to those actual six replacements.
                    // An unrelated export keeps its existing digest.
                    crate::canonical_catalog::refresh_changed_closures(&mut writer,&mut manifest,&replacements,old)?;
                }
            }
        }
        if let Some((_,old))=learned_profile_replacement{
            if learned_replacements.len()!=1{return Err("E_INTEGRITY: actual learned profile replacement missing".into());}
            crate::canonical_catalog::refresh_changed_closures(&mut writer,&mut manifest,&learned_replacements,old)?;
        }
        manifest.owned_roots.extend(roots(&q["ownedRoots"])?);manifest.evidence_roots.extend(roots(&q["evidenceRoots"])?);
        if !roots(&q["validationReceipts"])?.is_empty(){
            // This constructor has no existing independent candidate-binding
            // verifier for arbitrary receipt hashes. Actual protected review
            // is retained by the evolution authority and its witnessed
            // publication transaction; hashes alone cannot claim acceptance.
            return Err("E_EVALUATION: raw validation receipt roots have no admitted exact-candidate verification path".into());
        }
        if let Some(dependencies)=q["dependencies"].as_array(){
            manifest.dependencies=dependencies.iter().map(|d|Ok(DependencyPin{namespace:operative::field(d,"namespace")?.parse()?,revision:operative::field(d,"revision")?.parse()?,
                manifest_chunk:operative::field(d,"manifestChunk")?.parse()?,class:DependencyClass::from_code(d["class"].as_u64().ok_or("E_TYPE: dependency class")?)?,policy:native_value(&d["policy"])?})).collect::<Result<_>>()?;
        }
        if q.get("discovery").is_some(){manifest.discovery=native_value(&q["discovery"])?;}
        let export=manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: native profile export")?;
        // An update can submit only changed records. Admission still sees the
        // complete resulting profile closure, including unchanged native
        // resources and mechanisms retained in the persistent semantic maps.
        let mut pending=BTreeSet::from([export.object.to_string()]);let mut seen=BTreeSet::new();
        while let Some(id)=pending.pop_first(){
            writer.budget.get_mut().branch()?;
            if !seen.insert(id.clone()){continue;}
            if (seen.len()as u64+pending.len()as u64).checked_mul(512).is_none_or(|n|n>memory/8){return Err("E_RESOURCE_EXHAUSTED: profile semantic closure".into());}
            if SemanticId::from_str(&id)?.namespace!=namespace{continue;}
            if !records.contains_key(&id){let record=stored_record(&writer,&manifest,&id,memory)?;
                let size=crate::native_program::value_bytes(&record.1,memory/8,0)?;
                retained_records=retained_records.checked_add(size+512).filter(|n|*n<=memory/8).ok_or("E_RESOURCE_EXHAUSTED: retained profile admission records")?;
                records.insert(id.clone(),record);
            }
            semantic_references(&records.get(&id).ok_or("E_INCOMPLETE: profile record")?.1,&mut pending);
        }
        let (_,root,_)=records.get(&export.object.to_string()).ok_or("E_INCOMPLETE: constructed profile root")?;
        let body=&root["payload"];
        let mut snapshot=json!({"profile":profile.to_string(),"namespace":namespace.to_string(),"revision":expected.map(|x|x.to_string()).unwrap_or_default(),
            "content":body["content"],"data":body["data"],"operations":body["operations"],"objects":{},"assertions":{},"relations":[],"mechanisms":{},"resources":{}});
        if let Some(data)=body["data"].as_object(){for(key,value)in data{if snapshot.get(key).is_none(){snapshot[key]=value.clone();}}}
        for(id,(table,record,_))in &records{
            if table=="relations"{snapshot[table].as_array_mut().ok_or("E_INTERNAL")?.push(record.clone());}
            else{snapshot[table][id]=record.clone();}
            if record["payload"]["chunks"].is_array()&&record["payload"]["size"].is_u64(){snapshot["resources"][id]=record["payload"].clone();}
        }
        writer.budget.get_mut().charge(retained_records.checked_mul(32).ok_or("E_LIMIT: native structural admission work")?,0)?;
        let admission=crate::derivatives::validate_bounded(&snapshot,&json!({"method":"derivativeValidate"}),writer.budget.get_mut())?;
        let profile_valid=admission["state"]=="structurally-admissible";
        if (!profile_valid&&!(clinical.is_some()&&incomplete_parent&&missing_only_clinical(&admission)))||
            (profile_valid&&incomplete_parent){
            return Err(format!("E_INCOMPLETE: native profile {}",admission).into());
        }
        if let Some(marker)=clinical{
            let cbor::Value::Map(fields)=&mut manifest.discovery else{
                return Err("E_TYPE: private clinical discovery must remain the original signed map".into());
            };
            fields.retain(|(key,_)|!matches!(key,cbor::Value::Text(s) if s=="privateClinicalDraft"));
            fields.push((cbor::Value::text("privateClinicalDraft"),native_value(marker)?));
        }
        // Closure verification here checks real materialized bytes. It does
        // not assert production competence or substitute empirical release.
        let epoch=q["authorityEpoch"].as_u64().unwrap_or_else(||existing.as_ref().and_then(|r|r.manifest().signatures.iter().map(|s|s.scope.epoch).max()).unwrap_or(0));
        let signed=crate::native_storage::sign(manifest,AuthorityScope::publication(namespace,epoch),key,writer.budget.get_mut())?;
        crate::native_storage::authorize(&signed,&trust,writer.budget.get_mut())?;
        neutral::closure::plan_metered(&writer,&signed.manifest.required_roots(true),neutral::closure::Limits{
            chunks:limits.directory_entries,memory_bytes:memory/2,bytes:limits.closure_bytes,include_replay:true,..Default::default()},cancel,&|work|writer.budget.borrow_mut().charge(work,0))?;
        let revision=crate::native_storage::revision(&signed.manifest,writer.budget.get_mut())?;
        let object=signed.manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: native profile export")?.object.to_string();
        let maximum=q["maximumCandidateBytes"].as_u64().unwrap_or(limits.closure_bytes);
        let commit=crate::native_storage::commit(writer.writer,signed,&trust,writer.budget.get_mut(),memory,maximum)?;
        let manifest_chunk=commit.manifest_digest.to_string();
        Ok(json!({"path":path,"namespace":namespace.to_string(),"revision":revision.to_string(),"profile":profile.to_string(),
            "object":object,"manifestChunk":manifest_chunk,
            "nativeProfileValid":profile_valid,"closureVerified":true,"profileAdmission":admission,
            "empiricalReleaseVerified":false,"implementationComplete":false,"nexusOriginalReceipts":nexus_receipts,
            "canonicalMaintenance":canonical_receipt,"canonicalIndexAccounting":canonical_accounting,
            "canonicalSeriesMaintenance":if q.get("canonicalSeriesMaintenance").is_some(){canonical_receipt.clone()}else{Value::Null}}))
    })();
    drop(writer);
    drop(raw_writer);
    match outcome{
        Ok(result)=>{
            if let Some(staging)=&staging{
                // hard_link is atomic create-only, so a concurrent destination
                // creator cannot be overwritten by this publication.
                if let Err(error)=std::fs::hard_link(staging,path){let _=std::fs::remove_file(staging);return Err(error.into());}
                std::fs::remove_file(staging)?;
                #[cfg(unix)] std::fs::File::open(path.parent().filter(|p|!p.as_os_str().is_empty()).unwrap_or(Path::new(".")))?.sync_all()?;
            }Ok(result)
        }
        Err(error)=>{if let Some(staging)=staging{let _=std::fs::remove_file(staging);}Err(error)}
    }
}

fn file_hash(path:&Path,maximum:u64,budget:&mut operative::Budget<'_>)->Result<(String,u64)>{
    let mut file=std::fs::File::open(path)?;let size=file.metadata()?.len();
    if size>maximum{return Err("E_RESOURCE_EXHAUSTED: candidate byte grant".into());}
    let mut digest=Sha256::new();let mut total=0u64;let mut block=[0u8;65536];
    while total<size{
        let count=(size-total).min(block.len()as u64);budget.charge(count.checked_mul(2).ok_or("E_LIMIT: candidate hash work")?+1,count)?;
        file.read_exact(&mut block[..usize::try_from(count)?])?;digest.update(&block[..usize::try_from(count)?]);total+=count;
    }
    budget.charge(1,1)?;if file.read(&mut block[..1])?!=0{return Err("E_INTEGRITY: candidate extent changed".into());}
    Ok((format!("{:x}",digest.finalize()),total))
}
/// Stage a complete actual file before independent execution/quality review.
/// This function does not move the final target or claim empirical acceptance.
pub fn stage_candidate(q:&Value,cancel:&AtomicBool)->Result<Value>{
    let mut limits=accounting::limits(q)?;
    let _admission=crate::host::admit_typed_operation(q,&mut limits)?;
    let mut budget=operative::Budget::new(limits,cancel);stage_candidate_standalone_metered(q,cancel,&mut budget)
}
pub(crate) fn stage_candidate_metered(q:&Value,cancel:&AtomicBool,budget:&mut operative::Budget<'_>)->Result<Value>{
    if q["construct"]!=true||q["edit"]!=true{return Err("E_PERMISSION: host candidate construction grant".into());}
    accounting::run(q,budget,|budget|{let key=accounting::key(q,budget)?;stage_candidate_inner(q,cancel,&key,budget)})
}
pub(crate) fn stage_candidate_standalone_metered(q:&Value,cancel:&AtomicBool,budget:&mut operative::Budget<'_>)->Result<Value>{
    if q["construct"]!=true||q["edit"]!=true{return Err("E_PERMISSION: host candidate construction grant".into());}
    accounting::run_report(q,budget,Some(crate::host::WireEffect::StageCandidate),|budget|{
        let key=accounting::key(q,budget)?;stage_candidate_inner(q,cancel,&key,budget)
    })
}
pub(crate) fn stage_candidate_owned_metered(q:&Value,cancel:&AtomicBool,key:&SigningKey,budget:&mut operative::Budget<'_>)->Result<Value>{
    accounting::run(q,budget,|budget|stage_candidate_inner(q,cancel,key,budget))
}
// Deliberately not a wire flag. Public construct/stage cannot opt into
// incomplete materialization or remove the private signed marker.
pub(crate) fn stage_clinical_panel(q:&Value,marker:&Value,cancel:&AtomicBool,budget:&mut operative::Budget<'_>)->Result<Value>{
    if q["construct"]!=true||q["edit"]!=true{return Err("E_PERMISSION: clinical candidate staging grant".into());}
    accounting::run(q,budget,|budget|{
        let key=accounting::key(q,budget)?;
        stage_variant(q,cancel,&key,budget,Some(marker))
    })
}
fn stage_candidate_inner(q:&Value,cancel:&AtomicBool,key:&SigningKey,budget:&mut operative::Budget<'_>)->Result<Value>{
    if q["standaloneSoundTrainingSeed"]==true{
        let prepared=crate::native_session::standalone_sound_seed_plan(q,budget).map_err(|e|format!("E05 signed source planning: {e}"))?;
        return stage_variant(&prepared,cancel,key,budget,None).map_err(|e|format!("E05 signed source materialization: {e}").into());
    }
    if q["standaloneAnimationTrainingSeed"]==true{
        let prepared=crate::native_session::standalone_animation_seed_plan(q,budget).map_err(|e|format!("E04 signed source planning: {e}"))?;
        return stage_variant(&prepared,cancel,key,budget,None).map_err(|e|format!("E04 signed source materialization: {e}").into());
    }
    if q["standaloneGeometryTrainingSeed"]==true{
        let prepared=crate::native_session::standalone_geometry_seed_plan(q,budget).map_err(|e|format!("E03 signed source planning: {e}"))?;
        return stage_variant(&prepared,cancel,key,budget,None).map_err(|e|format!("E03 signed source materialization: {e}").into());
    }
    if q["standaloneSpatialEnrollmentSuccessor"]==true{
        let prepared=crate::owned_spatial_enrollment::stage_plan(q,budget)?;
        return stage_variant(&prepared,cancel,key,budget,None);
    }
    if q["standaloneImageEnrollmentSuccessor"]==true{
        let prepared=crate::owned_artwork_corpus::enrollment::stage_plan(q,budget)?;
        return stage_variant(&prepared,cancel,key,budget,None);
    }
    if q["standaloneImageTrainingSeed"]==true{
        let prepared=crate::native_session::standalone_image_seed_plan(q,budget).map_err(|e|format!("Image signed source planning: {e}"))?;
        return stage_variant(&prepared,cancel,key,budget,None).map_err(|e|format!("Image signed source materialization: {e}").into());
    }
    stage_variant(q,cancel,key,budget,None)
}
fn stage_variant(q:&Value,cancel:&AtomicBool,key:&SigningKey,budget:&mut operative::Budget<'_>,
        clinical:Option<&Value>)->Result<Value>{
    if q["construct"]!=true||q["edit"]!=true{return Err("E_PERMISSION: host candidate construction grant".into());}
    let staging=Path::new(operative::field(q,"stagingPath")?);let target=Path::new(operative::field(q,"path")?);
    if staging==target||staging.exists(){return Err("E_CONFLICT: candidate staging must be a separate unused destination".into());}
    let trust=trust(q)?;let maximum=q["maximumCandidateBytes"].as_u64().unwrap_or(ReadLimits::default().closure_bytes);
    // The outer grant also funds the completion receipt. Do not spend its
    // allowance on speculative record writes that will only be rejected at
    // commit. The scratch file starts empty, including for a materialized
    // baseline; every submitted byte is charged to the same parent meter.
    let outer_output=budget.limits.output_bytes;
    budget.limits.output_bytes=outer_output.min(budget.output_bytes.saturating_add(maximum));
    let outcome=retain_verified_candidate(staging,cancel,|scratch|{
        if let Some(expected)=q["expectedRevision"].as_str(){
            let base=Path::new(operative::field(q,"baseFile")?);
            let reader=crate::native_open::reader(base,crate::native_storage::limits(budget.limits.memory_bytes)?,Some(expected.parse()?),Some(&trust),budget)?;
            if reader.manifest().manifest.namespace.to_string()!=operative::field(q,"namespace")?{return Err("E_AUTHORITY: candidate baseline namespace".into());}
            crate::native_storage::materialize(&reader,scratch,&trust,budget,maximum)?;
        }
        let mut result=construct_variant(q,scratch,cancel,key,budget,clinical)?;
        if q["imageEnrollmentCandidate"]==true||q["spatialEnrollmentCandidate"]==true{
            // The staged container itself must retain the exact trusted old
            // revision. Validate both actual signed snapshots before its
            // filename can become visible; the user's old source is untouched.
            let previous:Digest=operative::field(q,"expectedRevision")?.parse()?;
            let next:Digest=operative::field(&result,"revision")?.parse()?;
            let limits=crate::native_storage::limits(budget.limits.memory_bytes)?;
            let old=crate::native_open::reader(scratch,limits,Some(previous),Some(&trust),budget)?;
            let new=crate::native_open::reader(scratch,limits,Some(next),Some(&trust),budget)?;
            if q["spatialEnrollmentCandidate"]==true{result["spatialEnrollmentSuccessor"]=crate::owned_spatial_enrollment::validate(&old,&new,budget)?;}
            else{result["imageEnrollmentSuccessor"]=crate::owned_artwork_corpus::enrollment::validate(&old,&new,budget)?;}
        }
        let (hash,bytes)=file_hash(scratch,maximum,budget)?;
        Ok((result,hash,bytes))
    });
    budget.limits.output_bytes=outer_output;
    let (mut result,hash,bytes)=outcome?;
    result["path"]=json!(staging);
    result["candidateFile"]=json!(staging);result["candidateSha256"]=json!(hash);result["candidateBytes"]=json!(bytes);
    result["targetPath"]=json!(target);result["state"]=json!("private_unpublished_candidate");result["published"]=json!(false);
    Ok(result)
}
// A materialized parent or an incomplete candidate must never survive under
// the caller-visible staging name. Verify the complete candidate under a
// private same-filesystem name, then expose it by a no-clobber hard link.
fn retain_verified_candidate<T>(staging:&Path,cancel:&AtomicBool,write:impl FnOnce(&Path)->Result<T>)->Result<T>{
    if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: candidate staging".into());}
    let parent=staging.parent().filter(|path|!path.as_os_str().is_empty()).unwrap_or(Path::new("."));
    let directory=tempfile::Builder::new().prefix(".asterion-stage-").tempdir_in(parent)?;
    let scratch=directory.path().join("candidate.asterion");
    let result=write(&scratch)?;
    if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: candidate staging".into());}
    std::fs::hard_link(&scratch,staging)?;
    #[cfg(unix)] std::fs::File::open(parent)?.sync_all()?;
    Ok(result)
}
#[cfg(test)]
mod stage_visibility_tests{
    use super::*;

    // The full enrolled topologies need more than the small generic default
    // construction work grant. The application supplies this explicit owner
    // resource envelope; no topology or checker is bypassed.
    fn source_seed_limits()->operative::Limits{
        // Match the minimum actual phone-owned initial source workspace:
        // one GiB of spendable store grants store*256 work and store*4 reads.
        // Keep the 256 MiB native memory target; do not reduce graph capacity.
        let store=1u64<<30;let mut limits=operative::Limits::signed_construction();
        limits.work=store*256;limits.read_bytes=store*4;limits.output_bytes=64<<20;limits
    }
    fn full_source_fixture_limits(prepared:&Value,retains_previous:bool)->Result<operative::Limits>{
        // The small source-planning request is not the materialized record
        // table. Native construction reserves eight resident request copies
        // plus eight times the retained record extent; an enrollment
        // successor also reopens the prior signed snapshot. Size these
        // fixtures from their actual decoded graph, not the old generic
        // 256 MiB query budget. No production cap or checker is bypassed.
        let mut limits=source_seed_limits();
        let extent=crate::native_program::value_bytes(prepared,u64::MAX,0)?;
        let copies=if retains_previous{24}else{16};
        let needed=extent.checked_mul(copies).and_then(|n|n.checked_add(64<<20))
            .ok_or("E_LIMIT: actual signed source fixture memory")?;
        limits.memory_bytes=limits.memory_bytes.max(needed);
        Ok(limits)
    }
    #[test]
    fn original_naming_never_replaces_identity_or_appearance()->Result<()>{
        let key="a".repeat(64);let identity=format!("original-project:{key}");
        let proof=json!({"autonomousOriginalCharacter":{"schema":"nexus.original-character-design/1","unnamedOriginal":true,
            "ownerAccepted":false,"independentIdentityAccepted":false,"identityKey":key,"identity":"private original"}});
        let before=json!({"payload":{"data":{"character":{"identity":{"name":"private original","canonicalForm":identity},"appearance":{"hair":"blue"}}},"operations":{}}});
        let name=json!({"identityKey":key,"name":"Élan"});
        let after=named_original_profile(&proof,&name,before.clone())?;
        let mut expected=before.clone();expected["payload"]["data"]["character"]["identity"]["name"]=json!("Élan");
        assert_eq!(after,expected);
        assert!(named_original_profile(&proof,&name,after).is_err());
        assert!(named_original_profile(&json!({}),&name,before.clone()).is_err());
        assert!(named_original_profile(&proof,&json!({"identityKey":"b".repeat(64),"name":"wrong"}),before).is_err());
        Ok(())
    }

    #[test]
    fn standalone_image_seeds_sign_real_source_only_profiles()->Result<()>{
        let cancel=AtomicBool::new(false);
        for profile in ["E01","E02"]{
            let directory=tempfile::tempdir()?;
            let namespace="12345678-1234-4234-8234-123456789abc";
            let key=SigningKey::from_bytes(&[17u8;32]);
            let public=key.verifying_key().to_bytes().iter().map(|n|format!("{n:02x}")).collect::<String>();
            let q=json!({"construct":true,"edit":true,"namespace":namespace,"profile":profile,
                "standaloneImageTrainingSeed":true,"authorityEpoch":1,"maximumCandidateBytes":64u64<<20,"budget":source_seed_limits(),
                "trustedKeys":{(namespace):[public]},"path":directory.path().join("unused.asterion"),
                "stagingPath":directory.path().join("private.asterion")});
            let mut budget=operative::Budget::new(source_seed_limits(),&cancel);
            let result=stage_candidate_owned_metered(&q,&cancel,&key,&mut budget)?;
            assert_eq!(result["profile"],profile);
            assert_eq!(result["nativeProfileValid"],true);
            assert_eq!(result["published"],false);
            assert_eq!(result["closureVerified"],true);
            assert_eq!(result["empiricalReleaseVerified"],false);
            let malicious=json!({"standaloneImageTrainingSeed":true,"profile":profile,"namespace":namespace,"records":{}});
            assert!(crate::native_session::standalone_image_seed_plan(&malicious,&mut budget).is_err());
        }
        Ok(())
    }

    #[test]
    fn private_image_enrollment_successor_retains_exact_previous_signed_source()->Result<()>{
        let cancel=AtomicBool::new(false);let directory=tempfile::tempdir()?;
        let namespace="12345678-1234-4234-8234-123456789abc";
        let key=SigningKey::from_bytes(&[17u8;32]);
        let public=key.verifying_key().to_bytes().iter().map(|n|format!("{n:02x}")).collect::<String>();
        let old_path=directory.path().join("old-source.asterion");
        let q=json!({"construct":true,"edit":true,"namespace":namespace,"profile":"E01",
            "standaloneImageTrainingSeed":true,"authorityEpoch":1,"maximumCandidateBytes":64u64<<20,"budget":source_seed_limits(),
            "trustedKeys":{(namespace):[public]},"path":directory.path().join("unused.asterion"),"stagingPath":old_path});
        let mut budget=operative::Budget::new(source_seed_limits(),&cancel);
        // Produce the actual historical signed enrollment envelope from the
        // unchanged source-only topology. No learned bank or fixture pixels.
        let mut prepared=crate::native_session::standalone_image_seed_plan(&q,&mut budget)?;
        let mechanism=prepared["exports"]["asterion.acquire.architecture"]["object"].as_str().unwrap().to_owned();
        let program=prepared["records"]["mechanisms"][&mechanism]["payload"]["program"].as_str().unwrap().to_owned();
        prepared["records"]["objects"][program]["payload"]["architectureLimits"]=json!({"maximum_nodes":15000,"maximum_parameters":12000,
            "maximum_tensor_elements":64u64<<20,"maximum_total_elements":512u64<<20});
        let grant=full_source_fixture_limits(&prepared,true)?;
        prepared["budget"]=serde_json::to_value(&grant)?;
        let mut budget=operative::Budget::new(grant.clone(),&cancel);
        let old=stage_candidate_owned_metered(&prepared,&cancel,&key,&mut budget)?;
        let previous_bytes=std::fs::read(&old_path)?;
        let next_path=directory.path().join("successor-source.asterion");
        let successor=json!({"construct":true,"edit":true,"namespace":namespace,"profile":"E01","standaloneImageEnrollmentSuccessor":true,
            "baseFile":old_path,"expectedRevision":old["revision"],"maximumCandidateBytes":64u64<<20,"budget":grant,
            "trustedKeys":q["trustedKeys"],"path":directory.path().join("unused-successor.asterion"),"stagingPath":next_path});
        let mut budget=operative::Budget::new(grant.clone(),&cancel);
        let next=stage_candidate_owned_metered(&successor,&cancel,&key,&mut budget)?;
        assert_eq!(next["published"],false);
        assert_eq!(next["imageEnrollmentSuccessor"]["parentRevision"],old["revision"]);
        assert_eq!(next["imageEnrollmentSuccessor"]["checkpointTransferred"],false);
        assert_eq!(std::fs::read(&old_path)?,previous_bytes);
        let trust=trust(&successor)?;
        let mut budget=operative::Budget::new(grant,&cancel);
        let old_reader=crate::native_open::reader(&next_path,ReadLimits::default(),Some(old["revision"].as_str().unwrap().parse()?),Some(&trust),&mut budget)?;
        let new_reader=crate::native_open::reader(&next_path,ReadLimits::default(),Some(next["revision"].as_str().unwrap().parse()?),Some(&trust),&mut budget)?;
        assert_eq!(crate::owned_artwork_corpus::enrollment::validate(&old_reader,&new_reader,&mut budget)?,next["imageEnrollmentSuccessor"]);
        Ok(())
    }
    #[test]
    fn standalone_geometry_seed_signs_actual_eight_role_source_without_publishing_a_model()->Result<()>{
        let cancel=AtomicBool::new(false);let directory=tempfile::tempdir()?;
        let namespace="12345678-1234-4234-8234-123456789abc";
        let key=SigningKey::from_bytes(&[17u8;32]);
        let public=key.verifying_key().to_bytes().iter().map(|n|format!("{n:02x}")).collect::<String>();
        let q=json!({"construct":true,"edit":true,"namespace":namespace,"profile":"E03",
            "standaloneGeometryTrainingSeed":true,"authorityEpoch":1,"maximumCandidateBytes":64u64<<20,"budget":source_seed_limits(),
            "trustedKeys":{(namespace):[public]},"path":directory.path().join("unused.asterion"),
            "stagingPath":directory.path().join("private.asterion")});
        let mut budget=operative::Budget::new(source_seed_limits(),&cancel);
        let prepared=crate::native_session::standalone_geometry_seed_plan(&q,&mut budget).map_err(|e|format!("E03 actual source plan test: {e}"))?;
        assert_eq!(prepared["discovery"]["standaloneGeometrySeed"]["profile"],"E03");
        assert!(prepared["exports"].get("construct/architecture/E03/main/geometry-corpus").is_some());
        assert!(prepared["exports"].get("acquire/prepare/observe/geometry/main/geometry-corpus").is_some());
        assert!(prepared["exports"].get("produce/geometry").is_none());
        let mut budget=operative::Budget::new(source_seed_limits(),&cancel);
        let result=stage_candidate_owned_metered(&q,&cancel,&key,&mut budget)?;
        assert_eq!(result["profile"],"E03");assert_eq!(result["nativeProfileValid"],true);
        assert_eq!(result["published"],false);assert_eq!(result["closureVerified"],true);
        assert_eq!(result["empiricalReleaseVerified"],false);
        let malicious=json!({"standaloneGeometryTrainingSeed":true,"profile":"E03","namespace":namespace,"records":{}});
        assert!(crate::native_session::standalone_geometry_seed_plan(&malicious,&mut budget).is_err());
        Ok(())
    }

    #[test]
    fn standalone_animation_seed_signs_actual_seven_role_source_without_publishing_a_model()->Result<()>{
        let cancel=AtomicBool::new(false);let directory=tempfile::tempdir()?;
        let namespace="12345678-1234-4234-8234-123456789abc";
        let key=SigningKey::from_bytes(&[17u8;32]);
        let public=key.verifying_key().to_bytes().iter().map(|n|format!("{n:02x}")).collect::<String>();
        let q=json!({"construct":true,"edit":true,"namespace":namespace,"profile":"E04",
            "standaloneAnimationTrainingSeed":true,"authorityEpoch":1,"maximumCandidateBytes":64u64<<20,"budget":source_seed_limits(),
            "trustedKeys":{(namespace):[public]},"path":directory.path().join("unused.asterion"),
            "stagingPath":directory.path().join("private.asterion")});
        let mut budget=operative::Budget::new(source_seed_limits(),&cancel);
        let prepared=crate::native_session::standalone_animation_seed_plan(&q,&mut budget).map_err(|e|format!("E04 actual source plan test: {e}"))?;
        assert_eq!(prepared["discovery"]["standaloneAnimationSeed"]["profile"],"E04");
        assert!(prepared["exports"].get("construct/architecture/E04/main/animation-corpus").is_some());
        assert!(prepared["exports"].get("acquire/prepare/observe/video/main/animation-corpus").is_some());
        assert!(prepared["exports"].get("produce/animation").is_none());
        let mut budget=operative::Budget::new(source_seed_limits(),&cancel);
        let result=stage_candidate_owned_metered(&q,&cancel,&key,&mut budget)?;
        assert_eq!(result["profile"],"E04");assert_eq!(result["nativeProfileValid"],true);
        assert_eq!(result["published"],false);assert_eq!(result["closureVerified"],true);
        assert_eq!(result["empiricalReleaseVerified"],false);
        let malicious=json!({"standaloneAnimationTrainingSeed":true,"profile":"E04","namespace":namespace,"records":{}});
        assert!(crate::native_session::standalone_animation_seed_plan(&malicious,&mut budget).is_err());
        Ok(())
    }

    #[test]
    fn standalone_sound_seed_signs_actual_six_role_source_without_publishing_a_model()->Result<()>{
        let cancel=AtomicBool::new(false);let directory=tempfile::tempdir()?;
        let namespace="12345678-1234-4234-8234-123456789abc";
        let key=SigningKey::from_bytes(&[17u8;32]);
        let public=key.verifying_key().to_bytes().iter().map(|n|format!("{n:02x}")).collect::<String>();
        let mut q=json!({"construct":true,"edit":true,"namespace":namespace,"profile":"E05",
            "standaloneSoundTrainingSeed":true,"authorityEpoch":1,"maximumCandidateBytes":64u64<<20,"budget":source_seed_limits(),
            "trustedKeys":{(namespace):[public]},"path":directory.path().join("unused.asterion"),
            "stagingPath":directory.path().join("private.asterion")});
        let mut budget=operative::Budget::new(source_seed_limits(),&cancel);
        let prepared=crate::native_session::standalone_sound_seed_plan(&q,&mut budget).map_err(|e|format!("E05 actual source plan test: {e}"))?;
        assert_eq!(prepared["discovery"]["standaloneSoundSeed"]["profile"],"E05");
        assert!(prepared["exports"].get("construct/architecture/E05/main/sound-corpus").is_some());
        assert!(prepared["exports"].get("acquire/prepare/observe/audio/main/sound-corpus").is_some());
        assert!(prepared["exports"].get("produce/sound").is_none());
        let grant=full_source_fixture_limits(&prepared,false)?;
        q["budget"]=serde_json::to_value(&grant)?;
        let mut budget=operative::Budget::new(grant,&cancel);
        let result=stage_candidate_owned_metered(&q,&cancel,&key,&mut budget)?;
        assert_eq!(result["profile"],"E05");assert_eq!(result["nativeProfileValid"],true);
        assert_eq!(result["published"],false);assert_eq!(result["closureVerified"],true);
        assert_eq!(result["empiricalReleaseVerified"],false);
        let malicious=json!({"standaloneSoundTrainingSeed":true,"profile":"E05","namespace":namespace,"records":{}});
        assert!(crate::native_session::standalone_sound_seed_plan(&malicious,&mut budget).is_err());
        Ok(())
    }

    #[test]
    fn failed_materialization_and_revoked_stage_leave_no_candidate()->Result<()>{
        let directory=tempfile::tempdir()?;
        let staging=directory.path().join("candidate.asterion");
        let cancel=AtomicBool::new(false);
        assert!(retain_verified_candidate::<()>(&staging,&cancel,|scratch|{
            std::fs::write(scratch,b"materialized baseline")?;
            assert!(!staging.exists());
            Err("E_INTEGRITY: independent bytes did not match".into())
        }).is_err());
        assert!(!staging.exists());
        assert!(retain_verified_candidate(&staging,&cancel,|scratch|{
            std::fs::write(scratch,b"constructed but revoked")?;
            cancel.store(true,Ordering::Release);
            Ok(())
        }).is_err());
        assert!(!staging.exists());
        assert_eq!(std::fs::read_dir(directory.path())?.count(),0);
        Ok(())
    }

    #[test]
    fn verified_stage_becomes_visible_once_without_clobbering()->Result<()>{
        let directory=tempfile::tempdir()?;
        let staging=directory.path().join("candidate.asterion");
        let cancel=AtomicBool::new(false);
        assert_eq!(retain_verified_candidate(&staging,&cancel,|scratch|{
            std::fs::write(scratch,b"verified candidate")?;
            assert!(!staging.exists());
            Ok(7)
        })?,7);
        assert!(retain_verified_candidate(&staging,&cancel,|scratch|{
            std::fs::write(scratch,b"abandoned different candidate")?;
            Ok(())
        }).is_err());
        assert_eq!(std::fs::read(staging)?,b"verified candidate");
        assert_eq!(std::fs::read_dir(directory.path())?.count(),1);
        Ok(())
    }
}
/// Publish exactly the independently inspected bytes under a stable target
/// lock. The private candidate is retained for its review/evidence lineage.
pub fn publish_candidate(q:&Value,cancel:&AtomicBool)->Result<Value>{
    let mut limits=accounting::limits(q)?;
    let _admission=crate::host::admit_typed_operation(q,&mut limits)?;
    let mut budget=operative::Budget::new(limits,cancel);publish_candidate_standalone_metered(q,cancel,&mut budget)
}
pub(crate) fn publish_candidate_metered(q:&Value,cancel:&AtomicBool,budget:&mut operative::Budget<'_>)->Result<Value>{
    accounting::run(q,budget,|budget|publish_candidate_inner(q,cancel,budget,|_,_|Ok(None)))
}
pub(crate) fn publish_candidate_metered_then<'a>(q:&Value,cancel:&AtomicBool,budget:&mut operative::Budget<'a>,
    after:impl FnOnce(&std::fs::File,&mut operative::Budget<'a>)->Result<Option<Value>>)->Result<Value>{
    accounting::run(q,budget,|budget|publish_candidate_inner(q,cancel,budget,after))
}
pub(crate) fn publish_candidate_standalone_metered(q:&Value,cancel:&AtomicBool,budget:&mut operative::Budget<'_>)->Result<Value>{
    accounting::run_report(q,budget,Some(crate::host::WireEffect::PublishCandidate),|budget|publish_candidate_inner(q,cancel,budget,|_,_|Ok(None)))
}
fn publish_candidate_inner<'a>(q:&Value,cancel:&AtomicBool,budget:&mut operative::Budget<'a>,
    after:impl FnOnce(&std::fs::File,&mut operative::Budget<'a>)->Result<Option<Value>>)->Result<Value>{
    use std::io::Write;use fs2::FileExt;
    if q["construct"]!=true||q["edit"]!=true||q["publicationGrant"]!=true{return Err("E_PERMISSION: host candidate publication capability".into());}
    let source=Path::new(operative::field(q,"candidateFile")?);let target=Path::new(operative::field(q,"path")?);
    if source==target{return Err("E_TYPE: candidate and publication target must be separate".into());}
    let namespace=NamespaceId::from_str(operative::field(q,"namespace")?)?;
    let revision=Digest::from_str(operative::field(q,"revision")?)?;let trust=trust(q)?;
    let mut candidate=std::fs::OpenOptions::new().read(true).open(source)?;
    FileExt::try_lock_shared(&candidate)?;
    let reader=crate::native_open::reader(source,crate::native_storage::limits(budget.limits.memory_bytes)?,None,Some(&trust),budget)?;
    deny_clinical_publication(&reader.manifest().manifest)?;
    let manifest=&reader.manifest().manifest;
    if manifest.profile==Some(Profile::Knowledge(1))&&manifest.parents.is_empty()&&
        matches!(&manifest.discovery,cbor::Value::Map(fields) if fields.iter().any(|(k,v)|
            matches!(k,cbor::Value::Text(id) if id=="nativeCreatorBinding")&&
            matches!(v,cbor::Value::Map(rows) if rows.iter().any(|(key,_)|
                matches!(key,cbor::Value::Text(id) if id=="clinicalPreparation"))))){
        return Err("E_PERMISSION: an initial clinical candidate requires its exact independent Creator review and publication".into());
    }
    if reader.revision()!=revision||reader.manifest().manifest.namespace!=namespace||q["manifestChunk"]!=reader.commit().manifest_digest.to_string(){
        return Err("E_STALE: reviewed candidate file identity changed".into());
    }
    budget.limits.memory_bytes=budget.limits.memory_bytes.checked_sub(reader.resident_bytes()?).filter(|n|*n>=1<<20)
        .ok_or("E_RESOURCE_EXHAUSTED: publication candidate retention")?;
    let maximum=q["maximumCandidateBytes"].as_u64().unwrap_or(ReadLimits::default().closure_bytes);
    let closure_memory=budget.limits.memory_bytes/2;
    crate::native_storage::plan(&reader,&reader.manifest().manifest.required_roots(true),neutral::closure::Limits{
        bytes:maximum,memory_bytes:closure_memory,include_replay:true,..Default::default()},budget)?;
    let parent=target.parent().filter(|path|!path.as_os_str().is_empty()).unwrap_or(Path::new("."));
    let lock=std::fs::OpenOptions::new().read(true).write(true).create(true).truncate(false)
        .open(crate::native_open::publication_lock_path(target)?)?;
    FileExt::try_lock_exclusive(&lock)?;
    let expected=q["expectedRevision"].as_str().map(Digest::from_str).transpose()?;
    let target_lock=match std::fs::symlink_metadata(target){
        Ok(metadata)=>{
            if !metadata.file_type().is_file(){return Err("E_PATH: publication target must be an ordinary file".into());}
            let file=std::fs::OpenOptions::new().read(true).write(true).open(target)?;FileExt::try_lock_exclusive(&file)?;Some(file)
        }
        Err(error)if error.kind()==std::io::ErrorKind::NotFound=>None,
        Err(error)=>return Err(error.into()),
    };
    let existing=match std::fs::metadata(target){
        Ok(_)=>Some(crate::native_open::reader(target,crate::native_storage::limits(budget.limits.memory_bytes)?,None,Some(&trust),budget)?),
        Err(error)if error.kind()==std::io::ErrorKind::NotFound=>None,
        Err(error)=>return Err(error.into()),
    };
    budget.limits.memory_bytes=budget.limits.memory_bytes.checked_sub(existing.as_ref().map(Reader::resident_bytes).transpose()?.unwrap_or(0))
        .filter(|n|*n>=1<<20).ok_or("E_RESOURCE_EXHAUSTED: publication target retention")?;
    match (expected,&existing){
        (None,None)=>{},
        (Some(old),Some(existing))if existing.revision()==old&&existing.manifest().manifest.namespace==namespace=>{
            if !reader.manifest().manifest.parents.contains(&old){return Err("E_CONFLICT: candidate does not extend expected published parent".into());}
            if reader.manifest().manifest.profile!=existing.manifest().manifest.profile||reader.manifest().manifest.genesis!=existing.manifest().manifest.genesis{
                return Err("E_AUTHORITY: candidate changes independent identity or derivative".into());
            }
        }
        _=>return Err("E_CONFLICT: target changed before candidate publication".into()),
    }
    let object=reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: candidate profile")?.object.to_string();
    let mut staged=tempfile::NamedTempFile::new_in(parent)?;let mut hash=Sha256::new();let mut block=[0u8;65536];let mut bytes=0u64;
    let extent=candidate.metadata()?.len();if extent>maximum{return Err("E_RESOURCE_EXHAUSTED: candidate publication bytes".into());}
    while bytes<extent{
        if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: candidate publication".into());}
        let count=(extent-bytes).min(block.len()as u64);
        budget.charge(count.checked_mul(2).ok_or("E_LIMIT: publication copy work")?+1,count)?;crate::native_storage::retain(budget,count)?;
        let count=usize::try_from(count)?;candidate.read_exact(&mut block[..count])?;
        staged.write_all(&block[..count])?;hash.update(&block[..count]);bytes+=count as u64;
    }
    budget.charge(1,1)?;if candidate.read(&mut block[..1])?!=0{return Err("E_INTEGRITY: publication candidate extent changed".into());}
    let digest=format!("{:x}",hash.finalize());
    if digest!=operative::field(q,"candidateSha256")?{return Err("E_INTEGRITY: independently reviewed candidate bytes changed".into());}
    staged.as_file().sync_all()?;
    if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: candidate publication promotion revoked".into());}
    crate::native_storage::authorize(reader.manifest(),&trust,budget)?;
    if existing.is_some(){
        let (file,temporary)=staged.keep()?;drop(file);let outcome=operative::durable::replace(&temporary,target);
        if outcome.is_err(){let _=std::fs::remove_file(&temporary);}outcome?;
    }else{staged.persist_noclobber(target)?;operative::durable::sync_directory(parent)?;}
    let manifest=reader.commit().manifest_digest.to_string();
    let mut result=json!({"path":target,"namespace":namespace.to_string(),"revision":revision.to_string(),"object":object,
        "manifestChunk":manifest,"sha256":digest,"bytes":bytes,"published":true,
        "byteIdenticalToReviewedCandidate":true,"empiricalReleaseVerified":false,"review":q["review"]});
    // A noncanonical host cache transition may fail after the exact source
    // head commits. The owner learning path then recovers this same head and
    // resumes the transition under this identical stable fence.
    if let Some(value)=after(&lock,budget)?{result["projectionCacheTransition"]=value;}
    drop(target_lock);Ok(result)
}
