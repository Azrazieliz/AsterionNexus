//! Authenticate embedded learning origins and restore private learning state.
//! File content never supplies a storage path or a new source authorization.
use super::*;
use sha2::{Digest as _,Sha256};
use crate::owned_training::CheckpointStorage;
use std::{fs,io::Write};

#[path="native_portable_recovery.rs"]
mod portable;

/// A private destination supplied by the independently trusted opening host.
/// Nothing in a package, mechanism argument or recovery query grants a path.
pub(super) struct RecoveryGrant{root:PathBuf,maximum:u64,job:String,profile:String,revision:String,portable:Option<portable::Grant>}
impl RecoveryGrant{
    pub(super) fn new(value:&Value)->Result<Self>{
        let is_portable=value["schema"]=="asterion.portable-learning-recovery-grant/1";
        let fields=if is_portable{vec!["schema","directory","maximumStorageBytes","job","profile","sourceRevision","restoreOptimizer","portable"]}
            else{vec!["schema","directory","maximumStorageBytes","job","profile","sourceRevision","allowNewOptimizer"]};
        let allowed=if is_portable{value["restoreOptimizer"]==true}
            else{value["schema"]=="asterion.embedded-learning-recovery-grant/1"&&value["allowNewOptimizer"]==true};
        if value.as_object().is_none_or(|v|v.len()!=fields.len()||fields.iter().any(|key|!v.contains_key(*key)))||
            !allowed{
            return Err("E_PERMISSION: exact opening-host learning recovery grant".into())
        }
        let job=operative::field(value,"job")?.to_owned();NamespaceId::from_str(&job)?;
        let profile=operative::field(value,"profile")?.to_owned();
        if !matches!(Profile::parse(&profile)?,Profile::Executable(1..=9)){return Err("E_PERMISSION: executable recovery profile".into())}
        let revision=operative::field(value,"sourceRevision")?.to_owned();Digest::from_str(&revision)?;
        let root=PathBuf::from(operative::field(value,"directory")?);
        let maximum=value["maximumStorageBytes"].as_u64().filter(|v|(4<<20..=9_007_199_254_740_991u64).contains(v)).ok_or("E_RESOURCE: private recovery storage")?;
        if !root.is_absolute()||root.file_name().and_then(|v|v.to_str())!=Some("spans")||
            root.parent().and_then(|v|v.file_name()).and_then(|v|v.to_str())!=Some(job.as_str())||
            root.parent().and_then(|v|v.parent()).and_then(|v|v.file_name()).and_then(|v|v.to_str())!=Some("nexus-creator-components")||
            root.canonicalize()?!=root||!root.is_dir(){return Err("E_PERMISSION: dedicated private recovery job required".into())}
        let portable=if is_portable{Some(portable::Grant::new(&value["portable"],&root)?)}else{None};
        Ok(Self{root,maximum,job,profile,revision,portable})
    }
}

impl NativeSession {
    fn original_tensor(&self,d:&Value,b:&mut Budget<'_>)->Result<Value>{
        let size=d["bytes"].as_u64().filter(|n|*n>0).ok_or("E_MODEL: parameter extent")?;
        let shape=crate::owned_inference::integers(&d["shape"])?;
        if (crate::owned_inference::extent(&shape)?as u64).checked_mul(4)!=Some(size){return Err("E_INTEGRITY: embedded parameter shape extent".into())}
        let mut hash=Sha256::new();
        let mut end=0;
        for item in d["chunks"].as_array().ok_or("E_MODEL: parameter spans")? {
            if item["kind"]!=6 || item.as_object().is_none_or(|o|o.len()!=3) {
                return Err("E_INTEGRITY: expected whole native parameter spans".into())
            }
            let span=resource_span(&self.source.reader,item,end,size,b)?;
            let chunk={
                let available=b.limits.memory_bytes;
                let cancel=b.cancellation();
                let debit=std::cell::RefCell::new(&mut *b);
                self.source.reader.get_metered(span.digest,available,cancel,&|work,bytes|debit.borrow_mut().charge(work,bytes))?
            };
            for block in chunk.bytes.chunks(65536){
                b.charge((block.len() as u64).div_ceil(64),0)?;
                if block.len()%4!=0||block.chunks_exact(4).any(|w|!f32::from_le_bytes(w.try_into().expect("f32 word")).is_finite()){
                    return Err("E_NUMERIC: finite aligned embedded parameter".into())
                }
                hash.update(block);
            }
            end=span.end;
        }
        if end!=size || d["dtype"]!="<f4" || d["sha256"]!=format!("{:x}",hash.finalize()) {
            return Err("E_INTEGRITY: imported parameter bytes differ".into())
        }
        Ok(json!({"dtype":"f32le","bytes":size,"shape":d["shape"],"sha256":d["sha256"]}))
    }

    fn learning_material(&self,q:&Value,b:&mut Budget<'_>)->Result<(Value,BTreeMap<String,Value>,Option<Value>)>{
        let manifest=&self.source.reader.manifest().manifest;
        if !self.compute||self.output_only||self.source.reader.authority()!=AuthorityState::Authorized||
            q["expected"]!=self.source.revision()||!manifest.dependencies.is_empty()||
            !matches!(manifest.profile,Some(Profile::Executable(1..=9))){
            return Err("E_PERMISSION: current signed standalone executable required".into())
        }
        let writing=matches!(manifest.profile,Some(Profile::Executable(7)));
        let mut out=json!({"parameters":{},"parameter_acquisition":{}});
        let mut seen:BTreeMap<String,Value>=BTreeMap::new();
        let mut blueprint:Option<Value>=None;
        let mut blueprint_presence:Option<bool>=None;
        let mut heads=0;
        let ceiling=b.limits.memory_bytes/5;
        for (name,export) in &manifest.exports {
            if !(if writing {name.starts_with("writing/")||name=="produce/document"} else {name.starts_with("owned/")}) {continue}
            let m=self.source.record("mechanisms",&export.object.to_string(),b)?.ok_or("E_MODEL: missing exported head")?;
            let payload=&m["payload"];
            if payload["acquisitionState"]!="trained_candidate" {
                if payload.get("parameters").is_some(){return Err("E_MODEL: unauthenticated parameter set".into())}
                continue
            }
            crate::native_program::value_bytes(payload,ceiling,0)?;
            let lineage=&payload["acquisition"];
            if lineage.as_array().is_none_or(|a|a.len()!=1)||lineage[0]["schema"]!="asterion.initial-native-owned-lineage/1"{
                return Err("E_MODEL: unsupported acquisition lineage".into())
            }
            for (dst,src) in [("modelRevision","nativeModelRevision"),("lineage","acquisition"),("evidence_roots","evidence")]{
                if heads==0 {out[dst]=payload[src].clone()}
                else if out[dst]!=payload[src]{return Err("E_INTEGRITY: mixed parameter origins".into())}
            }
            let blueprint_id=payload.get("learningBlueprint").map(|value|value.as_str().filter(|id|!id.is_empty())
                .ok_or("E_INTEGRITY: exact embedded blueprint reference")).transpose()?;
            if blueprint_presence.is_some_and(|present|present!=blueprint_id.is_some()){
                return Err("E_INTEGRITY: mixed recoverable and legacy learned heads".into())
            }
            blueprint_presence=Some(blueprint_id.is_some());
            if let Some(id)=blueprint_id{
                let record=self.source.record("objects",id,b)?.ok_or("E_INTEGRITY: missing embedded learning blueprint")?;
                let body=&record["payload"];
                if record["type"]!="owned:learning-blueprint"||body["schema"]!="asterion.embedded-learning-blueprint/1"||
                    body["modelRevision"]!=payload["nativeModelRevision"]||body["profile"]!=json!(format!("E{:02}",match manifest.profile{Some(Profile::Executable(n))=>n,_=>0}))||
                    body["requestSha256"]!=lineage[0]["requestSha256"]||body["checkpointSha256"]!=lineage[0]["checkpointSha256"]||
                    body["signerSha256"]!=lineage[0]["signerSha256"]||body["optimizerHistoryEmbedded"]!=false{
                    return Err("E_INTEGRITY: blueprint does not belong to this exact learned revision".into())
                }
                if let Some(old)=&blueprint{if old!=body{return Err("E_INTEGRITY: conflicting embedded learning architectures".into())}}
                else{crate::native_program::value_bytes(body,ceiling,0)?;blueprint=Some(body.clone());}
            }
            let program=self.source.record("objects",operative::field(payload,"program")?,b)?.ok_or("E_MODEL: missing program")?;
            crate::native_program::value_bytes(&program,ceiling,0)?;
            let mut used=BTreeSet::new();
            for pointer in ["","/field","/forward","/encoder"]{
                let Some(graph)=program["payload"].pointer(pointer) else {continue};
                let Some(parameters)=graph["parameters"].as_object() else {continue};
                for desc in parameters.values(){
                    let key=operative::field(desc,"owned_name")?;
                    let d=&payload["parameters"][key];
                    let history=&payload["parameterAcquisition"][key];
                    let mut registered=d.clone();
                    if !registered.is_object()||!history.is_object(){return Err("E_MODEL: incomplete parameter provenance".into())}
                    registered["owned_name"]=json!(key);
                    if &registered!=desc{return Err("E_INTEGRITY: mismatched graph parameter".into())}
                    used.insert(key);
                    if let Some(old)=seen.get(key){
                        if old!=d||&out["parameter_acquisition"][key]!=history{return Err("E_INTEGRITY: inconsistent shared weight".into())}
                    }else{
                        out["parameters"][key]=self.original_tensor(d,b)?;
                        out["parameter_acquisition"][key]=history.clone();
                        seen.insert(key.to_owned(),d.clone());
                    }
                }
            }
            if used.is_empty()||payload["parameters"].as_object().is_none_or(|t|t.len()!=used.len()){
                return Err("E_INTEGRITY: graph parameter coverage".into())
            }
            let live=crate::native_program::value_bytes(&out,ceiling.min(b.limits.output_bytes),0)?;
            b.charge(live.div_ceil(64),0)?;
            heads+=1;
        }
        if heads==0{return Err("E_UNAVAILABLE: no acquired model lineage".into())}
        out["heads"]=json!(heads);
        out["embeddedBlueprintAvailable"]=json!(blueprint.is_some());
        Ok((out,seen,blueprint))
    }

    pub(super) fn learning_origin(&self,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        self.learning_material(q,b).map(|(origin,_,_)|origin)
    }

    fn recover_tensor(&self,d:&Value,work:&learning_cycle::Work,footprint:&mut u64,b:&mut Budget<'_>)->Result<Value>{
        let size=d["bytes"].as_u64().ok_or("E_MODEL: recovered parameter size")?;
        let mut full=Sha256::new();let mut end=0;let mut spans=Vec::new();
        for item in d["chunks"].as_array().ok_or("E_MODEL: embedded parameter chunks")?{
            let span=resource_span(&self.source.reader,item,end,size,b)?;
            let chunk={
                let available=b.limits.memory_bytes/3;let cancel=b.cancellation();let debit=std::cell::RefCell::new(&mut *b);
                self.source.reader.get_metered(span.digest,available,cancel,&|work,bytes|debit.borrow_mut().charge(work,bytes))?
            };
            for raw in chunk.bytes.chunks(1<<20){
                b.charge(raw.len()as u64*3+1,0)?;full.update(raw);
                let sha=format!("{:x}",Sha256::digest(raw));
                let reference=json!({"sha256":sha,"nativeDigest":Digest::chunk(ChunkKind::NATIVE,raw).to_string(),"bytes":raw.len()});
                let destination=acquisition_storage::span_path(&work.root,&reference)?;
                if destination.exists(){
                    let metadata=fs::symlink_metadata(&destination)?;
                    if !metadata.file_type().is_file()||metadata.len()!=raw.len()as u64{return Err("E_INTEGRITY: conflicting recovery span".into())}
                }else{
                    *footprint=footprint.checked_add(raw.len()as u64).filter(|n|*n<=work.storage).ok_or("E_RESOURCE_EXHAUSTED: recovered parameter storage")?;
                    let mut stage=tempfile::NamedTempFile::new_in(&work.root)?;
                    stage.write_all(raw)?;stage.as_file().sync_all()?;
                    stage.persist_noclobber(&destination).map_err(|e|e.error)?;
                }
                spans.push(reference);
            }
            end=span.end;
        }
        if end!=size||d["sha256"]!=format!("{:x}",full.finalize()){return Err("E_INTEGRITY: recovered parameter digest".into())}
        Ok(json!({"dtype":"f32le","shape":d["shape"],"bytes":size,"sha256":d["sha256"],"nativeSpans":spans}))
    }

    /// Reconstruct weights, or restore separately supplied exact moments under
    /// this edition's historical pins. Both variants enroll a fresh learning
    /// job and never masquerade as a newly completed historical curriculum.
    pub(super) fn recover_learning_state(&self,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        let grant=self.learning_recovery.as_deref().ok_or("E_PERMISSION: no opening-host learning recovery grant")?;
        let profile=format!("E{:02}",match self.source.reader.manifest().manifest.profile{Some(Profile::Executable(n))=>n,_=>0});
        if grant.revision!=self.source.revision()||grant.profile!=profile||q.as_object().is_none_or(|v|v.len()!=2)||
            q["method"]!="nativeRecoverLearning"{return Err("E_PERMISSION: exact source-bound recovery operation".into())}
        let (origin,descriptors,blueprint)=self.learning_material(q,b)?;
        if origin["lineage"][0].get("voiceAcousticSuccessor").is_some(){
            return Err("E_INCOMPLETE: full Voice successor recovery needs both exact parameter/Adam journal origins".into())
        }
        let directory=grant.root.parent().ok_or("E_PERMISSION: recovery job directory")?;
        let work=learning_cycle::Work::open(&json!({"journal":directory,"maximumJournalBytes":grant.maximum,"maximumStateBytes":grant.maximum.min(super::initial_acquisition::portable_metadata(b.limits.memory_bytes).1)}),"spans",true)?;
        if work.root!=grant.root{return Err("E_PERMISSION: recovery storage changed".into())}
        if let Some(portable)=&grant.portable{
            drop(descriptors);
            let held=crate::native_program::value_bytes(&origin,b.limits.memory_bytes,0)?.checked_add(
                blueprint.as_ref().map(|plan|crate::native_program::value_bytes(plan,b.limits.memory_bytes,0)).transpose()?.unwrap_or(0))
                .ok_or("E_LIMIT: retained portable edition anchor")?;
            let available=b.limits.memory_bytes.checked_sub(held).ok_or("E_RESOURCE_EXHAUSTED: portable verification after edition anchors")?;
            return b.with_memory_cap(available,|b|portable::restore(self,grant,portable,&work,&origin,blueprint.as_ref(),b))
        }
        let mut footprint=work.storage_footprint(b)?.bytes;let mut parameters=json!({});
        for (name,d) in &descriptors{
            b.branch()?;let wire=format!("parameter/{name}");
            parameters[&wire]=json!({"step":0,"acquisition":{"updates":0,"evidence":[],"objectives":[]},
                "tensor":self.recover_tensor(d,&work,&mut footprint,b)?});
        }
        let store=acquisition_storage::Storage::open(&work.root,work.storage,Some(&json!({"parameters":parameters})),b)?;
        store.admit_metadata(b.limits.memory_bytes/8)?;
        let reads=b.nested_read_meter((b.limits.read_bytes-b.read_bytes)/2);store.grant(reads.clone(),work.storage)?;
        let mut numeric=crate::owned_inference::Budget::new(b.limits.memory_bytes/2,b.limits.work-b.work);
        for row in parameters.as_object_mut().ok_or("E_TYPE: recovered parameter bank")?.values_mut(){
            let shape=crate::owned_inference::integers(&row["tensor"]["shape"])?;
            let zero=numeric.with_live_scope(|n|store.zero_f64(&shape,n,b.cancellation()))?;
            row["first"]=zero.clone();row["second"]=zero;
        }
        store.persist_seed(&json!({"parameters":parameters}),&mut numeric,b.cancellation())?;
        b.charge(numeric.work,0)?;b.observed_precharged_reads(reads.used())?;
        acquisition_storage::verify_retained_checkpoint(&work.root,&json!({"parameters":parameters}),b)?;
        operative::durable::sync_directory(&work.root)?;
        if let Some(plan)=&blueprint{
            let mapping=plan["proposal"]["architecture"]["source"]["parameterNames"].as_object().ok_or("E_INTEGRITY: recovery blueprint parameter map")?;
            let catalog=plan["proposal"]["architecture"]["parameters"].as_object().ok_or("E_MODEL: recovered blueprint")?;
            if mapping.len()!=descriptors.len()||mapping.iter().any(|(wire,name)|
                name.as_str().is_none_or(|name|wire!=&format!("parameter/{name}")||!descriptors.contains_key(name)))||
                catalog.len()!=mapping.len()||catalog.keys().any(|wire|!mapping.contains_key(wire))||
                plan["proposal"]["architecture"]["profile"]!=profile{
                return Err("E_INTEGRITY: package blueprint does not cover its recovered parameter set".into())
            }
            for (wire,desc) in catalog{
                if desc["shape"]!=parameters[wire]["tensor"]["shape"]||desc["dtype"]!="f32le"{
                    return Err("E_INTEGRITY: recovered architecture tensor shape or representation".into())
                }
            }
        }
        Ok(json!({"schema":"asterion.embedded-learning-recovery/1","job":grant.job,"profile":profile,
            "sourceNamespace":self.source.namespace(),"sourceRevision":self.source.revision(),"modelRevision":origin["modelRevision"],
            "sourceLineage":origin["lineage"],"sourceEvidence":origin["evidence_roots"],"sourceParameterAcquisition":origin["parameter_acquisition"],
            "proposal":blueprint.as_ref().map(|v|&v["proposal"]),"parameters":parameters,"maximumStorageBytes":grant.maximum,
            "recoveryClass":"verified-embedded-weights-new-optimizer","optimizerHistoryPreserved":false,
            "historicalParameterValuesPreserved":true,"empiricallyQualified":false,"accepted":false,"complete":false}))
    }
}
