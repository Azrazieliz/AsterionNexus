//! Exact Creator work enters portable owned memory through a preassigned,
//! signed source/partition boundary. Independent test details never enter a
//! candidate-readable learning episode. The active producer stays pinned.
use super::*;
use operative::evolution::{Evidence,Experience};
use neutral::{closure::Closure,identity::DependencyClass};
use ed25519_dalek::Signer;

const ASSIGNMENT:&str="asterion.creator-experience-assignment/1";

pub(super) fn pending(state:&Value)->Result<usize>{
    if state["experienceAssignment"]["publishMemory"]!=true{return Ok(0);}
    let count=state["experienceEvents"].as_array().ok_or("E_INTEGRITY: actual Creator observation queue")?.len();
    let cursor=usize::try_from(state["experienceCursor"].as_u64().ok_or("E_INTEGRITY: exact Creator memory cursor")?)?;
    count.checked_sub(cursor).ok_or_else(||"E_INTEGRITY: Creator memory cursor exceeds its durable observations".into())
}

fn digest(domain:&str,value:&Value,b:&mut Budget<'_>)->Result<String>{
    let bytes=crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?;
    if bytes.checked_mul(4).is_none_or(|n|n>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: exact Creator observation digest workspace".into());}
    b.charge(bytes.checked_mul(4).and_then(|n|n.checked_add(64)).ok_or("E_LIMIT: Creator observation digest work")?,0)?;
    operative::digest(domain,value)
}
fn memory_profile(value:&Value)->Result<Value>{
    let mut value=value.clone();let data=value["payload"]["data"].as_object_mut().ok_or("E_TYPE: actual owner profile data")?;
    data.remove("experienceJournal");data.remove("experiencePolicy");Ok(value)
}
fn profile_reference(source:&PackageSnapshot,b:&mut Budget<'_>)->Result<(Value,ChunkRef)>{
    let id=source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: frozen Creator profile")?.object;
    let row=source.record("objects",&id.to_string(),b)?.ok_or("E_INCOMPLETE: actual frozen Creator profile")?;
    let maximum=b.limits.memory_bytes;let cancel=b.cancellation();let store=source.reader.checked(|reference|{
        b.charge(reference.raw_bytes.div_ceil(32)+1,reference.raw_bytes)?;Ok(maximum/4)},cancel);
    let map=MerkleMap{root:source.reader.manifest().manifest.semantic_roots.get("objects").copied()};
    let hash=map.get(&store,&id.key())?.ok_or("E_INTEGRITY: actual frozen profile map")?;drop(store);
    Ok((row,source.reader.reference(hash)?))
}
fn closure(source:&PackageSnapshot,pin:Digest,b:&mut Budget<'_>)->Result<Closure>{
    let reference=source.reader.reference(pin)?;b.charge(reference.raw_bytes.div_ceil(16)+1,reference.raw_bytes)?;
    if reference.kind!=ChunkKind::CLOSURE{return Err("E_INTEGRITY: actual frozen export closure kind".into());}
    let chunk=source.reader.get_bounded(pin,b.limits.memory_bytes/4,b.cancellation())?;
    Closure::from_bytes_bounded(&chunk.bytes,b.limits.memory_bytes/4)
}

/// Compare actual immutable records and closure edges. A status flag or a
/// remembered admission receipt cannot establish operational equivalence.
pub(in crate::native_session) fn memory_only_between(before:&PackageSnapshot,after:&PackageSnapshot,b:&mut Budget<'_>)->Result<()> {
    if before.revision()==after.revision(){return Ok(());}
    let(left,lref)=profile_reference(before,b)?;let(right,rref)=profile_reference(after,b)?;
    if left["id"]!=right["id"]||memory_profile(&left)?!=memory_profile(&right)?{return Err("E_REBASE_REQUIRED: Creator operative profile changed after its frozen work began".into());}
    let mut a=before.reader.manifest().manifest.clone();let mut z=after.reader.manifest().manifest.clone();
    a.parents.clear();z.parents.clear();a.validation_receipts.clear();z.validation_receipts.clear();
    a.semantic_roots.remove("objects");z.semantic_roots.remove("objects");
    if a.exports.keys().collect::<Vec<_>>()!=z.exports.keys().collect::<Vec<_>>(){return Err("E_REBASE_REQUIRED: Creator export catalog changed".into());}
    for(name,old)in &a.exports{
        let current=z.exports.get_mut(name).ok_or("E_INTEGRITY: actual memory export comparison")?;
        if old.object!=current.object||old.contract!=current.contract||old.policy!=current.policy{return Err("E_REBASE_REQUIRED: Creator export authority or contract changed".into());}
        if old.closure!=current.closure{
            let original=closure(before,old.closure,b)?;let mut replacement=closure(after,current.closure,b)?;
            for edge in &mut replacement.roots{if edge.class==DependencyClass::Operative&&edge.target==rref{edge.target=lref;}}
            if original!=replacement{return Err("E_REBASE_REQUIRED: Creator callable closure changed beyond its actual memory profile".into());}
            current.closure=old.closure;
        }
    }
    if a!=z{return Err("E_REBASE_REQUIRED: Creator typed architecture, parameters, imports or authority changed".into());}
    // Both scans are bounded pages; old episodes are immutable, and only new
    // experience records may appear. No whole collection is materialized.
    for(old,new,forward)in [(before,after,true),(after,before,false)]{
        let mut cursor=None;loop{
            let page=old.scan("objects",cursor.as_deref(),64,b)?;if page.is_empty(){break;}
            let retained=page.iter().try_fold(0u64,|sum,(_,row)|->Result<u64>{sum.checked_add(crate::native_program::value_bytes(row,b.limits.memory_bytes,0)?+512)
                .filter(|n|*n<=b.limits.memory_bytes/4).ok_or_else(||"E_RESOURCE_EXHAUSTED: frozen memory-equivalence page".into())})?;
            let maximum=b.limits.memory_bytes;b.limits.memory_bytes=maximum.checked_sub(retained).ok_or("E_RESOURCE_EXHAUSTED: frozen record comparison")?;
            let compared=(||->Result<()>{for(id,row)in &page{b.charge(1,0)?;if row["id"]==left["id"]{continue;}
                match new.record("objects",id,b)?{
                    Some(other)if other==*row=>{},
                    None if !forward&&row["type"]=="evolution:experience"=>{},
                    _=>return Err("E_REBASE_REQUIRED: a frozen operative object or remembered episode changed".into()),
                }}Ok(())})();b.limits.memory_bytes=maximum;compared?;
            cursor=page.last().map(|(id,_)|id.clone());if page.len()<64{break;}
        }
    }Ok(())
}
fn source_scope(source:&Value)->Value{
    let mut handle=source["resource"].clone();if let Some(fields)=handle.as_object_mut(){fields.retain(|name,_|!matches!(name.as_str(),"lease"|"lease_epoch"|"generation"));}
    json!({"kind":source["kind"],"resource":handle,"sha256":source["sha256"],"digest":source["digest"],"bytes":source["bytes"],"mime":source["mime"],
        "rightsReceipt":source["rightsReceipt"],"provenance":source["provenance"],"groups":source["groups"],"memoryRights":source["memoryRights"],"purposes":source["purposes"],"canonicalAssetId":source["canonicalAssetId"]})
}
fn native_source(value:&Value)->Value{
    let mut value=value.clone();if let Some(fields)=value.as_object_mut(){fields.retain(|key,_|!matches!(key.as_str(),"lease"|"lease_epoch"|"generation"));}value
}
fn renewable_clip(previous:&Value,next:&Value)->Result<()> {
    let active=|value:&Value|->Result<operative::leases::Lease>{
        let id=operative::field(value,"activeLease")?;let rows=value["leases"].as_array().ok_or("E_TYPE: actual source lease statements")?;
        let found=rows.iter().filter(|row|row["lease"]["id"]==id).collect::<Vec<_>>();
        if found.len()!=1{return Err("E_PERMISSION: one actual renewed active source lease is required".into());}
        Ok(serde_json::from_value(found[0]["lease"].clone())?)
    };
    let old=active(previous)?;let new=active(next)?;
    if new.epoch<old.epoch{return Err("E_REVOKED: a frozen Creator grant cannot restore an older source authority epoch".into());}
    let strip=|lease:&operative::leases::Lease|->Result<Value>{let mut body=lease.body()?;let fields=body.as_object_mut().ok_or("E_TYPE: actual source grant")?;
        for key in ["id","not_before","expires","epoch"]{fields.remove(key);}Ok(body)};
    let outer=|value:&Value|->Result<Value>{let mut value=value.clone();let fields=value.as_object_mut().ok_or("E_TYPE: actual native source policy")?;
        fields.remove("activeLease");fields.remove("leases");Ok(value)};
    if strip(&old)?!=strip(&new)?||outer(previous)?!=outer(next)?{return Err("E_PERMISSION: renewed Creator source changed selectors, effects, retention or caller scope".into());}
    Ok(())
}
fn public_candidate(state:&Value)->Value{
    let value=&state["candidate"];json!({"namespace":value["namespace"],"revision":value["revision"],"object":value["object"],
        "manifestChunk":value["manifestChunk"],"sha256":value["candidateSha256"],"bytes":value["candidateBytes"],"profile":value["profile"]})
}
fn observed_sources(state:&Value,b:&mut Budget<'_>)->Result<Value>{
    let mut result=Vec::new();for row in state["sourceEvidence"].as_array().into_iter().flatten(){
        b.charge(1,0)?;let native=&row["native"];
        // A signed native evidence record can itself contain an original
        // text, mesh or image. Keep the actual source and observed-body pins;
        // portable memory must not copy that library record a second time.
        result.push(json!({"root":row["root"],"sha256":row["sha256"],"mime":row["mime"],"bytes":row["bytes"],
            "source":if row["source"].is_object(){row["source"].clone()}else{native["nativeResource"]["source"].clone()},
            "groups":row["groups"],"rightsReceipt":row["rightsReceipt"],"provenance":row["provenance"],
            "nativeObservationDigest":digest("creator-experience-native-observation",native,b)?,
            "perception":native["perception"],"epistemic":row["epistemic"],"uncertainty":row["uncertainty"],"originalBytesRetained":0}));
    }Ok(Value::Array(result))
}
fn learnable_phase(phase:&str)->bool{matches!(phase,"construction"|"fitting"|"assembly"|"materialization"|"retained")}
fn validate_observed_originals(state:&Value,allowed:&BTreeSet<&str>,protected:&Value,b:&mut Budget<'_>)->Result<()> {
    let acquired=state["request"]["acquisitionJob"].as_str();
    for row in state["sourceEvidence"].as_array().into_iter().flatten(){
        b.branch()?;let root=operative::field(row,"root")?;Digest::from_str(root)?;
        let occurrence=&row["provenance"]["nativeAcquisition"];
        if acquired.is_none()||occurrence.is_null(){
            if !allowed.contains(root){return Err("E_EVIDENCE: an observed Creator source has no pre-execution memory assignment".into());}
            continue;
        }
        let receipt=&state["productionReceipt"];let pin=operative::field(receipt,"requestDigest")?;Digest::from_str(pin)?;
        if receipt["acquisitionJob"].as_str()!=acquired||
            state["request"]["expectedAcquisitionRequest"].as_str().is_some_and(|expected|expected!=pin)||
            row["sha256"]!=root||!occurrence["corpus"].is_object()||occurrence["ordinal"].as_u64().is_none()||
            !matches!(occurrence["partition"].as_str(),Some("construction"|"character-metric"))||
            occurrence["groups"]!=row["groups"]{
            return Err("E_INTEGRITY: Creator acquired occurrence is outside its authenticated production handoff".into());
        }
        let withheld=protected.as_array().ok_or("E_EVIDENCE: actual protected Creator groups")?;
        let cohorts=occurrence["groups"].as_array().ok_or("E_EVIDENCE: actual acquired occurrence source groups")?;
        for cohort in cohorts{for excluded in withheld{b.branch()?;if cohort==excluded{
            return Err("E_PERMISSION: a protected original cannot enter Creator operational memory".into());
        }}}
        let sources=occurrence["sources"].as_array().filter(|rows|!rows.is_empty()&&rows.len()<=4096)
            .ok_or("E_EVIDENCE: exact acquired original occurrence scope")?;
        let mut original_count=0usize;let mut has_sample=false;
        for value in sources{
            b.branch()?;let source=value.as_str().ok_or("E_EVIDENCE: actual acquired original root")?;Digest::from_str(source)?;
            if source==root{has_sample=true;continue;}
            if !allowed.contains(source){return Err("E_PERMISSION: acquired original lacks its preassigned memory grant".into());}
            original_count+=1;
        }
        // The acquired sample digest is a construction commitment, never
        // another consented photograph, record or audio source.
        if !has_sample||original_count==0{return Err("E_EVIDENCE: acquired sample lacks an exact consented underlying original".into());}
    }
    Ok(())
}
fn error_class(error:Option<&str>)->Option<String>{error.map(|message|message.split(':').next().unwrap_or("unclassified-runtime-failure").chars().take(128).collect())}

fn capture_reserve(configuration:&Value)->Result<(u64,u64,u64)>{
    let maximum=configuration["maximumStateBytes"].as_u64().ok_or("E_RESOURCE: actual Creator checkpoint extent")?;
    let minimum_work=maximum.checked_mul(16).and_then(|n|n.checked_add(3*6_400_000+300_000)).ok_or("E_LIMIT: Creator checkpoint work reserve")?;
    let minimum_read=maximum.checked_mul(2).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: Creator checkpoint read reserve")?;
    let minimum_output=maximum.checked_mul(3).and_then(|n|n.checked_add(32768)).ok_or("E_LIMIT: Creator checkpoint output reserve")?;
    let reserve=&configuration["experience"]["checkpointReserve"];
    let work=reserve["work"].as_u64().filter(|n|*n>=minimum_work).ok_or("E_RESOURCE: Creator memory must reserve the full admitted signed-checkpoint work")?;
    let read=reserve["readBytes"].as_u64().filter(|n|*n>=minimum_read).ok_or("E_RESOURCE: Creator memory must reserve the full admitted checkpoint reads")?;
    let output=reserve["outputBytes"].as_u64().filter(|n|*n>=minimum_output).ok_or("E_RESOURCE: Creator memory must reserve all admitted immutable checkpoint writes")?;
    Ok((work,read,output))
}
fn counters(before:&Value,after:&Value)->Result<Value>{
    let mut result=serde_json::Map::new();for name in ["work","readBytes","outputBytes","branches"]{
        let earlier=before[name].as_u64().ok_or("E_TYPE: captured Creator starting counter")?;
        let later=after[name].as_u64().ok_or("E_TYPE: captured Creator outcome counter")?;
        result.insert(name.into(),json!(later.checked_sub(earlier).ok_or("E_INVARIANT: monotone original Creator stage counters")?));
    }
    result.insert("scope".into(),json!("actual host-metered stage charges; an unreported failed call may retain its complete reservation"));
    result.insert("timing".into(),json!("not independently measured by this work journal"));Ok(Value::Object(result))
}

fn snapshot(state:&Value,phase:&str,details:bool,b:&mut Budget<'_>)->Result<Value>{
    let mut value=json!({"phase":state["phase"],"candidate":public_candidate(state),"sourceEvidenceDigest":digest("creator-experience-sources",&state["sourceEvidence"],b)?,
        "fittingDigest":digest("creator-experience-fit",&state["fitting"],b)?,"nativeCandidateDigest":digest("creator-experience-native-output",&state["native"],b)?,
        "fittingReceiptDigest":digest("creator-experience-fitting-receipt",&state["fittingReceipt"],b)?,
        "productionReceiptDigest":digest("creator-experience-production-receipt",&state["productionReceipt"],b)?,
        "discoveryReceiptDigest":digest("creator-experience-discovery-receipt",&state["discoveryReceipt"],b)?});
    if phase=="assignment"{value["sourceAssignmentOrigin"]=state["experienceOrigin"].clone();value["sourceObservationPerformed"]=json!(false);}
    if learnable_phase(phase)&&details{
        if matches!(phase,"construction"|"retained"){value["sources"]=observed_sources(state,b)?;}
        if phase=="fitting"{value["fitting"]=state["fitting"].clone();value["fittingReceipt"]=state["fittingReceipt"].clone();}
        if matches!(phase,"assembly"|"construction"){
            value["productionReceipt"]=state["productionReceipt"].clone();
            value["mechanismDiscovery"]=json!({"state":state["mechanismSearch"]["state"],"mechanismCount":state["mechanismSearch"]["mechanismCount"],
                "receipt":state["discoveryReceipt"],"operation":state["discoveryOperation"]});
        }
        value["fittingOperation"]=state["fittingOperation"].clone();value["productionOperation"]=state["productionOperation"].clone();
        // Raw generated chunks and library originals remain referenced by
        // immutable identities; operational memory does not duplicate them.
        value["constructedRecords"]=if let Some(tables)=state["native"]["records"].as_object().filter(|_|matches!(phase,"construction"|"assembly")){
            let mut rows=serde_json::Map::new();for(table,records)in tables{
                let mut entries=serde_json::Map::new();for(id,record)in records.as_object().ok_or("E_TYPE: actual constructed record catalog")?{
                    entries.insert(id.clone(),json!({"type":record["type"],"digest":digest("creator-experience-record",record,b)?}));
                }rows.insert(table.clone(),Value::Object(entries));}Value::Object(rows)
        }else{Value::Null};
    }else if !learnable_phase(phase){
        // Even held-out pass/fail detail is not candidate learning feedback.
        // This distinct audit records that the actual host step happened and
        // its counters; no review result, test input or witness is copied.
        value["independentObservationCount"]=json!(state["observations"].as_array().map(Vec::len).unwrap_or(0));
        value["inspectionCount"]=json!(state["inspection"].as_array().map(Vec::len).unwrap_or(0));
        value["reviewResultRetainedByIndependentAuthority"]=json!(state["review"].is_object());
        value["publication"]=json!({"namespace":state["publication"]["namespace"],"revision":state["publication"]["revision"],"published":state["publication"]["published"]});
    }
    Ok(value)
}

impl NativeSession{
    pub(super) fn creator_experience_pin(&mut self,state:Option<&Value>,b:&mut Budget<'_>)->Result<Option<PackageSnapshot>>{
        let Some(state)=state else{return Ok(None)};let baseline=operative::field(state,"baseline")?;
        if baseline==self.source.revision(){return Ok(None);}
        let assignment=&state["experienceAssignment"];
        if assignment["schema"]!=ASSIGNMENT||assignment["preserveFrozenJobs"]!=true{return Err("E_REBASE_REQUIRED: current Creator differs from the original frozen job".into());}
        let reader=Arc::new(memory::open_reader(&self.path,Some(baseline),false,&self.trust,self.resident_bytes()?,b)?);
        let frozen=PackageSnapshot::new(reader);memory_only_between(&frozen,&self.source,b)?;
        let resident=self.resident_bytes()?.checked_add(frozen.reader.resident_bytes()?).ok_or("E_LIMIT: exact frozen Creator source retention")?;
        let old=self.source.revision().to_owned();let owner=self.source.namespace().to_owned();let mut clips=self.clips.lock().map_err(|_|"E_INTERNAL: frozen Creator source scope")?;
        let extent=clips.iter().filter(|((receiver,pin,_,_),_)|receiver==&owner&&pin==&old).try_fold(0u64,|sum,(_,value)|->Result<u64>{
            sum.checked_add(crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?+1024).ok_or_else(||"E_LIMIT: exact frozen Creator source grant retention".into())})?;
        if extent.checked_add(resident).is_none_or(|n|n>self.host_limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: exact original and renewed Creator source scopes".into());}
        let additions=clips.iter().filter(|((receiver,pin,_,_),_)|receiver==&owner&&pin==&old)
            .map(|((receiver,_,source,pin),policy)|((receiver.clone(),baseline.to_owned(),source.clone(),pin.clone()),policy.clone())).collect::<Vec<_>>();
        for(key,value)in additions{if let Some(prior)=clips.get(&key).filter(|prior|*prior!=&value){renewable_clip(prior,&value)?;}clips.insert(key,value);}drop(clips);
        self.pinned_sources.insert((owner,old),self.source.reader.clone());
        Ok(Some(std::mem::replace(&mut self.source,frozen)))
    }

    pub(super) fn creator_refresh_evidence_grants(&self,configuration:&Value,state:&mut Value,b:&mut Budget<'_>)->Result<()> {
        let mut sources=BTreeMap::new();for id in evidence::creator_evidence_grant_names(state)?{
            b.branch()?;
            let source=evidence::actual_source(configuration,id,self.creator_evidence_time()?)?;
            let root=if source["kind"]=="original-media"{operative::field(source,"sha256")?}else{operative::field(source,"digest")?};
            if let Some(bound)=state["experienceAssignment"]["sourceBindings"].get(id){if source_scope(source)!=*bound{return Err("E_STALE: renewed Creator original/work/rights differ from its frozen assignment".into());}}
            let handle=&source["resource"];let key=operative::digest("creator-exact-original-scope",&native_source(handle))?;
            if let Some((prior,prior_root))=sources.insert(key,(handle.clone(),root.to_owned())){if prior!=*handle||prior_root!=root{return Err("E_AMBIGUOUS: multiple renewed grants for one actual Creator original".into());}}
        }
        let refresh=|handle:&mut Value|->Result<bool>{
            if !handle.is_object(){return Ok(false);}let key=operative::digest("creator-exact-original-scope",&native_source(handle))?;
            let Some((current,_))=sources.get(&key)else{return Ok(false)};
            if *handle==*current{return Ok(false);}*handle=current.clone();Ok(true)
        };
        if let Some(rows)=state["sourceEvidence"].as_array_mut(){for row in rows{
            b.charge(1,0)?;if let Some(handle)=row.pointer("/native/nativeResource/source"){
                let key=operative::digest("creator-exact-original-scope",&native_source(handle))?;
                if let Some((_,root))=sources.get(&key){if row["root"]!=*root{return Err("E_INTEGRITY: renewed Creator native resource changed its original digest".into());}}
            }
            if let Some(handle)=row.pointer_mut("/native/nativeResource/source"){refresh(handle)?;}
            if let Some(handle)=row.pointer_mut("/native/source"){refresh(handle)?;}
            if let Some(handle)=row.get_mut("source"){refresh(handle)?;}
        }}
        if let Some(media)=state["mediaAssets"].as_object_mut(){for item in media.values_mut(){b.charge(1,0)?;if let Some(handle)=item.get_mut("resource"){refresh(handle)?;}}}
        Ok(())
    }

    pub(super) fn creator_experience_assign(&self,configuration:&Value,state:&mut Value,b:&mut Budget<'_>)->Result<()> {
        let Some(assignment)=configuration.get("experience").filter(|value|!value.is_null())else{return Ok(())};
        if self.task_runtime.as_ref().is_none_or(|host|host["experienceGrant"]!=true)||assignment["schema"]!="asterion.creator-experience-policy/1"||
            assignment["preserveFrozenJobs"]!=true||!assignment["publishMemory"].is_boolean()||assignment["requestRights"]["remember"]!=true||
            !assignment["requestRights"]["learn"].is_boolean()||assignment["maximumEpisodes"].as_u64().is_none_or(|n|n==0){
            return Err("E_PERMISSION: explicit Creator memory, frozen-work and preassigned source rights required".into());
        }
        let partition=operative::field(assignment,"partition")?;let family=operative::field(assignment,"family")?;
        capture_reserve(configuration)?;
        let names=state["request"]["evidence"].as_array().ok_or("E_TYPE: exact Creator requested sources")?;
        let mut bindings=serde_json::Map::new();let mut requested=BTreeSet::new();
        for name in names{requested.insert(name.as_str().ok_or("E_TYPE: exact Creator evidence identity")?.to_owned());}
        if let Some(job)=state["request"]["acquisitionJob"].as_str(){
            let extra=assignment["acquisitionEvidence"].get(job).and_then(Value::as_array).ok_or("E_PERMISSION: acquired Creator input needs upstream preassigned original source rights")?;
            for name in extra{requested.insert(name.as_str().ok_or("E_TYPE: actual acquired evidence identity")?.to_owned());}
        }
        let evidence:BTreeMap<String,Evidence>=if assignment["evidence"].is_null(){
            // Collection construction can derive this exact per-job manifest
            // from its granted Nexus/native originals. No manual evidence row
            // or new independent subject/work tag is invented for each file.
            requested.iter().map(|id|->Result<(String,Evidence)>{let source=evidence::actual_source(configuration,id,self.now)?;
                let raw=source["kind"]=="original-media";let row=Evidence{id:id.clone(),kind:if raw{operative::evolution::EvidenceKind::Observation}else{operative::evolution::EvidenceKind::Authority},
                    source_digest:operative::field(source,if raw{"sha256"}else{"digest"})?.into(),provenance_group:operative::field(&source["provenance"],"sourceWork")?.into(),
                    derived_from:BTreeSet::new(),subject_groups:source["groups"].as_array().ok_or("E_EVIDENCE: exact original subject/work groups")?.iter()
                        .map(|value|value.as_str().map(str::to_owned).ok_or_else(||"E_TYPE: actual original group".into())).collect::<Result<_>>()?,
                    rights:source["memoryRights"].clone(),instrument:json!({"sourceKind":source["kind"],"plannedObserver":source["observationOperation"],"plannedObserverRevision":self.source.revision()}),
                    coordinate_or_time:source.get("coordinateOrTime").cloned().unwrap_or(Value::Null),uncertainty:json!({"state":"source-assigned-before-observation"}),
                    scope:"owner-granted-creator-operational-experience".into()};Ok((id.clone(),row))}).collect::<Result<_>>()?
        }else{serde_json::from_value(assignment["evidence"].clone())?};
        if requested!=evidence.keys().cloned().collect(){return Err("E_EVIDENCE: Creator experience must assign every actual original before observation".into());}
        let protected=configuration["protectedGroups"].as_array().ok_or("E_EVIDENCE: actual protected Creator groups")?;
        for(id,row)in &evidence{
            let source=evidence::actual_source(configuration,id,self.now)?;let expected=if source["kind"]=="original-media"{&source["sha256"]}else{&source["digest"]};
            let groups=source["groups"].as_array().ok_or("E_EVIDENCE: actual original work groups")?.iter()
                .map(|value|value.as_str().map(str::to_owned).ok_or_else(||"E_TYPE: actual original group".into())).collect::<Result<BTreeSet<String>>>()?;
            if expected.as_str()!=Some(row.source_digest.as_str())||row.subject_groups!=groups||row.provenance_group!=operative::field(&source["provenance"],"sourceWork")?||
                row.rights["rightsReceipt"]!=source["rightsReceipt"]||row.rights["remember"]!=true||!row.rights["learn"].is_boolean()||
                source["purposes"].as_array().is_none_or(|purposes|!purposes.iter().any(|purpose|purpose=="remember_operational_feedback"))||
                !matches!(row.kind,operative::evolution::EvidenceKind::Observation|operative::evolution::EvidenceKind::Authority)||
                protected.iter().any(|value|value.as_str().is_some_and(|group|groups.contains(group)||group==row.provenance_group)){
                return Err("E_PERMISSION: Creator learning assignment differs from actual source work, rights or protected partition".into());
            }
            bindings.insert(id.clone(),source_scope(source));
        }
        let policy=self.check_external_experience_assignment(&evidence,family,partition,b)?;
        state["experienceAssignment"]=json!({"schema":ASSIGNMENT,"owner":state["owner"],"baseline":state["baseline"],"requestDigest":state["requestDigest"],
            "partition":partition,"family":family,"evidence":evidence,"sourceBindings":bindings,"policyDigest":digest("experience-policy",&policy,b)?,
            "hostPolicyDigest":digest("creator-experience-policy",assignment,b)?,"requestRights":assignment["requestRights"],"publishMemory":assignment["publishMemory"],
            "preserveFrozenJobs":true,"maximumEpisodes":assignment["maximumEpisodes"]});
        let statement=json!({"schema":"asterion.creator-experience-origin/1","owner":state["owner"],"job":state["id"],"baseline":state["baseline"],
            "requestDigest":state["requestDigest"],"assignment":state["experienceAssignment"],"purpose":"bind-original-partition-before-first-Creator-stage"});
        let key=self.signing.as_ref().ok_or("E_AUTHORITY: actual Creator source-assignment signature")?;b.charge(6_400_000,0)?;
        let message=digest("creator-experience-origin",&statement,b)?;
        state["experienceOrigin"]=json!({"statement":statement,"proof":{"publicKey":hex(&key.verifying_key().to_bytes()),"signature":hex(&key.sign(message.as_bytes()).to_bytes())}});
        state["experienceEvents"]=json!([]);state["experienceCursor"]=json!(0);state["experienceStatus"]=json!({"state":"assigned-before-execution","learningPartition":partition,"remembered":0});Ok(())
    }

    pub(super) fn creator_experience_anchor(&self,work:&Work,configuration:&Value,state:&mut Value,b:&mut Budget<'_>)->Result<()> {
        if state["experienceAssignment"].is_null()||state["experienceAnchor"].is_string(){return Ok(());}
        let pointer=operative::transactions::read_json_bounded(&work.root.join("CURRENT"),4096,b)?;let pin=operative::field(&pointer,"state")?;Digest::from_str(pin)?;
        let envelope=operative::transactions::read_json_bounded(&work.root.join(format!("state-{pin}.json")),configuration["maximumStateBytes"].as_u64().ok_or("E_RESOURCE: Creator anchor extent")?,b)?;
        b.charge(6_400_000,0)?;verify_statement(&self.trust,self.source.namespace(),"learning-cycle-state",&envelope["body"],&envelope["proof"])?;
        let original=&envelope["body"];
        if digest("learning-cycle-envelope",&envelope,b)?!=pin||original["sequence"]!=1||!matches!(original["phase"].as_str(),Some("construction"|"retained"))||
            original["sourceEvidence"].is_object()||original["sourceEvidence"].is_array()||original["native"].is_object()||
            original["experienceAssignment"]!=state["experienceAssignment"]||original["requestDigest"]!=state["requestDigest"]||original["baseline"]!=state["baseline"]{
            return Err("E_INTEGRITY: Creator evidence assignment was not durably signed before its first actual stage".into());
        }
        state["experienceAnchor"]=json!(pin);Ok(())
    }

    pub(super) fn creator_experience_before(&self,state:&Value,b:&mut Budget<'_>)->Result<Value>{
        if state["experienceAssignment"].is_null(){return Ok(Value::Null);}
        if state["experienceEvents"].as_array().is_none_or(|rows|rows.len()as u64>=state["experienceAssignment"]["maximumEpisodes"].as_u64().unwrap_or(0)){
            return Err("E_RESOURCE_EXHAUSTED: reserve an actual Creator episode slot before executing another stage".into());
        }
        let phase=operative::field(state,"phase")?;let observed=snapshot(state,phase,false,b)?;let used=b.receipt();
        Ok(json!({"phase":phase,"sequence":state["sequence"],"resources":used,"observed":observed}))
    }

    pub(super) fn creator_experience_stage_grant(&self,configuration:&Value,state:&Value,b:&mut Budget<'_>)->Result<Option<Limits>>{
        if state["experienceAssignment"].is_null(){return Ok(None);}
        let(work,read,output)=capture_reserve(configuration)?;let original=b.limits.clone();
        let mut next=original.clone();next.work=next.work.checked_sub(work).filter(|n|*n>b.work).ok_or("E_RESOURCE_EXHAUSTED: next Creator stage and its durable memory checkpoint")?;
        next.read_bytes=next.read_bytes.checked_sub(read).filter(|n|*n>b.read_bytes).ok_or("E_RESOURCE_EXHAUSTED: next Creator stage and its checkpoint source reads")?;
        next.output_bytes=next.output_bytes.checked_sub(output).filter(|n|*n>b.output_bytes).ok_or("E_RESOURCE_EXHAUSTED: next Creator stage and its immutable checkpoint writes")?;
        b.limits=next;Ok(Some(original))
    }

    pub(super) fn creator_experience_reservation(&self,configuration:&Value,state:&mut Value,b:&mut Budget<'_>)->Result<()> {
        if state["experienceAssignment"].is_null()||state["experienceEvents"].as_array().is_some_and(|rows|!rows.is_empty()){return Ok(());}
        let counters=b.receipt();let before=json!({"phase":"assignment","sequence":0,"resources":counters,"outcomeResources":counters,
            "observed":{"sourcePartitionReservation":"not-yet-published","requestDigest":state["requestDigest"]}});
        self.creator_experience_observe(configuration,state,before,None,b)
    }

    pub(super) fn creator_experience_recover_capture(&self,configuration:&Value,state:&mut Value,b:&mut Budget<'_>)->Result<()> {
        let pending=state["experienceCapturePending"].clone();if pending.is_null(){return Ok(());}
        let error=pending["outcomeError"].as_str().map(str::to_owned);
        self.creator_experience_observe(configuration,state,pending,error,b)?;state["experienceCapturePending"]=Value::Null;Ok(())
    }

    pub(super) fn creator_experience_observe(&self,configuration:&Value,state:&mut Value,before:Value,error:Option<String>,b:&mut Budget<'_>)->Result<()> {
        if before.is_null(){return Ok(());}
        let assignment=&state["experienceAssignment"];let phase=operative::field(&before,"phase")?;let class=error_class(error.as_deref());
        let evidence:BTreeMap<String,Evidence>=serde_json::from_value(assignment["evidence"].clone())?;
        for(id,row)in &evidence{
            // Permission to remember an already observed result is distinct
            // from a fresh read of an original after its access lease expires.
            let source=configuration["evidence"].get(id).ok_or("E_PERMISSION: Creator source memory scope was withdrawn")?;
            if source_scope(source)!=assignment["sourceBindings"][id]||assignment["evidence"][id]["source_digest"].as_str()!=Some(row.source_digest.as_str()){
                return Err("E_STALE: preassigned Creator original identity or rights changed".into());
            }
        }
        let acquired=state["request"]["acquisitionJob"].is_string();
        // Generic corpus preparation binds the selected original occurrences,
        // not every sample consumed by a preceding numerical fit. Preserve
        // this operational audit without supplying its payload to evolution.
        let learning=!acquired&&learnable_phase(phase)&&assignment["requestRights"]["learn"]==true&&evidence.values().all(|row|row.rights["learn"]==true);
        if learnable_phase(phase){
            let allowed=evidence.values().map(|row|row.source_digest.as_str()).collect::<BTreeSet<_>>();
            validate_observed_originals(state,&allowed,&configuration["protectedGroups"],b)?;
        }
        let resource=before.get("outcomeResources").ok_or("E_INTEGRITY: actual Creator stage counters were not checkpointed")?;
        let observation=snapshot(state,phase,!acquired,b)?;let counters=counters(&before["resources"],resource)?;
        let mut observed_operations=BTreeSet::new();
        if !acquired&&learnable_phase(phase){
            for(field,receipt)in [("fittingOperation","fittingReceipt"),("productionOperation","productionReceipt"),("discoveryOperation","discoveryReceipt")]{
                let key=format!("{receipt}Digest");
                if state[receipt].is_object()&&observation[&key]!=before["observed"][&key]{
                    if let Some(operation)=state[field].as_str(){observed_operations.insert(operation.to_owned());}
                }
            }
            if observation["sourceEvidenceDigest"]!=before["observed"]["sourceEvidenceDigest"]{
                for source in state["sourceEvidence"].as_array().into_iter().flatten(){let perception=&source["native"]["perception"];
                    if perception["receipt"].is_object(){observed_operations.insert(operative::field(perception,"operation")?.to_owned());}
                }
            }
        }
        let mut mechanisms=BTreeMap::new();for selected in &observed_operations{
            let export=self.source.reader.manifest().manifest.exports.get(selected).ok_or("E_INTEGRITY: actual Creator observed operation")?;
            let record=self.source.record("mechanisms",&export.object.to_string(),b)?.ok_or("E_INCOMPLETE: actual observed Creator mechanism body")?;
            mechanisms.insert(export.object.to_string(),operative::field(&record["payload"]["body"],"chunk")?.to_owned());
        }
        let state_before=digest("creator-experience-before",&before["observed"],b)?;let state_after=digest("creator-experience-after",&observation,b)?;
        let event_key=json!({"owner":state["owner"],"job":state["id"],"anchor":state["experienceAnchor"],"sequence":before["sequence"],"phase":phase,"before":state_before,"after":state_after,"error":class});
        let id=digest("owned-creator-operational-episode/1",&event_key,b)?;
        let actual=Experience{id:id.clone(),aim:json!({"request":state["request"],"family":assignment["family"],"phase":phase}),
            inputs:evidence.iter().map(|(id,row)|(id.clone(),row.source_digest.clone())).collect(),
            rights:json!({"policyDigest":assignment["policyDigest"],"sourceRights":evidence.iter().map(|(id,row)|(id,&row.rights)).collect::<BTreeMap<_,_>>(),"request":assignment["requestRights"]}),
            mechanisms,seeds:BTreeMap::from([("construction".into(),serde_json::to_string(&state["request"]["seed"])?) ]),
            before:state_before,after:state_after,result:json!({"state":observation,"status":if error.is_some(){"failed"}else{"observed"},
                "scope":if learning{"unaccepted-operational-construction-feedback"}else{"protected-operational-audit"},"independentAcceptance":false}),
            error_class:class,resource_counters:counters,evidence:evidence.keys().cloned().collect(),effects:BTreeSet::from([
                if phase=="assignment"{"creator:source-partition-assignment".into()}else{"creator:private-work".into()}])};
        let event=json!({"schema":"asterion.creator-experience-event/1","key":event_key,"experience":actual,"learningAllowed":learning,
            "before":{"native_state":before["observed"]},"after":{"native_state":observation},"sourceAssignment":assignment,
            "producerRevision":state["baseline"],"job":state["id"],"anchor":state["experienceAnchor"],"phase":phase,
            "sealedTruth":false,"independentAcceptance":false,"sourceBytesDuplicated":false});
        let bytes=crate::native_program::value_bytes(&event,b.limits.memory_bytes,0)?;
        if bytes>configuration["maximumStateBytes"].as_u64().unwrap_or(0)/4||bytes>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: complete Creator operational observation retention".into());}
        let maximum=assignment["maximumEpisodes"].as_u64().ok_or("E_RESOURCE: actual Creator experience frontier")?;
        let rows=state["experienceEvents"].as_array_mut().ok_or("E_INTEGRITY: actual Creator experience event queue")?;
        if rows.len()as u64>=maximum{return Err("E_RESOURCE_EXHAUSTED: Creator operational episode grant".into());}rows.push(event);let total=rows.len();
        let remembered=usize::try_from(state["experienceCursor"].as_u64().ok_or("E_INTEGRITY: actual remembered Creator cursor")?)?;
        state["experienceStatus"]=json!({"state":"durable-operational-observation-pending-memory","remembered":remembered,
            "pending":total.checked_sub(remembered).ok_or("E_INTEGRITY: actual pending Creator memory extent")?});Ok(())
    }

    fn creator_memory_child(&self,b:&mut Budget<'_>)->Result<(NativeSession,memory::Reservation)> {
        let available=self.available_memory()?.min(b.limits.memory_bytes)/2;let reservation=self.reserve_external(available)?;
        if available<8<<20{return Err("E_RESOURCE_EXHAUSTED: actual owner memory append session".into());}
        let mut options=trust_options(&self.trust);options["compute"]=json!(false);options["edit"]=json!(true);options["observedTime"]=json!(self.now);
        options["caller"]=json!("asterion-owned-creator-memory");options["budget"]=serde_json::to_value(&b.limits)?;options["budget"]["memory_bytes"]=json!(available);
        // Select the actual current published vector, not a physical staged
        // head. Joint publication remains a proposal and needs its common CAS.
        let publication=if let Some(prior)=&self.publication{
            let current=operative::transactions::Journal::open_readonly(&prior.journal)?.current_bounded(b)?;
            if prior.coherence.is_some()&&current!=prior.vector{return Err("E_REBASE_REQUIRED: renewed common publication decision required for Creator memory".into());}
            options["revision"]=json!(current.heads.get(self.source.namespace()).ok_or("E_INCOMPLETE: current Creator publication head")?);
            Some(PublicationSnapshot{journal:prior.journal.clone(),participant:prior.participant.clone(),vector:current,coherence:prior.coherence.clone()})
        }else{None};
        let saved=b.limits.memory_bytes;b.limits.memory_bytes=available;let opened=NativeSession::open_metered(&self.path,&options,b);b.limits.memory_bytes=saved;
        let mut child=opened?;
        if child.source.namespace()!=self.source.namespace(){return Err("E_AUTHORITY: Creator memory storage owner changed".into());}
        child.signing=self.signing.clone();child.publication=publication;Ok((child,reservation))
    }

    pub(super) fn creator_experience_enroll(&self,work:&Work,configuration:&Value,state:&mut Value,b:&mut Budget<'_>,_cancel:&Arc<AtomicBool>)->Result<()> {
        if state["experienceAssignment"].is_null(){return Ok(());}
        if state["experienceAssignment"]["publishMemory"]!=true{return Ok(());}
        let count=state["experienceEvents"].as_array().ok_or("E_INTEGRITY: actual Creator event queue")?.len();
        let cursor=usize::try_from(state["experienceCursor"].as_u64().ok_or("E_INTEGRITY: exact Creator memory cursor")?)?;
        if cursor>count{return Err("E_INTEGRITY: Creator memory cursor exceeds its durable observations".into());}if cursor==count{return Ok(());}
        let pin=operative::field(state,"experienceAnchor")?;Digest::from_str(pin)?;
        let envelope=operative::transactions::read_json_bounded(&work.root.join(format!("state-{pin}.json")),configuration["maximumStateBytes"].as_u64().ok_or("E_RESOURCE: Creator assignment anchor")?,b)?;
        b.charge(6_400_000,0)?;verify_statement(&self.trust,self.source.namespace(),"learning-cycle-state",&envelope["body"],&envelope["proof"])?;
        if digest("learning-cycle-envelope",&envelope,b)?!=pin||envelope["body"]["experienceAssignment"]!=state["experienceAssignment"]||envelope["body"]["sequence"]!=1{
            return Err("E_INTEGRITY: actual signed Creator pre-execution assignment anchor changed".into());
        }
        let event=state["experienceEvents"][cursor].clone();let retained=crate::native_program::value_bytes(&event,b.limits.memory_bytes,0)?.checked_mul(2).ok_or("E_LIMIT: actual Creator memory event")?;
        let _event=self.reserve_external(retained)?;
        // A failed append cannot spend the grant needed to save its pending
        // cursor/status. The actual immutable event is already checkpointed.
        let state_bound=configuration["maximumStateBytes"].as_u64().ok_or("E_RESOURCE: actual Creator memory checkpoint bound")?;
        let save_work=state_bound.checked_mul(4).and_then(|n|n.checked_add(6_500_000)).ok_or("E_LIMIT: memory-cursor checkpoint work")?;
        let save_output=state_bound.checked_add(8192).ok_or("E_LIMIT: memory-cursor checkpoint extent")?;
        let original=b.limits.clone();let mut append_limits=original.clone();
        let available_work=append_limits.work.checked_sub(save_work).filter(|n|*n>b.work);
        let available_output=append_limits.output_bytes.checked_sub(save_output).filter(|n|*n>b.output_bytes);
        let(Some(work_limit),Some(output_limit))=(available_work,available_output)else{
            state["experienceStatus"]=json!({"state":"durable-operational-memory-pending","remembered":cursor,"pending":count-cursor,
                "reason":"a subsequent grant is required for the actual memory append and its signed cursor checkpoint","activeProducerRevision":state["baseline"]});return Ok(());
        };
        append_limits.work=work_limit;append_limits.output_bytes=output_limit;b.limits=append_limits;
        let result=(||->Result<Value>{let(mut owner,_child)=self.creator_memory_child(b)?;
            let maximum=b.limits.memory_bytes;b.limits.memory_bytes=maximum.min(owner.available_memory()?);
            let appended=owner.append_creator_experience(&state["experienceAssignment"],&event,&envelope,b);b.limits.memory_bytes=maximum;appended
        })();b.limits=original;
        match result{
            Ok(receipt)=>{
                let remembered=receipt["published"]==true||receipt["status"]=="already-remembered";
                if remembered{state["experienceCursor"]=json!(cursor+1);}
                state["experienceStatus"]=json!({"state":if remembered{"remembered-operational-feedback"}else{"memory-publication-pending"},"remembered":state["experienceCursor"],
                    "pending":count.saturating_sub(if remembered{cursor+1}else{cursor}),"publication":receipt,"activeProducerRevision":state["baseline"],"activeProducerUnchanged":true,"independentAcceptance":false});
            },
            Err(error)=>{state["experienceStatus"]=json!({"state":"durable-operational-memory-pending","remembered":cursor,"pending":count-cursor,"reason":error.to_string(),
                "activeProducerRevision":state["baseline"],"independentAcceptance":false});}
        }Ok(())
    }
}

#[cfg(test)]mod future_creator_experience{
    use super::*;
    #[test]fn acquired_prepared_sample_can_retain_only_exact_consent_bearing_originals(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let sample="aa".repeat(32);let original="bb".repeat(32);let replaced="cc".repeat(32);
        let pin="dd".repeat(32);
        let mut state=json!({"request":{"acquisitionJob":"actual","expectedAcquisitionRequest":pin},
            "productionReceipt":{"acquisitionJob":"actual","requestDigest":pin},"sourceEvidence":[
                {"root":sample,"sha256":sample,"groups":["work"],"provenance":{"nativeAcquisition":{
                    "corpus":{"indexDigest":pin},"ordinal":0,"partition":"construction","groups":["work"],"sources":[sample,original]}}}]});
        let allowed=BTreeSet::from([original.as_str()]);
        assert!(validate_observed_originals(&state,&allowed,&json!([]),&mut b).is_ok());
        assert!(validate_observed_originals(&state,&allowed,&json!(["work"]),&mut b).is_err());
        state["sourceEvidence"][0]["provenance"]["nativeAcquisition"]["sources"][1]=json!(replaced);
        assert!(validate_observed_originals(&state,&allowed,&json!([]),&mut b).is_err());
    }
    #[test]fn protected_review_and_test_phases_never_enter_candidate_learning(){
        for phase in ["inspection","verification","succession","review","publication","registration"]{assert!(!learnable_phase(phase));}
        for phase in ["construction","fitting","assembly","materialization"]{assert!(learnable_phase(phase));}
    }
    #[test]fn review_projection_does_not_copy_sealed_cases_witnesses_or_truth(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let state=json!({"phase":"publication","candidate":{"namespace":"owner","revision":"candidate"},"review":{"witnesses":{"secret":{"truth":"must not enter learned memory"}}},
            "observations":[{"protected":"actual sealed input"}],"inspection":[{"value":"actual sealed target"}],"plan":{"tasks":[{"input":"sealed"}]}});
        let observed=snapshot(&state,"review",true,&mut b).unwrap();let encoded=serde_json::to_string(&observed).unwrap();
        assert!(!encoded.contains("must not enter"));assert!(!encoded.contains("actual sealed"));assert!(!encoded.contains("witnesses"));assert!(!encoded.contains("tasks"));
        assert_eq!(observed["independentObservationCount"],1);
    }
    #[test]fn operational_equivalence_removes_only_actual_memory_fields(){
        let original=json!({"payload":{"data":{"experienceJournal":{"count":1},"experiencePolicy":{"scope":"old"},"ownedMechanism":"actual-body"}}});
        let mut memory=original.clone();memory["payload"]["data"]["experienceJournal"]=json!({"count":2});assert_eq!(memory_profile(&original).unwrap(),memory_profile(&memory).unwrap());
        memory["payload"]["data"]["ownedMechanism"]=json!("changed-body");assert_ne!(memory_profile(&original).unwrap(),memory_profile(&memory).unwrap());
    }
    #[test]fn interrupted_capture_uses_its_original_counters_and_rejects_rebased_accounting(){
        let before=json!({"work":90,"readBytes":13,"outputBytes":5,"branches":2});
        let after=json!({"work":140,"readBytes":39,"outputBytes":16,"branches":5});let actual=counters(&before,&after).unwrap();
        assert_eq!(actual["work"],50);assert_eq!(actual["readBytes"],26);assert_eq!(actual["outputBytes"],11);assert_eq!(actual["branches"],3);
        let restarted=json!({"work":1,"readBytes":0,"outputBytes":0,"branches":0});assert!(counters(&before,&restarted).is_err());
    }
    #[test]fn source_renewal_changes_lifetime_without_expanding_native_authority(){
        let old=json!({"object":"actual-original","purpose":"source construction","bindings":{},"activeLease":"old","leases":[{"lease":{
            "id":"old","namespace":"source","revision":"original","caller":"creator","purpose":"source construction","operations":["query"],
            "selectors":[{"object":"actual-original","path":""}],"effects":[],"not_before":10,"expires":20,"cost":100,"retention":["local","export"],
            "delegate":false,"epoch":1,"parent":null,"issuer":"source"}}]});
        let mut next=old.clone();next["activeLease"]=json!("renewed");next["leases"][0]["lease"]["id"]=json!("renewed");next["leases"][0]["lease"]["expires"]=json!(40);
        assert!(renewable_clip(&old,&next).is_ok());let mut broadened=next.clone();broadened["leases"][0]["lease"]["selectors"][0]["object"]=json!("*");
        assert!(renewable_clip(&old,&broadened).is_err());next["leases"][0]["lease"]["epoch"]=json!(0);assert!(renewable_clip(&old,&next).is_err());
    }
    #[test]fn checkpoint_reserve_is_a_resource_admission_and_not_a_new_counter_grant(){
        let mut configuration=json!({"maximumStateBytes":1024,"experience":{"checkpointReserve":{"work":19_516_384,"readBytes":10240,"outputBytes":35840}}});
        assert_eq!(capture_reserve(&configuration).unwrap(),(19_516_384,10240,35840));
        configuration["experience"]["checkpointReserve"]["work"]=json!(19_516_383);assert!(capture_reserve(&configuration).is_err());
    }
    #[test]fn actual_pending_memory_keeps_a_published_job_advancing_until_its_cursor_is_durable(){
        let mut state=json!({"phase":"complete","experienceAssignment":{"publishMemory":true},"experienceEvents":[{},{}],"experienceCursor":1,
            "publication":{"published":true},"targetFile":{"hostView":true}});
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let result=super::super::summary(&state,&json!({}),&mut b).unwrap();assert_eq!(result["phase"],"memory-enrollment");
        assert_eq!(result["constructionPhase"],"complete");assert_eq!(result["pendingMemoryEpisodes"],1);assert!(result["outputs"].is_null());
        state["experienceCursor"]=json!(2);let result=super::super::summary(&state,&json!({}),&mut b).unwrap();assert_eq!(result["phase"],"complete");assert!(result["outputs"].is_array());
        state["experienceCursor"]=json!(3);assert!(pending(&state).is_err());
    }
    #[test]fn a_native_source_record_is_referenced_without_copying_its_original_payload(){
        let state=json!({"sourceEvidence":[{"root":"actual-record-pin","source":{"object":"retained-source"},
            "native":{"payload":{"text":"original library text must stay in its source"}}}]});
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);let rows=observed_sources(&state,&mut b).unwrap();
        assert_eq!(rows[0]["source"]["object"],"retained-source");assert_eq!(rows[0]["originalBytesRetained"],0);
        assert!(!serde_json::to_string(&rows).unwrap().contains("original library text"));assert!(rows[0]["nativeObservationDigest"].is_string());
    }
}
