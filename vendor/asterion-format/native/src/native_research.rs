//! Resumable E09 investigation, owner roster selection, and preference learning.
//! Network and storage effects are delegated to the authorized Nexus host.
//! A transport receipt is never an interpreted claim or an identity admission.
use super::*;
use super::learning_cycle::Work;
use ed25519_dalek::Signer;
#[path="native_research_admission.rs"]mod admission;
#[path="native_research_portraits.rs"]mod portraits;
#[path="native_research_capture.rs"]mod capture;
#[path="native_research_calibration.rs"]mod calibration;
#[path="native_research_population.rs"]mod population;

fn hex(bytes:&[u8])->String{bytes.iter().map(|x|format!("{x:02x}")).collect()}
pub(super) fn sign(key:&ed25519_dalek::SigningKey,domain:&str,body:&Value,b:&mut Budget<'_>)->Result<Value>{
    b.charge(crate::native_program::value_bytes(body,b.limits.memory_bytes,0)?.saturating_mul(4).saturating_add(6_400_000),0)?;
    let digest=operative::digest(domain,body)?;
    Ok(json!({"body":body,"proof":{"publicKey":hex(&key.verifying_key().to_bytes()),"signature":hex(&key.sign(digest.as_bytes()).to_bytes())}}))
}
fn positive(v:&Value,key:&str,max:u64)->Result<u64>{v[key].as_u64().filter(|n|*n>0&&*n<=max).ok_or_else(||format!("E_RESOURCE: bounded research {key}").into())}
fn label(v:&Value,key:&str,max:usize)->Result<String>{v[key].as_str().filter(|s|!s.trim().is_empty()&&s.len()<=max&&!s.chars().any(char::is_control)).map(str::to_owned).ok_or_else(||format!("E_TYPE: research {key}").into())}
fn array<'a>(v:&'a Value,key:&str,max:u64)->Result<&'a Vec<Value>>{v[key].as_array().filter(|a|a.len()as u64<=max).ok_or_else(||format!("E_LIMIT: research {key}").into())}
fn append(v:&mut Value,key:&str,value:Value)->Result<()>{v[key].as_array_mut().ok_or("E_INTEGRITY: durable research array")?.push(value);Ok(())}
fn object<'a>(v:&'a mut Value,key:&str)->Result<&'a mut serde_json::Map<String,Value>>{v[key].as_object_mut().ok_or_else(||"E_INTEGRITY: durable research map".into())}
fn pin(v:&Value,key:&str)->Result<String>{let s=label(v,key,64)?;Digest::from_str(&s)?;Ok(s)}
// Nexus/web capture authenticates a work, not a linguistic assertion. Only
// a signed opening selection of independent E07 proof objects may supplement
// the grant's existing transport proofs, after those exact bytes were read.
// Never copy a title, sourceGroup, search label or proposed identity as proof.
fn text_proof_frontier(c:&Value,s:&Value,b:&mut Budget<'_>)->Result<(Vec<Value>,Vec<(usize,String)>)>{
    let prior=array(s,"proofHandles",4096)?;
    let mut live=crate::native_program::value_bytes(&s["proofHandles"],b.limits.memory_bytes,0)?;
    if live>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: factual proof input frontier".into());}
    b.charge(live,0)?;
    let mut handles=prior.clone();let mut expected=Vec::new();
    let Some(index)=c.get("proofHandlesBySha256")else{return Ok((handles,expected));};
    let index=index.as_object().filter(|m|m.len()<=4096).ok_or("E_LIMIT: bounded independent research proof index")?;
    let mut seen=BTreeSet::new();
    let mut objects=BTreeSet::new();
    for row in array(s,"acquired",4096)?{
        b.branch()?;
        if row["media"]!="text"{continue;}
        let hash=pin(&row["source"],"sha256")?;
        let Some(selection)=index.get(&hash)else{continue;};
        if !seen.insert(hash.clone()){continue;}
        let pins=selection.as_array().filter(|v|!v.is_empty()&&v.len()<=4096)
            .ok_or("E_LIMIT: exact factual proof handle selection")?;
        for handle in pins{
            b.branch()?;
            if handles.len()>=4096{return Err("E_LIMIT: cumulative independent factual proof handles".into());}
            let extent=crate::native_program::value_bytes(handle,b.limits.memory_bytes,0)?;
            live=live.checked_add(extent).and_then(|n|n.checked_add(512))
                .filter(|n|*n<=b.limits.memory_bytes/8).ok_or("E_RESOURCE_EXHAUSTED: native proof frontier and anchors")?;
            b.charge(extent.saturating_mul(4),0)?;
            // Stable pins only. E07 must independently hold a current query
            // clip and allow this issuer for the actual typed proof kind.
            let issuer=operative::field(handle,"namespace")?;
            let namespace=NamespaceId::from_str(issuer)?;
            let revision=operative::field(handle,"revision")?;Digest::from_str(revision)?;
            let id=operative::field(handle,"object")?;
            if handle.as_object().is_none_or(|o|o.len()!=3)||SemanticId::from_str(id)?.namespace!=namespace||
                s["owner"]==issuer||c["linguisticProvider"]["namespace"]==issuer||row["source"]["resource"]["namespace"]==issuer||
                !objects.insert((id,revision)){
                return Err("E_AUTHORITY: one independent pinned factual proof per original binding".into());
            }
            expected.push((handles.len(),hash.clone()));handles.push(handle.clone());
        }
    }
    Ok((handles,expected))
}
fn verify_text_proofs(reconciliation:&Value,handles:&[Value],expected:&[(usize,String)],b:&mut Budget<'_>)->Result<()>{
    if expected.is_empty(){return Ok(());}
    let proofs=array(reconciliation,"proofs",4096)?;
    if proofs.len()!=handles.len(){return Err("E_INTEGRITY: E07 factual proof count".into());}
    for (ordinal,hash) in expected{
        b.branch()?;
        let proof=proofs.get(*ordinal).ok_or("E_INTEGRITY: exact E07 proof ordinal")?;
        if proof["receipt"]!=handles[*ordinal]||proof["anchor"]["sha256"]!=hash.as_str(){
            return Err("E_INTEGRITY: independent E07 proof must bind the acquired text and exact signed object".into());
        }
    }
    Ok(())
}
// Bind every external effect to the exact retained discovery frontier. A
// file-owned planner can request a search but cannot replace a selected hit,
// fabricate a continuation or send an unbound external acquisition.
fn selected_discovery<'a>(s:&'a Value,action:&Value)->Result<&'a Value>{
    let page=array(s,"discoveries",16384)?.iter().find(|row|row["pin"]==action["discoveryPin"]&&row["goal"]==action["goal"])
        .ok_or("E_EVIDENCE: selected hit must come from an exact retained discovery page")?;
    let hit=array(page,"hits",4096)?.iter().find(|hit|hit["id"]==action["hit"]&&hit["locator"]==action["locator"])
        .ok_or("E_EVIDENCE: acquisition locator and hit must match the retained discovery page")?;
    Ok(hit)
}
fn validate_research_action(s:&Value,action:&Value)->Result<()>{
    label(action,"goal",512)?;
    if !matches!(action["media"].as_str(),Some("text"|"image")){return Err("E_TYPE: research effect modality".into());}
    match action["kind"].as_str(){
        Some("discover")=>{
            label(action,"query",4096)?;label(action,"locale",64)?;
            let previous=array(s,"discoveries",16384)?.iter().rev().find(|row|row["goal"]==action["goal"]);
            if let Some(page)=previous{
                if page["continuation"].is_null()||action["previousDiscoveryPin"]!=page["pin"]||action["continuation"]!=page["continuation"]{
                    return Err("E_STALE: discovery request does not extend the exact retained cursor".into());
                }
            }else if !action["continuation"].is_null()||!action["previousDiscoveryPin"].is_null(){
                return Err("E_EVIDENCE: initial discovery cannot introduce an unobserved cursor".into());
            }
        },
        Some("acquire")=>{label(action,"locator",2048)?;label(action,"hit",512)?;pin(action,"discoveryPin")?;selected_discovery(s,action)?;},
        _=>return Err("E_OPERATION: unknown research effect".into())
    }
    Ok(())
}
// Check the signed cumulative grant before publishing a host effect. A
// proposal whose next original cannot fit is still reviewable; it is not
// evidence that the underlying provider has run out of sources.
struct ResearchRoom{sources:u64,bytes:u64,windows:u64}
impl ResearchRoom{
    fn remaining(c:&Value,s:&Value,b:&mut Budget<'_>)->Result<Self>{
        let sources=positive(c,"maximumSources",4096)?;
        let maximum=positive(c,"maximumOriginalBytes",1<<34)?;
        let windows=positive(c,"maximumWindows",4096)?;
        let originals=array(s,"acquired",sources)?;
        let mut bytes=maximum;
        for row in originals{
            b.charge(1,0)?;
            bytes=bytes.checked_sub(positive(&row["source"],"bytes",maximum)?)
                .ok_or("E_INTEGRITY: retained research originals exceed grant")?;
        }
        Ok(Self{sources:sources-originals.len()as u64,bytes,windows:windows-array(s,"windows",windows)?.len()as u64})
    }
    fn stop(&self,s:&Value,next:&Value)->Result<Option<&'static str>>{
        if self.sources==0{return Ok(Some("maximumSources"));}
        if self.bytes==0{return Ok(Some("maximumOriginalBytes"));}
        if next["media"]=="text"&&self.windows==0{return Ok(Some("maximumWindows"));}
        if next["kind"]=="acquire"{
            let original=&selected_discovery(s,next)?["originalPin"];
            if original.get("originalBytes").is_some()&&positive(original,"originalBytes",1<<34)? > self.bytes{
                return Ok(Some("maximumOriginalBytes"));
            }
        }
        Ok(None)
    }
}
fn admitted_collection_envelopes(s:&Value,id:&str,owner:&str,revision:&str,expected_scope:&str)->Result<(Value,Value)>{
    if s["id"]!=id||s["owner"]!=owner||s["baseline"]!=revision||s["scope"]!=expected_scope||s["phase"]!="admitted"{
        return Err("E_PERMISSION: an exact admitted research run is required for collection handoff".into());
    }
    if s["constructionQueueRenewalRequired"]==true{
        return Err("E_PENDING: renew the reviewed original grants in the retained research run before handoff".into());
    }
    let queue=&s["admission"]["constructionQueue"];let body=&queue["body"];
    if body["protocol"]!="asterion.research-approved-construction/1"||body["run"]!=id||body["producer"]!=owner||
        body["revision"]!=revision||body["ownerAuthorized"]!=true||body["submission"]!=s["admission"]["submission"]||body["submission"].as_str().is_none(){
        return Err("E_AUTHORITY: retained construction queue differs from its admitted owner submission".into());
    }
    Ok((queue.clone(),s["admission"]["constructionGrantRenewal"].clone()))
}
// Validate even an unmounted selection. Absence of the exact profile is
// an E08 unresolved alternative, not a way to forgive an invalid grant.
fn portrait_character_pin(h:&Value,producer:&str,provider:&str,taxonomy:&str)->Result<(String,String)>{
    let owner=operative::field(h,"namespace")?;let revision=operative::field(h,"revision")?;
    let namespace=NamespaceId::from_str(owner)?;Digest::from_str(revision)?;
    let object=SemanticId::from_str(operative::field(h,"object")?)?;
    if [producer,provider,taxonomy].contains(&owner)||object.namespace!=namespace||
        h.get("lease").is_some_and(|id|id.as_str().is_none_or(str::is_empty))||
        ["lease_epoch","generation"].iter().any(|key|h.get(*key).is_some_and(|n|n.as_u64().is_none())){
        return Err("E_SCOPE: exact independent Character comparison pin required".into());
    }
    Ok((owner.into(),revision.into()))
}
fn needs_portrait_comparison(portrait:&Value,absent:&[u32])->bool{
    if portrait["identityVerified"]==true{return false;}
    let prior=&portrait["nativeIdentityWitness"];
    if prior.is_null(){return true;}
    // Positions refer to the unchanged, ordered, scope-pinned opening list.
    // Retry an unresolved observation only when at least one of its exact
    // previously unavailable inputs returned. Never loop on mere absence.
    prior["verificationKind"]=="independent-canonical-Character"&&
        prior["absentCharacterWords"].as_array().is_some_and(|words|words.len()==absent.len()&&
            words.iter().zip(absent).any(|(old,now)|old.as_u64().is_some_and(|bits|bits&u64::from(!*now)!=0)))
}
fn owner_selected_distinct_portrait(s:&Value,candidate:&str)->bool{
    let choice=&s["identityChoices"][candidate];
    // This signed selection nominates a research route only. Renewed
    // findings still require the owner's precise roster/portrait review.
    s["decisions"][candidate]=="include"&&s["decisionBindings"][candidate].as_str().is_some()&&
        choice["mode"]=="new"&&choice["distinctFromMatches"]==true
}
fn portrait_transport_candidate(s:&Value,action:&Value,b:&mut Budget<'_>)->Result<Option<String>>{
    let candidates=array(&s["proposal"],"candidates",4096)?;
    let goals=array(&s["proposal"],"goals",32768)?;
    b.charge(u64::try_from(goals.len())?,0)?;
    let goal=goals.iter().find(|goal|goal["key"]==action["goal"])
        .filter(|goal|goal["role"]=="portrait"&&goal["kind"]=="image")
        .ok_or("E_SCOPE: acquired portrait must answer the exact retained image goal")?;
    if goal.get("candidateKey").is_some(){
        let key=pin(goal,"candidateKey")?;
        if action["candidateKey"]!=key{return Err("E_SCOPE: signed portrait action cannot retarget another candidate".into());}
        let mut matched=0;
        for candidate in candidates{
            b.branch()?;
            if candidate["key"]==key{matched+=1;}
        }
        if matched!=1{return Err("E_EVIDENCE: exact retained portrait candidate was not unique".into());}
        return Ok(Some(key));
    }
    if action.get("candidateKey").is_some(){return Err("E_SCOPE: legacy portrait action cannot introduce a candidate binding".into());}
    // An already-signed legacy action may be honoured only if the historical
    // display label identifies exactly one retained candidate. An ambiguous
    // acquired original remains in transport history and attaches to no one.
    let mut matched=None;
    let reference=label(&s["objective"],"reference",2048)?;
    for candidate in candidates{
        b.branch()?;
        let name=label(candidate,"name",2048)?;
        if goal["subject"]==format!("{reference} {name}"){
            if matched.is_some(){return Ok(None);}
            matched=Some(pin(candidate,"key")?);
        }
    }
    Ok(matched)
}
// Retain historical signed approvals untouched. An unsubmitted proposal
// from the spelling-only roster planner cannot be submitted as though its
// provisional identities were separately reviewed. The old keys, portraits
// and decisions remain in the journal; replanning creates new exact keys.
fn legacy_identity_grouping(proposal:&Value,b:&mut Budget<'_>)->Result<bool>{
    if proposal.is_null(){return Ok(false);}
    for candidate in array(proposal,"candidates",4096)?{
        b.branch()?;
        if candidate["identityGrouping"]!="exact-pins-or-original-mentions/1"&&
            candidate["identityAlternatives"].as_array().is_none_or(Vec::is_empty){return Ok(true);}
    }
    Ok(false)
}
fn report(s:&Value,b:&mut Budget<'_>)->Result<Value>{
    let mut out=json!({"protocol":"asterion.native-research/1","run":s["id"],"producer":s["owner"],"producerRevision":s["baseline"],"phase":s["phase"],"sequence":s["sequence"],
        "objective":s["objective"],"pending":s["pending"],"proposal":s["proposal"],"proposalDigest":s["proposalDigest"],
        "decisions":s["decisions"],"decisionBindings":s["decisionBindings"],"staleSelections":s["staleSelections"],"withdrawnSelections":s["withdrawnSelections"],"identityChoices":s["identityChoices"],"placementDecision":s["placementDecision"],"submission":s["submission"],"admission":s["admission"],
        "sourceRecovery":s["sourceRecovery"],"constructionQueueRenewalRequired":s["constructionQueueRenewalRequired"].as_bool().unwrap_or(false),"recoveryRequiresReplan":s["recoveryRequiresReplan"].as_bool().unwrap_or(false),
        "identityGroupingReviewRequired":s["identityGroupingReviewRequired"].as_bool().unwrap_or(false),
        "researchComplete":false,"boundedFrontierExhausted":s["frontierExhausted"],"boundedStop":s["boundedStop"],"canonicalAuthority":"K07",
        "observedOperativeCollection":s["observedOperativeCollection"],
        "canonicalWrite":s["admission"]["canonicalWrite"].as_bool().unwrap_or(false),"externalCanonicalWrite":s["admission"]["externalCanonicalWrite"].as_bool().unwrap_or(false),"knowledgeOperationallyAdmitted":false});
    b.output(&out)?;out["budget"]=b.receipt();Ok(out)
}
pub(super) fn scope(session:&NativeSession,config:&Value)->Result<String>{
    operative::digest("native-research-scope",&json!({"owner":session.source.namespace(),"revision":session.source.revision(),"configuration":config}))
}
impl NativeSession{
    fn research_configuration(&self)->Result<Value>{
        let c=self.task_runtime.as_ref().and_then(|v|v.get("research")).ok_or("E_PERMISSION: opening Nexus research capability required")?;
        if !self.compute||!self.edit||self.signing.is_none()||self.output_only||self.source.reader.manifest().manifest.profile!=Some(Profile::Executable(9))||
           c["executionAuthorized"]!=true||c["researchGrant"]!=true{return Err("E_PERMISSION: actual E09 and research grant required".into());}
        for (k,m) in [("maximumActions",16384),("maximumSources",4096),("maximumHits",4096),("maximumWindows",4096),("maximumCandidates",4096),("maximumOriginalBytes",1<<34)]{positive(c,k,m)?;}
        for k in ["journal","networkScope","hostIssuer"]{label(c,k,4096)?;}
        NamespaceId::from_str(operative::field(c,"hostIssuer")?)?;
        let p=&c["linguisticProvider"];let reader=self.source_at(operative::field(p,"namespace")?,operative::field(p,"revision")?)?;
        if reader.manifest().manifest.profile!=Some(Profile::Executable(7))||reader.authority()!=AuthorityState::Authorized||
           !reader.manifest().manifest.exports.contains_key(operative::field(p,"operation")?){
            return Err("E_AUTHORITY: exact clipped WP06 E07 factual reconciliation export required".into());
        }
        let t=&c["taxonomy"];NamespaceId::from_str(operative::field(t,"namespace")?)?;Digest::from_str(operative::field(t,"revision")?)?;
        if let Some(p)=c.get("portraitProvider").filter(|p|!p.is_null()){
            let reader=self.source_at(operative::field(p,"namespace")?,operative::field(p,"revision")?)?;
            if reader.manifest().manifest.profile!=Some(Profile::Executable(8))||reader.authority()!=AuthorityState::Authorized||
                !reader.manifest().manifest.exports.contains_key(operative::field(p,"operation")?){
                return Err("E_AUTHORITY: exact clipped native E08 portrait identification export required".into());
            }
            let handle=&c["portraitTaxonomy"];
            if handle["namespace"]!=t["namespace"]||handle["revision"]!=t["revision"]||handle["object"]!=t["object"]{return Err("E_SCOPE: portrait identification must use the exact researched K07".into());}
            for h in array(c,"portraitCharacters",4096)?{
                let key=portrait_character_pin(h,self.source.namespace(),operative::field(p,"namespace")?,operative::field(t,"namespace")?)?;
                // Do not block unrelated research, inspect or K07 handoff on
                // an absent optional K01. Pass its exact pin through to E08;
                // mounted wrong profiles and inactive authority still fail.
                let Some(reader)=self.pinned_sources.get(&key)else{continue;};
                if reader.manifest().manifest.profile!=Some(Profile::Knowledge(1))||reader.authority()!=AuthorityState::Authorized||
                    reader.manifest().manifest.exports.get("asterion.profile").is_none_or(|e|h["object"]!=e.object.to_string()){
                    return Err("E_AUTHORITY: exact independent Character comparison handle required".into());
                }
            }
        }
        Ok(c.clone())
    }
    pub(super) fn retained_research_collection_envelopes(&self,id:&str,b:&mut Budget<'_>)->Result<(Value,Value)>{
        if id=="research-preferences"||id.starts_with("research-population-"){
            return Err("E_PERMISSION: only a specific admitted Series research run can be handed to collection".into());
        }
        let configuration=self.research_configuration()?;
        if configuration["ownerSubmissionGrant"]!=true||configuration["canonicalAdmissionGrant"]!=true{
            return Err("E_PERMISSION: current owner submission and canonical research admission grants required".into());
        }
        let checkpoint=Work::open(&configuration,id,false)?;
        let saved=checkpoint.load(self.source.namespace(),&self.trust,b)?.ok_or("E_UNAVAILABLE: actual signed admitted research checkpoint")?;
        admitted_collection_envelopes(&saved,id,self.source.namespace(),self.source.revision(),&scope(self,&configuration)?)
    }
    fn research_invoke_full(&self,which:&str,inputs:Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let profile=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: E09 profile")?.object.to_string();
        let row=self.source.record("objects",&profile,b)?.ok_or("E_INCOMPLETE: E09 profile record")?;
        let name=operative::field(&row["payload"]["data"]["researchOperations"],which)?;
        if !self.source.reader.manifest().manifest.exports.contains_key(name){return Err("E_INCOMPLETE: signed E09 investigation mechanism not exported".into());}
        let result=self.invoke_metered(&json!({"operation":name,"revision":self.source.revision(),"inputs":inputs,"seed":"native-research"}),b,cancel.clone())?;
        self.check_output_retention(&result["dependencies"],"local",cancel)?;
        Ok(result)
    }
    fn research_invoke(&self,which:&str,inputs:Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        Ok(self.research_invoke_full(which,inputs,b,cancel)?["result"].clone())
    }
    fn research_preferences(&self,c:&Value,b:&mut Budget<'_>)->Result<Value>{
        let work=Work::open(c,"research-preferences",true)?;
        Ok(work.load(self.source.namespace(),&self.trust,b)?.unwrap_or_else(||json!({"owner":self.source.namespace(),"sequence":0,"model":{"counts":{}},"exclusions":{},"learned":[]})))
    }
    fn research_learn(&self,c:&Value,s:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        let work=Work::open(c,"research-preferences",true)?;
        let mut p=work.load(self.source.namespace(),&self.trust,b)?.unwrap_or_else(||json!({"owner":self.source.namespace(),"sequence":0,"model":{"counts":{}},"exclusions":{},"learned":[]}));
        let body=&s["submission"]["body"];let digest=operative::digest("native-research-owner-submission",body)?;
        verify_statement(&self.trust,self.source.namespace(),"native-research-owner-submission",body,&s["submission"]["proof"])?;
        if p["learned"].as_array().is_some_and(|v|v.iter().any(|d|d==&digest)){return Ok(());}
        let result=self.research_invoke("reason",json!({"request":{"operation":"learn","preferences":p["model"],"submission":{"digest":digest,"decisions":body["decisions"]}}}),b,cancel)?;
        if result["plan"]["schema"]!="asterion.research-preferences/1"||result["plan"]["submission"]!=digest||result["plan"]["ownerAuthorityChanged"]!=false{return Err("E_INTEGRITY: invalid E09 preference result".into());}
        p["model"]=result["plan"].clone();
        for row in array(body,"decisions",4096)?{
            let key=label(row,"key",64)?;
            if row["decision"]=="exclude"{object(&mut p,"exclusions")?.insert(key,json!({"candidate":row["candidate"],"seriesScope":body["objective"]["seriesScope"],"seriesReference":body["objective"]["reference"]}));}
            else if row["decision"]=="include"{object(&mut p,"exclusions")?.remove(&key);}
        }
        append(&mut p,"learned",json!(digest))?;
        work.save(&mut p,self.signing.as_ref().ok_or("E_AUTHORITY: research preference owner")?,c,b)
    }
    fn research_catalog(&self,c:&Value,code:&str,mode:&str,value:&str,b:&mut Budget<'_>)->Result<Value>{
        let (session,_memory)=self.collection_taxonomy(c,c["taxonomy"]["revision"].as_str(),false,b)?;
        let mut q=json!({"revision":session.source.revision(),"canonicalNamespace":code,"mode":mode});
        if mode=="get"{q["canonicalId"]=json!(value);}else{q["name"]=json!(value);q["locale"]=json!("*");q["scope"]=json!("*");}
        crate::canonical_catalog::query(&session.source.reader,&q,&session.lease(),session.now,b)
    }
    fn research_portrait(&self,c:&Value,s:&mut Value,plan:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<bool>{
        let Some(provider)=c.get("portraitProvider").filter(|v|!v.is_null())else{return Ok(false);};
        let characters=array(c,"portraitCharacters",4096)?;
        let mut absent=vec![0u32;characters.len().div_ceil(32)];
        for (i,h) in characters.iter().enumerate(){
            b.charge(1,0)?;
            let pin=(operative::field(h,"namespace")?.to_owned(),operative::field(h,"revision")?.to_owned());
            if !self.pinned_sources.contains_key(&pin){absent[i/32]|=1u32<<(i%32);}
        }
        for candidate in array(plan,"candidates",4096)?{
            b.branch()?;
            let key=label(candidate,"key",64)?;
            let matches=array(&candidate["canonicalMatches"],"entries",4096)?;
            // New identities exercise independently attributed original
            // references, never a Character file reconstructed from the
            // same image. All evidence remains noncanonical.
            let distinct=owner_selected_distinct_portrait(s,&key);
            let anchor=if distinct{None}else{admission::bootstrap_anchor(&s["objective"],matches)};
            if distinct||anchor.is_some()||!matches.iter().any(|entry|admission::portrait_match_in_scope(&s["objective"],entry)){
                // A user returning this candidate to investigation after
                // distinct-identity review must not be forced back into a
                // same-name canonical Character's recognition path.
                if self.research_provisional_portrait(c,s,plan,candidate,anchor.as_ref(),b,cancel)?{return Ok(true);}
                continue;
            }
            // A new canonical alternative invalidates a provisional-only
            // verification. Preserve the earlier witness for audit, not admission.
            if let Some(old)=candidate["portraits"].as_array().and_then(|rows|rows.iter().find(|r|r["nativeIdentityWitness"]["verificationKind"]=="provisional-independent-reference")){
                let row=object(s,"portraits")?.get_mut(&key).and_then(Value::as_array_mut).and_then(|v|v.iter_mut().find(|r|r["receipt"]==old["receipt"]&&r["source"]==old["source"])).ok_or("E_STALE: provisional portrait changed")?;
                row["priorProvisionalWitness"]=row["nativeIdentityWitness"].clone();
                row["nativeIdentityWitness"]=Value::Null;row["identityVerified"]=json!(false);
                return Ok(true);
            }
            let mut selected=None;
            for row in array(candidate,"portraits",4096)?{
                b.charge(1+u64::try_from(absent.len())?,0)?;
                if needs_portrait_comparison(row,&absent){selected=Some(row);break;}
            }
            let Some(portrait)=selected else{continue;};
            let source=&portrait["source"];let hash=pin(source,"sha256")?;
            if source["expires"].as_u64().is_none_or(|n|n<=self.now)||source["notBefore"].as_u64().is_none_or(|n|n>self.now){continue;}
            let handle=&source["resource"];
            let mut query=handle.clone();query["id"]=handle["object"].clone();query["operation"]=json!("resourceInfo");
            let info=self.query_metered(&query,b,cancel.clone())?["info"].clone();
            if info["sha256"]!=hash||info["size"]!=source["bytes"]||info["mime"]!=source["mime"]{return Err("E_STALE: portrait original changed".into());}
            let seed=operative::digest("research-portrait-seed",&json!({"source":hash,"provider":provider["revision"],"taxonomy":c["taxonomy"]["revision"]}))?;
            // Invoke the actual acquired E08 image-native perception,
            // segmentation, partition and calibrated comparison mechanism.
            // Neither search metadata nor the requested name enters the
            // visual identity decision.
            let reader=capture::reader_resource(source)?;
            let mut q=provider.clone();q["seed"]=json!(seed);q["inputs"]=json!({
                "instruction":"Identify the individual depicted in this supplied image.","seed":seed,"revision":provider["revision"],
                "namespace":provider["namespace"],"task":{},"selection":null,"deterministic":true,
                "nativeInputs":{"source":[reader]},"taxonomy":c["portraitTaxonomy"],"characters":characters});
            if !c["pregraphFit"].is_null(){q["inputs"]["pregraphFit"]=c["pregraphFit"].clone();}
            let actual=self.invoke_metered(&q,b,cancel.clone())?;
            self.check_output_retention(&actual["dependencies"],"local",cancel)?;
            let result=&actual["result"];
            let objects=array(result,"objects",64)?;
            let retained=objects.iter().find(|row|row["id"]==result["construction"]&&row["type"]=="owned:E08-construction").ok_or("E_INTEGRITY: actual identification construction object")?;
            let data=&retained["payload"];
            if data["source"]!=*reader||data["taxonomy"]!=c["portraitTaxonomy"]||data["canonical_write"]!=false{return Err("E_INTEGRITY: visual interpretation escaped exact original and taxonomy scope".into());}
            let subjects=array(data,"subjects",4096)?;let decisions=array(data,"identifications",4096)?;
            let individual=subjects.len()==1&&decisions.len()==1&&data["interpretationState"]=="grounded-interpretation";
            let mut verified=false;let mut identity=Value::Null;
            if individual{
                let decision=&decisions[0];
                if decision["status"]=="identified-inferred"&&decision["subject"]==subjects[0]["identity"]&&decision["canonical_write"]==false&&
                    decision["members"].as_array().is_some_and(|members|!members.is_empty()&&members.iter().all(|member|
                        member["complete"]==true&&member["pageScanComplete"]==true&&member["status"]=="identified-inferred"&&member["identity"]==decision["identity"]&&
                        member["calibration"].as_str().is_some_and(|v|!v.is_empty()))){
                    identity=decision["identity"].clone();
                    verified=matches.iter().any(|entry|entry["canonicalId"]==identity&&admission::portrait_match_in_scope(&s["objective"],entry)&&entry["associationStatus"]=="associated"&&
                        characters.iter().enumerate().any(|(i,h)|absent[i/32]&(1u32<<(i%32))==0&&
                            h["namespace"]==entry["character"]["namespace"]&&h["revision"]==entry["character"]["revision"]&&h["object"]==entry["character"]["object"]));
                }
            }
            let witness=json!({"schema":"asterion.research-portrait-witness/1","verificationKind":"independent-canonical-Character","originalSha256":hash,"source":handle,"readerSource":reader,"provider":provider,
                "taxonomy":c["portraitTaxonomy"],"resultDigest":operative::digest("native-research-portrait-result",result)?,
                "receipt":actual["receipt"],"interpretationState":data["interpretationState"],"subjectCount":subjects.len(),
                "identity":identity,"identityVerified":verified,"decision":if individual{decisions[0].clone()}else{Value::Null},
                "absentCharacterWords":absent,"canonicalWrite":false});
            if !portrait["nativeIdentityWitness"].is_null(){
                if s["priorPortraitWitnesses"].is_null(){s["priorPortraitWitnesses"]=json!([]);}
                append(s,"priorPortraitWitnesses",portrait.clone())?;
            }
            let portraits=object(s,"portraits")?.get_mut(&key).and_then(Value::as_array_mut).ok_or("E_INTEGRITY: durable portrait frontier")?;
            let row=portraits.iter_mut().find(|row|row["source"]["sha256"]==hash&&row["receipt"]==portrait["receipt"]).ok_or("E_STALE: actual portrait selection changed")?;
            row["nativeIdentityWitness"]=witness;row["identityVerified"]=json!(verified);
            return Ok(true);
        }
        Ok(false)
    }
    fn research_plan(&self,c:&Value,s:&mut Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        let preferences=self.research_preferences(c,b)?;
        let excluded=preferences["exclusions"].as_object().ok_or("E_INTEGRITY: exclusion history")?;
        let room=ResearchRoom::remaining(c,s,b)?;
        let request=json!({"operation":"plan","objective":s["objective"],"reconciliation":s["reconciliation"],"canonicalMatches":s["canonicalMatches"],
            "priorExclusions":excluded,"preferences":preferences["model"],"portraits":s["portraits"],"history":s["history"],
            "discoveries":s["discoveries"],"acquired":s["acquired"],
            "remainingOriginalBytes":room.bytes,"textWindowsAvailable":room.windows>0});
        let p=self.research_invoke("reason",json!({"request":request}),b,cancel)?["plan"].clone();
        if p["schema"]!="asterion.native-research-plan/1"||p["canonicalWrite"]!=false||p["ownerAuthorized"]!=false{return Err("E_INTEGRITY: actual E09 investigation result".into());}
        array(&p,"candidates",positive(c,"maximumCandidates",4096)?)?;
        if legacy_identity_grouping(&p,b)?{return Err("E_INTEGRITY: current planner must preserve separate original Character identities".into());}
        // Each candidate and discovered series title is resolved through the
        // actual signed K07 indexes. These are alternatives, never decisions.
        let mut wanted=BTreeMap::<String,(String,String)>::new();
        let mut series_keys=BTreeSet::new();
        let mut related_keys=BTreeSet::new();
        let mut candidate_keys=BTreeMap::<String,BTreeSet<String>>::new();
        let lookup_key=|code:&str,name:&str|operative::digest("research-canonical-lookup",&json!({"namespace":code,"name":name}));
        for name in array(&p["placement"],"names",4096)?{
            let name=name.as_str().ok_or("E_TYPE: series name")?;let key=lookup_key("SE",name)?;
            series_keys.insert(key.clone());wanted.insert(key,("SE".into(),name.into()));
        }
        for relation in array(&p["placement"],"relations",32768)?{
            if relation["contested"]==true{continue;}
            for side in ["subject","object"]{
                let endpoint=&relation[side];let value=match endpoint["kind"].as_str(){
                    Some("local-source-mention")=>endpoint["anchor"]["literal"].as_str(),
                    Some("exact-literal"|"pinned-typed-value")=>endpoint["value"].as_str(),
                    _=>None};
                if let Some(name)=value{let key=lookup_key("SE",name)?;related_keys.insert(key.clone());wanted.insert(key,("SE".into(),name.into()));}
            }
        }
        for row in array(&p,"candidates",4096)?{
            let candidate=label(row,"key",64)?;
            let mut names=BTreeSet::from([label(row,"name",2048)?]);
            for alias in array(row,"aliases",4096)?{names.insert(alias.as_str().ok_or("E_TYPE: character alias")?.to_owned());}
            for name in names{let key=lookup_key("CH",&name)?;candidate_keys.entry(candidate.clone()).or_default().insert(key.clone());wanted.insert(key,("CH".into(),name));}
        }
        if wanted.len()>16384{return Err("E_RESOURCE: canonical alias lookup frontier".into());}
        for (key,(code,name)) in &wanted{
            b.branch()?;
            if s["seriesLookups"].get(key).is_none(){
                let result=self.research_catalog(c,code,"resolve",name,b)?;
                if result["revision"]!=c["taxonomy"]["revision"]||result["complete"]!=true{return Err("E_INTEGRITY: incomplete exact canonical alias lookup".into());}
                object(s,"seriesLookups")?.insert(key.clone(),result);return Ok(());
            }
        }
        let combine=|keys:&BTreeSet<String>|->Result<Value>{
            let mut unique=BTreeMap::new();
            for key in keys{for row in s["seriesLookups"][key]["entries"].as_array().ok_or("E_INTEGRITY: canonical lookup entries")?{
                unique.insert(label(row,"canonicalId",crate::canonical_catalog::CHARACTER_ID_BYTES)?,row.clone());
            }}
            let state=if unique.len()==1{"alternative"}else if unique.is_empty(){"missing"}else{"ambiguous"};
            Ok(json!({"state":state,"entries":unique.into_values().collect::<Vec<_>>(),"revision":c["taxonomy"]["revision"]}))
        };
        let mut matches=serde_json::Map::new();
        matches.insert("series".into(),combine(&series_keys)?);
        matches.insert("relatedSeries".into(),combine(&related_keys)?);
        for (candidate,keys) in &candidate_keys{matches.insert(candidate.clone(),combine(keys)?);}
        if s["canonicalMatches"]!=Value::Object(matches.clone()){
            s["canonicalMatches"]=Value::Object(matches);return Ok(());
        }
        if self.research_portrait(c,s,&p,b,cancel)?{return Ok(());}
        let digest=operative::digest("native-research-proposal",&p)?;
        if s["proposalDigest"]!=digest{s["placementDecision"]=Value::Null;}
        let mut stale=Vec::new();
        if let Some(decisions)=s["decisions"].as_object(){
            for (key,decision) in decisions{
                if !matches!(decision.as_str(),Some("include"|"exclude")){continue;}
                let current=p["candidates"].as_array().and_then(|rows|rows.iter().find(|r|r["key"]==*key));
                let binding=current.map(|r|operative::digest("native-research-reviewed-candidate",r)).transpose()?;
                if binding.as_deref()!=s["decisionBindings"][key].as_str()||binding.is_none(){stale.push(key.clone());}
            }
        }
        s["staleSelections"]=json!(stale);
        s["proposalDigest"]=json!(digest);s["proposal"]=p;s["recoveryRequiresReplan"]=json!(false);s["identityGroupingReviewRequired"]=json!(false);
        if s["proposal"]["next"].is_null()||array(s,"history",16384)?.len()as u64>=positive(c,"maximumActions",16384)?{
            s["phase"]=json!("review");s["frontierExhausted"]=json!(s["proposal"]["next"].is_null());
            s["boundedStop"]=if s["proposal"]["next"].is_null(){Value::Null}else{json!("maximumActions")};return Ok(());
        }
        let next=s["proposal"]["next"].clone();
        validate_research_action(s,&next)?;
        if next["kind"]=="acquire"&&next["media"]=="image"{
            let now=self.now.max(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs());
            if capture::reuse_research_image(c,s,&next,now,b)?{return Ok(());}
        }
        if let Some(reason)=room.stop(s,&next)?{
            s["phase"]=json!("review");s["frontierExhausted"]=json!(false);
            s["boundedStop"]=json!(reason);return Ok(());
        }
        let body=json!({"protocol":"asterion.nexus-research/1","run":s["id"],"producer":s["owner"],"revision":s["baseline"],
            "scope":c["networkScope"],"ordinal":array(s,"history",16384)?.len(),"action":next});
        let digest=operative::digest("native-research-request",&body)?;
        self.research_capture_plan(c,s,&body["action"],&digest,b)?;
        s["pending"]=json!({"body":body,"digest":digest});s["phase"]=json!("awaiting-host");
        Ok(())
    }
    // Host authenticates possession of the explicitly trusted, non-revoked
    // opening key before doing any external discovery or original retrieval.
    // These are read-only challenge operations; no checkpoint is advanced.
    fn research_host_preflight(&self,c:&Value,s:&Value,proof:&Value,b:&mut Budget<'_>)->Result<Value>{
        if s["phase"]!="awaiting-host"{return Err("E_STATE: no pending research effect".into());}
        let pending=&s["pending"];
        validate_research_action(s,&pending["body"]["action"])?;
        if pending["digest"]!=operative::digest("native-research-request",&pending["body"])?{
            return Err("E_INTEGRITY: retained research effect digest".into());
        }
        let body=json!({"run":s["id"],"sequence":s["sequence"],"scope":s["scope"],"networkScope":c["networkScope"],
            "producer":s["owner"],"revision":s["baseline"],"requestDigest":pending["digest"]});
        let digest=operative::digest("nexus-research-host-preflight",&body)?;
        let verified=if proof.is_null(){false}else{
            b.charge(6_400_000,0)?;
            verify_statement(&self.trust,operative::field(c,"hostIssuer")?,"nexus-research-host-preflight",&body,proof)?;
            true
        };
        let result=json!({"body":body,"digest":digest,"issuer":c["hostIssuer"],"verifiedHostKey":verified,"request":pending["body"]});
        b.output(&result)?;Ok(result)
    }
    fn research_receipt_digest(&self,c:&Value,s:&Value,result:&Value,b:&mut Budget<'_>)->Result<Value>{
        let pending=&s["pending"];let action=&pending["body"]["action"];
        if s["phase"]!="awaiting-host"{return Err("E_STATE: no pending research receipt".into());}
        validate_research_action(s,action)?;
        let values=result.as_object().ok_or("E_TYPE: bounded research result")?;
        // Only provider results are accepted here. All effect identity fields
        // are generated by the actual signed native checkpoint, not the host.
        if values.keys().any(|key|!matches!(key.as_str(),"status"|"expires"|"hits"|"continuation"|"source"|"reason")){
            return Err("E_SCOPE: result cannot supply research effect identity".into());
        }
        let mut body=result.clone();
        for (key,value) in [("requestDigest",pending["digest"].clone()),("run",s["id"].clone()),("scope",c["networkScope"].clone()),
            ("producer",s["owner"].clone()),("revision",s["baseline"].clone())]{body[key]=value;}
        if action["kind"]=="acquire"{for key in ["locator","hit","discoveryPin"]{body[key]=action[key].clone();}}
        b.charge(crate::native_program::value_bytes(&body,b.limits.memory_bytes,0)?.saturating_mul(4),0)?;
        let digest=operative::digest("nexus-research-receipt",&body)?;
        let out=json!({"body":body,"digest":digest,"issuer":c["hostIssuer"],"signatureRequired":true});
        b.output(&out)?;Ok(out)
    }
    // Other signed transports may supply a window plan but cannot omit original
    // text. Read the actual capability-bound source, rather than trusting its
    // claimed scalar extent or confusing Unicode scalars with UTF-8 bytes.
    fn verify_transport_text_extent(&self,source:&Value,expected_scalars:u64,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        use sha2::{Digest as HashDigest,Sha256};
        let bytes=positive(source,"bytes",1<<34)?;
        let resource=&source["resource"];
        let block=(32u64<<10).min(b.limits.memory_bytes/256).min(b.limits.output_bytes/8);
        if block==0{return Err("E_RESOURCE_EXHAUSTED: exact transport text verification block".into());}
        let mut query=resource.clone();query["id"]=resource["object"].clone();query["operation"]=json!("readResource");
        let mut hash=Sha256::new();let mut offset=0u64;let mut scalars=0u64;let mut carry=Vec::<u8>::new();
        while offset<bytes{
            b.check()?;
            if source["expires"].as_u64().is_none_or(|t|t<=self.now.max(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d|d.as_secs()).unwrap_or(u64::MAX))){
                return Err("E_REVOKED: original transport text rights expired".into());
            }
            let end=offset.saturating_add(block).min(bytes);query["start"]=json!(offset);query["end"]=json!(end);
            let result=self.query_metered(&query,b,cancel.clone())?;
            if result["resource"]!=resource["object"]||result["revision"]!=resource["revision"]||result["namespace"]!=resource["namespace"]||
               result["sha256"]!=source["sha256"]||result["mime"]!=source["mime"]||result["start"]!=offset||result["end"]!=end{
                return Err("E_INTEGRITY: exact transport text slice identity".into());
            }
            let raw=result["bytes"].as_array().filter(|a|a.len()as u64==end-offset).ok_or("E_INTEGRITY: transport text slice extent")?;
            b.charge(end-offset,0)?;
            for v in raw{let byte=v.as_u64().filter(|n|*n<=255).ok_or("E_TYPE: actual original byte")? as u8;carry.push(byte);}
            hash.update(&carry[carry.len()-raw.len()..]);
            let valid=match std::str::from_utf8(&carry){Ok(_)=>carry.len(),Err(error) if error.error_len().is_none()=>error.valid_up_to(),
                Err(_)=>return Err("E_TYPE: exact original transport UTF-8".into())};
            scalars=scalars.checked_add(std::str::from_utf8(&carry[..valid])?.chars().count()as u64).ok_or("E_LIMIT: text scalar extent")?;
            carry=carry[valid..].to_vec();offset=end;
        }
        b.check()?;
        if source["expires"].as_u64().is_none_or(|t|t<=self.now.max(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d|d.as_secs()).unwrap_or(u64::MAX))){
            return Err("E_REVOKED: original transport text rights expired".into());
        }
        if !carry.is_empty()||scalars!=expected_scalars||source["sha256"]!=format!("{:x}",hash.finalize()){
            return Err("E_EVIDENCE: transport windows must cover the complete exact original scalar stream".into());
        }
        Ok(())
    }
    fn research_handoff(&self,c:&Value,s:&mut Value,receipt:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        let now=self.now.max(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs());
        let body=&receipt["body"];
        b.charge(crate::native_program::value_bytes(receipt,b.limits.memory_bytes,0)?.saturating_mul(4).saturating_add(6_400_000),0)?;
        verify_statement(&self.trust,operative::field(c,"hostIssuer")?,"nexus-research-receipt",body,&receipt["proof"])?;
        let digest=operative::digest("nexus-research-receipt",body)?;
        if s["receipts"].as_array().is_some_and(|v|v.iter().any(|d|d==&digest)){return Ok(());}
        let pending=s["pending"].clone();let action=&pending["body"]["action"];
        if s["phase"]!="awaiting-host"||body["requestDigest"]!=pending["digest"]||body["run"]!=s["id"]||body["scope"]!=c["networkScope"]||
           body["producer"]!=s["owner"]||body["revision"]!=s["baseline"]||body["expires"].as_u64().is_none_or(|t|t<=now){
            return Err("E_STALE: receipt does not answer the exact pending authorized Nexus effect".into());
        }
        validate_research_action(s,action)?;
        if body["status"]=="ok"{
            if action["kind"]=="discover"{
                let hits=array(body,"hits",positive(c,"maximumHits",4096)?)?;
                let mut seen=BTreeSet::new();
                for h in hits{let id=label(h,"id",512)?;label(h,"locator",2048)?;label(h,"sourceGroup",512)?;for key in ["title","snippet"]{if !h[key].is_null(){label(h,key,8192)?;}}if !seen.insert(id){return Err("E_EVIDENCE: duplicate discovery hit".into());}}
                if !body["continuation"].is_null(){
                    label(body,"continuation",4096)?;
                    if body["continuation"]==action["continuation"]||array(s,"discoveries",16384)?.iter().any(|page|
                        page["goal"]==action["goal"]&&(page["requestContinuation"]==body["continuation"]||page["continuation"]==body["continuation"])){
                        return Err("E_EVIDENCE: discovery cursor repeated or cycled".into());
                    }
                }
                append(s,"discoveries",json!({"goal":action["goal"],"pin":digest,"hits":hits,"continuation":body["continuation"],"requestContinuation":action["continuation"],"previousDiscoveryPin":action["previousDiscoveryPin"]}))?;
            }else if action["kind"]=="acquire"{
                if array(s,"acquired",4096)?.len()as u64>=positive(c,"maximumSources",4096)?{return Err("E_LIMIT: research original-source frontier".into());}
                if body["locator"]!=action["locator"]||body["hit"]!=action["hit"]||body["discoveryPin"]!=action["discoveryPin"]{return Err("E_SCOPE: acquired original differs from selected discovery hit".into());}
                let source=&body["source"];let hash=pin(source,"sha256")?;
                let capture_key=pin(&pending,"digest")?;
                if let Some(plan)=s["capturePlans"].get(&capture_key){
                    if !plan["source"].is_object()||plan["source"]!=*source{
                        return Err("E_EVIDENCE: exact durable native capture must precede the signed research handoff".into());
                    }
                }
                if s["capturePlans"].get(&capture_key).is_none()&&source.get("readerResource").is_some(){
                    return Err("E_SCOPE: specialist read must come from the original capture itself".into());
                }
                let maximum=positive(c,"maximumOriginalBytes",1<<34)?;let bytes=positive(source,"bytes",maximum)?;
                let mut total=bytes;for original in array(s,"acquired",4096)?{total=total.checked_add(positive(&original["source"],"bytes",maximum)?).ok_or("E_LIMIT: cumulative original extent")?;}
                if total>maximum{return Err("E_RESOURCE: cumulative original-source grant exhausted".into());}
                let mime=label(source,"mime",256)?;label(source,"sourceGroup",512)?;label(source,"rightsReceipt",4096)?;
                let hit=selected_discovery(s,action)?;
                // A differing original lineage may be more precise than a
                // discovery grouping, but it must explicitly account for the
                // selected hit rather than invent independent evidence.
                if source["sourceGroup"]!=hit["sourceGroup"]&&source["sourceGroups"].as_array().is_none_or(|groups|!groups.contains(&hit["sourceGroup"])){
                    return Err("E_EVIDENCE: acquired original does not preserve the selected discovery lineage".into());
                }
                let resource=&source["resource"];self.source_at(operative::field(resource,"namespace")?,operative::field(resource,"revision")?)?;
                let mut query=resource.clone();query["id"]=resource["object"].clone();query["operation"]=json!("resourceInfo");
                let info=self.query_metered(&query,b,cancel.clone())?["info"].clone();
                if info["sha256"]!=hash||info["size"]!=bytes||info["mime"]!=mime{return Err("E_INTEGRITY: acquired original native resource pin".into());}
                if source["notBefore"].as_u64().is_none_or(|t|t>now)||source["expires"].as_u64().is_none_or(|t|t<=now)||source["purposes"].as_array().is_none_or(|a|!a.iter().any(|p|p=="research")){return Err("E_PERMISSION: current original research rights required".into());}
                if (action["media"]=="image"&&!mime.starts_with("image/"))||(action["media"]=="text"&&!crate::native_session::input::research_text_mime(&mime)){return Err("E_TYPE: original source does not match the requested modality".into());}
                let row=json!({"locator":body["locator"],"sourceGroup":source["sourceGroup"],"goal":action["goal"],"media":action["media"],
                    "source":source,"receipt":digest});
                append(s,"acquired",row)?;
                if let Some(plan)=s["capturePlans"].get_mut(&capture_key){plan["acceptedReceipt"]=json!(digest);}
                if action["media"]=="text"{
                    let windows=array(source,"windows",positive(c,"maximumWindows",4096)?)?;
                    let maximum=positive(c,"maximumWindows",4096)?;
                    if windows.is_empty()||array(s,"windows",maximum)?.len().saturating_add(windows.len())as u64>maximum{return Err("E_LIMIT: bounded native source windows".into());}
                    let mut prior_end=0u64;
                    for w in windows{
                        b.branch()?;
                        let start=w["startScalar"].as_u64().filter(|n|*n==prior_end).ok_or("E_EVIDENCE: contiguous original scalar windows required")?;
                        let end=w["endScalar"].as_u64().filter(|n|*n>start).ok_or("E_TYPE: original scalar end")?;
                        if end>bytes{return Err("E_EVIDENCE: scalar extent exceeds original byte extent".into());}
                        let mut context=json!({"sourceMime":mime,"representation":"literal-utf8","spanOrigin":"original-unicode-scalars"});
                        if let Some(structure)=w.get("sourceStructure"){
                            if structure.as_object().is_none_or(|o|o.len()!=3)||structure["lexicalOnly"]!=true||
                                !matches!(structure["format"].as_str(),Some("delimited-records"|"json-lexical"|"markup-lexical"|"markdown-lines"|"literal-lines"))||
                                !matches!(structure["endBoundary"].as_str(),Some("lexical-boundary"|"bounded-fragment"|"original-end")){
                                return Err("E_EVIDENCE: bounded literal source structure metadata".into());
                            }
                            context["sourceStructure"]=structure.clone();
                        }
                        append(s,"windows",json!({"source":capture::reader_resource(source)?,"sourceSha256":hash,"locale":source["locale"],"startScalar":start,"endScalar":end,"linguisticContext":context}))?;
                        prior_end=end;
                    }
                    if s["capturePlans"].get(&capture_key).is_none(){
                        self.verify_transport_text_extent(source,prior_end,b,cancel)?;
                    }
                    for h in source["proofHandles"].as_array().into_iter().flatten(){
                        if !array(s,"proofHandles",4096)?.contains(h){append(s,"proofHandles",h.clone())?;}
                    }
                    s["needsReconciliation"]=json!(true);
                }else if action["media"]=="image"{
                    // A portrait retrieval is deliberately unverified until
                    // native independent identity comparison establishes it.
                    if let Some(key)=portrait_transport_candidate(s,action,b)?{
                        let list=object(s,"portraits")?.entry(key).or_insert_with(||json!([]));
                        list.as_array_mut().ok_or("E_INTEGRITY: portrait alternatives")?.push(json!({"source":source,"receipt":digest,"identityVerified":false}));
                    }
                }else{return Err("E_TYPE: research acquisition modality".into());}
            }else{return Err("E_OPERATION: unknown pending discovery operation".into());}
        }else if body["status"]!="unavailable"{return Err("E_TYPE: Nexus research result state".into());}
        // Preserve the actual signature and attested original/source rights,
        // not only a digest which cannot be audited after a restart.
        if s["transportReceipts"].is_null(){s["transportReceipts"]=json!({});}
        object(s,"transportReceipts")?.insert(digest.clone(),receipt.clone());
        append(s,"history",json!({"kind":action["kind"],"goal":action["goal"],"locator":action["locator"],"continuation":action["continuation"],"previousDiscoveryPin":action["previousDiscoveryPin"],"receipt":digest,"status":body["status"]}))?;
        append(s,"receipts",json!(digest))?;s["pending"]=Value::Null;s["phase"]=json!("investigating");Ok(())
    }
    fn current_review_sources(&self,s:&mut Value,b:&mut Budget<'_>)->Result<()>{
        // A live original may expire between display and the CAS. Recompute
        // from the captured occurrences, never the saved sourceRecovery hint.
        if s["identityGroupingReviewRequired"]==true{return Err("E_PENDING: replan separate Character identities and review again".into());}
        if s["recoveryRequiresReplan"]==true{return Err("E_PENDING: original evidence requires replanning".into());}
        let required=self.research_capture_recovery_keys(s,b)?;
        if !required.as_array().ok_or("E_INTEGRITY: original review frontier")?.is_empty(){
            return Err("E_PENDING: restore exact original research evidence before owner review".into());
        }
        s["sourceRecovery"]=required;Ok(())
    }
    fn research_advance(&self,c:&Value,s:&mut Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        if s["phase"]=="review"&&s["identityGroupingReviewRequired"]==true{s["phase"]=json!("investigating");}
        if matches!(s["phase"].as_str(),Some("awaiting-host"|"review"|"approved"|"admitting"|"admitted")){return Ok(());}
        if s["phase"]!="investigating"{return Err("E_STATE: research is not active".into());}
        let required=self.research_capture_recovery_keys(s,b)?;
        let pending=!required.as_array().ok_or("E_INTEGRITY: source recovery frontier")?.is_empty();
        s["sourceRecovery"]=required;
        if pending{return Ok(());}
        if s["needsReconciliation"]==true{
            let (handles,expected)=text_proof_frontier(c,s,b)?;
            let result=self.research_invoke("reconcile",json!({"provider":c["linguisticProvider"],"request":{"sources":s["windows"],"correspondences":[],"proofHandles":handles}}),b,cancel)?;
            if result["reconciliation"]["schema"]!="asterion.factual-reconciliation/1"{return Err("E_INTEGRITY: actual native factual reconciliation".into());}
            verify_text_proofs(&result["reconciliation"],&handles,&expected,b)?;
            s["reconciliation"]=result["reconciliation"].clone();s["reconciliationReceipt"]=result["receipt"].clone();
            s["needsReconciliation"]=json!(false);return Ok(());
        }
        self.research_plan(c,s,b,cancel)
    }
    pub(super) fn research(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        if q.get("namespace").is_some_and(|v|v!=self.source.namespace())||q.get("consumerRevision").is_some_and(|v|v!=self.source.revision()){
            return Err("E_STALE: contextual research receiver pin changed".into());
        }
        let c=self.research_configuration()?;let id=label(q,"run",128)?;
        let op=label(q,"operation",64)?;
        if op.starts_with("population"){return self.research_population(&c,q,&id,&op,b,&cancel);}
        if id=="research-preferences"||id.starts_with("research-population-"){
            return Err("E_PERMISSION: reserved research checkpoint role".into());
        }
        let work=Work::open(&c,&id,!matches!(op.as_str(),"inspect"|"hostPreflight"|"receiptDigest"|"sourceHostPreflight"|"captureDigest"|"captureStatus"|"sourceRequirements"|"canonicalHostPreflight"|"canonicalReceiptDigest"))?;
        let current=work.load(self.source.namespace(),&self.trust,b)?;
        let scope=scope(self,&c)?;
        let mut s=if let Some(s)=current{
            if s["scope"]!=scope||s["baseline"]!=self.source.revision(){return Err("E_REBASE_REQUIRED: research producer or host scope changed".into());}
            s
        }else{
            if op!="start"{return Err("E_UNAVAILABLE: actual research checkpoint".into());}
            let reference=label(q,"reference",2048)?;let mode=label(q,"mode",32)?;let locale=label(q,"locale",64)?;
            let series_hint=if q.get("seriesHint").is_some(){
                if mode!="character-subject"{return Err("E_SCOPE: series hint belongs only to a Character subject".into());}
                Some(label(q,"seriesHint",512)?)
            }else{None};
            let mut reference=reference;let series_scope=if mode=="update-characters"{
                let code=label(q,"series",128)?;let actual=self.research_catalog(&c,"SE","get",&code,b)?;
                let rows=array(&actual,"entries",1)?;let row=rows.first().ok_or("E_UNAVAILABLE: exact retained SE")?;
                if row["lifecycle"]=="retired"{return Err("E_PERMISSION: retired series".into());}
                reference=label(row,"canonicalName",2048)?;code
            }else if mode=="add-series"{operative::digest("research-series-scope",&json!({"reference":reference,"locale":locale}))?}
            else if mode=="character-subject"{
                if q.get("series").is_some(){return Err("E_SCOPE: Character subject is not a series selector".into());}
                let mut scope=json!({"reference":reference,"locale":locale});
                if let Some(hint)=&series_hint{scope["seriesHint"]=json!(hint);}
                operative::digest("research-character-subject-scope",&scope)?
            }else{return Err("E_TYPE: research mode".into());};
            let mut objective=json!({"reference":reference,"locale":locale,"mode":mode,"seriesScope":series_scope});
            if let Some(hint)=series_hint{objective["seriesHint"]=json!(hint);}
            json!({"id":id,"owner":self.source.namespace(),"baseline":self.source.revision(),"scope":scope,"sequence":0,
                "phase":"investigating","objective":objective,
                "pending":null,"proposal":null,"proposalDigest":null,"decisions":{},"decisionBindings":{},"staleSelections":[],"withdrawnSelections":[],"identityChoices":{},"placementDecision":null,"submission":null,"admission":null,
                "canonicalMatches":{},"seriesLookups":{},"portraits":{},"history":[],"discoveries":[],"acquired":[],"windows":[],"proofHandles":[],
                "receipts":[],"transportReceipts":{},"capturePlans":{},"sourceRecovery":[],"recoveryRequiresReplan":false,"reconciliation":null,"needsReconciliation":false,"frontierExhausted":false,"boundedStop":null})
        };
        if s["decisionBindings"].is_null(){s["decisionBindings"]=json!({});}
        if s["staleSelections"].is_null(){s["staleSelections"]=json!([]);}
        if matches!(s["phase"].as_str(),Some("investigating"|"review"))&&legacy_identity_grouping(&s["proposal"],b)?{
            s["identityGroupingReviewRequired"]=json!(true);
            s["recoveryRequiresReplan"]=json!(true);
        }
        if op=="inspect"{
            if matches!(s["phase"].as_str(),Some("investigating"|"awaiting-host"|"review"|"submitted"|"approved"|"admitting"|"admitted")){
                let live=crate::native_program::value_bytes(&s,b.limits.memory_bytes,0)?;
                let _memory=self.reserve_external(live.saturating_mul(2).saturating_add(65536))?;
                // The signed checkpoint is historical; a reopened session may
                // have different live original capabilities. Population and the
                // existing host recovery driver need the current compact state.
                s["sourceRecovery"]=self.research_capture_recovery_keys(&s,b)?;
                return report(&s,b);
            }
            return report(&s,b);
        }
        if op=="sourceRequirements"{
            let result=json!({"protocol":"asterion.native-research-source-recovery/1","run":s["id"],"sequence":s["sequence"],
                "sources":self.research_capture_requirements(&s,b)?,"canonicalWrite":false});
            b.output(&result)?;return Ok(result);
        }
        if op!="start"&&q["expectedSequence"]!=s["sequence"]{return Err("E_CONFLICT: research checkpoint changed; inspect current sequence".into());}
        let live=crate::native_program::value_bytes(&s,b.limits.memory_bytes,0)?;
        let _memory=self.reserve_external(live.saturating_mul(2).saturating_add(65536))?;
        if op=="sourceHostPreflight"{return self.research_source_preflight(&c,&s,q,b);}
        if op=="captureDigest"{return self.research_capture_digest(&c,&s,q,b);}
        if op=="captureStatus"{
            let key=label(q,"captureKey",64)?;let plan=s["capturePlans"].get(&key).ok_or("E_UNAVAILABLE: reserved original capture")?;
            let result=json!({"run":s["id"],"sequence":s["sequence"],"captureKey":key,"source":plan["source"],"acceptedReceipt":plan["acceptedReceipt"],
                "nativeIdentity":plan["identity"],"pin":plan["pin"]});
            b.output(&result)?;return Ok(result);
        }
        if op=="portraitCalibrationCases"{return self.research_portrait_calibration_cases(&c,&s,q,b);}
        if op=="portraitCalibrationRequirements"{return self.research_portrait_calibration_requirements(&c,&s,q,b);}
        if op=="capturePortraitPrediction"{
            let result=self.research_capture_portrait_prediction(&c,&work,&mut s,q,b,&cancel)?;
            b.output(&result)?;return Ok(result);
        }
        if op=="captureOriginal"{
            let mut result=self.research_capture_original(&c,&work,&mut s,q,b,&cancel)?;
            work.save(&mut s,self.signing.as_ref().ok_or("E_AUTHORITY: research checkpoint owner")?,&c,b)?;
            result["sequence"]=s["sequence"].clone();b.output(&result)?;return Ok(result);
        }
        if op=="hostPreflight"{return self.research_host_preflight(&c,&s,&q["proof"],b);}
        if op=="receiptDigest"{return self.research_receipt_digest(&c,&s,&q["result"],b);}
        if op=="canonicalHostPreflight"{return self.research_canonical_preflight(&c,&s,&q["proof"],b);}
        if s["objective"]["mode"]=="character-subject"&&(!c["webOriginalCapture"].is_object()||!c["nexusOriginalCapture"].is_null()){
            return Err("E_PERMISSION: Character subject research requires exact authorized HTTPS-only sources".into());
        }
        if op=="canonicalReceiptDigest"{return self.research_canonical_digest(&c,&s,&q["receipt"],b);}
        match op.as_str(){
            "canonicalHandoff"=>self.research_canonical_handoff(&c,&mut s,&q["receipt"],b)?,
            "start"=>{if (q["mode"]=="character-subject"&&q.get("series").is_some())||q["mode"]!=s["objective"]["mode"]||q["locale"]!=s["objective"]["locale"]||q.get("seriesHint")!=s["objective"].get("seriesHint")||(matches!(q["mode"].as_str(),Some("add-series"|"character-subject"))&&q["reference"]!=s["objective"]["reference"])||(q["mode"]=="update-characters"&&q["series"]!=s["objective"]["seriesScope"]){return Err("E_CONFLICT: research run already belongs to another request".into());}},
            "advance"=>{if s["phase"]=="submitted"{self.research_learn(&c,&s,b,&cancel)?;s["phase"]=json!("approved");}else{self.research_advance(&c,&mut s,b,&cancel)?;}},
            "handoff"=>self.research_handoff(&c,&mut s,&q["receipt"],b,&cancel)?,
            "review"=>{if !matches!(s["phase"].as_str(),Some("investigating"|"review"))||s["proposal"].is_null()||s["recoveryRequiresReplan"]==true{return Err("E_STATE: no actual research proposal to review".into());}
                self.current_review_sources(&mut s,b)?;s["phase"]=json!("review");},
            "continueResearch"=>{if s["phase"]!="review"{return Err("E_STATE: review is not active".into());}s["phase"]=json!("investigating");},
            "select"=>{if s["phase"]!="review"||q["proposalDigest"]!=s["proposalDigest"]||c["ownerSubmissionGrant"]!=true{return Err("E_PERMISSION: exact owner roster review".into());}
                let decision=label(q,"decision",32)?;if !matches!(decision.as_str(),"include"|"exclude"|"undecided"){return Err("E_TYPE: owner decision".into());}
                if decision!="undecided"{self.current_review_sources(&mut s,b)?;}
                let keys=array(q,"keys",positive(&c,"maximumCandidates",4096)?)?;
                for key in keys{let key=key.as_str().ok_or("E_TYPE: candidate key")?;
                    let current=array(&s["proposal"],"candidates",4096)?.iter().find(|r|r["key"]==key);
                    let Some(candidate)=current else{
                        // A disappeared candidate can only have its prior
                        // decision withdrawn; no new inclusion or exclusion.
                        if decision!="undecided"||s["decisions"].get(key).is_none(){
                            return Err("E_SCOPE: candidate not in actual proposal".into());
                        }
                        let prior=s["decisions"][key].clone();let binding=s["decisionBindings"][key].clone();
                        if s["withdrawnSelections"].is_null(){s["withdrawnSelections"]=json!([]);}
                        append(&mut s,"withdrawnSelections",json!({"key":key,"priorDecision":prior,"reviewedCandidate":binding,"proposalDigest":q["proposalDigest"]}))?;
                        object(&mut s,"decisions")?.remove(key);object(&mut s,"decisionBindings")?.remove(key);
                        object(&mut s,"identityChoices")?.remove(key);
                        s["staleSelections"].as_array_mut().ok_or("E_INTEGRITY: stale selections")?.retain(|v|v!=key);
                        continue;
                    };
                    let binding=operative::digest("native-research-reviewed-candidate",candidate)?;
                    let same_review=s["decisionBindings"][key]==binding;
                    object(&mut s,"decisions")?.insert(key.to_owned(),json!(decision));
                    object(&mut s,"decisionBindings")?.insert(key.to_owned(),json!(binding));
                    if decision=="include"{
                        if let Some(choice)=q["identityChoices"].get(key){object(&mut s,"identityChoices")?.insert(key.to_owned(),choice.clone());}
                        else if !same_review{object(&mut s,"identityChoices")?.remove(key);}
                    }else{object(&mut s,"identityChoices")?.remove(key);}
                    s["staleSelections"].as_array_mut().ok_or("E_INTEGRITY: stale selections")?.retain(|v|v!=key);
                }
            },
            "placement"=>{if s["phase"]!="review"||q["proposalDigest"]!=s["proposalDigest"]||c["ownerSubmissionGrant"]!=true{return Err("E_PERMISSION: exact owner series placement review".into());}
                self.current_review_sources(&mut s,b)?;
                self.research_choose_placement(&c,&mut s,&q["placement"],b)?;
            },
            "submit"=>{if s["phase"]!="review"||q["proposalDigest"]!=s["proposalDigest"]||c["ownerSubmissionGrant"]!=true||s["placementDecision"].is_null()||s["recoveryRequiresReplan"]==true{return Err("E_PERMISSION: explicit owner submission of reviewed series and roster".into());}
                self.current_review_sources(&mut s,b)?;
                let decisions=self.research_frozen_decisions(&c,&s,b)?;
                let body=json!({"protocol":"asterion.research-owner-submission/1","run":id,"producer":s["owner"],"revision":s["baseline"],"scope":scope,
                    "proposalDigest":s["proposalDigest"],"objective":s["objective"],"placement":s["placementDecision"],"decisions":decisions,
                    "taxonomy":c["taxonomy"],"sourceAssertions":s["proposal"]["sourceAssertions"],"ownerAuthorized":true});
                s["submission"]=sign(self.signing.as_ref().ok_or("E_AUTHORITY: research owner signature")?,"native-research-owner-submission",&body,b)?;
                s["phase"]=json!("submitted");
            },
            "admit"=>{
                let expected=q.get("proposalDigest").filter(|value|!value.is_null());
                if expected.is_some_and(|digest|digest!=&s["proposalDigest"]||digest!=&s["submission"]["body"]["proposalDigest"]){
                    return Err("E_CONFLICT: exact reviewed proposal changed before canonical admission".into());
                }
                if s["phase"]=="submitted"{
                    if expected.is_none()||c["ownerSubmissionGrant"]!=true||c["canonicalAdmissionGrant"]!=true||
                        s["recoveryRequiresReplan"]==true{
                        return Err("E_PERMISSION: an exact signed submission and separate K07 admission grant are required".into());
                    }
                    // Verify the exact submitted owner statement through the
                    // existing signed preference continuation. Preserve a
                    // recoverable approved checkpoint before any K07 write.
                    self.research_learn(&c,&s,b,&cancel)?;
                    s["phase"]=json!("approved");
                }else{self.research_admit(&c,&work,&mut s,b,&cancel)?;}
            },
            "incorporateCollection"=>{
                let collection=label(q,"collectionRun",128)?;
                if s["phase"]!="admitted"||c["ownerSubmissionGrant"]!=true||c["canonicalAdmissionGrant"]!=true{
                    return Err("E_PERMISSION: only the exact admitted research run may retain its collection outcome".into());
                }
                let submission=pin(&s["admission"],"submission")?;
                let prior=&s["observedOperativeCollection"];
                if !prior.is_null(){
                    if prior["collectionRun"]!=collection||prior["submission"]!=submission{
                        return Err("E_CONFLICT: this research run already retains a different collection completion".into());
                    }
                    return report(&s,b);
                }
                let queue=&s["admission"]["constructionQueue"];
                let body=&queue["body"];
                if body["submission"]!=submission||body["run"]!=id||body["ownerAuthorized"]!=true{
                    return Err("E_AUTHORITY: retained construction roster differs from its admitted submission".into());
                }
                verify_statement(&self.trust,self.source.namespace(),"native-research-construction-queue",body,&queue["proof"])?;
                let ids=array(body,"identities",4096)?;
                if ids.is_empty(){return Err("E_EVIDENCE: exact nonempty approved Character roster required".into());}
                let count=ids.len() as u64;
                let identity_digest=operative::digest("native-research-construction-identities",&body["identities"])?;
                // No effects or caller-supplied receipt. Reobserve the exact
                // native journal; its readback validates the signed census
                // against the final indexed sweep and actual current K07.
                let actual=self.collection(&json!({"method":"nativeCollection","operation":"inspect","run":collection}),b,cancel.clone())?;
                if actual["protocol"]!="asterion.native-collection/1"||actual["run"]!=collection||
                    actual["producer"]!=s["owner"]||actual["producerRevision"]!=s["baseline"]||
                    actual["approvedResearchRun"]!=id||actual["approvedResearchSubmission"]!=submission||
                    actual["approvedResearchIdentities"]!=identity_digest||actual["status"]=="cancelled"||
                    actual["populationComplete"]!=false||actual["approvedSubsetComplete"]!=true||
                    actual["taxonomy"]["namespace"]!=body["taxonomy"]["namespace"]||
                    actual["entries"]!=count||actual["census"]["frozenEntries"]!=count||
                    actual["census"]["countMatches"]!=true||actual["census"]["revision"]!=actual["sweepRevision"]{
                    return Err("E_PENDING: exact approved collection does not yet have independently verified operative completion".into());
                }
                let observed=json!({"protocol":"asterion.research-operative-collection/1","collectionRun":collection,"submission":submission,
                    "identityDigest":identity_digest,"identities":count,"taxonomyNamespace":actual["taxonomy"]["namespace"],
                    "sweepRevision":actual["sweepRevision"],"censusDigest":operative::digest("native-research-observed-collection-census",&actual["census"])?,
                    "approvedSubsetCompleteAtObservation":true,"populationComplete":false,"historicalObservation":true});
                s["observedOperativeCollection"]=observed;
            },
            "renewConstructionQueue"=>self.research_renew_construction_queue(&c,&mut s,b)?,
            "cancel"=>{if matches!(s["phase"].as_str(),Some("submitted"|"approved"|"admitting"|"admitted")){return Err("E_PERMISSION: submitted owner approval cannot be silently cancelled".into());}s["phase"]=json!("cancelled");},
            _=>return Err("E_OPERATION: native research lifecycle".into())
        }
        work.save(&mut s,self.signing.as_ref().ok_or("E_AUTHORITY: research checkpoint owner")?,&c,b)?;
        report(&s,b)
    }
}

#[cfg(test)]
mod future_research_effect_fixtures{
    use super::*;
    #[test]fn optional_character_absence_retains_exact_pin_and_retries_only_after_restoration(){
        let owner="92b24d28-f821-4a14-8df9-7aea5b2de1fc";
        let mut h=json!({"namespace":owner,"revision":"a".repeat(64),
            "object":format!("{owner}:b22d8e05-1c71-4040-8354-8e74397879dc"),"generation":0});
        assert!(portrait_character_pin(&h,"E09","E08","K07").is_ok());
        assert!(portrait_character_pin(&h,"E09",owner,"K07").is_err());
        h["generation"]=json!("0");assert!(portrait_character_pin(&h,"E09","E08","K07").is_err());
        let mut row=json!({"identityVerified":false,"nativeIdentityWitness":{
            "verificationKind":"independent-canonical-Character","absentCharacterWords":[1,4]}});
        assert!(!needs_portrait_comparison(&row,&[1,4]));
        assert!(!needs_portrait_comparison(&row,&[3,4]));
        assert!(needs_portrait_comparison(&row,&[1,0]));
        row["identityVerified"]=json!(true);assert!(!needs_portrait_comparison(&row,&[0,0]));
    }
    #[test]fn collection_handoff_requires_the_exact_admitted_owner_queue(){
        let mut state=json!({"id":"population-child-one","owner":"creator","baseline":"e09-pin","scope":"scope",
            "phase":"admitted","admission":{"submission":"scope-of-owner-review","constructionQueue":{"body":{
                "protocol":"asterion.research-approved-construction/1","run":"population-child-one","producer":"creator",
                "revision":"e09-pin","submission":"scope-of-owner-review","ownerAuthorized":true},"proof":{"installed":"separately-verified"}}}});
        let check=|s:&Value|admitted_collection_envelopes(s,"population-child-one","creator","e09-pin","scope");
        assert!(check(&state).is_ok());
        state["phase"]=json!("approved");assert!(check(&state).is_err());
        state["phase"]=json!("admitted");state["constructionQueueRenewalRequired"]=json!(true);
        assert!(check(&state).is_err());
        state["constructionQueueRenewalRequired"]=json!(false);
        state["admission"]["constructionQueue"]["body"]["submission"]=json!("other-selection");
        assert!(check(&state).is_err());
    }
    #[test]fn new_distinct_owner_choice_controls_only_its_exact_reinvestigated_portrait(){
        let mut state=json!({"decisions":{"a":"include","b":"include"},
            "decisionBindings":{"a":"previous-review","b":"separate-review"},
            "identityChoices":{"a":{"mode":"new","distinctFromMatches":true},"b":{"mode":"existing"}}});
        assert!(owner_selected_distinct_portrait(&state,"a"));
        assert!(!owner_selected_distinct_portrait(&state,"b"));
        assert!(!owner_selected_distinct_portrait(&state,"missing"));
        state["decisionBindings"]["a"]=Value::Null;
        assert!(!owner_selected_distinct_portrait(&state,"a"));
        state["decisionBindings"]["a"]=json!("renewed-review");
        state["decisions"]["a"]=json!("exclude");
        assert!(!owner_selected_distinct_portrait(&state,"a"));
    }
    #[test]fn independent_proofs_follow_acquired_originals_and_require_a_matching_signed_anchor(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let hash="ab".repeat(32);let other="cd".repeat(32);
        let ns=NamespaceId::mint().unwrap();
        let handle=json!({"namespace":ns.to_string(),"revision":"ef".repeat(32),"object":SemanticId::mint(ns).unwrap().to_string()});
        let mut c=json!({"proofHandlesBySha256":{}});
        c["proofHandlesBySha256"][hash.as_str()]=json!([handle]);
        c["proofHandlesBySha256"][other.as_str()]=json!([{"unselected":true}]);
        let s=json!({"proofHandles":[],"acquired":[{"media":"image","source":{"sha256":other}},
            {"media":"text","source":{"sha256":hash}},{"media":"text","source":{"sha256":hash}}]});
        assert!(text_proof_frontier(&json!({}),&s,&mut b).unwrap().0.is_empty());
        let (handles,expected)=text_proof_frontier(&c,&s,&mut b).unwrap();
        assert_eq!(handles,vec![handle.clone()]);assert_eq!(expected,vec![(0,hash.clone())]);
        let mut response=json!({"proofs":[{"receipt":handle,"anchor":{"sha256":hash}}]});
        verify_text_proofs(&response,&handles,&expected,&mut b).unwrap();
        response["proofs"][0]["anchor"]["sha256"]=json!(other);
        assert!(verify_text_proofs(&response,&handles,&expected,&mut b).is_err());
        response["proofs"][0]["anchor"]["sha256"]=json!(hash);
        response["proofs"][0]["receipt"]["revision"]=json!("00".repeat(32));
        assert!(verify_text_proofs(&response,&handles,&expected,&mut b).is_err());
        c["proofHandlesBySha256"][hash.as_str()][0]["lineage"]=json!("caller assertion");
        assert!(text_proof_frontier(&c,&s,&mut b).is_err());
    }
    #[test]fn prior_unpinned_roster_requires_replan_without_modifying_the_checkpoint(){
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{memory_bytes:1<<20,work:1<<20,..Default::default()},&cancel);
        let old=json!({"candidates":[{"key":"old-name-group","identityAlternatives":[],"portraits":[{"receipt":"historical-proof"}]}]});
        let unchanged=old.clone();
        assert!(legacy_identity_grouping(&old,&mut b).unwrap());
        assert_eq!(old,unchanged);
        let current=json!({"candidates":[{"key":"source-a","identityAlternatives":[],"identityGrouping":"exact-pins-or-original-mentions/1"},
            {"key":"source-b","identityAlternatives":[],"identityGrouping":"exact-pins-or-original-mentions/1"}]});
        assert!(!legacy_identity_grouping(&current,&mut b).unwrap());
        assert!(!legacy_identity_grouping(&json!({"candidates":[{"key":"same-pinned-id","identityAlternatives":["CH:alex"]}]}),&mut b).unwrap());
    }
    #[test]fn same_name_portrait_handoff_keeps_the_exact_candidate(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let first="ab".repeat(32);let second="cd".repeat(32);
        let mut state=json!({"objective":{"reference":"Series"},"proposal":{
            "candidates":[{"name":"Same","key":first},{"name":"Same","key":second}],
            "goals":[{"key":"signed-goal","kind":"image","role":"portrait","subject":"Series Same","candidateKey":first}]}});
        let mut action=json!({"goal":"signed-goal","candidateKey":first});
        assert_eq!(portrait_transport_candidate(&state,&action,&mut b).unwrap().as_deref(),Some(first.as_str()));
        action["candidateKey"]=json!(second);
        assert!(portrait_transport_candidate(&state,&action,&mut b).is_err());
        action.as_object_mut().unwrap().remove("candidateKey");
        state["proposal"]["goals"][0].as_object_mut().unwrap().remove("candidateKey");
        assert!(portrait_transport_candidate(&state,&action,&mut b).unwrap().is_none());
        state["proposal"]["candidates"].as_array_mut().unwrap().pop();
        assert_eq!(portrait_transport_candidate(&state,&action,&mut b).unwrap().as_deref(),Some(first.as_str()));
    }
    #[test]fn signed_source_budget_is_checked_before_requesting_the_next_original(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let mut c=json!({"maximumSources":2,"maximumWindows":1,"maximumOriginalBytes":17});
        let mut s=json!({"acquired":[{"source":{"bytes":10}}],"windows":[{}],
            "discoveries":[{"pin":"p","goal":"g","hits":[{"id":"h","locator":"l","originalPin":{"originalBytes":8}}]}]});
        let mut a=json!({"kind":"acquire","media":"image","goal":"g","hit":"h","locator":"l","discoveryPin":"p"});
        let room=ResearchRoom::remaining(&c,&s,&mut b).unwrap();
        assert_eq!(room.stop(&s,&a).unwrap(),Some("maximumOriginalBytes"));
        s["discoveries"][0]["hits"][0]["originalPin"]["originalBytes"]=json!(7);
        assert_eq!(room.stop(&s,&a).unwrap(),None);
        a["media"]=json!("text");assert_eq!(room.stop(&s,&a).unwrap(),Some("maximumWindows"));
        c["maximumSources"]=json!(1);
        assert_eq!(ResearchRoom::remaining(&c,&s,&mut b).unwrap().stop(&s,&a).unwrap(),Some("maximumSources"));
        c["maximumOriginalBytes"]=json!(9);assert!(ResearchRoom::remaining(&c,&s,&mut b).is_err());
    }
    #[test]fn acquisition_requires_exact_retained_hit_and_locator(){
        let pin="ab".repeat(32);
        let state=json!({"discoveries":[{"pin":pin,"goal":"g","hits":[{"id":"h","locator":"original","sourceGroup":"work"}]}]});
        let mut action=json!({"kind":"acquire","goal":"g","media":"image","discoveryPin":pin,"hit":"h","locator":"original"});
        assert!(validate_research_action(&state,&action).is_ok());
        action["locator"]=json!("substituted");assert!(validate_research_action(&state,&action).is_err());
    }
    #[test]fn continuation_requires_exact_previous_page(){
        let state=json!({"discoveries":[{"pin":"page-a","goal":"g","continuation":"next"}]});
        let mut action=json!({"kind":"discover","goal":"g","media":"text","query":"q","locale":"en","previousDiscoveryPin":"page-a","continuation":"next"});
        assert!(validate_research_action(&state,&action).is_ok());
        action["continuation"]=json!("unobserved");assert!(validate_research_action(&state,&action).is_err());
    }
}
