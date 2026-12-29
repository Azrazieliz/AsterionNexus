//! Revisioned operational memory inside the file that performed the work.
//! Scheduler receipts establish what ran, never independent truth or competence.
//! The retained index, native statistics and permitted artifact bytes travel in
//! the ordinary signed neutral closure; the task database is not a dependency
//! of a remembered episode. Learning reads only preassigned unsealed episodes.
use super::*;
use std::cell::{Cell,RefCell};
use operative::evolution::{Evidence,Experience,Term};
use operative::tasks::{Journal,Policy,Checkpoint,Artifact};
use crate::canonical_series::{Store,read_map,map_ref,raw_json,raw_put};
use sha2::{Digest as HashDigest,Sha256};

const SCHEMA:&str="asterion.experience-journal/1";

pub(super) fn protect_generic_change(previous:Option<&Value>,next:&Value)->Result<()> {
    if next["type"]=="evolution:experience"||previous.is_some_and(|old|old["type"]=="evolution:experience"){
        if previous!=Some(next){return Err("E_PERMISSION: operational experience is appended from authenticated actual execution, never rewritten by a generic patch".into());}
    }
    for key in ["experienceJournal","experiencePolicy"]{
        let value=&next["payload"]["data"][key];
        if let Some(previous)=previous{
            if previous["payload"]["data"][key]!=*value{return Err("E_PERMISSION: indexed operational memory requires the dedicated owner operation".into());}
        }else if !value.is_null(){
            // A new file may establish its explicit future memory policy. A
            // remembered execution must originate from the actual host path.
            if key=="experiencePolicy"{policy(value)?;}else{return Err("E_PERMISSION: newly constructed memory cannot fabricate prior episodes".into());}
        }
    }Ok(())
}

#[derive(Default)]
struct Index{episodes:MerkleMap,sequence:MerkleMap,groups:MerkleMap,uses:MerkleMap,count:u64}
impl Index{
    fn load(store:&impl ChunkRead,value:&Value)->Result<Self>{
        if value.is_null(){return Ok(Self::default());}
        if value["schema"]!=SCHEMA{return Err("E_TYPE: owned operational experience journal".into());}
        Ok(Self{episodes:read_map(store,&value["episodes"])? ,sequence:read_map(store,&value["sequence"])? ,
            groups:read_map(store,&value["groups"])? ,uses:read_map(store,&value["uses"])? ,
            count:value["count"].as_u64().ok_or("E_TYPE: episode count")?})
    }
    fn value(&self,store:&impl ChunkRead)->Result<Value>{Ok(json!({"schema":SCHEMA,"count":self.count,
        "episodes":map_ref(store,self.episodes)?,"sequence":map_ref(store,self.sequence)?,
        "groups":map_ref(store,self.groups)?,"uses":map_ref(store,self.uses)?,
        "evidenceClass":"operational-feedback","independentAcceptance":false}))}
}

fn policy(value:&Value)->Result<()> {
    if value["schema"]!="asterion.experience-policy/1"||value["rememberOperationalFeedback"]!=true||
        value["sealedEvidenceInCandidate"]!=false||value["retainNativeStatistics"]!=true||
        value["maximumEpisodeBytes"].as_u64().is_none_or(|n|n==0||n>64<<20)||
        value["maximumRetainedBytes"].as_u64().is_none_or(|n|n>16u64<<30)||
        value["maximumArtifacts"].as_u64().is_none_or(|n|n>4096){
        return Err("E_PERMISSION: bounded owner experience policy and sealed-truth separation required".into());
    }Ok(())
}
fn episode_id(namespace:&str,spec:&str,checkpoint:&str)->Result<String>{
    operative::digest("owned-operational-episode/1",&json!({"namespace":namespace,"spec":spec,"checkpoint":checkpoint}))
}
fn group_keys(evidence:&BTreeMap<String,Evidence>,family:&str)->Result<BTreeSet<String>>{
    if family.is_empty()||family.len()>4096{return Err("E_EVIDENCE: outcome-relevant episode family".into());}
    let mut keys=BTreeSet::from([format!("family:{family}")]);
    for(id,row)in evidence{
        if id!=&row.id||row.provenance_group.is_empty()||row.subject_groups.is_empty()||row.rights["remember"]!=true{
            return Err("E_PERMISSION: actual episode evidence rights, provenance and subject groups".into());
        }
        Digest::from_str(&row.source_digest)?;
        keys.insert(format!("source:{}",row.source_digest));keys.insert(format!("provenance:{}",row.provenance_group));
        for subject in &row.subject_groups{if subject.is_empty(){return Err("E_EVIDENCE: empty subject group".into());}keys.insert(format!("subject:{subject}"));}
        for parent in &row.derived_from{
            let source=evidence.get(parent).ok_or("E_EVIDENCE: complete local evidence ancestry required")?;
            keys.insert(format!("source:{}",source.source_digest));keys.insert(format!("provenance:{}",source.provenance_group));
        }
    }
    Ok(keys)
}
fn remember_groups(index:&mut Index,store:&mut impl ChunkWrite,keys:&BTreeSet<String>,partition:&str)->Result<()> {
    if !matches!(partition,"construction"|"development"){return Err("E_PERMISSION: sealed observations remain with the independent evaluator".into());}
    for key in keys{
        let encoded=operative::digest("experience-source-group",&json!(key))?;
        if let Some(hash)=index.groups.get(store,encoded.as_bytes())?{
            let old=raw_json(store,hash)?;
            if old["group"]!=*key||old["partition"]!=partition{return Err("E_EVIDENCE: related episode sources cannot cross frozen partitions".into());}
        }else{
            let hash=raw_put(store,&json!({"group":key,"partition":partition}))?;
            index.groups=index.groups.insert(store,encoded.as_bytes(),hash)?;
        }
    }Ok(())
}

/// Trigger routing retains disagreement and distinguishes exact failure from
/// empirical residual. A route is an investigation, never an accepted finding.
fn routes(checkpoint:&Checkpoint,receipt:&Value)->Value{
    let trace=&checkpoint.native_state["learningTrace"];let mut result=Vec::new();
    let flags=[("factualContradiction","competing-assertions-and-source-acquisition"),
        ("reconstructionResidual","parameter-and-coverage-fit"),("multimodalResidual","structure-split-or-factor"),
        ("controlledVariableFailure","structure-split-or-factor"),("repeatedComposition","abstraction-mining"),
        ("slowCorrectRoutine","equivalence-preserving-efficiency"),("evaluatorFailure","separate-evaluator-revision")];
    for(flag,route)in flags{if trace[flag]==true&&!result.contains(&route){result.push(route);}}
    let failed=checkpoint.execution_status=="failed"||trace["exactContractsPassed"]==false;
    if failed{result.insert(0,"exact-contract-repair");}
    json!({"routes":result,"acceptedOutputBlocked":failed,"reportedResidual":trace,
        "observationSource":"actual task checkpoint","independentlyReproduced":false,
        "resourceObservation":receipt["receipt"],"automaticCompetencePromotion":false})
}

fn native_record(store:&impl ChunkRead,hash:Digest,memory:u64)->Result<Value>{
    let chunk=store.get(hash)?;if chunk.kind!=ChunkKind::OBJECT{return Err("E_INTEGRITY: experience native object kind".into());}
    let mut record=decode_projection(&chunk.bytes,memory/4)?;
    if record["type"]=="evolution:experience"{
        if record["payload"]["statisticsCodec"]!="asterion.native-snapshot.cbor/1"{return Err("E_TYPE: actual experience statistics codec".into());}
        let reference=ChunkRef::from_value(&native_value(&record["payload"]["statistics"])?)?;
        if reference.kind!=ChunkKind::NATIVE||reference.raw_bytes>memory/8{return Err("E_RESOURCE_EXHAUSTED: exact experience statistics bytes".into());}
        let bytes=store.get(reference.digest)?;reference.verify(&bytes)?;
        let statistics=decode_projection(&bytes.bytes,memory/4)?;
        record["payload"]["statisticsReference"]=record["payload"]["statistics"].clone();
        record["payload"]["statistics"]=statistics;
    }
    Ok(record)
}
fn put_record(store:&mut impl ChunkWrite,record:&Value)->Result<Digest>{
    store.put(ChunkKind::OBJECT,&cbor::encode(&native_value(record)?,Default::default())?)
}
fn exact_episode(store:&impl ChunkRead,objects:MerkleMap,index:&Index,id:&str,namespace:NamespaceId,memory:u64)->Result<Option<Value>>{
    Digest::from_str(id)?;let Some(hash)=index.episodes.get(store,id.as_bytes())?else{return Ok(None)};
    let row=native_record(store,hash,memory)?;let object:SemanticId=operative::field(&row,"id")?.parse()?;
    if object.namespace!=namespace||row["type"]!="evolution:experience"||row["payload"]["episodeId"]!=id||
        objects.get(store,&object.key())?!=Some(hash){return Err("E_INTEGRITY: indexed episode does not match its actual owned object".into());}
    Ok(Some(row))
}
fn actual_artifact(journal:&Journal,task:&str,stage:u64,binding:&Value,b:&mut Budget<'_>)->Result<(String,Artifact)>{
    if let Some(id)=binding["artifact"].as_str(){return Ok((id.into(),journal.artifact_info(task,Some(stage),id,b)?));}
    let name=operative::field(binding,"artifactName")?;
    let(_,checkpoint)=journal.historical_checkpoint(task,Some(stage),b)?;let mut result=None;
    for id in checkpoint.artifacts{
        let artifact=journal.artifact_info(task,Some(stage),&id,b)?;
        if artifact.name==name{
            if result.is_some(){return Err("E_CONFLICT: actual artifact name is ambiguous in its checkpoint".into());}
            result=Some((id,artifact));
        }
    }
    result.ok_or_else(||"E_UNAVAILABLE: named actual task artifact".into())
}

pub(super) fn query(reader:&Reader,q:&Value,lease:&operative::leases::Lease,now:u64,b:&mut Budget<'_>)->Result<Value>{
    let manifest=&reader.manifest().manifest;let revision=reader.revision().to_string();let namespace=manifest.namespace;
    lease.check(&namespace.to_string(),&revision,"query",now)?;
    if reader.authority()!=AuthorityState::Authorized||q["revision"]!=revision{return Err("E_AUTHORITY: exact authorized experience revision".into());}
    let profile=manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual owner profile")?.object;
    let mode=q["mode"].as_str().unwrap_or("page");
    if mode!="get"{lease.select("*","")?;lease.select(&profile.to_string(),"")?;}
    let objects=MerkleMap{root:manifest.semantic_roots.get("objects").copied()};let memory=b.limits.memory_bytes;
    let maximum=usize::try_from(b.limits.work.saturating_sub(b.work))?;let cancel=b.cancellation();let retained=Cell::new(0u64);
    let store=reader.checked(|reference|{b.charge(reference.raw_bytes.div_ceil(64)+1,reference.raw_bytes)?;
        memory.checked_sub(retained.get()).map(|n|n/4).filter(|n|*n>=65536).ok_or_else(||"E_RESOURCE_EXHAUSTED: experience query retention".into())},cancel);
    reader.verify_semantic_index("objects",&store,maximum,usize::try_from(memory/2)?,cancel)?;
    let root=native_record(&store,objects.get(&store,&profile.key())?.ok_or("E_INCOMPLETE: owner profile root")?,memory)?;
    retained.set(crate::native_program::value_bytes(&root,memory,0)?);
    let index=Index::load(&store,&root["payload"]["data"]["experienceJournal"])?;
    if mode=="policy"{let result=json!({"namespace":namespace.to_string(),"revision":revision,"policy":root["payload"]["data"]["experiencePolicy"],
        "count":index.count,"evidenceClass":"operational-feedback","independentAcceptance":false});drop(store);b.output(&result)?;return Ok(result);}
    let mut rows=Vec::new();let mut next=Value::Null;
    if mode=="get"{
        if let Some(row)=exact_episode(&store,objects,&index,operative::field(q,"episode")?,namespace,memory)?{
            lease.select(operative::field(&row,"id")?,"")?;rows.push(row);
        }
    }else if mode=="page"{
        let limit=q["limit"].as_u64().unwrap_or(32);if !(1..=256).contains(&limit){return Err("E_LIMIT: experience page".into());}
        let plan=operative::digest("experience-page/1",&json!({"revision":revision,"root":index.sequence.root.map(|h|h.to_string()),"lease":lease.fingerprint()?}))?;
        let cursor=q.get("cursor").filter(|v|!v.is_null()).map(|v|->Result<RangeCursor>{
            if v["query"]!=plan||v["revision"]!=revision{return Err("E_STALE: experience page cursor".into());}
            let after=v["after"].as_u64().ok_or("E_TYPE: experience sequence cursor")?;
            Ok(RangeCursor{root:index.sequence.root,after:after.to_be_bytes().to_vec(),end_exclusive:None})
        }).transpose()?;
        let verified=index.sequence.verify_bounded(&store,maximum,usize::try_from(memory/4)?,cancel)?;
        if verified.entries!=index.count{return Err("E_INTEGRITY: actual experience sequence count".into());}
        let page=index.sequence.range(&store,&[],None,cursor.as_ref(),limit as usize,maximum,cancel)?;
        for(key,hash)in page.entries{
            if key.len()!=8{return Err("E_INTEGRITY: experience sequence key".into());}
            let row=native_record(&store,hash,memory)?;let id=operative::field(&row["payload"],"episodeId")?;
            if exact_episode(&store,objects,&index,id,namespace,memory)?.as_ref()!=Some(&row){return Err("E_INTEGRITY: experience sequence differs from its owned episode".into());}
            lease.select(operative::field(&row,"id")?,"")?;
            retained.set(retained.get().checked_add(crate::native_program::value_bytes(&row,memory,0)?+512).filter(|n|*n<=memory/2).ok_or("E_RESOURCE_EXHAUSTED: experience page retained state")?);
            rows.push(row);
        }
        if let Some(cursor)=page.next{next=json!({"query":plan,"revision":revision,"after":u64::from_be_bytes(cursor.after.as_slice().try_into()?)});}
    }else{return Err("E_UNSUPPORTED: experience query mode".into());}
    let result=json!({"namespace":namespace.to_string(),"revision":revision,"episodes":rows,"cursor":next,
        "complete":next.is_null(),"evidenceClass":"operational-feedback","independentAcceptance":false});
    drop(store);b.output(&result)?;Ok(result)
}

impl NativeSession{
    /// Shared admission for host-authenticated work journals whose sources
    /// already have immutable native identities. It cannot turn a historical
    /// source into a new partition after seeing the outcome.
    pub(super) fn check_external_experience_assignment(&self,evidence:&BTreeMap<String,Evidence>,family:&str,partition:&str,b:&mut Budget<'_>)->Result<Value>{
        if !matches!(partition,"construction"|"development"){return Err("E_PERMISSION: protected observations stay outside candidate learning partitions".into());}
        let id=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual experience profile")?.object;
        let root=self.source.record("objects",&id.to_string(),b)?.ok_or("E_INCOMPLETE: actual experience owner")?;
        let declared=&root["payload"]["data"]["experiencePolicy"];policy(declared)?;let keys=group_keys(evidence,family)?;
        let split=operative::evolution::Partition{construction:if partition=="construction"{evidence.keys().cloned().collect()}else{BTreeSet::new()},
            development:if partition=="development"{evidence.keys().cloned().collect()}else{BTreeSet::new()},sealed:BTreeSet::new(),evidence:evidence.clone(),
            evaluator_revision:"operational-feedback-only".into(),policy_revision:operative::digest("experience-policy",declared)?};split.validate_bounded(b)?;
        let memory=b.limits.memory_bytes/4;let cancel=b.cancellation();let store=self.source.reader.checked(|reference|{
            b.charge(reference.raw_bytes.div_ceil(32)+1,reference.raw_bytes)?;Ok(memory)},cancel);
        let index=Index::load(&store,&root["payload"]["data"]["experienceJournal"])?;
        for key in &keys{let encoded=operative::digest("experience-source-group",&json!(key))?;
            if let Some(hash)=index.groups.get(&store,encoded.as_bytes())?{let previous=raw_json(&store,hash)?;
                if previous["group"]!=*key||previous["partition"]!=partition{return Err("E_EVIDENCE: actual remembered original/work family already belongs to another partition".into());}
            }
        }drop(store);Ok(declared.clone())
    }

    /// Private host path only. The caller has verified the signed initial
    /// Creator checkpoint and captured these actual bounded phase results.
    /// This operation has no file-program import or arbitrary UI payload.
    pub(super) fn append_creator_experience(&mut self,assignment:&Value,event:&Value,anchor:&Value,b:&mut Budget<'_>)->Result<Value>{
        let held=[assignment,event,anchor].iter().try_fold(0u64,|sum,value|->Result<u64>{sum.checked_add(crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?)
            .filter(|n|*n<=b.limits.memory_bytes/3).ok_or_else(||"E_RESOURCE_EXHAUSTED: exact Creator origin and event authentication".into())})?;
        b.charge(held.checked_mul(16).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: complete Creator origin/event authentication work")?,0)?;
        if !self.edit||self.output_only||self.signing.is_none()||assignment["schema"]!="asterion.creator-experience-assignment/1"||
            assignment["owner"]!=self.source.namespace()||assignment["publishMemory"]!=true||event["schema"]!="asterion.creator-experience-event/1"||
            event["sourceAssignment"]!=*assignment||anchor["body"]["experienceAssignment"]!=*assignment||anchor["body"]["sequence"]!=1||
            event["sealedTruth"]!=false||event["independentAcceptance"]!=false||event["sourceBytesDuplicated"]!=false{
            return Err("E_PERMISSION: actual signed Creator event and pre-execution memory authority required".into());
        }
        b.charge(6_400_000,0)?;verify_statement(&self.trust,self.source.namespace(),"learning-cycle-state",&anchor["body"],&anchor["proof"])?;
        let origin=&anchor["body"]["experienceOrigin"];let statement=&origin["statement"];
        b.charge(6_400_000,0)?;verify_statement(&self.trust,self.source.namespace(),"creator-experience-origin",statement,&origin["proof"])?;
        if event["anchor"]!=operative::digest("learning-cycle-envelope",anchor)?||event["key"]["anchor"]!=event["anchor"]||event["producerRevision"]!=assignment["baseline"]||
            anchor["body"]["requestDigest"]!=assignment["requestDigest"]||anchor["body"]["baseline"]!=assignment["baseline"]||
            statement["schema"]!="asterion.creator-experience-origin/1"||statement["assignment"]!=*assignment||statement["owner"]!=self.source.namespace()||
            statement["job"]!=anchor["body"]["id"]||statement["baseline"]!=assignment["baseline"]||statement["requestDigest"]!=assignment["requestDigest"]||
            statement["purpose"]!="bind-original-partition-before-first-Creator-stage"{
            return Err("E_INTEGRITY: Creator event is detached from its exact original assignment".into());
        }
        let evidence:BTreeMap<String,Evidence>=serde_json::from_value(assignment["evidence"].clone())?;
        let partition=operative::field(assignment,"partition")?;let family=operative::field(assignment,"family")?;
        let declared=self.check_external_experience_assignment(&evidence,family,partition,b)?;
        if assignment["policyDigest"]!=operative::digest("experience-policy",&declared)?{return Err("E_PERMISSION: current owner memory policy differs from the original actual assignment".into());}
        let actual:Experience=serde_json::from_value(event["experience"].clone())?;
        if actual.id!=operative::digest("owned-creator-operational-episode/1",&event["key"])?||actual.before!=operative::digest("creator-experience-before",&event["before"]["native_state"])?||
            actual.after!=operative::digest("creator-experience-after",&event["after"]["native_state"])?||actual.result["state"]!=event["after"]["native_state"]||
            actual.evidence!=evidence.keys().cloned().collect()||event["key"]["owner"]!=assignment["owner"]||event["key"]["job"]!=anchor["body"]["id"]||event["key"]["phase"]!=event["phase"]{
            return Err("E_INTEGRITY: actual Creator observation identity, state or evidence changed".into());
        }
        if actual.aim["request"]!=anchor["body"]["request"]{
            return Err("E_INTEGRITY: Creator memory request differs from the signed pre-execution job".into());
        }
        let phase=operative::field(event,"phase")?;
        let acquired=anchor["body"]["request"]["acquisitionJob"].is_string();
        if acquired&&(!actual.mechanisms.is_empty()||
            ["sources","fitting","fittingReceipt","productionReceipt","mechanismDiscovery","constructedRecords"].into_iter()
                .any(|field|!event["after"]["native_state"][field].is_null())){
            return Err("E_PERMISSION: acquisition-backed Creator memory retains only the audit frontier and immutable digests".into());
        }
        let learning=!acquired&&matches!(phase,"construction"|"fitting"|"assembly"|"materialization"|"retained")&&
            assignment["requestRights"]["learn"]==true&&evidence.values().all(|row|row.rights["learn"]==true);
        if event["learningAllowed"]!=learning{return Err("E_PERMISSION: protected Creator audit cannot become candidate learning feedback".into());}
        // The private checkpoint also contains the independent frozen plan.
        // Its safe, separately signed origin is the portable proof; copying
        // the complete checkpoint would leak protected tasks into learning.
        let keys=group_keys(&evidence,family)?;let stats=json!({"experience":actual,"creatorEvent":event,
            "assignmentAnchor":{"checkpoint":event["anchor"],"origin":origin},
            "before":event["before"],"after":event["after"],"partition":partition,"evidence":evidence,"groups":keys,
            "learningAllowed":learning,"evidenceClass":if learning{"operational-feedback"}else{"protected-operational-audit"},"sealedTruth":false,"independentAcceptance":false});
        let extent=crate::native_program::value_bytes(&stats,b.limits.memory_bytes,0)?;
        if extent>declared["maximumEpisodeBytes"].as_u64().unwrap_or(0)||extent.checked_mul(4).is_none_or(|bytes|bytes>b.limits.memory_bytes/2){
            return Err("E_RESOURCE_EXHAUSTED: exact portable Creator experience statistics".into());
        }
        let _memory=self.reserve_external(extent.checked_mul(4).ok_or("E_LIMIT: actual Creator episode encoding workspace")?)?;b.charge(extent.div_ceil(8)+1,0)?;
        let root_id=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual Creator memory profile")?.object;
        let root=self.source.record("objects",&root_id.to_string(),b)?.ok_or("E_INCOMPLETE: actual Creator memory owner")?;
        let namespace=self.source.reader.manifest().manifest.namespace;let record_id=SemanticId::mint(namespace)?.to_string();let expected=self.source.revision().to_owned();
        self.publish_experience(&json!({"expected":expected,"publicationGrant":true}),&root,b,|writer,budget|{
            let mut store=Store{writer,budget:RefCell::new(budget)};let mut index=Index::load(&store,&root["payload"]["data"]["experienceJournal"])?;
            if let Some(hash)=index.episodes.get(&store,actual.id.as_bytes())?{
                let memory=store.budget.borrow().limits.memory_bytes;let old=native_record(&store,hash,memory)?;
                if old["payload"]["statistics"]!=stats{return Err("E_CONFLICT: actual Creator episode cannot be rewritten or reassigned".into());}
                return Ok((root.clone(),BTreeMap::new(),json!({"episode":actual.id,"object":old["id"],"unchanged":true,"published":false})));
            }
            remember_groups(&mut index,&mut store,&keys,partition)?;
            let sequence=index.count.checked_add(1).ok_or("E_LIMIT: actual Creator experience sequence")?;
            let encoded=cbor::encode(&cbor::Value::from_json(&stats)?,Default::default())?;let statistics=store.put(ChunkKind::NATIVE,&encoded)?;
            let row=json!({"id":record_id,"kind":"Object","type":"evolution:experience","authority":namespace.to_string(),"payload":{
                "episodeId":actual.id,"sequence":sequence,"statisticsCodec":"asterion.native-snapshot.cbor/1",
                "statistics":{"chunk":statistics.to_string(),"kind":ChunkKind::NATIVE.0,"bytes":encoded.len()},"retainedArtifacts":[],
                "experienceDigest":operative::evolution::experience_key(&actual)?,"state":"remembered-not-promoted"}});
            let hash=put_record(&mut store,&row)?;index.episodes=index.episodes.insert(&mut store,actual.id.as_bytes(),hash)?;
            index.sequence=index.sequence.insert(&mut store,&sequence.to_be_bytes(),hash)?;index.count=sequence;
            for source in evidence.values(){let key=format!("{}:{}",source.source_digest,actual.id);let hash=raw_put(&mut store,&json!({"episode":actual.id,"source":source.source_digest,
                "partition":partition,"rights":source.rights,"use":"operational-memory","adapted":false}))?;index.uses=index.uses.insert(&mut store,key.as_bytes(),hash)?;}
            let mut next=root.clone();next["payload"]["data"]["experienceJournal"]=index.value(&store)?;
            Ok((next,BTreeMap::from([(record_id.clone(),row)]),json!({"episode":actual.id,"object":record_id,"sequence":sequence,"partition":partition,
                "learningAllowed":learning,"retainedOriginalBytes":0,"producerRevision":assignment["baseline"],"independentAcceptance":false})))
        })
    }

    /// Only the open host configuration may assign learning use. This is
    /// captured in TaskSpec before its first stage; the file/UI cannot change
    /// the partition after observing whether its result was useful.
    pub(super) fn bind_experience_assignment(&self,context:&mut Value,configured:&Value,b:&mut Budget<'_>)->Result<()> {
        let Some(assignment)=configured.get("learning").filter(|v|!v.is_null())else{return Ok(())};
        if configured["experienceGrant"]!=true{return Err("E_PERMISSION: host has not granted future operational memory".into());}
        let profile=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual experience profile")?.object;
        let root=self.source.record("objects",&profile.to_string(),b)?.ok_or("E_INCOMPLETE: actual memory owner")?;
        let declared=&root["payload"]["data"]["experiencePolicy"];policy(declared)?;
        if !matches!(assignment["partition"].as_str(),Some("construction"|"development"))||assignment["family"].as_str().is_none_or(str::is_empty)||
            !assignment["evidence"].is_object()||!assignment["evidenceArtifacts"].is_object()||!assignment["retainArtifacts"].is_array(){
            return Err("E_EVIDENCE: complete preassigned operational partition and source rights".into());
        }
        let bytes=crate::native_program::value_bytes(assignment,b.limits.memory_bytes,0)?;b.charge(bytes.div_ceil(16)+1,0)?;
        if bytes>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: preassigned experience evidence and source groups".into());}
        let evidence:BTreeMap<String,Evidence>=serde_json::from_value(assignment["evidence"].clone())?;
        let keys=group_keys(&evidence,operative::field(assignment,"family")?)?;
        let partition=operative::field(assignment,"partition")?;
        let bindings=assignment["evidenceArtifacts"].as_object().ok_or("E_TYPE: actual preassigned evidence bindings")?;
        if bindings.keys().collect::<BTreeSet<_>>()!=evidence.keys().collect::<BTreeSet<_>>(){
            return Err("E_EVIDENCE: every assigned source needs its exact existing artifact binding".into());
        }
        let split=operative::evolution::Partition{construction:if partition=="construction"{evidence.keys().cloned().collect()}else{BTreeSet::new()},
            development:if partition=="development"{evidence.keys().cloned().collect()}else{BTreeSet::new()},sealed:BTreeSet::new(),evidence,
            evaluator_revision:"operational-feedback-only".into(),policy_revision:operative::digest("experience-policy",declared)?};
        split.validate_bounded(b)?;
        // Check already remembered source/family membership before the next
        // operation executes, not after its result makes a split attractive.
        let memory=b.limits.memory_bytes/4;let cancel=b.cancellation();
        let store=self.source.reader.checked(|reference|{b.charge(reference.raw_bytes.div_ceil(32)+1,reference.raw_bytes)?;Ok(memory)},cancel);
        let index=Index::load(&store,&root["payload"]["data"]["experienceJournal"])?;
        for key in &keys{let encoded=operative::digest("experience-source-group",&json!(key))?;
            if let Some(hash)=index.groups.get(&store,encoded.as_bytes())?{let previous=raw_json(&store,hash)?;
                if previous["group"]!=*key||previous["partition"]!=partition{
                    return Err("E_EVIDENCE: a remembered source or task family cannot be reassigned before another operation".into());
                }
            }
        }
        drop(store);
        context["learning"]=assignment.clone();context["learning"]["owner"]=json!(self.source.namespace());
        context["learning"]["policyDigest"]=json!(operative::digest("experience-policy",declared)?);
        context["learning"]["assignedBeforeExecution"]=json!(true);context["learning"]["scope"]=json!("operational-feedback");Ok(())
    }
    pub(super) fn experience(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let operation=operative::field(q,"operation")?;
        if matches!(operation,"observe"|"observeResume"|"observeState"|"observeResult"|"retainedOutputList"){
            return self.direct_experience(q,b,cancel);
        }
        if operation=="learn"||operation=="abstract"{return self.experience_learning(q,b,cancel);}
        if !self.edit||self.output_only||self.signing.is_none()||q["publicationGrant"]!=true||q["expected"]!=self.source.revision(){
            return Err("E_PERMISSION: explicit owner memory publication under exact native revision".into());
        }
        if !matches!(operation,"policy"|"capture"){return Err("E_UNSUPPORTED: native experience operation".into());}
        let profile=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: owned profile")?.object;
        let root=self.source.record("objects",&profile.to_string(),b)?.ok_or("E_INCOMPLETE: actual owned profile")?;
        if operation=="policy"{
            policy(&q["policy"])?;let mut next=root.clone();let previous=next["payload"]["data"]["experiencePolicy"].clone();
            next["payload"]["data"]["experiencePolicy"]=q["policy"].clone();
            let receipt=json!({"operation":"policy","previous":previous,"policy":q["policy"],"policyDigest":operative::digest("experience-policy",&q["policy"])?});
            return self.publish_experience(q,&root,b,|_,_|Ok((next,BTreeMap::new(),receipt)));
        }
        let declared=&root["payload"]["data"]["experiencePolicy"];policy(declared)?;
        let configured=self.task_runtime.as_ref().ok_or("E_PERMISSION: host-owned task history capability")?.clone();
        if configured["experienceGrant"]!=true{return Err("E_PERMISSION: host task history is not granted for owned learning memory".into());}
        let journal_policy=configured.get("schedulerPolicy").map(|v|serde_json::from_value::<Policy>(v.clone())).transpose()?.unwrap_or_default();
        let journal=Journal::open(operative::field(&configured,"journal")?,journal_policy,false,b)?;
        let task=operative::field(q,"task")?;let specification=journal.specification(task,b)?;
        let(stage_pin,after)=journal.historical_checkpoint(task,q["stage"].as_u64(),b)?;
        if after.stage==0{return Err("E_PENDING: no completed task stage to remember".into());}
        let(before_pin,before)=journal.historical_checkpoint(task,Some(after.stage-1),b)?;
        if after.previous.as_deref()!=Some(before_pin.as_str())||before.task_spec!=after.task_spec{return Err("E_INTEGRITY: adjacent exact operational states".into());}
        let owner=self.source.namespace();let learning=&specification.context["learning"];
        if specification.entry.namespace!=owner||learning["owner"]!=owner||learning["policyDigest"]!=operative::digest("experience-policy",declared)?||
            learning["assignedBeforeExecution"]!=true||learning["scope"]!="operational-feedback"{
            return Err("E_PERMISSION: immutable pre-execution owner/partition/evidence policy binding required".into());
        }
        let source=self.source_at(&specification.entry.namespace,&specification.entry.revision)?;
        let export=source.manifest().manifest.exports.get(&specification.entry.operation).ok_or("E_INTEGRITY: historical experience entry")?;
        if export.object.to_string()!=specification.entry.mechanism||export.contract.to_string()!=specification.entry.contract||export.closure.to_string()!=specification.entry.closure{
            return Err("E_INTEGRITY: actual experience mechanism pins".into());
        }
        let historical=PackageSnapshot::new(source);let mechanism=historical.record("mechanisms",&specification.entry.mechanism,b)?.ok_or("E_INCOMPLETE: historical task mechanism")?;
        if mechanism["payload"]["body"]["chunk"]!=specification.entry.body{return Err("E_INTEGRITY: experience owning body changed".into());}
        let receipt=journal.receipt(task,Some(after.stage),None,b)?;
        // The journal is part of the portable signed file. Permission to keep
        // a result inside this host's temporary task store alone does not
        // authorize copying that result into an independently movable file.
        self.check_output_retention(&receipt["receipt"]["actual"]["dependencies"],"export",&cancel)?;
        let evidence:BTreeMap<String,Evidence>=serde_json::from_value(learning["evidence"].clone())?;
        let keys=group_keys(&evidence,operative::field(learning,"family")?)?;
        let partition=operative::field(learning,"partition")?;
        let split=operative::evolution::Partition{construction:if partition=="construction"{evidence.keys().cloned().collect()}else{BTreeSet::new()},
            development:if partition=="development"{evidence.keys().cloned().collect()}else{BTreeSet::new()},sealed:BTreeSet::new(),evidence:evidence.clone(),
            evaluator_revision:"operational-feedback-only".into(),policy_revision:operative::field(learning,"policyDigest")?.into()};
        split.validate_bounded(b)?;
        // Source hashes are checked against actual checkpoint artifact bytes,
        // not an asserted media name or a generation engine's description.
        for(id,row)in &evidence{
            let binding=learning["evidenceArtifacts"].get(id).ok_or("E_EVIDENCE: actual evidence artifact binding")?;
            let source_stage=binding["stage"].as_u64().filter(|n|*n<after.stage).ok_or("E_EVIDENCE: evidence must predate the observed stage")?;
            let(_,artifact)=actual_artifact(&journal,task,source_stage,binding,b)?;
            if artifact.sha256!=row.source_digest{return Err("E_EVIDENCE: source digest differs from its actual task artifact".into());}
        }
        let id=episode_id(owner,&after.task_spec,&stage_pin)?;
        let resources=&receipt["receipt"];
        let actual=Experience{id:id.clone(),aim:json!({"request":specification.request,"admissibility":mechanism["payload"]["contract"],"family":learning["family"]}),
            inputs:specification.pins.iter().map(|pin|(format!("{}@{}",pin.namespace,pin.revision),pin.manifest.clone())).collect(),
            rights:json!({"policy":declared,"sourceRights":evidence.values().map(|row|(&row.id,&row.rights)).collect::<BTreeMap<_,_>>()}),
            mechanisms:BTreeMap::from([(specification.entry.mechanism.clone(),specification.entry.body.clone())]),
            seeds:before.streams.iter().map(|(name,stream)|(name.clone(),format!("{}:{}",stream.seed,stream.counter))).collect(),
            before:before_pin,after:stage_pin,result:json!({"state":after.native_state,"status":after.execution_status,"comparison":routes(&after,&receipt)}),
            error_class:if after.execution_status=="failed"{Some(after.native_state["errorClass"].as_str().unwrap_or("unclassified-task-failure").into())}else{None},
            resource_counters:json!({"work":resources["work"],"readBytes":resources["readBytes"],"outputBytes":resources["outputBytes"],"timing":resources["timing"]}),
            evidence:evidence.keys().cloned().collect(),effects:serde_json::from_value(mechanism["payload"]["contract"]["effects"].clone())?};
        let stats=json!({"experience":actual,"taskSpecification":specification,"before":before,"after":after,"receipt":receipt,
            "partition":partition,"evidence":evidence,"groups":keys,"environment":{"numericPolicy":specification.numeric_policy,"pins":specification.pins},
            "learningAllowed":evidence.values().all(|row|row.rights["learn"]==true),
            "evidenceClass":"operational-feedback","sealedTruth":false,"independentAcceptance":false});
        let held=crate::native_program::value_bytes(&stats,b.limits.memory_bytes,0)?;
        if held>declared["maximumEpisodeBytes"].as_u64().unwrap_or(0)||held>b.limits.memory_bytes/4{return Err("E_RESOURCE_EXHAUSTED: actual episode native state retention".into());}
        let capture_retention=held.checked_mul(3).and_then(|n|n.checked_add(65536)).filter(|n|*n<=b.limits.memory_bytes/2).ok_or("E_RESOURCE_EXHAUSTED: typed and projected episode state")?;
        let _statistics=self.reserve_external(capture_retention)?;b.charge(held.div_ceil(16)+1,0)?;
        let retain=learning["retainArtifacts"].as_array().ok_or("E_PERMISSION: explicitly permitted episode artifact list")?.clone();
        if retain.len()as u64>declared["maximumArtifacts"].as_u64().unwrap_or(0){return Err("E_RESOURCE_EXHAUSTED: episode artifact count".into());}
        let owner:NamespaceId=owner.parse()?;let record_id=SemanticId::mint(owner)?.to_string();
        self.publish_experience(q,&root,b,|writer,budget|{
            let mut store=Store{writer,budget:RefCell::new(budget)};
            let mut index=Index::load(&store,&root["payload"]["data"]["experienceJournal"])?;
            if let Some(hash)=index.episodes.get(&store,id.as_bytes())?{
                let memory=store.budget.borrow().limits.memory_bytes;let old=native_record(&store,hash,memory)?;
                if old["payload"]["statistics"]!=stats{return Err("E_CONFLICT: an immutable episode cannot be reclassified or rewritten".into());}
                return Ok((root.clone(),BTreeMap::new(),json!({"episode":id,"object":old["id"],"unchanged":true,"published":false})));
            }
            remember_groups(&mut index,&mut store,&keys,partition)?;
            let mut total=0u64;let mut retained=Vec::new();let mut selections=BTreeSet::new();
            for selection in &retain{
                let stage=selection["stage"].as_u64().filter(|n|*n<=after.stage).ok_or("E_PERMISSION: retained artifact exact stage")?;
                let(artifact_id,artifact)=actual_artifact(&journal,task,stage,selection,&mut store.budget.borrow_mut())?;
                if !selections.insert((stage,artifact_id.clone())){return Err("E_CONFLICT: duplicate episode artifact use".into());}
                total=total.checked_add(artifact.bytes).filter(|n|*n<=declared["maximumRetainedBytes"].as_u64().unwrap_or(0)).ok_or("E_RESOURCE_EXHAUSTED: retained episode artifact bytes")?;
                let mut chunks=Vec::new();let mut sha=Sha256::new();let mut offset=0;
                while offset<artifact.bytes{
                    let end=(offset+65536).min(artifact.bytes);
                    let bytes=journal.read_artifact_at(task,Some(stage),&artifact_id,offset,end,&mut store.budget.borrow_mut())?;
                    sha.update(&bytes);let hash=store.put(ChunkKind::NATIVE,&bytes)?;
                    chunks.push(json!({"chunk":hash.to_string(),"kind":ChunkKind::NATIVE.0,"bytes":bytes.len()}));offset=end;
                }
                if format!("{:x}",sha.finalize())!=artifact.sha256{return Err("E_INTEGRITY: remembered artifact bytes changed".into());}
                retained.push(json!({"taskArtifact":artifact_id,"stage":stage,"name":artifact.name,"role":artifact.role,"mime":artifact.media_type,
                    "sha256":artifact.sha256,"size":artifact.bytes,"chunks":chunks,"use":"retained operational example","canonicalTruth":false}));
            }
            let sequence=index.count.checked_add(1).ok_or("E_LIMIT: episode sequence")?;
            // Exact task state is an owned native CBOR snapshot value. Nested
            // handles remain observations of the earlier run, not accidental
            // operative imports from a task-local store. Permitted examples
            // above have independently materialized, closure-linked bytes.
            let statistics=cbor::encode(&cbor::Value::from_json(&stats)?,Default::default())?;
            let statistics_hash=store.put(ChunkKind::NATIVE,&statistics)?;
            let row=json!({"id":record_id,"kind":"Object","type":"evolution:experience","authority":owner.to_string(),
                "payload":{"episodeId":id,"sequence":sequence,"statisticsCodec":"asterion.native-snapshot.cbor/1",
                    "statistics":{"chunk":statistics_hash.to_string(),"kind":ChunkKind::NATIVE.0,"bytes":statistics.len()},"retainedArtifacts":retained,
                    "experienceDigest":operative::evolution::experience_key(&actual)?,"state":"remembered-not-promoted"}});
            let hash=put_record(&mut store,&row)?;
            index.episodes=index.episodes.insert(&mut store,id.as_bytes(),hash)?;
            index.sequence=index.sequence.insert(&mut store,&sequence.to_be_bytes(),hash)?;index.count=sequence;
            for source in evidence.values(){
                let key=format!("{}:{id}",source.source_digest);let use_record=raw_put(&mut store,&json!({"episode":id,"source":source.source_digest,"partition":partition,
                    "rights":source.rights,"use":"operational-memory","adapted":false}))?;
                index.uses=index.uses.insert(&mut store,key.as_bytes(),use_record)?;
            }
            let mut next=root.clone();next["payload"]["data"]["experienceJournal"]=index.value(&store)?;
            Ok((next,BTreeMap::from([(record_id.clone(),row)]),json!({"episode":id,"object":record_id,"sequence":sequence,
                "retainedBytes":total,"partition":partition,"routing":routes(&after,&receipt),"independentAcceptance":false})))
        })
    }

    /// Creator memory has a separately signed pre-observation source
    /// assignment, not a Methodology task specification. Recheck that exact
    /// portable origin and the current owner split rather than fabricating one.
    pub(super) fn creator_learning_episode_scope(&self,row:&Value,b:&mut Budget<'_>)->Result<(String,BTreeSet<String>)>{
        let payload=&row["payload"];let stats=&payload["statistics"];let event=&stats["creatorEvent"];
        let origin=&stats["assignmentAnchor"]["origin"];let statement=&origin["statement"];
        let assignment=&statement["assignment"];
        let owner=self.source.namespace();
        let held=crate::native_program::value_bytes(stats,b.limits.memory_bytes,0)?;
        if held>b.limits.memory_bytes/4{return Err("E_RESOURCE_EXHAUSTED: exact Creator learning episode authority".into());}
        b.charge(held.checked_mul(16).and_then(|n|n.checked_add(6_404_096)).ok_or("E_LIMIT: Creator learning episode authentication")?,0)?;
        let phase=operative::field(event,"phase")?;
        if row["type"]!="evolution:experience"||row["authority"]!=owner||payload["state"]!="remembered-not-promoted"||
            stats["learningAllowed"]!=true||stats["sealedTruth"]!=false||stats["independentAcceptance"]!=false||
            stats["evidenceClass"]!="operational-feedback"||!stats["taskSpecification"].is_null()||
            event["schema"]!="asterion.creator-experience-event/1"||event["learningAllowed"]!=true||
            event["sealedTruth"]!=false||event["independentAcceptance"]!=false||event["sourceBytesDuplicated"]!=false||
            !matches!(phase,"construction"|"fitting"|"assembly"|"materialization"|"retained")||
            statement["schema"]!="asterion.creator-experience-origin/1"||statement["owner"]!=owner||
            statement["purpose"]!="bind-original-partition-before-first-Creator-stage"||
            assignment["schema"]!="asterion.creator-experience-assignment/1"||assignment["owner"]!=owner||
            assignment["preserveFrozenJobs"]!=true||assignment["publishMemory"]!=true||
            assignment["requestRights"]["remember"]!=true||assignment["requestRights"]["learn"]!=true||
            statement["assignment"]!=event["sourceAssignment"]||assignment["evidence"]!=stats["evidence"]||
            statement["requestDigest"]!=assignment["requestDigest"]||statement["baseline"]!=assignment["baseline"]||
            assignment["baseline"]!=event["producerRevision"]||assignment["partition"]!=stats["partition"]||
            event["job"]!=statement["job"]||event["key"]["job"]!=statement["job"]||
            event["key"]["owner"]!=owner||event["key"]["phase"]!=phase||
            event["key"]["anchor"]!=event["anchor"]||event["anchor"]!=stats["assignmentAnchor"]["checkpoint"]||
            stats["experience"]!=event["experience"]||stats["before"]!=event["before"]||stats["after"]!=event["after"]{
            return Err("E_PERMISSION: exact direct Creator learning event and signed original assignment required".into());
        }
        verify_statement(&self.trust,owner,"creator-experience-origin",statement,&origin["proof"])?;
        for (value,key) in [(event,"anchor"),(assignment,"requestDigest"),(assignment,"baseline")]{
            Digest::from_str(operative::field(value,key)?)?;
        }
        let family=operative::field(assignment,"family")?;
        let partition=operative::field(assignment,"partition")?;
        let evidence:BTreeMap<String,Evidence>=serde_json::from_value(assignment["evidence"].clone())?;
        let actual:Experience=serde_json::from_value(event["experience"].clone())?;
        if actual.aim["family"]!=family||actual.aim["phase"]!=phase||!actual.aim["request"].is_object()||
            !actual.aim["request"]["acquisitionJob"].is_null()||
            actual.id!=payload["episodeId"].as_str().ok_or("E_TYPE: exact remembered Creator episode")?||
            actual.id!=operative::digest("owned-creator-operational-episode/1",&event["key"])?||
            actual.before!=operative::digest("creator-experience-before",&event["before"]["native_state"])?||
            actual.after!=operative::digest("creator-experience-after",&event["after"]["native_state"])?||
            actual.result["state"]!=event["after"]["native_state"]||
            payload["experienceDigest"]!=operative::evolution::experience_key(&actual)?||
            actual.evidence!=evidence.keys().cloned().collect()||
            evidence.values().any(|source|source.rights["learn"]!=true){
            return Err("E_INTEGRITY: Creator episode no longer matches its actual consented direct observation".into());
        }
        let current=self.check_external_experience_assignment(&evidence,family,partition,b)?;
        let groups=group_keys(&evidence,family)?;
        if assignment["policyDigest"]!=operative::digest("experience-policy",&current)?||stats["groups"]!=json!(groups){
            return Err("E_PERMISSION: actual Creator memory policy or protected original/work split changed".into());
        }
        Ok((family.to_owned(),groups))
    }

    pub(super) fn experience_learning(&self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        self.experience_learning_with_sources(q,None,b,cancel)
    }
    pub(super) fn experience_learning_with_sources(&self,q:&Value,retained_sources:Option<&Value>,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        if !self.compute||self.output_only||q["expected"]!=self.source.revision(){return Err("E_PERMISSION: exact owned learning invocation scope".into());}
        let ids=q["episodes"].as_array().filter(|a|!a.is_empty()&&a.len()<=64).ok_or("E_LIMIT: bounded related learning episodes")?;
        let mut episodes=Vec::new();let mut seen=BTreeSet::new();let mut held=0u64;
        for id in ids{
            let id=id.as_str().ok_or("E_TYPE: episode digest")?;if !seen.insert(id){return Err("E_CONFLICT: repeated episode in learning input".into());}
            let read=query(&self.source.reader,&json!({"operation":"experience","mode":"get","episode":id,"revision":self.source.revision()}),&self.lease(),self.now,b)?;
            let row=read["episodes"].as_array().filter(|rows|rows.len()==1).ok_or("E_UNAVAILABLE: exact actual experience")?[0].clone();
            if !matches!(row["payload"]["statistics"]["partition"].as_str(),Some("construction"|"development"))||row["payload"]["statistics"]["sealedTruth"]!=false||
                row["payload"]["statistics"]["learningAllowed"]!=true{
                return Err("E_PERMISSION: learning cannot read sealed verification truth".into());
            }
            if !row["payload"]["statistics"]["creatorEvent"].is_null(){self.creator_learning_episode_scope(&row,b)?;}
            held=held.checked_add(crate::native_program::value_bytes(&row,b.limits.memory_bytes,0)?+512).filter(|n|*n<=b.limits.memory_bytes/4).ok_or("E_RESOURCE_EXHAUSTED: bounded episode learning state")?;
            episodes.push(row);
        }
        if q["operation"]=="abstract"{
            if episodes.len()!=2{return Err("E_TYPE: typed pair abstraction needs two actual episodes".into());}
            let terms=episodes.iter().map(|row|serde_json::from_value::<Term>(row["payload"]["statistics"]["after"]["native_state"]["learningTrace"]["operatorTerm"].clone())).collect::<std::result::Result<Vec<_>,_>>()?;
            if episodes.iter().any(|row|row["payload"]["statistics"]["after"]["native_state"]["learningTrace"]["exactContractsPassed"]!=true){return Err("E_PENDING: abstraction requires successful exact-conforming operational terms".into());}
            let(term,bindings)=operative::evolution::anti_unify(&terms[0],&terms[1],b)?;
            let result=json!({"sourceRevision":self.source.revision(),"episodes":ids,"term":term,"bindings":bindings,
                "state":"unaccepted-typed-abstraction","independentAcceptance":false,"requiredNext":"owned construction followed by development and fresh independent regression evaluation"});
            b.output(&result)?;return Ok(result);
        }
        let profile=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual learning owner profile")?.object;
        let root=self.source.record("objects",&profile.to_string(),b)?.ok_or("E_INCOMPLETE: actual learning owner state")?;
        let operation=operative::field(q,"providerOperation")?;
        let derivative=operative::field(q,"derivative")?;
        let route=q["route"].as_str().unwrap_or("structure-split-or-factor");
        let authorized=root["payload"]["data"]["architectureProviderOperations"][derivative].as_array().is_some_and(|rows|rows.iter().any(|name|name==operation))||
            root["payload"]["data"]["portableProviderOperations"][derivative].as_array().is_some_and(|rows|rows.iter().any(|name|name==operation))||
            root["payload"]["data"]["learningOperations"][route].as_array().is_some_and(|rows|rows.iter().any(|name|name==operation));
        if !authorized||!self.source.reader.manifest().manifest.exports.contains_key(operation){return Err("E_UNAVAILABLE: no actual owned mechanism is enrolled for this learning route".into());}
        let mut evidence=episodes.iter().map(|row|Ok(json!({"root":row["payload"]["episodeId"],"sha256":operative::digest("experience-learning-observation",row)?,
            "native":row,"provenance":{"kind":"operational-feedback","sourceRevision":self.source.revision()},"uncertainty":["not independent acceptance truth"]}))).collect::<Result<Vec<_>>>()?;
        if let Some(sources)=retained_sources{
            // Different epistemic lanes remain distinct. Only re-opened
            // Creator-authorized signed measurements enter induction sources.
            let bytes=crate::native_program::value_bytes(sources,b.limits.memory_bytes,0)?;
            let sources=sources.as_array().ok_or("E_TYPE: authenticated retained measurement sources")?;
            held=held.checked_add(bytes).filter(|n|*n<=b.limits.memory_bytes/4)
                .ok_or("E_RESOURCE_EXHAUSTED: signed measurement and actual episode working set")?;
            evidence.extend(sources.iter().cloned());
        }
        let mut objective=q["objective"].clone();
        if !objective.is_object(){return Err("E_TYPE: actual bounded learning objective".into());}
        if route=="abstraction-mining"{
            if episodes.len()!=2||episodes.iter().any(|row|row["payload"]["statistics"]["after"]["native_state"]["learningTrace"]["exactContractsPassed"]!=true){
                return Err("E_PENDING: abstraction acquisition needs two successful actual typed episodes".into());
            }
            let terms=episodes.iter().map(|row|serde_json::from_value::<Term>(row["payload"]["statistics"]["after"]["native_state"]["learningTrace"]["operatorTerm"].clone())).collect::<std::result::Result<Vec<_>,_>>()?;
            let(term,bindings)=operative::evolution::anti_unify(&terms[0],&terms[1],b)?;
            objective["boundedAbstraction"]=json!({"term":term,"bindings":bindings,"episodes":ids,"state":"candidate","independentAcceptance":false});
        }
        let export=&self.source.reader.manifest().manifest.exports[operation];
        let mechanism=self.source.record("mechanisms",&export.object.to_string(),b)?.ok_or("E_INCOMPLETE: actual enrolled induction mechanism")?;
        let roles=mechanism["payload"]["contract"]["inputs"].as_object().ok_or("E_TYPE: actual induction contract inputs")?;
        let available=json!({"evidence":evidence,"objective":objective,"seed":q["seed"],"revision":self.source.revision(),"deterministic":true,
            "acquiredAssets":{},"acquiredGraphs":{},"mediaAssets":{},"fittedKnowledge":{},"reconstruction":{},
            "retainedVocalKnowledge":{},"inductionCheckpoints":{}});
        let inputs=Value::Object(roles.keys().map(|name|available.get(name).map(|value|(name.clone(),value.clone())).ok_or_else(||
            format!("E_INCOMPLETE: enrolled induction input {name} has no owned episode binding").into())).collect::<Result<serde_json::Map<_,_>>>()?);
        let request=json!({"method":"nativeInvoke","operation":operation,"namespace":self.source.namespace(),"revision":self.source.revision(),"inputs":inputs});
        let _memory=self.reserve_external(held.checked_add(crate::native_program::value_bytes(&request,b.limits.memory_bytes,0)?).ok_or("E_LIMIT: learning request retention")?)?;
        let proposal=self.invoke_metered(&request,b,cancel)?;
        if proposal["result"]["canonicalWrite"]!=false||proposal["result"]["sourceRevision"]!=self.source.revision(){return Err("E_INTEGRITY: actual owned learning proposal scope".into());}
        let result=json!({"sourceRevision":self.source.revision(),"episodes":ids,"route":route,"proposal":proposal,
            "state":"unaccepted-owned-learning-proposal","sealedTruthConsumed":false,"canonicalPublication":false});b.output(&result)?;Ok(result)
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    use crate::neutral::MemoryStore;
    #[test]
    fn memory_policy_never_grants_candidate_sealed_truth(){
        let valid=json!({"schema":"asterion.experience-policy/1","rememberOperationalFeedback":true,"sealedEvidenceInCandidate":false,
            "retainNativeStatistics":true,"maximumEpisodeBytes":1<<20,"maximumRetainedBytes":2<<20,"maximumArtifacts":4});
        assert!(policy(&valid).is_ok());let mut invalid=valid;invalid["sealedEvidenceInCandidate"]=json!(true);assert!(policy(&invalid).is_err());
    }
    #[test]
    fn task_identity_and_exact_checkpoint_both_define_episode(){
        let a=episode_id("owner","spec-a","checkpoint").unwrap();
        assert_ne!(a,episode_id("owner","spec-b","checkpoint").unwrap());
        assert_ne!(a,episode_id("owner","spec-a","other-checkpoint").unwrap());
        assert_eq!(a,episode_id("owner","spec-a","checkpoint").unwrap());
    }
    #[test]
    fn a_derived_source_cannot_move_into_development_or_sealed_truth(){
        let mut store=MemoryStore::new(4<<20);let mut index=Index::default();
        let groups=BTreeSet::from(["source:exact-source".into(),"provenance:shared-original".into(),"subject:canonical-character".into()]);
        remember_groups(&mut index,&mut store,&groups,"construction").unwrap();let previous=index.groups;
        assert!(remember_groups(&mut index,&mut store,&BTreeSet::from(["provenance:shared-original".into()]),"development").is_err());
        assert_eq!(previous,index.groups);
        assert!(remember_groups(&mut index,&mut store,&BTreeSet::from(["source:new-observation".into()]),"sealed").is_err());
        assert_eq!(previous,index.groups);
        remember_groups(&mut index,&mut store,&groups,"construction").unwrap();assert_eq!(previous,index.groups);
    }
    #[test]
    fn portable_memory_keeps_exact_snapshots_and_only_explicitly_retained_bytes(){
        let mut store=MemoryStore::new(8<<20);let namespace=NamespaceId::mint().unwrap();let id=SemanticId::mint(namespace).unwrap();
        let imagined=Digest::chunk(ChunkKind::NATIVE,b"an old transient handle whose bytes are not retained");
        let snapshot=json!({"nativeInput":{"chunk":imagined.to_string(),"kind":6,"bytes":12},"observed":[1.25,4.0],"independentAcceptance":false});
        let encoded=cbor::encode(&cbor::Value::from_json(&snapshot).unwrap(),Default::default()).unwrap();let statistics=store.put(ChunkKind::NATIVE,&encoded).unwrap();
        let actual=b"explicitly retained native observation";let bytes=store.put(ChunkKind::NATIVE,actual).unwrap();
        let row=json!({"id":id.to_string(),"kind":"Object","type":"evolution:experience","authority":namespace.to_string(),"payload":{
            "statisticsCodec":"asterion.native-snapshot.cbor/1","statistics":{"chunk":statistics.to_string(),"kind":6,"bytes":encoded.len()},
            "retainedArtifacts":[{"chunks":[{"chunk":bytes.to_string(),"kind":6,"bytes":actual.len()}]}]}});
        let root=put_record(&mut store,&row).unwrap();let cancel=AtomicBool::new(false);
        let materialized=neutral::closure::plan(&store,&BTreeSet::from([root]),Default::default(),&cancel).unwrap();
        assert!(materialized.chunks.contains_key(&statistics));assert!(materialized.chunks.contains_key(&bytes));assert!(!materialized.chunks.contains_key(&imagined));
        assert_eq!(native_record(&store,root,8<<20).unwrap()["payload"]["statistics"],snapshot);
        assert!(protect_generic_change(None,&row).is_err());let mut changed=row.clone();changed["payload"]["independentAcceptance"]=json!(true);
        assert!(protect_generic_change(Some(&row),&changed).is_err());assert!(protect_generic_change(Some(&row),&row).is_ok());
    }
}
