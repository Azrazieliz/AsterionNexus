//! Actual original-media/native-evidence observation and operative full-file
//! generation. The same E09 owned modality observers and full-file providers
//! are consumed on native hosts; no captions or unexecuted records stand in
//! for perceived evidence or independently callable constructed mechanisms.
use super::*;
use sha2::{Digest as HashDigest,Sha256};
use std::io::{Read,Write};
#[path="native_creator_acquired_text.rs"]mod acquired_text;

pub(super) fn actual_source<'a>(configuration:&'a Value,id:&str,now:u64)->Result<&'a Value>{
    let source=configuration["evidence"].get(id).ok_or("E_PERMISSION: actual construction source not granted")?;
    if source["purposes"].as_array().is_none_or(|purposes|!purposes.iter().any(|purpose|purpose=="construct_owned_file"))||
        source["notBefore"].as_u64().is_none_or(|time|time>now)||source["expires"].as_u64().is_none_or(|time|time<=now)||
        source["rightsReceipt"].as_str().is_none_or(str::is_empty)||source["groups"].as_array().is_none_or(Vec::is_empty){
        return Err("E_PERMISSION: actual original source has no current bounded construction grant and provenance grouping".into());
    }
    let handle=&source["resource"];let owner=NamespaceId::from_str(operative::field(handle,"namespace")?)?;Digest::from_str(operative::field(handle,"revision")?)?;
    if SemanticId::from_str(operative::field(handle,"object")?)?.namespace!=owner||handle.as_object().is_none_or(|fields|
        fields.keys().any(|key|!matches!(key.as_str(),"namespace"|"revision"|"object"|"lease"|"lease_epoch"|"generation"|"selector"))){
        return Err("E_PERMISSION: actual construction evidence must be an exact native source capability".into());
    }Ok(source)
}
/// Reconstruct the scope from the signed job, never from an advance request.
pub(super) fn creator_evidence_grant_names(state:&Value)->Result<BTreeSet<&str>>{
    let mut names=state["request"]["evidence"].as_array().ok_or("E_INTEGRITY: frozen Creator evidence roster")?
        .iter().map(|name|name.as_str().ok_or_else(||"E_TYPE: actual Creator source grant selector".into()))
        .collect::<Result<BTreeSet<&str>>>()?;
    if let Some(bindings)=state["experienceAssignment"]["sourceBindings"].as_object(){
        names.extend(bindings.keys().map(String::as_str));
    }
    Ok(names)
}
fn creator_check_grants_at(configuration:&Value,state:&Value,now:u64,b:&mut Budget<'_>)->Result<()>{
    for name in creator_evidence_grant_names(state)?{
        b.branch()?;
        actual_source(configuration,name,now)?;
    }
    Ok(())
}

pub(super) fn creator_granted_evidence_root(source:&Value)->Result<&str>{
    let field=match source["kind"].as_str(){
        Some("original-media")=>"sha256",
        Some("native-record"|"retained-methodology-candidate")=>"digest",
        _=>return Err("E_EVIDENCE: actual original bytes or native records required".into()),
    };
    let root=operative::field(source,field)?;
    Digest::from_str(root)?;
    Ok(root)
}

fn creator_retain_evidence_root<'a>(source:&'a Value,roots:&mut BTreeSet<&'a str>)->Result<()>{
    if !roots.insert(creator_granted_evidence_root(source)?){
        return Err("E_EVIDENCE: byte-identical granted originals are not separate construction evidence".into());
    }
    Ok(())
}

// Direct construction has the same evidence boundary as corpus acquisition:
// compare independently withheld work provenance, not only caller-facing groups.
fn creator_construction_groups(source:&Value,protected:&[Value],b:&mut Budget<'_>)->Result<Vec<Value>>{
    let index=roster::protected(protected,b)?;
    creator_indexed_groups(source,&index,b)
}
fn creator_indexed_groups(source:&Value,protected:&BTreeSet<&str>,b:&mut Budget<'_>)->Result<Vec<Value>>{
    let declared=source["groups"].as_array().filter(|groups|!groups.is_empty())
        .ok_or("E_EVIDENCE: exact original construction groups")?;
    let provenance=&source["provenance"];
    if !provenance.is_null()&&!provenance.is_object(){
        return Err("E_EVIDENCE: exact original construction provenance".into());
    }
    let mut groups=Vec::new();let mut unique=BTreeSet::new();let mut residency=0u64;
    let mut insert=|value:&Value,b:&mut Budget<'_>|->Result<()>{
        let cohort=value.as_str().filter(|value|!value.is_empty()).ok_or("E_EVIDENCE: exact nonempty construction cohort")?;
        let size=u64::try_from(cohort.len())?;
        b.charge(size.div_ceil(16)+1,0)?;
        if protected.contains(cohort){
            return Err("E_EVIDENCE: native construction cannot consume an independently protected original or source work".into());
        }
        if !unique.contains(cohort){
            residency=size.checked_mul(3).and_then(|n|n.checked_add(160)).and_then(|n|residency.checked_add(n))
                .filter(|n|*n<=b.limits.memory_bytes/8).ok_or("E_RESOURCE_EXHAUSTED: exact original construction cohorts")?;
            unique.insert(cohort.to_owned());groups.push(value.clone());
        }
        Ok(())
    };
    for group in declared{insert(group,b)?;}
    for name in ["source_group","work_group","sourceWork"]{
        if let Some(value)=provenance.get(name).filter(|value|!value.is_null()){insert(value,b)?;}
    }
    let root=creator_granted_evidence_root(source)?;
    insert(&json!(format!("native-measurement-root:{root}")),b)?;
    Ok(groups)
}

fn creator_observation_source(actual:&Value,source:&Value,info:&Value,modality:&str)->Result<()>{
    let observed=&actual["source"];
    if observed["handle"]!=source["resource"]||observed["sha256"]!=info["sha256"]||
        observed["bytes"]!=info["size"]||observed["mime"]!=info["mime"]||observed["modality"]!=modality||
        observed["embeddedImage"]!=source["embeddedImage"]{
        return Err("E_INTEGRITY: owned source observation did not bind the exact granted original and projection".into());
    }
    Ok(())
}
/// The owned observer may normalize or summarize language. For written K02
/// only a byte-exact projection can be used as the signed authored source.
pub(in crate::native_session) fn creator_written_document(actual:&Value,info:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    if !matches!(info["mime"].as_str(),Some("text/plain"|"text/markdown")){return Ok(None);}
    let Some(rows)=actual["observations"].as_array() else {return Ok(None);};
    let size=info["size"].as_u64().ok_or("E_EVIDENCE: exact authored document extent")?;
    let mut matched=None;
    for (index,row) in rows.iter().enumerate(){
        b.branch()?;
        let source=&row["selection"];
        let Some(text)=source["text"].as_str() else {continue;};
        if size!=text.len()as u64||source["start"]!=0||source["units"]!="Unicode scalar positions" {continue;}
        b.charge(size.div_ceil(16)+1,0)?;
        if text.trim().is_empty()||source["end"].as_u64()!=Some(text.chars().count()as u64)||
            info["sha256"]!=format!("{:x}",Sha256::digest(text.as_bytes())){continue;}
        if matched.replace(index).is_some(){return Ok(None);}
    }
    Ok(matched.map(|index|json!({"schema":"asterion.authored-methodology-source/1","observation":index,
        "sha256":info["sha256"],"bytes":size,"mime":info["mime"],"encoding":"UTF-8","offsetUnit":"original-byte"})))
}

pub(in crate::native_session) fn creator_require_written_policy(request:&Value,native:&Value,observations:&Value,b:&mut Budget<'_>)->Result<()>{
    if request["derivative"]!="K02"||request["objective"]["goals"]["writtenMethodology"]!=true{return Ok(());}
    let mut matched=None;
    for row in observations.as_array().ok_or("E_EVIDENCE: exact written Methodology observations")?{
        b.branch()?;
        let source=&row["native"]["authoredWriting"];
        if source["schema"]!="asterion.authored-methodology-source/1"||
            row["native"]["epistemic"]!="inferred-from-observed-source"||
            row["native"]["perception"]["modality"]!="text"||source["sha256"]!=row["root"]{continue;}
        let index=source["observation"].as_u64().and_then(|i|usize::try_from(i).ok())
            .ok_or("E_INTEGRITY: exact authored document observation")?;
        let text=row["native"]["observations"].get(index).and_then(|o|o["selection"]["text"].as_str())
            .ok_or("E_INTEGRITY: exact authored document body")?;
        b.charge((text.len()as u64).div_ceil(16)+1,0)?;
        if matched.replace(text).is_some(){
            return Err("E_EVIDENCE: attach one authored Methodology document for this construction".into());
        }
    }
    let text=matched.ok_or("E_EVIDENCE: this construction requires the exact authored UTF-8 document")?;
    let policy=&native["data"]["methodology"]["writtenPolicy"];
    if policy["source"]!=text{
        return Err("E_INTEGRITY: the proposed Methodology did not bind the exact author document".into());
    }
    crate::knowledge_native::check_written_policy(policy,b)
}

fn creator_auto_groups_allowed(source:&Value,protected:&BTreeSet<&str>,b:&mut Budget<'_>)->Result<bool>{
    for group in creator_construction_groups(source,&[],b)?{
        if protected.contains(group.as_str().ok_or("E_EVIDENCE: actual construction source group")?){return Ok(false)}
    }
    Ok(true)
}

// An opt-in opening-host recipe names a bounded roster of already granted
// candidates per role. E09 determines the actual distinct eligible originals;
// this never obtains read/construction rights from metadata or changes scope.
fn creator_auto_selection<'a>(configuration:&'a Value, recipe:&'a Value, derivative:&str, now:u64,
    mut observable:impl FnMut(&Value,Option<&str>,&mut Budget<'_>)->Result<bool>, b:&mut Budget<'_>)->Result<Vec<&'a str>>{
    if recipe.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),"derivative"|"roles")))||
        recipe["derivative"]!=derivative{
        return Err("E_PERMISSION: automatic Creator evidence must be scoped to the exact target and derivative".into());
    }
    let capacity=roster::capacity(b);
    let roles=recipe["roles"].as_array().filter(|rows|!rows.is_empty()&&rows.len()<=capacity)
        .ok_or("E_RESOURCE: bounded automatic Creator evidence roles")?;
    let sources=configuration["evidence"].as_object().ok_or("E_PERMISSION: automatic Creator requires actual original grants")?;
    let protected=configuration["protectedGroups"].as_array().ok_or("E_PERMISSION: independent evidence groups must be explicit")?;
    let protected=roster::protected(protected,b)?;
    let mut membership=roles.len();
    let mut families=BTreeSet::new();
    let mut slots:Vec<usize>=Vec::new();
    let mut pools=Vec::new();
    let mut companion_by_candidate=BTreeMap::<&str,(&str,&str)>::new();
    let mut observed_companions=BTreeMap::<(&str,&str),bool>::new();
    let mut observed_primaries=BTreeMap::<&str,bool>::new();
    for rule in roles{
        b.branch()?;
        if rule.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),"role"|"kind"|"modality"|"count"|"candidates"))){
            return Err("E_SCHEMA: typed automatic Creator evidence role".into());
        }
        let role=operative::field(rule,"role")?;
        let kind=operative::field(rule,"kind")?;
        let modality=rule["modality"].as_str();
        if role.len()>128||role.chars().any(char::is_control)||!families.insert(role)||
            !matches!((kind,modality),("original-media",Some("image"|"audio"|"video"|"geometry"|"text"|"character-calibrated-original"))|
                ("native-record"|"retained-methodology-candidate",None))||
            (modality.is_none()&&!rule["modality"].is_null()){
            return Err("E_SCHEMA: distinct automatic Creator evidence role and actual source type required".into());
        }
        let count=rule["count"].as_u64().filter(|n|*n>0&&*n<=capacity as u64).ok_or("E_RESOURCE: live automatic evidence role grant")? as usize;
        if slots.len().saturating_add(count)>capacity{return Err("E_RESOURCE: finite automatic evidence selection extent".into());}
        let mut pool=BTreeMap::<&str,&str>::new();
        let candidates=rule["candidates"].as_array().filter(|rows|!rows.is_empty())
            .ok_or("E_RESOURCE: bounded existing grants per automatic evidence role")?;
        membership=membership.checked_add(candidates.len()).filter(|n|(*n as u64).saturating_mul(2048)<=b.limits.memory_bytes/16)
            .ok_or("E_RESOURCE_EXHAUSTED: complete automatic role-to-source index")?;
        for entry in candidates{
            b.branch()?;
            let candidate=entry.as_str().ok_or("E_SCHEMA: actual automatic evidence grant key")?;
            let declared=sources.get(candidate).ok_or("E_PERMISSION: automatic candidate is outside the opening evidence grant")?;
            if declared["kind"]!=kind||modality.is_some_and(|value|declared["modality"]!=value){continue;}
            if !creator_auto_rights(declared,now){continue;}
            let granted=actual_source(configuration,candidate,now)?;
            if !creator_auto_groups_allowed(granted,&protected,b)?{continue;}
            // Source availability is an observation of this exact grant, not
            // of a role label or another occurrence of the same original.
            let visible=match observed_primaries.entry(candidate){
                std::collections::btree_map::Entry::Occupied(prior)=>*prior.get(),
                std::collections::btree_map::Entry::Vacant(slot)=>*slot.insert(observable(granted,None,b)?),
            };
            if !visible{continue;}
            let root=creator_granted_evidence_root(granted)?;
            // A primary with a declared clock is eligible only together
            // with its exact live authorized companion. Test this before
            // collapsing aliases or assigning exclusive primary roots.
            if let Some(clock)=granted.get("clockEvidence"){
                if kind!="original-media"{return Err("E_TYPE: automatic companion requires actual original media".into());}
                let exact=operative::field(clock,"source")?;
                let pointer=operative::field(clock,"pointer")?;
                let Some(row)=sources.get(exact)else{continue;};
                if row["kind"]!="native-record"||row.get("clockEvidence").is_some()||!creator_auto_rights(row,now){continue;}
                let companion=actual_source(configuration,exact,now)?;
                let companion_root=creator_granted_evidence_root(companion)?;
                if root==companion_root||!creator_auto_groups_allowed(companion,&protected,b)?{continue;}
                let visible=match observed_companions.entry((exact,pointer)){
                    std::collections::btree_map::Entry::Occupied(prior)=>*prior.get(),
                    std::collections::btree_map::Entry::Vacant(slot)=>*slot.insert(observable(companion,Some(pointer),b)?),
                };
                if !visible{continue;}
                companion_by_candidate.insert(candidate,(companion_root,exact));
            }
            // Aliases may carry different provenance, but must never increase
            // the number of usable distinct original slots.
            let keep=pool.entry(root).or_insert(candidate);
            if candidate<*keep{*keep=candidate;}
        }
        if pool.len()<count{return Err(format!("E_EVIDENCE: insufficient authorized distinct originals for automatic role {role}").into());}
        slots.extend(std::iter::repeat(pools.len()).take(count));pools.push(pool);
    }
    // Assign distinct actual roots globally. An augmenting path preserves a
    // narrower later role instead of exhausting its only source on an earlier
    // broad role. This is eligibility matching, not grade or identity proof.
    let used=roster::matching(&slots,&pools,b)?;
    let mut selected:BTreeMap<&str,&str>=BTreeMap::new();
    let mut ordered=vec!["";slots.len()];
    for (root,slot) in used{
        let key=pools[slots[slot]][root];
        selected.insert(root,key);ordered[slot]=key;
    }
    // Container companion bindings are retained exactly, not converted into
    // an inferred schedule and not counted as another original slot.
    let companions=selected.values().filter_map(|key|companion_by_candidate.get(*key).copied()).collect::<Vec<_>>();
    for (root,key) in companions{
        match selected.entry(root){
            std::collections::btree_map::Entry::Vacant(slot)=>{slot.insert(key);ordered.push(key);},
            std::collections::btree_map::Entry::Occupied(slot) if *slot.get()==key=>{},
            _=>return Err("E_EVIDENCE: automatic clock binding conflicts with an original alias".into()),
        }
    }
    if selected.len()>capacity{return Err("E_RESOURCE: complete automatic evidence selection including companion clocks".into());}
    Ok(ordered)
}
fn creator_retained_methodology_allowed(configuration:&Value,request:&Value,source:&Value)->bool{
    request["derivative"]=="K01"&&request["mode"]=="original"&&configuration["retainedMethodologyGrant"]==true&&
        source["methodologyKind"]=="Character Creation"
}

fn creator_automatic_source_unavailable(error:&dyn std::error::Error)->bool{
    let code=error.to_string();
    ["E_PERMISSION","E_UNAVAILABLE","E_REVOKED","E_EXPIRED","E_STALE"].iter().any(|prefix|code.starts_with(prefix))
}

fn creator_auto_rights(source:&Value, now:u64)->bool{
    source["purposes"].as_array().is_some_and(|rows|rows.iter().any(|value|value=="construct_owned_file"))&&
        source["notBefore"].as_u64().is_some_and(|time|time<=now)&&source["expires"].as_u64().is_some_and(|time|time>now)&&
        source["rightsReceipt"].as_str().is_some_and(|text|!text.is_empty())
}

impl NativeSession{
    pub(super) fn creator_select_automatic_evidence(&self,configuration:&Value,target:&Value,request:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Vec<String>>{
        let operation=operative::field(request,"operation")?;
        let derivative=operative::field(request,"derivative")?;
        let profile=self.creator_profile(b)?;
        let data=&profile["payload"]["data"];
        if data["portableProviderOperations"][derivative].as_array().is_none_or(|rows|!rows.iter().any(|item|item==operation))||
            !self.source.reader.manifest().manifest.exports.contains_key(operation){
            return Err("E_PERMISSION: automatic evidence must serve this E09 revision's actual constructor".into());
        }
        let recipe=target["automaticEvidence"].get(operation).ok_or("E_PERMISSION: exact target has no automatic evidence recipe for this constructor")?;
        let now=self.creator_evidence_time()?;
        let observable=|source:&Value,clock:Option<&str>,b:&mut Budget<'_>|->Result<bool>{
            if source["kind"]=="retained-methodology-candidate"{
                if clock.is_some()||!creator_retained_methodology_allowed(configuration,request,source){return Ok(false);}
                // Only opening-host selected files are consulted. The
                // ordinary retained reader verifies the exact signed K02,
                // completed checkpoint, candidate index, realized native
                // artifact identities and live source-transfer permissions.
                // No provider is invoked to fabricate a missing candidate.
                let path=Path::new(operative::field(source,"sourceFile")?);
                let journal=Path::new(operative::field(&source["taskRuntime"],"journal")?);
                if !path.try_exists()?||!journal.try_exists()?{return Ok(false);}
                return match self.creator_methodology_evidence(configuration,request,source,b,cancel){
                    Ok((_evidence,_buffers))=>Ok(true),
                    Err(error) if creator_automatic_source_unavailable(error.as_ref())=>Ok(false),
                    Err(error)=>Err(error),
                };
            }
            let handle=&source["resource"];
            let (owner,revision)=(operative::field(handle,"namespace")?,operative::field(handle,"revision")?);
            if self.source_at(owner,revision).is_err(){return Ok(false);}
            let mut query=handle.clone();query["id"]=handle["object"].clone();
            let kind=operative::field(source,"kind")?;
            if kind=="native-record"{
                query["operation"]=json!("get");
                let actual=match self.query_metered(&query,b,cancel.clone()){
                    Ok(actual)=>actual,
                    Err(error) if creator_automatic_source_unavailable(error.as_ref())=>return Ok(false),
                    Err(error)=>return Err(error),
                };
                let Some(row)=actual["records"].as_array().filter(|rows|rows.len()==1).and_then(|rows|rows.first())
                    else{return Ok(false);};
                return Ok(actual["revision"]==revision&&source["digest"]==operative::digest("native-creator-evidence-record",row)?&&
                    clock.is_none_or(|pointer|row.pointer(pointer).is_some_and(|schedule|!schedule.is_null())));
            }
            if kind!="original-media"||clock.is_some(){return Ok(false);}
            if source["bytes"].as_u64().is_none_or(|bytes|bytes==0||bytes>configuration["maximumEvidenceBytes"].as_u64().unwrap_or(0)){
                return Ok(false);
            }
            let modality=source["modality"].as_str().unwrap_or("");
            if modality=="character-calibrated-original"{
                if derivative!="K01"||!matches!(source["mime"].as_str(),Some("application/json"|"image/png")){return Ok(false);}
            }else if !(modality=="text"&&source["observationOperation"].is_null()&&
                data["observationOperations"]["text"].as_array().is_none_or(|v|v.is_empty())&&self.creator_acquired_text_card(&profile,b)?.is_some()){
                let Some(enrollment)=data["observationOperations"][modality].as_array()else{return Ok(false);};
                let selected=source["observationOperation"].as_str().filter(|name|enrollment.iter().any(|entry|entry==*name))
                    .or_else(||if source["observationOperation"].is_null()&&enrollment.len()==1{enrollment[0].as_str()}else{None});
                if selected.is_none_or(|name|!self.source.reader.manifest().manifest.exports.contains_key(name)){return Ok(false);}
            }
            // Read only the pinned native descriptor. Actual perception/fitting
            // still occurs in Creator's independently checked construction stage.
            query["operation"]=json!("resourceInfo");
            let actual=if modality=="character-calibrated-original"{
                self.query_metered_retained(&query,b,cancel.clone(),"export")
            }else{self.query_metered(&query,b,cancel.clone())};
            let actual=match actual{
                Ok(actual)=>actual,
                Err(error) if creator_automatic_source_unavailable(error.as_ref())=>return Ok(false),
                Err(error)=>return Err(error),
            };
            let info=&actual["info"];
            if info["sha256"]!=source["sha256"]||info["size"]!=source["bytes"]||info["mime"]!=source["mime"]||
                info["size"].as_u64().is_none(){return Ok(false);}
            if modality=="character-calibrated-original"{
                match creator_calibrated_character_original(&profile,request,source,info,b){
                    Ok(())=>{},
                    Err(error) if creator_automatic_source_unavailable(error.as_ref())=>return Ok(false),
                    Err(error)=>return Err(error),
                }
            }
            Ok(true)
        };
        Ok(creator_auto_selection(configuration,recipe,derivative,now,observable,b)?.into_iter().map(str::to_owned).collect())
    }
}

fn safe_observations(value:&Value,remaining:&mut usize)->Result<()>{
    *remaining=remaining.checked_sub(1).ok_or("E_RESOURCE_EXHAUSTED: actual perception result tree")?;
    match value{
        Value::Object(fields)=>{
            if fields.get("claimsCanonicalTruth")==Some(&Value::Bool(true)){return Err("E_AUTHORITY: inferred observations cannot manufacture canonical truth".into());}
            for value in fields.values(){safe_observations(value,remaining)?;}
        },Value::Array(values)=>for value in values{safe_observations(value,remaining)?;},_=>{}
    }Ok(())
}

fn creator_calibrated_character_original(profile:&Value,request:&Value,source:&Value,info:&Value,b:&mut Budget<'_>)->Result<()>{
    let identity=operative::field(request,"identity")?;
    let allowed=profile["payload"]["data"]["characterMetricOriginalInputs"][identity].as_array()
        .ok_or("E_PERMISSION: calibrated Character source is outside the actual E09 enrollment")?;
    let mut matching=0usize;
    for row in allowed{
        b.charge(1,0)?;
        if row["sha256"]==source["sha256"]&&["namespace","revision","object"].into_iter()
            .all(|key|row["handle"][key]==source["resource"][key]){matching+=1;}
    }
    if request["derivative"]!="K01"||matching!=1||
        !matches!(info["mime"].as_str(),Some("application/json"|"image/png")){
        return Err("E_PERMISSION: calibrated Character source does not match one exact target, authorized resource and admitted digest".into());
    }
    Ok(())
}

fn import_acquired_spans(native:&mut Value,work:&Work,b:&mut Budget<'_>)->Result<()>{
    for descriptor in native["chunks"].as_array_mut().ok_or("E_TYPE: actual acquired full-file closure bytes")?{
        if let Some(path)=descriptor["path"].as_str(){
            if descriptor["hostMaterialized"]!=true||descriptor["kind"]!=ChunkKind::NATIVE.0||descriptor.get("offset").is_some_and(|offset|offset!=0){
                return Err("E_PERMISSION: acquired chunk did not originate in the authenticated native acquisition handoff".into());
            }
            let size=descriptor["length"].as_u64().filter(|size|*size<=b.limits.memory_bytes/32).ok_or("E_RESOURCE_EXHAUSTED: actual acquired handoff span")?;
            let hash=operative::field(descriptor,"expectedDigest")?;Digest::from_str(hash)?;
            let sha=operative::field(descriptor,"expectedSha256")?;Digest::from_str(sha)?;
            let mut input=std::fs::File::open(path)?;if input.metadata()?.len()!=size{return Err("E_STALE: native acquisition span extent changed".into());}
            b.charge(size.checked_mul(3).and_then(|value|value.checked_add(1)).ok_or("E_LIMIT: acquired handoff work")?,size+1)?;
            let mut bytes=Vec::new();bytes.try_reserve_exact(usize::try_from(size)?)?;(&mut input).take(size+1).read_to_end(&mut bytes)?;
            if bytes.len()as u64!=size||format!("{:x}",Sha256::digest(&bytes))!=sha||Digest::chunk(ChunkKind::NATIVE,&bytes).to_string()!=hash{
                return Err("E_INTEGRITY: actual acquired candidate span lost byte identity".into());
            }
            let destination=work.root.join(format!("candidate-span-{hash}"));
            if destination.exists(){let(actual,extent)=store::digest_file(&destination,size,b)?;if actual!=sha||extent!=size{return Err("E_INTEGRITY: resumed acquired span changed".into());}}
            else{work.admit_growth(size*2,b)?;input_store::retain_output(b,size)?;operative::durable::create_immutable(&destination,&bytes)?;}
            *descriptor=json!({"kind":ChunkKind::NATIVE.0,"acquisitionCandidateSpan":{"sha256":sha,"nativeDigest":hash,"bytes":size}});
        }else if descriptor.get("acquisitionSpan").is_some()||descriptor.get("acquisitionCandidateSpan").is_some(){
            return Err("E_PERMISSION: only host-verified numerical spans may enter native Creator staging".into());
        }
    }Ok(())
}

/// Bind the actual original native construction as immutable file evidence,
/// not just as a work-journal description. The normal native materializer
/// verifies the staged span and includes its digest in the signed evidence
/// roots. This stores provenance, not an independently validated K01 model.
fn retain_original_methodology_root(native:&mut Value,work:&Work,evidence:&Value,b:&mut Budget<'_>)->Result<()>{
    let source=&evidence["native"];let root=operative::field(evidence,"root")?;
    if source["schema"]!="asterion.retained-methodology-candidate/1"||operative::digest("native-retained-methodology-candidate",source)?!=root{
        return Err("E_INTEGRITY: retained original construction evidence digest differs".into());
    }
    let extent=crate::native_program::value_bytes(source,b.limits.memory_bytes,0)?;
    if extent.checked_mul(4).is_none_or(|n|n>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: exact original native evidence encoding".into());}
    b.charge(extent.div_ceil(8)+1,0)?;
    let bytes=cbor::encode(&native_value(source)?,Default::default())?;
    let size=bytes.len()as u64;
    if size==0||size>b.limits.memory_bytes/16{return Err("E_RESOURCE_EXHAUSTED: original evidence exceeds the existing bounded native chunk writer".into());}
    b.charge(size.checked_mul(3).ok_or("E_LIMIT: retained original evidence digest")?,0)?;
    let hash=Digest::chunk(ChunkKind::NATIVE,&bytes).to_string();let sha=format!("{:x}",Sha256::digest(&bytes));
    let path=work.root.join(format!("candidate-span-{hash}"));
    if path.exists(){
        if !std::fs::symlink_metadata(&path)?.file_type().is_file(){return Err("E_PERMISSION: retained original evidence must be an ordinary native span".into());}
        let(actual,length)=store::digest_file(&path,size,b)?;
        if actual!=sha||length!=size{return Err("E_INTEGRITY: retained original evidence span changed".into());}
    }else{
        work.admit_growth(size.checked_mul(2).ok_or("E_LIMIT: retained original evidence storage")?,b)?;
        input_store::retain_output(b,size)?;operative::durable::create_immutable(&path,&bytes)?;
    }
    let chunks=native["chunks"].as_array_mut().ok_or("E_TYPE: actual independent Character closure chunks")?;
    if !chunks.iter().any(|chunk|chunk["acquisitionCandidateSpan"]["nativeDigest"]==hash){
        chunks.push(json!({"kind":ChunkKind::NATIVE.0,"acquisitionCandidateSpan":{"sha256":sha,"nativeDigest":hash,"bytes":size}}));
    }
    if native.get("evidenceRoots").is_none(){native["evidenceRoots"]=json!([]);}
    let roots=native["evidenceRoots"].as_array_mut().ok_or("E_TYPE: actual independent native evidence roots")?;
    if !roots.iter().any(|value|value==&hash){roots.push(json!(hash));}
    Ok(())
}

/// The actual staged law, not its producer declaration, is bound to the
/// independently frozen observation plan before materialization. A missing
/// independent task cannot be bypassed by claiming successful induction.
fn induced_field<'a>(body:&'a Value,path:&str)->Result<&'a Value>{
    let mut node=body;
    for segment in path.strip_prefix('/').ok_or("E_INTEGRITY: discovered output pointer")?.split('/'){
        let key=segment.replace("~1","/").replace("~0","~");
        node=match node["op"].as_str(){
            Some("record")=>node["fields"].get(&key),
            Some("array")=>node["items"].get(key.parse::<usize>()?),
            _=>None,
        }.ok_or("E_INTEGRITY: assembled candidate omitted a discovered field")?;
    }
    Ok(node)
}
fn induction_requirements(native:&Value,state:&Value,b:&mut Budget<'_>)->Result<Value>{
    let derivative=&state["request"]["derivative"];
    use crate::native_program::mechanism_induction::{declaration,measurement_roots};
    let mut expected=BTreeMap::<String,BTreeSet<String>>::new();
    let mut expected_references=BTreeMap::<String,BTreeSet<String>>::new();
    for source in state["sourceEvidence"].as_array().into_iter().flatten(){
        b.charge(1,0)?;
        let Some(package)=declaration(source)?else{continue;};
        if &package["derivative"]!=derivative{continue;}
        let identity=operative::field(package,"mechanism")?;
        expected.entry(identity.into()).or_default().insert(operative::field(source,"root")?.into());
        expected_references.entry(identity.into()).or_default().extend(measurement_roots(package,b)?);
    }
    let declared=native["construction"]["inducedMechanisms"].as_array().map(Vec::as_slice).unwrap_or(&[]);
    if expected.is_empty()&&declared.is_empty(){return Ok(json!([]));}
    if !state["plan"]["obligations"].as_array().is_some_and(|v|v.iter().any(|key|key=="induced_mechanism_operativity")){
        return Err("E_PENDING: observed mechanism construction requires frozen independent operativity review".into());
    }
    if declared.len()!=expected.len(){return Err("E_EVIDENCE: actual induced mechanism coverage differs from granted observed scopes".into());}
    let mut requirements=Vec::new();
    let mut seen=BTreeSet::new();
    for law in declared{
        b.branch()?;let program=operative::field(law,"program")?;let mechanism=operative::field(law,"mechanism")?;
        let payload=&native["records"]["objects"][program]["payload"];
        let record=&native["records"]["mechanisms"][mechanism]["payload"];
        let witness=&payload["induction"];let identity=operative::field(witness,"mechanism")?;
        let roots=witness["sourceRoots"].as_array().ok_or("E_EVIDENCE: exact induced source roots")?.iter().map(|root|root.as_str().map(str::to_owned).ok_or("E_EVIDENCE: induced source root")).collect::<std::result::Result<BTreeSet<_>,_>>()?;
        if !seen.insert(identity)||expected.get(identity)!=Some(&roots)||witness!=&law["witness"]||
            witness["independentlyAccepted"]!=false||witness["canonicalWrite"]!=false||payload["schema"]!="asterion.program/1"||
            !payload["body"].is_object()||record["program"]!=program||record["nativeKernel"]!="native.program"||record["effects"]!=json!([])||
            witness["constructionReplays"].as_array().is_none_or(Vec::is_empty){
            return Err("E_INTEGRITY: induced law does not bind actual portable program, evidence and construction replay".into());
        }
        let references=expected_references.get(identity).ok_or("E_INTEGRITY: actual measured source declaration")?;
        if (!references.is_empty()||!witness["measurementSourceRoots"].is_null())&&witness["measurementSourceRoots"]!=json!(references){
            return Err("E_INTEGRITY: induced mechanism omitted or changed an original measurement source".into());
        }
        if !references.is_empty()&&witness["measurementBindings"].as_array().is_none_or(Vec::is_empty){
            return Err("E_EVIDENCE: extracted native measurements lack their actual source bindings".into());
        }
        let expanded=crate::native_program::mechanism_induction::expanded_induced_body(payload,b)?;
        let retained=&state["mechanismSearch"]["entries"][identity]["checkpoint"];
        if !retained.is_null(){
            if retained["state"]!="ready"||retained["sourceRoots"]!=json!(roots)||
                retained["measurementSourceRoots"]!=json!(references)||
                witness["searchCheckpointDigest"]!=operative::digest("native-mechanism-search-checkpoint/1",retained)?||
                witness["searchScope"]!=retained["scope"]{
                return Err("E_INTEGRITY: assembled mechanism does not bind the actual signed search frontier".into());
            }
            let rows=retained["completed"].as_array().ok_or("E_INTEGRITY: retained discovered fields")?;
            if witness["measurements"]!=json!(rows.iter().map(|row|&row["witness"]).collect::<Vec<_>>()){
                return Err("E_INTEGRITY: assembled law changed the retained search observations".into());
            }
            for row in rows{
                b.branch()?;
                if induced_field(&expanded,operative::field(row,"path")?)?!=&row["body"]{
                    return Err("E_INTEGRITY: actual emitted mechanism changed a discovered native term".into());
                }
            }
        }else if !witness["searchCheckpointDigest"].is_null(){
            return Err("E_INTEGRITY: constructed program names an unretained discovery checkpoint".into());
        }
        let exports=native["exports"].as_object().ok_or("E_INCOMPLETE: actual native exports")?;
        let tasks=super::verify::effective_plan(state)["tasks"].as_array().ok_or("E_EVALUATION: actual frozen independent tasks")?;
        let exercises=tasks.iter().filter(|task|task["independentMeasurement"].is_object()&&
            task["operation"].as_str().and_then(|op|exports.get(op)).is_some_and(|export|export["object"]==mechanism))
            .collect::<Vec<_>>();
        if exercises.is_empty(){return Err("E_PENDING: independently frozen measured exercise of the actual induced operation is required".into());}
        if state["qualificationProtocol"]==super::downstream::PROTOCOL&&(!exercises.iter().any(|task|task.get("downstream").is_some())||
            state["plan"]["obligations"].as_array().is_none_or(|rows|!rows.iter().any(|v|v=="downstream_mechanism_utility"))){
            return Err("E_PENDING: newly induced native operations need independently frozen actual consumer utility comparisons".into());
        }
        let scope=&witness["measurementScope"];
        if !scope["inputs"].is_array()||!scope["outputs"].is_array()||
            witness["constructionReplays"].as_array().is_none_or(|rows|rows.iter().any(|row|row["actualInputDigest"].as_str().is_none())){
            return Err("E_PENDING: re-induce historical law with the exact native measurement declaration and input commitments".into());
        }
        let construction_inputs=witness["constructionReplays"].as_array().unwrap().iter().map(|row|
            row["actualInputDigest"].clone()).collect::<Vec<_>>();
        let mut construction_groups=BTreeSet::<String>::new();
        if let Some(groups)=witness["sourceWorkPartitions"].as_object(){construction_groups.extend(groups.keys().cloned());}
        // A reused discovered term carries its complete original lineage.
        // An intermediate signed program is not an independent fresh source
        // family and must never launder exposed originals into qualification.
        let mut reused_originals=BTreeSet::new();
        if let Some(primitives)=witness["cumulativeBasis"]["sources"].as_array(){
            for primitive in primitives{
                b.branch()?;let root=operative::field(primitive,"root")?;
                let source=state["sourceEvidence"].as_array().into_iter().flatten().find(|row|row["root"]==root)
                    .ok_or("E_EVIDENCE: actual cumulative mechanism source was not retained")?;
                if source["epistemic"]!="retained-signed-native-source"||
                    operative::digest("native-creator-evidence-record",&source["native"])?!=root{
                    return Err("E_INTEGRITY: reused mechanism source differs from authenticated construction evidence".into());
                }
                let prior=&source["native"]["payload"];
                crate::native_program::mechanism_induction::expanded_induced_body(prior,b)?;
                let(originals,groups)=crate::native_program::mechanism_induction::reused_source_lineage(source,b)?;
                if primitive["expandedBodyDigest"]!=prior["induction"]["expandedBodyDigest"]||
                    primitive["priorSearchScope"]!=prior["induction"]["searchScope"]||
                    primitive["originalSourceClosure"]!=json!(originals)||primitive["sourceGroupClosure"]!=json!(groups){
                    return Err("E_INTEGRITY: cumulative induction altered transitive original provenance".into());
                }
                construction_groups.extend(groups);construction_groups.extend(originals.iter().map(|root|format!("native-measurement-root:{root}")));
                reused_originals.extend(originals);
            }
        }
        for source in state["sourceEvidence"].as_array().into_iter().flatten(){
            if let Some(groups)=source["groups"].as_array(){for group in groups{construction_groups.insert(group.as_str().ok_or("E_EVIDENCE: original lineage")?.to_owned());}}
        }
        for exercise in exercises{
            requirements.push(json!({"mechanism":mechanism,"program":program,"observationIdentity":identity,
                "operation":exercise["operation"],"task":exercise["id"],"sourceRoots":roots,"measurementSourceRoots":references,
                "constructionGroups":construction_groups,"constructionInputDigests":construction_inputs,
                "reusedOriginalSourceClosure":reused_originals,
                "measurementScope":scope,"independentMeasurement":exercise["independentMeasurement"]}));
        }
    }
    Ok(json!(requirements))
}

impl NativeSession{
    // One output field of one observed mechanism per ordinary signed Creator
    // activation. Only actual enrolled E09 computation proposes a law.
    // The host binds the immutable evidence and retains the returned prefix;
    // neither the RPC caller nor the construction decoder supplies a resume
    // program. Completed prefixes are not fitted again after interruption.
    fn creator_discover(&self,profile:&Value,constructor:&str,state:&mut Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Option<Value>>{
        use crate::native_program::mechanism_induction::{declaration,measurement_roots};
        let derivative=operative::field(&state["request"],"derivative")?.to_owned();
        let mut scopes=BTreeMap::<String,Value>::new();
        let mut declared_roots=BTreeMap::<String,BTreeSet<String>>::new();
        let mut referenced_roots=BTreeMap::<String,BTreeSet<String>>::new();
        for row in state["sourceEvidence"].as_array().ok_or("E_EVIDENCE: exact Creator discovery sources")?{
            b.charge(1,0)?;
            let Some(package)=declaration(row)?else{continue;};
            if package["derivative"]!=derivative{continue;}
            let identity=operative::field(package,"mechanism")?;
            let scope=json!({"contract":package["contract"],"inputs":package["inputs"],"outputs":package["outputs"]});
            if scopes.get(identity).is_some_and(|prior|prior!=&scope){return Err("E_EVIDENCE: conflicting mechanism observation declarations".into());}
            scopes.insert(identity.to_owned(),scope);
            declared_roots.entry(identity.to_owned()).or_default().insert(operative::field(row,"root")?.to_owned());
            referenced_roots.entry(identity.to_owned()).or_default().extend(measurement_roots(package,b)?);
        }
        if !scopes.is_empty()&&state["plan"]["obligations"].as_array().is_none_or(|rows|!rows.iter().any(|r|r=="induced_mechanism_operativity")){
            return Err("E_PENDING: discovered operative Knowledge requires a frozen independent review obligation".into());
        }
        let Some(operation)=profile["payload"]["data"]["mechanismDiscoveryOperation"].as_str()else{
            // Historical E09 packages retain their existing atomic behavior.
            // They do not gain resumability merely from a newer runtime.
            if referenced_roots.values().any(|roots|!roots.is_empty()){
                return Err("E_INCOMPLETE: original measurement extraction requires an enrolled E09 discovery compiler".into());
            }
            if !scopes.is_empty(){state["mechanismSearch"]=json!({"state":"legacy-atomic","sourceRevision":self.source.revision(),"entries":{}});}
            return Ok(Some(Value::Null));
        };
        let export=self.source.reader.manifest().manifest.exports.get(operation).ok_or("E_INCOMPLETE: actual E09 discovery export")?;
        if export.object.namespace.to_string()!=self.source.namespace(){return Err("E_AUTHORITY: discovery export must belong to this E09".into());}
        let mechanism=self.source.record("mechanisms",&export.object.to_string(),b)?.ok_or("E_INCOMPLETE: actual E09 discovery body")?;
        let contract:operative::contracts::Contract=serde_json::from_value(mechanism["payload"]["contract"].clone())?;
        if !contract.effects.is_empty()||!contract.inputs.contains_key("request")||!contract.outputs.contains_key("discovery"){
            return Err("E_PERMISSION: actual pure owned discovery contract required".into());
        }
        let constructor_export=self.source.reader.manifest().manifest.exports.get(constructor).ok_or("E_INCOMPLETE: actual full-file constructor")?;
        let constructor_record=self.source.record("mechanisms",&constructor_export.object.to_string(),b)?.ok_or("E_INCOMPLETE: actual full-file constructor body")?;
        if constructor_record["payload"]["contract"]["inputs"].get("inductionCheckpoints").is_none(){
            return Err("E_INCOMPLETE: actual full-file compiler does not consume its owned durable discovery continuation".into());
        }
        if scopes.is_empty(){return Ok(Some(json!({})));}
        if state["mechanismSearch"].is_null()||state["mechanismSearch"]["state"]=="legacy-atomic"{
            state["mechanismSearch"]=json!({"schema":"asterion.creator-mechanism-search/1","operation":operation,
                "sourceRevision":self.source.revision(),"state":"searching","entries":{},"mechanismCount":scopes.len()});
        }
        if state["mechanismSearch"]["sourceRevision"]!=self.source.revision()||state["mechanismSearch"]["operation"]!=operation||
            state["mechanismSearch"]["mechanismCount"]!=scopes.len(){
            return Err("E_REBASE_REQUIRED: actual E09 discovery producer or scope changed".into());
        }
        for (identity,scope) in &scopes{
            b.branch()?;
            let previous=state["mechanismSearch"]["entries"][identity]["checkpoint"].clone();
            if previous["state"]=="ready"{continue;}
            let roots=declared_roots.get(identity).ok_or("E_INTEGRITY: actual mechanism declaration roots")?;
            let references=referenced_roots.get(identity).ok_or("E_INTEGRITY: actual mechanism measurement roots")?;
            let mut selected=roots.union(references).cloned().collect::<BTreeSet<_>>();
            // Older embedded full-file compilers cannot consume this new
            // basis during finalization. Enroll only constructors whose
            // actual signed mechanism declares the matching implementation.
            if constructor_record["payload"]["cumulativeMechanismDiscovery"]==true{
                for source in state["sourceEvidence"].as_array().into_iter().flatten(){
                    if source["epistemic"]=="retained-signed-native-source"&&
                        source["native"]["payload"]["schema"]=="asterion.program/1"&&
                        source["native"]["payload"]["induction"]["schema"]=="asterion.induced-mechanism/1"{
                        selected.insert(operative::field(source,"root")?.to_owned());
                    }
                }
            }
            let evidence=state["sourceEvidence"].as_array().ok_or("E_EVIDENCE: mechanism discovery originals")?.iter()
                .filter(|row|row["root"].as_str().is_some_and(|root|selected.contains(root))).cloned().collect::<Vec<_>>();
            let actual=evidence.iter().map(|row|operative::field(row,"root").map(str::to_owned)).collect::<Result<BTreeSet<_>>>()?;
            if actual!=selected||actual.len()!=evidence.len(){return Err("E_EVIDENCE: original measured source roots are missing or duplicated".into());}
            let input=json!({"evidence":evidence,"mechanism":identity,"derivative":derivative,"contract":scope["contract"],
                "search":{"operation":"advance","checkpoint":previous}});
            let reserve=crate::native_program::value_bytes(&input,b.limits.memory_bytes,0)?.checked_mul(2).ok_or("E_LIMIT: actual discovery input retention")?;
            let _input=self.reserve_external(reserve)?;
            let result=self.invoke_metered(&json!({"operation":operation,"revision":self.source.revision(),
                "seed":state["request"]["seed"],"inputs":{"request":input}}),b,cancel.clone())?;
            self.check_output_retention(&result["dependencies"],"export",cancel)?;
            let discovery=&result["result"]["discovery"];let checkpoint=&discovery["checkpoint"];
            let count=scope["outputs"].as_array().ok_or("E_EVIDENCE: measured output fields")?.len();
            if discovery["schema"]!="asterion.mechanism-discovery-result/1"||discovery["canonicalWrite"]!=false||
                discovery["independentlyAccepted"]!=false||checkpoint["schema"]!="asterion.mechanism-search/1"||
                checkpoint["mechanism"]!=identity.as_str()||checkpoint["derivative"]!=derivative||checkpoint["sourceRoots"]!=json!(roots)||
                checkpoint["measurementSourceRoots"]!=json!(references)||
                checkpoint["fieldCount"]!=count||checkpoint["independentlyAccepted"]!=false||checkpoint["canonicalWrite"]!=false||
                !result["receipt"].is_object(){
                return Err("E_INTEGRITY: actual E09 discovery result changed its observed scope".into());
            }
            Digest::from_str(operative::field(checkpoint,"scope")?)?;
            let old=previous["completed"].as_array().map(Vec::as_slice).unwrap_or(&[]);
            let new=checkpoint["completed"].as_array().ok_or("E_INTEGRITY: actual discovery frontier")?;
            let failed=discovery["state"]=="unidentified";
            if (!previous.is_null()&&previous["scope"]!=checkpoint["scope"])||new.get(..old.len())!=Some(old)||
                new.len()!=old.len()+if failed{0}else{1}||new.len()>count||checkpoint["nextField"]!=new.len()||
                checkpoint["state"]!=if new.len()==count{"ready"}else{"searching"}||
                (!failed&&discovery["state"]!=checkpoint["state"]){
                return Err("E_INTEGRITY: actual discovery activation changed or skipped a retained field".into());
            }
            let prior_digest=if previous.is_null(){Value::Null}else{json!(operative::digest("native-mechanism-search-checkpoint/1",&previous)?)};
            let checkpoint_digest=operative::digest("native-mechanism-search-checkpoint/1",checkpoint)?;
            let mut receipt=json!({"mechanism":identity,"previousCheckpoint":prior_digest,"checkpoint":checkpoint_digest,
                "completedFields":new.len(),"outcome":discovery["state"],"invocation":result["receipt"],
                "resultDigest":operative::digest("native-creator-discovery-result",discovery)?});
            if !failed{
                if let Some(summary)=new.last().map(|row|&row["witness"]["segmentedResponse"]).filter(|v|v.is_object()){
                    receipt["segmentedResponse"]=json!({"splitFits":summary["splitFits"].as_u64(),
                        "fitAlternatives":summary["fitAlternatives"].as_u64(),"missingBranchCoverage":summary["missingBranchCoverage"].as_u64(),
                        "boundedEarly":summary["boundedEarly"].as_bool(),"trueBoundaryIdentified":false});
                }
            }
            let entries=state["mechanismSearch"]["entries"].as_object_mut().ok_or("E_INTEGRITY: durable discovery catalog")?;
            let entry=entries.entry(identity.clone()).or_insert_with(||json!({"receipts":[]}));
            entry["checkpoint"]=checkpoint.clone();
            entry["failure"]=discovery["failure"].clone();
            entry["receipts"].as_array_mut().ok_or("E_INTEGRITY: durable discovery receipts")?.push(receipt.clone());
            state["discoveryOperation"]=json!(operation);state["discoveryReceipt"]=receipt;
            if failed{
                state["mechanismSearch"]["state"]=json!("unidentified");
                state["phase"]=json!("rejected");
                state["pending"]=json!({"reason":"actual measured discovery did not identify this field; retain the completed frontier for evidence-guided revision",
                    "mechanism":identity,"failure":discovery["failure"],"checkpoint":checkpoint_digest,
                    "independentlyAccepted":false});
            }else{
                state["pending"]=json!({"reason":"resumable owned mechanism discovery","mechanism":identity,
                    "completedFields":new.len(),"fieldCount":count,"checkpoint":checkpoint_digest});
            }
            return Ok(None);
        }
        let mut checkpoints=serde_json::Map::new();
        for identity in scopes.keys(){
            let checkpoint=&state["mechanismSearch"]["entries"][identity]["checkpoint"];
            if checkpoint["state"]!="ready"{return Err("E_INTEGRITY: incomplete retained discovery frontier".into());}
            checkpoints.insert(identity.clone(),checkpoint.clone());
        }
        state["mechanismSearch"]["state"]=json!("ready");state["pending"]=Value::Null;
        Ok(Some(Value::Object(checkpoints)))
    }

    /// Original Character construction may be supplied by the actual durable
    /// K02 result, rather than perceived again from its raster export. The
    /// opening host grants the exact source task and its existing journal;
    /// the semantic request can only select that evidence by its granted key.
    fn creator_methodology_evidence(&self,configuration:&Value,request:&Value,source:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<(Value,RestoredBuffers)>{
        if !creator_retained_methodology_allowed(configuration,request,source){
            return Err("E_PERMISSION: original Character construction requires a separately granted Character Creation source".into());
        }
        let handle=&source["resource"];let selection=&source["selection"];
        if selection["namespace"]!=handle["namespace"]||selection["revision"]!=handle["revision"]||
            selection["task"].as_str().is_none_or(str::is_empty)||selection["checkpoint"].as_str().is_none_or(str::is_empty)||
            selection["stage"].as_u64().is_none()||selection["index"].as_u64().is_none(){
            return Err("E_SCOPE: the source grant must name an exact retained candidate checkpoint".into());
        }
        let runtime=&source["taskRuntime"];
        let mut task_runtime=json!({"journal":operative::field(runtime,"journal")?,"worker":operative::field(runtime,"worker")?,
            "resources":runtime["resources"],"taskGrant":false,"executionAuthorized":false});
        if let Some(policy)=runtime.get("schedulerPolicy"){task_runtime["schedulerPolicy"]=policy.clone();}
        let options=json!({"compute":false,"edit":false,"caller":operative::field(source,"taskCaller")?,
            "taskRuntime":task_runtime,"dependencies":source["dependencies"]});
        let (mut child,reservation)=self.creator_child(Path::new(operative::field(source,"sourceFile")?),
            operative::field(handle,"revision")?,configuration,b,Some(&options))?;
        let manifest=child.source.reader.manifest();
        if child.source.namespace()!=operative::field(handle,"namespace")?||manifest.manifest.profile!=Some(Profile::Knowledge(2))||
            manifest.manifest.exports.get("asterion.profile").map(|export|export.object.to_string()).as_deref()!=handle["object"].as_str(){
            return Err("E_AUTHORITY: retained Character Creation source is not the exact granted independent K02 profile".into());
        }
        let (mut evidence,buffers)=child.retained_methodology_source(selection,b,cancel.clone())?;
        if evidence["root"]!=source["digest"]||evidence["native"]["selection"]["index"]!=selection["index"]||
            evidence["native"]["selection"]["checkpoint"]!=selection["checkpoint"]{
            return Err("E_STALE: retained native candidate differs from the authorized construction source digest".into());
        }
        // This is an owned original design, not externally established
        // canonical fact. The producer's independent construction and review
        // must still decide how the available source maps to all K01 roles.
        evidence["source"]=handle.clone();evidence["provenance"]=source["provenance"].clone();
        evidence["rightsReceipt"]=source["rightsReceipt"].clone();evidence["groups"]=source["groups"].clone();
        evidence["epistemic"]=json!("retained-original-native-construction");
        evidence["uncertainty"]=json!([{"scope":"K01 operational completeness and independent identity evaluation","status":"pending"},
            {"scope":"unrepresented Character properties and independent source representations","status":"requires-actual-construction-or-explicit-missing-state"}]);
        // Keep the hashed native envelope immutable. The private resource
        // access state and asset names are transport metadata, not content.
        evidence["originalInventory"]=super::verify::original_inventory(&evidence["native"],b)?;
        evidence["artifactAccess"]=json!({"state":"authenticated-source-checkpoint","sourceBytesRetained":true,
            "transferredToCandidate":false,"assetNamePrefix":format!("retained-methodology:{}/",operative::field(&evidence,"root")?)});
        drop(child);drop(reservation);
        Ok((evidence,buffers))
    }
    pub(super) fn creator_evidence_time(&self)->Result<u64>{
        Ok(self.now.max(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs()))
    }

    pub(super) fn creator_check_evidence_grants(&self,configuration:&Value,state:&Value,b:&mut Budget<'_>)->Result<()>{
        creator_check_grants_at(configuration,state,self.creator_evidence_time()?,b)
    }

    fn creator_signed_record(&self,source:&Value,groups:Vec<Value>,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let handle=&source["resource"];let mut query=handle.clone();query["id"]=handle["object"].clone();query["operation"]=json!("get");
        let actual=self.query_metered(&query,b,cancel.clone())?;
        let record=&actual["records"].as_array().filter(|rows|rows.len()==1).ok_or("E_EVIDENCE: actual signed native evidence record")?[0];
        let digest=operative::digest_metered("native-creator-evidence-record",record,&mut |n|b.charge(n.div_ceil(32),0))?;
        if source["digest"]!=digest||actual["revision"]!=handle["revision"]{return Err("E_STALE: actual canonical/evidence source record changed".into());}
        Ok(json!({"root":digest,"sha256":digest,"native":record,"source":handle,"provenance":source["provenance"],"rightsReceipt":source["rightsReceipt"],
            "groups":groups,"epistemic":"retained-signed-native-source","claimsCanonicalTruth":false}))
    }

    /// The independent learning plan names exact existing records. Reuse the
    /// Creator's ordinary grant, lease, native readback and content check.
    /// No media fetch, observer execution or result promotion is performed.
    pub(in crate::native_session) fn creator_learning_measurements(&self,bindings:&Value,withheld:&BTreeSet<String>,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let configuration=self.creator_configuration()?;
        let mut protected=configuration["protectedGroups"].as_array().ok_or("E_PERMISSION: protected Creator groups must be explicit")?.clone();
        for group in withheld{
            b.branch()?;
            protected.push(json!(group));
            if let Some((_,value))=group.split_once(':'){protected.push(json!(value));}
            if let Some(digest)=group.strip_prefix("source:"){protected.push(json!(format!("native-measurement-root:{digest}")));}
        }
        let rows=bindings.as_array().filter(|rows|(2..=64).contains(&rows.len()))
            .ok_or("E_EVIDENCE: bounded exact signed learning measurement roster")?;
        let mut grants=BTreeSet::new();let mut roots=BTreeSet::new();let mut observed=Vec::new();
        let mut held=0u64;let mut reservations=Vec::new();
        for binding in rows{
            b.branch()?;
            let grant=operative::field(binding,"grant")?;
            let root=operative::field(binding,"root")?;
            if !binding.as_object().is_some_and(|fields|fields.len()==2)||!grants.insert(grant)||!roots.insert(root){
                return Err("E_EVIDENCE: repeated or malformed signed learning source binding".into());
            }
            let source=actual_source(&configuration,grant,self.creator_evidence_time()?)?;
            if source["kind"]!="native-record"||creator_granted_evidence_root(source)?!=root{
                return Err("E_EVIDENCE: grant is not the frozen exact retained native measurement record".into());
            }
            if source["resource"]["namespace"]==self.source.namespace(){
                return Err("E_EVALUATION: D17 measurement source must be independently owned, not authored by the candidate".into());
            }
            let groups=creator_construction_groups(source,&protected,b)?;
            let record=self.creator_signed_record(source,groups,b,cancel)?;
            let bytes=crate::native_program::value_bytes(&record,b.limits.memory_bytes,0)?;
            held=held.checked_add(bytes).filter(|n|*n<=b.limits.memory_bytes/8)
                .ok_or("E_RESOURCE_EXHAUSTED: signed learning measurement records")?;
            reservations.push(self.reserve_external(bytes)?);
            observed.push(record);
        }
        Ok(Value::Array(observed))
    }

    /// The original source observer authenticates actual bytes; the separate
    /// acquired interpretation head may then reason about those bytes. Older
    /// native editions without this signed role retain their raw evidence.
    fn creator_acquired_text_card(&self,profile:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
        let manifest=&self.source.reader.manifest().manifest;
        let operation="interpret/text";
        let Some(export)=manifest.exports.get(operation)else{return Ok(None)};
        // Both actual file-owned profile and production card must enroll the
        // same exact learned operation. An incoming evidence row cannot do so.
        if profile["payload"]["operations"][operation]!=export.object.to_string(){return Ok(None);}
        let Some(production)=profile["payload"]["content"]["executable.production"].as_array().filter(|v|v.len()==1).and_then(|v|v[0].as_str())else{return Ok(None)};
        let Some(card)=self.source.record("objects",production,b)?else{return Ok(None)};
        if card["type"]!="owned:production-interface"||card["payload"]["interpretationOperations"]["text"]!=operation{return Ok(None);}
        Ok(Some(card["payload"].clone()))
    }
    fn creator_acquired_text(&self,profile:&Value,native:&Value,root:&str,bytes:u64,route:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Option<Value>>{
        let operation="interpret/text";
        let Some(card)=self.creator_acquired_text_card(profile,b)?else{return Ok(None)};
        let capacity=usize::try_from(card["contextCapacity"].as_u64().ok_or("E_MODEL: acquired native text context capacity")?)?
            .checked_sub(2).filter(|v|*v>0).ok_or("E_MODEL: acquired native text byte context")?;
        let tokens=card["tokenCapacity"].as_u64().ok_or("E_MODEL: acquired native text decoder capacity")?;
        let Some(text)=acquired_text::exact_original(native,root,bytes,b)?else{return Ok(Some(json!({"schema":"nexus.creator-acquired-observation/1",
            "sourceSha256":root,"modality":"text","producerRevision":self.source.revision(),"windows":[],"independentlyAccepted":false,
            "claimsCanonicalTruth":false,"technicalState":"exact-original-text-not-available"})))};
        let schema=acquired_text::schema(tokens)?;
        // Optional interpretation must leave real work for actual knowledge
        // construction. The original source remains complete regardless.
        let work_end=b.work.checked_add(b.limits.work.saturating_sub(b.work)/3).ok_or("E_LIMIT: text interpretation work grant")?;
        let memory_end=b.limits.memory_bytes.min(self.available_memory()?).checked_div(8).unwrap_or(0);
        let mut rows=Vec::new();let mut held=0u64;let mut reservations=Vec::new();let mut attempted=0usize;let mut completed=0usize;let mut bridges_attempted=0usize;let mut bridges_completed=0usize;
        let mut stopped=false;
        // Only actual, metered learned output is admitted. Resource refusal
        // records a partial frontier; authority/integrity errors still fail.
        let mut execute=|window:acquired_text::Window<'_>,kind:&str,cross:Option<usize>,b:&mut Budget<'_>|->Result<Option<bool>>{
            b.check()?;if b.work>=work_end||held>=memory_end{return Ok(None)}
            let mut inputs=json!({"text":window.text,"value_schema":schema});
            if !route.is_null(){inputs["textSpecialistRoute"]=route.clone();}
            let query=json!({"operation":operation,"revision":self.source.revision(),"maximumWork":work_end-b.work,"inputs":inputs});
            let mut row=json!({"operation":operation,"scope":{"startByte":window.start,"endByte":window.end,"windowKind":kind,
                "leftBoundaryCandidate":window.left,"rightBoundaryCandidate":window.right,"crossesByteBoundary":cross},
                "inputSha256":operative::digest_metered("native-creator-text-interpretation-input/1",&inputs,&mut|n|b.charge(n,0))?});
            let output=match self.invoke_metered(&query,b,cancel.clone()){
                Ok(v)=>v,Err(error)=>{
                    b.check()?;let code=error.to_string();
                    if ["E_RESOURCE","E_BUDGET","E_LIMIT","E_UNAVAILABLE","E_TIMEOUT"].iter().any(|prefix|code.starts_with(prefix)){
                        row["complete"]=json!(false);row["technicalState"]=json!("acquired-observation-unavailable");
                        let extent=crate::native_program::value_bytes(&row,b.limits.memory_bytes,0)?;
                        if held.checked_add(extent).is_some_and(|n|n<=memory_end){reservations.push(self.reserve_external(extent)?);held+=extent;rows.push(row);}
                        return Ok(None);
                    }return Err(error)
                }
            };
            self.check_output_retention(&output["dependencies"],"export",cancel)?;
            if output["namespace"]!=self.source.namespace()||output["revision"]!=self.source.revision(){return Err("E_INTEGRITY: acquired text observer source revision changed".into())}
            let actual=&output["result"];crate::native_session::text_specialists::creator_receipt(route,actual)?;
            if !route.is_null(){row["textSpecialistExecution"]=actual["textSpecialistExecution"].clone();}
            let alternatives=match acquired_text::alternatives_with_grant(actual,window.text,b,work_end,memory_end.saturating_sub(held)){
                Ok(values)=>values,
                Err(error)if error.to_string().starts_with("E_RESOURCE")=>{
                    b.check()?;row["complete"]=json!(false);row["technicalState"]=json!("exact-literal-preparation-pending");
                    let extent=crate::native_program::value_bytes(&row,b.limits.memory_bytes,0)?;
                    if held.checked_add(extent).is_some_and(|n|n<=memory_end){reservations.push(self.reserve_external(extent)?);held+=extent;rows.push(row);}
                    return Ok(None)
                },Err(error)=>return Err(error)
            };
            let success=actual["complete"]==true&&alternatives.as_array().is_some_and(|a|!a.is_empty());
            row["outputSha256"]=json!(operative::digest_metered("native-creator-text-interpretation-output/1",actual,&mut|n|b.charge(n,0))?);
            row["complete"]=actual["complete"].clone();row["decodePolicy"]=actual["decode_policy"].clone();row["searchState"]=actual["bounded_search"]["reason"].clone();row["alternatives"]=alternatives;
            let extent=crate::native_program::value_bytes(&row,b.limits.memory_bytes,0)?;
            if held.checked_add(extent).is_none_or(|n|n>memory_end){return Ok(None)}
            reservations.push(self.reserve_external(extent)?);held+=extent;rows.push(row);Ok(Some(success))
        };
        for window in acquired_text::Windows::new(text,capacity){
            let window=match window{Ok(v)=>v,Err(_)=>{stopped=true;break}};
            match execute(window,"primary",None,b)?{Some(done)=>{attempted+=window.end-window.start;if done{completed+=window.end-window.start;}},None=>{stopped=true;break}}
        }
        if attempted==text.len()&&!stopped{
            let mut prior=None;
            for next in acquired_text::Windows::new(text,capacity){let next=next?;
                if let Some(previous)=prior{if let Some(window)=acquired_text::bridge(text,previous,next,capacity){
                    match execute(window,"boundary-bridge",Some(previous.end),b)?{Some(done)=>{bridges_attempted+=1;if done{bridges_completed+=1;}},None=>{stopped=true;break}}
                }}prior=Some(next);
            }
        }
        drop(execute);
        Ok(Some(json!({"schema":"nexus.creator-acquired-observation/1","sourceSha256":root,"producerRevision":self.source.revision(),"modality":"text",
            "independentlyAccepted":false,"claimsCanonicalTruth":false,"windows":rows,"sourceBytes":bytes,"attemptedBytes":attempted,"completedBytes":completed,
            "allBytesInterpreted":completed==text.len()&&completed>0,"bridgesAttempted":bridges_attempted,"bridgesCompleted":bridges_completed,"resourceDeferred":stopped})))
    }

    /// The standalone acquired E09 edition exports interpretation but may
    /// not contain a separate raw-media observation wrapper. For text only,
    /// the authorized native resource reader can project the entire original
    /// byte-exact UTF-8 literal before the acquired head interprets it.
    fn creator_exact_text_projection(&self,source:&Value,info:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let handle=&source["resource"];let size=info["size"].as_u64().ok_or("E_TYPE: actual original text extent")?;
        if size>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: exact original text residency".into())}
        let mut bytes=Vec::new();bytes.try_reserve_exact(usize::try_from(size)?)?;let _held=self.reserve_external(size)?;
        let mut query=handle.clone();query["id"]=handle["object"].clone();query["operation"]=json!("readResource");
        let mut at=0u64;let span=(b.limits.memory_bytes/512).clamp(1,1<<20);
        while at<size{
            b.check()?;
            if self.creator_evidence_time()?>=source["expires"].as_u64().ok_or("E_PERMISSION: current original text grant")?{return Err("E_REVOKED: original source text grant expired".into())}
            let end=size.min(at.checked_add(span).ok_or("E_LIMIT: text source byte range")?);
            query["start"]=json!(at);query["end"]=json!(end);
            let result=self.query_metered(&query,b,cancel.clone())?;
            if result["namespace"]!=handle["namespace"]||result["revision"]!=handle["revision"]||result["resource"]!=handle["object"]||
                result["sha256"]!=info["sha256"]||result["mime"]!=info["mime"]||result["start"]!=at||result["end"]!=end{return Err("E_INTEGRITY: exact authorized text resource byte range".into())}
            let raw=result["bytes"].get("nativeBytes").unwrap_or(&result["bytes"]);
            let chunk:Vec<u8>=serde_json::from_value(raw.clone())?;
            if chunk.len()as u64!=end-at{return Err("E_INTEGRITY: incomplete original text bytes".into())}
            b.charge(chunk.len()as u64,0)?;bytes.extend_from_slice(&chunk);at=end;
        }
        if bytes.len()as u64!=size||info["sha256"]!=format!("{:x}",Sha256::digest(&bytes)){return Err("E_INTEGRITY: actual original text SHA-256".into())}
        let text=String::from_utf8(bytes).map_err(|_|"E_INCOMPATIBLE: acquired native text observer requires exact UTF-8 original")?;
        let scalars=text.chars().count();
        Ok(json!({"observations":[{"selection":{"text":text,"start":0,"end":scalars,"units":"Unicode scalar positions"}}],
            "source":{"handle":handle,"sha256":info["sha256"],"bytes":size,"mime":info["mime"],"modality":"text"},
            "sourceBytesPreserved":true,"completeSourceCoverage":true,"canonicalWrite":false,"receiverAdaptation":false}))
    }

    pub(super) fn creator_evidence(&self,configuration:&Value,request:&Value,profile:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<(Value,Value)>{
        let names=request["evidence"].as_array().ok_or("E_RESOURCE: actual bounded construction evidence frontier")?;
        let requested=roster::granted(names,b)?;
        if request["mode"]=="reconstruction"&&names.is_empty(){return Err("E_EVIDENCE: reconstruction requires actual granted source evidence".into());}
        let protected=configuration["protectedGroups"].as_array().ok_or("E_PERMISSION: protected independent source groups must be explicit")?;
        let protected=roster::protected(protected,b)?;
        // Fail before invoking any observer: host aliases, copies and
        // repeated selection cannot inflate the construction frontier.
        let mut roots=BTreeSet::new();
        let now=||self.creator_evidence_time();
        for id in names{
            b.branch()?;let source=actual_source(configuration,id.as_str().ok_or("E_TYPE: actual source evidence key")?,now()?)?;
            creator_retain_evidence_root(source,&mut roots)?;
            creator_indexed_groups(source,&protected,b)?;
        }
        let mut observed=Vec::new();let mut media=serde_json::Map::new();let mut reservations=Vec::new();let mut retained=0u64;
        observed.try_reserve_exact(names.len())?;reservations.try_reserve_exact(names.len())?;
        for id in names{
            b.branch()?;let id=id.as_str().ok_or("E_TYPE: actual source evidence key")?;
            let source=actual_source(configuration,id,now()?)?;let handle=&source["resource"];
            let groups=creator_indexed_groups(source,&protected,b)?;
            let mut query=handle.clone();query["id"]=handle["object"].clone();
            let observation=if source["kind"]=="retained-methodology-candidate"{
                self.creator_methodology_evidence(configuration,request,source,b,cancel)?.0
            }else if source["kind"]=="native-record"{
                self.creator_signed_record(source,groups,b,cancel)?
            }else if source["kind"]=="original-media"{
                let modality=operative::field(source,"modality")?;
                query["operation"]=json!("resourceInfo");
                let actual=if modality=="character-calibrated-original"{
                    self.query_metered_retained(&query,b,cancel.clone(),"export")?
                }else{self.query_metered(&query,b,cancel.clone())?};
                let info=actual["info"].clone();
                if info["sha256"]!=source["sha256"]||info["size"]!=source["bytes"]||info["mime"]!=source["mime"]||
                    info["size"].as_u64().is_none_or(|size|size>configuration["maximumEvidenceBytes"].as_u64().unwrap_or(0)){
                    return Err("E_STALE: actual original source byte identity, type or extent differs from its grant".into());
                }
                if modality=="character-calibrated-original"{
                    // The K01 metric and direct RGB-D operators independently
                    // read/qualify these originals. Do not divert depth JSON
                    // through learned text interpretation or assert recognition
                    // of a camera image at byte admission.
                    creator_calibrated_character_original(profile,request,source,&info,b)?;
                    let name=format!("evidence:{}@{}/{}",operative::field(handle,"namespace")?,operative::field(handle,"revision")?,operative::field(handle,"object")?);
                    let descriptor=json!({"mime":info["mime"],"size":info["size"],"bytes":info["size"],"sha256":info["sha256"],"chunks":info["chunks"]});
                    media.insert(name.clone(),json!({"origin":"observed-input","state":"materialized-evidence","resource":handle,"descriptor":descriptor,
                        "evidence":[source["sha256"]],"lineage":{"rights":source["rightsReceipt"],"provenance":source["provenance"],
                            "sourceHash":source["sha256"],"canonicalAssetId":source["canonicalAssetId"]},"claimsCanonicalTruth":false}));
                    json!({"root":source["sha256"],"sha256":source["sha256"],"mime":source["mime"],"bytes":source["bytes"],"source":handle,
                        "groups":groups,"rightsReceipt":source["rightsReceipt"],"provenance":source["provenance"],
                        "native":{"observations":[],"nativeResource":{"name":name,"descriptor":descriptor,"source":handle},
                            "calibratedOriginalAdmission":"signed-K01-metric-input-descriptor-only",
                            "epistemic":"uninterpreted-calibrated-original","claimsCanonicalTruth":false}})
                }else if modality=="text"&&source["observationOperation"].is_null()&&
                    profile["payload"]["data"]["observationOperations"]["text"].as_array().is_none_or(|v|v.is_empty())&&
                    self.creator_acquired_text_card(profile,b)?.is_some(){
                    let projected=self.creator_exact_text_projection(source,&info,b,cancel)?;
                    safe_observations(&projected["observations"],&mut usize::try_from(b.limits.memory_bytes/128)?)?;
                    let name=format!("evidence:{}@{}/{}",operative::field(handle,"namespace")?,operative::field(handle,"revision")?,operative::field(handle,"object")?);
                    let descriptor=json!({"mime":info["mime"],"size":info["size"],"bytes":info["size"],"sha256":info["sha256"],"chunks":info["chunks"]});
                    media.insert(name.clone(),json!({"origin":"observed-input","state":"materialized-evidence","resource":handle,"descriptor":descriptor,
                        "evidence":[source["sha256"]],"lineage":{"rights":source["rightsReceipt"],"provenance":source["provenance"],"sourceHash":source["sha256"],"canonicalAssetId":source["canonicalAssetId"]},"claimsCanonicalTruth":false}));
                    let mut native=json!({"observations":projected["observations"],"source":projected["source"],"nativeResource":{"name":name,"descriptor":descriptor,"source":handle},
                        "perception":{"namespace":self.source.namespace(),"revision":self.source.revision(),"mode":"verified-original-byte-projection","modality":"text"},
                        "epistemic":"inferred-from-observed-source","claimsCanonicalTruth":false});
                    if request["derivative"]=="K02"{if let Some(authored)=creator_written_document(&projected,&info,b)?{native["authoredWriting"]=authored;}}
                    if let Some(learned)=self.creator_acquired_text(profile,&native,operative::field(&info,"sha256")?,info["size"].as_u64().unwrap(),&request["textSpecialistRoute"],b,cancel)?{native["learnedInterpretation"]=learned;}
                    json!({"root":source["sha256"],"sha256":source["sha256"],"mime":source["mime"],"bytes":source["bytes"],"source":handle,
                        "groups":groups,"rightsReceipt":source["rightsReceipt"],"provenance":source["provenance"],"native":native,
                        "uncertainty":[{"scope":"semantic perception of actual source","status":"requires-independent-verification"}]})
                }else{
                    if !matches!(modality,"image"|"audio"|"video"|"geometry"|"text"){return Err("E_TYPE: owned source observation modality".into());}
                    let enrolled=profile["payload"]["data"]["observationOperations"][modality].as_array().ok_or("E_INCOMPLETE: actual E09 owned modality observers")?;
                    let operation=if let Some(selected)=source["observationOperation"].as_str(){
                        if !enrolled.iter().any(|entry|entry==selected){return Err("E_PERMISSION: source observer is outside the actual E09 enrollment".into());}selected
                    }else{enrolled.as_slice().first().filter(|_|enrolled.len()==1).and_then(Value::as_str).ok_or("E_AMBIGUOUS: exact owned source observer capacity must be selected by the host evidence grant")?};
                    if !self.source.reader.manifest().manifest.exports.contains_key(operation){return Err("E_INCOMPLETE: actual E09 owned source observer is not callable".into());}
                    let mut roots=vec![source["sha256"].clone()];let mut schedule=Value::Null;
                    let mut observation_groups=groups;
                    let mut companion=Value::Null;
                    if let Some(clock)=source.get("clockEvidence"){
                        let clock_id=operative::field(clock,"source")?;
                        if !requested.contains(clock_id){return Err("E_PERMISSION: actual Ugoira frame clock was not included in the requested evidence scope".into());}
                        let clock_source=actual_source(configuration,clock_id,now()?)?;
                        let clock_groups=creator_indexed_groups(clock_source,&protected,b)?;
                        for group in &clock_groups{
                            b.branch()?;
                            if !observation_groups.contains(group){observation_groups.push(group.clone());}
                        }
                        let mut clock_query=clock_source["resource"].clone();clock_query["id"]=clock_query["object"].clone();clock_query["operation"]=json!("get");
                        let actual=self.query_metered(&clock_query,b,cancel.clone())?;
                        let row=actual["records"].as_array().filter(|rows|rows.len()==1).ok_or("E_EVIDENCE: actual immutable Ugoira frame clock")?[0].clone();
                        let digest=operative::digest("native-creator-evidence-record",&row)?;
                        if clock_source["kind"]!="native-record"||clock_source["digest"]!=digest||actual["revision"]!=clock_source["resource"]["revision"]{return Err("E_STALE: actual independent source clock binding changed".into());}
                        // The companion's exact digest cohort is already included.
                        companion=json!({"root":digest,"groups":clock_groups,"source":clock_source["resource"],"rightsReceipt":clock_source["rightsReceipt"]});
                        schedule=row.pointer(operative::field(clock,"pointer")?).ok_or("E_EVIDENCE: actual source frame clock selection")?.clone();roots.push(json!(digest));
                    }
                    let request=json!({"operation":operation,"revision":self.source.revision(),"seed":super::direct_experience::authored_seed(&request["seed"])? ,"inputs":{
                        "resource":handle,"objective":{"derivative":request["derivative"],"identity":request["identity"],"mode":request["mode"],"obligations":request["obligations"],"goals":request["objective"]["goals"]},
                        "evidence":roots,"seed":request["seed"],"revision":self.source.revision(),"deterministic":true,"track":source["track"],"schedule":schedule,"embeddedImage":source["embeddedImage"]}});
                    let output=self.invoke_metered(&request,b,cancel.clone())?;self.check_output_retention(&output["dependencies"],"export",cancel)?;
                    let actual=&output["result"];
                    if actual["state"]!="unaccepted-observations"||actual["sourceRevision"]!=self.source.revision()||actual["sourceBytesPreserved"]!=true||
                        actual["completeSourceCoverage"]!=true||actual["canonicalWrite"]!=false||actual["receiverAdaptation"]!=false{
                        return Err("E_INCOMPLETE: actual E09 perception did not cover and preserve its original source".into());
                    }
                    creator_observation_source(actual,source,&info,modality)?;
                    safe_observations(&actual["observations"],&mut usize::try_from(b.limits.memory_bytes/128)?)?;
                    let name=format!("evidence:{}@{}/{}",operative::field(handle,"namespace")?,operative::field(handle,"revision")?,operative::field(handle,"object")?);
                    let descriptor=json!({"mime":info["mime"],"size":info["size"],"bytes":info["size"],"sha256":info["sha256"],"chunks":info["chunks"]});
                    media.insert(name.clone(),json!({"origin":"observed-input","state":"materialized-evidence","resource":handle,"descriptor":descriptor,
                        "evidence":roots,"lineage":{"rights":source["rightsReceipt"],"provenance":source["provenance"],"sourceHash":source["sha256"],"canonicalAssetId":source["canonicalAssetId"]},"claimsCanonicalTruth":false}));
                    let mut row=json!({"root":source["sha256"],"sha256":source["sha256"],"mime":source["mime"],"bytes":source["bytes"],"groups":observation_groups,"rightsReceipt":source["rightsReceipt"],"provenance":source["provenance"],
                        "native":{"observations":actual["observations"],"source":actual["source"],"nativeResource":{"name":name,"descriptor":descriptor,"source":handle},
                        "perception":{"namespace":self.source.namespace(),"revision":self.source.revision(),"operation":operation,"mechanism":output["mechanism"],"modality":modality,"companionEvidence":companion,"seed":request["seed"],"receipt":output["receipt"]},"epistemic":"inferred-from-observed-source","claimsCanonicalTruth":false},
                        "uncertainty":[{"scope":"semantic perception of actual source","status":"requires-independent-verification"}]});
                    if modality=="text"{
                        if request["derivative"]=="K02"{if let Some(authored)=creator_written_document(actual,&info,b)?{row["native"]["authoredWriting"]=authored;}}
                        let digest=operative::field(&info,"sha256")?;let bytes=info["size"].as_u64().ok_or("E_INTEGRITY: exact native source extent")?;
                        if let Some(learned)=self.creator_acquired_text(profile,&row["native"],digest,bytes,&request["textSpecialistRoute"],b,cancel)?{row["native"]["learnedInterpretation"]=learned;}
                    }
                    row
                }
            }else{return Err("E_EVIDENCE: actual original bytes or native records required; descriptions are not source observations".into());};
            let mut bytes=crate::native_program::value_bytes(&observation,b.limits.memory_bytes,0)?;
            if source["kind"]=="original-media"{
                let name=operative::field(&observation["native"]["nativeResource"],"name")?;
                let entry=media.get(name).ok_or("E_INTEGRITY: missing observed original media descriptor")?;
                bytes=bytes.checked_add(crate::native_program::value_bytes(entry,b.limits.memory_bytes,0)?)
                    .and_then(|n|n.checked_add(1280+name.len()as u64)).ok_or("E_LIMIT: retained construction media")?;
            }
            retained=retained.checked_add(bytes).ok_or("E_LIMIT: retained construction observations")?;
            if retained>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: actual complete evidence context".into());}
            reservations.push(self.reserve_external(bytes)?);observed.push(observation);
        }
        self.creator_calibration_enrollment(configuration,request,&mut observed,b,cancel)?;
        Ok((Value::Array(observed),Value::Object(media)))
    }

    // Retain the actual constructor's mediated foreign call trace for a
    // clean successor trial. Registration/absence checks alone cannot tell
    // which optional callable sources were exercised by the held-out work.
    fn creator_successor_production_trace(&self,operation:&str,output:&Value,b:&mut Budget<'_>)->Result<Value>{
        let export=self.source.reader.manifest().manifest.exports.get(operation)
            .ok_or("E_INTEGRITY: exact signed held-out Creator export")?;
        let owner=self.source.namespace();let revision=self.source.revision();
        if output["namespace"]!=owner||output["revision"]!=revision||output["mechanism"]!=export.object.to_string()||
            output["validatedPure"]!=true||output["acquisitionGranted"]!=false||
            output["receipt"]["fuel"].as_u64().is_none_or(|fuel|fuel==0)||!output["receipt"]["hostWork"].is_u64(){
            return Err("E_EVIDENCE: clean held-out production requires an actual ordinary owned native call".into());
        }
        let rows=output["dependencies"].as_array().filter(|v|v.len()<=1024)
            .ok_or("E_EVIDENCE: actual bounded mediated constructor dependency trace")?;
        let trace_memory=(rows.len() as u64).checked_mul(1024).and_then(|n|n.checked_add(8192))
            .filter(|n|*n<=b.limits.memory_bytes/8).ok_or("E_RESOURCE_EXHAUSTED: bounded successor constructor trace")?;
        let _memory=self.reserve_external(trace_memory)?;
        let mut calls=Vec::new();calls.try_reserve_exact(rows.len())?;
        let mut seen=BTreeSet::new();
        for row in rows{
            b.branch()?;
            let namespace=operative::field(row,"namespace")?;let pin=operative::field(row,"revision")?;
            let caller=operative::field(row,"caller")?;let consumer=operative::field(row,"consumerRevision")?;
            NamespaceId::from_str(namespace)?;Digest::from_str(pin)?;
            NamespaceId::from_str(caller)?;Digest::from_str(consumer)?;
            let access=operative::field(row,"leaseOperation")?;
            if !matches!(access,"query"|"invoke"){
                return Err("E_PERMISSION: unexpected effect in clean held-out constructor trace".into());
            }
            let source=self.source_at(namespace,pin)?;let calling=self.source_at(caller,consumer)?;
            if calling.authority()!=AuthorityState::Authorized||matches!(calling.manifest().manifest.profile,Some(Profile::Executable(_)))&&
                (caller!=owner||consumer!=revision){
                return Err("E_EVIDENCE: unexpected calling authority in clean held-out constructor trace".into());
            }
            let profile=source.manifest().manifest.profile;
            if source.authority()!=AuthorityState::Authorized||matches!(profile,Some(Profile::Executable(_)))&&
                (namespace!=owner||pin!=revision)||access=="invoke"&&profile.is_none(){
                return Err("E_EVIDENCE: actual held-out constructor invoked or accessed foreign executable authority".into());
            }
            let role=row["operation"].as_str().filter(|value|!value.is_empty()&&value.len()<=256);
            if access=="invoke"&&role.is_none(){
                return Err("E_EVIDENCE: actual optional held-out invocation must identify its operation".into());
            }
            let call=json!({"namespace":namespace,"revision":pin,"profile":profile.map(|p|p.to_string()),
                "caller":caller,"consumerRevision":consumer,"access":access,"operation":role});
            let key=operative::digest("native-successor-production-call/1",&call)?;
            if seen.insert(key){calls.push(call);}
        }
        let receipt_extent=crate::native_program::value_bytes(&output["receipt"],b.limits.memory_bytes/8,0)?;
        b.charge(receipt_extent.checked_mul(4).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: exact constructor receipt digest work")?,0)?;
        let trace=json!({"schema":"asterion.native-successor-construction-trace/1","namespace":owner,"revision":revision,
            "operation":operation,"exportClosure":export.closure.to_string(),
            "receiptDigest":operative::digest("native-production-receipt",&output["receipt"])?,
            "foreignCalls":calls});
        let extent=crate::native_program::value_bytes(&trace,b.limits.memory_bytes/8,0)?;
        b.charge(extent.div_ceil(16)+1,0)?;Ok(trace)
    }

    pub(super) fn creator_source(&mut self,work:&Work,configuration:&Value,state:&mut Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        self.creator_capture_retained_voice(configuration,state,b,cancel)?;
        let request=state["request"].clone();let target=target(configuration,&request)?;let derivative=operative::field(&request,"derivative")?;
        let mut native=if let Some(job)=request["acquisitionJob"].as_str(){
            let outcome=self.corpus_acquisition(&json!({"operation":"candidate","job":job}),b,cancel.clone())?;
            if outcome["sourceRevision"]!=self.source.revision()||outcome["constructionObjective"]!=request["objective"]||outcome["derivative"]!=derivative||
                request["expectedAcquisitionRequest"].as_str().is_some_and(|expected|outcome["requestDigest"]!=expected)||
                outcome["acquisitionPerformed"]!=true||outcome["state"]!="unaccepted-native-closure"{
                return Err("E_STALE: actual native acquisition did not construct this exact approved objective".into());
            }
            let mut native=outcome["nativeCandidate"].clone();import_acquired_spans(&mut native,work,b)?;
            let evidence=&native["architectureAcquisition"]["sourceEvidence"];
            let fitting=&native["architectureAcquisition"]["reconstruction"];
            creator_require_written_policy(&request,&native,evidence,b)?;
            self.creator_reconstruction_consumed(&native,Some(fitting),evidence,b)?;
            Digest::from_str(operative::field(&outcome,"requestDigest")?)?;
            let mut receipt=json!({"acquisitionJob":job,"requestDigest":outcome["requestDigest"]});
            if let Some(pin)=outcome["e08LineageCommitment"].as_str(){
                Digest::from_str(pin)?;
                receipt["e08LineageCommitment"]=json!(pin);
            }
            // Publish the exact occurrence projection and its validated
            // handoff pin together in the next signed Creator checkpoint.
            state["productionReceipt"]=receipt;
            state["sourceEvidence"]=evidence.clone();state["fitting"]=fitting.clone();
            state["fittingReceipt"]=native["architectureAcquisition"]["reconstructionReceipt"].clone();
            native
        }else{
            let profile=self.creator_profile(b)?;let operation=operative::field(&request,"operation")?;
            if profile["payload"]["data"]["portableProviderOperations"][derivative].as_array().is_none_or(|operations|!operations.iter().any(|entry|entry==operation))||
                !self.source.reader.manifest().manifest.exports.contains_key(operation){
                return Err("E_INCOMPLETE: E09 does not own this derivative's actual full-file constructor".into());
            }
            if state["sourceEvidence"].is_null(){
                if state.get("textSpecialistRoute").is_none(){
                    state["textSpecialistRoute"]=if self.source.reader.manifest().manifest.dependencies.is_empty()&&self.creator_acquired_text_card(&profile,b)?.is_some(){
                        self.text_specialist_plan(&json!({"expected":self.source.revision()}),b)?["route"].clone()
                    }else{Value::Null};
                    // Journal the exact nonlegacy route before any learned
                    // interpretation. Restart cannot select a new subset.
                    if !state["textSpecialistRoute"].is_null(){return Ok(()); }
                }
                let mut routed=request.clone();if !state["textSpecialistRoute"].is_null(){
                    self.validate_text_specialist_route("E09",&state["textSpecialistRoute"],b)?;
                    routed["textSpecialistRoute"]=state["textSpecialistRoute"].clone();
                }
                let(observed,media)=self.creator_evidence(configuration,&routed,&profile,b,cancel)?;
                if state["plan"]["originalPreservation"]["selector"].is_null(){
                    if let Some(original)=observed.as_array().into_iter().flatten().find(|row|row["epistemic"]=="retained-original-native-construction"){
                        super::verify::check_original_exercise_inputs(&state["plan"],&original["native"],b)?;
                        state["originalSourceCoverage"]=super::verify::original_source_coverage(&original["native"],&state["plan"],b)?;
                    }
                }
                state["sourceEvidence"]=observed;state["mediaAssets"]=media;return Ok(());
            }
            if !self.creator_select_original_plan(configuration,state,b,cancel)?{return Ok(());}
            self.creator_attach_specialists(work,state,b,cancel)?;
            let Some(induction_checkpoints)=self.creator_discover(&profile,operation,state,b,cancel)?else{return Ok(());};
            self.creator_calibration_enrollment(configuration,&request,state["sourceEvidence"].as_array_mut().ok_or("E_EVIDENCE: actual reconstruction sources")?,b,cancel)?;
            let observed=state["sourceEvidence"].clone();
            let (media,original_assets)=self.creator_original_media(work,configuration,state,b,cancel)?;
            let mut inputs=json!({"evidence":observed,"objective":request["objective"],"seed":request["seed"],"revision":self.source.revision(),"deterministic":true,"mediaAssets":media,
                "acquiredAssets":{},"acquiredGraphs":{},"fittedKnowledge":state["fitting"].get("fittedKnowledge").cloned().unwrap_or(json!({})),
                "reconstruction":state.get("fitting").filter(|value|value.is_object()).cloned().unwrap_or(json!({})),
                "retainedVocalKnowledge":state["retainedVocalKnowledge"]});
            if !induction_checkpoints.is_null(){inputs["inductionCheckpoints"]=induction_checkpoints;}
            if !state["textSpecialistRoute"].is_null(){self.validate_text_specialist_route("E09",&state["textSpecialistRoute"],b)?;inputs["textSpecialistRoute"]=state["textSpecialistRoute"].clone();}
            let retained=crate::native_program::value_bytes(&inputs,b.limits.memory_bytes,0)?.checked_mul(2).ok_or("E_LIMIT: actual full-file constructor input retention")?;
            let _inputs=self.reserve_external(retained)?;let output=self.invoke_metered(&json!({"operation":operation,"revision":self.source.revision(),"inputs":inputs,"seed":super::direct_experience::authored_seed(&request["seed"])?}),b,cancel.clone())?;
            self.check_output_retention(&output["dependencies"],"export",cancel)?;
            crate::native_session::text_specialists::creator_receipt(&state["textSpecialistRoute"],&output["result"])?;
            if !state["textSpecialistRoute"].is_null(){state["textSpecialistExecution"]=output["result"]["textSpecialistExecution"].clone();}
            if output["result"]["sourceRevision"]!=self.source.revision()||output["result"]["state"]!="unaccepted-native-closure"||output["result"]["canonicalWrite"]!=false{
                return Err("E_INTEGRITY: actual E09 full-file generation changed its native producer or publication state".into());
            }
            let mut native=output["result"]["nativeCandidate"].clone();
            creator_require_written_policy(&request,&native,&observed,b)?;
            self.creator_reconstruction_consumed(&native,state.get("fitting"),&observed,b)?;
            // Retaining only a preview or a description is not promotion of
            // this original. Require actual compiler-selected resource
            // transfers for every available original representation.
            if observed.as_array().is_some_and(|rows|rows.iter().any(|row|row["epistemic"]=="retained-original-native-construction")){
                if native["evidence"]!=observed{return Err("E_INTEGRITY: independent Character constructor omitted its exact original native construction".into());}
                let emitted=native["assetTransfers"].as_array().ok_or("E_TYPE: actual original resource transfer coverage")?
                    .iter().filter_map(|asset|asset["name"].as_str()).collect::<BTreeSet<_>>();
                if original_assets.iter().any(|name|!emitted.contains(name.as_str())){
                    return Err("E_PENDING: actual K01 compiler must retain every selected original representation through its native resource bindings".into());
                }
            }
            self.copy_corpus_assets(work,&mut native,&media,b,cancel)?;
            let specialist_roots=self.creator_install_specialist_resources(work,state,&mut native,b,cancel)?;
            state["originalSpecialistExportRoots"]=specialist_roots;
            for row in observed.as_array().into_iter().flatten().filter(|row|row["epistemic"]=="retained-original-native-construction"){
                retain_original_methodology_root(&mut native,work,row,b)?;
            }
            if configuration["successorProductionTrace"]==true{
                state["successorProductionTrace"]=self.creator_successor_production_trace(operation,&output,b)?;
            }
            state["sourceEvidence"]=observed;state["productionReceipt"]=output["receipt"].clone();state["productionOperation"]=json!(operation);native
        };
        if native["namespace"]!=target["namespace"]||native["derivative"]!=derivative||native["portableClosure"]!=true||native["assetTransfers"].as_array().is_none_or(|rows|!rows.is_empty()){
            return Err("E_INCOMPLETE: actual complete independent derivative closure has not been materialized from its source assets".into());
        }
        let actual_retention=&state["retainedVocalKnowledge"];
        if actual_retention.as_object().is_some_and(|fields|!fields.is_empty())&&native["construction"]["retainedVocalKnowledge"]!=*actual_retention{
            return Err("E_PENDING: the actual full-file provider must bind the exact signed prior vocal closure before Character enrichment".into());
        }
        if native["construction"].get("retainedVocalKnowledge").is_some_and(|retained|retained!=actual_retention){
            return Err("E_INTEGRITY: a generated proposal cannot introduce or change historical vocal retention".into());
        }
        if native.get("evidenceRoots").is_none(){native["evidenceRoots"]=json!([]);}
        state["inductionRequirements"]=induction_requirements(&native,state,b)?;
        state["native"]=native;Ok(())
    }

    /// Reopen the exact selected original bytes through the existing private
    /// signed native input store. Never retain a transient session handle in
    /// the work checkpoint: a restarted specialist receives renewed handles
    /// for the same immutable artifacts.
    fn creator_original_media(&mut self,work:&Work,configuration:&Value,state:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<(Value,BTreeSet<String>)>{
        let request=&state["request"];let observed=&state["sourceEvidence"];
        let mut media=state["mediaAssets"].clone();
        let mut original_assets=BTreeSet::new();
        for id in request["evidence"].as_array().into_iter().flatten(){
            let source=actual_source(configuration,id.as_str().ok_or("E_TYPE: actual evidence key")?,self.creator_evidence_time()?)?;
            if source["kind"]!="retained-methodology-candidate"{continue;}
            let (current,buffers)=self.creator_methodology_evidence(configuration,request,source,b,cancel)?;
            if observed.as_array().is_none_or(|rows|!rows.iter().any(|row|row["root"]==current["root"]&&row["native"]==current["native"])){
                return Err("E_STALE: selected original native construction changed after the evidence phase".into());
            }
            let held=buffers.values().try_fold(0u64,|sum,buffer|->Result<u64>{
                sum.checked_add(buffer.resident_bytes()?).ok_or_else(||"E_LIMIT: retained original buffer descriptors".into())
            })?;
            let _buffers=self.reserve_external(held)?;
            let assets=self.retained_methodology_media(work,&current,&buffers,source,operative::field(state,"requestDigest")?,
                configuration["maximumEvidenceBytes"].as_u64().ok_or("E_RESOURCE: actual original representation extent")?,b,cancel)?;
            for(name,asset)in assets.as_object().ok_or("E_TYPE: retained original media catalog")?{
                if media.as_object_mut().ok_or("E_TYPE: actual original evidence media catalog")?.insert(name.clone(),asset.clone()).is_some(){
                    return Err("E_CONFLICT: original retained artifact identity collides with another source".into());
                }
                original_assets.insert(name.clone());
            }
        }

        Ok((media,original_assets))
    }

    pub(in crate::native_session) fn creator_fit(&mut self,work:&Work,configuration:&Value,state:&mut Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        if !self.creator_select_original_plan(configuration,state,b,cancel)?{return Ok(());}
        // Materialize the selected original before any specialist activation.
        // Assembly reuses the same immutable package and reconstructs its
        // live capabilities rather than relying on a previous session.
        let specialist_media=if configuration["originalSpecialists"].as_array().is_some_and(|routes|
            routes.iter().any(|route|route["bindings"].as_object().is_some_and(|bindings|
                bindings.values().any(|binding|binding["source"]=="original-resource")))){
            let (media,_)=self.creator_original_media(work,configuration,state,b,cancel)?;
            self.creator_specialist_media(configuration,state,&media,b)?
        }else{json!({})};
        if !self.creator_original_specialists(work,configuration,state,&specialist_media,b,cancel)?{return Ok(());}
        let request=state["request"].clone();let derivative=operative::field(&request,"derivative")?;let profile=self.creator_profile(b)?;
        let enrolled=profile["payload"]["data"]["nativeReconstructionOperations"][derivative].as_array();
        let requested=request["reconstructionOperation"].as_str();
        let portrait_fit=derivative=="E09"&&state["sourceEvidence"].as_array().into_iter().flatten().any(|row|
            row["native"]["type"]=="recognition:portrait-reference");
        // A successor with no portrait evidence must not be forced into
        // an unrelated calibration fit merely because the capability exists.
        if derivative=="E09"&&!portrait_fit&&requested.is_none(){state["phase"]=json!("assembly");return Ok(());}
        let operations=enrolled.into_iter().flatten().filter_map(Value::as_str).collect::<Vec<_>>();
        // Original construction can use already owned general competence.
        // Reconstruction must use any derivative's enrolled operational fit,
        // and a caller cannot invent a fitter outside this signed catalog.
        let operation=if let Some(requested)=requested{
            if !operations.contains(&requested){return Err("E_PERMISSION: requested reconstruction mechanism is not owned by this E09 revision".into());}Some(requested)
        }else if operations.len()==1{Some(operations[0])}
        else if operations.is_empty(){None}
        else{return Err("E_AMBIGUOUS: multiple actual reconstruction mechanisms require an explicit enrolled selection".into());};
        let needs_fit=request["mode"]=="reconstruction"&&matches!(derivative,"K01"|"K04"|"K05"|"K06"|"E06"|"E07"|"E08");
        if operation.is_none()&&(needs_fit||portrait_fit){return Err("E_INCOMPLETE: actual derivative-specific native reconstruction mechanism is not enrolled".into());}
        if request["mode"]=="original"&&request["evidence"].as_array().is_some_and(Vec::is_empty){state["phase"]=json!("assembly");return Ok(());}
        let Some(operation)=operation else{state["phase"]=json!("assembly");return Ok(());};
        // Re-open independently signed calibration evidence on every fit
        // continuation; a retained checkpoint cannot extend expired rights.
        self.creator_calibration_enrollment(configuration,&request,state["sourceEvidence"].as_array_mut().ok_or("E_EVIDENCE: actual reconstruction sources")?,b,cancel)?;
        state["fittingOperation"]=json!(operation);
        let output=self.invoke_metered(&json!({"operation":operation,"revision":self.source.revision(),"seed":super::direct_experience::authored_seed(&request["seed"])? ,"inputs":{
            "evidence":state["sourceEvidence"],"objective":request["objective"],"seed":request["seed"],"revision":self.source.revision()}}),b,cancel.clone())?;
        self.check_output_retention(&output["dependencies"],"export",cancel)?;let result=&output["result"];
        let expected_roots=state["sourceEvidence"].as_array().ok_or("E_EVIDENCE: actual reconstruction input scope")?.iter().map(|row|row["root"].clone()).collect::<Vec<_>>();
        if result["sourceRevision"]!=self.source.revision()||result["derivative"]!=derivative||result["evidence"]!=json!(expected_roots)||result["canonicalWrite"]!=false||result["acquisitionPerformed"]!=false{
            return Err("E_INTEGRITY: derivative reconstruction changed its native producer, target or canonical authority".into());
        }
        if result["state"]=="missing-independent-native-evidence"{
            state["fitting"]=result.clone();state["fittingReceipt"]=output["receipt"].clone();
            if (request["mode"]=="original"||derivative=="K03")&&!portrait_fit{
                // Theme may still construct from semantic scene evidence
                // when no independently measured relationship was available.
                // Keep missing empirical fit explicit and retain the existing
                // independent review; this cannot masquerade as extraction.
                state["phase"]=json!("assembly");
            }else{
                state["pending"]=json!({"reason":"actual derivative-specific reconstruction requires additional independent evidence","uncertainty":result["uncertainty"]});
                state["phase"]=json!("rejected");
            }
            return Ok(());
        }
        if derivative=="K01"&&result["state"]=="native-evidence-available-with-missing-vocal-knowledge"&&result["fittedKnowledge"].as_object().is_some_and(|fits|fits.is_empty()){
            state["fitting"]=result.clone();state["fittingReceipt"]=output["receipt"].clone();state["phase"]=json!("assembly");return Ok(());
        }
        if result["state"]!="fitted-unaccepted-native-knowledge"||result["fittedKnowledge"].as_object().is_none_or(|fits|fits.is_empty()){
            return Err("E_INCOMPLETE: native reconstruction returned no actual operative fitted knowledge".into());
        }
        let roots=actual_roots(&state["sourceEvidence"])?;
        for fit in result["fittedKnowledge"].as_object().ok_or("E_TYPE: actual fitted native records")?.values(){
            if fit["schema"]!="asterion.native-fitted-knowledge/1"||fit["derivative"]!=derivative||fit["independentlyAccepted"]!=false||
                fit["sourceScope"]["sourceRoots"].as_array().is_none_or(|values|values.is_empty()||values.iter().any(|root|root.as_str().is_none_or(|root|!roots.contains(root)))){
                return Err("E_EVIDENCE: fitted operative knowledge escapes actual observed evidence or claims unearned independent acceptance".into());
            }
        }
        state["fitting"]=result.clone();state["fittingReceipt"]=output["receipt"].clone();state["phase"]=json!("assembly");Ok(())
    }

    /// Validate the exact consumption proof emitted by the owned full-file
    /// compiler. Merely retaining a fit in a profile or an unused function is
    /// insufficient: each fit names an actual compiled mechanism or playable
    /// resource in this candidate's typed semantic tables.
    pub(in crate::native_session) fn creator_reconstruction_consumed(&self,native:&Value,reconstruction:Option<&Value>,evidence:&Value,b:&mut Budget<'_>)->Result<()>{
        let Some(result)=reconstruction.filter(|value|value.is_object()&&value.as_object().is_some_and(|fields|!fields.is_empty()))else{return Ok(());};
        let fits=result["fittedKnowledge"].as_object().ok_or("E_TYPE: actual independent reconstruction result")?;
        let binding=&native["construction"]["reconstruction"];
        if binding["fittedKnowledge"]!=result["fittedKnowledge"]||binding["sourceRevision"]!=self.source.revision()||binding["independentlyAccepted"]!=false||
            native["evidence"]!=*evidence||native["data"]["knowledgeReconstruction"]["state"]!=result["state"]{
            return Err("E_INTEGRITY: operative compiler did not retain the exact actual reconstruction result and source scope".into());
        }
        let mut used=BTreeSet::new();
        for usage in binding["uses"].as_array().ok_or("E_TYPE: actual compiled fitted mechanism usage")?{
            b.charge(1,0)?;let id=operative::field(usage,"mechanism")?;
            if native["records"]["mechanisms"].get(id).is_none(){return Err("E_INCOMPLETE: fitted knowledge usage does not name an actual candidate mechanism".into());}
            for name in usage["fits"].as_array().ok_or("E_TYPE: actual mechanism fit bindings")?{
                let name=name.as_str().ok_or("E_TYPE: exact operative fit identity")?;
                if !fits.contains_key(name){return Err("E_INTEGRITY: actual mechanism consumes an ungranted reconstruction fit".into());}used.insert(name.to_owned());
            }
        }
        let mut resources=BTreeSet::new();
        for usage in binding["resourceUses"].as_array().ok_or("E_TYPE: actual compiled fitted resource usage")?{
            b.charge(1,0)?;let name=operative::field(usage,"name")?;let id=operative::field(usage,"object")?;
            let resource=&native["records"]["objects"][id]["payload"];
            if resource["chunks"].as_array().is_none_or(Vec::is_empty)||resource["size"].as_u64().is_none_or(|size|size==0){return Err("E_INCOMPLETE: fitted playable resource is not an actual retained candidate asset".into());}
            resources.insert(name.to_owned());
        }
        for(name,fit)in fits{
            // The E09 research consumer must execute the fitted numerical
            // calibration through its actual reasoning export, not retain
            // an unused parameter or a differently calibrated policy.
            if native["derivative"]=="E09"&&fit["kind"]=="recognition-calibration"&&fit["target"]=="portrait"{
                let operation=operative::field(&native["data"]["researchOperations"],"reason")?;
                let mechanism_id=operative::field(&native["exports"][operation],"object")?;
                let mechanism=&native["records"]["mechanisms"][mechanism_id];
                let program_id=operative::field(&mechanism["payload"],"program")?;
                let program=&native["records"]["objects"][program_id]["payload"];
                if !binding["uses"].as_array().is_some_and(|rows|rows.iter().any(|row|row["mechanism"]==mechanism_id&&
                    row["fits"].as_array().is_some_and(|items|items.iter().any(|item|item==name))))||
                    native["data"]["researchPolicy"]["portraitCalibration"]!=fit["value"]||
                    program.pointer("/body/fields/plan/policy/value/portraitCalibration")!=Some(&fit["value"]){
                    return Err("E_INCOMPLETE: actual E09 research reasoning must consume the exact independently fitted portrait calibration".into());
                }
            }
            let samples=fit.get("resources").map(|value|value.as_array().ok_or("E_TYPE: actual fitted playable vocal samples")).transpose()?;
            if fit["kind"]=="vocal-samples"&&samples.is_none_or(Vec::is_empty){return Err("E_INCOMPLETE: sample-only fit has no actual playable source".into());}
            for sample in samples.into_iter().flatten(){
                if !resources.contains(&format!("{name}/{}",operative::field(sample,"name")?)){return Err("E_INCOMPLETE: actual observed vocal samples were not retained as playable native resources".into());}
            }
            if fit["kind"]!="vocal-samples"&&!used.contains(name){return Err("E_INCOMPLETE: fitted operative knowledge is not consumed by an actual compiled mechanism".into());}
        }
        Ok(())
    }
}

fn actual_roots(evidence:&Value)->Result<BTreeSet<String>>{
    let mut roots=BTreeSet::new();
    for row in evidence.as_array().ok_or("E_EVIDENCE: actual native reconstruction sources")?{
        roots.insert(operative::field(row,"root")?.to_owned());
        // These roots are emitted by the host's immutable corpus preparation,
        // not copied from an owned constructor's predicted reconstruction.
        if let Some(sources)=row["provenance"]["sources"].as_array(){for root in sources{
            roots.insert(root.as_str().ok_or("E_EVIDENCE: actual original corpus root")?.to_owned());
        }}
    }Ok(roots)
}

#[cfg(test)]mod future_source_scope{
    use super::*;
    #[test]fn calibrated_k01_originals_bind_exact_target_hash_resource_and_format(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let mut request=json!({"identity":"CH000123","derivative":"K01"});
        let handle=json!({"namespace":"observed","revision":"exact","object":"observed:rgbd"});
        let mut source=json!({"resource":handle,"sha256":"expected-original-sha"});
        let mut info=json!({"mime":"image/png"});
        let profile=json!({"payload":{"data":{"characterMetricOriginalInputs":{"CH000123":[
            {"handle":handle,"sha256":"expected-original-sha"}
        ]}}}});
        assert!(creator_calibrated_character_original(&profile,&request,&source,&info,&mut b).is_ok());
        source["resource"]["revision"]=json!("other");
        assert!(creator_calibrated_character_original(&profile,&request,&source,&info,&mut b).is_err());
        source["resource"]["revision"]=json!("exact");source["sha256"]=json!("other");
        assert!(creator_calibrated_character_original(&profile,&request,&source,&info,&mut b).is_err());
        source["sha256"]=json!("expected-original-sha");request["identity"]=json!("CH000124");
        assert!(creator_calibrated_character_original(&profile,&request,&source,&info,&mut b).is_err());
        request["identity"]=json!("CH000123");request["derivative"]=json!("E01");
        assert!(creator_calibrated_character_original(&profile,&request,&source,&info,&mut b).is_err());
        request["derivative"]=json!("K01");info["mime"]=json!("text/plain");
        assert!(creator_calibrated_character_original(&profile,&request,&source,&info,&mut b).is_err());
    }
    #[test]fn written_creator_requires_the_original_bytes_and_executable_policy()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let text="Largeur ≥ 45 mm.\r\n";
        let sha=format!("{:x}",Sha256::digest(text.as_bytes()));
        let info=json!({"sha256":sha,"size":text.len(),"mime":"text/plain"});
        let selection=json!({"text":text,"start":0,"end":text.chars().count(),"units":"Unicode scalar positions"});
        let original=json!({"observations":[{"selection":selection}]});
        let found=creator_written_document(&original,&info,&mut b)?.expect("exact text source");
        let mut edited=original.clone();
        edited["observations"][0]["selection"]["text"]=json!(text.replace('4',"5"));
        assert!(creator_written_document(&edited,&info,&mut b)?.is_none());
        let observations=json!([{"root":sha,"native":{"authoredWriting":found,
            "observations":original["observations"],"epistemic":"inferred-from-observed-source","perception":{"modality":"text"}}}]);
        let request=json!({"derivative":"K02","objective":{"goals":{"writtenMethodology":true}}});
        let mut candidate=json!({"data":{"methodology":{"writtenPolicy":{"source":text,
            "schema":"asterion.written-method-rules/1","rules":[{"id":"size","kind":"constraint",
            "span":{"startByte":0,"endByte":text.len()-2},"condition":{"from":"native","path":"/width","unit":"mm","value":45,"op":"ge"}}]}}}});
        creator_require_written_policy(&request,&candidate,&observations,&mut b)?;
        candidate["data"]["methodology"]["writtenPolicy"]["source"]=json!(text.trim_end());
        assert!(creator_require_written_policy(&request,&candidate,&observations,&mut b).is_err());
        Ok(())
    }

    #[test]fn automatic_retained_methodology_uses_the_same_operative_k01_promotion_gate(){
        let configuration=json!({"retainedMethodologyGrant":true});
        let mut request=json!({"derivative":"K01","mode":"original"});
        let mut source=json!({"methodologyKind":"Character Creation"});
        assert!(creator_retained_methodology_allowed(&configuration,&request,&source));
        assert!(!creator_retained_methodology_allowed(&json!({}),&request,&source));
        request["mode"]=json!("reconstruction");
        assert!(!creator_retained_methodology_allowed(&configuration,&request,&source));
        request["mode"]=json!("original");request["derivative"]=json!("K02");
        assert!(!creator_retained_methodology_allowed(&configuration,&request,&source));
        request["derivative"]=json!("K01");source["methodologyKind"]=json!("Theme Creation");
        assert!(!creator_retained_methodology_allowed(&configuration,&request,&source));
    }
    #[test]fn unavailable_preferred_retained_methodology_does_not_hide_an_alternate(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let owner=NamespaceId::mint().unwrap();
        let make=|part:&str,work:&str|json!({"kind":"retained-methodology-candidate","methodologyKind":"Character Creation",
            "digest":part.repeat(32),"resource":{"namespace":owner.to_string(),"revision":"01".repeat(32),
                "object":SemanticId::mint(owner).unwrap().to_string()},
            "groups":[work],"provenance":{"sourceWork":work},"rightsReceipt":"owner-test-grant",
            "purposes":["construct_owned_file"],"notBefore":0,"expires":20});
        let configuration=json!({"protectedGroups":[],"evidence":{"earlier":make("01","one"),"live":make("02","two")}});
        let recipe=json!({"derivative":"K01","roles":[
            {"role":"new-design","count":1,"kind":"retained-methodology-candidate","candidates":["earlier","live"]}]});
        let mut read=0;
        assert_eq!(creator_auto_selection(&configuration,&recipe,"K01",5,|source,clock,_|{
            assert!(clock.is_none());read+=1;Ok(source["digest"]=="02".repeat(32))
        },&mut b).unwrap(),["live"]);
        assert_eq!(read,2);
    }
    #[test]fn original_aliases_and_protected_work_cannot_inflate_construction_evidence(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let root="ab".repeat(32);
        let original=json!({"kind":"original-media","sha256":root,"groups":["open"],
            "provenance":{"sourceWork":"independent-held-out","source_group":"actual-source"}});
        assert!(creator_construction_groups(&original,&[json!("independent-held-out")],&mut b).is_err());
        assert!(creator_construction_groups(&original,&[json!(format!("native-measurement-root:{root}"))],&mut b).is_err());
        let groups=creator_construction_groups(&original,&[],&mut b).unwrap();
        assert!(groups.contains(&json!("actual-source")));
        assert!(groups.contains(&json!(format!("native-measurement-root:{root}"))));
        let other=json!({"kind":"original-media","sha256":root,"groups":["renamed-copy"]});
        let mut roots=BTreeSet::new();
        assert!(creator_retain_evidence_root(&original,&mut roots).is_ok());
        assert!(creator_retain_evidence_root(&other,&mut roots).is_err());
    }
    #[test]fn automatic_evidence_fills_intersecting_roles_without_crossing_grants_or_partitions(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let owner=NamespaceId::mint().unwrap();
        let object=SemanticId::mint(owner).unwrap().to_string();
        let make=|digest:&str,work:&str|json!({"kind":"original-media","modality":"text","sha256":digest.repeat(32),
            "resource":{"namespace":owner.to_string(),"revision":"01".repeat(32),"object":object},
            "groups":["allowed"],"provenance":{"sourceWork":work},"rightsReceipt":"owner-test-grant",
            "purposes":["construct_owned_file"],"notBefore":0,"expires":20});
        let configuration=json!({"protectedGroups":["held-out"],"evidence":{
            "alpha":make("ab","one"),"alias":make("ab","one"),"beta":make("cd","two"),"held":make("ff","held-out")
        }});
        let mut recipe=json!({"derivative":"E07","roles":[
            {"role":"general-text","count":1,"kind":"original-media","modality":"text","candidates":["alpha","beta","held"]},
            {"role":"specific-source","count":1,"kind":"original-media","modality":"text","candidates":["alias"]}
        ]});
        assert_eq!(creator_auto_selection(&configuration,&recipe,"E07",5,|_,_,_|Ok(true),&mut b).unwrap(),["beta","alias"]);
        assert!(creator_auto_selection(&configuration,&recipe,"E07",20,|_,_,_|Ok(true),&mut b).is_err());
        recipe["roles"][0]["candidates"]=json!(["alpha","held"]);
        assert!(creator_auto_selection(&configuration,&recipe,"E07",5,|_,_,_|Ok(true),&mut b).is_err());
        recipe["roles"][0]["candidates"]=json!(["not-granted"]);
        assert!(creator_auto_selection(&configuration,&recipe,"E07",5,|_,_,_|Ok(true),&mut b).is_err());
    }
    #[test]fn automatic_creator_fills_calibrated_roles_from_live_exact_primaries_once(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let owner=NamespaceId::mint().unwrap();
        let make=|hash:&str|json!({"kind":"original-media","modality":"character-calibrated-original","sha256":hash.repeat(32),
            "resource":{"namespace":owner.to_string(),"revision":"01".repeat(32),"object":SemanticId::mint(owner).unwrap().to_string()},
            "groups":["allowed"],"rightsReceipt":"calibrated-grant","purposes":["construct_owned_file"],"notBefore":0,"expires":20});
        let configuration=json!({"protectedGroups":[],"evidence":{"stale":make("01"),"front":make("02"),"side":make("03")}});
        let recipe=json!({"derivative":"K01","roles":[
            {"role":"front","count":1,"kind":"original-media","modality":"character-calibrated-original","candidates":["stale","front"]},
            {"role":"side","count":1,"kind":"original-media","modality":"character-calibrated-original","candidates":["stale","side"]}]});
        let mut reads=0;
        let result=creator_auto_selection(&configuration,&recipe,"K01",5,|source,clock,_|{
            assert!(clock.is_none());reads+=1;Ok(source["sha256"]!="01".repeat(32))
        },&mut b).unwrap();
        assert_eq!(result,["front","side"]);assert_eq!(reads,3);
    }
    #[test]fn automatic_creator_can_select_an_exact_alternate_companion_for_the_same_original(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let owner=NamespaceId::mint().unwrap();
        let resource=|object:SemanticId|json!({"namespace":owner.to_string(),"revision":"01".repeat(32),"object":object.to_string()});
        let original=SemanticId::mint(owner).unwrap();
        let make=|clock:&str|json!({"kind":"original-media","modality":"video","sha256":"ab".repeat(32),
            "resource":resource(original),"groups":["allowed"],"rightsReceipt":"original-grant","purposes":["construct_owned_file"],
            "notBefore":0,"expires":20,"clockEvidence":{"source":clock,"pointer":"/payload/clock"}});
        let companion=|hash:&str,group:&str,expiry:u64|json!({"kind":"native-record","digest":hash.repeat(32),
            "resource":resource(SemanticId::mint(owner).unwrap()),"groups":[group],"rightsReceipt":"clock-grant",
            "purposes":["construct_owned_file"],"notBefore":0,"expires":expiry});
        let configuration=json!({"protectedGroups":["held-out"],"evidence":{
            "a-expired":make("expired"),"b-protected":make("held"),"c-unmounted":make("unmounted"),"d-exact":make("valid"),
            "expired":companion("dc","allowed",4),"held":companion("de","held-out",20),
            "unmounted":companion("ef","allowed",20),"valid":companion("fa","allowed",20)}});
        let recipe=json!({"derivative":"E04","roles":[{"role":"motion","count":1,"kind":"original-media","modality":"video",
            "candidates":["a-expired","b-protected","c-unmounted","d-exact"]}]});
        let visible=|source:&Value,clock:Option<&str>,_:&mut Budget<'_>|->Result<bool>{
            if let Some(pointer)=clock{assert_eq!(pointer,"/payload/clock");return Ok(source["digest"]=="fa".repeat(32));}
            Ok(true)
        };
        assert_eq!(creator_auto_selection(&configuration,&recipe,"E04",5,visible,&mut b).unwrap(),["d-exact","valid"]);
    }
    #[test]fn durable_effect_checks_expiry_and_exact_assigned_source_roster(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let owner=NamespaceId::mint().unwrap();
        let source=json!({"kind":"original-media","sha256":"ab".repeat(32),
            "resource":{"namespace":owner.to_string(),"revision":"01".repeat(32),"object":SemanticId::mint(owner).unwrap().to_string()},
            "groups":["allowed"],"rightsReceipt":"owner-test-grant","purposes":["construct_owned_file"],
            "notBefore":10,"expires":20});
        let mut configuration=json!({"evidence":{"direct":source,"assigned":source}});
        let state=json!({"request":{"evidence":["direct"]},"experienceAssignment":{"sourceBindings":{"assigned":{}}}});
        assert!(creator_check_grants_at(&configuration,&state,9,&mut b).is_err());
        assert!(creator_check_grants_at(&configuration,&state,19,&mut b).is_ok());
        assert!(creator_check_grants_at(&configuration,&state,20,&mut b).is_err());
        configuration["evidence"]["direct"]["expires"]=json!(30);
        assert!(creator_check_grants_at(&configuration,&state,20,&mut b).is_err());
        configuration["evidence"]["assigned"]["expires"]=json!(30);
        assert!(creator_check_grants_at(&configuration,&state,20,&mut b).is_ok());
    }
    #[test]fn original_observer_cannot_replace_the_granted_raw_source(){
        let source=json!({"resource":{"object":"actual"},"embeddedImage":2});
        let info=json!({"sha256":"original","size":12,"mime":"model/gltf-binary"});
        let mut observed=json!({"source":{"handle":source["resource"],"bytes":12,"sha256":"original",
            "mime":"model/gltf-binary","modality":"image","embeddedImage":2,"decodedSourceSha256":"embedded"}});
        assert!(creator_observation_source(&observed,&source,&info,"image").is_ok());
        observed["source"]["sha256"]=json!("embedded");
        assert!(creator_observation_source(&observed,&source,&info,"image").is_err());
    }
    #[test]fn inferred_perception_cannot_smuggle_a_canonical_truth_claim(){
        assert!(safe_observations(&json!({"observations":[{"claimsCanonicalTruth":true}]}),&mut 100).is_err());
        assert!(safe_observations(&json!({"observations":[{"claimsCanonicalTruth":false,"state":"uncertain"}]}),&mut 100).is_ok());
    }
}
