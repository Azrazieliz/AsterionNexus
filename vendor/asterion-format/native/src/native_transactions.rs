//! Concrete immutable-package admission for the existing host's local or
//! multi-store transaction journals. The journal stores only publication
//! vectors/decisions; it is not a library knowledge or execution service.
use crate::{native_session::verify_statement,native_construct,
    neutral::{ChunkRead,identity::{Digest,NamespaceId,SemanticId,TrustedKeys},container::{Reader,ReadLimits},merkle::MerkleMap},
    operative::{self,Budget,Limits,transactions::{Admission,Decision,HeadVector,ReadGuard,Proposal,DecisionReceipt,Journal}},Result};
use serde_json::{json,Value};
use std::{cell::RefCell,collections::{BTreeMap,BTreeSet},path::{Path,PathBuf},str::FromStr,sync::atomic::AtomicBool};

pub struct PackageAdmission {
    pub files:BTreeMap<String,PathBuf>,pub trust:TrustedKeys,
    pub coordinators:BTreeSet<String>,pub independent_evaluators:BTreeSet<String>,
    pub participant:String,
}
struct BudgetRead<'a,'b,'c>{reader:&'a Reader,budget:RefCell<&'b mut Budget<'c>>,memory:u64,cancel:&'c AtomicBool}
impl<'a,'b,'c> BudgetRead<'a,'b,'c>{
    fn new(reader:&'a Reader,budget:&'b mut Budget<'c>)->Self{let memory=budget.limits.memory_bytes/4;let cancel=budget.cancellation();Self{reader,budget:RefCell::new(budget),memory,cancel}}
    fn maximum_nodes(&self)->usize{let b=self.budget.borrow();usize::try_from(b.limits.work.saturating_sub(b.work)).unwrap_or(usize::MAX)}
    fn admit(&self,table:&str)->Result<()>{self.budget.borrow_mut().charge(1,0)?;self.reader.verify_semantic_index(table,self,self.maximum_nodes(),usize::try_from(self.memory)?,self.cancel)?;Ok(())}
}
impl ChunkRead for BudgetRead<'_,'_,'_>{
fn get(&self,digest:Digest)->Result<crate::neutral::Chunk>{self.get_bounded(digest,self.memory,self.cancel)}
fn get_bounded(&self,digest:Digest,memory:u64,cancel:&AtomicBool)->Result<crate::neutral::Chunk>{
    self.reader.get_metered(digest,self.memory.min(memory),cancel,
        &|work,physical|self.budget.borrow_mut().charge(work,physical))
}}
fn closure(reader:&Reader,roots:&BTreeSet<Digest>,b:&mut Budget<'_>)->Result<crate::neutral::closure::Materialization>{
    let policy=crate::neutral::closure::Limits{chunks:usize::try_from(b.limits.memory_bytes/4096)?.min(1_000_000),
        bytes:b.limits.read_bytes.saturating_sub(b.read_bytes),depth:(b.limits.depth as usize).min(1024),include_replay:true,include_optional:false,memory_bytes:b.limits.memory_bytes/4};
    let store=BudgetRead::new(reader,b);
    for table in ["objects","assertions","relations","mechanisms"]{store.admit(table)?;}
    crate::neutral::closure::plan_metered(&store,roots,policy,store.cancel,&|work|store.budget.borrow_mut().charge(work,0))
}
/// An authored K03 edit cannot publish an internally incompatible version
/// merely because the owner omitted a caller-selected validation predicate.
/// This is structural admission over the signed candidate, not an
/// observation of rendered focal visibility or an empirical quality check.
pub(crate) fn verify_theme_publication(reader:&Reader,b:&mut Budget<'_>)->Result<()>{
    let manifest=&reader.manifest().manifest;
    if manifest.profile!=Some(crate::neutral::identity::Profile::parse("K03")?){return Ok(());}
    let profile=manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: signed Theme profile export")?;
    let store=BudgetRead::new(reader,b);
    store.admit("objects")?;
    let table=MerkleMap{root:manifest.semantic_roots.get("objects").copied()};
    let hash=table.get(&store,&profile.object.key())?.ok_or("E_INCOMPLETE: signed Theme profile object")?;
    let chunk=store.get(hash)?;
    drop(store);
    if chunk.kind!=crate::neutral::ChunkKind::OBJECT{return Err("E_INTEGRITY: signed Theme profile object kind".into());}
    let mut record=crate::native_session::decode_projection(&chunk.bytes,b.limits.memory_bytes)?;
    drop(chunk);
    if record["id"]!=profile.object.to_string()||record["type"]!="asterion:profile"{
        return Err("E_INTEGRITY: signed Theme profile object identity".into());
    }
    let theme=record.pointer_mut("/payload/data/theme").map(Value::take)
        .or_else(||record.pointer_mut("/payload/theme").map(Value::take)).filter(Value::is_object)
        .ok_or("E_INCOMPLETE: signed Theme authority for publication")?;
    drop(record);
    // No top-level default content is provided: a named internal version
    // must resolve its own full content plus legitimately shared content.
    let mut snapshot=json!({"namespace":manifest.namespace.to_string(),"revision":reader.revision().to_string(),"data":{}});
    snapshot["data"]["theme"]=theme;
    let memory=b.limits.memory_bytes;
    let retained=crate::native_program::value_bytes(&snapshot,memory,0)?;
    b.charge(retained.div_ceil(32).saturating_add(1),0)?;
    b.limits.memory_bytes=memory.checked_sub(retained).ok_or("E_RESOURCE_EXHAUSTED: signed Theme authority plus resolved version")?;
    let result=(||->Result<()>{
        let versions=&snapshot["data"]["theme"]["versions"];
        let check=|version:&str,b:&mut Budget<'_>|->Result<()>{
            b.charge(1,0)?;
            let resolved=crate::derivatives::resolve_theme_bounded(&snapshot,version,b)?;
            if resolved["state"]!="resolved"{
                return Err(format!("E_CONFLICT: signed Theme candidate has an unresolved version: {version}").into());
            }
            Ok(())
        };
        match versions{
            Value::Object(rows) if !rows.is_empty()=>for id in rows.keys(){check(id,b)?;},
            Value::Array(rows) if !rows.is_empty()=>for row in rows{check(operative::field(row,"id")?,b)?;},
            _=>return Err("E_INCOMPLETE: signed Theme candidate has no internal versions".into()),
        }
        Ok(())
    })();
    b.limits.memory_bytes=memory;
    result
}
pub(crate) fn local_publication_id(participant:&str,parent:&HeadVector,namespace:&str,revision:&str)->Result<String>{
    operative::digest("local-publication",&json!({"participant":participant,"parent":parent,"namespace":namespace,"revision":revision}))
}

/// Conservative confirmation for a caller interrupted after local commit:
/// the journal pointer itself must name this transaction and the exact head.
/// Equal revision text without the transaction is not evidence of this run.
pub(crate) fn confirms_local_publication(vector:&HeadVector,parent:&HeadVector,id:&str,namespace:&str,revision:&str)->bool{
    vector.epoch>parent.epoch&&vector.transaction.as_deref()==Some(id)&&
        vector.heads.get(namespace).is_some_and(|head|head==revision)
}

pub fn publish_local(journal:&Journal,participant:&str,parent:HeadVector,namespace:&str,revision:&str,
    files:BTreeMap<String,PathBuf>,trust:TrustedKeys,key:&ed25519_dalek::SigningKey,
    writes:BTreeSet<String>,limits:Limits,cancel:&AtomicBool)->Result<HeadVector>{
    let mut budget=Budget::new(limits,cancel);
    publish_local_bounded(journal,participant,parent,namespace,revision,files,trust,key,writes,&mut budget)
}
pub fn publish_local_bounded(journal:&Journal,participant:&str,parent:HeadVector,namespace:&str,revision:&str,
    files:BTreeMap<String,PathBuf>,trust:TrustedKeys,key:&ed25519_dalek::SigningKey,
    writes:BTreeSet<String>,budget:&mut Budget<'_>)->Result<HeadVector>{
    publish_local_witnessed_bounded(journal,participant,parent,namespace,revision,files,trust,key,writes,
        BTreeSet::new(),BTreeSet::new(),Vec::new(),budget)
}
/// Same publication/CAS machinery with actual independently signed witness
/// chunks. The supplied checks are evaluated by PackageAdmission during
/// prepare and again during the durable decision, never trusted as metadata.
pub fn publish_local_witnessed_bounded(journal:&Journal,participant:&str,parent:HeadVector,namespace:&str,revision:&str,
    files:BTreeMap<String,PathBuf>,trust:TrustedKeys,key:&ed25519_dalek::SigningKey,writes:BTreeSet<String>,
    witnesses:BTreeSet<String>,independent_evaluators:BTreeSet<String>,obligations:Vec<Value>,budget:&mut Budget<'_>)->Result<HeadVector>{
    use ed25519_dalek::Signer;
    if writes.is_empty(){return Err("E_TYPE: empty canonical publication".into());}
    if !witnesses.is_empty()&&(independent_evaluators.is_empty()||obligations.is_empty()){
        return Err("E_EVALUATION: witnessed publication requires granted independent authorities and actual predicates".into());
    }
    let admission=PackageAdmission{files,trust,participant:participant.into(),coordinators:BTreeSet::from([namespace.into()]),independent_evaluators};
    let source=admission.reader(namespace,revision,budget)?;
    let mut reads=Vec::new();
    for(name,old)in &parent.heads{
        if admission.files.contains_key(name){
            let reader=admission.reader(name,old,budget)?;
            reads.push(ReadGuard{namespace:name.clone(),revision:old.clone(),records:BTreeMap::new(),
                ranges:reader.manifest().manifest.semantic_roots.iter().map(|(table,root)|(table.clone(),root.to_string())).collect(),constraints:BTreeSet::new()});
        }
    }
    let id=local_publication_id(participant,&parent,namespace,revision)?;
    let mut proposal=Proposal{id:id.clone(),parent,heads:BTreeMap::from([(namespace.into(),revision.into())]),reads,
        writes:BTreeMap::from([(namespace.into(),writes)]),obligations,witnesses:witnesses.clone(),authority:Value::Null,
        retention_roots:source.manifest().manifest.required_roots(true).into_iter().map(|root|root.to_string()).collect(),coordinator:Some(namespace.into())};
    proposal.retention_roots.extend(witnesses);
    drop(source);
    let sign=|domain:&str,body:&Value|->Result<Value>{
        let digest=operative::digest(domain,body)?;let hex=|bytes:&[u8]|bytes.iter().map(|b|format!("{b:02x}")).collect::<String>();
        Ok(json!({"publicKey":hex(&key.verifying_key().to_bytes()),"signature":hex(&key.sign(digest.as_bytes()).to_bytes())}))
    };
    let mut body=serde_json::to_value(&proposal)?;body.as_object_mut().ok_or("E_TYPE: proposal")?.remove("authority");
    proposal.authority=json!({"grants":[{"namespace":namespace,"proof":sign("transaction-proposal",&body)?}]});
    let proposal_digest=journal.prepare(&proposal,&admission,budget)?;
    let votes=BTreeMap::from([(participant.to_owned(),proposal_digest.clone())]);
    let common=json!({"transaction":id,"decision":"commit","proposals":votes,"votes":votes});
    let common_record=json!({"coordinator":namespace,"body":common,"proof":sign("coordinator-decision",&common)?});
    let mut receipt=DecisionReceipt{transaction:id.clone(),proposal_digest:proposal_digest.clone(),coordinator:namespace.into(),
        decision:crate::operative::transactions::Decision::Commit,participants:BTreeMap::from([(participant.into(),proposal_digest)]),signature:Value::Null};
    let mut body=serde_json::to_value(&receipt)?;body.as_object_mut().ok_or("E_TYPE: decision")?.remove("signature");
    receipt.signature=sign("transaction-decision",&body)?;
    journal.record_coordinator_delivery(&id,&common_record,&receipt,&admission,budget)?;
    journal.decide_bounded(&receipt,&admission,budget)
}
const ROLLBACK_PATHS:&str="/nativeRollback/verifiedPaths";

impl PackageAdmission{
    /// An owner-signed predicate cannot satisfy itself with textual hashes.
    /// Reopen each signed link of the path from the guarded current head to
    /// the selected historical revision, then compare its actual operative
    /// state with the fresh signed descendant and admit the retained closure.
    fn verify_rollback_paths(&self,p:&Proposal,b:&mut Budget<'_>)->Result<Option<Value>>{
        let mut verified=None;
        for predicate in &p.obligations{
            b.charge(1,0)?;
            if predicate.pointer("/left/path").and_then(Value::as_str)!=Some(ROLLBACK_PATHS){continue;}
            if verified.is_some()||predicate["op"]!="eq"||predicate.as_object().is_none_or(|v|v.len()!=3)
                ||predicate["left"].as_object().is_none_or(|v|v.len()!=1)
                ||predicate["right"].as_object().is_none_or(|v|v.len()!=1){
                return Err("E_TYPE: exact native rollback guard".into());
            }
            let paths=predicate.pointer("/right/literal").and_then(Value::as_object)
                .filter(|paths|!paths.is_empty()&&paths.len()==p.heads.len()&&paths.keys().all(|owner|p.heads.contains_key(owner)))
                .ok_or("E_SCOPE: native rollback must verify every written owner")?;
            for(namespace,path)in paths{
                let revisions=path.as_array().filter(|v|v.len()>=2&&(v.len() as u64)<=u64::from(b.limits.depth))
                    .ok_or("E_LIMIT: exact retained rollback path depth")?;
                let current=p.parent.heads.get(namespace).ok_or("E_SCOPE: rollback owner is absent from the guarded current vector")?;
                let proposed=p.heads.get(namespace).ok_or("E_SCOPE: rollback owner is absent from the new vector")?;
                if revisions[0].as_str()!=Some(current.as_str())||revisions.iter().any(|rev|rev.as_str()==Some(proposed.as_str()))
                    ||!p.reads.iter().any(|guard|guard.namespace==*namespace&&guard.revision==*current&&
                        (!guard.records.is_empty()||!guard.ranges.is_empty())){
                    return Err("E_SCOPE: rollback requires a new revision and exact current semantic read guards".into());
                }
                for (i,pair) in revisions.windows(2).enumerate(){
                    let prefix=&revisions[..=i];
                    b.charge((prefix.len() as u64).checked_add(1).ok_or("E_LIMIT: rollback ancestry work")?,0)?;
                    if prefix.contains(&pair[1]){return Err("E_CONFLICT: repeated rollback ancestry revision".into());}
                    let from=pair[0].as_str().ok_or("E_TYPE: rollback link")?;
                    let older=Digest::from_str(pair[1].as_str().ok_or("E_TYPE: rollback predecessor")?)?;
                    let reader=self.reader(namespace,from,b)?;
                    if !reader.manifest().manifest.parents.contains(&older){
                        return Err("E_CONFLICT: rollback path is not a retained signed ancestry".into());
                    }
                }
                let historical=revisions.last().and_then(Value::as_str).ok_or("E_TYPE: rollback target revision")?;
                let old=self.reader(namespace,historical,b)?;
                let memory=coherent_free(b.limits.memory_bytes,&[old.resident_bytes()?])?;
                b.with_memory_cap(memory,|b|{
                    let next=self.reader(namespace,proposed,b)?;
                    coherent_free(memory,&[next.resident_bytes()?])?;
                    let source=&old.manifest().manifest;
                    let dest=&next.manifest().manifest;
                    if source.genesis!=dest.genesis||source.profile!=dest.profile||!dest.parents.contains(&Digest::from_str(current)?)
                        ||source.semantic_roots!=dest.semantic_roots||source.type_root!=dest.type_root||
                        source.contract_root!=dest.contract_root||source.owned_roots!=dest.owned_roots||
                        source.dependencies!=dest.dependencies||source.exports!=dest.exports{
                        return Err("E_CONSTRAINT: fresh rollback does not restore the exact historical operative state".into());
                    }
                    // Old source/evidence roots are part of the restored
                    // required closure. The newly signed rollback can add
                    // independent evidence/receipts, but not remove those pins.
                    let evidence_work=u64::try_from(source.evidence_roots.len().checked_add(dest.evidence_roots.len())
                        .ok_or("E_LIMIT: rollback evidence root comparison")?)?;
                    b.charge(evidence_work.saturating_add(1),0)?;
                    if !source.evidence_roots.is_subset(&dest.evidence_roots){
                        return Err("E_CONSTRAINT: fresh rollback drops required historical evidence roots".into());
                    }
                    Ok(())
                })?;
                drop(old);
                self.verify_closure(namespace,historical,&BTreeSet::new(),b)?;
            }
            let extent=crate::native_program::value_bytes(&predicate["right"]["literal"],b.limits.memory_bytes/8,0)?;
            b.charge(extent.div_ceil(16)+1,0)?;
            verified=Some(json!({"verifiedPaths":paths}));
        }
        Ok(verified)
    }
    fn limits(b:&Budget<'_>)->Result<ReadLimits>{
        let memory=b.limits.memory_bytes/4;let reads=b.limits.read_bytes.saturating_sub(b.read_bytes);
        if memory<64<<10||reads==0{return Err("E_RESOURCE_EXHAUSTED: participant opening grant".into());}
        let mut limits=ReadLimits::default();limits.live_decode_bytes=limits.live_decode_bytes.min(memory);
        limits.directory_entries=limits.directory_entries.min(usize::try_from(memory/512)?);
        limits.directory_bytes=limits.directory_bytes.min(memory/4).min(reads);
        limits.raw_record_bytes=limits.raw_record_bytes.min(memory/2);limits.stored_record_bytes=limits.stored_record_bytes.min(memory/2);
        limits.recovery_scan_bytes=limits.recovery_scan_bytes.min(memory/4).min(reads);Ok(limits)
    }
    fn reader(&self,namespace:&str,revision:&str,b:&mut Budget<'_>)->Result<Reader>{
        b.check()?;let limits=Self::limits(b)?;
        let reader=crate::native_open::reader(self.files.get(namespace).ok_or("E_UNAVAILABLE: transaction participant file")?,limits,
            Some(Digest::from_str(revision)?),Some(&self.trust),b).map_err(|error|{
            match error.to_string().as_str(){
                "E_UNAVAILABLE: exact revision absent from retained physical and logical history"|
                "E_UNAVAILABLE: pinned revision history"=>
                    format!("E_UNAVAILABLE: transaction package revision absent {namespace}@{revision}").into(),
                _=>error,
            }
        })?;
        crate::native_construct::deny_clinical_publication(&reader.manifest().manifest)?;
        if reader.manifest().manifest.namespace.to_string()!=namespace{return Err("E_AUTHORITY: participant namespace".into());}Ok(reader)
    }
    fn latest(&self,path:&Path,b:&mut Budget<'_>)->Result<Reader>{
        b.check()?;let limits=Self::limits(b)?;
        crate::native_open::reader(path,limits,None,Some(&self.trust),b)
    }
    fn signed_chunk(&self,id:&str,b:&mut Budget<'_>)->Result<Value>{
        let digest=Digest::from_str(id)?;
        for path in self.files.values(){
            let reader=self.latest(path,b)?;
            if reader.inventory().contains_key(&digest){
                let chunk=BudgetRead::new(&reader,b).get(digest)?;
                let record=crate::native_session::decode_projection(&chunk.bytes,b.limits.memory_bytes/2)?;
                let body=record.get("payload").unwrap_or(&record);
                let issuer=operative::field(body,"issuer")?;
                if !self.independent_evaluators.contains(issuer){return Err("E_AUTHORITY: independent transaction evaluator is not granted".into());}
                verify_statement(&self.trust,issuer,"transaction-witness",&body["statement"],&body["proof"])?;
                return Ok(body["statement"].clone());
            }
        }Err("E_UNAVAILABLE: signed transaction witness bytes".into())
    }
}
impl Admission for PackageAdmission{
    fn authorize(&self,p:&Proposal,b:&mut Budget<'_>)->Result<()>{
        b.charge(1,0)?;
        let mut body=serde_json::to_value(p)?;body.as_object_mut().ok_or("E_TYPE: transaction")?.remove("authority");
        let grants=p.authority["grants"].as_array().ok_or("E_AUTHORITY: per-owner transaction grants")?;
        for(namespace,revision)in &p.heads{
            let parsed=NamespaceId::from_str(namespace)?;let target=self.reader(namespace,revision,b)?;
            if target.manifest().manifest.namespace!=parsed{return Err("E_AUTHORITY: target independent owner".into());}
            let write=p.writes.get(namespace).ok_or("E_PERMISSION: owner write footprint")?;
            if write.is_empty(){return Err("E_PERMISSION: empty write footprint".into());}
            for id in write{if SemanticId::from_str(id)?.namespace!=parsed{return Err("E_AUTHORITY: foreign proposition write".into());}}
            // A signature binds the full proposed revision; the declared
            // semantic footprint must also include every changed record so
            // impact and reconciliation cannot be bypassed by omission.
            let previous=p.parent.heads.get(namespace).map(|revision|self.reader(namespace,revision,b)).transpose()?;
            if let Some(previous)=&previous{
                let manifest=&target.manifest().manifest;
                let old=&previous.manifest().manifest;
                if manifest.genesis!=old.genesis||manifest.profile!=old.profile||
                    (target.revision()!=previous.revision()&&!manifest.parents.contains(&previous.revision())){
                    return Err("E_CONFLICT: candidate must be a newly signed extension of the exact published head; rollback cannot repoint to historical bytes".into());
                }
            }
            for table in ["objects","assertions","relations","mechanisms"]{
                BudgetRead::new(&target,b).admit(table)?;if let Some(previous)=&previous{BudgetRead::new(previous,b).admit(table)?;}
                for(reader,other)in [(previous.as_ref(),Some(&target)),(Some(&target),previous.as_ref())]{
                    if let Some(reader)=reader{
                        let map=MerkleMap{root:reader.manifest().manifest.semantic_roots.get(table).copied()};
                        let other_map=MerkleMap{root:other.and_then(|r|r.manifest().manifest.semantic_roots.get(table).copied())};
                        if map.root==other_map.root{continue;}
                        let mut cursor=None;
                        loop{
                            let store=BudgetRead::new(reader,b);let page=map.range(&store,&[],None,cursor.as_ref(),1024,store.maximum_nodes(),store.cancel)?;drop(store);
                            for(raw,hash)in page.entries{
                                let other_hash=other.map(|r|other_map.get(&BudgetRead::new(r,b),&raw)).transpose()?.flatten();
                                if other_hash!=Some(hash){
                                    if raw.len()!=32{return Err("E_INTEGRITY: semantic index key extent".into());}
                                    let id=SemanticId{namespace:NamespaceId(raw[..16].try_into()?),local:raw[16..].try_into()?};id.validate()?;
                                    if !write.contains(&id.to_string()){return Err("E_PERMISSION: undeclared changed semantic record".into());}
                                }
                            }
                            match page.next{Some(next)=>cursor=Some(next),None=>break}
                        }
                    }
                }
            }
            let grant=grants.iter().find(|grant|grant["namespace"]==*namespace).ok_or("E_AUTHORITY: missing file-owner signature")?;
            verify_statement(&self.trust,namespace,"transaction-proposal",&body,&grant["proof"])?;
            verify_theme_publication(&target,b)?;
        }
        if let Some(coordinator)=&p.coordinator{
            if !self.coordinators.contains(coordinator){return Err("E_AUTHORITY: coordinator is not granted".into());}
        }Ok(())
    }
    fn validate_read(&self,guard:&ReadGuard,current:&HeadVector,b:&mut Budget<'_>)->Result<()>{
        if current.heads.get(&guard.namespace)!=Some(&guard.revision){return Err("E_CONFLICT: transaction read revision".into());}
        let reader=self.reader(&guard.namespace,&guard.revision,b)?;
        for(key,expected)in &guard.records{
            let(table,id)=key.split_once('/').ok_or("E_TYPE: semantic read guard")?;
            if !matches!(table,"objects"|"assertions"|"relations"|"mechanisms"){return Err("E_TYPE: read guard table".into());}
            let id=SemanticId::from_str(id)?;
            if id.namespace.to_string()!=guard.namespace{return Err("E_SCOPE: foreign read record".into());}
            let store=BudgetRead::new(&reader,b);store.admit(table)?;
            let hash=(MerkleMap{root:reader.manifest().manifest.semantic_roots.get(table).copied()}).get(&store,&id.key())?;
            if hash.map(|d|d.to_string()).as_deref()!=Some(expected.as_str())&&!(hash.is_none()&&expected=="absent"){
                return Err("E_CONFLICT: semantic compare guard".into());
            }
        }
        // The entire canonical table root guards selected ranges, including
        // negative/empty reads and phantoms, without a lossy index dependency.
        for(table,expected)in &guard.ranges{
            BudgetRead::new(&reader,b).admit(table)?;
            let actual=reader.manifest().manifest.semantic_roots.get(table).map(ToString::to_string);
            if actual.as_deref()!=Some(expected.as_str())&&!(actual.is_none()&&expected=="absent"){return Err("E_CONFLICT: predicate/range root".into());}
        }
        for constraint in &guard.constraints{BudgetRead::new(&reader,b).get(Digest::from_str(constraint)?)?;}
        Ok(())
    }
    fn verify_closure(&self,namespace:&str,revision:&str,roots:&BTreeSet<String>,b:&mut Budget<'_>)->Result<()>{
        let reader=self.reader(namespace,revision,b)?;
        let admitted=closure(&reader,&reader.manifest().manifest.required_roots(true),b)?;
        for root in roots{
            let digest=Digest::from_str(root)?;
            if admitted.chunks.contains_key(&digest){continue;}
            let mut found=false;
            if reader.inventory().contains_key(&digest){
                closure(&reader,&BTreeSet::from([digest]),b)?;found=true;
            }else{
                for path in self.files.values(){
                    let retained=self.latest(path,b)?;
                    if retained.inventory().contains_key(&digest){
                        closure(&retained,&BTreeSet::from([digest]),b)?;found=true;break;
                    }
                }
            }
            if !found{return Err("E_UNAVAILABLE: transaction retention root has no materialized closure".into());}
        }Ok(())
    }
    fn witness_state(&self,p:&Proposal,b:&mut Budget<'_>)->Result<Value>{
        let rollback=self.verify_rollback_paths(p,b)?;
        let mut checks=serde_json::Map::new();let mut evidence=Vec::new();
        let mut retained=rollback.as_ref().map(|value|crate::native_program::value_bytes(value,b.limits.memory_bytes/4,0))
            .transpose()?.unwrap_or(0);
        for witness in &p.witnesses{
            b.check()?;let statement=self.signed_chunk(witness,b)?;
            retained=retained.checked_add(crate::native_program::value_bytes(&statement,b.limits.memory_bytes,0)?).filter(|n|*n<=b.limits.memory_bytes/4).ok_or("E_RESOURCE_EXHAUSTED: retained transaction witnesses")?;
            if statement["transaction"]!=p.id||statement["heads"]!=serde_json::to_value(&p.heads)?{return Err("E_STALE: transaction witness scope".into());}
            for(name,value)in statement["checks"].as_object().ok_or("E_TYPE: signed exact checks")?{
                if checks.insert(name.clone(),value.clone()).is_some(){return Err("E_CONFLICT: duplicate independent check assertion".into());}
            }
            evidence.push(statement);
        }
        let mut state=json!({"transaction":p.id,"heads":p.heads,"checks":checks,"evidence":evidence});
        if let Some(rollback)=rollback{state["nativeRollback"]=rollback;}
        Ok(state)
    }
    fn verify_decision(&self,receipt:&DecisionReceipt,b:&mut Budget<'_>)->Result<()>{
        b.charge(1,0)?;
        if !self.coordinators.contains(&receipt.coordinator){return Err("E_AUTHORITY: untrusted decision coordinator".into());}
        if receipt.participants.get(&self.participant)!=Some(&receipt.proposal_digest){return Err("E_INTEGRITY: participant prepare vote is not in the signed decision".into());}
        let mut body=serde_json::to_value(receipt)?;body.as_object_mut().ok_or("E_TYPE: decision")?.remove("signature");
        verify_statement(&self.trust,&receipt.coordinator,"transaction-decision",&body,&receipt.signature)?;Ok(())
    }
    fn verify_common_delivery(&self,common:&Value,receipt:&DecisionReceipt,b:&mut Budget<'_>)->Result<()>{
        b.charge(1,0)?;
        self.verify_decision(receipt,b)?;
        require_common_receipt(common,receipt,b)?;
        verify_statement(&self.trust,&receipt.coordinator,"coordinator-decision",&common["body"],&common["proof"])?;
        if common["body"].get("participantVoteAuthorities").is_some(){
            verify_prepare_attestations(common,self,None,b)?;
        }
        Ok(())
    }
    fn verify_acceptance(&self,p:&Proposal,common:&Value,r:&DecisionReceipt,scope:&str,acceptance:&Value,b:&mut Budget<'_>)->Result<()>{
        if acceptance.as_object().is_none_or(|fields|fields.len()!=2){
            return Err("E_INTEGRITY: exact decision acceptance envelope".into());
        }
        let issuer=operative::field(&acceptance["body"],"issuer")?;
        let epoch=acceptance["body"]["authorityEpoch"].as_u64().ok_or("E_AUTHORITY: participant acceptance epoch")?;
        let coordinator_epoch=acceptance["body"]["coordinatorAuthorityEpoch"].as_u64().ok_or("E_AUTHORITY: observed coordinator epoch")?;
        let exact=decision_acceptance_body(self,p,common,r,scope,issuer,epoch,coordinator_epoch,&acceptance["proof"],b)?;
        if acceptance["body"]!=exact{return Err("E_INTEGRITY: decision acceptance does not bind the exact retained outcome".into());}
        verify_delivery_signature(self,issuer,"participant-decision-acceptance/v1",&exact,&acceptance["proof"],b)?;
        // The acceptance vouches for earlier live admission, not for origin.
        // Independently verify the exact two retained coordinator signatures
        // using only keys still pinned to that namespace as historical roots.
        let coordinator=NamespaceId::from_str(&r.coordinator)?;
        let common_key=crate::native_session::decode_hex::<32>(operative::field(&common["proof"],"publicKey")?)?;
        let receipt_key=crate::native_session::decode_hex::<32>(operative::field(&r.signature,"publicKey")?)?;
        let known=self.trust.keys.get(&coordinator).ok_or("E_AUTHORITY: no retained coordinator origin keys")?;
        if !known.contains(&common_key)||!known.contains(&receipt_key){
            return Err("E_AUTHORITY: accepted decision origin keys are not retained under the coordinator namespace".into());
        }
        let historical=TrustedKeys{keys:BTreeMap::from([(coordinator,BTreeSet::from([common_key,receipt_key]))]),
            ..TrustedKeys::default()};
        verify_budgeted_statement(&historical,&r.coordinator,"coordinator-decision",&common["body"],&common["proof"],b)?;
        let mut receipt=serde_json::to_value(r)?;
        receipt.as_object_mut().ok_or("E_TYPE: accepted receipt")?.remove("signature");
        verify_budgeted_statement(&historical,&r.coordinator,"transaction-decision",&receipt,&r.signature,b)?;
        Ok(())
    }

}
fn require_common_receipt(common:&Value,receipt:&DecisionReceipt,b:&mut Budget<'_>)->Result<()>{
    let coordinator=operative::field(common,"coordinator")?;
    let body=&common["body"];
    if coordinator!=receipt.coordinator||body["transaction"]!=receipt.transaction||
        body["decision"]!=serde_json::to_value(&receipt.decision)?{
        return Err("E_INTEGRITY: retained delivery differs from exact common decision".into());
    }
    let proposed=body["proposals"].as_object().ok_or("E_TYPE: common proposed votes")?;
    let votes=body["votes"].as_object().ok_or("E_TYPE: exact common votes")?;
    let rows=proposed.len().checked_add(votes.len()).ok_or("E_LIMIT: common receipt participant roster")?;
    b.charge(u64::try_from(rows)?.saturating_add(1),0)?;
    if proposed.is_empty()||proposed.values().any(|vote|!vote.is_string())||votes.len()!=receipt.participants.len()||
        votes.iter().any(|(id,vote)|proposed.get(id)!=Some(vote)||
            vote.as_str().is_none_or(|digest|receipt.participants.get(id).is_none_or(|pin|pin.as_str()!=digest)))||
        (receipt.decision==Decision::Commit&&proposed!=votes){
        return Err("E_INTEGRITY: retained delivery lacks its exact common prepare vote set".into());
    }
    Ok(())
}
const DECISION_DELIVERY_SCHEMA:&str="asterion.transaction-decision-delivery/v1";
struct AuthenticatedCommon<'a>{
    transaction:&'a str,coordinator:&'a str,decision:Decision,votes:&'a serde_json::Map<String,Value>,
}
fn verify_delivery_signature(authority:&PackageAdmission,issuer:&str,domain:&str,body:&Value,proof:&Value,b:&mut Budget<'_>)->Result<()>{
    verify_budgeted_statement(&authority.trust,issuer,domain,body,proof,b)
}
fn verify_budgeted_statement(trust:&TrustedKeys,issuer:&str,domain:&str,body:&Value,proof:&Value,b:&mut Budget<'_>)->Result<()>{
    let (native,encoded)=crate::native_program::canonical_extent(body,b.limits.memory_bytes,0)?;
    let proof_extent=crate::native_program::value_bytes(proof,b.limits.memory_bytes,0)?;
    if native.checked_mul(2).and_then(|n|n.checked_add(8192)).and_then(|n|n.checked_add(proof_extent))
        .is_none_or(|n|n>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: signed delivery projection".into());}
    b.charge(encoded.checked_mul(2).and_then(|n|n.checked_add(proof_extent)).and_then(|n|n.checked_add(6_400_000))
        .ok_or("E_LIMIT: delivery verification work")?,0)?;
    verify_statement(trust,issuer,domain,body,proof)?;
    Ok(())
}
fn authenticated_common<'a>(common:&'a Value,authority:&PackageAdmission,b:&mut Budget<'_>)->Result<AuthenticatedCommon<'a>>{
    let coordinator=operative::field(common,"coordinator")?;
    if !authority.coordinators.contains(coordinator){return Err("E_AUTHORITY: delivery coordinator is not granted".into());}
    let body=&common["body"];let transaction=operative::field(body,"transaction")?;
    operative::transactions::identifier(transaction)?;
    let decision=match body["decision"].as_str(){
        Some("commit")=>Decision::Commit,Some("abort")=>Decision::Abort,_=>return Err("E_TYPE: coordinator delivery decision".into()),
    };
    let proposals=body["proposals"].as_object().filter(|entries|!entries.is_empty()&&entries.len()<=1024)
        .ok_or("E_LIMIT: bounded coordinator participant set")?;
    let votes=body["votes"].as_object().ok_or("E_TYPE: exact common delivery votes")?;
    if votes.iter().any(|(id,vote)|proposals.get(id)!=Some(vote))||(decision==Decision::Commit&&proposals!=votes){
        return Err("E_INTEGRITY: common delivery lacks exact participant prepare votes".into());
    }
    for(participant,digest)in proposals{
        b.charge(1,0)?;
        operative::transactions::identifier(participant)?;
        Digest::from_str(digest.as_str().ok_or("E_TYPE: prepared proposal digest")?)?;
    }
    verify_delivery_signature(authority,coordinator,"coordinator-decision",body,&common["proof"],b)?;
    Ok(AuthenticatedCommon{transaction,coordinator,decision,votes})
}
fn authenticated_delivery(participant:&str,raw:&Value,common:&AuthenticatedCommon<'_>,
    authority:&PackageAdmission,b:&mut Budget<'_>)->Result<DecisionReceipt>{
    operative::transactions::identifier(participant)?;
    let vote=common.votes.get(participant).and_then(Value::as_str).ok_or("E_SCOPE: recipient has no admitted prepare vote")?;
    let extent=crate::native_program::value_bytes(raw,b.limits.memory_bytes,0)?;
    let memory=coherent_free(b.limits.memory_bytes,&[extent,extent])?;
    b.with_memory_cap(memory,|b|{
        let receipt:DecisionReceipt=serde_json::from_value(raw.clone())?;
        if receipt.transaction!=common.transaction||receipt.coordinator!=common.coordinator||
            receipt.decision!=common.decision||receipt.proposal_digest!=vote||
            receipt.participants.len()!=common.votes.len()||
            receipt.participants.iter().any(|(participant,digest)|common.votes.get(participant).and_then(Value::as_str)!=Some(digest.as_str())){
            return Err("E_INTEGRITY: delivery disagrees with exact common decision, recipient or vote set".into());
        }
        let mut body=raw.clone();let proof=body.as_object_mut().ok_or("E_TYPE: participant receipt")?
            .remove("signature").ok_or("E_TYPE: participant receipt signature")?;
        verify_delivery_signature(authority,common.coordinator,"transaction-decision",&body,&proof,b)?;
        Ok(receipt)
    })
}
const PREPARE_VOTE_SCHEMA:&str="asterion.transaction-prepare-vote/v1";
const DECISION_ACCEPTANCE_SCHEMA:&str="asterion.participant-decision-acceptance/v1";

fn decision_acceptance_body(authority:&PackageAdmission,p:&Proposal,common:&Value,r:&DecisionReceipt,scope:&str,
    issuer:&str,epoch:u64,coordinator_epoch:u64,proof:&Value,b:&mut Budget<'_>)->Result<Value>{
    b.check()?;
    let owner=NamespaceId::from_str(issuer)?;
    if epoch!=authority.trust.minimum_epoch.get(&owner).copied().unwrap_or(0)||
        issuer==r.coordinator||!p.heads.contains_key(issuer)||p.coordinator.as_deref()!=Some(r.coordinator.as_str())||
        !authority.coordinators.contains(&r.coordinator)||
        common["body"]["participantVoteAuthorities"][&authority.participant]!=issuer{
        return Err("E_AUTHORITY: decision acceptance needs the currently trusted independent participant vote owner".into());
    }
    require_common_receipt(common,r,b)?;
    let vote=&common["prepareVotes"][&authority.participant];
    if vote["body"]["schema"]!=PREPARE_VOTE_SCHEMA||vote["body"]["issuer"]!=issuer||
        vote["body"]["participant"]!=authority.participant||vote["body"]["transaction"]!=r.transaction||
        vote["body"]["coordinator"]!=r.coordinator||vote["body"]["proposalDigest"]!=r.proposal_digest{
        return Err("E_INTEGRITY: acceptance does not name this participant's exact signed prepare vote".into());
    }
    let raw_key=operative::field(proof,"publicKey")?;
    let key=crate::native_session::decode_hex::<32>(raw_key)?;
    if key==crate::native_session::decode_hex::<32>(operative::field(&common["proof"],"publicKey")?)?||
        key==crate::native_session::decode_hex::<32>(operative::field(&r.signature,"publicKey")?)?||
        key!=crate::native_session::decode_hex::<32>(operative::field(&vote["proof"],"publicKey")?)?{
        return Err("E_AUTHORITY: decision acceptance signer is not the independent prepare-vote key".into());
    }
    if r.participants.get(&authority.participant)!=Some(&r.proposal_digest)||
        common["body"]["transaction"]!=r.transaction||common["coordinator"]!=r.coordinator{
        return Err("E_INTEGRITY: accepted common decision is outside this exact prepared participant".into());
    }
    verify_delivery_signature(authority,issuer,"transaction-prepare-vote",&vote["body"],&vote["proof"],b)?;
    let common_digest=coherent_value_digest("accepted-common-decision/v1",common,b)?;
    let receipt_value=serde_json::to_value(r)?;
    let receipt_digest=coherent_value_digest("accepted-participant-receipt/v1",&receipt_value,b)?;
    Ok(json!({"schema":DECISION_ACCEPTANCE_SCHEMA,"transaction":r.transaction,
        "participant":authority.participant,"issuer":issuer,"authorityEpoch":epoch,"journalScope":scope,
        "coordinator":r.coordinator,"coordinatorAuthorityEpoch":coordinator_epoch,"decision":r.decision,
        "proposalDigest":r.proposal_digest,"commonDigest":common_digest,"receiptDigest":receipt_digest}))
}

fn attest_decision_acceptance(q:&Value,journal:&Journal,authority:&PackageAdmission,b:&mut Budget<'_>)->Result<Value>{
    use ed25519_dalek::Signer;
    use std::io::Read;
    let transaction=operative::field(q,"transaction")?;
    let issuer=operative::field(q,"namespace")?;
    let owner=NamespaceId::from_str(issuer)?;
    let key_path=operative::field(q,"signingKeyFile")?;
    // This is a separate host signing operation, not an implicit consequence
    // of receiving a delivery. The key stays local and is opened only after
    // exact admission has succeeded under the participant journal lock.
    journal.accept_delivery_bounded(transaction,authority,b,|p,common,r,scope,b|{
        if common["body"]["participantVoteAuthorities"][&authority.participant]!=issuer{
            return Err("E_AUTHORITY: requested signer is not the participant's prepared vote owner".into());
        }
        let mut file=std::fs::File::open(key_path)?;
        let metadata=file.metadata()?;
        if !metadata.is_file()||metadata.len()!=32{return Err("E_AUTHORITY: participant acceptance signing key extent".into());}
        b.charge(1,32)?;
        let mut secret=[0u8;32];
        let read=file.read_exact(&mut secret);
        if let Err(error)=read{secret.fill(0);return Err(error.into());}
        let signer=ed25519_dalek::SigningKey::from_bytes(&secret);secret.fill(0);
        let public=signer.verifying_key().to_bytes();
        if authority.trust.revoked.contains(&public)||!authority.trust.keys.get(&owner).is_some_and(|keys|keys.contains(&public)){
            return Err("E_AUTHORITY: participant acceptance signer is not currently trusted".into());
        }
        let hex=|bytes:&[u8]|bytes.iter().map(|b|format!("{b:02x}")).collect::<String>();
        let mut proof=json!({"publicKey":hex(&public)});
        let epoch=authority.trust.minimum_epoch.get(&owner).copied().unwrap_or(0);
        let coordinator_epoch=authority.trust.minimum_epoch.get(&NamespaceId::from_str(&r.coordinator)?).copied().unwrap_or(0);
        let body=decision_acceptance_body(authority,p,common,r,scope,issuer,epoch,coordinator_epoch,&proof,b)?;
        let fingerprint=coherent_value_digest("participant-decision-acceptance/v1",&body,b)?;
        b.charge(6_400_000,0)?;
        proof["signature"]=json!(hex(&signer.sign(fingerprint.as_bytes()).to_bytes()));
        Ok(json!({"body":body,"proof":proof}))
    })
}

/// Outbox ingress requires the host's granted participant-authority bindings.
/// Replay verifies the same set from the exact signed common body retained
/// after ingress, and rechecks every attestation against current trust.
fn verify_prepare_attestations(common:&Value,authority:&PackageAdmission,granted:Option<&Value>,b:&mut Budget<'_>)->Result<()>{
    let body=&common["body"];let coordinator=operative::field(common,"coordinator")?;
    let transaction=operative::field(body,"transaction")?;
    let participants=body["participantVoteAuthorities"].as_object().ok_or("E_AUTHORITY: signed participant vote authorities")?;
    let attestations=common["prepareVotes"].as_object().ok_or("E_EVIDENCE: durable prepare vote attestations")?;
    let votes=body["votes"].as_object().ok_or("E_TYPE: exact common delivery votes")?;
    if let Some(granted)=granted{
        if granted!=&body["participantVoteAuthorities"]{
            return Err("E_AUTHORITY: signed common participant vote authorities differ from host grants".into());
        }
    }
    if participants.len()!=votes.len()||attestations.len()!=votes.len(){
        return Err("E_EVIDENCE: every voted participant needs its own attested prepare and authority".into());
    }
    for(participant,digest)in votes{
        b.charge(1,0)?;
        let issuer=participants.get(participant).and_then(Value::as_str).ok_or("E_AUTHORITY: granted participant vote issuer")?;
        let attestation=attestations.get(participant).ok_or("E_EVIDENCE: independent participant prepare vote")?;
        let vote=&attestation["body"];
        if vote["schema"]!=PREPARE_VOTE_SCHEMA||vote["transaction"]!=transaction||vote["coordinator"]!=coordinator||
            vote["participant"]!=participant.as_str()||vote["issuer"]!=issuer||&vote["proposalDigest"]!=digest{
            return Err("E_INTEGRITY: prepare attestation is not for the exact participant/transaction/prepare vote".into());
        }
        verify_delivery_signature(authority,issuer,"transaction-prepare-vote",vote,&attestation["proof"],b)?;
    }
    Ok(())
}

fn prepare_attestation(q:&Value,journal:&Journal,authority:&PackageAdmission,b:&mut Budget<'_>)->Result<Value>{
    use ed25519_dalek::Signer;
    use std::io::Read;
    let transaction=operative::field(q,"transaction")?;
    let issuer=operative::field(q,"namespace")?;let namespace=NamespaceId::from_str(issuer)?;
    operative::transactions::identifier(&authority.participant)?;
    let raw=journal.prepared_bounded(transaction,b)?.ok_or("E_PENDING: no exact durable participant prepare to attest")?;
    let raw_extent=crate::native_program::value_bytes(&raw,b.limits.memory_bytes,0)?;
    let memory=coherent_free(b.limits.memory_bytes,&[raw_extent,raw_extent])?;
    let (coordinator,proposal_digest)=b.with_memory_cap(memory,|b|{
        let p:Proposal=serde_json::from_value(raw.clone())?;
        if !p.heads.contains_key(issuer){
            return Err("E_SCOPE: prepare vote signer does not own this participant's prepared write".into());
        }
        let coordinator=p.coordinator.clone().ok_or("E_AUTHORITY: prepare lacks its authorized coordinator")?;
        authority.authorize(&p,b)?;
        Ok((coordinator,coherent_value_digest("prepared-proposal",&raw,b)?))
    })?;
    drop(raw);
    let mut file=std::fs::File::open(operative::field(q,"signingKeyFile")?)?;
    let metadata=file.metadata()?;
    if !metadata.is_file()||metadata.len()!=32{return Err("E_AUTHORITY: prepare vote signing key extent".into());}
    b.charge(1,32)?;
    let mut secret=[0u8;32];
    let read=file.read_exact(&mut secret);
    if let Err(error)=read{secret.fill(0);return Err(error.into());}
    let key=ed25519_dalek::SigningKey::from_bytes(&secret);secret.fill(0);
    let public=key.verifying_key().to_bytes();
    if authority.trust.revoked.contains(&public)||!authority.trust.keys.get(&namespace).is_some_and(|keys|keys.contains(&public)){
        return Err("E_AUTHORITY: prepare vote signer is not an allowed current owner".into());
    }
    let body=json!({"schema":PREPARE_VOTE_SCHEMA,"transaction":transaction,"participant":authority.participant,
        "coordinator":coordinator,"issuer":issuer,"proposalDigest":proposal_digest});
    let digest=coherent_value_digest("transaction-prepare-vote",&body,b)?;
    b.charge(6_400_000,0)?;
    let hex=|bytes:&[u8]|bytes.iter().map(|b|format!("{b:02x}")).collect::<String>();
    let vote=json!({"body":body,"proof":{"publicKey":hex(&public),
        "signature":hex(&key.sign(digest.as_bytes()).to_bytes())}});
    b.output(&vote)?;
    journal.retain_attested_prepare_vote(transaction,&authority.participant,&vote,b)?;
    Ok(vote)
}
fn admission(q:&Value)->Result<PackageAdmission>{
    let files=q["files"].as_object().ok_or("E_TYPE: host participant files")?.iter()
        .map(|(namespace,path)|Ok((namespace.clone(),PathBuf::from(path.as_str().ok_or("E_TYPE: participant path")?)))).collect::<Result<_>>()?;
    let read_set=|name:&str|->Result<BTreeSet<String>>{
        if q[name].is_null(){return Ok(BTreeSet::new());}
        q[name].as_array().ok_or("E_TYPE: granted authorities")?.iter().map(|v|v.as_str().map(str::to_owned).ok_or_else(||"E_TYPE: authority namespace".into())).collect()
    };
    Ok(PackageAdmission{files,trust:native_construct::trust(q)?,coordinators:read_set("coordinators")?,independent_evaluators:read_set("independentEvaluators")?,participant:operative::field(q,"participant")?.into()})
}
/// A joint current read must resolve the actual common decision and all named
/// stores. Local CURRENT files alone cannot turn partial decision delivery
/// into a coherent cross-store view. This operation never rolls a store forward
/// and never chooses an unconfigured transport or a supposedly latest time.
fn coherent_free(memory:u64,held:&[u64])->Result<u64>{
    let held=held.iter().try_fold(0u64,|sum,bytes|sum.checked_add(*bytes).ok_or("E_LIMIT: coherent reader retained state"))?;
    memory.checked_sub(held).filter(|bytes|*bytes>=65536).ok_or_else(||"E_RESOURCE_EXHAUSTED: simultaneous coherent reader workspace".into())
}
fn coherent_map_memory(values:&BTreeMap<String,String>)->Result<u64>{
    values.iter().try_fold(4096u64,|sum,(key,value)|sum.checked_add(key.capacity()as u64+value.capacity()as u64+256).ok_or_else(||"E_LIMIT: coherent head vector".into()))
}
fn coherent_value_digest(domain:&str,value:&Value,b:&mut Budget<'_>)->Result<String>{
    let (size,encoded)=crate::native_program::canonical_extent(value,b.limits.memory_bytes,0)?;
    if size.checked_mul(2).and_then(|n|n.checked_add(8192)).is_none_or(|n|n>b.limits.memory_bytes){
        return Err("E_RESOURCE_EXHAUSTED: coherent canonical hash workspace".into());
    }
    b.charge(encoded.checked_mul(2).ok_or("E_LIMIT: coherent canonical hash work")?,0)?;
    operative::digest(domain,value)
}

fn coherent_state(q:&Value,root:&PackageAdmission,historical_pin:Option<&str>,b:&mut Budget<'_>)->Result<Value>{
    use crate::operative::{contracts,transactions::Decision};
    fn available<T>(value:Result<T>,historical:bool)->Result<T>{value.map_err(|error|{
        if error.to_string().starts_with("E_UNAVAILABLE:")||error.downcast_ref::<std::io::Error>().is_some_and(|e|matches!(e.kind(),std::io::ErrorKind::NotFound|std::io::ErrorKind::TimedOut|std::io::ErrorKind::WouldBlock)){
            if historical{format!("E_UNAVAILABLE: historical replay needs retained bytes: {error}").into()}
            else{format!("E_PENDING: required coherent-current source is unavailable: {error}").into()}
        }else{error}
    })}
    let transaction=operative::field(q,"transaction")?;
    let historical=historical_pin.is_some();
    if let Some(pin)=historical_pin{Digest::from_str(pin)?;}
    let coordinator_journal=available(Journal::open_readonly(operative::field(q,"coordinatorJournal")?),historical)?;
    let available_memory=b.limits.memory_bytes;
    let common=coordinator_journal.coordinator_record_bounded(transaction,b)?
        .ok_or("E_PENDING: no durable common decision is available for this current read")?;
    let raw_common_bytes=crate::native_program::value_bytes(&common,available_memory,0)?;
    let common_free=coherent_free(available_memory,&[raw_common_bytes,raw_common_bytes])?;
    let coordinator=operative::field(&common,"coordinator")?.to_owned();
    if !root.coordinators.contains(&coordinator){return Err("E_AUTHORITY: common-decision coordinator is not granted".into());}
    let (proposals,common_digest)=b.with_memory_cap(common_free,|b|{
        let statement=&common["body"];let proof=&common["proof"];
        let (size,encoded)=crate::native_program::canonical_extent(statement,common_free,0)?;
        if size.checked_mul(2).and_then(|n|n.checked_add(8192)).is_none_or(|n|n>common_free){
            return Err("E_RESOURCE_EXHAUSTED: coherent signed decision canonical projection".into());
        }
        let proof_size=crate::native_program::value_bytes(proof,common_free,0)?;
        b.charge(encoded.checked_mul(2).and_then(|n|n.checked_add(proof_size)).and_then(|n|n.checked_add(6_400_000))
            .ok_or("E_LIMIT: coherent decision verification")?,0)?;
        verify_statement(&root.trust,&coordinator,"coordinator-decision",statement,proof)?;
        if statement.get("participantVoteAuthorities").is_some(){verify_prepare_attestations(&common,root,None,b)?;}
        if statement["transaction"]!=transaction{return Err("E_INTEGRITY: common decision transaction".into());}
        match statement["decision"].as_str(){Some("commit")=>{},Some("abort")=>return Err("E_ABORTED: common transaction has no current candidate publication".into()),_=>return Err("E_INTEGRITY: common decision kind".into())}
        let declared=statement["proposals"].as_object().filter(|entries|!entries.is_empty()).ok_or("E_INTEGRITY: common COMMIT lacks participants")?;
        if statement["votes"]!=statement["proposals"]{
            return Err("E_INTEGRITY: common COMMIT lacks every exact prepare vote".into());
        }
        let proposals:BTreeMap<String,String>=declared.iter().map(|(key,value)|value.as_str().map(|digest|(key.clone(),digest.to_owned()))
            .ok_or_else(||"E_TYPE: coherent prepare vote digest".into())).collect::<Result<_>>()?;
        Ok((proposals,coherent_value_digest("coherent-common-decision",&common,b)?))
    })?;
    if historical_pin.is_some_and(|pin|pin!=common_digest.as_str()){
        return Err("E_STALE: historical common decision differs from the exact authorized pin".into());
    }
    drop(common);
    let common_memory=coherent_map_memory(&proposals)?.checked_add(coordinator.capacity()as u64+8192).ok_or("E_LIMIT: retained common decision")?;
    let supplied=q["participants"].as_object().ok_or("E_TYPE: explicit current-reader participant bindings")?;
    if supplied.len()!=proposals.len()||supplied.keys().any(|id|!proposals.contains_key(id)){return Err("E_SCOPE: current-reader participants differ from the signed common decision".into());}
    let mut participants=serde_json::Map::new();let mut heads=BTreeMap::<String,String>::new();let mut observations=Vec::new();let mut retained=0u64;
    for(id,expected)in &proposals{
        let live_heads=coherent_map_memory(&heads)?;
        let next_memory=coherent_free(available_memory,&[common_memory,retained,live_heads])?;
        b.with_memory_cap(next_memory,|b|{
        b.charge(1,0)?;let configuration=supplied.get(id).ok_or("E_PENDING: required current-reader participant is unavailable")?;
        let journal_path=configuration["journal"].as_str().ok_or("E_PENDING: required participant journal is not bound")?;
        let journal=Journal::open_readonly(journal_path).map_err(|error|format!("E_PENDING: required participant {id} cannot be read: {error}"))?;
        let raw=journal.prepared_bounded(transaction,b)?.ok_or("E_PENDING: required participant has no durable exact prepare")?;
        if coherent_value_digest("prepared-proposal",&raw,b)?!=*expected{return Err("E_INTEGRITY: current-reader prepared proposal differs from common decision".into());}
        let proposal:Proposal=serde_json::from_value(raw)?;
        if proposal.id!=transaction||proposal.coordinator.as_deref()!=Some(coordinator.as_str()){return Err("E_AUTHORITY: common decision is not the prepared owner-authorized coordinator".into());}
        let files=configuration["files"].as_object().ok_or("E_PENDING: required participant source files are not bound")?.iter()
            .map(|(namespace,path)|Ok((namespace.clone(),PathBuf::from(path.as_str().ok_or("E_TYPE: participant source path")?)))).collect::<Result<BTreeMap<_,_>>>()?;
        let authority=PackageAdmission{files,trust:root.trust.clone(),coordinators:root.coordinators.clone(),independent_evaluators:root.independent_evaluators.clone(),participant:id.clone()};
        let receipt=journal.recorded_decision_bounded(transaction,b)?.ok_or("E_PENDING: common COMMIT has not reached every participant")?;
        authority.verify_decision(&receipt,b)?;
        if receipt.transaction!=transaction||receipt.proposal_digest!=*expected||receipt.coordinator!=coordinator||receipt.participants!=proposals||receipt.decision!=Decision::Commit{
            return Err("E_INTEGRITY: participant receipt disagrees with the common COMMIT".into());
        }
        available(authority.authorize(&proposal,b),historical)?;
        for(namespace,revision)in &proposal.heads{available(authority.verify_closure(namespace,revision,&proposal.retention_roots,b),historical)?;}
        let mut witnesses=available(authority.witness_state(&proposal,b),historical)?;
        contracts::require_all(&proposal.obligations,&witnesses,b)?;
        let rollback=witnesses.as_object_mut().and_then(|state|state.remove("nativeRollback"));
        drop(witnesses);
        let vector=if historical{
            journal.completion_vector_bounded(&receipt,&authority,b)?
                .ok_or("E_PENDING: exact historical completion vector is not retained for a participant")?
        }else{
            if !journal.finished_bounded(&receipt,b)?{return Err("E_PENDING: common COMMIT has not completed durable participant publication".into());}
            journal.current_bounded(b)?
        };
        let mut footprint=proposal.heads.clone();
        for guard in &proposal.reads{
            // Guard against the prepared parent and compare its untouched
            // read footprint with the selected vector, never a later pin.
            available(authority.validate_read(guard,&proposal.parent,b),historical)?;
            if !footprint.contains_key(&guard.namespace){
                footprint.insert(guard.namespace.clone(),guard.revision.clone());
            }
        }
        // Unrelated local transactions may advance the participant vector
        // without invalidating this common decision's actual read/write scope.
        // Never relabel such unrelated heads as part of the joint decision.
        for(namespace,revision)in &footprint{
            if vector.heads.get(namespace)!=Some(revision){
                let reason=if historical{"E_INTEGRITY: retained participant completion does not cover the historical common footprint"}
                    else{"E_PENDING: common COMMIT read/write footprint advanced; resolve a new decision or open a historical pin"};
                return Err(reason.into());
            }
            available(authority.reader(namespace,revision,b),historical)?;
            if heads.insert(namespace.clone(),revision.clone()).is_some_and(|previous|previous!=*revision){
                return Err("E_CONFLICT: participants declare different heads for one independent namespace".into());
            }
        }
        let mut view=json!({"vector":vector,"proposalDigest":expected,"decision":"commit","heads":proposal.heads,
            "footprint":footprint,"materialized":true});
        if let Some(rollback)=rollback{view["rollback"]=rollback;}
        let view_bytes=crate::native_program::value_bytes(&view,b.limits.memory_bytes,0)?;
        let comparison_bytes=if historical{0}else{coherent_map_memory(&vector.heads)?};
        let added=view_bytes.checked_add(comparison_bytes).and_then(|n|n.checked_add(journal_path.len()as u64+id.len()as u64+1024))
            .ok_or("E_LIMIT: simultaneous response and comparison vectors")?;
        coherent_free(next_memory,&[added])?;
        retained=retained.checked_add(added).ok_or("E_LIMIT: coherent reader retained vectors")?;
        participants.insert(id.clone(),view);
        if !historical{observations.push((journal,vector));}
        Ok(())})?;
    }
    // For current reads, two unchanged monotone local-vector collections
    // establish one coherent interval. Historical reads have no live-vector
    // observations: each entry came from the exact signed completion.
    let verification_memory=coherent_free(available_memory,&[common_memory,retained,coherent_map_memory(&heads)?])?;
    b.with_memory_cap(verification_memory,|b|{
        for(journal,expected)in observations{
            b.charge(1,0)?;
            if journal.current_bounded(b)?!=expected{return Err("E_CONFLICT: participant advanced during coherent current resolution".into());}
        }
        let reread=coordinator_journal.coordinator_decision_bounded(transaction,b)?;
        let reread_bytes=crate::native_program::value_bytes(&reread,verification_memory,0)?;
        let digest_memory=coherent_free(verification_memory,&[reread_bytes])?;
        if b.with_memory_cap(digest_memory,|b|coherent_value_digest("coherent-common-decision",&reread,b))?!=common_digest{
            return Err("E_CONFLICT: common decision changed during coherent read".into());
        }
        Ok(())
    })?;
    let mut response=serde_json::Map::new();response.insert("status".into(),json!(if historical{"coherent_historical"}else{"coherent_current"}));
    response.insert("transaction".into(),json!(transaction));
    response.insert("coordinator".into(),json!(coordinator));response.insert("commonDecisionDigest".into(),Value::String(common_digest));
    response.insert("participants".into(),Value::Object(participants));response.insert("heads".into(),serde_json::to_value(&heads)?);
    response.insert("coherentScope".into(),Value::Array(heads.keys().map(|namespace|Value::String(namespace.clone())).collect()));response.insert("historical".into(),json!(historical));
    response.insert("claimsCurrent".into(),json!(!historical));
    let response=Value::Object(response);b.output(&response)?;Ok(response)
}
/// Opening a joint native session uses the existing host trust and one
/// aggregate opening grant. A nested coherence record cannot replace the
/// caller, trust roots, edit grants, limits, or selected participant journal.
pub(crate) fn coherent_session_state(configuration:&Value,trust:&TrustedKeys,participant:&str,journal:&Path,b:&mut Budget<'_>)->Result<Value>{
    let objects=configuration.as_object().ok_or("E_TYPE: cross-store coherence configuration")?;
    if objects.keys().any(|key|!matches!(key.as_str(),"transaction"|"coordinatorJournal"|"participants"|"coordinators"|"independentEvaluators")){
        return Err("E_SCOPE: coherence configuration contains unrelated host authority fields".into());
    }
    let bindings=configuration["participants"].as_object().ok_or("E_TYPE: joint participant bindings")?;
    let local=bindings.get(participant).ok_or("E_SCOPE: opening participant is not in the common decision")?;
    let bound=Path::new(operative::field(local,"journal")?);
    if std::fs::canonicalize(bound)?!=std::fs::canonicalize(journal)?{
        return Err("E_SCOPE: coherence participant journal differs from opening publication journal".into());
    }
    let authorities=|name:&str|->Result<BTreeSet<String>>{
        if configuration[name].is_null(){return Ok(BTreeSet::new());}
        configuration[name].as_array().ok_or("E_TYPE: granted coherence authorities")?.iter()
            .map(|v|v.as_str().map(str::to_owned).ok_or_else(||"E_TYPE: authority namespace".into())).collect()
    };
    let root=PackageAdmission{files:BTreeMap::new(),trust:trust.clone(),coordinators:authorities("coordinators")?,
        independent_evaluators:authorities("independentEvaluators")?,participant:participant.into()};
    coherent_state(configuration,&root,None,b)
}
fn request_limits(q:&Value)->Result<Limits>{
    // Exact transaction admission reopens signed manifests under the same
    // metered operation budget. Use the existing signed-operation default
    // only when the caller did not provide an explicit, authoritative grant.
    Ok(q.get("budget").map(<Limits as serde::Deserialize>::deserialize).transpose()?
        .unwrap_or_else(Limits::signed_construction))
}
pub fn request(q:&Value,cancel:&AtomicBool)->Result<Value>{
    let mut limits=request_limits(q)?;let _admission=crate::host::admit_typed_operation(q,&mut limits)?;
    request_admitted(q,cancel,limits)
}
pub(crate) fn request_attached(q:&Value,cancel:&AtomicBool)->Result<Value>{
    request_admitted(q,cancel,request_limits(q)?)
}
fn request_admitted(q:&Value,cancel:&AtomicBool,limits:Limits)->Result<Value>{
    let operation=operative::field(q,"operation")?;
    let readonly=matches!(operation,"state"|"inspect"|"proposalDigest"|"prepared"|"coordinatorDecision"|"coherentState"|"coherentHistorical"|"completion"|"coordinatorDelivery");
    if !readonly&&q["transactionGrant"]!=true{return Err("E_PERMISSION: host transaction capability".into());}
    let mut budget=Budget::new(limits,cancel);
    let extent=crate::native_program::value_bytes(q,budget.limits.memory_bytes/4,0)?;
    budget.limits.memory_bytes=budget.limits.memory_bytes.checked_sub(extent.checked_mul(4).ok_or("E_LIMIT: transaction host admission extent")?)
        .filter(|n|*n>=65536).ok_or("E_RESOURCE_EXHAUSTED: transaction request, trust and journal workspace")?;
    budget.charge(extent.div_ceil(16)+1,0)?;
    let journal=if readonly{Journal::open_readonly(operative::field(q,"journal")?)?}else{Journal::open(operative::field(q,"journal")?)?};let authority=admission(q)?;
    match operation{
        "coherentState"=>coherent_state(q,&authority,None,&mut budget),
        "coherentHistorical"=>{
            let pin=operative::field(q,"commonDecisionDigest")?;
            coherent_state(q,&authority,Some(pin),&mut budget)
        }
        "state"|"inspect"=>Ok(serde_json::to_value(journal.current_bounded(&mut budget)?)?),
        "proposalDigest"=>{
            let proposal:Proposal=serde_json::from_value(q["proposal"].clone())?;
            Ok(json!({"proposalDigest":operative::digest("prepared-proposal",&serde_json::to_value(&proposal)?)?}))
        }
        "prepared"=>{
            let prepared=journal.prepared_bounded(operative::field(q,"transaction")?,&mut budget)?;
            Ok(match prepared{Some(proposal)=>json!({"prepared":true,"proposalDigest":operative::digest("prepared-proposal",&proposal)?}),
                None=>json!({"prepared":false})})
        }
        "completion"=>{
            let transaction=operative::field(q,"transaction")?;
            let receipt=journal.recorded_decision_bounded(transaction,&mut budget)?
                .ok_or("E_PENDING: transaction has no retained participant decision")?;
            if receipt.transaction!=transaction{return Err("E_INTEGRITY: historical decision transaction".into());}
            let historical=journal.completion_vector_bounded(&receipt,&authority,&mut budget)?;
            let result=json!({"transaction":transaction,"decision":receipt.decision,
                "status":if historical.is_some(){"historical_completion"}else{"exact_completion_unavailable"},
                "historicalVector":historical,"claimsCurrent":false});
            budget.output(&result)?;Ok(result)
        }
        "coordinatorDecision"=>{
            let transaction=operative::field(q,"transaction")?;
            let Some(record)=journal.coordinator_record_bounded(transaction,&mut budget)? else{
                return Ok(json!({"found":false}));
            };
            let coordinator=operative::field(&record,"coordinator")?;
            if !authority.coordinators.contains(coordinator){return Err("E_AUTHORITY: coordinator record authority".into());}
            verify_statement(&authority.trust,coordinator,"coordinator-decision",&record["body"],&record["proof"])?;
            Ok(json!({"found":true,"record":record}))
        }
        "recordCoordinator"=>{
            let record=&q["record"];let coordinator=operative::field(record,"coordinator")?;
            if !authority.coordinators.contains(coordinator){return Err("E_AUTHORITY: coordinator record authority".into());}
            verify_statement(&authority.trust,coordinator,"coordinator-decision",&record["body"],&record["proof"])?;
            let transaction=operative::field(&record["body"],"transaction")?;
            let decision=&record["body"]["decision"];
            let proposals=record["body"]["proposals"].as_object().ok_or("E_TYPE: coordinator participants")?;
            let votes=record["body"]["votes"].as_object().ok_or("E_TYPE: durable prepare votes")?;
            if decision!="commit"&&decision!="abort"{return Err("E_TYPE: coordinator decision".into());}
            if proposals.is_empty()||votes.iter().any(|(id,vote)|proposals.get(id)!=Some(vote))||
                decision=="commit"&&(proposals.len()!=votes.len()){
                return Err("E_INTEGRITY: COMMIT requires every exact participant prepare vote".into());
            }
            journal.record_coordinator_bounded(transaction,record,&mut budget)?;
            Ok(json!({"transaction":transaction,"decision":decision,"durable":true}))
        }
        "recordCoordinatorOutbox"=>{
            let record=&q["record"];let common=authenticated_common(record,&authority,&mut budget)?;
            verify_prepare_attestations(record,&authority,Some(&q["participantVoteAuthorities"]),&mut budget)?;
            let receipts=q["receipts"].as_object().ok_or("E_TYPE: coordinator delivery receipts")?;
            if receipts.len()!=common.votes.len()||receipts.keys().any(|recipient|!common.votes.contains_key(recipient)){
                return Err("E_INTEGRITY: coordinator outbox requires every voted participant's exact signed receipt".into());
            }
            for(recipient,receipt)in receipts{
                authenticated_delivery(recipient,receipt,&common,&authority,&mut budget)?;
            }
            let result=json!({"transaction":common.transaction,"decision":common.decision,"deliveries":receipts.len(),
                "status":"coordinator_outbox_staged","claimsCommonCurrent":false});
            budget.output(&result)?;
            journal.record_coordinator_outbox(common.transaction,record,receipts,&mut budget)?;
            Ok(result)
        }
        "coordinatorDelivery"=>{
            let transaction=operative::field(q,"transaction")?;let participant=&authority.participant;
            let Some((record,receipt))=journal.coordinator_delivery_bounded(transaction,participant,&mut budget)? else{
                return Ok(json!({"found":false,"claimsCommonCurrent":false}));
            };
            let held=crate::native_program::value_bytes(&record,budget.limits.memory_bytes,0)?;
            let receipt_held=crate::native_program::value_bytes(&receipt,budget.limits.memory_bytes,0)?;
            let memory=coherent_free(budget.limits.memory_bytes,&[held,receipt_held])?;
            budget.with_memory_cap(memory,|b|{
                let common=authenticated_common(&record,&authority,b)?;
                if common.transaction!=transaction{return Err("E_INTEGRITY: outbox transaction differs from durable lookup".into());}
                verify_prepare_attestations(&record,&authority,None,b)?;
                authenticated_delivery(participant,&receipt,&common,&authority,b)?;
                Ok(())
            })?;
            let result=json!({"found":true,"claimsCommonCurrent":false,"delivery":{
                "schema":DECISION_DELIVERY_SCHEMA,"participant":participant,"record":record,"receipt":receipt}});
            budget.output(&result)?;Ok(result)
        }
        "attestPrepareVote"=>prepare_attestation(q,&journal,&authority,&mut budget),
        "attestDecisionAcceptance"=>attest_decision_acceptance(q,&journal,&authority,&mut budget),
        "stageDecisionDelivery"=>{
            let delivery=&q["delivery"];
            if delivery["schema"]!=DECISION_DELIVERY_SCHEMA||delivery["participant"]!=authority.participant{
                return Err("E_SCOPE: decision delivery does not address this authorized participant".into());
            }
            let record=&delivery["record"];let common=authenticated_common(record,&authority,&mut budget)?;
            if q["participantVoteAuthorities"]!=record["body"]["participantVoteAuthorities"]{
                return Err("E_AUTHORITY: decision packet participant authorities differ from receiver grants".into());
            }
            // record_coordinator_delivery checks every signed prepare again
            // against the receiver's current trust before making intent durable.
            if !record["body"]["participantVoteAuthorities"].is_object(){
                return Err("E_AUTHORITY: a remote packet requires signed participant vote authorities".into());
            }
            let receipt=authenticated_delivery(&authority.participant,&delivery["receipt"],&common,&authority,&mut budget)?;
            let result=json!({"transaction":common.transaction,"decision":common.decision,
                "status":"participant_delivery_staged","claimsCommonCurrent":false});
            // Only stage. The existing bounded recover operation checks the
            // same signed common+receipt against live local authority before
            // promotion; a remote host cannot implicitly advance another head.
            budget.output(&result)?;
            journal.record_coordinator_delivery(common.transaction,record,&receipt,&authority,&mut budget)?;
            Ok(result)
        }
        "initialize"=>{
            let heads:BTreeMap<String,String>=serde_json::from_value(q["heads"].clone())?;
            journal.initialize_bounded(heads,|vector,b|{for(namespace,revision)in &vector.heads{authority.reader(namespace,revision,b)?;}Ok(())},&mut budget)?;
            Ok(serde_json::to_value(journal.current_bounded(&mut budget)?)?)
        }
        "prepare"=>{
            let proposal:Proposal=serde_json::from_value(q["proposal"].clone())?;
            let receipt=journal.prepare(&proposal,&authority,&mut budget)?;
            Ok(json!({"status":"prepared","transaction":proposal.id,"proposalDigest":receipt,"published":false,"budget":budget.receipt()}))
        }
        "decide"=>{
            let receipt:DecisionReceipt=serde_json::from_value(q["receipt"].clone())?;
            Ok(json!({"status":"decided","vector":journal.decide_bounded(&receipt,&authority,&mut budget)?}))
        }
        "recover"=>{
            let checked_revocation=if q.get("expectedRevokedCoordinatorKey").is_some(){
                let id=operative::field(q,"acceptedTransaction")?;
                let expected=operative::field(q,"expectedRevokedCoordinatorKey")?;
                let key=crate::native_session::decode_hex::<32>(expected)?;
                // Check the actual native recovery trust, not an external
                // fixture configuration. No unscoped recovery or live-origin
                // fallback can establish this anchored-revocation witness.
                if !authority.trust.revoked.contains(&key){
                    return Err("E_AUTHORITY: selected recovery coordinator key is not revoked".into());
                }
                let common=journal.coordinator_decision_bounded(id,&mut budget)?;
                let origin=operative::field(&common,"coordinator")?;
                let namespace=NamespaceId::from_str(origin)?;
                if common["proof"]["publicKey"]!=expected||common["body"]["transaction"]!=id
                    || !authority.coordinators.contains(origin)
                    || !authority.trust.keys.get(&namespace).is_some_and(|known|known.contains(&key)){
                    return Err("E_AUTHORITY: revoked recovery key does not identify the retained signed coordinator origin".into());
                }
                Some((id,expected))
            }else{None};
            let recovery=if q.get("acceptedTransaction").is_some(){
                journal.recover_accepted_bounded(operative::field(q,"acceptedTransaction")?,&authority,&mut budget)?
            }else{
                journal.recover_bounded(&authority,&mut budget)?
            };
            let actual_revocation=checked_revocation.filter(|(id,_)|recovery.len()==1
                && recovery[0]["transaction"]==*id && recovery[0]["decision"].is_string());
            let mut observed=json!({"recovery":recovery});
            if let Some((_,key))=actual_revocation{
                observed["acceptedCoordinatorRevocation"]=json!(key);
            }
            Ok(observed)
        }
        "signProposal"|"signDecision"|"signCoordinator"=>{
            use std::io::Read;use ed25519_dalek::Signer;
            let namespace=operative::field(q,"namespace")?;let namespace_id=NamespaceId::from_str(namespace)?;
            let mut secret=Vec::new();std::fs::File::open(operative::field(q,"signingKeyFile")?)?.take(33).read_to_end(&mut secret)?;
            if secret.len()!=32{return Err("E_AUTHORITY: signing key extent".into());}
            let key=ed25519_dalek::SigningKey::from_bytes(secret.as_slice().try_into()?);secret.fill(0);
            if !authority.trust.keys.get(&namespace_id).is_some_and(|keys|keys.contains(&key.verifying_key().to_bytes()))||authority.trust.revoked.contains(&key.verifying_key().to_bytes()){
                return Err("E_AUTHORITY: host transaction signing authority".into());
            }
            let(domain,mut body)=match operation{"signProposal"=>("transaction-proposal",q["proposal"].clone()),
                "signDecision"=>("transaction-decision",q["receipt"].clone()),_=>("coordinator-decision",q["body"].clone())};
            if operation!="signCoordinator"{body.as_object_mut().ok_or("E_TYPE: signed transaction body")?.remove(if operation=="signProposal"{"authority"}else{"signature"});}
            let digest=operative::digest(domain,&body)?;
            let hex=|bytes:&[u8]|bytes.iter().map(|b|format!("{b:02x}")).collect::<String>();
            Ok(json!({"namespace":namespace,"proof":{"publicKey":hex(&key.verifying_key().to_bytes()),"signature":hex(&key.sign(digest.as_bytes()).to_bytes())},"bodyDigest":digest}))
        }
        _=>Err("E_UNSUPPORTED: host transaction operation".into()),
    }
}

#[cfg(test)]
mod local_publication_confirmation_fixtures{
    use super::*;
    #[test]fn response_and_comparison_vectors_must_share_the_same_headroom(){
        assert_eq!(coherent_free(1<<20,&[128<<10,512<<10]).unwrap(),384<<10);
        assert!(coherent_free(1<<20,&[128<<10,512<<10,340<<10]).is_err());
    }
    #[test]fn a_retained_candidate_or_other_transaction_is_not_common_publication(){
        let parent=HeadVector{epoch:4,heads:BTreeMap::from([("owner".into(),"before".into())]),transaction:None};
        let id=local_publication_id("participant",&parent,"owner","candidate").unwrap();
        assert!(!confirms_local_publication(&parent,&parent,&id,"owner","candidate"));
        let mut current=HeadVector{epoch:5,heads:BTreeMap::from([("owner".into(),"candidate".into())]),transaction:Some("other".into())};
        assert!(!confirms_local_publication(&current,&parent,&id,"owner","candidate"));
        current.transaction=Some(id.clone());
        assert!(confirms_local_publication(&current,&parent,&id,"owner","candidate"));
        current.heads.insert("owner".into(),"other".into());
        assert!(!confirms_local_publication(&current,&parent,&id,"owner","candidate"));
    }
}
