//! Owner-approved roster allocation. The signed work journal holds provisional
//! proposals and durable intents; K07 alone owns all permanent identities.
use super::*;

fn entry_id(row:&Value)->Result<String>{label(row,"canonicalId",crate::canonical_catalog::CHARACTER_ID_BYTES)}
fn canonical_names(row:&Value)->Result<BTreeSet<String>>{
    let mut names=BTreeSet::from([crate::canonical_series::normalize(&label(row,"canonicalName",2048)?)?]);
    for alias in array(row,"aliases",4096)?{
        let text=alias.as_str().or_else(||alias["text"].as_str()).ok_or("E_TYPE: actual canonical alias")?;
        names.insert(crate::canonical_series::normalize(text)?);
    }Ok(names)
}
fn endpoint_matches(endpoint:&Value,row:&Value,authority:&Value)->Result<bool>{
    if endpoint["kind"]=="pinned-correspondence"{
        return Ok(endpoint["namespace"]==authority["namespace"]&&(endpoint["id"]==row["object"]||endpoint["id"]==row["canonicalId"]));
    }
    let text=match endpoint["kind"].as_str(){
        Some("local-source-mention")=>endpoint["anchor"]["literal"].as_str(),
        Some("exact-literal"|"pinned-typed-value")=>endpoint["value"].as_str(),
        _=>None};
    if let Some(text)=text{Ok(canonical_names(row)?.contains(&crate::canonical_series::normalize(text)?))}else{Ok(false)}
}
fn series_member(row:&Value,series:&str)->bool{
    row["series_code"]==series||row["relationships"].as_array().is_some_and(|links|links.iter().any(|link|
        link["target"]["canonicalNamespace"]=="SE"&&link["target"]["canonicalId"]==series))
}
// Global alias results stay in the proposal, including same-name entries
// from other Series. Only exact active members of the selected Series may
// determine the portrait route or anchor an existing CH in an update.
pub(super) fn portrait_match_in_scope(objective:&Value,row:&Value)->bool{
    row["lifecycle"]=="active"&&(objective["mode"]!="update-characters"||
        objective["seriesScope"].as_str().filter(|v|!v.is_empty()).is_some_and(|series|series_member(row,series)))
}
// A bootstrap witness compares original works, not existing Character files.
pub(super) fn bootstrap_anchor(objective:&Value,matches:&[Value])->Option<Value>{
    if objective["mode"]!="update-characters"{return None;}
    let series=objective["seriesScope"].as_str()?;
    let mut scoped=matches.iter().filter(|row|portrait_match_in_scope(objective,row));
    let row=scoped.next()?;
    if scoped.next().is_some()||row["associationStatus"]!="unassociated"||!row["character"].is_null(){
        return None;
    }
    if !crate::canonical_catalog::existing_character_spelling(row)||row["object"].as_str()?.is_empty(){return None;}
    Digest::from_str(row["entryDigest"].as_str()?).ok()?;
    Some(json!({"canonicalId":row["canonicalId"],"object":row["object"],"entryDigest":row["entryDigest"],"series":series}))
}
fn local_pending_rebase_frontier(action:&Value)->Result<(String,BTreeSet<String>,BTreeSet<String>)>{
    let code=label(action,"canonicalNamespace",8)?;
    if action["operation"]!="add"||!matches!(code.as_str(),"SE"|"CH"){
        return Err("E_PERMISSION: only an unchanged local staged SE or CH allocation can be rebound".into());
    }
    let entry=&action["entry"];
    let mut names=BTreeSet::from([label(entry,"canonicalName",2048)?]);
    for alias in array(entry,"aliases",4096)?{
        let text=alias.as_str().or_else(||alias["text"].as_str()).ok_or("E_TYPE: approved alias during K07 rebind")?;
        crate::canonical_series::normalize(text)?;
        names.insert(text.into());
    }
    let mut series=BTreeSet::new();
    if code=="CH"{
        series.insert(label(entry,"series_code",128)?);
        for link in array(entry,"relationships",4096)?{
            if link["target"]["canonicalNamespace"]!="SE"{return Err("E_PERMISSION: unsupported automatic local relationship rebind".into());}
            series.insert(label(&link["target"],"canonicalId",128)?);
        }
    }else if !action["parentId"].is_null(){
        series.insert(label(action,"parentId",128)?);
    }
    Ok((code,names,series))
}
fn local_pending_rebase_evidence(session:&NativeSession,frontier:&(String,BTreeSet<String>,BTreeSet<String>),b:&mut Budget<'_>)->Result<Value>{
    let profile=session.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual K07 profile")?.object.to_string();
    let row=session.source.record("objects",&profile,b)?.ok_or("E_INCOMPLETE: actual K07 scope")?;
    let taxonomy=&row["payload"]["data"]["taxonomy"];
    crate::canonical_catalog::require_mutable_native_view(taxonomy)?;
    if !taxonomy["externalAuthority"].is_null(){
        return Err("E_PERMISSION: external canonical authority requires its explicitly reviewed continuation".into());
    }
    let signers=session.source.reader.manifest().signatures.iter().map(|signature|signature.key).collect::<BTreeSet<_>>();
    let query=|mut request:Value,b:&mut Budget<'_>|->Result<Value>{
        request["revision"]=json!(session.source.revision());
        let result=crate::canonical_catalog::query(&session.source.reader,&request,&session.lease(),session.now,b)?;
        if result["revision"]!=session.source.revision()||result["complete"]!=true{
            return Err("E_INTEGRITY: exact authenticated K07 rebind query was not complete".into());
        }
        Ok(result)
    };
    let(code,names,series)=frontier;
    let definition=query(json!({"mode":"namespaces","name":code}),b)?;
    let mut definitions=array(&definition,"entries",4096)?.iter().filter(|row|row["canonicalNamespace"]==*code);
    let definition=definitions.next().filter(|row|row["state"]=="active"&&row["definition"].is_object())
        .ok_or("E_AUTHORITY: active exact allocation namespace required during K07 rebind")?;
    if definitions.next().is_some(){return Err("E_INTEGRITY: ambiguous active K07 allocation namespace".into());}
    let mut alternatives=BTreeMap::new();
    for name in names{
        b.branch()?;
        let resolved=query(json!({"mode":"resolve","canonicalNamespace":code,"name":name,"locale":"*","scope":"*"}),b)?;
        let mut rows=BTreeMap::new();
        for row in array(&resolved,"entries",4096)?{
            b.branch()?;
            if rows.insert(entry_id(row)?,pin(row,"entryDigest")?).is_some(){
                return Err("E_INTEGRITY: duplicate exact K07 rebind alias candidate".into());
            }
        }
        alternatives.insert(name,rows);
    }
    let mut parents=BTreeMap::new();
    for id in series{
        b.branch()?;
        let row=actual_entry(session,"SE",id,b)?;
        parents.insert(id,pin(&row,"entryDigest")?);
    }
    Ok(json!({"namespace":session.source.namespace(),"profile":profile,"signers":signers,"definition":definition["definition"],
        "nameAlternatives":alternatives,"seriesTargets":parents}))
}
// Only a row actually created under this same frozen submission may
// extend the owner's reviewed name alternatives. A different new owner,
// changed entry, or new external collision must force explicit review.
fn include_reviewed_peers(previous:&mut Value,current:&Value,admission:&Value,choice:&Value,b:&mut Budget<'_>)->Result<()>{
    if choice["distinctRoster"].is_null(){return Ok(());}
    pin(choice,"distinctRoster")?;
    let submission=pin(admission,"submission")?;
    let mut peers=BTreeMap::new();
    for(key,row)in admission["characters"].as_object().ok_or("E_INTEGRITY: exact approved CH peers")?{
        b.charge(1,0)?;
        let provenance=&row["researchProvenance"];
        if provenance["submission"]==submission&&provenance["candidate"]==key.as_str(){
            peers.insert(entry_id(row)?,pin(row,"entryDigest")?);
        }
    }
    for(name,actual)in current["nameAlternatives"].as_object().ok_or("E_INTEGRITY: exact live aliases")?{
        let expected=previous["nameAlternatives"].get_mut(name).and_then(Value::as_object_mut)
            .ok_or("E_INTEGRITY: retained owner name lookup")?;
        for(id,digest)in actual.as_object().ok_or("E_INTEGRITY: exact alias owners")?{
            b.charge(1,0)?;
            if !expected.contains_key(id)&&peers.get(id).is_some_and(|pin|digest.as_str()==Some(pin.as_str())){
                expected.insert(id.clone(),digest.clone());
            }
        }
    }
    Ok(())
}

impl NativeSession{
    fn check_reviewed_allocation(&self,c:&Value,s:&Value,current:&NativeSession,action:&Value,choice:&Value,b:&mut Budget<'_>)->Result<()>{
        let baseline=pin(&c["taxonomy"],"revision")?;
        if current.source.revision()==baseline{return Ok(());}
        let frontier=local_pending_rebase_frontier(action)?;
        let mut original=frontier.clone();
        let new_series=frontier.0=="CH"&&s["submission"]["body"]["placement"]["mode"]!="existing";
        if new_series{original.2.clear();}
        let mut prior={
            let (reviewed,_memory)=self.collection_taxonomy(c,Some(&baseline),false,b)?;
            local_pending_rebase_evidence(&reviewed,&original,b)?
        };
        let latest=local_pending_rebase_evidence(current,&frontier,b)?;
        if new_series{
            // The new Series was not present when this roster was reviewed.
            // Permit only the exact independently reopened admitted SE.
            let series=&s["admission"]["series"];
            let id=entry_id(series)?;
            prior["seriesTargets"][&id]=json!(pin(series,"entryDigest")?);
        }
        if frontier.0=="CH"{include_reviewed_peers(&mut prior,&latest,&s["admission"],choice,b)?;}
        if prior!=latest{
            return Err("E_REBASE_REQUIRED: canonical alternatives changed after owner review; no identity allocated".into());
        }
        Ok(())
    }
}

fn actual_entry(session:&NativeSession,code:&str,id:&str,b:&mut Budget<'_>)->Result<Value>{
    let result=crate::canonical_catalog::query(&session.source.reader,&json!({"revision":session.source.revision(),"canonicalNamespace":code,"mode":"get","canonicalId":id}),&session.lease(),session.now,b)?;
    let entries=array(&result,"entries",1)?;let row=entries.first().ok_or("E_UNAVAILABLE: actual approved canonical identity")?;
    if row["lifecycle"]=="retired"||entry_id(row)?!=id{return Err("E_STALE: approved canonical identity retired or changed".into());}Ok(row.clone())
}
fn check_admitted_selection(admission:&Value,series:&Value,characters:&BTreeMap<String,(String,String)>)->Result<()>{
    let series_id=entry_id(series)?;
    let selected=&admission["series"];
    if ["canonicalId","entryDigest","object"].iter().any(|key|selected[*key]!=series[*key]){
        return Err("E_REBASE_REQUIRED: selected Series changed during roster admission".into());
    }
    let rows=admission["characters"].as_object().ok_or("E_INTEGRITY: admitted Character roster")?;
    if rows.len()!=characters.len(){return Err("E_INTEGRITY: approved Character roster extent".into());}
    let mut seen=BTreeSet::new();
    for row in rows.values(){
        let id=entry_id(row)?;
        if !seen.insert(id.clone())||!series_member(row,&series_id)||
            !characters.get(&id).is_some_and(|(object,digest)|row["object"]==object.as_str()&&row["entryDigest"]==digest.as_str()){
            return Err("E_REBASE_REQUIRED: selected Character changed during roster admission".into());
        }
    }
    Ok(())
}

impl NativeSession{
    // Called on the exact K07, never a caller-provided row projection. A
    // sibling Series may change counters and unrelated leaves; it cannot
    // change the signed profile identity, authority, selected SE/CH leaves,
    // taxonomy semantics or any existing independent K01 association.
    pub(in crate::native_session) fn local_research_roster_digest(&self,series:&str,ids:&BTreeSet<String>,
        admission:Option<&Value>,b:&mut Budget<'_>)->Result<String>{
        let reader=&self.source.reader;
        let profile=reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: signed K07 profile")?.object.to_string();
        self.lease().select(&profile,"")?;
        let root=self.source.record("objects",&profile,b)?.ok_or("E_INCOMPLETE: signed K07 selection profile")?;
        let taxonomy=&root["payload"]["data"]["taxonomy"];
        crate::canonical_catalog::require_mutable_native_view(taxonomy)?;
        let current=actual_entry(self,"SE",series,b)?;
        let bound=crate::native_program::value_bytes(taxonomy,b.limits.memory_bytes,0)?
            .checked_add((ids.len() as u64).checked_mul(2048).ok_or("E_LIMIT: selected Character extent")?)
            .and_then(|n|n.checked_add(65536)).filter(|n|*n<=b.limits.memory_bytes/2)
            .ok_or("E_RESOURCE_EXHAUSTED: exact approved K07 roster binding")?;
        let _held=self.reserve_external(bound)?;
        b.charge(bound.div_ceil(16)+1,0)?;
        let available=b.limits.memory_bytes-bound;
        let characters=b.with_memory_cap(available,|b|
            crate::canonical_catalog::checked_research_characters(reader,taxonomy,ids,&self.lease(),self.now,b))?;
        if let Some(admission)=admission{check_admitted_selection(admission,&current,&characters)?;}
        let signers=reader.manifest().signatures.iter().map(|signature|signature.key).collect::<BTreeSet<_>>();
        operative::digest("native-research-local-roster/v1",&json!({
            "namespace":self.source.namespace(),"profile":profile,"signers":signers,
            "characterDefinition":taxonomy["canonicalIndex"]["namespaces"]["CH"]["definition"],
            "seriesDefinition":taxonomy["seriesIndex"]["source"]["definition"],
            "families":taxonomy["families"],"terms":taxonomy["terms"],"subjectOrder":taxonomy["subjectOrder"],
            "series":{"canonicalId":series,"object":current["object"],"entryDigest":current["entryDigest"]},
            "characters":characters}))
    }
}

// Pin identities remain exact and sorted. The spend is on the actual set
// and its canonical projection, not the number of repeated assertions.
fn pin_workspace(count:usize,b:&Budget<'_>)->Result<()>{
    if (count as u64).saturating_mul(512)>b.limits.memory_bytes/32{
        return Err("E_RESOURCE_EXHAUSTED: complete approved original pin set".into())
    }
    Ok(())
}
fn evidence(rows:&Value,b:&mut Budget<'_>)->Result<Vec<String>>{
    let mut pins=BTreeSet::new();
    for row in rows.as_array().ok_or("E_EVIDENCE: actual source assertions")?{
        b.charge(16,0)?;
        if row["contested"]!=true{
            let hash=pin(row,"sourceSha256")?;
            if !pins.contains(&hash){
                pin_workspace(pins.len().saturating_add(1),b)?;pins.insert(hash);
            }
        }
    }
    if pins.is_empty(){return Err("E_EVIDENCE: non-contested original source pins required".into());}
    Ok(pins.into_iter().collect())
}
fn approved_entry(row:&Value,choice:&Value,objective:&Value)->Result<Value>{
    let mode=label(choice,"mode",32)?;
    if mode=="existing"{
        let id=entry_id(choice)?;
        let matches=row["canonicalMatches"]["entries"].as_array().ok_or("E_EVIDENCE: actual K07 lookup alternatives")?;
        let matched=matches.iter().find(|r|r["canonicalId"]==id&&portrait_match_in_scope(objective,r))
            .ok_or("E_SCOPE: chosen CH is not an active reviewed alternative in the selected Series scope")?;
        Ok(json!({"mode":"existing","canonicalId":id,"entryDigest":matched["entryDigest"],"object":matched["object"]}))
    }else if mode=="new"{
        let matches=row["canonicalMatches"]["entries"].as_array().ok_or("E_EVIDENCE: actual K07 lookup alternatives")?;
        // A same-name distinct identity needs an explicit owner decision, not
        // an automatic duplicate. K07 remains responsible for allocation.
        if !matches.is_empty()&&choice["distinctFromMatches"]!=true{return Err("E_AMBIGUOUS: resolve existing CH alternatives or explicitly confirm distinct identity".into());}
        let mut result=json!({"mode":"new","distinctFromMatches":!matches.is_empty()});
        if !row["rosterNameOverlap"].is_null(){
            let overlap=pin(row,"rosterNameOverlap")?;
            if choice["distinctRoster"]!=overlap{
                return Err("E_AMBIGUOUS: confirm this new identity is separate from the exact overlapping roster candidates".into());
            }
            result["distinctRoster"]=json!(overlap);
        }
        Ok(result)
    }else{Err("E_TYPE: Character identity choice".into())}
}
fn reviewed_portrait(row:&Value,choice:&Value,identity:&Value,now:u64)->Result<Value>{
    let portraits=array(row,"portraits",4096)?;
    let explicit=choice["portraitSha256"].as_str();
    if let Some(hash)=explicit{Digest::from_str(hash)?;}
    let inspection=&choice["portraitInspection"];
    // An inspected original is an occurrence, not merely a byte digest.
    // Accept the receipt already carried by older clients' attestations.
    let requested=match (choice["portraitReceipt"].as_str(),inspection["receipt"].as_str()){
        (Some(a),Some(z)) if a!=z=>return Err("E_STALE: selected portrait receipt differs from the original preview".into()),
        (Some(a),_)|(_,Some(a))=>Some(a),
        _=>None,
    };
    if let Some(receipt)=requested{
        Digest::from_str(receipt)?;
        if explicit.is_none(){return Err("E_SCOPE: selected portrait receipt requires exact original digest".into());}
    }
    let compatible=|p:&Value|{
        let witness=&p["nativeIdentityWitness"];let source=&p["source"];
        p["identityVerified"]==true&&witness["identityVerified"]==true&&witness["canonicalWrite"]==false&&
        witness["originalSha256"]==source["sha256"]&&witness["source"]==source["resource"]&&
        source["notBefore"].as_u64().is_some_and(|n|n<=now)&&source["expires"].as_u64().is_some_and(|n|n>now)&&
        source["purposes"].as_array().is_some_and(|v|v.iter().any(|p|p=="research"))&&
        match identity["mode"].as_str(){
            Some("existing")=>(witness["verificationKind"]=="independent-canonical-Character"&&witness["identity"]==identity["canonicalId"])||
                (!identity["canonicalBootstrap"].is_null()&&witness["canonicalBootstrap"]==identity["canonicalBootstrap"]&&
                witness["verificationKind"]=="provisional-independent-reference"&&witness["provisionalCandidate"]==row["key"]&&
                witness["canonicalCharacterUsed"]==false&&witness["identity"].is_null()),
            Some("new")=>witness["verificationKind"]=="provisional-independent-reference"&&witness["provisionalCandidate"]==row["key"]&&
                witness["canonicalBootstrap"].is_null()&&witness["canonicalCharacterUsed"]==false&&witness["identity"].is_null(),
            _=>false
        }
    };
    let selected=if let Some(hash)=explicit{
        let mut alternatives=portraits.iter().filter(|p|p["source"]["sha256"]==hash&&
            requested.is_none_or(|receipt|p["receipt"]==receipt));
        let exact=alternatives.next().ok_or("E_SCOPE: selected portrait is not in the reviewed proposal")?;
        if alternatives.next().is_some(){return Err("E_AMBIGUOUS: select the exact retained portrait receipt".into());}
        Some(exact)
    }else{None};
    // Native recognition and owner visual inspection are separate.
    // Never auto-select a compatible original which the owner did not
    // explicitly review. The attestation is an owner decision, not a
    // claim that the runtime can observe a person's visual attention.
    let inspected=selected.is_some_and(|p|
        inspection["state"]=="owner-attested-original-preview"&&inspection["sha256"]==p["source"]["sha256"]&&
        inspection["receipt"]==p["receipt"]&&inspection["resource"]==p["source"]["resource"]);
    if !inspection.is_null()&&!inspected{return Err("E_STALE: owner portrait inspection must bind the exact selected original and retained receipt".into());}
    if let Some(p)=selected.filter(|p|inspected&&compatible(p)){
        return Ok(json!({"state":"native-identity-verified","sha256":pin(&p["source"],"sha256")?,
            "witnessDigest":operative::digest("research-reviewed-portrait-witness",&p["nativeIdentityWitness"])?,
            "receipt":p["receipt"],"ownerInspection":inspection,"independentlyAdmitted":false}));
    }
    // Owner inclusion is distinct from visual verification. Acknowledging a
    // missing or unresolved portrait never upgrades the portrait's evidence.
    if choice["acknowledgeUnverifiedPortrait"]!=true{
        return Err("E_EVIDENCE: reviewed identity has no compatible verified portrait; explicitly acknowledge unresolved or unavailable visual evidence".into());
    }
    Ok(json!({"state":if selected.is_some()||!portraits.is_empty(){"unverified"}else{"unavailable"},
        "sha256":selected.map(|p|p["source"]["sha256"].clone()),"ownerAcknowledged":true,
        "witnessDigest":null,"ownerInspection":if inspected{inspection.clone()}else{Value::Null},"independentlyAdmitted":false}))
}
/// Supporting images each carry an owner-reviewed exact preview. They must
/// independently match the same identity and are not new canonical assertions.
fn reviewed_supporting_portraits(row:&Value,choice:&Value,identity:&Value,primary:&Value,now:u64,b:&mut Budget<'_>)->Result<Vec<Value>>{
    let Some(selection)=choice.get("supportingPortraits") else{return Ok(Vec::new());};
    let selected=selection.as_array().ok_or("E_TYPE: individually reviewed supporting originals")?;
    let portraits=array(row,"portraits",4096)?;
    if selected.len()>portraits.len(){return Err("E_SCOPE: supporting images exceed retained proposal".into());}
    let mut roots=BTreeSet::new();
    if let Some(hash)=primary["sha256"].as_str(){roots.insert(hash.to_owned());}
    let mut out=Vec::new();
    let mut retained=0u64;
    for pick in selected{
        b.branch()?;
        if pick.as_object().is_none_or(|fields|fields.len()!=3||
            !fields.contains_key("portraitSha256")||!fields.contains_key("portraitReceipt")||!fields.contains_key("portraitInspection")){
            return Err("E_TYPE: exact inspected supporting portrait selection".into());
        }
        let reviewed=reviewed_portrait(row,pick,identity,now)?;
        if reviewed["state"]!="native-identity-verified"{return Err("E_EVIDENCE: supporting original must independently match the chosen identity".into());}
        let hash=pin(&reviewed,"sha256")?;
        if !roots.insert(hash){return Err("E_EVIDENCE: duplicate original bytes are not additional Character evidence".into());}
        let bytes=crate::native_program::value_bytes(&reviewed,b.limits.memory_bytes,0)?;
        retained=retained.checked_add(bytes).filter(|n|*n<=b.limits.memory_bytes/16)
            .ok_or("E_RESOURCE_EXHAUSTED: reviewed supporting Character evidence")?;
        out.push(reviewed);
    }
    Ok(out)
}

fn external_receipt_body(s:&Value,receipt:&Value)->Result<Value>{
    let pending=&s["admission"]["pending"];
    let request=&pending["externalRequest"];
    if s["phase"]!="admitting"||request["contract"]!="asterion.nexus-corpus/1"||s["admission"]["submission"].as_str().is_none(){
        return Err("E_STATE: no exact signed owner external canonical intent".into());
    }
    let mutation=&request["mutation"];
    let state=label(receipt,"state",32)?;
    if !matches!(state.as_str(),"pending"|"committed"|"unchanged"|"conflict"|"rejected")||
        receipt["idempotencyKey"]!=mutation["idempotencyKey"]{
        return Err("E_INTEGRITY: authority receipt does not answer the exact pending mutation".into());
    }
    pin(receipt,"mutationDigest")?;
    if matches!(state.as_str(),"committed"|"unchanged"){
        if receipt["previousRevision"]!=mutation["expectedRevision"]||receipt["atomic"]!=true||
            receipt["duplicateDetectionPerformed"]!=true||receipt["relationshipsResolved"]!=true{
            return Err("E_INTEGRITY: authoritative transaction result incomplete".into());
        }
        label(receipt,"revision",4096)?;label(receipt,"receiptId",4096)?;
        let effects=array(receipt,"effects",1)?;
        let effect=effects.first().ok_or("E_INTEGRITY: authoritative allocation result missing")?;
        if effect["canonicalNamespace"]!=pending["action"]["canonicalNamespace"]{
            return Err("E_INTEGRITY: external authority allocated another canonical namespace".into());
        }
        label(effect,"canonicalId",128)?;label(effect,"entryRevision",4096)?;
    }
    Ok(json!({"run":s["id"],"scope":s["scope"],"producer":s["owner"],"revision":s["baseline"],
        "submission":s["admission"]["submission"],"nativeNamespace":pending["externalNamespace"],"requestDigest":operative::digest("research-external-canonical-request",request)?,
        "providerPackage":request["providerPackage"],"providerSigner":request["providerSigner"],
        "canonicalAuthority":mutation["canonicalAuthority"],"authorityEpoch":mutation["authorityEpoch"],"receipt":receipt}))
}
fn external_entry(taxonomy:&NativeSession,pending:&Value,authority:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let request=&pending["externalRequest"];let mutation=&request["mutation"];
    let receipt=&pending["externalReceipt"]["body"]["receipt"];
    if !matches!(receipt["state"].as_str(),Some("committed"|"unchanged")){return Ok(None);}
    if authority["mode"]!="external-authority"||authority["completeSnapshot"]!=true||
        authority["revision"]!=receipt["revision"]{return Ok(None);}
    for field in ["providerPackage","providerSigner"]{
        if authority[field]!=request[field]{return Err("E_AUTHORITY: refreshed mirror provider changed".into());}
    }
    for field in ["canonicalAuthority","authorityEpoch"]{
        if authority[field]!=mutation[field]{return Err("E_AUTHORITY: refreshed mirror authority changed".into());}
    }
    let effect=array(receipt,"effects",1)?.first().ok_or("E_INTEGRITY: exact external effect")?;
    let code=label(effect,"canonicalNamespace",8)?;let id=label(effect,"canonicalId",128)?;
    let row=actual_entry(taxonomy,&code,&id,b)?;
    let source=&row["sourceRecord"];
    if source["revision"]!=effect["entryRevision"]||source["canonicalNamespace"]!=code||source["canonicalId"]!=id{
        return Err("E_INTEGRITY: refreshed authoritative entry does not bind transaction effect".into());
    }
    let action=&pending["action"];let entry=&action["entry"];
    let expected=crate::canonical_series::normalize(&label(entry,"canonicalName",2048)?)?;
    let actual=crate::canonical_series::normalize(&label(&row,"canonicalName",2048)?)?;
    if expected!=actual{return Err("E_CONFLICT: authority entry name differs from owner-reviewed identity".into());}
    let names=canonical_names(&row)?;
    for alias in array(entry,"aliases",4096)?{
        let text=alias.as_str().or_else(||alias["text"].as_str()).ok_or("E_TYPE: approved alias")?;
        if !names.contains(&crate::canonical_series::normalize(text)?){return Err("E_CONFLICT: authoritative entry omitted reviewed alias".into());}
    }
    if code=="SE"{
        let parent=action["parentId"].as_str().unwrap_or(&id);
        if row["franchise"]!=parent{return Err("E_CONFLICT: actual SE placement differs from approved franchise".into());}
        // An unchanged result can mean that the authority found a duplicate.
        // Do not turn a reviewed new identity into an unreviewed existing one.
        if receipt["state"]=="unchanged"&&source["payload"]["researchProvenance"]!=entry["researchProvenance"]{
            return Err("E_CONFLICT: unchanged SE lacks the exact reviewed creation provenance".into());
        }
    }else if code=="CH"{
        let series=label(entry,"series_code",128)?;
        if !series_member(&row,&series){return Err("E_CONFLICT: actual CH placement differs from approved SE".into());}
        let links=array(&row,"relationships",4096)?;
        for required in array(entry,"relationships",4096)?{
            if !links.iter().any(|link|link==required){return Err("E_CONFLICT: authoritative CH relationship differs from approval".into());}
        }
        if source["payload"]["researchProvenance"]!=entry["researchProvenance"]{
            return Err("E_CONFLICT: external authority omitted exact research provenance; retain transaction for reconciliation".into());
        }
    }else{return Err("E_AUTHORITY: research cannot allocate this namespace".into());}
    Ok(Some(row))
}
// Immutable selection identity is deliberately separate from volatile
// resource handles, grant expiry and provider authorization receipts.
fn construction_binding_parts(s:&Value,media:&Value,receipt:&Value)->Result<Value>{
    let resource=&s["resource"];
    for field in ["namespace","revision","object"]{operative::field(resource,field)?;}
    Ok(json!({"sha256":s["sha256"],"bytes":s["bytes"],"mime":s["mime"],"modality":media,
        "groups":s["groups"],"researchReceipt":receipt,"namespace":resource["namespace"],
        "revision":resource["revision"],"object":resource["object"]}))
}
fn construction_binding(original:&Value)->Result<Value>{
    construction_binding_parts(&original["source"],&original["media"],&original["receipt"])
}
// The signed proposal retains the exact historical preview and receipt. After
// submission, capture renewal updates current rights and leases only in the
// acquired roster. Rebind the original occurrence, not its expired capability.
type Occurrences<'a>=BTreeMap<&'a str,Option<&'a Value>>;
fn occurrence_index<'a>(acquired:&'a[Value],b:&mut Budget<'_>)->Result<Occurrences<'a>>{
    let mut index=Occurrences::new();
    if (acquired.len()as u64).saturating_mul(256)>b.limits.memory_bytes/32{
        return Err("E_RESOURCE_EXHAUSTED: approved acquisition receipt index".into())
    }
    for original in acquired{
        b.branch()?;
        if let Some(receipt)=original["receipt"].as_str(){
            b.charge(1+(receipt.len()as u64).div_ceil(16),0)?;
            index.entry(receipt).and_modify(|v|*v=None).or_insert(Some(original));
        }
    }
    Ok(index)
}
fn indexed_portrait_original<'a>(index:&Occurrences<'a>,portrait:&Value,b:&mut Budget<'_>)->Result<&'a Value>{
    b.branch()?;
    let receipt=pin(portrait,"receipt")?;
    let original=index.get(receipt.as_str()).ok_or("E_PENDING: restore the exact owner-reviewed original before construction handoff")?
        .ok_or("E_INTEGRITY: duplicate accepted portrait receipt")?;
    let expected=construction_binding_parts(&portrait["source"],&json!("image"),&portrait["receipt"])?;
    if construction_binding(original)?!=expected||
        ["provenance","sourceGroup","sourceGroups"].iter().any(|field|original["source"][*field]!=portrait["source"][*field]){
        return Err("E_INTEGRITY: restored portrait substituted the owner-reviewed original occurrence".into());
    }
    Ok(original)
}
#[cfg(test)]
fn reviewed_portrait_original<'a>(acquired:&'a [Value],portrait:&Value,b:&mut Budget<'_>)->Result<&'a Value>{
    indexed_portrait_original(&occurrence_index(acquired,b)?,portrait,b)
}
fn construction_sources(s:&Value,bindings:&Value,b:&mut Budget<'_>)->Result<(serde_json::Map<String,Value>,BTreeSet<String>)>{
    let mut sources=serde_json::Map::new();let mut missing=BTreeSet::new();
    let index=occurrence_index(array(s,"acquired",4096)?,b)?;
    let mut held=0u64;
    for(root,binding)in bindings.as_object().ok_or("E_INTEGRITY: exact approved source bindings required")?{
        b.branch()?;
        held=held.checked_add(root.len()as u64+512).filter(|n|*n<=b.limits.memory_bytes/8)
            .ok_or("E_RESOURCE_EXHAUSTED: complete construction grant and missing-source roster")?;
        if !binding.is_null(){
            let receipt=operative::field(binding,"researchReceipt")?;
            if let Some(row)=index.get(receipt){
                let original=row.ok_or("E_INTEGRITY: ambiguous original receipt in construction grant renewal")?;
                if original["source"]["sha256"]!=*root||construction_binding(original)?!=*binding{return Err("E_INTEGRITY: original grant renewal substituted frozen source identity".into());}
                let source=&original["source"];
                let now=std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs();
                if source["rightsReceipt"].as_str().is_some_and(|r|!r.is_empty())&&source["purposes"].as_array().is_some_and(|a|a.iter().any(|p|p=="construct_owned_file"))&&
                    source["groups"].as_array().is_some_and(|a|!a.is_empty())&&source["notBefore"].as_u64().is_some_and(|n|n<=now)&&
                    source["expires"].as_u64().is_some_and(|n|n>now){
                    let grant=json!({"kind":"original-media","modality":original["media"],"resource":source["resource"],
                        "sha256":source["sha256"],"bytes":source["bytes"],"mime":source["mime"],"purposes":source["purposes"],"groups":source["groups"],
                        "rightsReceipt":source["rightsReceipt"],"notBefore":source["notBefore"],"expires":source["expires"],"researchReceipt":original["receipt"]});
                    held=held.checked_add(crate::native_program::value_bytes(&grant,b.limits.memory_bytes,0)?)
                        .filter(|n|*n<=b.limits.memory_bytes/8)
                        .ok_or("E_RESOURCE_EXHAUSTED: complete approved original grants")?;
                    sources.insert(root.clone(),grant);
                    continue;
                }
            }
        }
        missing.insert(root.clone());
    }
    Ok((sources,missing))
}
impl NativeSession{
    pub(super) fn research_canonical_preflight(&self,c:&Value,s:&Value,proof:&Value,b:&mut Budget<'_>)->Result<Value>{
        if self.embedded_library.is_some()||c["legacyCanonicalInteropGrant"]!=true||
            c["ownerSubmissionGrant"]!=true||c["canonicalAdmissionGrant"]!=true||
            s["phase"]!="admitting"{return Err("E_PERMISSION: actual external canonical research host required".into());}
        let pending=&s["admission"]["pending"];
        if pending["externalNamespace"]!=c["taxonomy"]["namespace"]||pending["externalRequest"]["contract"]!="asterion.nexus-corpus/1"||
            pending["externalRequest"]["mutation"]["ownerContext"]!=s["admission"]["submission"]{
            return Err("E_AUTHORITY: no exact authorized external canonical intent".into());
        }
        let body=json!({"run":s["id"],"scope":s["scope"],"sequence":s["sequence"],"submission":s["admission"]["submission"],
            "nativeNamespace":pending["externalNamespace"],"requestDigest":operative::digest("research-external-canonical-request",&pending["externalRequest"])?});
        b.charge(6_400_000,0)?;
        let digest=operative::digest("nexus-research-canonical-preflight",&body)?;
        let verified=if proof.is_null(){false}else{
            verify_statement(&self.trust,operative::field(c,"hostIssuer")?,"nexus-research-canonical-preflight",&body,proof)?;
            true
        };
        let result=json!({"body":body,"digest":digest,"issuer":c["hostIssuer"],"verifiedHostKey":verified});
        b.output(&result)?;Ok(result)
    }
    pub(super) fn research_canonical_digest(&self,c:&Value,s:&Value,receipt:&Value,b:&mut Budget<'_>)->Result<Value>{
        if self.embedded_library.is_some()||c["legacyCanonicalInteropGrant"]!=true||c["ownerSubmissionGrant"]!=true||c["canonicalAdmissionGrant"]!=true{
            return Err("E_PERMISSION: authenticated external canonical host and frozen owner submission required".into());
        }
        let body=external_receipt_body(s,receipt)?;
        if body["nativeNamespace"]!=c["taxonomy"]["namespace"]{return Err("E_AUTHORITY: external canonical receipt belongs to a different K07".into());}
        b.charge(crate::native_program::value_bytes(&body,b.limits.memory_bytes,0)?.saturating_mul(4),0)?;
        let result=json!({"body":body,"digest":operative::digest("nexus-research-canonical-receipt",&body)?,
            "issuer":c["hostIssuer"],"signatureRequired":true});
        b.output(&result)?;Ok(result)
    }
    pub(super) fn research_canonical_handoff(&self,c:&Value,s:&mut Value,handoff:&Value,b:&mut Budget<'_>)->Result<()>{
        let expected=self.research_canonical_digest(c,s,&handoff["body"]["receipt"],b)?;
        if expected["body"]!=handoff["body"]{return Err("E_INTEGRITY: external receipt exact intent binding".into());}
        b.charge(6_400_000,0)?;
        verify_statement(&self.trust,operative::field(c,"hostIssuer")?,"nexus-research-canonical-receipt",&handoff["body"],&handoff["proof"])?;
        let pending=&mut s["admission"]["pending"];
        let previous=&pending["externalReceipt"];
        if !previous.is_null()&&previous["body"]["receipt"]["state"]!="pending"{
            if previous!=handoff{return Err("E_CONFLICT: terminal authoritative transaction receipt already retained".into());}
            return Ok(());
        }
        pending["externalReceipt"]=handoff.clone();
        let state=handoff["body"]["receipt"]["state"].clone();
        s["admission"]["blocked"]=json!({"state":if matches!(state.as_str(),Some("committed"|"unchanged")){"external-snapshot-reconciliation-required"}else{"external-canonical-unresolved"},
            "externalState":state,"externalRevision":handoff["body"]["receipt"]["revision"],"localCanonicalWrite":false});
        Ok(())
    }
    pub(super) fn research_choose_placement(&self,c:&Value,s:&mut Value,choice:&Value,b:&mut Budget<'_>)->Result<()>{
        let mode=label(choice,"mode",32)?;
        let proposal=&s["proposal"]["placement"];
        let placement=match mode.as_str(){
            "existing"=>{
                let id=label(choice,"canonicalId",128)?;
                if s["objective"]["mode"]=="update-characters"&&s["objective"]["seriesScope"]!=id{return Err("E_SCOPE: update must preserve the exact selected series".into());}
                if s["objective"]["mode"]!="update-characters"&&!proposal["canonicalMatches"]["entries"].as_array().is_some_and(|a|a.iter().any(|r|r["canonicalId"]==id)){
                    return Err("E_SCOPE: exact reviewed SE alternative required".into());
                }
                let actual=self.research_catalog(c,"SE","get",&id,b)?;
                let row=array(&actual,"entries",1)?.first().ok_or("E_UNAVAILABLE: actual SE")?;
                if row["lifecycle"]=="retired"{return Err("E_PERMISSION: retired SE".into());}
                json!({"mode":mode,"canonicalId":id,"entryDigest":row["entryDigest"],"object":row["object"],"name":row["canonicalName"]})
            },
            "new-root"|"new-child"=>{
                if !matches!(s["objective"]["mode"].as_str(),Some("add-series"|"character-subject")){
                    return Err("E_PERMISSION: an update must use its existing reviewed SE".into());
                }
                let name=label(choice,"name",2048)?;
                if !proposal["names"].as_array().is_some_and(|a|a.iter().any(|v|v==&name)){return Err("E_SCOPE: owner must select an actual investigated series name".into());}
                let pins=evidence(&s["proposal"]["sourceAssertions"],b)?;
                let mut aliases=BTreeSet::new();
                // Only owner-selected, source-supported aliases are admitted.
                // Discovery alternatives are not automatically synonyms.
                for alias in choice["aliases"].as_array().into_iter().flatten(){
                    let alias=alias.as_str().ok_or("E_TYPE: selected series alias")?;
                    if !proposal["names"].as_array().is_some_and(|a|a.iter().any(|v|v==alias)){return Err("E_EVIDENCE: selected alias outside investigated names".into());}
                    if alias!=name{aliases.insert(alias.to_owned());}
                }
                let distinct=choice["distinctFromMatches"]==true;
                if proposal["canonicalMatches"]["entries"].as_array().is_some_and(|v|!v.is_empty())&&!distinct{return Err("E_AMBIGUOUS: existing SE alternatives require explicit distinct-identity confirmation".into());}
                let parent=if mode=="new-child"{
                    let id=label(choice,"parentId",128)?;
                    let actual=self.research_catalog(c,"SE","get",&id,b)?;
                    let row=array(&actual,"entries",1)?.first().ok_or("E_UNAVAILABLE: actual franchise root")?;
                    if row["franchise"]!=id||row["lifecycle"]=="retired"{return Err("E_RELATION: active franchise root required".into());}
                    // Require a reviewed explicit source relationship. A title
                    // match alone does not establish a franchise relationship.
                    let relation=choice["relation"].as_u64().and_then(|i|proposal["relations"].as_array()?.get(i as usize))
                        .ok_or("E_EVIDENCE: owner must choose an investigated relationship")?;
                    if relation["contested"]==true||!matches!(relation["role"].as_str(),Some("franchise"|"parent"|"sequel"|"prequel"|"adaptation"|"spinOff")){
                        return Err("E_EVIDENCE: explicit supported series relation required".into());
                    }
                    let mut supported=false;
                    for side in ["subject","object"]{
                        if endpoint_matches(&relation[side],row,&c["taxonomy"])?{supported=true;}
                        // A relationship may identify an existing child of
                        // this franchise; retain the exact child-to-root link.
                        for related in proposal["relatedCanonicalMatches"]["entries"].as_array().into_iter().flatten(){
                            if related["franchise"]==id&&related["lifecycle"]!="retired"&&endpoint_matches(&relation[side],related,&c["taxonomy"])?{
                                supported=true;
                            }
                        }
                    }
                    if !supported{return Err("E_EVIDENCE: selected franchise is not grounded by either endpoint of the investigated relation".into());}
                    json!({"canonicalId":id,"entryDigest":row["entryDigest"],"relation":relation})
                }else{Value::Null};
                json!({"mode":mode,"name":name,"aliases":aliases,"parent":parent,"evidence":pins,"distinctFromMatches":distinct})
            },_=>return Err("E_TYPE: series placement choice".into()),
        };
        s["placementDecision"]=placement;Ok(())
    }
    pub(super) fn research_frozen_decisions(&self,c:&Value,s:&Value,b:&mut Budget<'_>)->Result<Vec<Value>>{
        let mut decisions=Vec::new();let mut chosen=BTreeSet::new();
        if s["staleSelections"].as_array().is_some_and(|a|!a.is_empty()){
            return Err("E_STALE: owner must revisit changed roster evidence before submission".into());
        }
        let current=array(&s["proposal"],"candidates",4096)?;
        let subject=s["objective"]["mode"]=="character-subject";
        let mut subject_selected=false;
        let mut subject_series=None;
        for (key,decision) in s["decisions"].as_object().ok_or("E_INTEGRITY: owner decisions")?{
            if matches!(decision.as_str(),Some("include"|"exclude"))&&!current.iter().any(|r|r["key"]==*key){
                return Err("E_STALE: reviewed candidate absent from current proposal".into());
            }
        }
        for row in current{
            b.branch()?;
            let key=label(row,"key",64)?;
            let decision=s["decisions"].get(&key).and_then(Value::as_str).unwrap_or("undecided");
            if matches!(decision,"include"|"exclude")&&s["decisionBindings"][&key]!=operative::digest("native-research-reviewed-candidate",row)?{
                return Err("E_STALE: owner review does not bind current candidate evidence".into());
            }
            let mut identity=if decision=="include"{
                if subject{
                    if subject_selected{return Err("E_SCOPE: one researched Character is required".into());}
                    let placement=&s["placementDecision"];
                    let series=match placement["mode"].as_str(){
                        Some("existing")=>{
                            let id=label(placement,"canonicalId",128)?;
                            let catalog=self.research_catalog(c,"SE","get",&id,b)?;
                            let row=array(&catalog,"entries",1)?.first().ok_or("E_UNAVAILABLE: actual subject series")?;
                            if row["lifecycle"]!="active"||row["entryDigest"]!=placement["entryDigest"]||row["object"]!=placement["object"]{
                                return Err("E_STALE: reviewed subject series changed".into());
                            }
                            subject_series=Some(id);
                            row.clone()
                        },
                        Some("new-root"|"new-child")=>{
                            // This is a proposed series only, not a locally
                            // minted canonical ID. Membership must be grounded
                            // in a literal original assertion before admission.
                            json!({"canonicalName":label(placement,"name",2048)?,"aliases":placement["aliases"]})
                        },
                        _=>return Err("E_SCOPE: one researched Character and its reviewed series are required".into()),
                    };
                    let mut member=false;
                    for claim in array(row,"evidence",4096)?{
                        b.branch()?;
                        if claim["role"]=="roster"&&claim["contested"]!=true&&endpoint_matches(&claim["subject"],&series,&c["taxonomy"])?{member=true;break;}
                    }
                    if !member{return Err("E_EVIDENCE: selected Character has no supported membership in that exact reviewed series".into());}
                    subject_selected=true;
                }
                let default=json!({"mode":"new"});
                let choice=s["identityChoices"].get(&key).unwrap_or(&default);
                let mut actual=approved_entry(row,choice,&s["objective"])?;
                if actual["mode"]=="existing"{
                    if subject&&subject_series.is_none(){
                        return Err("E_SCOPE: an existing Character cannot be moved into a newly proposed series by first-file creation".into());
                    }
                    if let Some(id)=subject_series.as_deref(){
                        let canonical_id=entry_id(&actual)?;
                        let rows=array(&row["canonicalMatches"],"entries",4096)?;
                        if !rows.iter().any(|entry|entry["canonicalId"]==canonical_id&&series_member(entry,id)){
                            return Err("E_EVIDENCE: exact reviewed Character is not admitted for that series".into());
                        }
                    }
                    if !chosen.insert(entry_id(&actual)?){return Err("E_IDENTITY: duplicate approved canonical CH".into());}
                    let matches=array(&row["canonicalMatches"],"entries",4096)?;
                    if let Some(anchor)=bootstrap_anchor(&s["objective"],matches){
                        if anchor["canonicalId"]==actual["canonicalId"]&&anchor["object"]==actual["object"]&&anchor["entryDigest"]==actual["entryDigest"]{
                            actual["canonicalBootstrap"]=anchor;
                        }
                    }
                }
                evidence(&row["evidence"],b)?;
                actual
            }else{Value::Null};
            if decision=="include"{
                let default=json!({});
                let choice=s["identityChoices"].get(&key).unwrap_or(&default);
                let now=self.now.max(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs());
                let primary=reviewed_portrait(row,choice,&identity,now)?;
                let supporting=reviewed_supporting_portraits(row,choice,&identity,&primary,now,b)?;
                identity["portraitReview"]=primary;
                if !supporting.is_empty(){identity["supportingPortraitReviews"]=json!(supporting);}
            }
            decisions.push(json!({"key":key,"candidate":row,"decision":decision,"identityChoice":identity}));
        }
        if subject&&!subject_selected{return Err("E_SCOPE: select the one researched Character before publishing its series or identity".into());}
        Ok(decisions)
    }
    pub(super) fn research_admit(&self,c:&Value,_work:&Work,s:&mut Value,b:&mut Budget<'_>,_cancel:&Arc<AtomicBool>)->Result<()>{
        if c["ownerSubmissionGrant"]!=true||c["canonicalAdmissionGrant"]!=true||!matches!(s["phase"].as_str(),Some("approved"|"admitting"|"admitted")){
            return Err("E_PERMISSION: final owner submission and separate K07 admission grant required".into());
        }
        if s["phase"]=="admitted"{return Ok(());}
        let body=s["submission"]["body"].clone();
        let submission=verify_statement(&self.trust,self.source.namespace(),"native-research-owner-submission",&body,&s["submission"]["proof"])?;
        if body["ownerAuthorized"]!=true||body["scope"]!=s["scope"]||body["run"]!=s["id"]||body["revision"]!=s["baseline"]||body["taxonomy"]!=c["taxonomy"]{
            return Err("E_AUTHORITY: frozen roster submission scope".into());
        }
        if s["admission"].is_null(){s["admission"]=json!({"submission":submission,"series":null,"characters":{},"pending":null,"canonicalWrite":false,"constructionQueue":null});}
        s["phase"]=json!("admitting");
        let (mut taxonomy,_memory)=self.collection_taxonomy(c,None,true,b)?;
        let namespace=NamespaceId::from_str(taxonomy.source.namespace())?;
        if !taxonomy.edit||taxonomy.signing.is_none()||taxonomy.output_only{return Err("E_PERMISSION: actual K07 signing owner required".into());}
        let current=taxonomy.source.revision().to_owned();
        let profile=taxonomy.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual K07 profile")?.object;
        let root=taxonomy.source.record("objects",&profile.to_string(),b)?.ok_or("E_INCOMPLETE: actual K07 profile record")?;
        let authority=&root["payload"]["data"]["taxonomy"]["externalAuthority"];
        if !authority.is_null(){
            if self.embedded_library.is_some()||c["legacyCanonicalInteropGrant"]!=true{
                return Err("E_PERMISSION: ordinary research allocations require native K07 authority".into());
            }
            let host=self.task_runtime.as_ref().and_then(|runtime|runtime.get("canonicalAuthority"))
                .ok_or("E_PERMISSION: separately scoped legacy research intake")?;
            crate::native_session::canonical_session::require_legacy_mirror_scope(&root["payload"]["data"]["taxonomy"],host,taxonomy.source.namespace())?;
        }else{
            crate::canonical_catalog::require_mutable_native_view(&root["payload"]["data"]["taxonomy"])?;
        }
        if !s["admission"]["pending"].is_null(){
            let pending=s["admission"]["pending"].clone();
            let action=&pending["action"];
            let object_id=label(action,"object",128)?;
            let code=label(action,"canonicalNamespace",8)?;
            if !pending["externalRequest"].is_null(){
                if pending["externalReceipt"].is_null(){return Ok(());}
                let expected=external_receipt_body(s,&pending["externalReceipt"]["body"]["receipt"])?;
                if expected!=pending["externalReceipt"]["body"]{return Err("E_INTEGRITY: retained external receipt changed".into());}
                verify_statement(&self.trust,operative::field(c,"hostIssuer")?,"nexus-research-canonical-receipt",&expected,&pending["externalReceipt"]["proof"])?;
                let Some(row)=external_entry(&taxonomy,&pending,authority,b)?else{return Ok(());};
                if code=="SE"{s["admission"]["series"]=row;}
                else{let key=label(&pending,"candidate",64)?;object(&mut s["admission"],"characters")?.insert(key,row);}
                if s["admission"]["externalTransactions"].is_null(){s["admission"]["externalTransactions"]=json!([]);}
                append(&mut s["admission"],"externalTransactions",json!({"request":pending["externalRequest"],"receipt":pending["externalReceipt"],
                    "reconciledMirrorRevision":current,"externalRevision":authority["revision"],"canonicalNamespace":code,"localCanonicalWrite":false}))?;
                s["admission"]["externalCanonicalWrite"]=json!(true);
                s["admission"]["pending"]=Value::Null;s["admission"]["blocked"]=Value::Null;
                return Ok(());
            }
            // The partner alone allocates CH/SE identifiers. Never use a
            // locally minted prospective object as recovery evidence for it.
            let recovered=if authority.is_null(){taxonomy.source.record("objects",&object_id,b)?}else{None};
            let row=if let Some(row)=recovered{
                // Crash recovery verifies exact staged object and owner
                // provenance through the actual signed index, never a guess.
                let id=if code=="SE"{label(&row["payload"],"series_code",128)?}else{label(&row["payload"],"canonicalId",128)?};
                if row["payload"]["provenance"]["intent"]!=action["intent"]||row["payload"]["provenance"]["evidence"]!=action["evidence"]{
                    return Err("E_INTEGRITY: staged canonical identity differs from approved effect".into());
                }
                let actual=actual_entry(&taxonomy,&code,&id,b)?;
                if actual["object"]!=object_id{return Err("E_INTEGRITY: recovered canonical index object".into());}
                actual
            }else{
                if pending["expectedRevision"]!=current{
                    if !authority.is_null(){
                        return Err("E_REBASE_REQUIRED: external K07 changed before approved allocation; no identity allocated".into());
                    }
                    let prior_revision=pin(&pending,"expectedRevision")?;
                    let frontier=local_pending_rebase_frontier(action)?;
                    let prior={
                        let(prior,_prior_memory)=self.collection_taxonomy(c,Some(&prior_revision),false,b)?;
                        local_pending_rebase_evidence(&prior,&frontier,b)?
                    };
                    let latest=local_pending_rebase_evidence(&taxonomy,&frontier,b)?;
                    if prior!=latest{
                        return Err("E_REBASE_REQUIRED: K07 changed the reviewed namespace, aliases, or Series authority; no identity allocated".into());
                    }
                    // Make the same signed owner intent resumable at this
                    // independently compared revision. Allocation is a
                    // separate following step; no ID is predicted here.
                    let witness=operative::digest("research-local-k07-rebound-frontier",&latest)?;
                    s["admission"]["pending"]["expectedRevision"]=json!(current);
                    s["admission"]["pending"]["localRevisionRebind"]=json!({"from":prior_revision,"to":current,"frontierDigest":witness});
                    return Ok(());
                }
                let previous=b.limits.memory_bytes;
                let result=if authority.is_null(){
                    taxonomy.maintain_canonical_inner(&current,action,b)
                }else{taxonomy.prepare_legacy_external_action(&current,action,b)};
                b.limits.memory_bytes=previous;
                let result=result?;
                if result["published"]!=true{
                    if result["status"]=="external-canonical-required"{
                        if authority.is_null()||result["namespace"]!=taxonomy.source.namespace()||
                            result["externalCanonical"]["mutation"]["ownerContext"]!=submission{
                            return Err("E_INTEGRITY: external authority request differs from signed research owner intent".into());
                        }
                        s["admission"]["pending"]["externalNamespace"]=result["namespace"].clone();
                        s["admission"]["pending"]["externalRequest"]=result["externalCanonical"].clone();
                        s["admission"]["pending"]["externalReceipt"]=Value::Null;
                    }
                    s["admission"]["blocked"]=result;
                    return Ok(());
                }
                if result["canonicalMaintenance"]["object"]!=object_id{return Err("E_INTEGRITY: K07 publication did not create staged object".into());}
                let id=label(&result["canonicalMaintenance"],"canonicalId",128)?;
                // The exact committed object is rechecked on the next step
                // if the canonical session requires reopening.
                if result["sessionState"]=="reopen-required"{return Ok(());}
                actual_entry(&taxonomy,&code,&id,b)?
            };
            // Both paths above re-read the exact committed K07 object.
            // A pending or merely proposed allocation returned earlier.
            s["admission"]["canonicalWrite"]=json!(true);
            if code=="SE"{s["admission"]["series"]=row;}
            else{let key=label(&pending,"candidate",64)?;object(&mut s["admission"],"characters")?.insert(key,row);}
            s["admission"]["pending"]=Value::Null;
            s["admission"]["blocked"]=Value::Null;
            return Ok(());
        }
        if s["admission"]["series"].is_null(){
            let placement=&body["placement"];
            if placement["mode"]=="existing"{
                let row=actual_entry(&taxonomy,"SE",&label(placement,"canonicalId",128)?,b)?;
                if row["entryDigest"]!=placement["entryDigest"]{return Err("E_STALE: reviewed SE changed before admission".into());}
                s["admission"]["series"]=row;return Ok(());
            }
            if placement["mode"]=="new-child"{
                let p=&placement["parent"];let parent=actual_entry(&taxonomy,"SE",&label(p,"canonicalId",128)?,b)?;
                if parent["entryDigest"]!=p["entryDigest"]||parent["franchise"]!=parent["canonicalId"]{return Err("E_STALE: reviewed franchise authority changed".into());}
            }
            let mut action=json!({"operation":"add","canonicalNamespace":"SE","object":SemanticId::mint(namespace)?.to_string(),
                "entry":{"canonicalName":placement["name"],"aliases":placement["aliases"],"researchProvenance":{"submission":submission,"placement":placement}},
                "intent":format!("Owner-approved research submission {submission}: series placement"),
                "contextId":submission,"evidence":placement["evidence"],"allowAmbiguousAliases":placement["distinctFromMatches"]});
            if placement["mode"]=="new-child"{action["parentId"]=placement["parent"]["canonicalId"].clone();}
            if authority.is_null(){self.check_reviewed_allocation(c,s,&taxonomy,&action,placement,b)?;}
            s["admission"]["pending"]=json!({"expectedRevision":current,"action":action,"candidate":null});
            return Ok(());
        }
        let series=entry_id(&s["admission"]["series"])?;
        let reviewed_series=&s["admission"]["series"];
        let series_reference=json!({"code":series,"name":reviewed_series["canonicalName"],
            "object":reviewed_series["object"],"entryDigest":reviewed_series["entryDigest"],"taxonomyRevision":current});
        for decision in array(&body,"decisions",4096)?{
            b.branch()?;
            if decision["decision"]!="include"{continue;}
            let key=label(decision,"key",64)?;
            if s["admission"]["characters"].get(&key).is_some(){continue;}
            let choice=&decision["identityChoice"];let candidate=&decision["candidate"];
            if choice["mode"]=="existing"{
                let actual=actual_entry(&taxonomy,"CH",&entry_id(choice)?,b)?;
                if actual["entryDigest"]!=choice["entryDigest"]||!series_member(&actual,&series){
                    return Err("E_STALE: reviewed CH changed or belongs to a different canonical series; preserve its existing identity".into());
                }
                object(&mut s["admission"],"characters")?.insert(key,actual);return Ok(());
            }
            if choice["mode"]!="new"{return Err("E_AUTHORITY: frozen Character identity choice absent".into());}
            let definitions=crate::canonical_catalog::query(&taxonomy.source.reader,&json!({"revision":current,"mode":"namespaces","name":"CH"}),&taxonomy.lease(),taxonomy.now,b)?;
            let definition=array(&definitions,"entries",1)?.first().ok_or("E_INCOMPLETE: actual CH definition")?;
            let mut links=Vec::new();
            if let Some(roles)=definition["definition"]["relationships"].as_object(){
                for(role,rule)in roles{
                    if rule["targetKinds"].as_array().is_some_and(|v|v.iter().any(|k|k=="series"))&&rule["minimum"].as_u64().unwrap_or(0)>0&&rule["maximum"].as_u64().unwrap_or(0)>0{
                        links.push(json!({"role":role,"target":{"canonicalNamespace":"SE","canonicalId":series}}));
                    }
                }
            }
            let mut pins=evidence(&candidate["evidence"],b)?;
            // Only a native verified portrait may be treated as an identity
            // source, and construction permission is still separate.
            let visual=&choice["portraitReview"];
            if visual["state"]=="native-identity-verified"{
                let hash=pin(visual,"sha256")?;
                let portrait=array(candidate,"portraits",4096)?.iter().find(|p|p["source"]["sha256"]==hash&&p["receipt"]==visual["receipt"])
                    .ok_or("E_INTEGRITY: approved portrait missing")?;
                if portrait["nativeIdentityWitness"]["verificationKind"]!="provisional-independent-reference"||
                    portrait["nativeIdentityWitness"]["provisionalCandidate"]!=candidate["key"]||
                    operative::digest("research-reviewed-portrait-witness",&portrait["nativeIdentityWitness"])?!=visual["witnessDigest"]{
                    return Err("E_INTEGRITY: portrait does not bind the newly approved identity".into());
                }
                if !pins.contains(&hash){pins.push(hash);}
            }else if !matches!(visual["state"].as_str(),Some("unverified"|"unavailable"))||visual["ownerAcknowledged"]!=true{
                return Err("E_AUTHORITY: frozen visual-evidence review required".into());
            }
            pin_workspace(pins.len(),b)?;
            let action=json!({"operation":"add","canonicalNamespace":"CH","object":SemanticId::mint(namespace)?.to_string(),
                "entry":{"canonicalName":candidate["name"],"aliases":candidate["aliases"],"locale":body["objective"]["locale"],"scope":series,
                    "series_code":series,"character":null,"associationStatus":"unassociated","attributes":{},"relationships":links,
                    "status":"owner-approved-identity","researchProvenance":{"submission":submission,"candidate":key,"identityConfidence":candidate["identityConfidence"],
                        "seriesReference":series_reference,
                        "classification":candidate["classification"],"continuity":candidate["continuity"],"affiliations":candidate["affiliations"],"portraitReview":visual,
                        "transformations":candidate["transformations"],"identityFacts":candidate["identityFacts"],"unresolved":candidate["unresolved"],
                        "unboundIdentityEvidence":candidate["unboundIdentityEvidence"]}},
                "intent":format!("Owner-approved research submission {submission}: {key}"),"contextId":submission,"evidence":pins,
                "allowAmbiguousAliases":choice["distinctFromMatches"]==true||(authority.is_null()&&choice["distinctRoster"].is_string())});
            if authority.is_null(){self.check_reviewed_allocation(c,s,&taxonomy,&action,choice,b)?;}
            s["admission"]["pending"]=json!({"expectedRevision":current,"action":action,"candidate":key});
            return Ok(());
        }
        let rows=s["admission"]["characters"].as_object().ok_or("E_INTEGRITY: approved CH allocations")?;
        let acquired=array(s,"acquired",4096)?;
        let occurrences=occurrence_index(acquired,b)?;
        let mut originals=BTreeMap::new();
        for original in acquired{
            b.branch()?;
            if let Some(hash)=original["source"]["sha256"].as_str(){
                originals.entry(hash).and_modify(|candidate|*candidate=None).or_insert(Some(original));
            }
        }
        let mut identities=BTreeSet::new();
        let mut bindings=serde_json::Map::new();
        let mut evidence_by_identity=serde_json::Map::new();
        let (mut projection_bytes,mut binding_bytes)=(0u64,0u64);
        let mut bind_original=|hash:&str,original:&Value,b:&mut Budget<'_>|->Result<()>{
            let binding=construction_binding(original)?;
            if let Some(old)=bindings.get(hash){
                if old!=&binding{return Err("E_CONFLICT: one construction root has different approved original occurrences".into());}
            }else{
                let bytes=crate::native_program::value_bytes(&binding,b.limits.memory_bytes,0)?;
                binding_bytes=binding_bytes.checked_add(bytes).and_then(|n|n.checked_add(hash.len()as u64+256))
                    .filter(|n|*n<=b.limits.memory_bytes/16).ok_or("E_RESOURCE_EXHAUSTED: complete reviewed selection bindings")?;
                bindings.insert(hash.to_owned(),binding);
            }
            Ok(())
        };
        for decision in array(&body,"decisions",4096)?{
            if decision["decision"]!="include"{continue;}
            b.branch()?;
            let key=label(decision,"key",64)?;
            let row=rows.get(&key).ok_or("E_INTEGRITY: approved construction identity was not admitted")?;
            let identity=entry_id(row)?;
            if !identities.insert(identity.clone()){return Err("E_IDENTITY: duplicate approved construction identity".into());}
            let choice=&decision["identityChoice"];
            let candidate=&decision["candidate"];
            // Existing IDs keep their signed K07 row and historical citations.
            // Their current reviewed sources travel separately to E09; do not
            // turn an unavailable historical citation into required media.
            let mut roots=BTreeSet::new();
            let visual=&choice["portraitReview"];
            let supplemental=choice["supportingPortraitReviews"].as_array();
            let visuals=std::iter::once(visual).chain(supplemental.into_iter().flatten()).collect::<Vec<_>>();
            let visual_roots=visuals.iter().filter(|v|v["state"]=="native-identity-verified")
                .filter_map(|v|v["sha256"].as_str()).collect::<BTreeSet<_>>();
            for root in evidence(&candidate["evidence"],b)?{
                b.branch()?;
                if visual_roots.contains(root.as_str()){continue;}
                if let Some(Some(original))=originals.get(root.as_str()){
                    bind_original(&root,original,b)?;
                    roots.insert(root);
                }
            }
            for visual in visuals.iter().copied().filter(|v|v["state"]=="native-identity-verified"){
                b.branch()?;
                let hash=pin(visual,"sha256")?;
                let portrait=array(candidate,"portraits",4096)?.iter().find(|p|p["source"]["sha256"]==hash&&p["receipt"]==visual["receipt"])
                    .ok_or("E_INTEGRITY: reviewed original absent from frozen candidate")?;
                let witness=&portrait["nativeIdentityWitness"];
                if operative::digest("research-reviewed-portrait-witness",witness)?!=visual["witnessDigest"]||
                    (!choice["canonicalBootstrap"].is_null()&&(witness["canonicalBootstrap"]!=choice["canonicalBootstrap"]||
                        choice["canonicalBootstrap"]["canonicalId"]!=identity||choice["canonicalBootstrap"]["entryDigest"]!=row["entryDigest"])){
                    return Err("E_INTEGRITY: reviewed original differs from exact approved identity witness".into());
                }
                let original=indexed_portrait_original(&occurrences,portrait,b)?;
                bind_original(&hash,original,b)?;
                roots.insert(hash);
            }
            pin_workspace(roots.len(),b)?;
            let projection=(roots.len()as u64).checked_mul(160).and_then(|n|n.checked_add(1024+identity.len()as u64))
                .ok_or("E_LIMIT: exact identity evidence projection")?;
            projection_bytes=projection_bytes.checked_add(projection).filter(|n|*n<=b.limits.memory_bytes/16)
                .ok_or("E_RESOURCE_EXHAUSTED: exact construction evidence by approved identity")?;
            evidence_by_identity.insert(identity,json!(roots));
        }
        drop(bind_original);
        let bindings=Value::Object(bindings);
        let(original_sources,missing)=construction_sources(s,&bindings,b)?;
        // Per-step admission may have spanned several K07 revisions. Bind
        // the complete retained selection against one actual local snapshot
        // before signing. An external mirror stays revision-exact.
        let local_roster=if authority.is_null()&&!identities.is_empty(){
            Some(taxonomy.local_research_roster_digest(&series,&identities,Some(&s["admission"]),b)?)
        }else{None};
        let mut queue=json!({"protocol":"asterion.research-approved-construction/1","producer":s["owner"],"revision":s["baseline"],"run":s["id"],
            "submission":submission,"taxonomy":{"namespace":taxonomy.source.namespace(),"revision":taxonomy.source.revision()},
            "series":series,"identities":identities,"evidenceByIdentity":evidence_by_identity,"sourceBindings":bindings,
            "originalSources":original_sources,"missingConstructionGrants":missing,"ownerAuthorized":true,"independentlyAdmitted":false});
        if let Some(digest)=local_roster{queue["localRosterDigest"]=json!(digest);}
        s["admission"]["constructionQueue"]=sign(self.signing.as_ref().ok_or("E_AUTHORITY: research queue owner")?,"native-research-construction-queue",&queue,b)?;
        s["constructionQueueRenewalRequired"]=json!(false);
        s["phase"]=json!("admitted");Ok(())
    }
    // A grant refresh is not a new identity selection, canonical allocation
    // or owner submission. Preserve the signed queue byte-for-byte; collection
    // consumes this separately signed delta only for that exact queue digest.
    pub(super) fn research_renew_construction_queue(&self,c:&Value,s:&mut Value,b:&mut Budget<'_>)->Result<()>{
        if s["phase"]!="admitted"||c["ownerSubmissionGrant"]!=true||c["canonicalAdmissionGrant"]!=true{
            return Err("E_PERMISSION: renewal requires previously admitted owner-approved queue".into());
        }
        let queue=&s["admission"]["constructionQueue"];
        let body=&queue["body"];
        let digest=verify_statement(&self.trust,self.source.namespace(),"native-research-construction-queue",body,&queue["proof"])?;
        if body["run"]!=s["id"]||body["producer"]!=s["owner"]||body["revision"]!=s["baseline"]||
            body["submission"]!=s["admission"]["submission"]||body["ownerAuthorized"]!=true{
            return Err("E_INTEGRITY: renewal queue does not bind the retained owner submission".into());
        }
        let (sources,missing)=construction_sources(s,&body["sourceBindings"],b)?;
        let renewal=json!({"protocol":"asterion.research-construction-renewal/1","queueDigest":digest,"submission":body["submission"],
            "producer":body["producer"],"revision":body["revision"],"run":body["run"],"taxonomy":body["taxonomy"],
            "identities":body["identities"],"originalSources":sources,"missingConstructionGrants":missing,"ownerAuthorized":true});
        s["admission"]["constructionGrantRenewal"]=sign(self.signing.as_ref().ok_or("E_AUTHORITY: research queue renewal owner")?,
            "native-research-construction-renewal",&renewal,b)?;
        s["constructionQueueRenewalRequired"]=json!(false);Ok(())
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn retained_factual_pins_follow_the_grant_and_exclude_contested_rows(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits::default(),&cancel);
        let mut assertions=(0..515).map(|i|json!({"sourceSha256":format!("{i:064x}"),"contested":i==2})).collect::<Vec<_>>();
        assertions.push(assertions[0].clone());
        let rows=Value::Array(assertions);
        let roots=evidence(&rows,&mut b).unwrap();
        assert_eq!(roots.len(),514);
        assert!(!roots.contains(&format!("{:064x}",2)));
        let mut small=Budget::new(operative::Limits{memory_bytes:4<<20,..Default::default()},&cancel);
        assert!(evidence(&rows,&mut small).is_err());
    }
    #[test]
    fn queue_signing_rechecks_every_earlier_approved_identity_and_series(){
        let series=json!({"canonicalId":"SE0042","entryDigest":"series-pin","object":"series-object"});
        let mut admission=json!({"series":series,"characters":{
            "first":{"canonicalId":"CH000001","entryDigest":"one","object":"a","series_code":"SE0042"},
            "last":{"canonicalId":"CH000002","entryDigest":"two","object":"b","series_code":"SE0042"}}});
        let mut pins=BTreeMap::from([("CH000001".into(),("a".into(),"one".into())),("CH000002".into(),("b".into(),"two".into()))]);
        assert!(check_admitted_selection(&admission,&series,&pins).is_ok());
        pins.get_mut("CH000001").unwrap().1="changed".into();
        assert!(check_admitted_selection(&admission,&series,&pins).is_err());
        pins.get_mut("CH000001").unwrap().1="one".into();
        admission["series"]["entryDigest"]=json!("other-series-pin");
        assert!(check_admitted_selection(&admission,&series,&pins).is_err());
        admission["series"]=series.clone();
        admission["characters"]["first"]=admission["characters"]["last"].clone();
        assert!(check_admitted_selection(&admission,&series,&pins).is_err());
    }
    #[test]
    fn pending_local_rebind_selects_only_existing_approved_names_and_series_targets(){
        let mut action=json!({"operation":"add","canonicalNamespace":"CH","entry":{"canonicalName":"Same name","aliases":["Alias",{"text":"Second alias"}],
            "series_code":"SE0042","relationships":[{"target":{"canonicalNamespace":"SE","canonicalId":"SE0042"}}]}});
        let (code,names,series)=local_pending_rebase_frontier(&action).unwrap();
        assert_eq!(code,"CH");assert_eq!(names,BTreeSet::from(["Alias".into(),"Same name".into(),"Second alias".into()]));
        assert_eq!(series,BTreeSet::from(["SE0042".into()]));
        action["entry"]["relationships"][0]["target"]["canonicalNamespace"]=json!("CH");
        assert!(local_pending_rebase_frontier(&action).is_err());
        assert!(local_pending_rebase_frontier(&json!({"operation":"retire","canonicalNamespace":"CH"})).is_err());
    }
    #[test]
    fn reviewed_alias_permission_covers_only_the_same_submissions_unchanged_new_peer(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{work:100000,..Default::default()},&cancel);
        let overlap="ab".repeat(32);let digest="cd".repeat(32);let submission="ef".repeat(32);
        let candidate=json!({"canonicalMatches":{"entries":[]},"rosterNameOverlap":overlap});
        assert!(approved_entry(&candidate,&json!({"mode":"new"}),&json!({})).is_err());
        let choice=approved_entry(&candidate,&json!({"mode":"new","distinctRoster":overlap}),&json!({})).unwrap();
        let admission=json!({"submission":submission,"characters":{"first":{"canonicalId":"CH000001","entryDigest":digest,
            "researchProvenance":{"submission":submission,"candidate":"first"}}}});
        let original=json!({"nameAlternatives":{"Shared":{}}});
        let current=json!({"nameAlternatives":{"Shared":{"CH000001":digest}}});
        let mut expected=original.clone();
        include_reviewed_peers(&mut expected,&current,&admission,&choice,&mut b).unwrap();
        assert_eq!(expected,current);
        for actual in [json!({"nameAlternatives":{"Shared":{"CH000001":"changed"}}}),
            json!({"nameAlternatives":{"Shared":{"CH000001":digest,"CH000002":"other"}}})]{
            let mut expected=original.clone();
            include_reviewed_peers(&mut expected,&actual,&admission,&choice,&mut b).unwrap();
            assert_ne!(expected,actual);
        }
    }
    #[test]
    fn exact_existing_unassociated_character_can_bootstrap_without_allocating_again(){
        let objective=json!({"mode":"update-characters","seriesScope":"SE0042"});
        let row=json!({"canonicalId":"CH000042","entryDigest":"12".repeat(32),"object":"exact-object",
            "lifecycle":"active","associationStatus":"unassociated","character":null,"series_code":"SE0042"});
        let matched=bootstrap_anchor(&objective,&[row.clone()]).unwrap();
        assert_eq!(matched["canonicalId"],"CH000042");
        let mut historical=row.clone();
        historical["canonicalId"]=json!("CH000042-A");historical["identity"]=json!("CH000042-A");
        assert!(bootstrap_anchor(&objective,&[historical.clone()]).is_none());
        historical["historicalIdentityOrdinal"]=json!(41);
        assert!(bootstrap_anchor(&objective,&[historical.clone()]).is_none());
        historical["historicalIdentityOrdinal"]=json!(42);
        assert_eq!(bootstrap_anchor(&objective,&[historical]).unwrap()["canonicalId"],"CH000042-A");
        let mut other=row.clone();other["series_code"]=json!("SE0043");other["canonicalId"]=json!("CH000043");
        let mut retired=row.clone();retired["lifecycle"]=json!("retired");retired["canonicalId"]=json!("CH000044");
        assert!(!portrait_match_in_scope(&objective,&other));
        assert!(!portrait_match_in_scope(&objective,&retired));
        assert!(bootstrap_anchor(&objective,&[other.clone(),retired.clone()]).is_none());
        assert_eq!(bootstrap_anchor(&objective,&[other.clone(),row.clone(),retired]).unwrap(),matched);
        let mut associated=row.clone();associated["character"]=json!({"object":"existing-graph"});
        assert!(bootstrap_anchor(&objective,&[associated]).is_none());
        let global=json!({"canonicalMatches":{"entries":[row.clone(),other]}});
        assert!(approved_entry(&global,&json!({"mode":"existing","canonicalId":"CH000043"}),&objective).is_err());
        assert_eq!(approved_entry(&global,&json!({"mode":"existing","canonicalId":"CH000042"}),&objective).unwrap()["canonicalId"],"CH000042");
        assert!(approved_entry(&global,&json!({"mode":"new"}),&objective).is_err());
        assert_eq!(approved_entry(&global,&json!({"mode":"new","distinctFromMatches":true}),&objective).unwrap()["mode"],"new");
        let mut linked=row.clone();linked["canonicalId"]=json!("CH000045");linked["series_code"]=json!("SE0044");
        linked["relationships"]=json!([{"target":{"canonicalNamespace":"SE","canonicalId":"SE0042"}}]);
        assert!(portrait_match_in_scope(&objective,&linked));
        assert!(bootstrap_anchor(&objective,&[row,linked]).is_none());
    }
    #[test]
    fn exact_owner_reviewed_portrait_rebinds_only_its_original_occurrence_after_grant_refresh(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{branches:100,..Default::default()},&cancel);
        let mut original=json!({"media":"image","receipt":"cd".repeat(32),"source":{
            "sha256":"ab".repeat(32),"bytes":367,"mime":"image/png","groups":["original-work"],"sourceGroup":"provider-work",
            "sourceGroups":["provider-work"],"provenance":{"assetId":"original"},
            "resource":{"namespace":"capture","revision":"exact-revision","object":"exact-portrait","lease":"old"},
            "rightsReceipt":"former-research","notBefore":1,"expires":2,"purposes":["research"]}});
        let portrait=json!({"source":original["source"],"receipt":original["receipt"],"identityVerified":true});
        original["source"]["resource"]["lease"]=json!("renewed");
        original["source"]["rightsReceipt"]=json!("fresh-construction");
        original["source"]["notBefore"]=json!(3);original["source"]["expires"]=json!(9);
        original["source"]["purposes"]=json!(["research","construct_owned_file"]);
        let restored=reviewed_portrait_original(std::slice::from_ref(&original),&portrait,&mut b).unwrap();
        assert_eq!(restored["source"]["resource"]["lease"],"renewed");
        assert_eq!(portrait["source"]["resource"]["lease"],"old");
        let mut other=original.clone();other["receipt"]=json!("ef".repeat(32));
        assert!(reviewed_portrait_original(std::slice::from_ref(&other),&portrait,&mut b).unwrap_err().to_string().contains("E_PENDING"));
        assert_eq!(reviewed_portrait_original(&[other,original.clone()],&portrait,&mut b).unwrap(),&original);
        for (field,wrong) in [
            ("resource",json!({"namespace":"capture","revision":"other-revision","object":"exact-portrait","lease":"renewed"})),
            ("groups",json!(["other-work"])),
            ("provenance",json!({"assetId":"other"})),
            ("bytes",json!(368)),
            ("mime",json!("image/jpeg"))]{
            let mut other=original.clone();other["source"][field]=wrong;
            assert!(reviewed_portrait_original(&[other],&portrait,&mut b).unwrap_err().to_string().contains("E_INTEGRITY"));
        }
        assert!(reviewed_portrait_original(&[original.clone(),original],&portrait,&mut b).unwrap_err().to_string().contains("duplicate"));
    }
    #[test]
    fn exact_portrait_review_selects_by_signed_occurrence_when_original_bytes_are_equal(){
        let hash="92".repeat(32);let first="a1".repeat(32);let selected="b2".repeat(32);
        let source=json!({"sha256":hash,"resource":{"object":"second-original","revision":"exact","namespace":"native"},
            "notBefore":1,"expires":20,"purposes":["research"]});
        let original=json!({"receipt":selected,"source":source,"identityVerified":true,"nativeIdentityWitness":{
            "identityVerified":true,"canonicalWrite":false,"originalSha256":hash,"source":source["resource"],
            "verificationKind":"provisional-independent-reference","provisionalCandidate":"character","canonicalCharacterUsed":false}});
        let mut other=original.clone();other["receipt"]=json!(first);
        other["source"]["resource"]["object"]=json!("first-original");
        other["identityVerified"]=json!(false);
        let row=json!({"key":"character","portraits":[other,original]});
        let identity=json!({"mode":"new"});
        let mut choice=json!({"portraitSha256":hash,"portraitInspection":{"state":"owner-attested-original-preview",
            "sha256":hash,"receipt":selected,"resource":source["resource"]}});
        let reviewed=reviewed_portrait(&row,&choice,&identity,10).unwrap();
        assert_eq!(reviewed["state"],"native-identity-verified");
        assert_eq!(reviewed["receipt"],selected);
        choice["portraitReceipt"]=json!(first);
        assert!(reviewed_portrait(&row,&choice,&identity,10).unwrap_err().to_string().contains("E_STALE"));
        let hash_only=json!({"portraitSha256":hash,"acknowledgeUnverifiedPortrait":true});
        assert!(reviewed_portrait(&row,&hash_only,&identity,10).unwrap_err().to_string().contains("E_AMBIGUOUS"));
    }
    #[test]
    fn independently_reviewed_character_sources_survive_as_distinct_originals(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{branches:200,..Default::default()},&cancel);
        let make=|byte:&str,receipt:&str,candidate:&str|{
            let hash=byte.repeat(32);let id=receipt.repeat(32);
            let source=json!({"sha256":hash,"resource":{"object":byte,"revision":"exact","namespace":"native"},
                "notBefore":1,"expires":20,"purposes":["research"]});
            let portrait=json!({"receipt":id,"source":source,"identityVerified":true,"nativeIdentityWitness":{
                "identityVerified":true,"canonicalWrite":false,"originalSha256":hash,"source":source["resource"],
                "verificationKind":"provisional-independent-reference","provisionalCandidate":candidate,"canonicalCharacterUsed":false}});
            let selection=json!({"portraitSha256":hash,"portraitReceipt":id,"portraitInspection":{
                "state":"owner-attested-original-preview","sha256":hash,"receipt":id,"resource":source["resource"]}});
            (portrait,selection)
        };
        let (first,primary)=make("ab","a1","character");
        let (second,extra)=make("cd","b2","character");
        let (foreign,wrong)=make("ef","c3","different-character");
        let row=json!({"key":"character","portraits":[first,second,foreign]});
        let identity=json!({"mode":"new"});
        let main=reviewed_portrait(&row,&primary,&identity,10).unwrap();
        let choice=json!({"supportingPortraits":[extra.clone()]});
        let checked=reviewed_supporting_portraits(&row,&choice,&identity,&main,10,&mut b).unwrap();
        assert_eq!(checked.len(),1);
        assert_eq!(checked[0]["sha256"],"cd".repeat(32));
        for invalid in [json!({"supportingPortraits":[extra.clone(),extra.clone()]}),
            json!({"supportingPortraits":[primary]}),json!({"supportingPortraits":[wrong]})]{
            assert!(reviewed_supporting_portraits(&row,&invalid,&identity,&main,10,&mut b).is_err());
        }
        let mut substituted=extra.clone();
        substituted["portraitInspection"]["resource"]["object"]=json!("foreign");
        assert!(reviewed_supporting_portraits(&row,&json!({"supportingPortraits":[substituted]}),&identity,&main,10,&mut b).is_err());
        assert!(reviewed_supporting_portraits(&row,&choice,&identity,&main,21,&mut b).is_err());
    }
    fn pending_external()->Value{
        json!({"phase":"admitting","id":"research-1","scope":"scope","owner":"owner","baseline":"revision",
            "admission":{"submission":"submission","pending":{"externalNamespace":"K07",
                "action":{"canonicalNamespace":"CH"},"externalRequest":{"contract":"asterion.nexus-corpus/1",
                    "providerPackage":"provider","providerSigner":"signer","mutation":{"idempotencyKey":"intent-1",
                    "expectedRevision":"authority-1","canonicalAuthority":"owner","authorityEpoch":"epoch","ownerContext":"submission"}}}}})
    }
    fn committed_receipt()->Value{
        json!({"state":"committed","idempotencyKey":"intent-1","mutationDigest":"a".repeat(64),
            "previousRevision":"authority-1","revision":"authority-2","receiptId":"receipt-1",
            "atomic":true,"duplicateDetectionPerformed":true,"relationshipsResolved":true,
            "effects":[{"canonicalNamespace":"CH","canonicalId":"CH000001","entryRevision":"entry-2"}]})
    }
    #[test]
    fn external_research_receipt_binds_exact_owner_intent_and_namespace(){
        let state=pending_external();let receipt=committed_receipt();
        let body=external_receipt_body(&state,&receipt).unwrap();
        assert_eq!(body["submission"],"submission");
        assert_eq!(body["nativeNamespace"],"K07");
        assert_eq!(body["receipt"],receipt);
        let mut wrong=receipt.clone();wrong["idempotencyKey"]=json!("another-intent");
        assert!(external_receipt_body(&state,&wrong).is_err());
        let mut wrong=receipt.clone();wrong["effects"][0]["canonicalNamespace"]=json!("SE");
        assert!(external_receipt_body(&state,&wrong).is_err());
        let mut wrong=receipt.clone();wrong["previousRevision"]=json!("another-revision");
        assert!(external_receipt_body(&state,&wrong).is_err());
        let mut wrong=receipt.clone();wrong["relationshipsResolved"]=json!(false);
        assert!(external_receipt_body(&state,&wrong).is_err());
        let mut wrong=receipt;wrong["effects"]=json!([]);
        assert!(external_receipt_body(&state,&wrong).is_err());
    }
}
