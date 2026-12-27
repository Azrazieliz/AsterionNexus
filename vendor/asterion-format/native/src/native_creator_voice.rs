//! Retain actual historical Character-owned vocal state during enrichment.
//! The source is an exact signed K01 revision, never a proposed voice label.
//! Typed operator/resource records, owned closure bytes, export contracts and
//! dependency pins remain unchanged; new fit support can call the old law.
use super::*;
use neutral::identity::RevisionManifest;
#[path="native_artist_envelope.rs"] mod artist_envelope;

fn selectors(value:&Value)->Result<Vec<String>>{
    if value.is_null(){return Ok(Vec::new());}
    let mut seen=BTreeSet::new();let mut out=Vec::new();
    for value in value.as_array().ok_or("E_TYPE: actual retained vocal selectors")?{
        let id=value.as_str().ok_or("E_TYPE: actual retained vocal semantic identity")?;SemanticId::from_str(id)?;
        if !seen.insert(id){return Err("E_IDENTITY: duplicate actual retained vocal selector".into());}out.push(id.to_owned());
    }Ok(out)
}
fn chunk_roots(value:&Value,roots:&mut BTreeSet<Digest>,remaining:&mut usize)->Result<()>{
    *remaining=remaining.checked_sub(1).ok_or("E_RESOURCE_EXHAUSTED: actual vocal chunk-reference frontier")?;
    if let Some(chunk)=value.get("chunk").and_then(Value::as_str){roots.insert(chunk.parse()?);}
    match value{Value::Array(values)=>for value in values{chunk_roots(value,roots,remaining)?;},
        Value::Object(values)=>for value in values.values(){chunk_roots(value,roots,remaining)?;},_=>{}}Ok(())
}
fn dependency_value(manifest:&RevisionManifest)->Result<Value>{Ok(json!(manifest.dependencies.iter().map(|pin|->Result<Value>{Ok(json!({
    "namespace":pin.namespace.to_string(),"revision":pin.revision.to_string(),"manifestChunk":pin.manifest_chunk.to_string(),
    "class":format!("{:?}",pin.class),"policy":projection(&pin.policy)?}))}).collect::<Result<Vec<_>>>()?))}
fn header(store:&impl ChunkRead,manifest:&RevisionManifest,identity:&str,memory:u64)->Result<Value>{
    let profile=manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual retained Character profile")?.object.to_string();
    let(_,record,_)=store::record(store,manifest,&profile,memory)?;let payload=&record["payload"];
    let identities=selectors(&payload["content"]["character.identity"])?;
    if manifest.profile!=Some(Profile::Knowledge(1))||identities.len()!=1||payload["data"]["character"]["identity"]["canonicalForm"]!=identity{
        return Err("E_IDENTITY: vocal retention belongs to one unchanged canonical Character".into());
    }
    let(_,character,_)=store::record(store,manifest,&identities[0],memory)?;
    if character["payload"]["canonicalForm"]!=identity||character["payload"]["voice"]!=payload["data"]["character"]["voice"]||
        character["payload"]["voice"]!=payload["data"]["character"]["identity"]["voice"]{
        return Err("E_INTEGRITY: actual retained Character identity and operative vocal state disagree".into());
    }
    let samples=selectors(&payload["content"]["character.voice.samples"])?;
    let mechanisms=selectors(&payload["content"]["character.voice.mechanisms"])?;
    let public=payload["operations"]["character.voice"].clone();
    if samples.is_empty()&&mechanisms.is_empty()&&public.is_null(){return Ok(json!({}));}
    if let Some(public)=public.as_str(){
        if !mechanisms.iter().any(|id|id==public)||manifest.exports.get("character.voice").is_none_or(|export|export.object.to_string()!=public){
            return Err("E_INTEGRITY: actual public vocal law is not the selected signed Character export".into());
        }
    }
    let voice=&character["payload"]["voice"];
    if !voice.is_object()||voice["canonicalIdentity"]!=identity||voice["availability"]["canonicalIdentity"]!=identity||
        voice["availability"]["schema"]!="asterion.character-vocal-availability/1"||
        voice["availability"]["sampleObjects"]!=json!(samples)||voice["availability"]["mechanismObjects"]!=json!(mechanisms)||
        voice["availability"]["identityMechanism"]!=public{
        return Err("E_INCOMPLETE: historical vocal availability is not bound to its actual selected objects and law".into());
    }
    let mut representations=serde_json::Map::new();
    for(name,value)in character["payload"]["representations"].as_object().into_iter().flatten(){if name.starts_with("voice/"){representations.insert(name.clone(),value.clone());}}
    Ok(json!({"schema":"asterion.retained-vocal-knowledge/1","canonicalIdentity":identity,"source":{"namespace":manifest.namespace.to_string(),
        "revision":manifest.digest()?.to_string(),"profile":profile,"identityObject":identities[0]},"voice":voice,"sampleObjects":samples,
        "mechanismObjects":mechanisms,"publicOperation":public,"representations":representations,"dependencies":dependency_value(manifest)?,
        "claimsNewAcquisition":false,"currentIndependentAcceptance":"required"}))
}

impl NativeSession{
    pub(super) fn creator_capture_retained_voice(&self,configuration:&Value,state:&mut Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        if state.get("retainedVocalKnowledge").is_some(){return Ok(());}
        let request=&state["request"];let target=target(configuration,request)?;
        if request["derivative"]!="K01"||target["expectedRevision"].is_null(){state["retainedVocalKnowledge"]=json!({});return Ok(());}
        let(reader,_memory)=self.creator_child(Path::new(operative::field(target,"path")?),operative::field(target,"expectedRevision")?,configuration,b,None)?;
        if reader.source.namespace()!=operative::field(target,"namespace")?{return Err("E_AUTHORITY: actual prior Character namespace changed".into());}
        let manifest=&reader.source.reader.manifest().manifest;let memory=(b.limits.memory_bytes/4).min(self.available_memory()?/2);
        let _capture=self.reserve_external(memory)?;
        let mut captured={let checked=reader.source.reader.checked(|reference|{b.charge(reference.raw_bytes.div_ceil(16)+1,reference.raw_bytes)?;Ok(memory)},cancel);
            header(&checked,manifest,operative::field(request,"identity")?,memory)?};
        if captured.as_object().is_some_and(|fields|fields.is_empty()){state["retainedVocalKnowledge"]=captured;return Ok(());}
        captured["source"]["manifestChunk"]=json!(reader.source.reader.manifest().chunk_digest()?.to_string());
        let mut pending=BTreeSet::new();pending.extend(selectors(&captured["sampleObjects"])?);pending.extend(selectors(&captured["mechanismObjects"])?);
        if let Some(public)=captured["publicOperation"].as_str(){pending.insert(public.to_owned());}
        let mut records=BTreeMap::new();let mut roots=BTreeSet::new();let mut exports=serde_json::Map::new();
        while let Some(id)=pending.pop_first(){
            b.charge(1,0)?;if records.contains_key(&id){continue;}
            let semantic=SemanticId::from_str(&id)?;
            if semantic.namespace!=manifest.namespace{
                if !manifest.dependencies.iter().any(|pin|pin.namespace==semantic.namespace){return Err("E_DEPENDENCY: historical voice references an unpinned external owner".into());}continue;
            }
            // Availability readers may read the live profile; they are rebuilt
            // separately. The operative identity closure must remain detached
            // from changing visual/identity context to certify exact retention.
            if captured["source"]["profile"]==id||captured["source"]["identityObject"]==id{
                return Err("E_PENDING: historical vocal identity reads changing Character context; retain its explicit context closure before enrichment".into());
            }
            let(table,value,digest)={let checked=reader.source.reader.checked(|reference|{b.charge(reference.raw_bytes.div_ceil(16)+1,reference.raw_bytes)?;Ok(memory)},cancel);
                store::record(&checked,manifest,&id,memory)?};
            let extent=crate::native_program::value_bytes(&value,memory,0)?;b.charge(extent.div_ceil(16)+1,0)?;
            if table=="mechanisms"{
                let contract:operative::contracts::Contract=serde_json::from_value(value["payload"]["contract"].clone())?;
                if !contract.effects.is_empty()||contract.owner_revision!="self"{return Err("E_PERMISSION: historical voice must remain a pure self-bound owned operation".into());}
                if captured["publicOperation"]==id&&(contract.inputs.len()!=1||contract.outputs.len()!=1||
                    contract.inputs.get("performance").is_none_or(|role|role.semantic_id!="asterion:voice/performance"||role.native_type!="asterion:vocal-performance")||
                    contract.outputs.get("vocalState").is_none_or(|role|role.semantic_id!="asterion:voice/realization"||role.native_type!="asterion:vocal-realization")){
                    return Err("E_INCOMPATIBLE: historical Character vocal operation has different exact native meanings".into());
                }
                if captured["publicOperation"]==id{captured["publicContract"]=value["payload"]["contract"].clone();}
            }
            let mut remaining=usize::try_from(memory/128)?;store::references(&value,&mut pending,&mut remaining)?;chunk_roots(&value,&mut roots,&mut remaining)?;roots.insert(digest);
            for(name,export)in &manifest.exports{if export.object.to_string()==id{
                roots.insert(export.closure);roots.insert(export.contract);
                exports.insert(name.clone(),json!({"object":id,"contract":export.contract.to_string(),"closure":export.closure.to_string(),"policy":projection(&export.policy)?}));
            }}
            records.insert(id,json!({"table":table,"digest":digest.to_string()}));
            if (records.len()as u64+pending.len()as u64).checked_mul(512).is_none_or(|extent|extent>memory/4){return Err("E_RESOURCE_EXHAUSTED: historical vocal semantic closure metadata".into());}
        }
        let policy=neutral::closure::Limits{chunks:usize::try_from(memory/512)?,bytes:b.limits.read_bytes.saturating_sub(b.read_bytes),depth:b.limits.depth as usize,
            include_replay:true,include_optional:false,memory_bytes:memory};
        let closure=crate::native_storage::plan(&reader.source.reader,&roots,policy,b)?;
        captured["records"]=json!(records);captured["exports"]=Value::Object(exports);captured["closureRoots"]=json!(roots.iter().map(ToString::to_string).collect::<Vec<_>>());
        captured["closure"]=json!({"chunks":closure.chunks.len(),"bytes":closure.total_bytes,"complete":true});
        let extent=crate::native_program::value_bytes(&captured,memory,0)?;
        b.charge(extent.checked_mul(4).ok_or("E_LIMIT: actual vocal closure binding hash")?,0)?;
        captured["bindingDigest"]=json!(operative::digest("native-retained-vocal-knowledge",&captured)?);
        if extent.checked_add(256).is_none_or(|bytes|bytes>configuration["maximumInspectionBytes"].as_u64().unwrap_or(0)){
            return Err("E_RESOURCE_EXHAUSTED: exact historical vocal binding retention".into());
        }
        state["retainedVocalKnowledge"]=captured;Ok(())
    }
}

/// The compiler may use the retained context, but only actual old-file reads
/// can authorize preservation. Recheck before the new revision is signed.
pub(super) fn verify_retention(writer:&mut input_store::InputWriter<'_,'_>,previous:&RevisionManifest,next:&RevisionManifest,native:&Value,target:&Value,memory:u64,cancel:&AtomicBool)->Result<()>{
    let retained=&native["construction"]["retainedVocalKnowledge"];
    if retained.as_object().is_none_or(|fields|fields.is_empty()){return Ok(());}
    let identity=operative::field(retained,"canonicalIdentity")?;let mut actual=header(writer,previous,identity,memory/4)?;
    if actual.as_object().is_some_and(|fields|fields.is_empty())||retained["source"]["revision"]!=target["expectedRevision"]{
        return Err("E_STALE: vocal retention lacks its actual prior Character owner revision".into());
    }
    actual["source"]["manifestChunk"]=retained["source"]["manifestChunk"].clone();
    for(key,value)in actual.as_object().ok_or("E_TYPE: actual retained vocal scope")?{if retained[key]!=*value{return Err("E_INTEGRITY: generated retention differs from actual historical Character knowledge".into());}}
    let mut body=retained.clone();body.as_object_mut().ok_or("E_TYPE: exact vocal retention binding")?.remove("bindingDigest");
    writer.budget().charge(crate::native_program::value_bytes(&body,memory/4,0)?.checked_mul(4).ok_or("E_LIMIT: vocal retention hash extent")?,0)?;
    if retained["bindingDigest"]!=operative::digest("native-retained-vocal-knowledge",&body)?{return Err("E_INTEGRITY: actual vocal source binding changed".into());}
    for(id,pin)in retained["records"].as_object().ok_or("E_INCOMPLETE: actual retained vocal semantic closure")?{
        writer.budget().charge(1,0)?;let semantic=SemanticId::from_str(id)?;let table=operative::field(pin,"table")?;
        let before=MerkleMap{root:previous.semantic_roots.get(table).copied()}.get(writer,&semantic.key())?;
        let after=MerkleMap{root:next.semantic_roots.get(table).copied()}.get(writer,&semantic.key())?;
        if before.map(|digest|digest.to_string())!=pin["digest"].as_str().map(str::to_owned)||before.is_none()||after!=before{
            return Err("E_PERMISSION: enrichment changed an actual retained vocal operator, acoustic parameter or attributed recording".into());
        }
    }
    for dependency in &previous.dependencies{if !next.dependencies.contains(dependency){return Err("E_PERMISSION: historical vocal dependency authority or exact revision changed".into());}}
    for(name,pin)in retained["exports"].as_object().ok_or("E_INCOMPLETE: actual retained voice export policy")?{
        let before=previous.exports.get(name).ok_or("E_INTEGRITY: retained vocal export is not in its signed source")?;
        if *pin!=json!({"object":before.object.to_string(),"contract":before.contract.to_string(),"closure":before.closure.to_string(),"policy":projection(&before.policy)?}){
            return Err("E_INTEGRITY: retained vocal export contract, closure or policy changed".into());
        }
        let after=next.exports.get(name).ok_or("E_PERMISSION: enrichment removed an actual historical vocal export")?;
        if before.contract!=after.contract||before.policy!=after.policy{
            return Err("E_PERMISSION: historical vocal export contract and permission must remain exact".into());
        }
        if before.object!=after.object{
            if name!="character.voice"||retained["publicOperation"]!=before.object.to_string(){return Err("E_PERMISSION: an existing vocal operation alias cannot be retargeted".into());}
            let(_,mechanism,_)=store::record(writer,next,&after.object.to_string(),memory/4)?;
            if mechanism["payload"]["contract"]!=retained["publicContract"]||mechanism["payload"]["nativeKernel"]!="native.program"{
                return Err("E_INCOMPATIBLE: enriched vocal law must retain its exact old native meaning".into());
            }
            let(_,program,_)=store::record(writer,next,operative::field(&mechanism["payload"],"program")?,memory/4)?;
            require_fallback(&program["payload"],operative::field(retained,"publicOperation")?,operative::field(retained,"bindingDigest")?)?;
        }
    }
    let new_profile=next.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual enriched Character profile")?.object.to_string();
    let(_,profile,_)=store::record(writer,next,&new_profile,memory/4)?;
    for(role,key)in [("character.voice.samples","sampleObjects"),("character.voice.mechanisms","mechanismObjects")]{
        let selected=selectors(&profile["payload"]["content"][role])?;
        if selectors(&retained[key])?.iter().any(|id|!selected.contains(id)){return Err("E_PERMISSION: actual retained voice is absent from the enriched native content selection".into());}
    }
    let(_,character,_)=store::record(writer,next,operative::field(&retained["source"],"identityObject")?,memory/4)?;
    if character["payload"]["canonicalForm"]!=retained["canonicalIdentity"]{return Err("E_IDENTITY: historical voice cannot move to a different Character identity".into());}
    for(name,object)in retained["representations"].as_object().ok_or("E_TYPE: actual historical attributed recording selections")?{
        if character["payload"]["representations"][name]!=*object{return Err("E_PERMISSION: attributed historical voice selection changed during enrichment".into());}
    }
    let roots=retained["closureRoots"].as_array().ok_or("E_INCOMPLETE: exact retained vocal byte roots")?.iter()
        .map(|value|value.as_str().ok_or_else(||"E_TYPE: exact retained vocal chunk".into()).and_then(Digest::from_str)).collect::<Result<BTreeSet<_>>>()?;
    if !roots.is_subset(&next.owned_roots){return Err("E_INCOMPLETE: the current portable Character omits actual retained vocal closure roots".into());}
    let budget=writer.budget();let remaining=budget.limits.read_bytes.saturating_sub(budget.read_bytes);
    let policy=neutral::closure::Limits{chunks:usize::try_from(memory/512)?,bytes:remaining,
        depth:budget.limits.depth as usize,include_replay:true,include_optional:false,memory_bytes:memory/2};
    writer.plan(&roots,policy,cancel)?;Ok(())
}

/// The old law is a real callable continuation. Only an owned pure predicate
/// rejection selects it; traps, cancellation and resource exhaustion propagate.
fn require_fallback(program:&Value,previous:&str,binding:&str)->Result<()>{
    let body=&program["body"];let rows=body["bindings"].as_array().filter(|rows|rows.len()==1).ok_or("E_INCOMPLETE: actual retained vocal fallback binding")?;
    if program["retainedVocalBinding"]!=binding||body["op"]!="let"||rows[0]["name"]!="retainedVoiceAttempt"||rows[0]["value"]["op"]!="attempt"||rows[0]["value"].get("value").is_none(){
        return Err("E_PERMISSION: vocal enrichment cannot advertise retention without the actual owned fallback".into());
    }
    let state=json!({"op":"var","name":"retainedVoiceAttempt"});
    let expected=json!({"op":"if","condition":{"op":"get","value":state,"path":"/accepted"},
        "then":{"op":"get","value":state,"path":"/value"},"else":{"op":"get","value":{"op":"native.invoke","request":{"op":"record","fields":{
            "operation":{"op":"const","value":previous},"revision":{"op":"const","value":"self"},
            "inputs":{"op":"record","fields":{"performance":{"op":"input","path":"/performance"}}}}}},"path":"/result"}});
    if body["body"]!=expected{return Err("E_PERMISSION: enriched vocal law must call the unchanged prior operation with the exact original performance".into());}Ok(())
}

// Resolve the selected K01, not a caller-provided identity or audio address.
// This is an acoustic constraint only. It never asserts a canonical output.
impl NativeSession{
    pub(in crate::native_session) fn character_envelope(&self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        use sha2::{Digest as _,Sha256};
        let signed=self.source.reader.manifest();
        let manifest=&signed.manifest;
        if manifest.profile!=Some(Profile::Knowledge(1))||!self.compute||self.output_only||
            q["expected"]!=self.source.revision()||q["manifestChunk"]!=signed.chunk_digest()?.to_string()||
            !manifest.dependencies.is_empty(){
            return Err("E_PERMISSION: current self-contained signed Character required".into())
        }
        crate::native_construct::deny_clinical_publication(manifest)?;
        let root=manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: K01 profile")?.object.to_string();
        let profile=self.source.record("objects",&root,b)?.ok_or("E_INCOMPLETE: K01 profile object")?;
        let identity=operative::field(&profile["payload"]["data"]["character"]["identity"],"canonicalForm")?;
        let memory=(b.limits.memory_bytes/4).min(self.available_memory()?/2);
        if memory<16<<20{return Err("E_RESOURCE_EXHAUSTED: K01 acoustic evidence".into())}
        let _held=self.reserve_external(memory)?;
        let captured={let checked=self.source.reader.checked(|reference|{
            b.charge(reference.raw_bytes.div_ceil(16)+1,reference.raw_bytes)?;Ok(memory)},&cancel);
            header(&checked,manifest,identity,memory)?};
        let ids=selectors(&captured["sampleObjects"])?;
        if !(2..=32).contains(&ids.len()){return Err("E_INCOMPLETE: require 2–32 retained vocal samples".into())}
        let mut roots=BTreeSet::new();let mut register_originals=BTreeSet::new();let mut measurements=Vec::new();let mut periodic=Vec::new();
        for id in ids{
            let record=self.source.record("objects",&id,b)?.ok_or("E_INCOMPLETE: vocal sample")?;
            let sample=&record["payload"];
            let owner=sample["attribution"]["canonicalIdentity"].as_str().or_else(||sample["attribution"]["character"].as_str());
            if owner!=Some(identity)||sample["evidence"].as_array().is_none_or(Vec::is_empty)||
                (sample["source"].is_null()&&sample["provenance"].is_null()){
                return Err("E_IDENTITY: unattributed vocal evidence".into())
            }
            let resource=operative::field(sample,"resource")?;
            let mut query=json!({"namespace":self.source.namespace(),"revision":self.source.revision(),
                "operation":"resourceInfo","id":resource,"retention":"export"});
            let info=self.query_metered_retained(&query,b,cancel.clone(),"export")?;
            let size=info["info"]["size"].as_u64().filter(|n|*n>0&&*n<=memory/12).ok_or("E_LIMIT: vocal sample")?;
            if !matches!(info["info"]["mime"].as_str(),Some("audio/wav"|"audio/x-wav"|"audio/wave")){
                return Err("E_TYPE: WAV vocal samples required".into())
            }
            let mut bytes=Vec::new();
            while (bytes.len() as u64)<size{
                let start=bytes.len()as u64;let end=(start+32768).min(size);
                query["operation"]=json!("readResource");query["start"]=json!(start);query["end"]=json!(end);
                let read=self.query_metered_retained(&query,b,cancel.clone(),"export")?;
                if read["resource"]!=resource||read["revision"]!=self.source.revision()||read["sha256"]!=info["info"]["sha256"]||
                    read["start"]!=start||read["end"]!=end{return Err("E_STALE: K01 vocal source changed".into())}
                let part:Vec<u8>=serde_json::from_value(read["bytes"].get("nativeBytes").unwrap_or(&read["bytes"]).clone())?;
                if part.len()as u64!=end-start{return Err("E_INTEGRITY: incomplete vocal evidence".into())}
                bytes.extend(part);
            }
            let digest=format!("{:x}",Sha256::digest(&bytes));
            if info["info"]["sha256"]!=digest||!roots.insert(digest){return Err("E_INTEGRITY: duplicate or altered vocal sample".into())}
            let clip=crate::knowledge_audio::read(&bytes,b)?;
            measurements.push(crate::knowledge_audio::measure(&clip.samples,clip.rate,b)?);
            let mut observation=crate::knowledge_audio::periodic_voice_observation(&clip.samples,clip.rate,b)?;
            if observation.3.is_some()&&!crate::knowledge_audio::decoded_vocal_witness(&clip,b)?.is_some_and(|digest|register_originals.insert(digest)){
                observation.3=None;
            }
            periodic.push(observation);
        }
        let mut model=crate::knowledge_audio::voice_with_periodic(&measurements,&periodic)?;
        if model.get("registerResonanceAssessment").is_some(){model["registerResonanceAssessment"]["distinctDecodedOriginals"]=json!(register_originals.len());}
        let result=json!({"model":model,"strength":1.,
            "attributedCharacter":identity,"evidence":roots,"canonicalOutput":false});
        b.output(&result)?;Ok(result)
    }
}
