//! One-authority canonical refresh, with bounded resumable pages and an atomic
//! final semantic/index switch. Receiving pages never rewrites live entries.
//! The opening Android host authenticates the provider; this layer checks the
//! complete pinned snapshot, identity continuity and every actual reference.
use super::*;
use canonical_series::SnapshotPublication;
#[path="canonical_legacy_evidence.rs"] mod legacy;
#[path="canonical_legacy_projection.rs"] mod legacy_projection;

fn is_legacy(source: &Value) -> bool { source["contract"] == "asterion.fusion-legacy-json/1" }

fn chunk_ref(store:&impl ChunkRead,hash:Digest)->Result<Value>{
    let c=store.get(hash)?;Ok(json!({"chunk":hash.to_string(),"kind":c.kind.0,"bytes":c.bytes.len()}))
}
fn source(action:&Value)->Result<&Value>{
    let source=&action["source"];
    if is_legacy(source) {
        for field in ["id","revision","taxonomyRevision","canonicalAuthority","authorityEpoch"] {
            if operative::field(source,field)?.is_empty(){return Err("E_AUTHORITY: exact legacy canonical source binding".into());}
        }
        for field in ["archiveSha256","headerDigest","projectionChain"] {
            if !operative::field(source,field).is_ok_and(legacy::sha){return Err("E_SCHEMA: exact Fusion archive and normalization pins".into());}
        }
        if source["completeEnumeration"]!=true||!source["entryCount"].as_u64().is_some_and(|n|n>0){
            return Err("E_INCOMPLETE: owner-pinned complete legacy population required".into());
        }
        return Ok(source);
    }
    for field in ["id","revision","taxonomyRevision","canonicalAuthority","authorityEpoch","providerPackage","providerSigner"]{
        if operative::field(source,field)?.is_empty(){return Err("E_AUTHORITY: exact external canonical source binding".into());}
    }
    if source["contract"]!="asterion.nexus-corpus/1"||source["completeEnumeration"]!=true||source["entryCount"].as_u64().is_none(){
        return Err("E_INCOMPLETE: complete authenticated external taxonomy enumeration required".into());
    }Ok(source)
}
fn pending(root:&Value,action:&Value)->Result<Value>{
    let value=&root["payload"]["data"]["taxonomy"]["externalPending"];
    if value["schema"]!="asterion.canonical-snapshot-stage/1"||value["source"]!=*source(action)?{
        return Err("E_STALE: canonical snapshot stage belongs to another immutable source".into());
    }Ok(value.clone())
}
fn ensure_size(value:&Value,budget:&RefCell<&mut Budget<'_>>)->Result<()>{
    let bytes=crate::native_program::value_bytes(value,budget.borrow().limits.memory_bytes,0)?;
    if bytes.checked_mul(8).is_none_or(|bytes|bytes>budget.borrow().limits.memory_bytes){
        return Err("E_RESOURCE_EXHAUSTED: canonical staged metadata and encoding workspace".into());
    }budget.borrow_mut().charge(bytes.div_ceil(32)+1,0)
}
fn taxonomy_baseline(root:&Value,budget:&RefCell<&mut Budget<'_>>)->Result<String>{
    let fields=root["payload"]["data"]["taxonomy"].as_object().ok_or("E_TYPE: canonical taxonomy baseline")?;
    let mut retained=serde_json::Map::new();let mut size=0u64;
    for(key,value)in fields{
        if key=="externalPending"{continue;}
        size=size.checked_add(crate::native_program::value_bytes(value,budget.borrow().limits.memory_bytes,0)?+key.len()as u64+64)
            .filter(|bytes|*bytes<=budget.borrow().limits.memory_bytes/4).ok_or("E_RESOURCE_EXHAUSTED: exact canonical semantic baseline")?;
        retained.insert(key.clone(),value.clone());
    }
    budget.borrow_mut().charge(size.div_ceil(16)+1,0)?;
    operative::digest("canonical-snapshot-baseline/v1",&Value::Object(retained))
}
fn preserve_native_association(payload:&mut Value,previous:Option<&Value>)->Result<()>{
    let fields=payload.as_object_mut().ok_or("E_TYPE: canonical Character payload")?;
    for field in ["character","associationStatus"]{
        fields.remove(field);
        if let Some(value)=previous.and_then(|row|row["payload"].get(field)){fields.insert(field.into(),value.clone());}
    }Ok(())
}
fn validate_families(taxonomy:&Value,catalog:&Catalog)->Result<()>{
    let families=taxonomy["families"].as_object().ok_or("E_TYPE: complete canonical family semantics")?;
    for(code,family)in families{
        let definition=&catalog.namespace(code,false)?.definition;
        if definition.kind!="tag"||family.get("canonicalID").is_some_and(|id|*id!=*code)||
            definition.authority_contract["recognitionFamily"]!=*family{
            return Err("E_IDENTITY: canonical family semantics disagree with their authority-defined namespace".into());
        }
    }
    for(code,entry)in &catalog.namespaces{
        if entry.definition.kind=="tag"&&!families.contains_key(code){return Err("E_INCOMPLETE: canonical tag namespace omitted its recognition family".into());}
    }Ok(())
}
fn begin(store:&mut Store<'_,'_,'_>,baseline:&BTreeMap<String,Digest>,root:&Value,action:&Value)->Result<Value>{
    let actual=source(action)?;let taxonomy=&root["payload"]["data"]["taxonomy"];
    if !taxonomy["externalPending"].is_null(){return Err("E_CONFLICT: finish or explicitly abort the retained canonical snapshot before replacing it".into());}
    if !taxonomy["nativeMigration"].is_null(){
        return Err("E_AUTHORITY: a migrated native K07 cannot be replaced by another legacy snapshot or external mirror".into());
    }
    if !is_legacy(actual)&&!taxonomy["externalAuthority"].is_null(){
        for field in ["canonicalAuthority","authorityEpoch","providerPackage","providerSigner"]{
            if taxonomy["externalAuthority"][field]!=actual[field]{return Err("E_AUTHORITY: canonical refresh cannot silently replace the established authority".into());}
        }
    }
    let header=&action["header"];
    ensure_size(header,&store.budget)?;
    let header_digest=operative::digest("canonical-snapshot-header/v1",header)?;
    if taxonomy["externalAuthority"]["revision"]==actual["taxonomyRevision"]&&
        taxonomy["externalAuthority"]["headerDigest"].as_str().is_some_and(|prior|prior!=header_digest){
        return Err("E_INTEGRITY: canonical namespace semantics changed without a new source revision".into());
    }
    if is_legacy(actual){
        if actual["headerDigest"]!=header_digest{return Err("E_INTEGRITY: owner-approved legacy projection header changed".into());}
        legacy::manifest(&header["legacyMembers"])?;
        legacy::pinned_original_layout(actual,header,&store.budget)?;
        legacy::authority_bindings(header)?;
    }
    let definitions=header["namespaces"].as_array().filter(|entries|entries.len()<=MAX_NAMESPACE+1).ok_or("E_SCHEMA: bounded complete authority-defined namespaces")?;
    let mut next=header["taxonomy"].clone();
    if !next.is_object()||!next["families"].is_object()||!next["terms"].is_object()||!next["terms"].as_object().is_some_and(|terms|terms.is_empty()){
        return Err("E_SCHEMA: authority-supplied taxonomy semantics and streamed terms required".into());
    }
    for code in taxonomy["families"].as_object().ok_or("E_TYPE: retained canonical family map")?.keys(){
        if next["families"].get(code).is_none(){return Err("E_INCOMPLETE: complete canonical snapshot omitted a retained family identity".into());}
    }
    for field in ["canonicalIndex","seriesIndex","externalPending","externalAuthority","nativeMigration","candidateObjects"]{next.as_object_mut().ok_or("E_TYPE")?.remove(field);}
    let prior=Catalog::load(store,&taxonomy["canonicalIndex"])?;
    let mut catalog=Catalog{history:prior.history,counters:prior.counters,..Catalog::default()};
    let mut count=0u64;let mut codes=BTreeSet::new();let mut series=Value::Null;
    for entry in definitions{
        store.budget.borrow_mut().charge(1,0)?;
        let code=operative::field(entry,"code")?;
        let expected=entry["count"].as_u64().ok_or("E_SCHEMA: exact namespace population")?;
        count=count.checked_add(expected).ok_or("E_LIMIT: external namespace population")?;
        if !codes.insert(code.to_owned()){return Err("E_IDENTITY: duplicate authoritative namespace".into());}
        if code=="SE"{series=canonical_series::external::begin(store,&taxonomy["seriesIndex"],actual,entry)?;continue;}
        if catalog.namespaces.len()>=MAX_NAMESPACE{return Err("E_RESOURCE_EXHAUSTED: canonical namespace metadata extent".into());}
        let definition:Definition=serde_json::from_value(entry["definition"].clone())?;definition.validate()?;
        if definition.code!=code{return Err("E_IDENTITY: namespace definition disagrees with source identifier".into());}
        if let Some(old)=prior.namespaces.get(code){
            let d=&old.definition;
            if (d.kind.as_str(),d.minimum_digits,d.allocation_digits,d.max_depth)!=(definition.kind.as_str(),definition.minimum_digits,definition.allocation_digits,definition.max_depth){
                return Err("E_IDENTITY: external refresh changes established canonical identifier semantics".into());
            }
            if let Some(historical)=d.authority_contract["legacyIdentifierOrdinals"].as_object(){
                if historical.iter().any(|(id,ordinal)|definition.authority_contract["legacyIdentifierOrdinals"].get(id)!=Some(ordinal)){
                    return Err("E_IDENTITY: canonical refresh removed or reinterpreted a retained historical spelling".into());
                }
            }
        }
        let high=entry["highWater"].as_u64().ok_or("E_SCHEMA: authority allocation counter")?;
        if high<prior.high(store,code,"")?{return Err("E_IDENTITY: authoritative allocation history regressed".into());}
        let source=json!({"admission":"owner-authorized-canonical-source","sourceRevision":actual["taxonomyRevision"],"externalSnapshot":actual,
            "expectedCount":expected,"declaredHighWater":high,"nextOrdinal":0});
        catalog.namespaces.insert(code.into(),Namespace{definition:definition.clone(),count:0,state:"importing".into(),source});
        let hash=raw_put(store,&json!(high))?;catalog.counters=catalog.counters.insert(store,&key(code,""),hash)?;
        for(parent,value)in entry["branchHighWater"].as_object().ok_or("E_SCHEMA: authority-defined hierarchy counters")?{
            definition.parse(parent)?;let high=value.as_u64().ok_or("E_SCHEMA: branch allocation history")?;
            if high<prior.high(store,code,parent)?{return Err("E_IDENTITY: canonical branch allocation counter regressed".into());}
            let hash=raw_put(store,value)?;catalog.counters=catalog.counters.insert(store,&key(code,parent),hash)?;
        }
    }
    if count!=actual["entryCount"].as_u64().ok_or("E_SCHEMA")?||prior.namespaces.keys().any(|code|!codes.contains(code))||
        (!taxonomy["seriesIndex"].is_null()&&!codes.contains("SE")){
        return Err("E_INCOMPLETE: complete canonical snapshot omitted a namespace or population".into());
    }
    validate_families(&next,&catalog)?;
    next["canonicalIndex"]=catalog.value(store)?;next["seriesIndex"]=series;
    let order=crate::knowledge_native::taxonomy_order(&next,false)?;let scenery=crate::knowledge_native::taxonomy_order(&next,true)?;
    if header["recognitionOrder"]!=json!(order){return Err("E_IDENTITY: authoritative recognition order contradicts owner-approved Core family precedence".into());}
    next["subjectOrder"]=json!(order);next["sceneryOrder"]=json!(scenery);
    let objects=MerkleMap{root:baseline.get("objects").copied()};
    let profile:SemanticId=operative::field(root,"id")?.parse()?;
    let stable=objects.remove(store,&profile.key())?;
    let mut staged=json!({"schema":"asterion.canonical-snapshot-stage/1","source":actual,"taxonomy":next,"phase":"receiving","nextOrdinal":0,
        "objects":map_ref(store,objects)?,"stableObjects":map_ref(store,stable)?,"baselineTaxonomy":taxonomy_baseline(root,&store.budget)?,"sourceHeaderDigest":header_digest,
        "replacements":Value::Null,"pages":Value::Null,"verificationAfter":Value::Null,"verified":0});
    if is_legacy(actual) {
        staged["legacyMembers"]=header["legacyMembers"].clone();
        staged["legacyAuthorityEvidence"]=header["authorityEvidence"].clone();
        staged["legacySources"]=Value::Null;
        staged["legacySourceCount"]=json!(0);
        staged["legacyPendingRows"]=Value::Null;
        staged["legacyRawRowCount"]=json!(0);
        staged["legacyConsumedRowCount"]=json!(0);
        staged["projectionChain"]=Value::Null;
        staged["previousAuthority"]=taxonomy["externalAuthority"].clone();
        staged["preMigrationRevision"]=action["expected"].clone();
    }
    Ok(staged)
}
fn page(store:&mut Store<'_,'_,'_>,baseline:&BTreeMap<String,Digest>,root:&Value,action:&Value,namespace:NamespaceId)->Result<(Value,BTreeSet<Digest>)>{
    let mut state=pending(root,action)?;if state["phase"]!="receiving"{return Err("E_CONFLICT: canonical snapshot verification already began".into());}
    let bytes=operative::field(action,"pageJson")?.as_bytes();
    if bytes.len()as u64>MAX_SOURCE_PAGE||bytes.is_empty(){return Err("E_RESOURCE_EXHAUSTED: bounded canonical JSON page".into());}
    store.budget.borrow_mut().charge(bytes.len()as u64/32+1,bytes.len()as u64)?;
    let digest=format!("{:x}",Sha256::digest(bytes));
    if action["sha256"]!=digest{return Err("E_INTEGRITY: canonical source page bytes changed".into());}
    let ordinal=action["ordinal"].as_u64().ok_or("E_TYPE: canonical page ordinal")?;
    let next=state["nextOrdinal"].as_u64().ok_or("E_INTEGRITY: canonical page progress")?;
    let mut pages=read_map(store,&state["pages"])?;
    if ordinal<next{
        let prior=pages.get(store,&ordinal.to_be_bytes())?.ok_or("E_CONFLICT: replay is not a retained page boundary")?;
        if raw_json(store,prior)?["sha256"]!=digest{return Err("E_CONFLICT: replayed canonical page changed".into());}
        return Ok((state,BTreeSet::new()));
    }
    if ordinal!=next{return Err("E_CONFLICT: noncontiguous canonical page".into());}
    let rows:Vec<Value>=if is_legacy(&state["source"]){
        legacy::all_members_retained(&state)?;
        if bytes.len()as u64>store.budget.borrow().limits.memory_bytes/16{return Err("E_RESOURCE_EXHAUSTED: bounded normalized owner JSON page".into());}
        serde_json::from_value(legacy::parse(bytes)?)?
    }else{serde_json::from_slice(bytes)?};
    if rows.is_empty()||rows.len()>MAX_PAGE{return Err("E_RESOURCE_EXHAUSTED: canonical per-activation page extent".into());}
    let end=ordinal.checked_add(rows.len()as u64).filter(|end|Some(*end)<=state["source"]["entryCount"].as_u64()).ok_or("E_INTEGRITY: external snapshot exceeded complete enumeration")?;
    let prior_taxonomy=&root["payload"]["data"]["taxonomy"];
    let prior=Catalog::load(store,&prior_taxonomy["canonicalIndex"])?;
    let mut catalog=Catalog::load(store,&state["taxonomy"]["canonicalIndex"])?;
    let mut objects=read_map(store,&state["objects"])?;let mut replacements=read_map(store,&state["replacements"])?;
    let evidence=store.put(ChunkKind::NATIVE,bytes)?;
    let mut original=None;
    for(source_ordinal,entry)in rows.into_iter().enumerate(){
        let roster=if is_legacy(&state["source"]){legacy::origins(store,&mut state,&entry,&mut original)?}else{Value::Null};
        store.budget.borrow().check()?;
        let code=operative::field(&entry,"canonicalNamespace")?;let id=operative::field(&entry,"canonicalId")?;
        let mut payload=entry["payload"].clone();
        if !payload.is_object()||entry["aliases"]!=payload["aliases"]||entry["relationships"]!=payload["relationships"]||entry["revision"].as_str().is_none_or(str::is_empty){
            return Err("E_SCHEMA: exact authoritative canonical payload, aliases, relationships and revision".into());
        }
        if is_legacy(&state["source"]){
            let definition=if code=="SE"{serde_json::from_value::<Definition>(state["taxonomy"]["seriesIndex"]["source"]["definition"].clone())?}
                else{catalog.namespace(code,false)?.definition.clone()};
            legacy_projection::reconcile(&entry,&definition,&state["taxonomy"],&mut payload,&store.budget)?;
        }
        let source_record=if is_legacy(&state["source"])&&code=="CH"{legacy_projection::roster_origin(&entry,&payload,&roster)?}else{entry.clone()};
        payload["sourceRecord"]=source_record.clone();payload["sourceProvenance"]=json!({"source":state["source"],"sha256":digest,"ordinal":ordinal+source_ordinal as u64});
        let(row,old)=if code=="SE"{
            if payload["series_code"]!=id{return Err("E_IDENTITY: canonical SE payload disagreement".into());}
            let(index,row,old)=canonical_series::external::append(store,&state["taxonomy"]["seriesIndex"],&prior_taxonomy["seriesIndex"],namespace,payload)?;
            catalog.index_series_links(store,&row,true)?;state["taxonomy"]["seriesIndex"]=index;(row,old)
        }else{
            if payload["canonicalId"]!=id{return Err("E_IDENTITY: canonical payload identifier disagreement".into());}
            let def=catalog.namespace(code,false)?.definition.clone();let reference=Reference{canonical_namespace:code.into(),canonical_id:id.into()};
            let previous=if let Some(existing)=prior.namespaces.get(code){
                if def.legacy_ordinal(id).is_some()&&existing.definition.legacy_ordinal(id).is_none(){
                    if prior.ids.get(store,&key(code,id))?.is_some(){return Err("E_INTEGRITY: previous spelling exists without its authority definition".into());}
                    prior_native(store,baseline,root,&def,id)?
                }else{prior.entry(store,&reference)?}
            }else{prior_native(store,baseline,root,&def,id)?};
            if catalog.entry(store,&reference)?.is_some(){return Err("E_IDENTITY: duplicate canonical source identity across pages".into());}
            if let Some((_,old))=&previous{
                if is_legacy(&state["source"])&&code=="CH"{legacy::preserve_roster_lineage(old,&source_record)?;}
                preserve_source_revision(old,&source_record)?;
            }
            // External canonical metadata cannot replace or manufacture an
            // independently acquired operational Character capability. Its
            // exact supplied fields remain evidence in sourceRecord.
            if def.kind=="character"{preserve_native_association(&mut payload,previous.as_ref().map(|(_,old)|old))?;}
            let mut row=record(namespace,&def,payload,previous.as_ref().and_then(|(_,row)|row["id"].as_str()))?;
            if let Some((hash,old))=&previous{
                preserve_semantic_identity(Some(old),&row)?;row["payload"]["maintenance"]=json!({"operation":"external-snapshot","previousEntry":chunk_ref(store,*hash)?});
                refresh_record(&mut row)?;catalog.archive(store,&reference,*hash)?;
            }
            for(parent,ordinal)in def.counter_entries(id)?{
                if ordinal>catalog.high(store,code,parent)?{return Err("E_IDENTITY: imported canonical identity exceeds admitted allocator history".into());}
            }
            catalog.put(store,&row,None)?;install_taxonomy_projection(&mut state["taxonomy"],&catalog,&row,&store.budget)?;
            (row,previous.map(|(hash,_)|hash))
        };
        let semantic:SemanticId=operative::field(&row,"id")?.parse()?;
        if let Some(hash)=objects.get(store,&semantic.key())?{
            let chunk=store.get(hash)?;if chunk.kind!=ChunkKind::OBJECT{return Err("E_INTEGRITY: canonical prior object kind".into());}
            let old=crate::native_session::decode_projection(&chunk.bytes,store.budget.borrow().limits.memory_bytes/4)?;
            preserve_semantic_identity(Some(&old),&row)?;
        }
        for(table,root)in baseline{
            if table!="objects"&&(MerkleMap{root:Some(*root)}).get(store,&semantic.key())?.is_some(){return Err("E_IDENTITY: external snapshot changes semantic foundation".into());}
        }
        let hash=store.put(ChunkKind::OBJECT,&cbor::encode(&native_value(&row)?,Default::default())?)?;
        objects=objects.insert(store,&semantic.key(),hash)?;
        if let Some(old)=old{let reference=chunk_ref(store,hash)?;let value=raw_put(store,&reference)?;replacements=replacements.insert(store,old.to_string().as_bytes(),value)?;}
    }
    let source_ref=chunk_ref(store,evidence)?;
    let page=raw_put(store,&json!({"sha256":digest,"end":end,"source":source_ref}))?;
    pages=pages.insert(store,&ordinal.to_be_bytes(),page)?;
    state["pages"]=map_ref(store,pages)?;state["nextOrdinal"]=json!(end);state["objects"]=map_ref(store,objects)?;
    state["replacements"]=map_ref(store,replacements)?;state["taxonomy"]["canonicalIndex"]=catalog.value(store)?;
    if is_legacy(&state["source"]){let chain=legacy::next_chain(&state["projectionChain"],ordinal,&digest)?;state["projectionChain"]=json!(chain);}
    Ok((state,BTreeSet::from([evidence])))
}
fn verify(store:&mut Store<'_,'_,'_>,root:&Value,action:&Value,namespace:NamespaceId)->Result<(Value,bool)>{
    let mut state=pending(root,action)?;
    if state["nextOrdinal"]!=state["source"]["entryCount"]{return Err("E_INCOMPLETE: authoritative canonical population is still being received".into());}
    if is_legacy(&state["source"]) {
        if state["phase"]=="ready"{return Err("E_CONFLICT: explicit legacy activation is required; do not restart validation".into());}
        legacy::complete(store,&state)?;
        if state["projectionChain"]!=state["source"]["projectionChain"]{
            return Err("E_INCOMPLETE: retained original archive members and normalized projection do not match owner pins".into());
        }
    }
    let mut catalog=Catalog::load(store,&state["taxonomy"]["canonicalIndex"])?;
    for current in catalog.namespaces.values_mut(){
        if Some(current.count)!=current.source["expectedCount"].as_u64(){return Err("E_INCOMPLETE: exact authoritative namespace count not received".into());}
        current.state="active".into();
    }
    let series=&state["taxonomy"]["seriesIndex"];
    if !series.is_null()&&series["count"]!=series["source"]["count"]{return Err("E_INCOMPLETE: exact SE population not received".into());}
    let objects=read_map(store,&state["objects"])?;
    let limit=action["pageSize"].as_u64().filter(|n|*n>0&&*n<=MAX_PAGE as u64).ok_or("E_RESOURCE: bounded canonical verification slice")?;
    let cursor=if state["verificationAfter"].is_null(){None}else{Some(RangeCursor{root:objects.root,after:serde_json::from_value(state["verificationAfter"].clone())?,end_exclusive:None})};
    let maximum=usize::try_from(store.budget.borrow().limits.work.saturating_sub(store.budget.borrow().work))?;
    let cancel=store.budget.borrow().cancellation();let page=objects.range(store,&[],None,cursor.as_ref(),limit as usize,maximum,cancel)?;
    for(key,hash)in &page.entries{
        let chunk=store.get(*hash)?;if chunk.kind!=ChunkKind::OBJECT{return Err("E_INTEGRITY: staged canonical object kind".into());}
        let row=crate::native_session::decode_projection(&chunk.bytes,store.budget.borrow().limits.memory_bytes/4)?;
        let semantic:SemanticId=operative::field(&row,"id")?.parse()?;
        if semantic.namespace!=namespace||semantic.key().as_slice()!=key.as_slice()||row["kind"]!="Object"||row["authority"]!=namespace.to_string(){
            return Err("E_IDENTITY: staged canonical object map and authority disagree".into());
        }
        if row["type"]=="taxonomy:series"{
            canonical_series::external::verify(store,series,&row,*hash)?;
            catalog.validate_series_links(store,&state["taxonomy"],&row,&store.budget)?;
        }
        else if matches!(row["type"].as_str(),Some("taxonomy:candidate"|"taxonomy:term"|"taxonomy:canonical-entity")){
            let reference=ref_of(&row)?;let definition=&catalog.namespace(&reference.canonical_namespace,true)?.definition;
            let(current,actual)=catalog.entry(store,&reference)?.ok_or("E_INCOMPLETE: external snapshot omitted an existing identity; retain it explicitly as active or retired")?;
            if current!=*hash||actual!=row{return Err("E_INTEGRITY: staged canonical object and index disagree".into());}
            validate_record(definition,&row,namespace)?;catalog.validate_links(store,&state["taxonomy"],&row,false,&store.budget)?;
            if is_legacy(&state["source"]){legacy_projection::verify_term_references(&row,&catalog,&state["taxonomy"],store)?;}
        }
    }
    let complete=page.next.is_none();state["verificationAfter"]=page.next.map(|cursor|json!(cursor.after)).unwrap_or(Value::Null);
    state["verified"]=json!(state["verified"].as_u64().ok_or("E_INTEGRITY: verification progress")?.checked_add(page.entries.len()as u64).ok_or("E_LIMIT: verification count")?);
    state["phase"]=json!(if complete{"ready"}else{"verifying"});
    if complete{
        state["taxonomy"]["canonicalIndex"]=catalog.value(store)?;
        state["taxonomy"]["candidateObjects"]=json!({"table":"objects","nativeType":"taxonomy:candidate","canonicalNamespace":"CH","count":catalog.namespaces.get("CH").map_or(0,|n|n.count)});
    }Ok((state,complete))
}
fn rollback(store:&mut Store<'_,'_,'_>,root:&Value,action:&Value)->Result<Maintenance>{
    let active=&root["payload"]["data"]["taxonomy"]["nativeMigration"];
    let verified=&action["verifiedRollback"];
    let prior=&verified["taxonomy"];let ready=&prior["externalPending"];
    if active["mode"]!="local-k07"||active["source"]!=*source(action)?||
        active["activationParent"]!=verified["signedParent"]||ready["phase"]!="ready"||ready["source"]!=active["source"]{
        return Err("E_AUTHORITY: no authenticated immediate native activation to revert".into());
    }
    ensure_size(verified,&store.budget)?;
    let forward=read_map(store,&ready["replacements"])?;let mut reverse=MerkleMap::default();let mut cursor=None;
    loop{
        let maximum=usize::try_from(store.budget.borrow().limits.work.saturating_sub(store.budget.borrow().work))?;
        let cancel=store.budget.borrow().cancellation();
        let page=forward.range(store,&[],None,cursor.as_ref(),128,maximum,cancel)?;
        for(old,entry)in page.entries{
            let old=std::str::from_utf8(&old)?.parse::<Digest>()?;
            let next=ChunkRef::from_value(&native_value(&raw_json(store,entry)?)?)?;
            let old_ref=chunk_ref(store,old)?;
            if next.kind!=ChunkKind::OBJECT||old_ref["kind"]!=json!(ChunkKind::OBJECT.0){
                return Err("E_INTEGRITY: reverse canonical replacement kind".into());
            }
            let key=next.digest.to_string();
            if reverse.get(store,key.as_bytes())?.is_some(){return Err("E_INTEGRITY: ambiguous reverse canonical replacement".into());}
            let prior_ref=raw_put(store,&old_ref)?;reverse=reverse.insert(store,key.as_bytes(),prior_ref)?;
        }
        cursor=page.next;if cursor.is_none(){break;}
    }
    let objects=MerkleMap{root:Some(operative::field(verified,"objectsRoot")?.parse()?)};
    let mut taxonomy=prior.clone();let fields=taxonomy.as_object_mut().ok_or("E_INTEGRITY: signed previous canonical taxonomy")?;
    fields.remove("externalPending");fields.remove("externalAuthority");
    // Restore the prior semantic view but never reactivate a legacy writer
    // or discard a durable activation or its admitted source evidence.
    fields.insert("nativeMigration".into(),json!({"mode":"rollback-read-only","activation":active,
        "activatedRevision":action["expected"],"restoredFromRevision":verified["signedParent"],
        "legacyWritesEnabled":false,"localWritesEnabled":false}));
    let mut next=root.clone();next["payload"]["data"]["taxonomy"]=taxonomy;
    Ok(Maintenance::Changed{root:next,records:BTreeMap::new(),evidence:BTreeSet::new(),
        receipt:json!({"state":"native-activation-reverted-read-only","restoredFromRevision":verified["signedParent"],
            "localCanonicalAllocation":false,"legacyWritesEnabled":false,"independentEmpiricalAcceptance":false}),
        publication:Some(SnapshotPublication{objects,replacements:reverse})})
}

fn recover_native(store:&mut Store<'_,'_,'_>,root:&Value,action:&Value)->Result<Maintenance>{
    let taxonomy=&root["payload"]["data"]["taxonomy"];
    let state=&taxonomy["nativeMigration"];
    let operation=operative::field(action,"operation")?;
    let receipt=operative::field(action,"recoveryReceipt")?;
    if receipt.is_empty()||!taxonomy["externalAuthority"].is_null()||!taxonomy["externalPending"].is_null(){
        return Err("E_AUTHORITY: exact native-only recovery receipt required".into());
    }
    let mut next=root.clone();
    let mut publication=None;
    let (result,enabled)=match operation{
        "legacyPauseNative"=>{
            if state["mode"]!="local-k07"||state["source"]!=*source(action)?{return Err("E_CONFLICT: only active native K07 can enter recovery".into());}
            let mut retained=state.clone();
            retained["mode"]=json!("recovery-read-only");
            retained["recovery"]=json!({"frozenFromRevision":action["expected"],"receipt":receipt});
            next["payload"]["data"]["taxonomy"]["nativeMigration"]=retained;
            ("native-recovery-read-only",false)
        },
        "legacyResumeNative"=>{
            if state["mode"]!="recovery-read-only"||state["source"]!=*source(action)?||state["recovery"]["receipt"]!=receipt||
                operative::field(action,"reconciliationReceipt")?.is_empty(){
                return Err("E_CONFLICT: resume requires the exact retained recovery hold and approved reconciliation".into());
            }
            let mut retained=state.clone();
            retained["mode"]=json!("local-k07");
            retained["lastRecovery"]=json!({"hold":state["recovery"],"resumedFromRevision":action["expected"],"reconciliationReceipt":action["reconciliationReceipt"]});
            retained.as_object_mut().ok_or("E_INTEGRITY: native authority metadata")?.remove("recovery");
            next["payload"]["data"]["taxonomy"]["nativeMigration"]=retained;
            ("native-authority-resumed-without-reverting-decisions",true)
        },
        "legacyReactivate"=>{
            let verified=&action["verifiedReactivation"];
            let activation=&state["activation"];
            if state["mode"]!="rollback-read-only"||activation["source"]!=*source(action)?||
                state["activatedRevision"]!=verified["activatedRevision"]||verified["taxonomy"]["nativeMigration"]!=*activation||
                operative::field(action,"reconciliationReceipt")?.is_empty(){
                return Err("E_AUTHORITY: exact independently opened signed activation required".into());
            }
            ensure_size(verified,&store.budget)?;
            let objects=MerkleMap{root:Some(operative::field(verified,"objectsRoot")?.parse()?)};
            let replacements=read_map(store,&verified["replacements"])?;
            next["payload"]["data"]["taxonomy"]=verified["taxonomy"].clone();
            next["payload"]["data"]["taxonomy"]["nativeMigration"]["lastRecovery"]=json!({"reactivatedRevision":state["activatedRevision"],
                "restoredFromRevision":action["expected"],"recoveryReceipt":receipt,"reconciliationReceipt":action["reconciliationReceipt"]});
            publication=Some(SnapshotPublication{objects,replacements});
            ("native-activation-restored",true)
        },
        _=>return Err("E_TYPE: native recovery operation".into()),
    };
    if enabled{
        let active=&mut next["payload"]["data"]["taxonomy"]["nativeMigration"];
        if !active["installedReview"].is_null(){
            let proof=&action["verifiedRecoveryReview"];
            if proof["schema"]!="asterion.k07-verified-recovery/1"||proof["revision"]!=action["expected"]||
                proof["issuer"]!=active["installedReview"]["issuer"]||proof["recoveryReceipt"]!=receipt||
                proof["reconciliationReceipt"]!=action["reconciliationReceipt"]||proof["freezeReceipt"]!=active["freezeReceipt"]{
                return Err("E_AUTHORITY: separately reviewed installed K07 recovery required".into());
            }
            active["lastRecovery"]["verifiedReview"]=proof.clone();
        }
    }
    Ok(Maintenance::Changed{root:next,records:BTreeMap::new(),evidence:BTreeSet::new(),
        receipt:json!({"state":result,"localCanonicalAllocation":enabled,"legacyWritesEnabled":false,"independentEmpiricalAcceptance":false}),publication})
}

pub(super) fn maintain(writer:&mut Writer,baseline:&BTreeMap<String,Digest>,root:&Value,action:&Value,namespace:NamespaceId,budget:&mut Budget<'_>)->Result<Maintenance>{
    let mut store=Store{writer,budget:RefCell::new(budget)};
    let mut next=root.clone();let mut evidence=BTreeSet::new();let mut publication=None;
    let operation=operative::field(action,"operation")?;
    let native_mode=operation.starts_with("legacy");
    if native_mode!=is_legacy(source(action)?){return Err("E_AUTHORITY: canonical source mode and operation disagree".into());}
    if operation=="legacyRollback"{return rollback(&mut store,root,action);}
    if matches!(operation,"legacyReactivate"|"legacyPauseNative"|"legacyResumeNative"){return recover_native(&mut store,root,action);}
    if matches!(operation,"externalPage"|"externalVerify"|"legacyMember"|"legacyPage"|"legacyVerify"|"legacyActivate"){
        let retained=pending(root,action)?;let profile:SemanticId=operative::field(root,"id")?.parse()?;
        let live=MerkleMap{root:baseline.get("objects").copied()};
        let stable=live.remove(&mut store,&profile.key())?;
        if stable.root!=read_map(&store,&retained["stableObjects"])?.root{
            return Err("E_CONFLICT: native canonical objects changed while the external snapshot was staged; abort and restart preserves the concurrent correction".into());
        }
        if retained["baselineTaxonomy"]!=taxonomy_baseline(root,&store.budget)?{
            return Err("E_CONFLICT: canonical taxonomy semantics changed while the external snapshot was staged; abort and restart preserves the concurrent correction".into());
        }
    }
    let (state,complete)=match operation{
        "externalBegin"|"legacyBegin"=>(begin(&mut store,baseline,root,action)?,false),
        "legacyMember"=>{
            let mut state=pending(root,action)?;
            if state["phase"]!="receiving"{return Err("E_CONFLICT: legacy evidence is frozen for verification".into());}
            if let Some(raw)=legacy::retain(&mut store,&mut state,action)?{evidence.insert(raw);}
            else{return Ok(Maintenance::Unchanged(json!({"state":"legacy-member-already-retained","nextOrdinal":state["nextOrdinal"]}))); }
            (state,false)
        },
        "externalPage"|"legacyPage"=>{let(state,roots)=page(&mut store,baseline,root,action,namespace)?;
            if roots.is_empty()&&native_mode{return Ok(Maintenance::Unchanged(json!({"state":"legacy-page-already-retained","nextOrdinal":state["nextOrdinal"]}))); }
            evidence=roots;(state,false)},
        "externalVerify"=>verify(&mut store,root,action,namespace)?,
        "legacyVerify"=>{let(state,_)=verify(&mut store,root,action,namespace)?;(state,false)},
        "legacyActivate"=>{
            let state=pending(root,action)?;
            legacy::complete(&store,&state)?;
            if state["phase"]!="ready"||state["projectionChain"]!=state["source"]["projectionChain"]||action["freezeReceipt"].as_str().is_none_or(str::is_empty){
                return Err("E_PERMISSION: independently checked legacy stage and actual frozen-writer confirmation required".into());
            }
            (state,true)
        },
        "externalAbort"|"legacyAbort"=>{pending(root,action)?;next["payload"]["data"]["taxonomy"].as_object_mut().ok_or("E_TYPE")?.remove("externalPending");
            return Ok(Maintenance::Changed{root:next,records:BTreeMap::new(),evidence,receipt:json!({"state":"snapshot-aborted","activeCanonicalUnchanged":true}),publication:None});},
        _=>return Err("E_UNSUPPORTED: canonical external synchronization operation".into()),
    };
    ensure_size(&state,&store.budget)?;
    if complete{
        let mut taxonomy=state["taxonomy"].clone();let actual=&state["source"];
        if native_mode {
            taxonomy["nativeMigration"]=json!({"mode":"local-k07","source":actual,"headerDigest":state["sourceHeaderDigest"],
                "sourceMembers":state["legacySources"],"sourceMemberManifest":state["legacyMembers"],"authorityEvidence":state["legacyAuthorityEvidence"],"rawRowCount":state["legacyRawRowCount"],
                "consumedRowCount":state["legacyConsumedRowCount"],"projectionPages":state["pages"],"legacyAuthority":state["previousAuthority"],
                 "preMigrationRevision":state["preMigrationRevision"],"activationParent":action["expected"],
                "freezeReceipt":action["freezeReceipt"],"legacyWritesEnabled":false});
            if !action["verifiedInstalledReview"].is_null(){
                taxonomy["nativeMigration"]["installedReview"]=action["verifiedInstalledReview"].clone();
            }
        } else {
            taxonomy["externalAuthority"]=json!({"contract":"asterion.nexus-corpus/1","mode":"external-authority","completeSnapshot":true,
            "canonicalAuthority":actual["canonicalAuthority"],"authorityEpoch":actual["authorityEpoch"],"providerPackage":actual["providerPackage"],"providerSigner":actual["providerSigner"],
            "revision":actual["taxonomyRevision"],"snapshot":actual["id"],"entryCount":actual["entryCount"],"source":actual,"headerDigest":state["sourceHeaderDigest"]});
        }
        next["payload"]["data"]["taxonomy"]=taxonomy;
        publication=Some(SnapshotPublication{objects:read_map(&store,&state["objects"])?,replacements:read_map(&store,&state["replacements"])?});
    }else{next["payload"]["data"]["taxonomy"]["externalPending"]=state.clone();}
    let receipt=json!({"state":match (native_mode,complete) {
        (true,true)=>"legacy-native-authority-activated",(true,false)=>"legacy-snapshot-staged",
        (false,true)=>"external-snapshot-published",(false,false)=>"external-snapshot-staged"},
        "complete":complete,"source":state["source"],"nextOrdinal":state["nextOrdinal"],
        "verified":state["verified"],"phase":state["phase"],"localCanonicalAllocation":native_mode&&complete,
        "legacySourceCount":state["legacySourceCount"],"legacyRawRowCount":state["legacyRawRowCount"],"legacyConsumedRowCount":state["legacyConsumedRowCount"],
        "independentEmpiricalAcceptance":false});
    Ok(Maintenance::Changed{root:next,records:BTreeMap::new(),evidence,receipt,publication})
}
pub(crate) fn refresh_snapshot_closures(store:&mut impl ChunkWrite,manifest:&mut crate::neutral::identity::RevisionManifest,replacements:MerkleMap,memory:u64)->Result<()>{
    use crate::neutral::{closure::Closure,identity::DependencyClass};
    for export in manifest.exports.values_mut(){
        let chunk=store.get(export.closure)?;if chunk.kind!=ChunkKind::CLOSURE{return Err("E_INTEGRITY: canonical snapshot export closure kind".into());}
        let mut closure=Closure::from_bytes_bounded(&chunk.bytes,memory/2)?;let mut changed=false;
        for edge in &mut closure.roots{
            if edge.class==DependencyClass::Operative{if let Some(hash)=replacements.get(store,edge.target.digest.to_string().as_bytes())?{
                let value=raw_json(store,hash)?;let replacement=ChunkRef::from_value(&native_value(&value)?)?;
                if edge.target.kind!=ChunkKind::OBJECT||replacement.kind!=ChunkKind::OBJECT{return Err("E_INTEGRITY: canonical replacement must retain native Object kind".into());}
                let prior=store.get(edge.target.digest)?;edge.target.verify(&prior)?;
                let next=store.get(replacement.digest)?;replacement.verify(&next)?;
                let prior=crate::native_session::decode_projection(&prior.bytes,memory/8)?;
                let next=crate::native_session::decode_projection(&next.bytes,memory/8)?;
                if !matches!(next["type"].as_str(),Some("taxonomy:candidate"|"taxonomy:series"|"taxonomy:term"|"taxonomy:canonical-entity")){
                    return Err("E_IDENTITY: external snapshot replacement is not an admitted canonical record".into());
                }
                preserve_semantic_identity(Some(&prior),&next)?;
                edge.target=replacement;changed=true;
            }}
        }
        if changed{export.closure=store.put(ChunkKind::CLOSURE,&closure.bytes()?)?;}
    }Ok(())
}

#[cfg(test)]
mod tests{
    use super::*;
    use crate::neutral::{MemoryStore,container::ReadLimits,identity::{RevisionManifest,Export,DependencyClass},closure::{Closure,Edge}};

    fn definition(code:&str,kind:&str)->Definition{
        Definition{code:code.into(),kind:kind.into(),minimum_digits:if code=="CH"{6}else{2},allocation_digits:if code=="CH"{6}else{3},
            max_depth:0,names:vec![kind.into()],relationships:BTreeMap::new(),authority_contract:json!({"fixture":"actual-authority-rules"})}
    }
    fn source(count:u64)->Value{json!({"id":"frozen-snapshot","revision":"originals-r1","taxonomyRevision":"canonical-r1",
        "canonicalAuthority":"owner-core","authorityEpoch":"1","providerPackage":"owner.nexus","providerSigner":"pinned-provider-key",
        "contract":"asterion.nexus-corpus/1","completeEnumeration":true,"entryCount":count})}
    fn profile(namespace:NamespaceId)->Value{json!({"id":SemanticId::mint(namespace).unwrap().to_string(),"kind":"Object","type":"asterion:profile",
        "authority":namespace.to_string(),"payload":{"data":{"taxonomy":{"families":{},"terms":{}}}}})}
    fn object(store:&mut impl ChunkWrite,row:&Value)->Digest{
        store.put(ChunkKind::OBJECT,&cbor::encode(&native_value(row).unwrap(),Default::default()).unwrap()).unwrap()
    }

    #[test]
    fn explicitly_sourced_ch_spelling_does_not_create_new_hierarchy_or_change_new_allocations(){
        let mut def=definition("CH","character");
        assert!(def.parse("CH001234-A").is_err());
        def.authority_contract["legacyIdentifierOrdinals"]=json!({"CH001234-A":1234});
        def.validate().unwrap();
        assert_eq!(def.counter_entries("CH001234-A").unwrap(),vec![("",1234)]);
        let hash:Digest="ab".repeat(32).parse().unwrap();
        let historical=json!({"payload":{"canonicalId":"CH001234-A","identity":"CH001234-A","historicalIdentityOrdinal":999}});
        let authorized=public_entry(hash,&historical,&def);
        assert!(existing_character_spelling(&authorized));
        assert_eq!(authorized["historicalIdentityOrdinal"],1234);
        let other=public_entry(hash,&historical,&definition("CH","character"));
        assert!(!existing_character_spelling(&other));
        assert!(other.get("historicalIdentityOrdinal").is_none());
        assert_eq!(def.parent("CH001234-A").unwrap(),None);
        assert!(def.parse("CH001234-B").is_err());
        assert_eq!(def.next(None,1235).unwrap(),"CH001235");
        def.authority_contract["legacyIdentifierOrdinals"]["CH001234-A"]=json!(1235);
        assert!(def.validate().is_err());
    }

    #[test]
    fn legacy_snapshot_requires_exact_archived_evidence_and_separate_activation(){
        let directory=tempfile::tempdir().unwrap();
        let mut writer=Writer::create(directory.path().join("legacy.ast"),ReadLimits::default()).unwrap();
        let namespace=NamespaceId::mint().unwrap();let mut root=profile(namespace);
        let id:SemanticId=root["id"].as_str().unwrap().parse().unwrap();
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(operative::Limits{work:10_000_000,read_bytes:128<<20,..Default::default()},&cancel);
        let baseline={
            let mut store=Store{writer:&mut writer,budget:RefCell::new(&mut budget)};
            let hash=object(&mut store,&root);
            BTreeMap::from([("objects".into(),MerkleMap::default().insert(&mut store,&id.key(),hash).unwrap().root.unwrap())])
        };
        let raw=r#"{"id":"CH000001","name":"Original character"}"#;
        let entries=json!([{"canonicalNamespace":"CH","canonicalId":"CH000001","revision":"owner-original-1","aliases":[],"relationships":[],
            "legacyOrigins":[{"member":"characters.json","pointer":"","record":serde_json::from_str::<Value>(raw).unwrap()}],
            "payload":{"canonicalId":"CH000001","canonicalName":"Original character","aliases":[],"relationships":[]}}]);
        let encoded=entries.to_string();let digest=format!("{:x}",Sha256::digest(encoded.as_bytes()));
        let actual_authority=json!({"definition":definition("CH","character"),"nextId":"CH000003","branchHighWater":{},"families":{},"recognitionOrder":[]});
        let authority_raw=actual_authority.to_string();
        let header=json!({"namespaces":[{"code":"CH","definition":definition("CH","character"),"count":1,"highWater":2,"branchHighWater":{}}],
            "taxonomy":{"families":{},"terms":{}},"recognitionOrder":[],
            "authorityEvidence":{
                "/namespaces/0/definition":{"member":"authority.json","pointer":"/definition"},
                "/namespaces/0/highWater":{"member":"authority.json","pointer":"/nextId","transform":"next-canonical-id"},
                "/namespaces/0/branchHighWater":{"member":"authority.json","pointer":"/branchHighWater"},
                "/taxonomy/families":{"member":"authority.json","pointer":"/families"},
                "/recognitionOrder":{"member":"authority.json","pointer":"/recognitionOrder"}},
            "legacyMembers":{"characters.json":{"sha256":format!("{:x}",Sha256::digest(raw.as_bytes())),"bytes":raw.len(),
                "role":"original","precedence":0,"characterRoster":{"lineage":"fixture","revision":"b".repeat(64),"scope":"identity-only"},
                "populations":[{"pointer":"","kind":"object","idField":"id","count":1}]},
                "authority.json":{"sha256":format!("{:x}",Sha256::digest(authority_raw.as_bytes())),"bytes":authority_raw.len(),
                    "role":"supporting-evidence","container":"correction-file","authorityValues":{"/definition":actual_authority["definition"],
                    "/nextId":actual_authority["nextId"],"/branchHighWater":{},"/families":{},"/recognitionOrder":[]}}}});
        let source=json!({"contract":"asterion.fusion-legacy-json/1","id":"legacy-archive","revision":"archive-1","taxonomyRevision":"owner-source-1",
            "canonicalAuthority":"owner","authorityEpoch":"1","archiveSha256":"a".repeat(64),"completeEnumeration":true,"entryCount":1,
            "headerDigest":operative::digest("canonical-snapshot-header/v1",&header).unwrap(),
            "projectionChain":legacy::next_chain(&Value::Null,0,&digest).unwrap()});
        let change=|writer:&mut Writer,budget:&mut Budget<'_>,root:&Value,action:Value|{
            maintain(writer,&baseline,root,&action,namespace,budget)
        };
        let apply=|writer:&mut Writer,budget:&mut Budget<'_>,root:&mut Value,action:Value|{
            let Maintenance::Changed{root:next,publication,receipt,..}=change(writer,budget,root,action).unwrap() else{panic!("stage not committed");};
            *root=next;(publication.is_some(),receipt)
        };
        apply(&mut writer,&mut budget,&mut root,json!({"operation":"legacyBegin","source":source,"header":header,"expected":"pinned-head"}));
        let page=json!({"operation":"legacyPage","source":source,"ordinal":0,"sha256":digest,"pageJson":encoded});
        assert!(change(&mut writer,&mut budget,&root,page.clone()).is_err());
        apply(&mut writer,&mut budget,&mut root,json!({"operation":"legacyMember","source":source,"member":"characters.json","memberJson":raw}));
        assert!(change(&mut writer,&mut budget,&root,page.clone()).is_err());
        apply(&mut writer,&mut budget,&mut root,json!({"operation":"legacyMember","source":source,"member":"authority.json","memberJson":authority_raw}));
        apply(&mut writer,&mut budget,&mut root,page.clone());
        assert!(matches!(change(&mut writer,&mut budget,&root,page).unwrap(),Maintenance::Unchanged(_)));
        let activate=json!({"operation":"legacyActivate","source":source,"freezeReceipt":"owner-fixture","expected":"signed-ready-head"});
        assert!(change(&mut writer,&mut budget,&root,activate.clone()).is_err());
        assert!(!apply(&mut writer,&mut budget,&mut root,json!({"operation":"legacyVerify","source":source,"pageSize":16})).0);
        assert!(root["payload"]["data"]["taxonomy"]["nativeMigration"].is_null());
        let historical=root["payload"]["data"]["taxonomy"].clone();
        let (published,receipt)=apply(&mut writer,&mut budget,&mut root,activate);
        assert!(published);assert_eq!(receipt["localCanonicalAllocation"],true);
        assert!(root["payload"]["data"]["taxonomy"]["externalAuthority"].is_null());
        assert_eq!(root["payload"]["data"]["taxonomy"]["nativeMigration"]["preMigrationRevision"],"pinned-head");
        let mut rollback=json!({"operation":"legacyRollback","source":source,"expected":"activated-head",
            "verifiedRollback":{"signedParent":"wrong-head","taxonomy":historical,"objectsRoot":baseline["objects"].to_string()}});
        assert!(change(&mut writer,&mut budget,&root,rollback.clone()).is_err());
        rollback["verifiedRollback"]["signedParent"]=json!("signed-ready-head");
        let (published,restored)=apply(&mut writer,&mut budget,&mut root,rollback);
        assert!(published);assert_eq!(restored["state"],"native-activation-reverted-read-only");
        assert_eq!(root["payload"]["data"]["taxonomy"]["nativeMigration"]["mode"],"rollback-read-only");
        assert!(root["payload"]["data"]["taxonomy"]["externalAuthority"].is_null());
        assert!(root["payload"]["data"]["taxonomy"]["externalPending"].is_null());
    }

    #[test]
    fn external_canonical_fields_cannot_replace_or_create_an_acquired_character(){
        let namespace=NamespaceId::mint().unwrap();let foreign=NamespaceId::mint().unwrap();let def=definition("CH","character");
        let actual=json!({"namespace":foreign.to_string(),"object":SemanticId::mint(foreign).unwrap().to_string(),"revision":Digest([8;32]).to_string()});
        let previous=record(namespace,&def,json!({"canonicalId":"CH000071","canonicalName":"Retained identity","aliases":[],"character":actual}),None).unwrap();
        let source=json!({"canonicalId":"CH000071","canonicalName":"Corrected canonical name","aliases":[],
            "character":{"namespace":"unverified-source-association"},"associationStatus":"associated"});
        let mut payload=source.clone();payload["sourceRecord"]=source.clone();preserve_native_association(&mut payload,Some(&previous)).unwrap();
        let next=record(namespace,&def,payload,previous["id"].as_str()).unwrap();
        assert_eq!(next["payload"]["character"],previous["payload"]["character"]);
        assert_eq!(next["payload"]["sourceRecord"],source);
        assert_ne!(next["payload"]["revision"],previous["payload"]["revision"]);
        let mut fresh=source;preserve_native_association(&mut fresh,None).unwrap();
        let fresh=record(namespace,&def,fresh,None).unwrap();
        assert!(fresh["payload"]["character"].is_null());assert_eq!(fresh["payload"]["associationStatus"],"unassociated");
    }

    #[test]
    fn staged_profile_progress_does_not_hide_a_concurrent_taxonomy_correction(){
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(Default::default(),&cancel);let budget=RefCell::new(&mut budget);
        let mut root=profile(NamespaceId::mint().unwrap());let original=taxonomy_baseline(&root,&budget).unwrap();
        root["payload"]["data"]["taxonomy"]["externalPending"]=json!({"nextOrdinal":512,"phase":"receiving"});
        assert_eq!(taxonomy_baseline(&root,&budget).unwrap(),original);
        root["payload"]["data"]["unrelatedInspectionPreference"]=json!("large");
        assert_eq!(taxonomy_baseline(&root,&budget).unwrap(),original);
        root["payload"]["data"]["taxonomy"]["families"]["HC"]=json!({"scope":"subject","dependencies":[]});
        assert_ne!(taxonomy_baseline(&root,&budget).unwrap(),original);
    }

    #[test]
    fn canonical_source_revisions_bind_actual_entry_content(){
        let entry=json!({"canonicalNamespace":"SE","canonicalId":"SE0010","revision":"series-r2","aliases":[],"relationships":[],
            "payload":{"series_code":"SE0010","canonical_name":"Source Name","aliases":[],"relationships":[]}});
        let previous=json!({"payload":{"sourceRecord":entry}});
        preserve_source_revision(&previous,&previous["payload"]["sourceRecord"]).unwrap();
        let mut correction=previous["payload"]["sourceRecord"].clone();correction["payload"]["canonical_name"]=json!("Approved Correction");
        assert!(preserve_source_revision(&previous,&correction).is_err());
        correction["revision"]=json!("series-r3");preserve_source_revision(&previous,&correction).unwrap();
    }

    #[test]
    fn ordinary_content_edits_cannot_forge_snapshot_progress(){
        let previous=profile(NamespaceId::mint().unwrap());let mut altered=previous.clone();
        altered["payload"]["data"]["taxonomy"]["externalPending"]=json!({"schema":"asterion.canonical-snapshot-stage/1","phase":"ready"});
        assert!(protect_generic_change(Some(&previous),&altered).is_err());
    }

    #[test]
    fn snapshot_preserves_the_explicit_published_object_map_not_other_stored_candidates(){
        let directory=tempfile::tempdir().unwrap();let mut writer=Writer::create(directory.path().join("canonical.ast"),ReadLimits::default()).unwrap();
        let namespace=NamespaceId::mint().unwrap();let root=profile(namespace);let profile_id:SemanticId=root["id"].as_str().unwrap().parse().unwrap();
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(operative::Limits{work:10_000_000,read_bytes:128<<20,..Default::default()},&cancel);
        let mut store=Store{writer:&mut writer,budget:RefCell::new(&mut budget)};
        let profile_hash=object(&mut store,&root);let mut baseline=MerkleMap::default().insert(&mut store,&profile_id.key(),profile_hash).unwrap();
        let retained=json!({"id":SemanticId::mint(namespace).unwrap().to_string(),"kind":"Object","type":"owner:retained","authority":namespace.to_string(),"payload":{"value":7}});
        let retained_id:SemanticId=retained["id"].as_str().unwrap().parse().unwrap();let retained_hash=object(&mut store,&retained);
        baseline=baseline.insert(&mut store,&retained_id.key(),retained_hash).unwrap();
        // An unpublished candidate's chunks can be physically present while
        // the pinned publication still selects the retained object above.
        let mut unpublished=retained.clone();unpublished["payload"]["value"]=json!(99);let other_hash=object(&mut store,&unpublished);
        let other=baseline.insert(&mut store,&retained_id.key(),other_hash).unwrap();assert_ne!(baseline.root,other.root);
        let roots=BTreeMap::from([("objects".into(),baseline.root.unwrap())]);
        let action=json!({"source":source(0),"header":{"namespaces":[],"taxonomy":{"families":{},"terms":{}},"recognitionOrder":[]}});
        let stage=begin(&mut store,&roots,&root,&action).unwrap();
        let actual=read_map(&store,&stage["objects"]).unwrap();assert_eq!(actual.root,baseline.root);
        assert_eq!(actual.get(&store,&retained_id.key()).unwrap(),Some(retained_hash));
        assert_ne!(actual.get(&store,&retained_id.key()).unwrap(),Some(other_hash));
    }

    #[test]
    fn every_family_agrees_with_its_actual_namespace_semantics(){
        let mut catalog=Catalog::default();let mut def=definition("HC","tag");
        let family=json!({"canonicalID":"HC","scope":"subject","dependencies":[],"applicability":{"requires":"visible-hair"}});
        def.authority_contract["recognitionFamily"]=family.clone();
        catalog.namespaces.insert("HC".into(),Namespace{definition:def,count:0,state:"importing".into(),source:json!({})});
        let taxonomy=json!({"families":{"HC":family},"terms":{}});validate_families(&taxonomy,&catalog).unwrap();
        let mut altered=taxonomy.clone();altered["families"]["HC"]["scope"]=json!("image");assert!(validate_families(&altered,&catalog).is_err());
        let mut omitted=taxonomy;omitted["families"]=json!({});assert!(validate_families(&omitted,&catalog).is_err());
    }

    #[test]
    fn series_links_participate_in_cross_namespace_cycles_and_retirement_safety(){
        let namespace=NamespaceId::mint().unwrap();let cancel=AtomicBool::new(false);let mut store=MemoryStore::new(32<<20);
        let mut artist=definition("AR","artist");artist.relationships.insert("inspired-by".into(),RelationRule{target_kinds:BTreeSet::from(["artist".into(),"series".into()]),minimum:0,maximum:8,acyclic:true,allow_retired:false});
        let mut catalog=Catalog::default();catalog.namespaces.insert("AR".into(),Namespace{definition:artist.clone(),count:0,state:"active".into(),source:json!({"admission":"owner-authorized-canonical-source"})});
        let person=record(namespace,&artist,json!({"canonicalId":"AR001","canonicalName":"Composer","aliases":[],"relationships":[
            {"role":"inspired-by","target":{"canonicalNamespace":"SE","canonicalId":"SE0010"}}]}),None).unwrap();
        catalog.put(&mut store,&person,None).unwrap();
        let series_definition=json!({"code":"SE","kind":"series","minimumDigits":4,"allocationDigits":4,"maxDepth":1,"names":["series","franchise"],
            "relationships":{"inspired-by":{"targetKinds":["artist","series"],"minimum":0,"maximum":8,"acyclic":true}},"authorityContract":{"fixture":"source-series-rules"}});
        let header=json!({"definition":series_definition,"count":1,"highWater":10,"branchHighWater":{}});
        let empty=canonical_series::external::begin(&mut store,&Value::Null,&source(1),&header).unwrap();
        let payload=json!({"series_code":"SE0010","canonical_name":"Series","aliases":[],"franchise":"SE0010","verified":true,"relationships":[
            {"role":"inspired-by","target":{"canonicalNamespace":"AR","canonicalId":"AR001"}}]});
        let(index,series,_)=canonical_series::external::append(&mut store,&empty,&Value::Null,namespace,payload.clone()).unwrap();
        catalog.index_series_links(&mut store,&series,true).unwrap();let mut taxonomy=json!({"seriesIndex":index,"families":{},"terms":{}});
        let mut budget=Budget::new(Default::default(),&cancel);let budget=RefCell::new(&mut budget);
        assert!(catalog.validate_links(&store,&taxonomy,&person,false,&budget).is_err());
        assert!(catalog.validate_series_links(&store,&taxonomy,&series,&budget).is_err());
        assert!(catalog.referenced(&store,&taxonomy,&ref_of(&person).unwrap(),&budget).unwrap());
        let prior=taxonomy["seriesIndex"].clone();let fresh=canonical_series::external::begin(&mut store,&prior,&source(1),&header).unwrap();
        let mut retired=payload;retired["lifecycle"]=json!("retired");
        let(index,_,_)=canonical_series::external::append(&mut store,&fresh,&prior,namespace,retired).unwrap();taxonomy["seriesIndex"]=index;
        assert!(!catalog.referenced(&store,&taxonomy,&ref_of(&person).unwrap(),&budget).unwrap());
    }

    #[test]
    fn operative_replacement_preserves_identity_and_historical_edge_bytes(){
        let namespace=NamespaceId::mint().unwrap();let def=definition("CH","character");let mut store=MemoryStore::new(32<<20);
        let old=record(namespace,&def,json!({"canonicalId":"CH000001","canonicalName":"Before","aliases":[]}),None).unwrap();
        let mut new=old.clone();new["payload"]["canonicalName"]=json!("After");refresh_record(&mut new).unwrap();
        let old_hash=object(&mut store,&old);let new_hash=object(&mut store,&new);let old_ref=ChunkRef::from_chunk(&store.get(old_hash).unwrap());
        let closure=Closure{operation:"canonical.inspect".into(),roots:vec![
            Edge{target:old_ref,class:DependencyClass::Operative,scope:"current-entry".into()},
            Edge{target:old_ref,class:DependencyClass::Replay,scope:"historical-entry".into()},
            Edge{target:old_ref,class:DependencyClass::Evidence,scope:"admitted-source".into()}]};
        let closure_hash=store.put(ChunkKind::CLOSURE,&closure.bytes().unwrap()).unwrap();
        let mut manifest=RevisionManifest::new(namespace,Digest([1;32]),Some(Profile::Knowledge(7))).unwrap();
        manifest.exports.insert("canonical.inspect".into(),Export{object:old["id"].as_str().unwrap().parse().unwrap(),contract:Digest([2;32]),closure:closure_hash,policy:cbor::Value::Null});
        let original=manifest.clone();let reference=chunk_ref(&store,new_hash).unwrap();let binding=raw_put(&mut store,&reference).unwrap();
        let replacements=MerkleMap::default().insert(&mut store,old_hash.to_string().as_bytes(),binding).unwrap();
        refresh_snapshot_closures(&mut store,&mut manifest,replacements,32<<20).unwrap();
        let actual=Closure::from_bytes(&store.get(manifest.exports["canonical.inspect"].closure).unwrap().bytes).unwrap();
        for edge in actual.roots{assert_eq!(edge.target.digest,if edge.class==DependencyClass::Operative{new_hash}else{old_hash});}
        let unrelated=record(namespace,&def,json!({"canonicalId":"CH000002","canonicalName":"Other","aliases":[]}),None).unwrap();let unrelated_hash=object(&mut store,&unrelated);
        let reference=chunk_ref(&store,unrelated_hash).unwrap();let binding=raw_put(&mut store,&reference).unwrap();
        let forged=replacements.insert(&mut store,old_hash.to_string().as_bytes(),binding).unwrap();
        let mut manifest=original.clone();assert!(refresh_snapshot_closures(&mut store,&mut manifest,forged,32<<20).is_err());
        let wrong_kind=store.put(ChunkKind::NATIVE,&closure.bytes().unwrap()).unwrap();let mut manifest=original;manifest.exports.get_mut("canonical.inspect").unwrap().closure=wrong_kind;
        assert!(refresh_snapshot_closures(&mut store,&mut manifest,replacements,32<<20).is_err());
    }
}
