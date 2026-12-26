//! Optional replay of strictly scoped, previously executed pure native results.
//! This first admission admits request-free Wasm only. Host-requesting bodies,
//! foreign bindings, clips, transient objects and continuation stages bypass the
//! cache until their complete observed effects have a stable replay proof.
use super::*;
use operative::tasks::{Journal,Policy,PureCallScope,StageCall};
use sha2::{Digest as HashDigest,Sha256};

fn runtime_fingerprint(b:&mut Budget<'_>)->Result<String>{
    // These are compiled-in immutable inputs. Concurrent cold callers may
    // both compute the same value under their own grant; a cancelled build
    // of the fingerprint must not poison the reusable value.
    static FINGERPRINT:std::sync::OnceLock<String>=std::sync::OnceLock::new();
    b.charge(1,0)?;
    if let Some(value)=FINGERPRINT.get(){return Ok(value.clone());}
    let sources:[&[u8];9]=[include_bytes!("native_task_cache.rs"),include_bytes!("operative/sandbox.rs"),
        include_bytes!("operative/contracts.rs"),include_bytes!("neutral/cbor.rs"),include_bytes!("native_session.rs"),
        include_bytes!("operative/mod.rs"),include_bytes!("operative/tasks.rs"),
        include_bytes!("../Cargo.toml"),include_bytes!("../Cargo.lock")];
    let mut hash=Sha256::new();hash.update(b"ASTERION/request-free-cache-runtime/2\0");
    for source in sources{
        hash.update((source.len()as u64).to_le_bytes());
        for block in source.chunks(8192){
            b.charge((block.len()as u64).div_ceil(32)+1,0)?;
            hash.update(block);
        }
    }
    for value in [env!("CARGO_PKG_VERSION"),std::env::consts::ARCH,std::env::consts::OS]{
        hash.update((value.len()as u64).to_le_bytes());hash.update(value.as_bytes());
    }
    hash.update([u8::from(cfg!(target_endian="little"))]);
    b.check()?;
    let value=format!("{:x}",hash.finalize());let _=FINGERPRINT.set(value.clone());Ok(value)
}
fn uleb(bytes:&[u8],at:&mut usize)->Result<u32>{let mut value=0u32;
    for index in 0..5{let byte=*bytes.get(*at).ok_or("E_ENCODING: truncated Wasm import extent")?;*at+=1;
        if index==4&&byte&0xf0!=0{return Err("E_ENCODING: Wasm u32 extent".into());}value|=u32::from(byte&0x7f)<<(index*7);
        if byte&0x80==0{return Ok(value);}}
    Err("E_ENCODING: Wasm u32 extent".into())
}
fn wasm_name<'a>(bytes:&'a[u8],at:&mut usize)->Result<&'a str>{let length=usize::try_from(uleb(bytes,at)?)?;
    let end=at.checked_add(length).filter(|end|*end<=bytes.len()).ok_or("E_ENCODING: Wasm import name extent")?;
    let name=std::str::from_utf8(&bytes[*at..end])?;*at=end;Ok(name)
}
/// No module is instantiated or run by this inspection. The previous actual
/// sandbox receipt establishes validation; the exact unchanged body is hashed
/// again, and this bounded parser independently excludes native requests.
fn request_free(bytes:&[u8],b:&mut Budget<'_>)->Result<bool>{
    if bytes.get(..8)!=Some(b"\0asm\x01\0\0\0".as_slice()){return Ok(false);}
    b.charge((bytes.len()as u64).div_ceil(8)+1,0)?;let mut at=8;let mut seen=false;
    while at<bytes.len(){b.check()?;let section=bytes[at];at+=1;let length=usize::try_from(uleb(bytes,&mut at)?)?;
        let end=at.checked_add(length).filter(|end|*end<=bytes.len()).ok_or("E_ENCODING: Wasm section extent")?;
        if section==2{
            if seen{return Err("E_ENCODING: duplicate Wasm import section".into());}seen=true;let imports=&bytes[at..end];let mut cursor=0;
            let count=uleb(imports,&mut cursor)?;if count>65536{return Ok(false);}
            for _ in 0..count{b.charge(1,0)?;let module=wasm_name(imports,&mut cursor)?;let name=wasm_name(imports,&mut cursor)?;
                let kind=*imports.get(cursor).ok_or("E_ENCODING: Wasm import kind")?;cursor+=1;
                if module!=operative::sandbox::ABI||name=="request"||!operative::sandbox::IMPORTS.contains(&name)||kind!=0{return Ok(false);}
                uleb(imports,&mut cursor)?;
            }if cursor!=imports.len(){return Err("E_ENCODING: Wasm import trailing bytes".into());}
        }else if section>12{return Ok(false);}
        at=end;
    }Ok(true)
}
// This address is a reverse-dependency key, not a result key or a grant.
// Exact invocation authority, inputs, active revision and lease are separate.
pub(super) fn projection_export_key(namespace:&str,operation:&str,export:&neutral::identity::Export,b:&mut Budget<'_>)->Result<String>{
    b.charge((namespace.len()as u64).checked_add(operation.len()as u64).and_then(|n|n.checked_add(512))
        .ok_or("E_LIMIT: native projection dependency key")?,0)?;
    operative::digest("native-live-projection-export/v1",&json!({"namespace":namespace,"operation":operation,
        "object":export.object.to_string(),"contract":export.contract.to_string(),"closure":export.closure.to_string()}))
}

// Reconstruct the changed signed addresses, never from a caller's affected
// list. These are targets for a future cache transition, not eviction evidence.
pub(super) fn projection_target_delta(old:&neutral::identity::RevisionManifest,new:&neutral::identity::RevisionManifest,b:&mut Budget<'_>)->Result<Value>{
    if old.namespace!=new.namespace||old.exports.len()!=new.exports.len(){
        return Err("E_INTEGRITY: exact native projection target roster".into());
    }
    let namespace=old.namespace.to_string();
    let mut rows=Vec::new();let mut held=0u64;
    for (operation,prior) in &old.exports{
        b.branch()?;
        let next=new.exports.get(operation).ok_or("E_INTEGRITY: missing existing native projection target")?;
        if prior.object==next.object&&prior.contract==next.contract&&prior.closure==next.closure{continue;}
        held=held.checked_add(operation.len()as u64+1536).filter(|n|*n<=b.limits.memory_bytes/8)
            .ok_or("E_RESOURCE_EXHAUSTED: exact changed projection targets")?;
        rows.push(json!({"operation":operation,"oldKey":projection_export_key(&namespace,operation,prior,b)?,
            "newKey":projection_export_key(&namespace,operation,next,b)?}));
    }
    Ok(json!({"protocol":"asterion.native-live-projection-target-delta/1","namespace":namespace,
        "targets":rows,"evictionObserved":false}))
}

pub(super) fn observed_projection_dependencies(calls:&NativeRouter,dependencies:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let Some(actual)=dependencies.as_array() else{return Ok(None);};
    let mut rows=BTreeMap::new();let mut held=0u64;let mut not_reopened=0usize;
    for receipt in actual{
        b.branch()?;
        // Report only the ordinary successful foreign invocation receipts of
        // this exact task, not inherited resource provenance or query edges.
        if receipt["leaseOperation"]!="invoke"||receipt["caller"]!=calls.root||receipt["consumerRevision"]!=calls.root_revision{continue;}
        let namespace=operative::field(receipt,"namespace")?;
        let revision=operative::field(receipt,"revision")?;
        let operation=operative::field(receipt,"operation")?;
        let source_key=(namespace.to_owned(),revision.to_owned());
        let Some(source)=calls.sources.get(&source_key)else{not_reopened+=1;continue};
        let export=source.manifest().manifest.exports.get(operation).ok_or("E_INTEGRITY: observed leased invocation must name its signed export")?;
        let key=projection_export_key(namespace,operation,export,b)?;
        let tuple=(source_key,operation.to_owned());
        if rows.contains_key(&tuple){continue;}
        held=held.checked_add(namespace.len()as u64+revision.len()as u64+(operation.len()as u64).saturating_mul(2)+2048)
            .filter(|n|*n<=b.limits.memory_bytes/8).ok_or("E_RESOURCE_EXHAUSTED: observed signed projection dependency roster")?;
        rows.insert(tuple,json!({"key":key,"namespace":namespace,"revision":revision,"operation":operation,
            "manifestChunk":source.commit().manifest_digest.to_string(),"mechanism":export.object.to_string(),
            "contract":export.contract.to_string(),"closure":export.closure.to_string()}));
    }
    if rows.is_empty()&&not_reopened==0{return Ok(None);}
    Ok(Some(json!({"protocol":"asterion.native-observed-foreign-projection-targets/1",
        "scope":"observed foreign invocations only; lease and resource authority retained separately",
        "notReopened":not_reopened,"edges":rows.into_values().collect::<Vec<_>>(),"cacheAdmission":false})))
}

struct Proof{scope:PureCallScope,contract:operative::contracts::Contract,body:String,entry:String}
fn semantic_receipt(receipt:&Value)->Result<Value>{
    if receipt["abi"]!=operative::sandbox::ABI||receipt["kind"]=="retained-pure-result"||receipt["outputPromotionAuthorized"]!=false||
        !receipt["calls"].as_array().is_some_and(Vec::is_empty)||!receipt["seedCounters"].is_object()||
        receipt["fuel"].as_u64().is_none()||receipt["hostWork"].as_u64().is_none(){return Err("E_EVIDENCE: original request-free execution receipt required".into());}
    Ok(json!({"policy":"asterion.request-free-wasm-cache/1","abi":receipt["abi"],"body":receipt["body"],"entry":receipt["entry"],
        "seedCounters":receipt["seedCounters"],"immutableInputHandles":receipt["immutableInputHandles"],"outputPromotionAuthorized":false}))
}
impl NativeSession{
    fn task_cache_proof(&self,host:&Value,call:&StageCall,inputs:&Value,calls:&NativeRouter,b:&mut Budget<'_>)->Result<Option<Proof>>{
        b.check()?;
        if host["pureCache"]==false||call.spec.continuation_protocol.is_some()||call.spec.pins.len()!=1||calls.sources.len()!=1||
            call.spec.entry.namespace!=self.source.namespace()||call.spec.entry.revision!=self.source.revision()||
            calls.transients.values().any(|objects|!objects.records.is_empty()||!objects.buffers.is_empty())||
            !calls.clips.lock().map_err(|_|"E_INTERNAL: task cache clip scope")?.is_empty(){return Ok(None);}
        let source=calls.source(&call.spec.entry.namespace,&call.spec.entry.revision)?;
        if !source.manifest().manifest.dependencies.is_empty(){return Ok(None);}
        self.trust.authorize(source.manifest())?;
        if source.manifest().chunk_digest()?.to_string()!=call.spec.pins[0].manifest{return Err("E_INTEGRITY: pure cache source manifest pin".into());}
        let export=source.manifest().manifest.exports.get(&call.spec.entry.operation).ok_or("E_UNAVAILABLE: pure cache owned export")?;
        if export.object.to_string()!=call.spec.entry.mechanism||export.contract.to_string()!=call.spec.entry.contract||export.closure.to_string()!=call.spec.entry.closure{return Err("E_STALE: pure cache export/contract/closure scope".into());}
        let snapshot=PackageSnapshot::new(source.clone());let record=snapshot.record("mechanisms",&call.spec.entry.mechanism,b)?.ok_or("E_UNAVAILABLE: pure cache owned mechanism")?;
        let mechanism=record.get("payload").ok_or("E_TYPE: pure cache mechanism")?;
        if mechanism["abi"]!=operative::sandbox::ABI||mechanism["body"]["chunk"]!=call.spec.entry.body{return Err("E_INTEGRITY: pure cache body or ABI".into());}
        if matches!(mechanism["acquisitionState"].as_str(),Some("initialized"|"untrained"|"unacquired")){return Ok(None);}
        let imports=mechanism["imports"].as_array().ok_or("E_TYPE: pure cache declared imports")?;
        if imports.iter().any(|name|name.as_str().is_none_or(|name|name=="request"||!operative::sandbox::IMPORTS.contains(&name))){return Ok(None);}
        let mut contract:operative::contracts::Contract=serde_json::from_value(mechanism["contract"].clone())?;
        if !contract.effects.is_empty()||contract.numeric_policy!="strict-reference-v1"{return Ok(None);}
        let small=crate::native_program::value_bytes(inputs,b.limits.memory_bytes,0)?;
        if small>b.limits.memory_bytes/16||b.limits.memory_bytes<16<<20||contains_noncanonical_literal(inputs,b)?{return Ok(None);}
        let contract_reference=source.reference(export.contract)?;b.charge(contract_reference.raw_bytes.div_ceil(32)+1,contract_reference.raw_bytes)?;
        let encoded_contract=source.get_bounded(export.contract,b.limits.memory_bytes/8,b.cancellation())?;
        if encoded_contract.kind!=ChunkKind::NATIVE||decode_projection(&encoded_contract.bytes,b.limits.memory_bytes/4)?!=mechanism["contract"]{return Err("E_INTEGRITY: export contract differs from actual mechanism contract".into());}drop(encoded_contract);
        let body_reference=source.reference(call.spec.entry.body.parse()?)?;b.charge(body_reference.raw_bytes.div_ceil(32)+1,body_reference.raw_bytes)?;
        let body=source.get_bounded(body_reference.digest,b.limits.memory_bytes/8,b.cancellation())?;
        if body.kind!=ChunkKind::NATIVE||!request_free(&body.bytes,b)?{return Ok(None);}
        let body_hash=format!("{:x}",Sha256::digest(&body.bytes));drop(body);
        let memory=b.limits.memory_bytes/4;let available=b.limits.read_bytes.saturating_sub(b.read_bytes);let cancel=b.cancellation();
        crate::native_storage::plan(&source,&BTreeSet::from([export.closure]),neutral::closure::Limits{bytes:available,memory_bytes:memory,include_replay:true,..Default::default()},b)?;
        if contract.owner_revision=="self"{contract.owner_revision=source.revision().to_string();}
        operative::contracts::require_all(&contract.preconditions,inputs,b)?;
        let context=json!({"task":call.spec.id,"stage":call.stage,"checkpoint":call.checkpoint_digest,"idempotenceKey":call.idempotence_key,
            "context":call.spec.context,"request":call.spec.request,"resources":call.resources,
            "caller":calls.caller,"namespace":calls.root,"revision":calls.root_revision});
        let scope=PureCallScope{entry:call.spec.entry.clone(),context_digest:operative::digest("pure-native-task-context",&context)?,pins:call.spec.pins.clone(),
            numeric_policy:operative::digest("task-numeric-policy",&call.spec.numeric_policy)?,streams:call.prior.streams.clone(),
            dependency_fingerprints:call.dependency_fingerprints.clone(),receipt_version:runtime_fingerprint(b)?};
        Ok(Some(Proof{scope,contract,body:body_hash,entry:mechanism["entry"].as_str().unwrap_or("invoke").into()}))
    }
    /// Optional cache failures do not replace the ordinary invocation path.
    /// The caller still accounts all consumed lookup work/read bytes, including
    /// a failed attempt, under the same native task grant.
    pub(super) fn task_cache_lookup(&self,host:&Value,call:&StageCall,inputs:&Value,calls:&NativeRouter,b:&mut Budget<'_>)->Result<Option<Value>>{
        let result=(||->Result<Option<Value>>{
            let start_work=b.work;let start_read=b.read_bytes;
            let Some(proof)=self.task_cache_proof(host,call,inputs,calls,b)? else{return Ok(None)};
            let policy=host.get("schedulerPolicy").map(|v|serde_json::from_value::<Policy>(v.clone())).transpose()?.unwrap_or_default();
            let journal=Journal::open(operative::field(host,"journal")?,policy,false,b)?;journal.validate_claim(call,b)?;
            let Some(mut stored)=journal.cached_call(&proof.scope,inputs,b)? else{return Ok(None)};
            let key=operative::digest("pure-native-call",&json!({"scope":serde_json::to_value(&proof.scope)?,"input":inputs}))?;
            let fields=stored.as_object_mut().ok_or("E_INTEGRITY: retained pure result envelope")?;
            let result=fields.remove("result").ok_or("E_INTEGRITY: retained pure result")?;
            let original=fields.remove("receipt").ok_or("E_INTEGRITY: original pure execution evidence")?;
            if original["namespace"]!=call.spec.entry.namespace||original["revision"]!=call.spec.entry.revision||original["mechanism"]!=call.spec.entry.mechanism||
                original["receipt"]["body"]!=proof.body||original["receipt"]["entry"]!=proof.entry||original["validatedPure"]!=true||
                fields.get("semanticReceipt")!=Some(&semantic_receipt(&original["receipt"])?){return Err("E_INTEGRITY: retained original execution proof".into());}
            operative::contracts::require_all(&proof.contract.postconditions,&result,b)?;
            self.check_output_retention(&original["dependencies"],"local",b.cancellation())?;journal.validate_claim(call,b)?;
            let projection=crate::native_program::value_bytes(&result,b.limits.memory_bytes,0)?.checked_add(crate::native_program::value_bytes(&original,b.limits.memory_bytes,0)?).and_then(|n|n.checked_add(32768)).ok_or("E_LIMIT: retained pure response memory")?;
            if projection>b.limits.memory_bytes/2{return Ok(None);}b.charge(projection.div_ceil(32)+1,0)?;
            let work=b.work-start_work;let reads=b.read_bytes-start_read;
            let receipt=json!({"abi":operative::sandbox::ABI,"body":proof.body,"entry":proof.entry,"kind":"retained-pure-result","fuel":0,"hostWork":work,"readBytes":reads,
                "calls":[],"seedCounters":{},"immutableInputHandles":[],"outputPromotionAuthorized":false,"originalExecutionReceipt":original["receipt"],
                "cacheScope":proof.scope.context_digest,"cacheKey":key,"verification":"current signed export, contract, closure, task claim and pre/postconditions"});
            let mut out=serde_json::Map::new();out.insert("result".into(),result);out.insert("receipt".into(),receipt);
            out.insert("namespace".into(),json!(call.spec.entry.namespace));out.insert("revision".into(),json!(call.spec.entry.revision));out.insert("mechanism".into(),json!(call.spec.entry.mechanism));
            out.insert("dependencies".into(),json!([]));out.insert("productions".into(),original["productions"].clone());out.insert("validatedPure".into(),json!(true));
            out.insert("cache".into(),json!({"status":"retained-pure-result","newNativeExecution":false,"key":key,"runtime":proof.scope.receipt_version,"original":original}));
            Ok(Some(Value::Object(out)))
        })();
        b.check()?;match result{Ok(value)=>Ok(value),Err(_)=>Ok(None)}
    }
    pub(super) fn task_cache_store(&self,host:&Value,call:&StageCall,inputs:&Value,calls:&NativeRouter,invocation:&Value,b:&mut Budget<'_>)->Result<Option<String>>{
        let result=(||->Result<Option<String>>{
            if invocation["receipt"]["kind"]=="retained-pure-result"||invocation["validatedPure"]!=true||
                !invocation["dependencies"].as_array().is_some_and(Vec::is_empty){return Ok(None);}
            if crate::native_program::value_bytes(invocation,b.limits.memory_bytes,0)?>b.limits.memory_bytes/16||contains_noncanonical_literal(&invocation["result"],b)?{return Ok(None);}
            let Some(proof)=self.task_cache_proof(host,call,inputs,calls,b)? else{return Ok(None)};
            if invocation["namespace"]!=call.spec.entry.namespace||invocation["revision"]!=call.spec.entry.revision||invocation["mechanism"]!=call.spec.entry.mechanism||
                invocation["receipt"]["body"]!=proof.body||invocation["receipt"]["entry"]!=proof.entry{return Err("E_INTEGRITY: cache insertion execution scope".into());}
            let semantic=semantic_receipt(&invocation["receipt"])?;operative::contracts::require_all(&proof.contract.postconditions,&invocation["result"],b)?;
            let policy=host.get("schedulerPolicy").map(|v|serde_json::from_value::<Policy>(v.clone())).transpose()?.unwrap_or_default();
            let mut journal=Journal::open(operative::field(host,"journal")?,policy,true,b)?;
            let original=json!({"namespace":invocation["namespace"],"revision":invocation["revision"],"mechanism":invocation["mechanism"],
                "receipt":invocation["receipt"],"dependencies":invocation["dependencies"],"productions":invocation["productions"],"validatedPure":true});
            let key=journal.cache_call(call,&proof.scope,inputs,&invocation["result"],&original,&semantic,b)?;
            journal.validate_claim(call,b)?;Ok(Some(key))
        })();b.check()?;match result{Ok(value)=>Ok(value),Err(_)=>Ok(None)}
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn signed_projection_delta_reverses_only_the_changed_exact_export()->Result<()>{
        use neutral::identity::{Export,RevisionManifest};
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:10_000_000,..Default::default()},&cancel);
        let namespace=NamespaceId([0x42,0x70,0x56,0x99,0x11,0x12,0x43,0x00,0x8a,0x22,0x33,0x44,0x55,0x66,0x77,0x88]);
        let hash=|bytes:&[u8]|Digest::chunk(ChunkKind::NATIVE,bytes);
        let mut old=RevisionManifest::new(namespace,hash(b"same owning file"),None)?;
        let export=Export{object:SemanticId::mint(namespace)?,contract:hash(b"same contract"),
            closure:hash(b"old closure"),policy:cbor::Value::Null};
        old.exports.insert("affected".into(),export.clone());
        old.exports.insert("unaffected".into(),export.clone());
        let mut new=old.clone();
        let unaffected=projection_export_key(&namespace.to_string(),"unaffected",&export,&mut b)?;
        let affected=projection_export_key(&namespace.to_string(),"affected",&export,&mut b)?;
        assert_ne!(unaffected,affected);
        new.exports.get_mut("affected").ok_or("fixture")?.closure=hash(b"new closure");
        let forward=projection_target_delta(&old,&new,&mut b)?;
        let backward=projection_target_delta(&new,&old,&mut b)?;
        assert_eq!(forward["targets"].as_array().ok_or("fixture")?.len(),1);
        assert_eq!(forward["targets"][0]["operation"],"affected");
        assert_eq!(forward["targets"][0]["oldKey"],affected);
        assert_ne!(forward["targets"][0]["oldKey"],forward["targets"][0]["newKey"]);
        assert_eq!(backward["targets"][0]["newKey"],forward["targets"][0]["oldKey"]);
        assert_eq!(backward["targets"][0]["oldKey"],forward["targets"][0]["newKey"]);
        assert_eq!(forward["evictionObserved"],false);
        Ok(())
    }

    #[test]
    fn cache_import_inspection_excludes_request_and_non_native_imports()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        assert!(request_free(b"\0asm\x01\0\0\0",&mut b)?);
        let module=|name:&str|{let mut body=vec![1,17];body.extend_from_slice(b"asterion.native/1");body.push(name.len()as u8);body.extend_from_slice(name.as_bytes());body.extend_from_slice(&[0,0]);
            let mut wasm=b"\0asm\x01\0\0\0".to_vec();wasm.extend_from_slice(&[2,body.len()as u8]);wasm.extend(body);wasm};
        assert!(request_free(&module("random"),&mut b)?);assert!(!request_free(&module("request"),&mut b)?);
        let mut corrupt=module("read");corrupt.pop();assert!(request_free(&corrupt,&mut b).is_err());Ok(())
    }
    #[test]
    fn semantic_receipts_preserve_effect_and_seed_evidence_without_timing_equivalence()->Result<()>{
        let original=json!({"abi":operative::sandbox::ABI,"body":"exact","entry":"invoke","fuel":37,"hostWork":41,"readBytes":120,
            "calls":[],"seedCounters":{"3":5},"immutableInputHandles":[1],"outputPromotionAuthorized":false});
        let mut measured=original.clone();measured["fuel"]=json!(38);measured["readBytes"]=json!(240);
        assert_eq!(semantic_receipt(&original)?,semantic_receipt(&measured)?);
        measured["seedCounters"]["3"]=json!(6);assert_ne!(semantic_receipt(&original)?,semantic_receipt(&measured)?);
        measured["calls"]=json!([{"kind":0}]);assert!(semantic_receipt(&measured).is_err());Ok(())
    }
}
